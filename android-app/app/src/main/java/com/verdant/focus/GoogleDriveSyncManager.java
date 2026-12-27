package com.verdant.focus;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.regex.Pattern;

public class GoogleDriveSyncManager {
    public static final String REDIRECT_URI = "com.verdant.focus:/oauth2redirect";
    public static final String DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file";
    public static final String VAULT_FILENAME = "verdant-focus-vault.json";
    private static final Pattern CLIENT_ID_PATTERN =
        Pattern.compile("^[a-zA-Z0-9._-]{6,120}\\.apps\\.googleusercontent\\.com$");

    // In-memory only OAuth token & PKCE/CSRF state (never saved to disk)
    private static volatile String cachedAccessToken = null;
    private static volatile long tokenExpiryMs = 0L;
    private static volatile String pendingCodeVerifier = null;
    private static volatile String pendingOAuthState = null;

    private final Context context;
    private final LocalVaultStore store;

    public static class SyncResult {
        public final boolean ok;
        public final String message;
        public SyncResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    public GoogleDriveSyncManager(Context context, LocalVaultStore store) {
        this.context = context.getApplicationContext();
        this.store = store;
    }

    public static boolean isValidGoogleClientId(String clientId) {
        return clientId != null && CLIENT_ID_PATTERN.matcher(clientId.trim()).matches();
    }

    public boolean isOAuthConnected() {
        String tok = cachedAccessToken;
        return tok != null && !tok.isEmpty() && System.currentTimeMillis() < tokenExpiryMs;
    }

    public void clearAccessToken() {
        cachedAccessToken = null;
        tokenExpiryMs = 0L;
        pendingCodeVerifier = null;
        pendingOAuthState = null;
    }

    public String getStatusJson() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("safLinked", store.getSafUri() != null);
            obj.put("safFileName", store.getSafFileName());
            obj.put("safLastSyncedAt", store.getSafLastSyncedAt());
            obj.put("oauthConnected", isOAuthConnected());
            obj.put("oauthEmail", "");
            obj.put("oauthClientId", store.getOAuthClientId());
            obj.put("oauthLastSyncedAt", store.getOAuthLastSyncedAt());
            obj.put("oauthFileId", store.getOAuthFileId());
            return obj.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    // ---- Method 1: Native Android Storage Access Framework (Google Drive File Picker) ----

    public String queryDisplayName(Uri uri) {
        try (Cursor c = context.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {}
        return VAULT_FILENAME;
    }

    public String pushToSafDrive() {
        Uri uri = store.getSafUri();
        if (uri == null) return "No Google Drive file linked yet.";
        String json = store.loadVaultJson();
        if (json.isEmpty()) return "Local vault is empty.";
        try (OutputStream out = context.getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) return "Could not open Google Drive file for writing.";
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.flush();
            store.setSafLastSyncedAt(Instant.now().toString());
            String name = store.getSafFileName();
            return "Saved local vault directly to " + (name.isEmpty() ? VAULT_FILENAME : name) + ".";
        } catch (Exception e) {
            return "Google Drive write failed: " + (e.getMessage() != null ? e.getMessage() : "unknown error");
        }
    }

