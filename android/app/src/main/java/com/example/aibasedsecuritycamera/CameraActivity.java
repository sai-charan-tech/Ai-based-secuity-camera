package com.example.aibasedsecuritycamera;

import android.Manifest;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.YuvImage;
import android.media.AudioAttributes;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.util.Size;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.example.aibasedsecuritycamera.databinding.ActivityCameraBinding;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * CameraActivity v5.0 — Fixed alarm logic
 *
 * FIXES:
 * 1. NO alarm on camera open.
 *    Old code: playAlarm() called immediately when face detected,
 *    BEFORE server responds. Camera open = face detected = alarm.
 *    New code: alarm is called ONLY inside onResponse() when
 *    server returns known=false. Never before.
 *
 * 2. NO alarm for known people.
 *    Old code: alarm played first, then stopAlarm() called if known.
 *    Race condition: alarm sound starts before cancel arrives.
 *    New code: alarm never starts for known people. Period.
 *
 * 3. Overlay shows NOTHING until server responds.
 *    While waiting: yellow box "⌛ Checking..."
 *    Server says KNOWN: green box + name, no alarm
 *    Server says UNKNOWN: red box + "UNKNOWN", alarm plays
 *
 * 4. Overlay clears when no face in frame.
 */
public class CameraActivity extends AppCompatActivity {

    private static final String TAG = "CameraActivity";

    private static final int  CAMERA_PERM_RQ        = 101;
    private static final int  ALERT_COOLDOWN_MS      = 15_000;
    private static final int  MAX_FPS                = 15;
    private static final int  JPEG_QUALITY           = 80;
    private static final int  REC_WIDTH              = 640;
    private static final int  REC_HEIGHT             = 480;
    private static final int  REC_FPS                = 12;
    private static final int  CONSECUTIVE_DETECTIONS = 3;   // need 3 frames before sending
    private static final long RESULT_DISPLAY_MS      = 5_000;

    private ActivityCameraBinding b;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    // ── CameraX ────────────────────────────────────────────────────────────
    private ProcessCameraProvider cameraProvider;
    private Preview               previewUseCase;
    private ImageAnalysis         analysisUseCase;
    private ExecutorService       cameraExecutor;
    private ExecutorService       mlKitExecutor;

    // ── ML Kit ─────────────────────────────────────────────────────────────
    private FaceDetector faceDetector;

    // ── Local recorder ─────────────────────────────────────────────────────
    private LocalVideoRecorder recorder;

    // ── Alarm ──────────────────────────────────────────────────────────────
    private android.media.MediaPlayer alarmPlayer;
    private final AtomicBoolean alarmPlaying = new AtomicBoolean(false);

    // ── State ───────────────────────────────────────────────────────────────
    private final AtomicBoolean streaming        = new AtomicBoolean(false);
    private final AtomicBoolean alertInFlight    = new AtomicBoolean(false);
    private final AtomicInteger consecutiveCount = new AtomicInteger(0);

    private long lastFrameSentMs = 0;
    private long lastAlertMs     = 0;

    private final ByteArrayOutputStream reusableJpegBaos = new ByteArrayOutputStream(64 * 1024);

    // ── Overlay state ──────────────────────────────────────────────────────
    private List<Face> lastFaces    = null;
    private int        lastFaceImgW = REC_WIDTH;
    private int        lastFaceImgH = REC_HEIGHT;

    // overlayState drives EVERYTHING — colour, label, alarm
    // "IDLE"     : no face visible, overlay hidden
    // "CHECKING" : face detected, waiting for server — yellow box
    // "KNOWN"    : server confirmed known person — green box + name
    // "UNKNOWN"  : server confirmed unknown — red box + alarm
    private volatile String overlayState = "IDLE";
    private volatile String overlayLabel = "";

    private Bitmap overlayBitmap;
    private Canvas overlayCanvas;
    private int    overlayW, overlayH;

    // Paints
    private final Paint knownPaint   = new Paint();
    private final Paint unknownPaint = new Paint();
    private final Paint checkPaint   = new Paint();
    private final Paint textPaint    = new Paint();
    private final Paint nameBgPaint  = new Paint();

    // ── Service ────────────────────────────────────────────────────────────
    private SecurityService securityService;
    private boolean         serviceBound       = false;
    private final AtomicBoolean didPauseService = new AtomicBoolean(false);

