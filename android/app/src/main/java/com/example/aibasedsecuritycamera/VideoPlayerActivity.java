package com.example.aibasedsecuritycamera;
import androidx.annotation.NonNull;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * VideoPlayerActivity — Plays alert video clips with full portrait/landscape support.
 *
 * FIX 1 (landscape alignment):
 *   The root problem was that the SurfaceView had fixed dimensions and the
 *   controls overlay didn't adapt to orientation changes. The fixes are:
 *
 *   a) Add android:configChanges="orientation|screenSize|screenLayout"
 *      to this Activity's <activity> tag in AndroidManifest.xml so the
 *      Activity handles rotation itself instead of being recreated.
 *      (This prevents MediaPlayer from being torn down on rotate.)
 *
 *   b) In onConfigurationChanged(), call adjustLayoutForOrientation() which:
 *      - In landscape: makes the SurfaceView fill the whole screen and hides
 *        the title/timestamp bar so video occupies all available space.
 *      - In portrait: restores normal layout with title bar visible.
 *
 *   c) After layout changes, call resizeSurfaceToFitVideo() which computes
 *      the correct SurfaceView dimensions to maintain the video's aspect
 *      ratio in the available space (letterbox/pillarbox as needed).
 *      Without this the video either stretches or gets cut off.
 *
 *   d) The controls (seekbar, buttons) are in a separate overlay container
 *      that's always shown — they don't move with the surface.
 *
 * FIX 2 (existing fixes retained): AtomicBoolean for thread safety, surface
 *   lifecycle management, reset() before release(), progress updater safety.
 */
public class VideoPlayerActivity extends AppCompatActivity implements SurfaceHolder.Callback {

    private SurfaceView  surfaceView;
    private ProgressBar  progressBar;
    private TextView     tvTitle, tvTimestamp, tvPosition, tvDuration;
    private ImageButton  btnPlayPause, btnClose, btnRotate;
    private SeekBar      seekBar;
    private View         titleBar;       // the top bar containing title + timestamp
    private View         controlsBar;   // the bottom controls bar

    private MediaPlayer  player;
    private ScheduledExecutorService scheduler;

    private final AtomicBoolean isPrepared   = new AtomicBoolean(false);
    private volatile boolean    surfaceReady = false;

    // FIX: Track video dimensions so we can letterbox correctly on rotation.
    private int videoWidth  = 0;
    private int videoHeight = 0;

    private String videoUrl;
    private String title;
    private String timestamp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // FIX: Keep screen on while video is playing.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        setContentView(R.layout.activity_video_player);

        videoUrl  = getIntent().getStringExtra("url");
        title     = getIntent().getStringExtra("title");
        timestamp = getIntent().getStringExtra("timestamp");

        bindViews();
        setupListeners();

        if (tvTitle     != null) tvTitle.setText(title     != null ? title     : "Alert Video");
        if (tvTimestamp != null) tvTimestamp.setText(timestamp != null ? timestamp : "");

        surfaceView.getHolder().addCallback(this);

