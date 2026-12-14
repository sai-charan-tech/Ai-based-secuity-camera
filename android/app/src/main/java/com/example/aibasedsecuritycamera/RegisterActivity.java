package com.example.aibasedsecuritycamera;

import android.Manifest;
import android.app.DatePickerDialog;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.os.Bundle;
import android.os.Handler;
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

import com.example.aibasedsecuritycamera.databinding.ActivityRegisterBinding;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Calendar;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * RegisterActivity — mirrors the DB schema exactly:
 *
 *   DB column       | source
 *   --------------- | ----------------------------
 *   owner_id        | auto (PK, not sent)
 *   name            | etName
 *   dob             | etDob  (DatePicker → YYYY-MM-DD)
 *   phone           | etPhone
 *   email           | etEmail
 *   sample_status   | hardcoded 'No' by server
 *   registered_time | auto (CURRENT_TIMESTAMP)
 */
public class RegisterActivity extends AppCompatActivity {

    private static final String TAG          = "RegisterActivity";
    private static final int    TOTAL        = 300;
    private static final int    CAM_PERM     = 102;
    private static final int    JPEG_QUALITY = 85;

    private ActivityRegisterBinding b;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    // State
    private int    ownerId    = -1;
    private String ownerName  = "";
    private String ownerPhone = "";
    private String selectedDob = "";   // YYYY-MM-DD stored here

    private final AtomicInteger captureCount   = new AtomicInteger(0);
    private final AtomicBoolean capturing      = new AtomicBoolean(false);
    private final AtomicBoolean uploadInFlight = new AtomicBoolean(false);

    // Camera + ML Kit
    private ProcessCameraProvider cameraProvider;
    private ExecutorService       cameraExecutor;
    private FaceDetector          faceDetector;

    private enum Phase { FORM, CAPTURING, TRAINING, DONE }
    private Phase phase = Phase.FORM;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityRegisterBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        cameraExecutor = Executors.newSingleThreadExecutor();
        initMlKit();
        showPhase(Phase.FORM);

        // Date-of-birth picker — opens calendar on tap
        b.etDob.setFocusable(false);
        b.etDob.setClickable(true);
        b.etDob.setOnClickListener(v -> openDatePicker());

        b.btnRegister.setOnClickListener(v -> {
            if (phase == Phase.DONE) { finish(); return; }
            submitRegistration();
        });

        // CAPTURE SAMPLES — skip re-registration, resolve owner from phone on server
        b.btnCaptureSamples.setOnClickListener(v -> {
            String phone = b.etPhone.getText().toString().trim();
            String name  = b.etName.getText().toString().trim();
            if (phone.isEmpty()) { showError("Enter phone number first."); return; }
            ownerPhone = phone;
            ownerName  = name.isEmpty() ? phone : name;
            ownerId    = -1;
            hideError();
            beginCapture();
        });

