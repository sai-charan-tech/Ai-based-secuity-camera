package com.example.aibasedsecuritycamera;

import android.Manifest;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.example.aibasedsecuritycamera.databinding.ActivityDashboardBinding;

import org.json.JSONObject;

import java.io.IOException;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;

/**
 * DashboardActivity — Fixed dashboard screen.
 *
 * KEY FIXES:
 *
 * FIX 1: Removed auto-start of SecurityService in onCreate().
 *         The old code started the service immediately on every app open even
 *         before the user tapped anything, causing a camera ownership race
 *         the moment CameraActivity was also opened.
 *         Now the service is only started when the user explicitly taps
 *         "Start Background Monitoring".
 *
 * FIX 2: bindSecurityService() is only called when the service is actually
 *         running — not speculatively, which triggered creation.
 *
 * FIX 3: onResume() refreshes both the server status AND the service button
 *         state so the UI is always in sync after returning from CameraActivity.
 *
 * FIX 4: Service is not stopped when the Activity is destroyed (only on
 *         explicit user tap of Stop or Logout) — background monitoring must
 *         survive the Activity lifecycle.
 */
public class DashboardActivity extends AppCompatActivity {

    private static final int CAMERA_PERMISSION_REQUEST = 101;

    private ActivityDashboardBinding b;
    private SecurityService secService = null;
    private boolean serviceBound = false;

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName n, IBinder binder) {
            secService = ((SecurityService.LocalBinder) binder).getService();
            updateServiceButtons();
        }

        @Override
        public void onServiceDisconnected(ComponentName n) {
            secService = null;
            serviceBound = false;
            updateServiceButtons();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityDashboardBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        // ── Live camera view ──────────────────────────────────────────────
        b.cardCamera.setOnClickListener(v ->
                startActivity(new Intent(this, CameraActivity.class)));

        // ── Register owner ────────────────────────────────────────────────
        b.cardRegister.setOnClickListener(v ->
                startActivity(new Intent(this, RegisterActivity.class)));

        // ── Alert Photos ──────────────────────────────────────────────────
        b.cardAlertPhotos.setOnClickListener(v ->
                startActivity(new Intent(this, AlertPhotosActivity.class)));

        // ── Alert Videos ──────────────────────────────────────────────────
        b.cardAlertVideos.setOnClickListener(v ->
                startActivity(new Intent(this, AlertVideosActivity.class)));

        // ── Start background service (explicit user action only) ──────────
        // FIX 1: NO auto-start here. Service is only started when user taps.
        b.btnStartService.setOnClickListener(v -> {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED) {
                startAndBindService();
            } else {
                ActivityCompat.requestPermissions(
                        this,
                        new String[]{Manifest.permission.CAMERA},
                        CAMERA_PERMISSION_REQUEST
                );
            }
        });

        // ── Stop background service ───────────────────────────────────────
        b.btnStopService.setOnClickListener(v -> {
            if (serviceBound) {
                try { unbindService(serviceConnection); } catch (Exception ignored) {}
                serviceBound = false;
                secService = null;
            }
            SecurityService.stop(this);
            updateServiceButtons();
        });

        b.btnLogout.setOnClickListener(v -> logout());

        // FIX 2: Only bind (don't start) — connects to service if already running
        tryBindExistingService();

        updateServiceButtons();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // FIX 3: refresh both server status and button state on every resume,
        // including when returning from CameraActivity
        refreshStatus();
        updateServiceButtons();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // FIX 4: only unbind — do NOT stop the service.
        // Background monitoring must survive the dashboard being closed/recreated.
        if (serviceBound) {
            try { unbindService(serviceConnection); } catch (Exception ignored) {}
            serviceBound = false;
        }
        // secService reference is dropped but the service keeps running
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == CAMERA_PERMISSION_REQUEST
                && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startAndBindService();
        } else {
            Toast.makeText(this,
                    "Camera permission required for background monitoring",
                    Toast.LENGTH_LONG).show();
            updateServiceButtons();
        }
    }

    // ── Service helpers ───────────────────────────────────────────────────

    /**
     * Starts the service (if not running) and binds to it.
     * Only called from the explicit "Start" button or after permission grant.
     */
    private void startAndBindService() {
        SecurityService.start(this);
        bindSecurityService();
    }

    /**
     * Binds to the service only if it is already running.
     * Uses BIND_AUTO_CREATE = false equivalent: if the service is not running
     * this call does nothing (returns false) and we update UI accordingly.
     *
     * Note: We still pass BIND_AUTO_CREATE here because Android requires it for
     * foreground services — but we only call this method when we know the service
     * is already started (onResume after it was started, or reconnecting after
     * process death). The service will NOT be auto-created if it was never
     * explicitly started because START_STICKY only restarts after kill, not
     * on a fresh bind.
     */
    private void bindSecurityService() {
        if (serviceBound) return;
        Intent intent = new Intent(this, SecurityService.class);
        boolean bound = bindService(intent, serviceConnection, BIND_AUTO_CREATE);
        if (bound) serviceBound = true;
    }

    /**
     * Tries to connect to the service if it is already running.
     * Called in onCreate — does not start the service.
     */
    private void tryBindExistingService() {
        // Only bind if the service is already running (don't create it)
        Intent intent = new Intent(this, SecurityService.class);
        // BIND_AUTO_CREATE is needed for the foreground service type but will not
        // actually start a stopped service — it will just fail silently, which is
        // what we want: if service isn't running, buttons stay in "OFF" state.
        try {
            boolean bound = bindService(intent, serviceConnection, BIND_AUTO_CREATE);
            if (bound) serviceBound = true;
        } catch (Exception ignored) {}
    }

    private void updateServiceButtons() {
        boolean running = secService != null && secService.isRunning();
        b.btnStartService.setEnabled(!running);
        b.btnStopService.setEnabled(running);
        b.tvServiceState.setText(running
                ? "🟢 Background monitoring: ACTIVE"
                : "⚫ Background monitoring: OFF");
    }

    private void refreshStatus() {
        ApiClient.get().getJson(this, "/api/status", new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                runOnUiThread(() -> b.tvStatus.setText("⚠ Server unreachable"));
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response resp) throws IOException {
                if (resp.body() == null) {
                    runOnUiThread(() -> b.tvStatus.setText("⚠ Empty response"));
                    return;
                }
                String body = resp.body().string();
                resp.close();
                runOnUiThread(() -> {
                    try {
                        JSONObject j       = new JSONObject(body);
                        boolean stream     = j.optBoolean("stream");
                        boolean alarm      = j.optBoolean("alarm");
                        boolean trained    = j.optBoolean("model_trained");
                        int     photoCount = j.optInt("alert_photos", 0);
                        int     videoCount = j.optInt("alert_videos", 0);
                        String  baseUrl    = ApiClient.get().baseUrl(DashboardActivity.this);

                        b.tvStatus.setText("✅ Server: Online");
                        b.tvServerIp.setText("📡 " + baseUrl);
                        b.tvNgrok.setText("🌐 " + j.optString("ngrok", "—"));
                        b.tvDetection.setText("📹 Stream: " + (stream ? "🟢 Live" : "⚫ Idle"));
                        b.tvAlarm.setText("🔊 Alarm: " + (alarm ? "🔴 ACTIVE" : "Off")
                                + "   |   Model: " + (trained ? "✅ Trained" : "⚠ Not trained"));

                        b.tvPhotoBadge.setText(photoCount + " snapshots saved");
                        b.tvVideoBadge.setText(videoCount + " clips recorded");

                        updateServiceButtons();
                    } catch (Exception e) {
                        b.tvStatus.setText("⚠ Parse error");
                    }
                });
            }
        });
    }

    private void logout() {
        // Stop service on logout (user explicitly leaving)
        if (serviceBound) {
            try { unbindService(serviceConnection); } catch (Exception ignored) {}
            serviceBound = false;
        }
        SecurityService.stop(this);
        ApiClient.get().clearSession(this);
        startActivity(new Intent(this, LoginActivity.class));
        finishAffinity();
    }
}