        // Apply initial layout for current orientation
        adjustLayoutForOrientation(getResources().getConfiguration().orientation);
    }

    private void bindViews() {
        surfaceView  = findViewById(R.id.surfaceView);
        progressBar  = findViewById(R.id.progressBar);
        tvTitle      = findViewById(R.id.tvTitle);
        tvTimestamp  = findViewById(R.id.tvTimestamp);
        tvPosition   = findViewById(R.id.tvPosition);
        tvDuration   = findViewById(R.id.tvDuration);
        btnPlayPause = findViewById(R.id.btnPlayPause);
        btnClose     = findViewById(R.id.btnClose);
        btnRotate    = findViewById(R.id.btnRotate);   // optional rotate button
        seekBar      = findViewById(R.id.seekBar);
        titleBar     = findViewById(R.id.titleBar);
        controlsBar  = findViewById(R.id.controlsBar);
    }

    private void setupListeners() {
        if (btnClose != null) {
            btnClose.setOnClickListener(v -> finish());
        }

        // FIX: Optional rotate toggle button — lets user manually lock rotation.
        if (btnRotate != null) {
            btnRotate.setOnClickListener(v -> {
                int current = getRequestedOrientation();
                if (current == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        || getResources().getConfiguration().orientation
                        == Configuration.ORIENTATION_LANDSCAPE) {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                } else {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                }
            });
        }

        if (btnPlayPause != null) {
            btnPlayPause.setOnClickListener(v -> {
                if (player == null || !isPrepared.get()) return;
                try {
                    if (player.isPlaying()) {
                        player.pause();
                        btnPlayPause.setImageResource(android.R.drawable.ic_media_play);
                    } else {
                        player.start();
                        btnPlayPause.setImageResource(android.R.drawable.ic_media_pause);
                    }
                } catch (IllegalStateException ignored) {}
            });
        }

        if (seekBar != null) {
            seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                    if (fromUser && player != null && isPrepared.get()) {
                        try {
                            player.seekTo(progress);
                            if (tvPosition != null) tvPosition.setText(formatTime(progress));
                        } catch (IllegalStateException ignored) {}
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar sb) {}
                @Override public void onStopTrackingTouch(SeekBar sb) {}
            });
        }
    }

    // ── Orientation handling ───────────────────────────────────────────────────

    /**
     * FIX: Called both in onCreate and in onConfigurationChanged.
     * Adjusts which UI elements are visible and triggers a surface resize.
     */
    private void adjustLayoutForOrientation(int orientation) {
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            // Landscape: hide title bar to maximise video area, use full screen.
            if (titleBar != null) titleBar.setVisibility(View.GONE);
            // Make controls semi-transparent overlay — they stay visible.
            if (controlsBar != null) controlsBar.setAlpha(0.85f);
        } else {
            // Portrait: show title bar normally.
            if (titleBar != null) titleBar.setVisibility(View.VISIBLE);
            if (controlsBar != null) controlsBar.setAlpha(1.0f);
        }

        // FIX: Post the resize so it runs after the layout pass completes.
        if (surfaceView != null) {
            surfaceView.post(this::resizeSurfaceToFitVideo);
        }
    }

    /**
     * FIX: Resizes the SurfaceView to maintain the video's aspect ratio
     * within the available parent space (letterbox in landscape, pillarbox
     * in portrait if video is wider than screen).
     *
     * Without this, the SurfaceView either uses fixed XML dimensions (wrong
     * in landscape) or MATCH_PARENT which stretches the video.
     */
    private void resizeSurfaceToFitVideo() {
        if (surfaceView == null) return;

        ViewGroup parent = (ViewGroup) surfaceView.getParent();
        if (parent == null) return;

        int parentW = parent.getWidth();
        int parentH = parent.getHeight();

        // Subtract controls bar height in portrait (it's below the video).
        // In landscape the controls overlay so we use full height.
        boolean landscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;

        if (controlsBar != null && !landscape) {
            parentH -= controlsBar.getHeight();
        }
        if (titleBar != null && titleBar.getVisibility() == View.VISIBLE) {
            parentH -= titleBar.getHeight();
        }

        if (parentW <= 0 || parentH <= 0) return;

        int targetW, targetH;

        if (videoWidth > 0 && videoHeight > 0) {
            // FIX: Compute letterboxed dimensions preserving aspect ratio.
            float videoAspect  = (float) videoWidth / videoHeight;
            float parentAspect = (float) parentW / parentH;

            if (videoAspect > parentAspect) {
                // Video wider than parent — fit width, letterbox top/bottom.
                targetW = parentW;
                targetH = (int) (parentW / videoAspect);
            } else {
                // Video taller than parent — fit height, pillarbox left/right.
                targetH = parentH;
                targetW = (int) (parentH * videoAspect);
            }
        } else {
            // Video dimensions unknown yet — fill parent.
            targetW = parentW;
            targetH = parentH;
        }

        ViewGroup.LayoutParams lp = surfaceView.getLayoutParams();
        if (lp == null) lp = new ViewGroup.LayoutParams(targetW, targetH);
        lp.width  = targetW;
        lp.height = targetH;
        surfaceView.setLayoutParams(lp);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // FIX: Handle orientation change without recreating the activity.
        // MediaPlayer keeps running; we just adjust the layout.
        adjustLayoutForOrientation(newConfig.orientation);
    }

    // ── SurfaceHolder.Callback ────────────────────────────────────────────────

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        if (videoUrl == null) { finish(); return; }
        surfaceReady = true;
        if (player == null) {
            initPlayer(holder);
        } else if (isPrepared.get()) {
            // FIX: Re-attach after surface re-creation (e.g. came back from
            // another app while in landscape). Without this the video goes black.
            try { player.setDisplay(holder); } catch (IllegalStateException ignored) {}
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder h, int f, int w, int ht) {
        if (player != null && isPrepared.get()) {
            try { player.setDisplay(h); } catch (IllegalStateException ignored) {}
        }
        // FIX: Re-apply aspect ratio resize when surface dimensions change.
        resizeSurfaceToFitVideo();
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder h) {
        surfaceReady = false;
        if (player != null && isPrepared.get()) {
            try {
                if (player.isPlaying()) player.pause();
                player.setDisplay(null);
                if (btnPlayPause != null) {
                    btnPlayPause.setImageResource(android.R.drawable.ic_media_play);
                }
            } catch (IllegalStateException ignored) {}
        }
    }

    // ── MediaPlayer ───────────────────────────────────────────────────────────

    private void initPlayer(SurfaceHolder holder) {
        if (progressBar  != null) progressBar.setVisibility(View.VISIBLE);
        if (btnPlayPause != null) btnPlayPause.setEnabled(false);

        player = new MediaPlayer();
        player.setDisplay(holder);

        try {
            if (!videoUrl.startsWith(ApiClient.get().baseUrl(this) + "/api/alerts/videos/")) {
                throw new java.io.IOException("Unexpected media origin");
            }
            player.setDataSource(this, Uri.parse(videoUrl), java.util.Collections.singletonMap(
                    "X-Auth-Token", ApiClient.get().getToken(this)));
        } catch (Exception e) {
            Toast.makeText(this, "Cannot open video: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
            if (progressBar != null) progressBar.setVisibility(View.GONE);
            return;
        }

        player.setOnVideoSizeChangedListener((mp, width, height) -> {
            // FIX: Capture video dimensions as soon as MediaPlayer reports them
            // so resizeSurfaceToFitVideo() can compute the correct aspect ratio.
            if (width > 0 && height > 0) {
                videoWidth  = width;
                videoHeight = height;
                runOnUiThread(this::resizeSurfaceToFitVideo);
            }
        });

        player.setOnPreparedListener(mp -> {
            isPrepared.set(true);
            if (progressBar  != null) progressBar.setVisibility(View.GONE);
            if (btnPlayPause != null) btnPlayPause.setEnabled(true);

            // FIX: Get video dimensions from MediaPlayer if the
            // OnVideoSizeChangedListener hasn't fired yet.
            if (videoWidth == 0) {
                videoWidth  = mp.getVideoWidth();
                videoHeight = mp.getVideoHeight();
            }
            resizeSurfaceToFitVideo();

            int duration = mp.getDuration();
            if (seekBar    != null) seekBar.setMax(duration);
            if (tvDuration != null) tvDuration.setText(formatTime(duration));
            if (tvPosition != null) tvPosition.setText("00:00");

            if (!surfaceReady) return;

            mp.start();
            if (btnPlayPause != null) {
                btnPlayPause.setImageResource(android.R.drawable.ic_media_pause);
            }
            startProgressUpdater();
        });

        player.setOnCompletionListener(mp -> {
            if (btnPlayPause != null) {
                btnPlayPause.setImageResource(android.R.drawable.ic_media_play);
            }
            stopProgressUpdater();
            if (seekBar    != null) seekBar.setProgress(seekBar.getMax());
            if (tvPosition != null) tvPosition.setText(tvDuration != null
                    ? tvDuration.getText() : "");
        });

        player.setOnErrorListener((mp, what, extra) -> {
            if (progressBar != null) progressBar.setVisibility(View.GONE);
            isPrepared.set(false);
            String msg = (extra == -2147483648)
                    ? "Unsupported video format"
                    : "Playback error (" + what + "/" + extra + ")";
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            return true;
        });

        player.prepareAsync();
    }

    private void startProgressUpdater() {
        stopProgressUpdater();
        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleAtFixedRate(() -> {
            final MediaPlayer mp = player;
            if (mp == null || !isPrepared.get()) return;
            try {
                if (!mp.isPlaying()) return;
                final int pos = mp.getCurrentPosition();
                runOnUiThread(() -> {
                    if (seekBar    != null) seekBar.setProgress(pos);
                    if (tvPosition != null) tvPosition.setText(formatTime(pos));
                });
            } catch (IllegalStateException ignored) {}
        }, 0, 500, TimeUnit.MILLISECONDS);
    }

    private void stopProgressUpdater() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    private void releasePlayer() {
        stopProgressUpdater();
        isPrepared.set(false);
        if (player != null) {
            try {
                if (player.isPlaying()) player.stop();
            } catch (IllegalStateException ignored) {}
            player.reset();
            player.release();
            player = null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        releasePlayer();
    }

    private String formatTime(int ms) {
        int total = ms / 1000;
        int min   = total / 60;
        int sec   = total % 60;
        return String.format(Locale.getDefault(), "%02d:%02d", min, sec);
    }
}