    public String pullFromSafDrive() {
        Uri uri = store.getSafUri();
        if (uri == null) return "No Google Drive file linked yet.";
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) return "Could not read Google Drive file.";
            String content = readBoundedUtf8(in, LocalVaultStore.MAX_VAULT_BYTES);
            if (!isValidVaultStructure(content)) {
                return "Selected file is not a valid Verdant vault backup.";
            }
            if (!store.saveVaultJson(content)) {
                return "Vault backup exceeded maximum allowed size.";
            }
            store.setSafLastSyncedAt(Instant.now().toString());
            String name = store.getSafFileName();
            return "Restored vault directly from " + (name.isEmpty() ? VAULT_FILENAME : name) + ".";
        } catch (Exception e) {
            return "Google Drive read failed: " + (e.getMessage() != null ? e.getMessage() : "unknown error");
        }
    }

    // ---- Method 2: Direct Google Drive REST API v3 via OAuth 2.0 PKCE + Cryptographic State ----

    public Uri buildPkceAuthUri(String clientId) throws Exception {
        if (!isValidGoogleClientId(clientId)) {
            throw new IllegalArgumentException("Invalid Google OAuth Client ID format.");
        }
        SecureRandom rng = new SecureRandom();
        byte[] verifierBytes = new byte[48];
        rng.nextBytes(verifierBytes);
        String verifier = Base64.encodeToString(verifierBytes, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);

        byte[] stateBytes = new byte[32];
        rng.nextBytes(stateBytes);
        String oauthState = Base64.encodeToString(stateBytes, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);

        pendingCodeVerifier = verifier;
        pendingOAuthState = oauthState;

        byte[] digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.getBytes(StandardCharsets.US_ASCII));
        String challenge = Base64.encodeToString(digest, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);

        return Uri.parse("https://accounts.google.com/o/oauth2/v2/auth")
            .buildUpon()
            .appendQueryParameter("client_id", clientId.trim())
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", DRIVE_SCOPE)
            .appendQueryParameter("state", oauthState)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("prompt", "consent")
            .build();
    }

    public SyncResult exchangeCodeForToken(String code, String returnedState) {
        String expectedState = pendingOAuthState;
        String verifier = pendingCodeVerifier;
        // Consume one-time state & verifier immediately to prevent replay
        pendingOAuthState = null;
        pendingCodeVerifier = null;

        if (expectedState == null || returnedState == null
                || !MessageDigest.isEqual(
                    expectedState.getBytes(StandardCharsets.UTF_8),
                    returnedState.getBytes(StandardCharsets.UTF_8))) {
            return new SyncResult(false, "Rejected OAuth redirect: invalid state token (CSRF check failed).");
        }

        String clientId = store.getOAuthClientId().trim();
        if (!isValidGoogleClientId(clientId) || verifier == null || verifier.isEmpty()) {
            return new SyncResult(false, "Missing valid OAuth Client ID or PKCE session.");
        }

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("https://oauth2.googleapis.com/token").openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");

            String body = "client_id=" + enc(clientId)
                + "&grant_type=authorization_code"
                + "&code=" + enc(code)
                + "&redirect_uri=" + enc(REDIRECT_URI)
                + "&code_verifier=" + enc(verifier);

            try (OutputStreamWriter w = new OutputStreamWriter(conn.getOutputStream(), StandardCharsets.UTF_8)) {
                w.write(body);
            }
            int status = conn.getResponseCode();
            InputStream stream = (status >= 200 && status < 300) ? conn.getInputStream() : conn.getErrorStream();
            String text = stream != null ? readBoundedUtf8(stream, 65536) : "";
            if (status < 200 || status >= 300) {
                return new SyncResult(false, "Google token exchange failed (HTTP " + status + ").");
            }
            JSONObject json = new JSONObject(text);
            String token = json.optString("access_token", "");
            long expiresIn = json.optLong("expires_in", 3600L);
            if (token.isEmpty()) {
                return new SyncResult(false, "No access token returned by Google.");
            }
            cachedAccessToken = token;
            tokenExpiryMs = System.currentTimeMillis() + (Math.max(60L, expiresIn - 300L) * 1000L);
            return new SyncResult(true, "Connected directly to your Google Drive.");
        } catch (Exception e) {
            return new SyncResult(false, "OAuth error: " + (e.getMessage() != null ? e.getMessage() : "network failure"));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public SyncResult pushToDriveApi() {
        String token = cachedAccessToken;
        if (token == null || !isOAuthConnected()) {
            clearAccessToken();
            return new SyncResult(false, "Google Drive session expired. Tap Connect Google Drive again.");
        }
        String vaultJson = store.loadVaultJson();
        if (vaultJson.isEmpty()) return new SyncResult(false, "Local vault is empty.");

        HttpURLConnection conn = null;
        try {
            String existingId = findVaultFileId(token);
            if (existingId != null) {
                conn = (HttpURLConnection) new URL(
                    "https://www.googleapis.com/upload/drive/v3/files/" + enc(existingId) + "?uploadType=media"
                ).openConnection();
                conn.setRequestMethod("PATCH");
                conn.setDoOutput(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("Authorization", "Bearer " + token);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                try (OutputStreamWriter w = new OutputStreamWriter(conn.getOutputStream(), StandardCharsets.UTF_8)) {
                    w.write(vaultJson);
                }
                int code = conn.getResponseCode();
                if (code == 401) {
                    clearAccessToken();
                    return new SyncResult(false, "Google Drive token expired (401). Please reconnect.");
                }
                if (code < 200 || code >= 300) {
                    return new SyncResult(false, "Drive update failed (HTTP " + code + ").");
                }
                store.setOAuthFileId(existingId);
            } else {
                String boundary = "verdant_boundary_" + System.currentTimeMillis();
                JSONObject meta = new JSONObject();
                meta.put("name", VAULT_FILENAME);
                meta.put("mimeType", "application/json");
                String multipart = "--" + boundary + "\r\n"
                    + "Content-Type: application/json; charset=UTF-8\r\n\r\n"
                    + meta.toString() + "\r\n"
                    + "--" + boundary + "\r\n"
                    + "Content-Type: application/json; charset=UTF-8\r\n\r\n"
                    + vaultJson + "\r\n"
                    + "--" + boundary + "--";

                conn = (HttpURLConnection) new URL(
                    "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id"
                ).openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("Authorization", "Bearer " + token);
                conn.setRequestProperty("Content-Type", "multipart/related; boundary=" + boundary);
                try (OutputStreamWriter w = new OutputStreamWriter(conn.getOutputStream(), StandardCharsets.UTF_8)) {
                    w.write(multipart);
                }
                int code = conn.getResponseCode();
                if (code == 401) {
                    clearAccessToken();
                    return new SyncResult(false, "Google Drive token expired (401). Please reconnect.");
                }
                if (code < 200 || code >= 300) {
                    return new SyncResult(false, "Drive create failed (HTTP " + code + ").");
                }
                String resp = readBoundedUtf8(conn.getInputStream(), 65536);
                store.setOAuthFileId(new JSONObject(resp).optString("id", ""));
            }
            store.setOAuthLastSyncedAt(Instant.now().toString());
            return new SyncResult(true, "Synced verdant-focus-vault.json directly to your Google Drive.");
        } catch (Exception e) {
            return new SyncResult(false, "Google Drive sync error: " + (e.getMessage() != null ? e.getMessage() : "network error"));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public SyncResult pullFromDriveApi() {
        String token = cachedAccessToken;
        if (token == null || !isOAuthConnected()) {
            clearAccessToken();
            return new SyncResult(false, "Google Drive session expired. Tap Connect Google Drive again.");
        }
        HttpURLConnection conn = null;
        try {
            String fileId = findVaultFileId(token);
            if (fileId == null) {
                return new SyncResult(false, "No " + VAULT_FILENAME + " backup found in your Google Drive yet.");
            }
            conn = (HttpURLConnection) new URL(
                "https://www.googleapis.com/drive/v3/files/" + enc(fileId) + "?alt=media"
            ).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            int code = conn.getResponseCode();
            if (code == 401) {
                clearAccessToken();
                return new SyncResult(false, "Google Drive token expired (401). Please reconnect.");
            }
            if (code < 200 || code >= 300) {
                return new SyncResult(false, "Drive download failed (HTTP " + code + ").");
            }
            String body = readBoundedUtf8(conn.getInputStream(), LocalVaultStore.MAX_VAULT_BYTES);
            if (!isValidVaultStructure(body)) {
                return new SyncResult(false, "Backup file format invalid.");
            }
            if (!store.saveVaultJson(body)) {
                return new SyncResult(false, "Backup file exceeded maximum size.");
            }
            store.setOAuthFileId(fileId);
            store.setOAuthLastSyncedAt(Instant.now().toString());
            return new SyncResult(true, "Restored vault directly from your Google Drive.");
        } catch (Exception e) {
            return new SyncResult(false, "Google Drive restore error: " + (e.getMessage() != null ? e.getMessage() : "network error"));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String findVaultFileId(String token) throws Exception {
        String q = enc("name = '" + VAULT_FILENAME + "' and trashed = false");
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(
                "https://www.googleapis.com/drive/v3/files?q=" + q + "&fields=files(id,name,modifiedTime)&pageSize=1"
            ).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) return null;
            String text = readBoundedUtf8(conn.getInputStream(), 65536);
            JSONArray files = new JSONObject(text).optJSONArray("files");
            if (files != null && files.length() > 0) {
                return files.getJSONObject(0).optString("id", null);
            }
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean isValidVaultStructure(String raw) {
        try {
            JSONObject obj = new JSONObject(raw);
            return obj.has("profile") && obj.optJSONObject("profile") != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static String readBoundedUtf8(InputStream in, int maxBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IllegalStateException("File exceeds maximum allowed size (" + maxBytes + " bytes).");
            }
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    }

    private static String enc(String v) throws Exception {
        return URLEncoder.encode(v, "UTF-8");
    }
}
