package com.verdant.focus;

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
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class FocusGuardService extends Service {
    public static final String CHANNEL_GUARD = "verdant_guard_channel";
    public static final String CHANNEL_ALERTS = "verdant_alerts_channel";
    public static final int NOTIF_ID_GUARD = 1001;
    public static final String EXTRA_STATE_JSON = "state_json";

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
                nm.createNotificationChannel(ch);
            }
            if (nm.getNotificationChannel(CHANNEL_ALERTS) == null) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ALERTS, "Verdant Mindful Nudges", NotificationManager.IMPORTANCE_DEFAULT
                );
                ch.setDescription("Break, posture, hydration, and focus reminders");
                nm.createNotificationChannel(ch);
            }
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private JSONObject latestState = null;
    private String lastCheckedPackage = "";
    private long lastOverlayAtMs = 0L;
    private final Map<String, Long> lastReminderFiredMs = new HashMap<>();

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                checkForegroundAppAndReminders();
            } catch (Exception ignored) {}
            handler.postDelayed(this, 1500L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannels(this);
        isRunning = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String raw = intent.getStringExtra(EXTRA_STATE_JSON);
            if (raw != null && !raw.isEmpty()) {
                try {
                    latestState = new JSONObject(raw);
                } catch (Exception ignored) {}
            }
        }
        String title = latestState != null ? latestState.optString("timerTitle", "Focus Shield Active") : "Focus Shield Active";
        boolean runningTimer = latestState != null && latestState.optBoolean("timerRunning", false);
        String body = runningTimer
            ? "Deep focus active: " + title
            : "Monitoring your guarded apps & recurring focus blocks offline";

        startForeground(NOTIF_ID_GUARD, buildGuardNotification(body));
        handler.removeCallbacks(pollRunnable);
        handler.post(pollRunnable);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        handler.removeCallbacks(pollRunnable);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification buildGuardNotification(String contentText) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        return new Notification.Builder(this, CHANNEL_GUARD)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("Verdant Focus")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(pi)
            .build();
    }

    private void checkForegroundAppAndReminders() {
        if (latestState == null) return;
        JSONObject vault = latestState.optJSONObject("vault");
        if (vault == null) return;
        JSONObject profile = vault.optJSONObject("profile");
        int pauseSeconds = profile != null ? Math.max(5, Math.min(60, profile.optInt("pauseSeconds", 12))) : 12;

        long now = System.currentTimeMillis();
        JSONArray reminders = vault.optJSONArray("reminders");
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
                    postReminderNotification(
                        rem.optString("title", "Verdant Nudge"),
                        rem.optString("message", "Pause for a mindful breath."),
                        id.hashCode()
                    );
                }
            }
        }

        if (!Settings.canDrawOverlays(this)) return;
        String fgPkg = detectForegroundPackage();
        if (fgPkg == null || fgPkg.equals(getPackageName())) return;
        if (fgPkg.equals(lastCheckedPackage) && (now - lastOverlayAtMs < 4000L)) return;

        JSONArray blockedItems = vault.optJSONArray("blockedItems");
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
        if (matchedRule == null) {
            lastCheckedPackage = fgPkg;
            return;
        }

        boolean timerRunning = latestState.optBoolean("timerRunning", false);
        boolean timerStrict = latestState.optBoolean("strictMode", false);
        JSONObject activeSchedule = findActiveSchedule(vault.optJSONArray("focusBlocks"));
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
            lastCheckedPackage = fgPkg;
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

    private String detectForegroundPackage() {
        UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return null;
        long end = System.currentTimeMillis();
        UsageEvents events = usm.queryEvents(end - 10_000L, end);
        UsageEvents.Event event = new UsageEvents.Event();
        String lastPkg = null;
        while (events.hasNextEvent()) {
            events.getNextEvent(event);
            if (event.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) {
                lastPkg = event.getPackageName();
            }
        }
        return lastPkg;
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

    private void postReminderNotification(String title, String message, int id) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Notification notif = new Notification.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Verdant · " + title)
            .setContentText(message)
            .setStyle(new Notification.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .build();
        nm.notify(id, notif);
    }
}
