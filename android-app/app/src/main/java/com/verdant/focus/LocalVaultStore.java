package com.verdant.focus;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

public class LocalVaultStore {
    public static final int MAX_VAULT_BYTES = 5 * 1024 * 1024; // 5 MiB DoS / OOM ceiling

    private final Context context;
    private final SharedPreferences prefs;

    public LocalVaultStore(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences("verdant_local_meta", Context.MODE_PRIVATE);
    }

    private File getVaultFile() {
        return new File(context.getFilesDir(), "verdant_vault.json");
    }

    private File getTimerStateFile() {
        return new File(context.getFilesDir(), "verdant_timer_state.json");
    }

    public synchronized String loadVaultJson() {
        return readSmallFile(getVaultFile());
    }

    public synchronized boolean saveVaultJson(String json) {
        return writeSmallFile(getVaultFile(), json);
    }

    public synchronized String loadTimerStateJson() {
        return readSmallFile(getTimerStateFile());
    }

    public synchronized boolean saveTimerStateJson(String json) {
        return writeSmallFile(getTimerStateFile(), json);
    }

    private String readSmallFile(File f) {
        if (!f.exists() || f.length() > MAX_VAULT_BYTES) return "";
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int read = 0;
            while (read < buf.length) {
                int r = fis.read(buf, read, buf.length - read);
                if (r < 0) break;
                read += r;
            }
            return new String(buf, 0, read, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private boolean writeSmallFile(File dest, String json) {
        if (json == null) return false;
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_VAULT_BYTES) return false;
        File tmp = new File(context.getFilesDir(), dest.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bytes);
            fos.flush();
            if (dest.exists()) dest.delete();
            return tmp.renameTo(dest);
        } catch (Exception e) {
            return false;
        }
    }

    public String getSafUriString() { return prefs.getString("saf_uri", ""); }
    public void setSafUriString(String v) { prefs.edit().putString("saf_uri", v).apply(); }

    public String getSafFileName() { return prefs.getString("saf_name", ""); }
    public void setSafFileName(String v) { prefs.edit().putString("saf_name", v).apply(); }

    public String getSafLastSyncedAt() { return prefs.getString("saf_last_sync", ""); }
    public void setSafLastSyncedAt(String v) { prefs.edit().putString("saf_last_sync", v).apply(); }

    // Public OAuth Client ID only (never persists access tokens or client secrets on disk)
    public String getOAuthClientId() { return prefs.getString("oauth_client_id", ""); }
    public void setOAuthClientId(String v) { prefs.edit().putString("oauth_client_id", v).apply(); }

    public String getOAuthLastSyncedAt() { return prefs.getString("oauth_last_sync", ""); }
    public void setOAuthLastSyncedAt(String v) { prefs.edit().putString("oauth_last_sync", v).apply(); }

    public String getOAuthFileId() { return prefs.getString("oauth_file_id", ""); }
    public void setOAuthFileId(String v) { prefs.edit().putString("oauth_file_id", v).apply(); }

    public Uri getSafUri() {
        String raw = getSafUriString();
        return (raw == null || raw.trim().isEmpty()) ? null : Uri.parse(raw);
    }

    public void clearSafLink() {
        prefs.edit()
            .remove("saf_uri")
            .remove("saf_name")
            .remove("saf_last_sync")
            .apply();
    }
}
