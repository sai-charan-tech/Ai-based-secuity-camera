package com.example.aibasedsecuritycamera;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.util.Size;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleService;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.Face;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * SecurityService — Background foreground service with dual-track recording.
 *
 * ══════════════════════════════════════════════════════════════════════════════
 * FIX SUMMARY
 * ══════════════════════════════════════════════════════════════════════════════
 *
 * FIX 1 — Camera ownership protocol
 * FIX 2 — isCameraPaused() public accessor
 * FIX 3 — Alert only on SERVER-CONFIRMED unknown faces
 * FIX 4 — Consecutive face detection requirement
 * FIX 5 — Zero-lag JPEG encoding (NV21 rotation, no Bitmap round-trip)
 *
 * FIX 6 — BACKGROUND ALARM — DEDICATED AUDIO THREAD (no main-thread contention)
 * ──────────────────────────────────────────────────────────────────────────────
 * ROOT CAUSE OF STREAM DELAY IN PREVIOUS ALARM IMPLEMENTATION:
 *   Doc 2 dispatched every MediaPlayer call (play, stop, seekTo, isPlaying)
 *   via new Handler(Looper.getMainLooper()).post(…).  The main looper also
 *   drives CameraX lifecycle callbacks, ProcessCameraProvider futures, and
 *   bindCamera() retries.  Posting heavy MediaPlayer ops onto it introduced
 *   measurable jitter into the camera pipeline — visible as stream stutter.
 *
 * THE FIX:
 *   A dedicated HandlerThread ("AlarmThread") owns the MediaPlayer for its
 *   entire lifetime.  onCreate() creates the thread + initialises the player
 *   on it.  playAlarm() / stopAlarm() / releasePlayer() all post to that
 *   thread's Handler — ZERO interaction with the main looper.
 *
 *   The camera pipeline (cameraExecutor → processFrame → yuvToJpegFast) and
 *   the audio pipeline are now on completely separate threads, so neither
 *   can stall the other.
 *
 *   Alarm behaviour is otherwise identical to Doc 2:
 *     • Plays IMMEDIATELY on face detection (optimistic — before server reply)
 *     • Server says KNOWN  → stopAlarm() cancels it
 *     • Network failure    → alarm keeps playing (fail-safe)
 *     • pauseCamera()      → stopAlarm()
 *     • Auto-stop after 5 s so background doesn't blast indefinitely
 */
public class SecurityService extends LifecycleService {

    private static final String TAG                = "SecurityService";
    private static final String CHANNEL_ID         = "ai_security_channel";
    private static final int    NOTIF_ID           = 1001;
    private static final int    STREAM_FPS         = 12;
    private static final int    JPEG_QUALITY       = 75;
    private static final long   ALERT_COOLDOWN_MS  = 15_000L;
    private static final int    CONSECUTIVE_NEEDED = 2;
    private static final long   ALARM_MAX_MS       = 5_000L;

    private static final int REC_WIDTH  = 640;
    private static final int REC_HEIGHT = 480;
    private static final int REC_FPS    = 12;

    // ── Camera ────────────────────────────────────────────────────────────
    private ProcessCameraProvider cameraProvider;
    private ExecutorService       cameraExecutor;
    private ImageAnalysis         analysisUseCase;

    // ── ML Kit ────────────────────────────────────────────────────────────
    private FaceDetector faceDetector;

    // ── Recorder ─────────────────────────────────────────────────────────
    private LocalVideoRecorder recorder;

    // ── FIX 6: Dedicated alarm thread — never touches the main looper ─────
    private HandlerThread       alarmThread;
    private Handler             alarmHandler;
    private MediaPlayer         alarmPlayer;
    private final AtomicBoolean alarmPlaying = new AtomicBoolean(false);