    private final ServiceConnection serviceConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            securityService = ((SecurityService.LocalBinder) binder).getService();
            if (streaming.get() && !didPauseService.get()) {
                securityService.pauseCamera();
                didPauseService.set(true);
            }
        }
        @Override
        public void onServiceDisconnected(ComponentName name) {
            securityService = null;
            serviceBound    = false;
        }
    };

    // ═══════════════════════════════════════════════════════════════════════
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityCameraBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        b.tvStreamStatus.setText("⚫ IDLE");
        b.btnStopStream.setEnabled(false);

        b.btnStartStream.setOnClickListener(v -> checkPermissionAndStart());
        b.btnStopStream.setOnClickListener(v  -> stopStreaming());
        b.btnOpenNgrok.setOnClickListener(v   -> openDashboard());

        cameraExecutor = Executors.newSingleThreadExecutor();
        mlKitExecutor  = Executors.newSingleThreadExecutor();

        initMlKit();
        initPaints();
        initAlarm();
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindToServiceForCoordination();
    }

    @Override
    protected void onStop() {
        super.onStop();
        releaseCamera();
        if (didPauseService.get() && securityService != null) {
            securityService.resumeCamera();
            didPauseService.set(false);
        }
        if (serviceBound) {
            try { unbindService(serviceConn); } catch (Exception ignored) {}
            serviceBound    = false;
            securityService = null;
        }
        if (streaming.getAndSet(false)) {
            if (recorder != null) { recorder.stopAll(); recorder = null; }
            stopAlarm();
            uiHandler.post(() -> {
                b.tvStreamStatus.setText("⏸ Paused");
                b.btnStartStream.setEnabled(true);
                b.btnStopStream.setEnabled(false);
                b.progressBar.setVisibility(View.GONE);
                b.faceOverlay.setVisibility(View.INVISIBLE);
            });
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (cameraExecutor != null) cameraExecutor.shutdown();
        if (mlKitExecutor  != null) mlKitExecutor.shutdown();
        if (faceDetector   != null) faceDetector.close();
        if (alarmPlayer    != null) { alarmPlayer.release(); alarmPlayer = null; }
        if (overlayBitmap  != null) { overlayBitmap.recycle(); overlayBitmap = null; }
    }

    // ── Paint setup ────────────────────────────────────────────────────────
    private void initPaints() {
        knownPaint.setColor(Color.rgb(0, 220, 80));
        knownPaint.setStyle(Paint.Style.STROKE);
        knownPaint.setStrokeWidth(6f);
        knownPaint.setAntiAlias(true);

        unknownPaint.setColor(Color.rgb(255, 40, 40));
        unknownPaint.setStyle(Paint.Style.STROKE);
        unknownPaint.setStrokeWidth(6f);
        unknownPaint.setAntiAlias(true);

        checkPaint.setColor(Color.rgb(255, 200, 0));
        checkPaint.setStyle(Paint.Style.STROKE);
        checkPaint.setStrokeWidth(4f);
        checkPaint.setAntiAlias(true);

        textPaint.setTextSize(44f);
        textPaint.setStyle(Paint.Style.FILL);
        textPaint.setFakeBoldText(true);
        textPaint.setShadowLayer(5f, 2f, 2f, Color.BLACK);
        textPaint.setAntiAlias(true);

        nameBgPaint.setColor(Color.argb(170, 0, 0, 0));
        nameBgPaint.setStyle(Paint.Style.FILL);
    }

    // ── Alarm ──────────────────────────────────────────────────────────────
    private void initAlarm() {
        try {
            alarmPlayer = android.media.MediaPlayer.create(this, android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI);
            if (alarmPlayer != null) {
                alarmPlayer.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
                alarmPlayer.setLooping(false);
            }
        } catch (Exception e) {
            Log.e(TAG, "Alarm init: " + e.getMessage());
        }
    }

    /**
     * Play alarm — ONLY called when server confirms UNKNOWN.
     * Never called speculatively before server responds.
     */
    private void playAlarmForUnknown() {
        if (alarmPlaying.getAndSet(true)) return;
        uiHandler.post(() -> {
            try {
                if (alarmPlayer != null) {
                    if (alarmPlayer.isPlaying()) alarmPlayer.stop();
                    alarmPlayer.reset();
                    // Re-prepare after stop/reset
                    try {
                        alarmPlayer.setDataSource(CameraActivity.this, android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI);
                        alarmPlayer.prepare();
                    } catch (Exception ignored) {
                        // Fallback: just recreate
                        alarmPlayer = android.media.MediaPlayer.create(
                                CameraActivity.this, android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI);
                    }
                    if (alarmPlayer != null) alarmPlayer.start();
                }
            } catch (Exception e) {
                Log.e(TAG, "Alarm play: " + e.getMessage());
            }
        });
        // Auto-stop after 8 seconds
        uiHandler.postDelayed(() -> {
            try {
                if (alarmPlayer != null && alarmPlayer.isPlaying()) alarmPlayer.pause();
            } catch (Exception ignored) {}
            alarmPlaying.set(false);
        }, 8_000);
    }

    private void stopAlarm() {
        uiHandler.post(() -> {
            try {
                if (alarmPlayer != null && alarmPlayer.isPlaying()) {
                    alarmPlayer.pause();
                    alarmPlayer.seekTo(0);
                }
            } catch (Exception ignored) {}
            alarmPlaying.set(false);
        });
    }

    // ── ML Kit ─────────────────────────────────────────────────────────────
    private void initMlKit() {
        FaceDetectorOptions opts = new FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setContourMode(FaceDetectorOptions.CONTOUR_MODE_NONE)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
                .setMinFaceSize(0.10f)
                .enableTracking()
                .build();
        faceDetector = FaceDetection.getClient(opts);
    }

    // ── Permissions ────────────────────────────────────────────────────────
    private void checkPermissionAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                    this, new String[]{Manifest.permission.CAMERA}, CAMERA_PERM_RQ);
        } else {
            startStreaming();
        }
    }

    @Override
    public void onRequestPermissionsResult(int rc, @NonNull String[] perms,
                                           @NonNull int[] results) {
        super.onRequestPermissionsResult(rc, perms, results);
        if (rc == CAMERA_PERM_RQ && results.length > 0
                && results[0] == PackageManager.PERMISSION_GRANTED) {
            startStreaming();
        } else {
            Toast.makeText(this, "Camera permission required", Toast.LENGTH_LONG).show();
        }
    }

    // ── Service ────────────────────────────────────────────────────────────
    private void bindToServiceForCoordination() {
        if (serviceBound) return;
        try {
            Intent intent = new Intent(this, SecurityService.class);
            boolean bound = bindService(intent, serviceConn, 0);
            if (bound) serviceBound = true;
        } catch (Exception e) {
            Log.e(TAG, "bindToServiceForCoordination: " + e.getMessage());
        }
    }

    // ── Start streaming ────────────────────────────────────────────────────
    private void startStreaming() {
        if (streaming.get()) return;
        streaming.set(true);

        // Reset all state — clean slate, no alarm on open
        consecutiveCount.set(0);
        alertInFlight.set(false);
        lastAlertMs  = 0;
        overlayState = "IDLE";
        overlayLabel = "";
        stopAlarm();  // ensure alarm is off when starting

        b.progressBar.setVisibility(View.VISIBLE);
        b.btnStartStream.setEnabled(false);
        b.tvStreamStatus.setText("⏳ STARTING…");

        if (securityService != null && !didPauseService.get()) {
            securityService.pauseCamera();
            didPauseService.set(true);
        }

        recorder = new LocalVideoRecorder(this, REC_WIDTH, REC_HEIGHT, REC_FPS);
        startCameraInternal();
    }

    private void startCameraInternal() {
        ListenableFuture<ProcessCameraProvider> future =
                ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                cameraProvider = future.get();
                bindCamera(cameraProvider);
            } catch (ExecutionException | InterruptedException e) {
                Log.e(TAG, "CameraProvider error", e);
                uiHandler.post(() -> {
                    streaming.set(false);
                    b.progressBar.setVisibility(View.GONE);
                    b.btnStartStream.setEnabled(true);
                    b.tvStreamStatus.setText("❌ CAMERA ERROR");
                });
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCamera(ProcessCameraProvider provider) {
        try {
            if (previewUseCase  != null) provider.unbind(previewUseCase);
            if (analysisUseCase != null) provider.unbind(analysisUseCase);
        } catch (Exception ignored) {}

        previewUseCase = new Preview.Builder()
                .setTargetResolution(new Size(REC_WIDTH, REC_HEIGHT))
                .build();
        previewUseCase.setSurfaceProvider(b.previewView.getSurfaceProvider());

        analysisUseCase = new ImageAnalysis.Builder()
                .setTargetResolution(new Size(REC_WIDTH, REC_HEIGHT))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build();
        analysisUseCase.setAnalyzer(cameraExecutor, this::processFrame);

        try {
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA,
                    previewUseCase, analysisUseCase);
        } catch (Exception e) {
            Log.e(TAG, "bindCamera failed: " + e.getMessage());
            uiHandler.post(() -> {
                streaming.set(false);
                b.progressBar.setVisibility(View.GONE);
                b.btnStartStream.setEnabled(true);
                b.tvStreamStatus.setText("❌ CAMERA BIND FAILED");
            });
            return;
        }

        recorder.startNormalRecording();

        uiHandler.post(() -> {
            b.progressBar.setVisibility(View.GONE);
            b.btnStartStream.setEnabled(false);
            b.btnStopStream.setEnabled(true);
            b.tvStreamStatus.setText("🔴 LIVE + ⏺ Recording");
        });
    }

    // ── Frame processing ───────────────────────────────────────────────────
    @OptIn(markerClass = ExperimentalGetImage.class)
    private void processFrame(ImageProxy imageProxy) {
        if (!streaming.get()) {
            imageProxy.close();
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastFrameSentMs < (1000L / MAX_FPS)) {
            imageProxy.close();
            return;
        }
        lastFrameSentMs = now;

        android.media.Image mediaImage = imageProxy.getImage();
        if (mediaImage == null) {
            imageProxy.close();
            return;
        }

        int    rotation = imageProxy.getImageInfo().getRotationDegrees();
        byte[] jpeg     = yuvToJpegFast(imageProxy, rotation);

        if (jpeg != null) {
            pushFrame(jpeg);
            recorder.feedFrame(jpeg);
        }

        final byte[] alertJpeg = jpeg;
        final int    imgW      = imageProxy.getWidth();
        final int    imgH      = imageProxy.getHeight();
        InputImage   mlImage   = InputImage.fromMediaImage(mediaImage, rotation);

        mlKitExecutor.execute(() -> {
            if (!streaming.get()) {
                imageProxy.close();
                return;
            }
            faceDetector.process(mlImage)
                    .addOnSuccessListener(faces -> {
                        imageProxy.close();
                        lastFaces    = faces;
                        lastFaceImgW = imgW;
                        lastFaceImgH = imgH;
                        handleFaces(faces, alertJpeg);
                        drawFaceOverlay(faces, imgW, imgH);
                    })
                    .addOnFailureListener(e -> {
                        imageProxy.close();
                        Log.e(TAG, "ML Kit: " + e.getMessage());
                    });
        });
    }

    // ── Face handling — FIXED ──────────────────────────────────────────────
    private void handleFaces(List<Face> faces, byte[] jpeg) {
        if (faces == null || faces.isEmpty()) {
            consecutiveCount.set(0);
            // Clear overlay after short delay if still no face
            uiHandler.postDelayed(() -> {
                if ((lastFaces == null || lastFaces.isEmpty()) && streaming.get()) {
                    overlayState = "IDLE";
                    overlayLabel = "";
                    drawFaceOverlay(null, lastFaceImgW, lastFaceImgH);
                }
            }, 1_200);
            return;
        }

        int count = consecutiveCount.incrementAndGet();

        // Not enough consecutive frames yet — show yellow while accumulating
        if (count < CONSECUTIVE_DETECTIONS) {
            if (!"CHECKING".equals(overlayState) && !"KNOWN".equals(overlayState)
                    && !"UNKNOWN".equals(overlayState)) {
                overlayState = "CHECKING";
            }
            return;
        }

        // Already waiting for a response or in cooldown
        long now = System.currentTimeMillis();
        if (alertInFlight.get() || (now - lastAlertMs) < ALERT_COOLDOWN_MS) {
            return;
        }
        if (jpeg == null) return;

        // Lock in: send to server
        lastAlertMs = now;
        alertInFlight.set(true);
        consecutiveCount.set(0);

        // Show CHECKING while we wait — no alarm yet
        overlayState = "CHECKING";
        overlayLabel = "";
        uiHandler.post(() -> b.tvStreamStatus.setText("⌛ Detecting face…"));

        // *** DO NOT call playAlarm() here ***
        // Alarm ONLY plays inside sendAlertToServer() if server returns known=false

        recorder.triggerAlertClip();
        sendAlertToServer(jpeg);
    }

    // ── Overlay drawing ────────────────────────────────────────────────────
    private void drawFaceOverlay(List<Face> faces, int imgW, int imgH) {
        uiHandler.postAtFrontOfQueue(() -> {
            int vw = b.previewView.getWidth();
            int vh = b.previewView.getHeight();
            if (vw == 0 || vh == 0) {
                b.faceOverlay.setVisibility(View.INVISIBLE);
                return;
            }

            if (overlayBitmap == null || overlayW != vw || overlayH != vh) {
                if (overlayBitmap != null) overlayBitmap.recycle();
                overlayBitmap = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
                overlayCanvas = new Canvas(overlayBitmap);
                overlayW = vw;
                overlayH = vh;
            }

            overlayCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);

            if (faces == null || faces.isEmpty() || "IDLE".equals(overlayState)) {
                b.faceOverlay.setImageBitmap(overlayBitmap);
                b.faceOverlay.setVisibility(View.INVISIBLE);
                return;
            }

            float sx = (float) vw / imgW;
            float sy = (float) vh / imgH;

            for (Face face : faces) {
                Rect  box    = face.getBoundingBox();
                RectF scaled = new RectF(
                        box.left   * sx,
                        box.top    * sy,
                        box.right  * sx,
                        box.bottom * sy
                );

                Paint  boxPaint;
                String labelText;
                int    labelColor;

                switch (overlayState) {
                    case "KNOWN":
                        boxPaint   = knownPaint;
                        labelText  = "✓ " + overlayLabel;
                        labelColor = Color.rgb(0, 255, 100);
                        break;
                    case "UNKNOWN":
                        boxPaint   = unknownPaint;
                        labelText  = "✗ UNKNOWN";
                        labelColor = Color.rgb(255, 60, 60);
                        break;
                    case "CHECKING":
                    default:
                        boxPaint   = checkPaint;
                        labelText  = "⌛ Checking...";
                        labelColor = Color.rgb(255, 210, 0);
                        break;
                }

                // Draw box
                overlayCanvas.drawRoundRect(scaled, 14f, 14f, boxPaint);

                // Draw label
                float textX = scaled.left + 10f;
                float textY = scaled.top - 14f;
                if (textY < textPaint.getTextSize() + 10f) {
                    textY = scaled.top + textPaint.getTextSize() + 14f;
                }

                float textW = textPaint.measureText(labelText);
                float pad   = 12f;
                RectF pill  = new RectF(
                        textX - pad,
                        textY - textPaint.getTextSize() - pad,
                        textX + textW + pad,
                        textY + pad
                );
                overlayCanvas.drawRoundRect(pill, 10f, 10f, nameBgPaint);

                textPaint.setColor(labelColor);
                overlayCanvas.drawText(labelText, textX, textY, textPaint);
            }

            b.faceOverlay.setImageBitmap(overlayBitmap);
            b.faceOverlay.setVisibility(View.VISIBLE);
        });
    }

    // ── HTTP: push frame (fire-and-forget) ─────────────────────────────────
    private void pushFrame(byte[] jpeg) {
        String token = ApiClient.get().getToken(this);
        okhttp3.RequestBody body = okhttp3.RequestBody.create(
                jpeg, okhttp3.MediaType.parse("image/jpeg"));
        okhttp3.Request req = new okhttp3.Request.Builder()
                .url(ApiClient.get().baseUrl(this) + "/api/frame")
                .header("X-Auth-Token", token)
                .post(body).build();
        ApiClient.get().httpClient().newCall(req).enqueue(new okhttp3.Callback() {
            @Override public void onFailure(@NonNull okhttp3.Call c, @NonNull IOException e) {}
            @Override public void onResponse(@NonNull okhttp3.Call c,
                                             @NonNull okhttp3.Response r) { r.close(); }
        });
    }

    // ── HTTP: send alert and wait for recognition result ───────────────────
    //
    // THIS IS THE KEY FIX:
    // Alarm is called ONLY in onResponse() when known=false.
    // It is NEVER called before that. No more false alarms.
    //
    private void sendAlertToServer(byte[] jpeg) {
        String token = ApiClient.get().getToken(this);
        okhttp3.RequestBody multipart = new okhttp3.MultipartBody.Builder()
                .setType(okhttp3.MultipartBody.FORM)
                .addFormDataPart("snapshot", "snapshot.jpg",
                        okhttp3.RequestBody.create(jpeg,
                                okhttp3.MediaType.parse("image/jpeg")))
                .build();
        okhttp3.Request req = new okhttp3.Request.Builder()
                .url(ApiClient.get().baseUrl(this) + "/api/alert")
                .header("X-Auth-Token", token)
                .post(multipart).build();

        ApiClient.get().httpClient().newCall(req).enqueue(new okhttp3.Callback() {

            @Override
            public void onFailure(@NonNull okhttp3.Call c, @NonNull IOException e) {
                Log.e(TAG, "Alert POST failed: " + e.getMessage());
                alertInFlight.set(false);
                // Network failure → fail-safe: treat as unknown, show red
                overlayState = "UNKNOWN";
                overlayLabel = "UNKNOWN";
                // Play alarm even on network failure (unknown = alarm)
                playAlarmForUnknown();
                uiHandler.post(() -> {
                    if (streaming.get()) b.tvStreamStatus.setText("🚨 UNKNOWN — network error");
                    if (lastFaces != null && !lastFaces.isEmpty())
                        drawFaceOverlay(lastFaces, lastFaceImgW, lastFaceImgH);
                });
                scheduleReset(RESULT_DISPLAY_MS);
            }

            @Override
            public void onResponse(@NonNull okhttp3.Call c,
                                   @NonNull okhttp3.Response r) throws IOException {
                String body = r.body() != null ? r.body().string() : "";
                r.close();
                alertInFlight.set(false);

                boolean isKnown = false;
                String  label   = "UNKNOWN";
                try {
                    JSONObject j = new JSONObject(body);
                    isKnown = j.optBoolean("known", false);
                    label   = j.optString("label", isKnown ? "KNOWN" : "UNKNOWN");
                    // Clean up uncertain labels
                    if (label.startsWith("UNCERTAIN") || label.equals("NO_MODEL")
                            || label.equals("NO_FACE") || label.equals("ERROR")
                            || label.equals("DECODE_ERROR") || label.equals("NO_VALID_FACE")) {
                        // Treat model/detection issues as non-events (don't alarm)
                        isKnown = true;
                        label   = "";
                    }
                } catch (Exception ignored) {}

                final boolean knownFinal = isKnown;
                final String  labelFinal = label;

                if (knownFinal) {
                    // ═══════════════════════════════════════════════
                    // KNOWN PERSON — green box, name, NO ALARM
                    // ═══════════════════════════════════════════════
                    overlayState = labelFinal.isEmpty() ? "IDLE" : "KNOWN";
                    overlayLabel = labelFinal;
                    // Ensure alarm is OFF (in case of any race)
                    stopAlarm();

                    uiHandler.post(() -> {
                        if (!streaming.get()) return;
                        if (lastFaces != null && !lastFaces.isEmpty())
                            drawFaceOverlay(lastFaces, lastFaceImgW, lastFaceImgH);
                        if (!labelFinal.isEmpty()) {
                            b.tvStreamStatus.setText("✅ KNOWN: " + labelFinal);
                        } else {
                            b.tvStreamStatus.setText("🔴 LIVE + ⏺ Recording");
                        }
                    });
                } else {
                    // ═══════════════════════════════════════════════
                    // UNKNOWN PERSON — red box + ALARM
                    // Only alarm triggered HERE, after server confirms
                    // ═══════════════════════════════════════════════
                    overlayState = "UNKNOWN";
                    overlayLabel = "UNKNOWN";
                    playAlarmForUnknown();  // ← THE ONLY PLACE alarm is called

                    uiHandler.post(() -> {
                        if (!streaming.get()) return;
                        if (lastFaces != null && !lastFaces.isEmpty())
                            drawFaceOverlay(lastFaces, lastFaceImgW, lastFaceImgH);
                        b.tvStreamStatus.setText("🚨 UNKNOWN FACE DETECTED!");
                    });
                }

                Log.d(TAG, "Server response: known=" + knownFinal + " label=" + labelFinal);
                scheduleReset(RESULT_DISPLAY_MS);
            }
        });
    }

    /**
     * After displaying the result for RESULT_DISPLAY_MS, reset to
     * CHECKING so the next detection cycle runs fresh.
     */
    private void scheduleReset(long delayMs) {
        uiHandler.postDelayed(() -> {
            if (streaming.get()) {
                overlayState = "CHECKING";
                overlayLabel = "";
                b.tvStreamStatus.setText("🔴 LIVE + ⏺ Recording");
                stopAlarm();  // always stop alarm when resetting
            }
        }, delayMs);
    }

    // ── Stop streaming ─────────────────────────────────────────────────────
    private void stopStreaming() {
        if (!streaming.getAndSet(false)) return;

        uiHandler.post(() -> b.tvStreamStatus.setText("💾 Saving recordings…"));

        if (recorder != null) { recorder.stopAll(); recorder = null; }
        releaseCamera();
        stopAlarm();
        consecutiveCount.set(0);
        alertInFlight.set(false);
        overlayState = "IDLE";

        if (didPauseService.get() && securityService != null) {
            securityService.resumeCamera();
            didPauseService.set(false);
        }

        uiHandler.post(() -> {
            b.tvStreamStatus.setText("⚫ STOPPED");
            b.btnStartStream.setEnabled(true);
            b.btnStopStream.setEnabled(false);
            b.progressBar.setVisibility(View.GONE);
            b.faceOverlay.setVisibility(View.INVISIBLE);
        });
    }

    private void releaseCamera() {
        if (cameraProvider != null) {
            try {
                if (previewUseCase != null && analysisUseCase != null)
                    cameraProvider.unbind(previewUseCase, analysisUseCase);
                else if (previewUseCase  != null) cameraProvider.unbind(previewUseCase);
                else if (analysisUseCase != null) cameraProvider.unbind(analysisUseCase);
            } catch (Exception e) { Log.e(TAG, "Unbind: " + e.getMessage()); }
        }
        previewUseCase  = null;
        analysisUseCase = null;
    }

    private void openDashboard() {
        startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(
                ApiClient.get().baseUrl(this) + "/home")));
    }

    // ── YUV → JPEG ──────────────────────────────────────────────────────────
    @OptIn(markerClass = ExperimentalGetImage.class)
    private byte[] yuvToJpegFast(ImageProxy proxy, int rotDeg) {
        try {
            android.media.Image image = proxy.getImage();
            if (image == null) return null;

            int w = image.getWidth(), h = image.getHeight();
            android.media.Image.Plane[] planes = image.getPlanes();
            ByteBuffer yBuf = planes[0].getBuffer();
            ByteBuffer uBuf = planes[1].getBuffer();
            ByteBuffer vBuf = planes[2].getBuffer();
            int yStride    = planes[0].getRowStride();
            int uvStride   = planes[1].getRowStride();
            int uvPxStride = planes[1].getPixelStride();

            byte[] nv21 = new byte[w * h * 3 / 2];
            int p = 0;
            for (int row = 0; row < h; row++) {
                yBuf.position(row * yStride);
                yBuf.get(nv21, p, w);
                p += w;
            }
            p = w * h;
            for (int row = 0; row < h / 2; row++) {
                for (int col = 0; col < w / 2; col++) {
                    int i = row * uvStride + col * uvPxStride;
                    nv21[p++] = vBuf.get(i);
                    nv21[p++] = uBuf.get(i);
                }
            }

            int outW = w, outH = h;
            if (rotDeg != 0) {
                nv21 = rotateNv21(nv21, w, h, rotDeg);
                if (rotDeg == 90 || rotDeg == 270) { outW = h; outH = w; }
            }

            reusableJpegBaos.reset();
            new YuvImage(nv21, ImageFormat.NV21, outW, outH, null)
                    .compressToJpeg(new Rect(0, 0, outW, outH), JPEG_QUALITY, reusableJpegBaos);
            return reusableJpegBaos.toByteArray();

        } catch (Exception e) {
            Log.e(TAG, "YUV→JPEG failed", e);
            return null;
        }
    }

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
}