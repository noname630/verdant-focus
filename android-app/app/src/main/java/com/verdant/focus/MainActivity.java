package com.verdant.focus;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQ_SAF_CREATE = 4101;
    private static final int REQ_SAF_OPEN = 4102;
    private static final int REQ_NOTIF_PERM = 4103;
    private static final String ASSET_HOST = "appassets.verdant.local";

    private WebView webView;
    private LocalVaultStore vaultStore;
    private GoogleDriveSyncManager driveManager;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FocusGuardService.ensureChannels(this);
        vaultStore = new LocalVaultStore(this);
        driveManager = new GoogleDriveSyncManager(this, vaultStore);

        // Ensure background guard service starts immediately on launch
        startGuardServiceWithState(null);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#06100B"));
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setAllowFileAccessFromFileURLs(false);
        ws.setAllowUniversalAccessFromFileURLs(false);
        ws.setGeolocationEnabled(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        webView.addJavascriptInterface(new VerdantNativeBridge(), "VerdantNative");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                // Lock WebView strictly to local bundled assets so VerdantNativeBridge is never exposed to external origins
                if (uri != null && "https".equalsIgnoreCase(uri.getScheme()) && ASSET_HOST.equals(uri.getHost())) {
                    return false;
                }
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || !ASSET_HOST.equals(uri.getHost())) {
                    // Block all external network requests from WebView (100% offline UI)
                    return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", null,
                        new ByteArrayInputStream(new byte[0]));
                }
                String path = uri.getPath();
                if (path == null || path.equals("/") || path.isEmpty()) {
                    path = "/index.html";
                }
                // Guard against path traversal
                if (path.contains("..") || path.contains("\\") || !path.startsWith("/")) {
                    return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", null,
                        new ByteArrayInputStream(new byte[0]));
                }
                String assetPath = "www" + path;
                try {
                    InputStream is = getAssets().open(assetPath);
                    return new WebResourceResponse(guessMime(assetPath), "UTF-8", is);
                } catch (Exception ignored) {
                    return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", null,
                        new ByteArrayInputStream(new byte[0]));
                }
            }
        });

        setContentView(webView);
        webView.loadUrl("https://" + ASSET_HOST + "/index.html");
        handleOAuthRedirect(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleOAuthRedirect(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        emitNativeEvent("permissionsChanged", "{}");
        emitNativeEvent("stateResumed", "{}");
    }

    private void startGuardServiceWithState(String activeJson) {
        Intent i = new Intent(this, FocusGuardService.class);
        if (activeJson != null && !activeJson.isEmpty()) {
            i.putExtra(FocusGuardService.EXTRA_STATE_JSON, activeJson);
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQ_SAF_CREATE) {
            persistSafUri(uri, true);
        } else if (requestCode == REQ_SAF_OPEN) {
            persistSafUri(uri, false);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF_PERM) {
            emitNativeEvent("permissionsChanged", "{}");
        }
    }

    private void persistSafUri(Uri uri, boolean pushImmediately) {
        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (Exception ignored) {}
        vaultStore.setSafUriString(uri.toString());
        vaultStore.setSafFileName(driveManager.queryDisplayName(uri));

        ioExecutor.execute(() -> {
            String msg = pushImmediately
                ? driveManager.pushToSafDrive()
                : driveManager.pullFromSafDrive();
            String event = pushImmediately ? "driveStatusChanged" : "vaultReplacedFromDrive";
            try {
                String payload = new JSONObject().put("message", msg).toString();
                runOnUiThread(() -> emitNativeEvent(event, payload));
            } catch (Exception ignored) {}
        });
    }

    private void handleOAuthRedirect(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri data = intent.getData();
        if (!"com.verdant.focus".equals(data.getScheme()) || !"/oauth2redirect".equals(data.getPath())) return;
        String error = data.getQueryParameter("error");
        if (error != null && !error.isEmpty()) {
            driveManager.clearAccessToken();
            try {
                String payload = new JSONObject().put("message", "Google Drive sign-in cancelled (" + error + ").").toString();
                emitNativeEvent("driveError", payload);
            } catch (Exception ignored) {}
            return;
        }
        String code = data.getQueryParameter("code");
        String returnedState = data.getQueryParameter("state");
        if (code == null || code.isEmpty()) return;
        ioExecutor.execute(() -> {
            GoogleDriveSyncManager.SyncResult res = driveManager.exchangeCodeForToken(code, returnedState);
            try {
                String payload = new JSONObject().put("message", res.message).toString();
                runOnUiThread(() -> emitNativeEvent(res.ok ? "driveStatusChanged" : "driveError", payload));
            } catch (Exception ignored) {}
        });
    }

    private void emitNativeEvent(String eventName, String payloadJson) {
        if (webView == null) return;
        String safeEvent = JSONObject.quote(eventName);
        String safePayload = JSONObject.quote(payloadJson);
        webView.post(() -> webView.evaluateJavascript(
            "window.__verdantOnNativeEvent && window.__verdantOnNativeEvent(" + safeEvent + ", " + safePayload + ");",
            null
        ));
    }

    private boolean hasUsageAccess() {
        AppOpsManager appOps = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
        if (appOps == null) return false;
        int mode;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mode = appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName());
        } else {
            mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName());
        }
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    private boolean hasNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private boolean isBatteryUnrestricted() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private static String guessMime(String path) {
        if (path.endsWith(".html")) return "text/html";
        if (path.endsWith(".js")) return "application/javascript";
        if (path.endsWith(".css")) return "text/css";
        if (path.endsWith(".svg")) return "image/svg+xml";
        if (path.endsWith(".json")) return "application/json";
        if (path.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    public class VerdantNativeBridge {
        @JavascriptInterface
        public String loadVaultJson() {
            return vaultStore.loadVaultJson();
        }

        @JavascriptInterface
        public boolean saveVaultJson(String json) {
            return vaultStore.saveVaultJson(json);
        }

        @JavascriptInterface
        public String loadTimerStateJson() {
            return vaultStore.loadTimerStateJson();
        }

        @JavascriptInterface
        public String getPermissionsStatus() {
            try {
                return new JSONObject()
                    .put("isAndroid", true)
                    .put("usageAccessGranted", hasUsageAccess())
                    .put("overlayGranted", Settings.canDrawOverlays(MainActivity.this))
                    .put("notificationsGranted", hasNotificationPermission())
                    .put("batteryUnrestricted", isBatteryUnrestricted())
                    .put("guardServiceRunning", FocusGuardService.isRunning)
                    .toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void openUsageAccessSettings() {
            Intent i = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        }

        @JavascriptInterface
        public void openOverlaySettings() {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        }

        @JavascriptInterface
        public void requestNotificationPermission() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF_PERM));
            }
        }

        @JavascriptInterface
        public void requestBatteryExemption() {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception e) {
                try {
                    Intent fallback = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(fallback);
                } catch (Exception ignored) {}
            }
        }

        @JavascriptInterface
        public String getInstalledApps() {
            PackageManager pm = getPackageManager();
            Intent launcherIntent = new Intent(Intent.ACTION_MAIN, null);
            launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> infos = pm.queryIntentActivities(launcherIntent, 0);
            Set<String> seen = new HashSet<>();
            List<String[]> pairs = new ArrayList<>();
            for (ResolveInfo ri : infos) {
                if (ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                CharSequence lbl = ri.loadLabel(pm);
                pairs.add(new String[]{pkg, lbl != null ? lbl.toString() : pkg});
            }
            Collections.sort(pairs, Comparator.comparing(a -> a[1].toLowerCase()));
            JSONArray arr = new JSONArray();
            for (String[] p : pairs) {
                try {
                    arr.put(new JSONObject().put("packageName", p[0]).put("label", p[1]));
                } catch (Exception ignored) {}
            }
            return arr.toString();
        }

        @JavascriptInterface
        public void syncGuardService(String activeJson) {
            if (activeJson == null || activeJson.length() > LocalVaultStore.MAX_VAULT_BYTES) return;
            startGuardServiceWithState(activeJson);
        }

        @JavascriptInterface
        public void showNativeNotification(String title, String message) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification notif = new Notification.Builder(MainActivity.this, FocusGuardService.CHANNEL_ALERTS)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(title != null ? title.substring(0, Math.min(title.length(), 100)) : "Verdant")
                .setContentText(message != null ? message.substring(0, Math.min(message.length(), 250)) : "")
                .setStyle(new Notification.BigTextStyle().bigText(message != null ? message.substring(0, Math.min(message.length(), 250)) : ""))
                .setAutoCancel(true)
                .build();
            nm.notify((int) (System.currentTimeMillis() % 100000L), notif);
        }

        @JavascriptInterface
        public void launchMindfulPausePreview(String appLabel, int pauseSeconds, boolean strictMode) {
            Intent i = new Intent(MainActivity.this, MindfulPauseActivity.class);
            i.putExtra(MindfulPauseActivity.EXTRA_APP_LABEL, appLabel != null ? appLabel.substring(0, Math.min(appLabel.length(), 60)) : "App");
            i.putExtra(MindfulPauseActivity.EXTRA_PAUSE_SECONDS, Math.max(5, Math.min(60, pauseSeconds)));
            i.putExtra(MindfulPauseActivity.EXTRA_HARD_BLOCK, strictMode);
            startActivity(i);
        }

        // ---- Google Drive Vault Sync ----

        @JavascriptInterface
        public String getDriveStatus() {
            return driveManager.getStatusJson();
        }

        @JavascriptInterface
        public void linkSafDriveFileCreate() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/json");
                i.putExtra(Intent.EXTRA_TITLE, GoogleDriveSyncManager.VAULT_FILENAME);
                startActivityForResult(i, REQ_SAF_CREATE);
            });
        }

        @JavascriptInterface
        public void linkSafDriveFileOpen() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain"});
                startActivityForResult(i, REQ_SAF_OPEN);
            });
        }

        @JavascriptInterface
        public String pushVaultToSafDrive() {
            return driveManager.pushToSafDrive();
        }

        @JavascriptInterface
        public String pullVaultFromSafDrive() {
            return driveManager.pullFromSafDrive();
        }

        @JavascriptInterface
        public void unlinkSafDriveFile() {
            vaultStore.clearSafLink();
        }

        @JavascriptInterface
        public void saveOAuthClientId(String clientId) {
            String trimmed = clientId != null ? clientId.trim() : "";
            if (trimmed.isEmpty() || GoogleDriveSyncManager.isValidGoogleClientId(trimmed)) {
                vaultStore.setOAuthClientId(trimmed);
            }
        }

        @JavascriptInterface
        public void startGoogleDriveOAuth() {
            String clientId = vaultStore.getOAuthClientId().trim();
            if (!GoogleDriveSyncManager.isValidGoogleClientId(clientId)) {
                try {
                    String payload = new JSONObject().put("message", "Enter a valid *.apps.googleusercontent.com Client ID first.").toString();
                    emitNativeEvent("driveError", payload);
                } catch (Exception ignored) {}
                return;
            }
            try {
                Uri authUri = driveManager.buildPkceAuthUri(clientId);
                runOnUiThread(() -> startActivity(new Intent(Intent.ACTION_VIEW, authUri)));
            } catch (Exception e) {
                try {
                    String payload = new JSONObject().put("message", "Could not start Google Drive OAuth.").toString();
                    emitNativeEvent("driveError", payload);
                } catch (Exception ignored) {}
            }
        }

        @JavascriptInterface
        public void disconnectGoogleDriveOAuth() {
            driveManager.clearAccessToken();
        }

        @JavascriptInterface
        public void pushVaultToGoogleDriveApi() {
            ioExecutor.execute(() -> {
                GoogleDriveSyncManager.SyncResult res = driveManager.pushToDriveApi();
                try {
                    String payload = new JSONObject().put("message", res.message).toString();
                    runOnUiThread(() -> emitNativeEvent(res.ok ? "driveStatusChanged" : "driveError", payload));
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void pullVaultFromGoogleDriveApi() {
            ioExecutor.execute(() -> {
                GoogleDriveSyncManager.SyncResult res = driveManager.pullFromDriveApi();
                try {
                    String payload = new JSONObject().put("message", res.message).toString();
                    runOnUiThread(() -> emitNativeEvent(res.ok ? "vaultReplacedFromDrive" : "driveError", payload));
                } catch (Exception ignored) {}
            });
        }
    }
}
