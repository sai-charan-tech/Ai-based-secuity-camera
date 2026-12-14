package com.example.aibasedsecuritycamera;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import java.io.IOException;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;

public class PhotoViewerActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // FIX: Layout file activity_photo_viewer.xml must exist — see companion XML below
        setContentView(R.layout.activity_photo_viewer);

        String url       = getIntent().getStringExtra("url");
        String timestamp = getIntent().getStringExtra("timestamp");

        // FIX: All three view IDs must be present in activity_photo_viewer.xml
        TextView    tvTimestamp = findViewById(R.id.tvTimestamp);
        ImageView   imgFull     = findViewById(R.id.imgFull);
        ProgressBar progress    = findViewById(R.id.progressBar);

        if (tvTimestamp != null) {
            tvTimestamp.setText(timestamp != null ? timestamp : "");
        }

        // FIX: btnClose must exist in activity_photo_viewer.xml
        View btnClose = findViewById(R.id.btnClose);
        if (btnClose != null) {
            btnClose.setOnClickListener(v -> finish());
        }

        if (url == null) { finish(); return; }

        // Load full image
        ApiClient.get().getBytes(this, url, new Callback() {
            @Override
            public void onFailure(@NonNull Call c, @NonNull IOException e) {
                runOnUiThread(() -> {
                    if (progress != null) progress.setVisibility(View.GONE);
                    Toast.makeText(PhotoViewerActivity.this,
                            "Failed to load image", Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(@NonNull Call c, @NonNull Response r) throws IOException {
                if (r.body() == null) return;
                byte[] bytes = r.body().bytes();
                r.close();
                Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                runOnUiThread(() -> {
                    if (progress != null) progress.setVisibility(View.GONE);
                    if (imgFull != null) {
                        if (bmp != null) {
                            imgFull.setImageBitmap(bmp);
                        } else {
                            Toast.makeText(PhotoViewerActivity.this,
                                    "Could not decode image", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        });
    }
}