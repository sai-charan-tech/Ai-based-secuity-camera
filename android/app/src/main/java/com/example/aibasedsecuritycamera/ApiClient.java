package com.example.aibasedsecuritycamera;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class ApiClient {

    private static final String PREFS        = "ai_sec_prefs";
    private static final String KEY_TOKEN    = "token";
    private static final String KEY_BASE_URL = "base_url";

    public static final String DEFAULT_BASE_URL ="http://10.0.2.2:5000";

    private static ApiClient instance;
    private final OkHttpClient client;

    private ApiClient() {
        client = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(60,    TimeUnit.SECONDS)   // longer for video downloads
                .writeTimeout(30,   TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build();
    }

    public static ApiClient get() {
        if (instance == null) instance = new ApiClient();
        return instance;
    }

    /** Exposes raw OkHttpClient for custom multipart/streaming requests. */
    public OkHttpClient httpClient() { return client; }

    // ── Session ───────────────────────────────────────────────────────────────

    public void saveSession(Context ctx, String token) {
        prefs(ctx).edit().putString(KEY_TOKEN, token).apply();
    }

    public void saveSession(Context ctx, String token, String baseUrl) {
        prefs(ctx).edit()
                .putString(KEY_TOKEN,    token)
                .putString(KEY_BASE_URL, baseUrl)
                .apply();
    }

    public void clearSession(Context ctx) {
        prefs(ctx).edit().clear().apply();
    }

    public boolean isLoggedIn(Context ctx) {
        return prefs(ctx).contains(KEY_TOKEN);
    }

    public String getToken(Context ctx) {
        return prefs(ctx).getString(KEY_TOKEN, "");
    }

    public String baseUrl(Context ctx) {
        return prefs(ctx).getString(KEY_BASE_URL, DEFAULT_BASE_URL);
    }

    // ── HTTP helpers ──────────────────────────────────────────────────────────

    private SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private Request.Builder authed(Context ctx, String path) {
        // Support full URLs (e.g. for video streaming) as well as relative paths
        String url = path.startsWith("http") ? path : baseUrl(ctx) + path;
        if (!url.startsWith(baseUrl(ctx) + "/api/")) throw new IllegalArgumentException("Unexpected API origin");
        return new Request.Builder()
                .url(url)
                .header("X-Auth-Token", getToken(ctx));
    }

    /** GET → JSON (async) */
    public void getJson(Context ctx, String path, Callback cb) {
        client.newCall(authed(ctx, path).get().build()).enqueue(cb);
    }

    /** POST JSON body (async) */
    public void postJson(Context ctx, String path, JSONObject body, Callback cb) {
        RequestBody rb = RequestBody.create(
                body.toString(), MediaType.parse("application/json; charset=utf-8"));
        client.newCall(authed(ctx, path).post(rb).build()).enqueue(cb);
    }

    /**
     * GET raw bytes — used to download images and videos.
     * Path can be a relative path ("/api/alerts/photos/x.jpg")
     * or a full URL (already has base URL + token baked in).
     */
    public void getBytes(Context ctx, String path, Callback cb) {
        client.newCall(authed(ctx, path).get().build()).enqueue(cb);
    }

    /**
     * DELETE request — used for single-file and delete-all endpoints.
     * Returns the raw Response; caller should check resp.isSuccessful().
     */
    public void deleteJson(Context ctx, String path, Callback cb) {
        client.newCall(authed(ctx, path).delete().build()).enqueue(cb);
    }

    /** Build the media URL without a credential (for streaming in VideoPlayerActivity) */
    public String buildAuthUrl(Context ctx, String relativePath) {
        return baseUrl(ctx) + relativePath;
    }

    // ── Login ─────────────────────────────────────────────────────────────────

    public void login(Context ctx, String username, String password, Callback cb) {
        try {
            JSONObject body = new JSONObject();
            body.put("username", username);
            body.put("password", password);
            RequestBody rb = RequestBody.create(
                    body.toString(), MediaType.parse("application/json; charset=utf-8"));
            Request req = new Request.Builder()
                    .url(baseUrl(ctx) + "/api/login")
                    .post(rb)
                    .build();
            client.newCall(req).enqueue(cb);
        } catch (Exception e) {
            cb.onFailure(null, new IOException("Login request build failed: " + e.getMessage()));
        }
    }
}