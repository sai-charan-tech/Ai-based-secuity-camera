package com.example.aibasedsecuritycamera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * LocalVideoRecorder
 * ══════════════════════════════════════════════════════════════════
 *
 * TWO independent recording tracks, each on its own thread:
 *
 *  TRACK A — "normal" continuous recording
 *    • Starts when startNormalRecording() is called (camera opens).
 *    • Receives every frame via feedFrame().
 *    • Stops + finalises when stopAll() is called.
 *    • Saved as:  <filesDir>/recordings/normal_<timestamp>.mp4
 *    • Uploaded to server /api/alerts/videos after finalise.
 *
 *  TRACK B — "alert" clip recording
 *    • Triggered by triggerAlertClip() when an unknown face is detected.
 *    • Grabs the last PRE_ALERT_SECONDS from the rolling frame buffer,
 *      then records for ALERT_CLIP_SECONDS more — giving a before+after clip.
 *    • Multiple alerts can overlap; each runs on its own pooled thread.
 *    • Saved as:  <filesDir>/recordings/alert_<timestamp>.mp4
 *    • Uploaded to server /api/alerts/videos after finalise.
 *
 * Frame storage:
 *    Incoming JPEG bytes are kept in a bounded circular buffer
 *    (rollingBuffer) so alert clips can reach back in time.
 *
 * Video format:
 *    Android's MediaCodec / MediaMuxer stack is not trivial to drive
 *    frame-by-frame from JPEG bytes without a surface.  The simplest
 *    fully-compatible approach that works on every Android 5+ device
 *    is to write a Motion-JPEG AVI using a pure-Java MJPEG writer —
 *    no native libs needed, plays in VLC and the built-in VideoPlayer.
 *    The server already serves .avi files, so this is perfectly consistent.
 *
 * Usage (from CameraActivity / SecurityService):
 *
 *   recorder = new LocalVideoRecorder(context, 640, 480, 12);
 *   recorder.startNormalRecording();
 *   ...
 *   recorder.feedFrame(jpegBytes);           // every frame
 *   ...
 *   recorder.triggerAlertClip();             // on unknown face
 *   ...
 *   recorder.stopAll();                      // camera closing
 */
public class LocalVideoRecorder {

    private static final String TAG = "LocalVideoRecorder";

    // ── Tuning constants ──────────────────────────────────────────────────────
    private static final int   PRE_ALERT_SECONDS  = 4;   // seconds before alert to include
    private static final int   ALERT_CLIP_SECONDS = 10;  // seconds after alert trigger
    private static final int   JPEG_QUALITY       = 65;
    private static final long  MAX_NORMAL_MB      = 40;  // rotate normal file after this size

    // ── Fields ────────────────────────────────────────────────────────────────
    private final Context context;
    private final int     frameW;
    private final int     frameH;
    private final int     fps;

    /** Rolling buffer of (timestampMs, jpegBytes) — bounded to avoid OOM. */
    private final ArrayDeque<long[]>  rollingTimes  = new ArrayDeque<>();
    private final ArrayDeque<byte[]>  rollingFrames = new ArrayDeque<>();
    private final Object              bufferLock    = new Object();
    private final int                 maxBufferFrames;

    /** Separate thread-pool for alert clip encoding (can overlap). */
    private final ExecutorService alertPool = Executors.newCachedThreadPool();

    /** Single-thread executor for normal recording serialisation. */
    private final ExecutorService normalThread = Executors.newSingleThreadExecutor();

    private final AtomicBoolean normalRunning = new AtomicBoolean(false);
    private final AtomicBoolean stopped       = new AtomicBoolean(false);

    /** Where recordings are stored on-device. */
    private File recordingsDir;

    // Normal recording state (accessed only on normalThread)
    private MjpegWriter normalWriter = null;
    private File        normalFile   = null;
    private long        normalStartMs = 0;

    // ── Constructor ───────────────────────────────────────────────────────────

