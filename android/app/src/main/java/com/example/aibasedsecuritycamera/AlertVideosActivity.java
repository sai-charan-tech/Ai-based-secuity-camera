package com.example.aibasedsecuritycamera;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Environment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;

public class AlertVideosActivity extends AppCompatActivity {

    // ── Model ────────────────────────────────────────────────────────────────
    static class VideoItem {
        String filename;
        String timestamp;
        String url;
        String sizeMb;
        String duration;

        VideoItem(String filename, String timestamp,
                  String url, String sizeMb, String duration) {
            this.filename  = filename;
            this.timestamp = timestamp;
            this.url       = url;
            this.sizeMb    = sizeMb;
            this.duration  = duration;
        }
    }

    // ── Fields ───────────────────────────────────────────────────────────────
    private RecyclerView recyclerVideos;
    private ProgressBar  progressBar;
    private View         layoutEmpty;
    private TextView     tvVideoCount;
    private TextView     tvTotalVideos;
    private TextView     tvTotalSize;
    private TextView     tvLastVideo;
    private TextView     tvRecBadge;

    private final List<VideoItem> videoList = new ArrayList<>();
    private VideoAdapter adapter;
    private boolean sortNewest = true;

    // ── Lifecycle ─────────────────────────────────────────────────────────────
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_alert_videos);

        bindViews();
        setupRecycler();
        setupListeners();
        loadVideos();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadVideos();
    }

    // ── UI Setup ─────────────────────────────────────────────────────────────
    private void bindViews() {
        recyclerVideos = findViewById(R.id.recyclerVideos);
        progressBar    = findViewById(R.id.progressBar);
        layoutEmpty    = findViewById(R.id.layoutEmpty);
        tvVideoCount   = findViewById(R.id.tvVideoCount);
        tvTotalVideos  = findViewById(R.id.tvTotalVideos);
        tvTotalSize    = findViewById(R.id.tvTotalSize);
        tvLastVideo    = findViewById(R.id.tvLastVideo);
        tvRecBadge     = findViewById(R.id.tvRecBadge);
    }

    private void setupRecycler() {
        adapter = new VideoAdapter(videoList);
        recyclerVideos.setLayoutManager(new LinearLayoutManager(this));
        recyclerVideos.setAdapter(adapter);
    }

    private void setupListeners() {
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> loadVideos());

        findViewById(R.id.btnSortNewest).setOnClickListener(v -> {
            sortNewest = true;
            applySort();
            updateSortButtonStyles();
        });

        findViewById(R.id.btnSortOldest).setOnClickListener(v -> {
            sortNewest = false;
            applySort();
            updateSortButtonStyles();
        });

        findViewById(R.id.btnDeleteAll).setOnClickListener(v ->
                new AlertDialog.Builder(this)
                        .setTitle("Delete All Videos")
                        .setMessage("This will permanently remove all alert video clips. Continue?")
                        .setPositiveButton("DELETE", (d, w) -> deleteAllVideos())
                        .setNegativeButton("Cancel", null)
                        .show()
        );
    }

    private void updateSortButtonStyles() {
        TextView btnNewest = findViewById(R.id.btnSortNewest);
        TextView btnOldest = findViewById(R.id.btnSortOldest);
        btnNewest.setTextColor(sortNewest
                ? getColor(R.color.red_hot) : getColor(R.color.text_dim));
        btnOldest.setTextColor(!sortNewest
                ? getColor(R.color.red_hot) : getColor(R.color.text_dim));
    }

    // ── Data ─────────────────────────────────────────────────────────────────
    private void loadVideos() {
        showLoading(true);
        ApiClient.get().getJson(this, "/api/alerts/videos", new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                runOnUiThread(() -> {
                    showLoading(false);
                    Toast.makeText(AlertVideosActivity.this,
                            "Failed to load videos", Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response resp) throws IOException {
                if (resp.body() == null) { runOnUiThread(() -> showLoading(false)); return; }
                String body = resp.body().string();
                resp.close();
                runOnUiThread(() -> {
                    showLoading(false);
                    parseAndDisplayVideos(body);
                });
            }
        });
    }

    private void parseAndDisplayVideos(String json) {
        try {
            JSONObject obj    = new JSONObject(json);
            JSONArray  videos = obj.getJSONArray("videos");

            videoList.clear();
            for (int i = 0; i < videos.length(); i++) {
                JSONObject v = videos.getJSONObject(i);
                videoList.add(new VideoItem(
                        v.getString("filename"),
                        v.getString("timestamp"),
                        v.getString("url"),
                        v.optString("size_mb", "?"),
                        v.optString("duration", "~8s")
                ));
            }

            applySort();
            updateStats();
        } catch (Exception e) {
            Toast.makeText(this, "Parse error: " + e.getMessage(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void applySort() {
        if (sortNewest) {
            Collections.sort(videoList,
                    (a, b) -> b.timestamp.compareTo(a.timestamp));
        } else {
            Collections.sort(videoList,
                    (a, b) -> a.timestamp.compareTo(b.timestamp));
        }
        adapter.notifyDataSetChanged();

        boolean empty = videoList.isEmpty();
        layoutEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        recyclerVideos.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void updateStats() {
        int total = videoList.size();
        tvTotalVideos.setText(String.valueOf(total));
        tvVideoCount.setText(total + " alert clips found");

        double sum = 0;
        for (VideoItem v : videoList) {
            try { sum += Double.parseDouble(v.sizeMb); } catch (Exception ignored) {}
        }
        tvTotalSize.setText(String.format(java.util.Locale.getDefault(),
                "%.1f MB", sum));

        if (!videoList.isEmpty()) {
            String latest = videoList.get(0).timestamp;
            tvLastVideo.setText(latest.length() >= 16
                    ? latest.substring(11, 16) : latest);
        } else {
            tvLastVideo.setText("--:--");
        }
    }

    private void showLoading(boolean show) {
        progressBar.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    // ── Delete all ────────────────────────────────────────────────────────────
    private void deleteAllVideos() {
        ApiClient.get().deleteJson(this, "/api/alerts/videos/all", new Callback() {
            @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {
                runOnUiThread(() ->
                        Toast.makeText(AlertVideosActivity.this,
                                "Delete failed", Toast.LENGTH_SHORT).show());
            }
            @Override public void onResponse(@NonNull Call c, @NonNull Response r) {
                r.close();
                runOnUiThread(() -> {
                    videoList.clear();
                    adapter.notifyDataSetChanged();
                    updateStats();
                    layoutEmpty.setVisibility(View.VISIBLE);
                    recyclerVideos.setVisibility(View.GONE);
                    Toast.makeText(AlertVideosActivity.this,
                            "All videos deleted", Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    // ─────────────────────────────────────────────────────────────────────────
    // RecyclerView Adapter
    // ─────────────────────────────────────────────────────────────────────────
    class VideoAdapter extends RecyclerView.Adapter<VideoAdapter.VH> {

        private final List<VideoItem> items;

        VideoAdapter(List<VideoItem> items) { this.items = items; }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_alert_video, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            VideoItem item = items.get(pos);

            h.tvTimestamp.setText(item.timestamp);
            h.tvFileName.setText(item.filename);
            h.tvFileSize.setText(item.sizeMb + " MB");
            h.tvDuration.setText(item.duration);

            h.imgThumbnail.setBackgroundColor(Color.parseColor("#1A0606"));
            h.imgThumbnail.setImageResource(android.R.drawable.ic_media_play);
            h.imgThumbnail.setColorFilter(Color.parseColor("#FF3C3C"));

            h.btnPlay.setOnClickListener(v -> streamVideo(item));
            h.cardRoot.setOnClickListener(v -> streamVideo(item));

            h.btnDownload.setOnClickListener(v -> downloadVideo(item));

            h.btnDelete.setOnClickListener(v -> {
                int currentPos = h.getAdapterPosition();
                if (currentPos == RecyclerView.NO_ID) return;
                new AlertDialog.Builder(AlertVideosActivity.this)
                        .setTitle("Delete Video")
                        .setMessage("Delete " + item.filename + "?")
                        .setPositiveButton("DELETE", (d, w) -> deleteVideo(item, currentPos))
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        }

        @Override public int getItemCount() { return items.size(); }

        class VH extends RecyclerView.ViewHolder {
            ImageView   imgThumbnail;
            TextView    tvTimestamp, tvFileName, tvFileSize, tvDuration;
            ImageButton btnPlay, btnDownload, btnDelete;
            ProgressBar videoProgress;
            View        cardRoot;

            VH(View v) {
                super(v);
                imgThumbnail  = v.findViewById(R.id.imgThumbnail);
                tvTimestamp   = v.findViewById(R.id.tvTimestamp);
                tvFileName    = v.findViewById(R.id.tvFileName);
                tvFileSize    = v.findViewById(R.id.tvFileSize);
                tvDuration    = v.findViewById(R.id.tvDuration);
                btnPlay       = v.findViewById(R.id.btnPlay);
                btnDownload   = v.findViewById(R.id.btnDownload);
                btnDelete     = v.findViewById(R.id.btnDelete);
                videoProgress = v.findViewById(R.id.videoProgress);
                cardRoot      = v.findViewById(R.id.cardRoot);
            }
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────
    private void streamVideo(VideoItem item) {
        String fullUrl = ApiClient.get().baseUrl(this) + item.url;
        Intent intent = new Intent(this, VideoPlayerActivity.class);
        intent.putExtra("url",       fullUrl);
        intent.putExtra("title",     item.filename);
        intent.putExtra("timestamp", item.timestamp);
        startActivity(intent);
    }

    private void downloadVideo(VideoItem item) {
        String url = item.url;
        ApiClient.get().getBytes(this, url, new Callback() {
            @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {
                runOnUiThread(() ->
                        Toast.makeText(AlertVideosActivity.this,
                                "Download failed", Toast.LENGTH_SHORT).show());
            }
            @Override public void onResponse(@NonNull Call c, @NonNull Response r) throws IOException {
                if (r.body() == null) return;
                byte[] bytes = r.body().bytes(); r.close();
                try {
                    File dir  = Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_MOVIES);
                    // FIX: filename from server is already .mp4; no extension swap needed.
                    // Use item.filename directly so the saved file matches what the
                    // server sent and opens correctly in the gallery / Files app.
                    File file = new File(dir, item.filename);
                    FileOutputStream fos = new FileOutputStream(file);
                    fos.write(bytes); fos.close();
                    runOnUiThread(() ->
                            Toast.makeText(AlertVideosActivity.this,
                                    "Saved to Movies/" + item.filename,
                                    Toast.LENGTH_LONG).show());
                } catch (Exception ex) {
                    runOnUiThread(() ->
                            Toast.makeText(AlertVideosActivity.this,
                                    "Save error: " + ex.getMessage(),
                                    Toast.LENGTH_SHORT).show());
                }
            }
        });
    }

    private void deleteVideo(VideoItem item, int pos) {
        String endpoint = "/api/alerts/videos/" + item.filename;
        ApiClient.get().deleteJson(this, endpoint, new Callback() {
            @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {
                runOnUiThread(() ->
                        Toast.makeText(AlertVideosActivity.this,
                                "Delete failed", Toast.LENGTH_SHORT).show());
            }
            @Override public void onResponse(@NonNull Call c, @NonNull Response r) {
                r.close();
                runOnUiThread(() -> {
                    int idx = videoList.indexOf(item);
                    if (idx >= 0) {
                        videoList.remove(idx);
                        adapter.notifyItemRemoved(idx);
                    }
                    updateStats();
                    if (videoList.isEmpty()) {
                        layoutEmpty.setVisibility(View.VISIBLE);
                        recyclerVideos.setVisibility(View.GONE);
                    }
                });
            }
        });
    }
}