        b.btnBack.setOnClickListener(v -> {
            if (phase == Phase.FORM) finish();
            else { stopCapture(); showPhase(Phase.FORM); }
        });
    }

    // ── Date picker ───────────────────────────────────────────────────────────

    private void openDatePicker() {
        Calendar cal = Calendar.getInstance();
        new DatePickerDialog(this, (view, year, month, day) -> {
            // Format to YYYY-MM-DD to match MySQL DATE column
            selectedDob = String.format("%04d-%02d-%02d", year, month + 1, day);
            // Display as DD/MM/YYYY in the field (user-friendly)
            b.etDob.setText(String.format("%02d/%02d/%04d", day, month + 1, year));
        },
                cal.get(Calendar.YEAR) - 25,   // default: 25 years ago
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)).show();
    }

    // ── Phase UI ──────────────────────────────────────────────────────────────

    private void showPhase(Phase p) {
        phase = p;
        switch (p) {
            case FORM:
                b.formCard.setVisibility(View.VISIBLE);
                b.captureCard.setVisibility(View.GONE);
                b.btnRegister.setVisibility(View.VISIBLE);
                b.btnRegister.setText("REGISTER →");
                b.btnRegister.setEnabled(true);
                b.btnCaptureSamples.setVisibility(View.VISIBLE);
                b.progressBar.setVisibility(View.GONE);
                b.tvError.setVisibility(View.GONE);
                break;

            case CAPTURING:
                b.formCard.setVisibility(View.GONE);
                b.captureCard.setVisibility(View.VISIBLE);
                b.btnRegister.setVisibility(View.GONE);
                b.btnCaptureSamples.setVisibility(View.GONE);
                b.progressCapture.setMax(TOTAL);
                b.progressCapture.setProgress(0);
                b.progressCapture.setIndeterminate(false);
                b.tvCaptureCount.setText("0 / " + TOTAL);
                b.tvCaptureStatus.setText("Look at the camera — capturing…");
                break;

            case TRAINING:
                b.tvCaptureStatus.setText("Building face model on server…");
                b.progressCapture.setIndeterminate(true);
                break;

            case DONE:
                b.progressCapture.setIndeterminate(false);
                b.progressCapture.setProgress(TOTAL);
                b.tvCaptureStatus.setText("✅ " + ownerName + " registered!\nFace model trained and active.");
                b.btnRegister.setVisibility(View.VISIBLE);
                b.btnRegister.setText("FINISH");
                break;
        }
    }

    // ── STEP 1: Register ──────────────────────────────────────────────────────

    private void submitRegistration() {
        String name  = b.etName.getText().toString().trim();
        String phone = b.etPhone.getText().toString().trim();
        String email = b.etEmail.getText().toString().trim();
        // dob is stored in selectedDob (YYYY-MM-DD); optional in DB

        if (name.isEmpty() || phone.isEmpty() || email.isEmpty()) {
            showError("Name, phone and email are required."); return;
        }
        ownerName  = name;
        ownerPhone = phone;
        hideError();
        b.btnRegister.setEnabled(false);
        b.progressBar.setVisibility(View.VISIBLE);

        try {
            // Send exactly the columns the server expects:
            // name, dob, phone, email
            JSONObject body = new JSONObject();
            body.put("name",  name);
            body.put("dob",   selectedDob);   // "" → server stores NULL for nullable dob
            body.put("phone", phone);
            body.put("email", email);

            ApiClient.get().postJson(this, "/api/register", body, new okhttp3.Callback() {
                @Override
                public void onFailure(@NonNull okhttp3.Call c, @NonNull IOException e) {
                    uiHandler.post(() -> {
                        b.progressBar.setVisibility(View.GONE);
                        b.btnRegister.setEnabled(true);
                        showError("Network error: " + e.getMessage());
                    });
                }

                @Override
                public void onResponse(@NonNull okhttp3.Call c, @NonNull okhttp3.Response resp)
                        throws IOException {
                    String raw = resp.body() != null ? resp.body().string() : "";
                    resp.close();
                    uiHandler.post(() -> {
                        b.progressBar.setVisibility(View.GONE);
                        try {
                            JSONObject j = new JSONObject(raw);
                            if (j.optBoolean("success")) {
                                ownerId = j.optInt("owner_id", -1);
                                // Omit identity fields from logs.
                                beginCapture();
                            } else {
                                b.btnRegister.setEnabled(true);
                                showError(j.optString("message", "Registration failed"));
                            }
                        } catch (Exception ex) {
                            b.btnRegister.setEnabled(true);
                            showError("Parse error: " + ex.getMessage());
                        }
                    });
                }
            });
        } catch (Exception e) {
            b.progressBar.setVisibility(View.GONE);
            b.btnRegister.setEnabled(true);
            showError("Error: " + e.getMessage());
        }
    }

    // ── STEP 2: Camera + Capture ──────────────────────────────────────────────

    private void beginCapture() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                    this, new String[]{Manifest.permission.CAMERA}, CAM_PERM);
            return;
        }
        showPhase(Phase.CAPTURING);
        capturing.set(true);
        captureCount.set(0);
        uploadInFlight.set(false);

        ListenableFuture<ProcessCameraProvider> future =
                ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                cameraProvider = future.get();
                bindCaptureCamera(cameraProvider);
            } catch (ExecutionException | InterruptedException e) {
                uiHandler.post(() -> showError("Camera init failed: " + e.getMessage()));
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCaptureCamera(ProcessCameraProvider provider) {
        provider.unbindAll();
        Preview preview = new Preview.Builder().build();
        preview.setSurfaceProvider(b.previewCapture.getSurfaceProvider());
        ImageAnalysis analysis = new ImageAnalysis.Builder()
                .setTargetResolution(new Size(640, 480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build();
        analysis.setAnalyzer(cameraExecutor, this::captureFrame);
        provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis);
    }

    @OptIn(markerClass = ExperimentalGetImage.class)
    private void captureFrame(ImageProxy proxy) {
        if (!capturing.get() || uploadInFlight.get()
                || captureCount.get() >= TOTAL
                || proxy.getImage() == null) {
            proxy.close();
            return;
        }
        byte[] jpeg = yuvToJpeg(proxy);
        proxy.close();
        if (jpeg == null) return;

        Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (bmp == null) return;

        faceDetector.process(InputImage.fromBitmap(bmp, 0))
                .addOnSuccessListener(faces -> {
                    bmp.recycle();
                    if (!faces.isEmpty() && !uploadInFlight.get() && captureCount.get() < TOTAL)
                        uploadSample(jpeg);
                })
                .addOnFailureListener(e -> {
                    bmp.recycle();
                    Log.w(TAG, "Face detect failed: " + e.getMessage());
                });
    }

    private void uploadSample(byte[] jpeg) {
        uploadInFlight.set(true);
        int idx = captureCount.get();

        okhttp3.RequestBody imgPart =
                okhttp3.RequestBody.create(jpeg, okhttp3.MediaType.parse("image/jpeg"));

        okhttp3.RequestBody form = new okhttp3.MultipartBody.Builder()
                .setType(okhttp3.MultipartBody.FORM)
                .addFormDataPart("image",    "face_" + idx + ".jpg", imgPart)
                .addFormDataPart("owner_id", String.valueOf(ownerId))
                .addFormDataPart("phone",    ownerPhone)
                .addFormDataPart("count",    String.valueOf(idx))
                .build();

        String token = ApiClient.get().getToken(this);
        okhttp3.Request req = new okhttp3.Request.Builder()
                .url(ApiClient.get().baseUrl(this) + "/api/capture_sample")
                .header("X-Auth-Token", token)
                .post(form)
                .build();

        ApiClient.get().httpClient().newCall(req).enqueue(new okhttp3.Callback() {
            @Override
            public void onFailure(@NonNull okhttp3.Call c, @NonNull IOException e) {
                Log.e(TAG, "Sample upload failed: " + e.getMessage());
                uploadInFlight.set(false);
            }

            @Override
            public void onResponse(@NonNull okhttp3.Call c, @NonNull okhttp3.Response resp)
                    throws IOException {
                String raw  = resp.body() != null ? resp.body().string() : "";
                int    code = resp.code();
                resp.close();
                uploadInFlight.set(false);

                if (code != 200) {
                    Log.e(TAG, "Server rejected sample " + idx + ": HTTP " + code + " " + raw);
                    return;
                }
                try {
                    if (!new JSONObject(raw).optBoolean("success")) {
                        Log.w(TAG, "Sample not saved: " + new JSONObject(raw).optString("message"));
                        return;
                    }
                } catch (Exception ex) {
                    Log.w(TAG, "Response parse error: " + ex.getMessage());
                }

                int count = captureCount.incrementAndGet();
                Log.d(TAG, "Sample " + count + "/" + TOTAL + " saved");
                uiHandler.post(() -> {
                    b.progressCapture.setProgress(count);
                    b.tvCaptureCount.setText(count + " / " + TOTAL);
                    if (count < TOTAL)
                        b.tvCaptureStatus.setText(count + "/" + TOTAL + " captured — keep looking at camera");
                });

                if (count >= TOTAL) {
                    capturing.set(false);
                    if (cameraProvider != null) uiHandler.post(() -> cameraProvider.unbindAll());
                    uiHandler.post(() -> showPhase(Phase.TRAINING));
                    trainModel();
                }
            }
        });
    }

    // ── STEP 3: Train ─────────────────────────────────────────────────────────

    private void trainModel() {
        try {
            JSONObject body = new JSONObject();
            body.put("phone", ownerPhone);

            ApiClient.get().postJson(this, "/api/train", body, new okhttp3.Callback() {
                @Override
                public void onFailure(@NonNull okhttp3.Call c, @NonNull IOException e) {
                    uiHandler.post(() -> showError("Training failed: " + e.getMessage()));
                }

                @Override
                public void onResponse(@NonNull okhttp3.Call c, @NonNull okhttp3.Response resp)
                        throws IOException {
                    String raw = resp.body() != null ? resp.body().string() : "";
                    resp.close();
                    uiHandler.post(() -> {
                        try {
                            JSONObject j = new JSONObject(raw);
                            if (j.optBoolean("success")) {
                                showPhase(Phase.DONE);
                                Toast.makeText(RegisterActivity.this,
                                        "✅ " + ownerName + " registered & trained!",
                                        Toast.LENGTH_LONG).show();
                            } else {
                                showError("Training: " + j.optString("message"));
                            }
                        } catch (Exception ex) {
                            showError("Train response error: " + ex.getMessage());
                        }
                    });
                }
            });
        } catch (Exception e) {
            showError("Train request error: " + e.getMessage());
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void initMlKit() {
        faceDetector = FaceDetection.getClient(new FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setMinFaceSize(0.15f)
                .build());
    }

    private void stopCapture() {
        capturing.set(false);
        if (cameraProvider != null) cameraProvider.unbindAll();
    }

    private void showError(String msg) {
        b.tvError.setVisibility(View.VISIBLE);
        b.tvError.setText(msg);
    }

    private void hideError() {
        b.tvError.setVisibility(View.GONE);
    }

    @OptIn(markerClass = ExperimentalGetImage.class)
    private byte[] yuvToJpeg(ImageProxy proxy) {
        try {
            android.media.Image image = proxy.getImage();
            if (image == null) return null;
            int width  = image.getWidth();
            int height = image.getHeight();
            android.media.Image.Plane[] planes = image.getPlanes();
            ByteBuffer yBuf  = planes[0].getBuffer();
            ByteBuffer uBuf  = planes[1].getBuffer();
            ByteBuffer vBuf  = planes[2].getBuffer();
            int yRowStride    = planes[0].getRowStride();
            int uvRowStride   = planes[1].getRowStride();
            int uvPixelStride = planes[1].getPixelStride();
            byte[] nv21 = new byte[width * height + 2 * (width / 2) * (height / 2)];
            int yPos = 0;
            for (int row = 0; row < height; row++) {
                yBuf.position(row * yRowStride);
                yBuf.get(nv21, yPos, width);
                yPos += width;
            }
            int uvPos = width * height;
            for (int row = 0; row < height / 2; row++) {
                for (int col = 0; col < width / 2; col++) {
                    int uvIdx = row * uvRowStride + col * uvPixelStride;
                    nv21[uvPos++] = vBuf.get(uvIdx);
                    nv21[uvPos++] = uBuf.get(uvIdx);
                }
            }
            YuvImage yuv = new YuvImage(nv21, ImageFormat.NV21, width, height, null);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            yuv.compressToJpeg(new Rect(0, 0, width, height), JPEG_QUALITY, baos);
            byte[] rawJpeg = baos.toByteArray();
            int rot = proxy.getImageInfo().getRotationDegrees();
            if (rot == 0) return rawJpeg;
            Bitmap bmp = BitmapFactory.decodeByteArray(rawJpeg, 0, rawJpeg.length);
            if (bmp == null) return rawJpeg;
            Matrix m = new Matrix();
            m.postRotate(rot);
            Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            bmp.recycle();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            rotated.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out);
            rotated.recycle();
            return out.toByteArray();
        } catch (Exception e) {
            Log.e(TAG, "yuvToJpeg error", e);
            return null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int rq, @NonNull String[] p, @NonNull int[] r) {
        super.onRequestPermissionsResult(rq, p, r);
        if (rq == CAM_PERM && r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED)
            beginCapture();
        else
            Toast.makeText(this, "Camera permission required", Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopCapture();
        if (cameraExecutor != null) cameraExecutor.shutdown();
        if (faceDetector   != null) faceDetector.close();
    }
}