    public LocalVideoRecorder(Context context, int width, int height, int fps) {
        this.context = context.getApplicationContext();
        this.frameW  = width;
        this.frameH  = height;
        this.fps     = fps;
        this.maxBufferFrames = (PRE_ALERT_SECONDS + 2) * fps;

        recordingsDir = new File(context.getFilesDir(), "recordings");
        //noinspection ResultOfMethodCallIgnored
        recordingsDir.mkdirs();
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /** Call once when camera opens. Starts continuous normal recording. */
    public void startNormalRecording() {
        if (stopped.get()) return;
        normalRunning.set(true);
        normalThread.execute(this::openNormalFile);
        Log.d(TAG, "▶ Normal recording started");
    }

    /**
     * Feed every camera frame here.
     * Thread-safe — may be called from any thread.
     */
    public void feedFrame(byte[] jpeg) {
        if (jpeg == null || stopped.get()) return;

        long now = System.currentTimeMillis();

        // 1. Add to rolling pre-buffer
        synchronized (bufferLock) {
            rollingTimes.addLast(new long[]{now});
            rollingFrames.addLast(jpeg);
            while (rollingFrames.size() > maxBufferFrames) {
                rollingTimes.pollFirst();
                rollingFrames.pollFirst();
            }
        }

        // 2. Write to normal recording (async, non-blocking)
        if (normalRunning.get()) {
            final byte[] frameCopy = jpeg; // already immutable from caller
            normalThread.execute(() -> writeNormalFrame(frameCopy, now));
        }
    }

    /**
     * Call when an unknown face is detected.
     * Snapshots the rolling buffer immediately and records ALERT_CLIP_SECONDS more.
     * Runs entirely on its own pooled thread — non-blocking.
     */
    public void triggerAlertClip() {
        if (stopped.get()) return;

        // Snapshot pre-buffer RIGHT NOW so we capture the "before" frames
        final byte[][] preFrames;
        synchronized (bufferLock) {
            preFrames = rollingFrames.toArray(new byte[0][]);
        }

        Log.d(TAG, "🚨 Alert clip triggered — pre-buffer=" + preFrames.length + " frames");

        alertPool.execute(() -> recordAlertClip(preFrames));
    }

    /**
     * Stop all recording, finalise files, upload to server.
     * Blocks briefly to flush the normal recording queue.
     */
    public void stopAll() {
        if (!stopped.compareAndSet(false, true)) return;
        normalRunning.set(false);

        // Finalise normal file on its thread (preserves ordering)
        normalThread.execute(() -> {
            closeNormalWriter(true);
            Log.d(TAG, "⏹ Normal recording finalised");
        });
        normalThread.shutdown();

        // Alert pool drains naturally — in-progress clips will complete
        alertPool.shutdown();
    }

    // ── Normal recording (runs on normalThread) ────────────────────────────────

    private void openNormalFile() {
        try {
            String ts = timestamp();
            normalFile   = new File(recordingsDir, "normal_" + ts + ".avi");
            normalWriter = new MjpegWriter(normalFile, frameW, frameH, fps);
            normalStartMs = System.currentTimeMillis();
            Log.d(TAG, "📹 Normal file opened: " + normalFile.getName());
        } catch (IOException e) {
            Log.e(TAG, "Cannot open normal file", e);
            normalWriter = null;
        }
    }

    private void writeNormalFrame(byte[] jpeg, long frameTimeMs) {
        if (normalWriter == null) return;
        try {
            // Rotate file if it exceeds MAX_NORMAL_MB
            if (normalFile.length() > MAX_NORMAL_MB * 1024 * 1024) {
                File finished = normalFile;
                closeNormalWriter(true);
                openNormalFile();
                // Upload old file in background
                alertPool.execute(() -> uploadVideo(finished, "normal"));
            }
            normalWriter.writeFrame(jpeg);
        } catch (IOException e) {
            Log.e(TAG, "Normal frame write error", e);
        }
    }

    private void closeNormalWriter(boolean upload) {
        if (normalWriter != null) {
            try {
                normalWriter.close();
            } catch (IOException e) {
                Log.e(TAG, "Normal writer close error", e);
            }
            if (upload && normalFile != null && normalFile.exists()
                    && normalFile.length() > 1024) {
                File f = normalFile;
                alertPool.execute(() -> uploadVideo(f, "normal"));
            }
            normalWriter = null;
            normalFile   = null;
        }
    }

    // ── Alert clip recording (runs on alertPool thread) ───────────────────────

    private void recordAlertClip(byte[][] preFrames) {
        String ts   = timestamp();
        File   file = new File(recordingsDir, "alert_" + ts + ".avi");

        try (MjpegWriter writer = new MjpegWriter(file, frameW, frameH, fps)) {

            // Write pre-buffer frames (before alert)
            for (byte[] frame : preFrames) {
                writer.writeFrame(frame);
            }

            // Record live frames for ALERT_CLIP_SECONDS
            long deadline = System.currentTimeMillis() + (ALERT_CLIP_SECONDS * 1000L);
            long interval = 1000L / fps;
            long next     = System.currentTimeMillis();

            while (System.currentTimeMillis() < deadline) {
                byte[] frame;
                synchronized (bufferLock) {
                    frame = rollingFrames.isEmpty() ? null : rollingFrames.peekLast();
                }
                if (frame != null) {
                    writer.writeFrame(frame);
                }
                next += interval;
                long sleep = next - System.currentTimeMillis();
                if (sleep > 0) {
                    try { Thread.sleep(sleep); } catch (InterruptedException ignored) {}
                }
            }

            Log.d(TAG, "✅ Alert clip saved: " + file.getName()
                    + " (" + (file.length() / 1024) + " KB)");

        } catch (IOException e) {
            Log.e(TAG, "Alert clip write error", e);
        }

        if (file.exists() && file.length() > 1024) {
            uploadVideo(file, "alert");
        }
    }

    // ── Upload to server ──────────────────────────────────────────────────────

    private void uploadVideo(File file, String type) {
        if (file == null || !file.exists()) return;
        Log.d(TAG, "⬆ Uploading " + type + " video: " + file.getName());

        String token = ApiClient.get().getToken(context);
        String url   = ApiClient.get().baseUrl(context) + "/api/alerts/videos/upload";

        RequestBody filePart = RequestBody.create(file, MediaType.parse("video/x-msvideo"));
        RequestBody body = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("video", file.getName(), filePart)
                .addFormDataPart("type", type)
                .build();

        Request req = new Request.Builder()
                .url(url)
                .header("X-Auth-Token", token)
                .post(body)
                .build();

        ApiClient.get().httpClient().newCall(req).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                Log.e(TAG, "Upload failed for " + file.getName() + ": " + e.getMessage());
                // Keep file locally — it can be retried later
            }
            @Override
            public void onResponse(Call call, Response response) {
                Log.d(TAG, "Upload OK: " + file.getName() + " → HTTP " + response.code());
                response.close();
                // Only delete after confirmed upload
                if (response.isSuccessful()) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
            }
        });
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static String timestamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.getDefault())
                .format(new Date());
    }

    // ═════════════════════════════════════════════════════════════════════════
    //  MjpegWriter — pure-Java Motion-JPEG AVI writer
    //  Writes a valid AVI 1.0 file with MJPG video stream.
    //  No native libs. Compatible with VLC, Android MediaPlayer, ffmpeg.
    // ═════════════════════════════════════════════════════════════════════════
    private static class MjpegWriter implements AutoCloseable {

        private final FileOutputStream fos;
        private final int width, height, fps;
        private int frameCount = 0;

        // AVI header positions that need patching at close()
        private long posRiffSize;   // RIFF chunk size
        private long posAviLength;  // avih totalFrames
        private long posListSize;   // movi LIST size
        private long posHdrlSize;   // hdrl LIST size
        private long posStrlSize;   // strl LIST size
        private long posStrh;       // strh length field

        // idx1 index entries (offset, size per frame)
        private final java.util.ArrayList<long[]> index = new java.util.ArrayList<>();
        private long moviOffset;    // absolute file offset of 'movi' LIST data start

        MjpegWriter(File file, int width, int height, int fps) throws IOException {
            this.width  = width;
            this.height = height;
            this.fps    = fps;
            fos = new FileOutputStream(file);
            writeHeader();
        }

        void writeFrame(byte[] jpeg) throws IOException {
            long frameStart = fos.getChannel().position();
            // AVI frame chunk: "00dc" + size + data (padded to even)
            writeTag("00dc");
            writeInt32LE(jpeg.length);
            fos.write(jpeg);
            if ((jpeg.length & 1) == 1) fos.write(0); // padding byte
            long frameEnd = fos.getChannel().position();
            index.add(new long[]{frameStart - moviOffset, jpeg.length});
            frameCount++;
        }

        @Override
        public void close() throws IOException {
            writeIdx1();
            patch();
            fos.close();
        }

        // ── Header ───────────────────────────────────────────────────────────

        private void writeHeader() throws IOException {
            // RIFF AVI
            writeTag("RIFF");
            posRiffSize = pos();
            writeInt32LE(0); // patched at close

            writeTag("AVI ");

            // hdrl LIST
            writeTag("LIST");
            posHdrlSize = pos();
            writeInt32LE(0);
            writeTag("hdrl");

            // avih
            writeTag("avih");
            writeInt32LE(56);              // chunk size
            writeInt32LE(1_000_000 / fps); // microSecPerFrame
            writeInt32LE(0);              // maxBytesPerSec (0 = unspecified)
            writeInt32LE(0);              // paddingGranularity
            writeInt32LE(0x10);           // flags: AVIF_HASINDEX
            posAviLength = pos();
            writeInt32LE(0);              // totalFrames — patched
            writeInt32LE(0);              // initialFrames
            writeInt32LE(1);              // streams
            writeInt32LE(0);              // suggestedBufferSize
            writeInt32LE(width);
            writeInt32LE(height);
            writeInt32LE(0); writeInt32LE(0); writeInt32LE(0); writeInt32LE(0); // reserved

            // strl LIST
            writeTag("LIST");
            posStrlSize = pos();
            writeInt32LE(0);
            writeTag("strl");

            // strh — video stream header
            writeTag("strh");
            posStrh = pos();
            writeInt32LE(56);
            writeTag("vids");
            writeTag("MJPG");
            writeInt32LE(0);              // flags
            writeInt32LE(0);              // priority + language
            writeInt32LE(0);              // initialFrames
            writeInt32LE(1);              // scale
            writeInt32LE(fps);            // rate
            writeInt32LE(0);              // start
            writeInt32LE(0);              // length — patched at close
            writeInt32LE(0);              // suggestedBufferSize
            writeInt32LE(0);              // quality
            writeInt32LE(0);              // sampleSize
            writeInt16LE(0); writeInt16LE(0); writeInt16LE((short) width); writeInt16LE((short) height);

            // strf — BITMAPINFOHEADER for MJPG
            writeTag("strf");
            writeInt32LE(40);
            writeInt32LE(40);             // biSize
            writeInt32LE(width);
            writeInt32LE(height);
            writeInt16LE(1);              // biPlanes
            writeInt16LE(24);             // biBitCount
            writeTag("MJPG");
            writeInt32LE(width * height * 3); // biSizeImage
            writeInt32LE(0); writeInt32LE(0); writeInt32LE(0); writeInt32LE(0);

            // Patch hdrl / strl sizes
            long afterStrl = pos();
            patch32LE(posStrlSize, (int)(afterStrl - posStrlSize - 4));
            patch32LE(posHdrlSize, (int)(afterStrl - posHdrlSize - 4));

            // movi LIST
            writeTag("LIST");
            posListSize = pos();
            writeInt32LE(0);
            writeTag("movi");
            moviOffset = pos(); // frames are measured from here
        }

        // ── idx1 index ───────────────────────────────────────────────────────

        private void writeIdx1() throws IOException {
            // Patch movi size
            long afterMovi = pos();
            patch32LE(posListSize, (int)(afterMovi - posListSize - 4));

            writeTag("idx1");
            writeInt32LE(index.size() * 16);
            for (long[] entry : index) {
                writeTag("00dc");
                writeInt32LE(0x10);           // AVIIF_KEYFRAME
                writeInt32LE((int) entry[0]); // offset from movi
                writeInt32LE((int) entry[1]); // size
            }
        }

        // ── Patch header fields at close ─────────────────────────────────────

        private void patch() throws IOException {
            long end = pos();
            patch32LE(posRiffSize, (int)(end - posRiffSize - 4));
            patch32LE(posAviLength, frameCount);

            // strh.length (frame count at offset posStrh + 4 + 4+4+4+4+4+4+4+4+4 = +52)
            patch32LE(posStrh + 4 + 52, frameCount);
        }

        // ── Low-level I/O ─────────────────────────────────────────────────────

        private void writeTag(String tag) throws IOException {
            fos.write(tag.getBytes("US-ASCII"));
        }

        private void writeInt32LE(int v) throws IOException {
            fos.write(v & 0xFF);
            fos.write((v >> 8) & 0xFF);
            fos.write((v >> 16) & 0xFF);
            fos.write((v >> 24) & 0xFF);
        }

        private void writeInt16LE(int v) throws IOException {
            fos.write(v & 0xFF);
            fos.write((v >> 8) & 0xFF);
        }

        private long pos() throws IOException {
            return fos.getChannel().position();
        }

        private void patch32LE(long offset, int value) throws IOException {
            long cur = pos();
            fos.getChannel().position(offset);
            writeInt32LE(value);
            fos.getChannel().position(cur);
        }
    }
}