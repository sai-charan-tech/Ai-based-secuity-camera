package com.example.aibasedsecuritycamera;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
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
import androidx.recyclerview.widget.GridLayoutManager;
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

public class AlertPhotosActivity extends AppCompatActivity {

    // ── Model ────────────────────────────────────────────────────────────────
    static class PhotoItem {
        String filename;
        String timestamp;
        String url;

        PhotoItem(String filename, String timestamp, String url) {
            this.filename  = filename;
            this.timestamp = timestamp;
            this.url       = url;
        }
    }

    // ── Fields ───────────────────────────────────────────────────────────────
    private RecyclerView    recyclerPhotos;
    private ProgressBar     progressBar;
    private View            layoutEmpty;
    private TextView        tvPhotoCount;
    private TextView        tvTotalCount;
    private TextView        tvTodayCount;
    private TextView        tvLatestTime;
    private TextView        tvLiveBadge;

    private final List<PhotoItem> photoList = new ArrayList<>();
    private PhotoAdapter adapter;
    private boolean sortNewest = true;

    // ── Lifecycle ─────────────────────────────────────────────────────────────
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_alert_photos);

        bindViews();
        setupRecycler();
        setupListeners();
        startLiveBadgeBlink();
        loadPhotos();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadPhotos();
    }

    // ── UI Setup ─────────────────────────────────────────────────────────────
    private void bindViews() {
        recyclerPhotos = findViewById(R.id.recyclerPhotos);
        progressBar    = findViewById(R.id.progressBar);
        layoutEmpty    = findViewById(R.id.layoutEmpty);
        tvPhotoCount   = findViewById(R.id.tvPhotoCount);
        tvTotalCount   = findViewById(R.id.tvTotalCount);
        tvTodayCount   = findViewById(R.id.tvTodayCount);
        tvLatestTime   = findViewById(R.id.tvLatestTime);
        tvLiveBadge    = findViewById(R.id.tvLiveBadge);
    }

    private void setupRecycler() {
        adapter = new PhotoAdapter(photoList);
        recyclerPhotos.setLayoutManager(new GridLayoutManager(this, 2));
        recyclerPhotos.setAdapter(adapter);
    }

    private void setupListeners() {
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> loadPhotos());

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
                        .setTitle("Delete All Photos")
                        .setMessage("This will permanently remove all alert snapshots. Continue?")
                        .setPositiveButton("DELETE", (d, w) -> deleteAllPhotos())
                        .setNegativeButton("Cancel", null)
                        .show()
        );
    }

    private void startLiveBadgeBlink() {
        tvLiveBadge.setVisibility(View.VISIBLE);
        Runnable blink = new Runnable() {
            boolean visible = true;
            @Override public void run() {
                tvLiveBadge.setAlpha(visible ? 1f : 0.3f);
                visible = !visible;
                tvLiveBadge.postDelayed(this, 800);
            }
        };
        tvLiveBadge.post(blink);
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
    private void loadPhotos() {
        showLoading(true);
        ApiClient.get().getJson(this, "/api/alerts/photos", new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                runOnUiThread(() -> {
                    showLoading(false);
                    Toast.makeText(AlertPhotosActivity.this,
                            "Failed to load photos", Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response resp) throws IOException {
                if (resp.body() == null) { runOnUiThread(() -> showLoading(false)); return; }
                String body = resp.body().string();
                resp.close();
                runOnUiThread(() -> {
                    showLoading(false);
                    parseAndDisplayPhotos(body);
                });
            }
        });
    }

    private void parseAndDisplayPhotos(String json) {
        try {
            JSONObject obj    = new JSONObject(json);
            JSONArray  photos = obj.getJSONArray("photos");

            photoList.clear();
            for (int i = 0; i < photos.length(); i++) {
                JSONObject p = photos.getJSONObject(i);
                photoList.add(new PhotoItem(
                        p.getString("filename"),
                        p.getString("timestamp"),
                        p.getString("url")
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
            Collections.sort(photoList,
                    (a, b) -> b.timestamp.compareTo(a.timestamp));
        } else {
            Collections.sort(photoList,
                    (a, b) -> a.timestamp.compareTo(b.timestamp));
        }
        adapter.notifyDataSetChanged();

        boolean empty = photoList.isEmpty();
        layoutEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        recyclerPhotos.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void updateStats() {
        int total = photoList.size();
        tvTotalCount.setText(String.valueOf(total));
        tvPhotoCount.setText(total + " alert snapshots found");

        String today = new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.getDefault()).format(new java.util.Date());
        long todayCount = 0;
        for (PhotoItem p : photoList) {
            if (p.timestamp.startsWith(today)) todayCount++;
        }
        tvTodayCount.setText(String.valueOf(todayCount));

        if (!photoList.isEmpty()) {
            String latest = photoList.get(0).timestamp;
            tvLatestTime.setText(latest.length() >= 16
                    ? latest.substring(11, 16) : latest);
        } else {
            tvLatestTime.setText("--:--");
        }
    }

    private void showLoading(boolean show) {
        progressBar.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    // ── Delete all ────────────────────────────────────────────────────────────
    private void deleteAllPhotos() {
        ApiClient.get().deleteJson(this, "/api/alerts/photos/all", new Callback() {
            @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {
                runOnUiThread(() ->
                        Toast.makeText(AlertPhotosActivity.this,
                                "Delete failed", Toast.LENGTH_SHORT).show());
            }
            @Override public void onResponse(@NonNull Call c, @NonNull Response r) {
                r.close();
                runOnUiThread(() -> {
                    photoList.clear();
                    adapter.notifyDataSetChanged();
                    updateStats();
                    layoutEmpty.setVisibility(View.VISIBLE);
                    recyclerPhotos.setVisibility(View.GONE);
                    Toast.makeText(AlertPhotosActivity.this,
                            "All photos deleted", Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    // ─────────────────────────────────────────────────────────────────────────
    // RecyclerView Adapter
    // ─────────────────────────────────────────────────────────────────────────
    class PhotoAdapter extends RecyclerView.Adapter<PhotoAdapter.VH> {

        private final List<PhotoItem> items;

        PhotoAdapter(List<PhotoItem> items) { this.items = items; }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_alert_photo, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            PhotoItem item = items.get(pos);
            h.tvTimestamp.setText(item.timestamp);
            h.tvFileName.setText(item.filename);

            // FIX: Reset image state before async load to prevent recycled-view glitches
            h.imgProgress.setVisibility(View.VISIBLE);
            h.imgAlert.setVisibility(View.INVISIBLE);
            h.imgAlert.setImageDrawable(null);

            ApiClient.get().getBytes(AlertPhotosActivity.this, item.url, new Callback() {
                @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {
                    runOnUiThread(() -> {
                        h.imgProgress.setVisibility(View.GONE);
                        // FIX: Use a color placeholder instead of missing ic_broken_image drawable
                        h.imgAlert.setImageResource(android.R.drawable.ic_menu_report_image);
                        h.imgAlert.setVisibility(View.VISIBLE);
                    });
                }
                @Override public void onResponse(@NonNull Call c, @NonNull Response r) throws IOException {
                    if (r.body() == null) return;
                    byte[] bytes = r.body().bytes(); r.close();
                    Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    runOnUiThread(() -> {
                        h.imgProgress.setVisibility(View.GONE);
                        if (bmp != null) {
                            h.imgAlert.setImageBitmap(bmp);
                        } else {
                            // FIX: Use system drawable instead of missing ic_broken_image
                            h.imgAlert.setImageResource(android.R.drawable.ic_menu_report_image);
                        }
                        h.imgAlert.setVisibility(View.VISIBLE);
                    });
                }
            });

            // View fullscreen
            h.btnView.setOnClickListener(v -> {
                Intent i = new Intent(AlertPhotosActivity.this, PhotoViewerActivity.class);
                i.putExtra("url",       item.url);
                i.putExtra("timestamp", item.timestamp);
                startActivity(i);
            });

            // Download
            h.btnDownload.setOnClickListener(v -> downloadPhoto(item));

            // FIX: Capture position safely to avoid stale index after list changes
            h.btnDelete.setOnClickListener(v -> {
                int currentPos = h.getAdapterPosition();
                if (currentPos == RecyclerView.NO_ID) return;
                new AlertDialog.Builder(AlertPhotosActivity.this)
                        .setTitle("Delete Photo")
                        .setMessage("Delete " + item.filename + "?")
                        .setPositiveButton("DELETE", (d, w) -> deletePhoto(item, currentPos))
                        .setNegativeButton("Cancel", null)
                        .show();
            });

            // Tap card → fullscreen
            h.cardRoot.setOnClickListener(v -> {
                Intent i = new Intent(AlertPhotosActivity.this, PhotoViewerActivity.class);
                i.putExtra("url",       item.url);
                i.putExtra("timestamp", item.timestamp);
                startActivity(i);
            });
        }

        @Override public int getItemCount() { return items.size(); }

        class VH extends RecyclerView.ViewHolder {
            ImageView   imgAlert;
            TextView    tvTimestamp, tvFileName;
            ImageButton btnView, btnDownload, btnDelete;
            ProgressBar imgProgress;
            View        cardRoot;

            VH(View v) {
                super(v);
                imgAlert    = v.findViewById(R.id.imgAlert);
                tvTimestamp = v.findViewById(R.id.tvTimestamp);
                tvFileName  = v.findViewById(R.id.tvFileName);
                btnView     = v.findViewById(R.id.btnView);
                btnDownload = v.findViewById(R.id.btnDownload);
                btnDelete   = v.findViewById(R.id.btnDelete);
                imgProgress = v.findViewById(R.id.imgProgress);
                cardRoot    = v.findViewById(R.id.cardRoot);
            }
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────
    private void downloadPhoto(PhotoItem item) {
        ApiClient.get().getBytes(this, item.url, new Callback() {
            @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {
                runOnUiThread(() ->
                        Toast.makeText(AlertPhotosActivity.this,
                                "Download failed", Toast.LENGTH_SHORT).show());
            }
            @Override public void onResponse(@NonNull Call c, @NonNull Response r) throws IOException {
                if (r.body() == null) return;
                byte[] bytes = r.body().bytes(); r.close();
                try {
                    File dir  = Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_PICTURES);
                    File file = new File(dir, item.filename);
                    FileOutputStream fos = new FileOutputStream(file);
                    fos.write(bytes); fos.close();
                    runOnUiThread(() ->
                            Toast.makeText(AlertPhotosActivity.this,
                                    "Saved to Pictures/" + item.filename,
                                    Toast.LENGTH_LONG).show());
                } catch (Exception ex) {
                    runOnUiThread(() ->
                            Toast.makeText(AlertPhotosActivity.this,
                                    "Save error: " + ex.getMessage(),
                                    Toast.LENGTH_SHORT).show());
                }
            }
        });
    }

    private void deletePhoto(PhotoItem item, int pos) {
        String endpoint = "/api/alerts/photos/" + item.filename;
        ApiClient.get().deleteJson(this, endpoint, new Callback() {
            @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {
                runOnUiThread(() ->
                        Toast.makeText(AlertPhotosActivity.this,
                                "Delete failed", Toast.LENGTH_SHORT).show());
            }
            @Override public void onResponse(@NonNull Call c, @NonNull Response r) {
                r.close();
                runOnUiThread(() -> {
                    // FIX: Guard against stale index if list changed between click and response
                    int idx = photoList.indexOf(item);
                    if (idx >= 0) {
                        photoList.remove(idx);
                        adapter.notifyItemRemoved(idx);
                    }
                    updateStats();
                    if (photoList.isEmpty()) {
                        layoutEmpty.setVisibility(View.VISIBLE);
                        recyclerPhotos.setVisibility(View.GONE);
                    }
                });
            }
        });
    }
}