package com.verdant.focus;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class FocusGuardService extends Service {
    public static final String CHANNEL_GUARD = "verdant_guard_channel";
    public static final String CHANNEL_ALERTS = "verdant_alerts_channel";
    public static final int NOTIF_ID_GUARD = 1001;
    public static final String EXTRA_STATE_JSON = "state_json";
    public static final String ACTION_RESTART_GUARD = "com.verdant.focus.ACTION_RESTART_GUARD";

    public static volatile boolean isRunning = false;
    private static final ConcurrentHashMap<String, Long> timedPasses = new ConcurrentHashMap<>();

    public static void grantTimedPass(String packageName, int minutes) {
        timedPasses.put(packageName, System.currentTimeMillis() + (minutes * 60_000L));
    }

    public static void ensureChannels(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (nm.getNotificationChannel(CHANNEL_GUARD) == null) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL_GUARD, "Verdant Focus Shield", NotificationManager.IMPORTANCE_LOW
                );
                ch.setDescription("Active offline focus timer and app blocker status");
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            if (nm.getNotificationChannel(CHANNEL_ALERTS) == null) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ALERTS, "Verdant Mindful Nudges", NotificationManager.IMPORTANCE_HIGH
                );
                ch.setDescription("Focus completion, break, posture, and hydration reminders");
                nm.createNotificationChannel(ch);
            }
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LocalVaultStore vaultStore;
    private JSONObject cachedVault = null;
    private JSONObject cachedTimer = null;
    private String currentForegroundPkg = null;
    private long lastEventQueryMs = 0L;
    private long lastOverlayAtMs = 0L;
    private String lastOverlayPkg = "";
    private long lastNotifUpdateMs = 0L;
    private final Map<String, Long> lastReminderFiredMs = new HashMap<>();

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                tickBackgroundGuard();
            } catch (Exception ignored) {}
            handler.postDelayed(this, 1000L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannels(this);
        vaultStore = new LocalVaultStore(this);
        reloadFromDisk();
        isRunning = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (vaultStore == null) {
            vaultStore = new LocalVaultStore(this);
        }

        if (intent != null) {
            String raw = intent.getStringExtra(EXTRA_STATE_JSON);
            if (raw != null && !raw.isEmpty()) {
                try {
                    JSONObject incoming = new JSONObject(raw);
                    JSONObject v = incoming.optJSONObject("vault");
                    if (v != null) {
                        cachedVault = v;
                    }
                    // Extract & persist timer state so it survives app close / process kill
                    JSONObject timerObj = new JSONObject();
                    timerObj.put("timerRunning", incoming.optBoolean("timerRunning", false));
                    timerObj.put("timerTitle", incoming.optString("timerTitle", "Focus Session"));
                    timerObj.put("focusMode", incoming.optString("focusMode", "pomodoro"));
                    timerObj.put("plannedMinutes", incoming.optInt("plannedMinutes", 25));
                    timerObj.put("strictMode", incoming.optBoolean("strictMode", false));
                    timerObj.put("resistedUrges", incoming.optInt("resistedUrges", 0));
                    if (incoming.isNull("timerEndsAtMs")) {
                        timerObj.put("timerEndsAtMs", JSONObject.NULL);
                    } else {
                        timerObj.put("timerEndsAtMs", incoming.optLong("timerEndsAtMs", 0L));
                    }
                    cachedTimer = timerObj;
                    vaultStore.saveTimerStateJson(timerObj.toString());
                } catch (Exception ignored) {}
            }
        }

        // Always reload persisted vault/timer when restarted by Android (intent == null)
        if (cachedVault == null || cachedTimer == null) {
            reloadFromDisk();
        }

        Notification notif = buildGuardNotification(buildStatusLine(System.currentTimeMillis()));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID_GUARD, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID_GUARD, notif);
        }

        handler.removeCallbacks(pollRunnable);
        handler.post(pollRunnable);
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Keep guarding even after user swipes Verdant from Recents
        scheduleSelfRestart();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        handler.removeCallbacks(pollRunnable);
        if (shouldStayAlive()) {
            scheduleSelfRestart();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void reloadFromDisk() {
        try {
            String vJson = vaultStore.loadVaultJson();
            if (!vJson.isEmpty()) cachedVault = new JSONObject(vJson);
        } catch (Exception ignored) {}
        try {
            String tJson = vaultStore.loadTimerStateJson();
            if (!tJson.isEmpty()) cachedTimer = new JSONObject(tJson);
        } catch (Exception ignored) {}
    }

    private boolean shouldStayAlive() {
        if (cachedTimer != null && cachedTimer.optBoolean("timerRunning", false)) return true;
        if (cachedVault != null) {
            JSONArray blocked = cachedVault.optJSONArray("blockedItems");
            if (blocked != null && blocked.length() > 0) return true;
            JSONArray rems = cachedVault.optJSONArray("reminders");
            if (rems != null && rems.length() > 0) return true;
        }
        return false;
    }

    private void scheduleSelfRestart() {
        try {
            Intent restartIntent = new Intent(this, BootReceiver.class);
            restartIntent.setAction(ACTION_RESTART_GUARD);
            PendingIntent pi = PendingIntent.getBroadcast(
                this,
                7701,
                restartIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
            );
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1500L, pi);
            }
        } catch (Exception ignored) {}
    }

    private String buildStatusLine(long now) {
        if (cachedTimer != null && cachedTimer.optBoolean("timerRunning", false)) {
            long endsAt = cachedTimer.optLong("timerEndsAtMs", 0L);
            long secsLeft = Math.max(0L, (endsAt - now + 999L) / 1000L);
            long mins = secsLeft / 60L;
            long secs = secsLeft % 60L;
            String title = cachedTimer.optString("timerTitle", "Focus Session");
            String strictTag = cachedTimer.optBoolean("strictMode", false) ? " · Strict" : "";
            return String.format(Locale.US, "%02d:%02d left · %s%s", mins, secs, title, strictTag);
        }
        JSONObject activeSched = cachedVault != null ? findActiveSchedule(cachedVault.optJSONArray("focusBlocks")) : null;
        if (activeSched != null) {
            return "Scheduled block active: " + activeSched.optString("title", "Focus Block");
        }
        return "Offline focus shield active";
    }

    private Notification buildGuardNotification(String contentText) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        return new Notification.Builder(this, CHANNEL_GUARD)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("Verdant Focus")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build();
    }

    private void tickBackgroundGuard() {
        long now = System.currentTimeMillis();
        if (cachedVault == null) {
            reloadFromDisk();
        }

        // 1. Check active focus timer completion & update live countdown notification
        if (cachedTimer != null && cachedTimer.optBoolean("timerRunning", false)) {
            long endsAt = cachedTimer.optLong("timerEndsAtMs", 0L);
            if (endsAt > 0L && now >= endsAt) {
                completeTimerInBackground();
            } else if (now - lastNotifUpdateMs >= 5000L) {
                lastNotifUpdateMs = now;
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) {
                    nm.notify(NOTIF_ID_GUARD, buildGuardNotification(buildStatusLine(now)));
                }
            }
        }

        if (cachedVault == null) return;
        JSONObject profile = cachedVault.optJSONObject("profile");
        int pauseSeconds = profile != null ? Math.max(5, Math.min(60, profile.optInt("pauseSeconds", 12))) : 12;

        // 2. Smart Reminders
        JSONArray reminders = cachedVault.optJSONArray("reminders");
        if (reminders != null) {
            for (int i = 0; i < reminders.length(); i++) {
                JSONObject rem = reminders.optJSONObject(i);
                if (rem == null || !rem.optBoolean("enabled", false)) continue;
                String id = rem.optString("id", "rem_" + i);
                long intervalMs = Math.max(5, Math.min(480, rem.optInt("intervalMinutes", 30))) * 60_000L;
                Long last = lastReminderFiredMs.get(id);
                if (last == null) {
                    lastReminderFiredMs.put(id, now);
                } else if (now - last >= intervalMs) {
                    lastReminderFiredMs.put(id, now);
                    postAlertNotification(
                        "Verdant · " + rem.optString("title", "Mindful Nudge"),
                        rem.optString("message", "Pause for a mindful breath."),
                        id.hashCode()
                    );
                }
            }
        }

        // 3. Foreground App Blocking (skip when screen is off)
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) return;
        if (!Settings.canDrawOverlays(this)) return;

        String fgPkg = detectForegroundPackage(now);
        if (fgPkg == null || fgPkg.equals(getPackageName())) return;
        if (fgPkg.equals(lastOverlayPkg) && (now - lastOverlayAtMs < 4000L)) return;

        JSONArray blockedItems = cachedVault.optJSONArray("blockedItems");
        JSONObject matchedRule = null;
        if (blockedItems != null) {
            for (int i = 0; i < blockedItems.length(); i++) {
                JSONObject item = blockedItems.optJSONObject(i);
                if (item == null || !item.optBoolean("enabled", false)) continue;
                if (item.optString("identifier", "").equalsIgnoreCase(fgPkg)) {
                    matchedRule = item;
                    break;
                }
            }
        }
        if (matchedRule == null) return;

        boolean timerRunning = cachedTimer != null && cachedTimer.optBoolean("timerRunning", false);
        boolean timerStrict = cachedTimer != null && cachedTimer.optBoolean("strictMode", false);
        JSONObject activeSchedule = findActiveSchedule(cachedVault.optJSONArray("focusBlocks"));
        boolean strictActive = (timerRunning && timerStrict)
            || (activeSchedule != null && activeSchedule.optBoolean("strictMode", false));

        String mode = matchedRule.optString("mode", "mindful_pause");
        boolean strictLocked = matchedRule.optBoolean("strictLocked", false);
        int dailyLimitMins = matchedRule.optInt("dailyLimitMinutes", 0);
        boolean overDailyLimit = "daily_limit".equals(mode) && dailyLimitMins > 0 && getTodayUsageMinutes(fgPkg) >= dailyLimitMins;

        boolean hardBlock = "hard_block".equals(mode) || (strictActive && strictLocked) || overDailyLimit;
        Long passUntil = timedPasses.get(fgPkg);
        if (!hardBlock && passUntil != null && passUntil > now) {
            return;
        }

        if (hardBlock || "mindful_pause".equals(mode) || timerRunning || activeSchedule != null) {
            lastOverlayPkg = fgPkg;
            lastOverlayAtMs = now;
            Intent pauseIntent = new Intent(this, MindfulPauseActivity.class);
            pauseIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            pauseIntent.putExtra(MindfulPauseActivity.EXTRA_PACKAGE, fgPkg);
            pauseIntent.putExtra(MindfulPauseActivity.EXTRA_APP_LABEL, matchedRule.optString("label", fgPkg));
            pauseIntent.putExtra(MindfulPauseActivity.EXTRA_PAUSE_SECONDS, pauseSeconds);
            pauseIntent.putExtra(MindfulPauseActivity.EXTRA_HARD_BLOCK, hardBlock);
            startActivity(pauseIntent);
        }
    }

    private void completeTimerInBackground() {
        try {
            int plannedMins = Math.max(1, cachedTimer.optInt("plannedMinutes", 25));
            String title = cachedTimer.optString("timerTitle", "Focus Session");
            String mode = cachedTimer.optString("focusMode", "pomodoro");
            boolean strict = cachedTimer.optBoolean("strictMode", false);
            int urges = Math.max(0, cachedTimer.optInt("resistedUrges", 0));

            // Mark timer stopped & persist
            cachedTimer.put("timerRunning", false);
            cachedTimer.put("timerEndsAtMs", JSONObject.NULL);
            vaultStore.saveTimerStateJson(cachedTimer.toString());

            // Append completed session directly to local vault JSON so progress is never lost
            String rawVault = vaultStore.loadVaultJson();
            if (!rawVault.isEmpty()) {
                JSONObject v = new JSONObject(rawVault);
                JSONArray sessions = v.optJSONArray("focusSessions");
                if (sessions == null) sessions = new JSONArray();

                Calendar cal = Calendar.getInstance();
                String dateKey = String.format(
                    Locale.US, "%04d-%02d-%02d",
                    cal.get(Calendar.YEAR),
                    cal.get(Calendar.MONTH) + 1,
                    cal.get(Calendar.DAY_OF_MONTH)
                );

                JSONObject newSess = new JSONObject();
                newSess.put("id", "sess_" + Long.toString(System.currentTimeMillis(), 36));
                newSess.put("title", title);
                newSess.put("mode", mode);
                newSess.put("plannedMinutes", plannedMins);
                newSess.put("completedMinutes", plannedMins);
                newSess.put("strictMode", strict);
                newSess.put("status", "completed");
                newSess.put("distractionsBlocked", urges);
                newSess.put("dateKey", dateKey);
                newSess.put("completedAt", Instant.now().toString());

                JSONArray updated = new JSONArray();
                updated.put(newSess);
                for (int i = 0; i < sessions.length(); i++) {
                    updated.put(sessions.get(i));
                }
                v.put("focusSessions", updated);
                v.put("updatedAt", Instant.now().toString());
                vaultStore.saveVaultJson(v.toString());
                cachedVault = v;
            }

            postAlertNotification(
                "Verdant Focus Complete",
                "Completed " + plannedMins + "m of \"" + title + "\". Logged to your offline vault.",
                2002
            );
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID_GUARD, buildGuardNotification(buildStatusLine(System.currentTimeMillis())));
            }
        } catch (Exception ignored) {}
    }

    private String detectForegroundPackage(long now) {
        UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return currentForegroundPkg;
        long start = (lastEventQueryMs > 0L) ? Math.max(now - 60_000L, lastEventQueryMs - 2000L) : (now - 60_000L);
        lastEventQueryMs = now;

        UsageEvents events = usm.queryEvents(start, now);
        UsageEvents.Event event = new UsageEvents.Event();
        while (events.hasNextEvent()) {
            events.getNextEvent(event);
            int type = event.getEventType();
            if (type == UsageEvents.Event.ACTIVITY_RESUMED) {
                currentForegroundPkg = event.getPackageName();
            } else if (type == UsageEvents.Event.SCREEN_NON_INTERACTIVE) {
                currentForegroundPkg = null;
            }
        }
        return currentForegroundPkg;
    }

    private int getTodayUsageMinutes(String pkg) {
        UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return 0;
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        List<UsageStats> stats = usm.queryUsageStats(
            UsageStatsManager.INTERVAL_DAILY, cal.getTimeInMillis(), System.currentTimeMillis()
        );
        long totalMs = 0L;
        if (stats != null) {
            for (UsageStats st : stats) {
                if (pkg.equals(st.getPackageName())) {
                    totalMs += st.getTotalTimeInForeground();
                }
            }
        }
        return (int) (totalMs / 60_000L);
    }

    private JSONObject findActiveSchedule(JSONArray blocks) {
        if (blocks == null) return null;
        Calendar cal = Calendar.getInstance();
        String[] daysArr = {"", "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
        int dow = cal.get(Calendar.DAY_OF_WEEK);
        String today = (dow >= 1 && dow <= 7) ? daysArr[dow] : "";
        int nowMins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);

        for (int i = 0; i < blocks.length(); i++) {
            JSONObject blk = blocks.optJSONObject(i);
            if (blk == null || !blk.optBoolean("enabled", false)) continue;
            JSONArray days = blk.optJSONArray("days");
            if (days == null) continue;
            boolean matchDay = false;
            for (int j = 0; j < days.length(); j++) {
                if (today.equals(days.optString(j))) {
                    matchDay = true;
                    break;
                }
            }
            if (!matchDay) continue;
            int start = hhmmToMins(blk.optString("startTime", "00:00"));
            int end = hhmmToMins(blk.optString("endTime", "00:00"));
            if (nowMins >= start && nowMins < end) return blk;
        }
        return null;
    }

    private int hhmmToMins(String hhmm) {
        String[] parts = hhmm.split(":");
        int h = 0;
        int m = 0;
        try {
            if (parts.length >= 1) h = Integer.parseInt(parts[0]);
            if (parts.length >= 2) m = Integer.parseInt(parts[1]);
        } catch (Exception ignored) {}
        return h * 60 + m;
    }

    private void postAlertNotification(String title, String message, int id) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
            this, id, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        Notification notif = new Notification.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(new Notification.BigTextStyle().bigText(message))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build();
        nm.notify(id, notif);
    }
}