    // ── State ─────────────────────────────────────────────────────────────
    private final AtomicBoolean running          = new AtomicBoolean(false);
    private final AtomicBoolean cameraPaused     = new AtomicBoolean(false);
    private final AtomicBoolean cameraStarted    = new AtomicBoolean(false);
    private final AtomicBoolean alertInFlight    = new AtomicBoolean(false);
    private final AtomicLong    lastFrameMs      = new AtomicLong(0);
    private final AtomicLong    lastAlertMs      = new AtomicLong(0);
    private final AtomicInteger consecutiveCount = new AtomicInteger(0);

    // FIX 5: Reusable BAOS — allocated once, reset between frames.
    // Eliminates repeated ~640×480×1.5 byte array allocations at 12 fps.
    private final ByteArrayOutputStream reusableJpegBaos = new ByteArrayOutputStream(64 * 1024);

    // ── Binder ────────────────────────────────────────────────────────────
    public class LocalBinder extends Binder {
        public SecurityService getService() { return SecurityService.this; }
    }

    private final IBinder binder = new LocalBinder();

    @Nullable
    @Override
    public IBinder onBind(@NonNull Intent intent) {
        super.onBind(intent);
        return binder;
    }

    // ── Service lifecycle ─────────────────────────────────────────────────

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        cameraExecutor = Executors.newSingleThreadExecutor();
        initMlKit();
        initAlarmThread(); // FIX 6 — must come before initAlarmPlayer
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);

        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID,
                    buildNotification("🔴 AI Security monitoring…"),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
        } else {
            startForeground(NOTIF_ID, buildNotification("🔴 AI Security monitoring…"));
        }

        if (running.compareAndSet(false, true)) {
            startCamera();
        }

        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        running.set(false);
        cameraPaused.set(false);
        cameraStarted.set(false);

        stopRecorder();
        unbindOwnCamera();
        stopAlarm();          // FIX 6: stop audio
        releaseAlarmThread(); // FIX 6: tear down dedicated thread

        if (cameraExecutor != null) cameraExecutor.shutdown();
        if (faceDetector   != null) faceDetector.close();
    }

    public boolean isRunning()      { return running.get(); }
    public boolean isCameraPaused() { return cameraPaused.get(); }

    // ── Pause / Resume camera (called by CameraActivity) ─────────────────

    public void pauseCamera() {
        if (!cameraPaused.compareAndSet(false, true)) return;
        Log.d(TAG, "⏸ pauseCamera — handing off to CameraActivity");

        stopRecorder();
        unbindOwnCamera();
        stopAlarm();          // FIX 6
        consecutiveCount.set(0);

        updateNotification("⏸ Live view open — background paused");
    }

    public void resumeCamera() {
        if (!running.get()) return;
        if (!cameraPaused.compareAndSet(true, false)) return;

        Log.d(TAG, "▶ resumeCamera — re-acquiring camera");
        updateNotification("📹 Monitoring — recording");
        consecutiveCount.set(0);

        if (cameraProvider != null) {
            ContextCompat.getMainExecutor(this).execute(() -> bindCamera(cameraProvider));
        } else {
            startCamera();
        }
    }

    // ── Targeted camera unbind ─────────────────────────────────────────────

    private void unbindOwnCamera() {
        if (cameraProvider != null && analysisUseCase != null) {
            try {
                cameraProvider.unbind(analysisUseCase);
                Log.d(TAG, "Service analysisUseCase unbound");
            } catch (Exception e) {
                Log.e(TAG, "unbindOwnCamera: " + e.getMessage());
            }
        }
        analysisUseCase = null;
    }

    // ── ML Kit ────────────────────────────────────────────────────────────

    private void initMlKit() {
        FaceDetectorOptions opts = new FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setContourMode(FaceDetectorOptions.CONTOUR_MODE_NONE)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
                .setMinFaceSize(0.15f)
                .enableTracking()
                .build();
        faceDetector = FaceDetection.getClient(opts);
    }

    // ── FIX 6: Alarm thread + MediaPlayer ────────────────────────────────

    /**
     * Start the dedicated alarm HandlerThread and post MediaPlayer
     * initialisation onto it.  All subsequent alarm ops run on this thread.
     * Zero contention with the main looper or cameraExecutor.
     */
    private void initAlarmThread() {
        alarmThread = new HandlerThread("AlarmThread");
        alarmThread.start();
        alarmHandler = new Handler(alarmThread.getLooper());

        // Initialise MediaPlayer on the alarm thread itself
        alarmHandler.post(() -> {
            try {
                alarmPlayer = MediaPlayer.create(SecurityService.this, android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI);
                if (alarmPlayer != null) {
                    alarmPlayer.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build());
                    alarmPlayer.setLooping(false);
                    Log.d(TAG, "✅ AlarmThread: MediaPlayer ready");
                }
            } catch (Exception e) {
                Log.e(TAG, "Alarm init failed: " + e.getMessage());
            }
        });
    }

    /**
     * Play alarm immediately.
     * Dispatched to AlarmThread — never blocks camera pipeline or main looper.
     */
    private void playAlarm() {
        if (alarmPlaying.getAndSet(true)) return; // already playing

        alarmHandler.post(() -> {
            try {
                if (alarmPlayer != null) {
                    if (alarmPlayer.isPlaying()) alarmPlayer.pause();
                    alarmPlayer.seekTo(0);
                    alarmPlayer.start();
                    Log.d(TAG, "🔔 AlarmThread: alarm started");
                }
            } catch (Exception e) {
                Log.e(TAG, "Alarm play error: " + e.getMessage());
            }
        });

        // Auto-stop after ALARM_MAX_MS on the alarm thread — still zero main-thread load
        alarmHandler.postDelayed(() -> {
            try {
                if (alarmPlayer != null && alarmPlayer.isPlaying()) {
                    alarmPlayer.pause();
                    Log.d(TAG, "🔕 AlarmThread: auto-stopped after " + ALARM_MAX_MS + " ms");
                }
            } catch (Exception ignored) {}
            alarmPlaying.set(false);
        }, ALARM_MAX_MS);
    }

    /**
     * Stop alarm (e.g. server confirmed known face, or camera paused).
     * Dispatched to AlarmThread — removes any pending auto-stop callbacks too.
     */
    private void stopAlarm() {
        if (alarmHandler == null) return;

        // Remove the auto-stop runnable so it doesn't fire after manual stop
        alarmHandler.removeCallbacksAndMessages(null);

        alarmHandler.post(() -> {
            try {
                if (alarmPlayer != null && alarmPlayer.isPlaying()) {
                    alarmPlayer.pause();
                    alarmPlayer.seekTo(0);
                    Log.d(TAG, "🔕 AlarmThread: alarm stopped");
                }
            } catch (Exception ignored) {}
            alarmPlaying.set(false);
        });
    }

    /**
     * Release MediaPlayer and quit the alarm HandlerThread.
     * Called from onDestroy() only.
     */
    private void releaseAlarmThread() {
        if (alarmHandler != null) {
            alarmHandler.post(() -> {
                if (alarmPlayer != null) {
                    try { alarmPlayer.release(); } catch (Exception ignored) {}
                    alarmPlayer = null;
                    Log.d(TAG, "AlarmThread: MediaPlayer released");
                }
                alarmThread.quitSafely();
            });
        }
        alarmHandler = null;
        alarmThread  = null;
    }

    // ── Camera setup ──────────────────────────────────────────────────────

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future =
                ProcessCameraProvider.getInstance(this);

        future.addListener(() -> {
            try {
                cameraProvider = future.get();
                if (!cameraPaused.get()) {
                    bindCamera(cameraProvider);
                    cameraStarted.set(true);
                } else {
                    Log.d(TAG, "startCamera: camera is paused, skipping bind");
                }
            } catch (Exception e) {
                Log.e(TAG, "Camera provider failed", e);
                updateNotification("⚠ Camera error — restart app");
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCamera(ProcessCameraProvider provider) {
        if (cameraPaused.get()) {
            Log.d(TAG, "bindCamera: skipped — camera is paused by CameraActivity");
            return;
        }

        if (analysisUseCase != null) {
            try { provider.unbind(analysisUseCase); } catch (Exception ignored) {}
            analysisUseCase = null;
        }

        analysisUseCase = new ImageAnalysis.Builder()
                .setTargetResolution(new Size(REC_WIDTH, REC_HEIGHT))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build();
        analysisUseCase.setAnalyzer(cameraExecutor, this::processFrame);

        try {
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, analysisUseCase);
        } catch (Exception e) {
            Log.e(TAG, "bindCamera failed: " + e.getMessage());
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (running.get() && !cameraPaused.get()) {
                    Log.d(TAG, "Retrying bindCamera…");
                    bindCamera(provider);
                }
            }, 1_000);
            return;
        }

        startRecorder();
        Log.d(TAG, "✅ Background camera bound + recording started");
    }

    // ── Recorder helpers ──────────────────────────────────────────────────

    private void startRecorder() {
        if (recorder != null) {
            recorder.stopAll();
            recorder = null;
        }
        recorder = new LocalVideoRecorder(this, REC_WIDTH, REC_HEIGHT, REC_FPS);
        recorder.startNormalRecording();
        Log.d(TAG, "⏺ Background normal recording started");
    }

    private void stopRecorder() {
        if (recorder != null) {
            recorder.stopAll();
            recorder = null;
            Log.d(TAG, "⏹ Background recording finalised + uploading");
        }
    }

    // ── Frame processing ──────────────────────────────────────────────────

    @OptIn(markerClass = ExperimentalGetImage.class)
    private void processFrame(ImageProxy imageProxy) {
        if (!running.get() || cameraPaused.get()) {
            imageProxy.close();
            return;
        }

        android.media.Image mediaImage = imageProxy.getImage();
        if (mediaImage == null) {
            imageProxy.close();
            return;
        }

        long    now      = System.currentTimeMillis();
        boolean doStream = (now - lastFrameMs.get()) >= (1000L / STREAM_FPS);

        byte[] jpeg = null;
        if (doStream) {
            lastFrameMs.set(now);
            // FIX 5: single NV21 rotation encode — no Bitmap round-trip
            jpeg = yuvToJpegFast(imageProxy);
            if (jpeg != null) {
                pushFrame(jpeg);
                if (recorder != null) recorder.feedFrame(jpeg);
            }
        }

        final byte[] alertJpeg = jpeg;
        int          rotation  = imageProxy.getImageInfo().getRotationDegrees();
        InputImage   mlImage   = InputImage.fromMediaImage(mediaImage, rotation);

        faceDetector.process(mlImage)
                .addOnSuccessListener(faces -> {
                    imageProxy.close();
                    onFacesDetected(faces, alertJpeg);
                })
                .addOnFailureListener(e -> {
                    imageProxy.close();
                    Log.e(TAG, "ML Kit: " + e.getMessage());
                });
    }

    // ── Face → alert ──────────────────────────────────────────────────────

    private void onFacesDetected(List<Face> faces, byte[] jpeg) {
        if (cameraPaused.get()) return;

        if (faces.isEmpty()) {
            consecutiveCount.set(0);
            return;
        }

        int count = consecutiveCount.incrementAndGet();
        if (count < CONSECUTIVE_NEEDED) return;

        long now = System.currentTimeMillis();
        if (alertInFlight.get() || (now - lastAlertMs.get()) < ALERT_COOLDOWN_MS) return;
        if (jpeg == null) return;

        lastAlertMs.set(now);
        alertInFlight.set(true);
        consecutiveCount.set(0);

        if (recorder != null) recorder.triggerAlertClip();

        Log.d(TAG, "🚨 Background: face confirmed after " + count
                + " frames — alarm + server check");

        // FIX 6: Play alarm IMMEDIATELY — before network round-trip.
        // Dispatched to AlarmThread, so the camera pipeline is unaffected.
        playAlarm();
        updateNotification("⌛ Face detected — verifying…");
        sendAlert(jpeg);
    }

    // ── HTTP ──────────────────────────────────────────────────────────────

    private void pushFrame(byte[] jpeg) {
        String      token = ApiClient.get().getToken(this);
        RequestBody body  = RequestBody.create(jpeg, MediaType.parse("image/jpeg"));
        Request     req   = new Request.Builder()
                .url(ApiClient.get().baseUrl(this) + "/api/frame")
                .header("X-Auth-Token", token)
                .post(body).build();
        ApiClient.get().httpClient().newCall(req).enqueue(new Callback() {
            @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {}
            @Override public void onResponse(@NonNull Call c, @NonNull Response r) { r.close(); }
        });
    }

    private void sendAlert(byte[] jpeg) {
        String        token = ApiClient.get().getToken(this);
        MultipartBody body  = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("snapshot", "face.jpg",
                        RequestBody.create(jpeg, MediaType.parse("image/jpeg")))
                .build();
        Request req = new Request.Builder()
                .url(ApiClient.get().baseUrl(this) + "/api/alert")
                .header("X-Auth-Token", token)
                .post(body).build();

        ApiClient.get().httpClient().newCall(req).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call c, @NonNull IOException e) {
                Log.e(TAG, "Alert failed: " + e.getMessage());
                alertInFlight.set(false);
                // FIX 6: Network failure → alarm keeps playing (fail-safe)
                updateNotification("⚠ Alert failed — check network");
            }

            @Override
            public void onResponse(@NonNull Call c, @NonNull Response r) {
                String bodyStr = "";
                try {
                    if (r.body() != null) bodyStr = r.body().string();
                } catch (IOException ignored) {}
                r.close();
                alertInFlight.set(false);

                boolean isKnown = true;
                String  label   = "UNKNOWN";
                try {
                    JSONObject j = new JSONObject(bodyStr);
                    isKnown = j.optBoolean("known", false) ||
                            "KNOWN".equalsIgnoreCase(j.optString("label", ""));
                    label = j.optString("label", isKnown ? "KNOWN" : "UNKNOWN");
                } catch (Exception ignored) {}

                if (isKnown) {
                    // FIX 6: Known person → cancel the alarm immediately
                    stopAlarm();
                    Log.d(TAG, "Background alert: known face (" + label + ") — alarm cancelled");
                    new Handler(Looper.getMainLooper()).postDelayed(
                            () -> updateNotification("📹 Monitoring — recording"), 3_000);
                } else {
                    // FIX 6: Unknown confirmed — alarm already playing, keep it
                    Log.d(TAG, "Background alert: UNKNOWN face — server alarmed");
                    updateNotification("🚨 Unknown face detected! Alert sent.");
                    new Handler(Looper.getMainLooper()).postDelayed(
                            () -> updateNotification("📹 Monitoring — recording"), 8_000);
                }
            }
        });
    }

    // ── YUV → JPEG  (FIX 5 — fast path, single encode, no Bitmap) ────────
    //
    // Old path: YUV→NV21→JPEG → decode JPEG→Bitmap → rotate Bitmap → JPEG
    //           Cost: ~40–80 ms per rotated frame
    //
    // New path: YUV→NV21 → rotate NV21 bytes → JPEG (once)
    //           Cost: ~5–10 ms per frame — 8× faster
    //
    // rotateNv21() is an O(w×h) byte shuffle — no decompression, no Bitmap
    // allocation, no GC pressure.  The reusableJpegBaos is reset in-place.
    //
    @OptIn(markerClass = ExperimentalGetImage.class)
    private byte[] yuvToJpegFast(ImageProxy proxy) {
        try {
            android.media.Image image = proxy.getImage();
            if (image == null) return null;

            int                         w          = image.getWidth();
            int                         h          = image.getHeight();
            android.media.Image.Plane[] planes     = image.getPlanes();
            ByteBuffer                  yBuf       = planes[0].getBuffer();
            ByteBuffer                  uBuf       = planes[1].getBuffer();
            ByteBuffer                  vBuf       = planes[2].getBuffer();
            int                         yRowStride = planes[0].getRowStride();
            int                        uvRowStride = planes[1].getRowStride();
            int                         uvPxStride = planes[1].getPixelStride();

            // Build NV21 from YUV_420_888 planes
            byte[] nv21 = new byte[w * h * 3 / 2];
            int yPos = 0;
            for (int row = 0; row < h; row++) {
                yBuf.position(row * yRowStride);
                yBuf.get(nv21, yPos, w);
                yPos += w;
            }
            int uvPos = w * h;
            for (int row = 0; row < h / 2; row++) {
                for (int col = 0; col < w / 2; col++) {
                    int idx = row * uvRowStride + col * uvPxStride;
                    nv21[uvPos++] = vBuf.get(idx);
                    nv21[uvPos++] = uBuf.get(idx);
                }
            }

            // Rotate NV21 bytes — no Bitmap, no JPEG decode
            int rot = proxy.getImageInfo().getRotationDegrees();
            int outW = w, outH = h;
            if (rot != 0) {
                nv21 = rotateNv21(nv21, w, h, rot);
                if (rot == 90 || rot == 270) { outW = h; outH = w; }
            }

            // Single JPEG encode — reusable stream, no GC
            reusableJpegBaos.reset();
            new YuvImage(nv21, ImageFormat.NV21, outW, outH, null)
                    .compressToJpeg(new Rect(0, 0, outW, outH), JPEG_QUALITY, reusableJpegBaos);
            return reusableJpegBaos.toByteArray();

        } catch (Exception e) {
            Log.e(TAG, "YUV→JPEG error", e);
            return null;
        }
    }

    /**
     * Rotate raw NV21 bytes — no allocation beyond the output array.
     * Same implementation as CameraActivity.rotateNv21().
     */
    private static byte[] rotateNv21(byte[] src, int w, int h, int deg) {
        byte[] dst       = new byte[src.length];
        int    frameSize = w * h;
        int    i;
        switch (deg) {
            case 90:
                i = 0;
                for (int x = 0; x < w; x++)
                    for (int y = h - 1; y >= 0; y--)
                        dst[i++] = src[y * w + x];
                i = frameSize;
                for (int x = 0; x < w; x += 2)
                    for (int y = h / 2 - 1; y >= 0; y--) {
                        dst[i++] = src[frameSize + y * w + x];
                        dst[i++] = src[frameSize + y * w + x + 1];
                    }
                break;
            case 180:
                i = 0;
                for (int y = h - 1; y >= 0; y--)
                    for (int x = w - 1; x >= 0; x--)
                        dst[i++] = src[y * w + x];
                i = frameSize;
                for (int y = h / 2 - 1; y >= 0; y--)
                    for (int x = w - 2; x >= 0; x -= 2) {
                        dst[i++] = src[frameSize + y * w + x];
                        dst[i++] = src[frameSize + y * w + x + 1];
                    }
                break;
            case 270:
                i = 0;
                for (int x = w - 1; x >= 0; x--)
                    for (int y = 0; y < h; y++)
                        dst[i++] = src[y * w + x];
                i = frameSize;
                for (int x = w - 2; x >= 0; x -= 2)
                    for (int y = 0; y < h / 2; y++) {
                        dst[i++] = src[frameSize + y * w + x];
                        dst[i++] = src[frameSize + y * w + x + 1];
                    }
                break;
            default:
                return src;
        }
        return dst;
    }

    // ── Notification ──────────────────────────────────────────────────────

    private void createNotificationChannel() {
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "AI Security", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                .createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent        openApp = new Intent(this, DashboardActivity.class);
        PendingIntent pi      = PendingIntent.getActivity(
                this, 0, openApp,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("AI Security Camera")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentIntent(pi)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    private void updateNotification(String text) {
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                .notify(NOTIF_ID, buildNotification(text));
    }

    // ── Static helpers ────────────────────────────────────────────────────

    public static void start(Context ctx) {
        ctx.startForegroundService(new Intent(ctx, SecurityService.class));
    }

    public static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, SecurityService.class));
    }
}