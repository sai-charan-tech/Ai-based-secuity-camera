package com.example.aibasedsecuritycamera;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.example.aibasedsecuritycamera.databinding.ActivityLoginBinding;

import org.json.JSONObject;

import java.io.IOException;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;

public class LoginActivity extends AppCompatActivity {

    private ActivityLoginBinding b;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Already logged in → skip to dashboard
        if (ApiClient.get().isLoggedIn(this)) {
            startDashboard();
            return;
        }

        b = ActivityLoginBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        b.btnLogin.setOnClickListener(v -> attemptLogin());
    }

    private void attemptLogin() {
        String user = b.etUsername.getText().toString().trim();
        String pass = b.etPassword.getText().toString().trim();

        if (user.isEmpty() || pass.isEmpty()) {
            showError("Username and Password required.");
            return;
        }

        setLoading(true);

        // ── Pass context so ApiClient reads the saved base URL ────────────────
        ApiClient.get().login(this, user, pass, new Callback() {

            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                runOnUiThread(() -> {
                    setLoading(false);
                    showError("Cannot reach server.\nCheck IP in ApiClient.DEFAULT_BASE_URL\nError: " + e.getMessage());
                });
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response resp) throws IOException {
                if (resp.body() == null) {
                    runOnUiThread(() -> { setLoading(false); showError("Empty response."); });
                    return;
                }

                String raw = resp.body().string();
                resp.close();

                runOnUiThread(() -> {
                    setLoading(false);
                    try {
                        JSONObject j = new JSONObject(raw);

                        if (j.optBoolean("success")) {
                            String token   = j.optString("token");
                            String baseUrl = ApiClient.get().baseUrl(LoginActivity.this);

                            // Save both token AND the correct server IP
                            ApiClient.get().saveSession(LoginActivity.this, token, baseUrl);
                            startDashboard();
                        } else {
                            showError(j.optString("message", "Login failed."));
                        }
                    } catch (Exception e) {
                        showError("Invalid server response.");
                    }
                });
            }
        });
    }

    private void startDashboard() {
        startActivity(new Intent(this, DashboardActivity.class));
        finish();
    }

    private void showError(String msg) {
        b.tvError.setVisibility(View.VISIBLE);
        b.tvError.setText(msg);
    }

    private void setLoading(boolean loading) {
        b.btnLogin.setEnabled(!loading);
        b.progressBar.setVisibility(loading ? View.VISIBLE : View.GONE);
        b.tvError.setVisibility(View.GONE);
    }
}