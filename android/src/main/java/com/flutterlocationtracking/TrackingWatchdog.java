package com.flutterlocationtracking;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;

import androidx.core.app.AlarmManagerCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

/**
 * Manages the bounded CPU WakeLock, AlarmManager watchdog, and status alerts.
 */
public final class TrackingWatchdog {
    public static final String ACTION_WATCHDOG_CHECK = "com.flutterlocationtracking.ACTION_WATCHDOG_CHECK";
    public static final String ACTION_SYNC_RETRY = "com.flutterlocationtracking.ACTION_SYNC_RETRY";
    public static final int NOTIFICATION_ID = 7701;
    public static final int ALERT_NOTIFICATION_ID = 7702;
    private static final int WATCHDOG_REQUEST_ID = 7703;
    private static final int SYNC_RETRY_REQUEST_ID = 7704;
    private static final int RESTART_REQUEST_ID = 7705;
    private static final long ALERT_COOLDOWN_MS = 5 * 60_000L;
    private static final long WAKELOCK_CAP_MS = 12 * 60 * 60_000L;

    private static final Object LOCK_GUARD = new Object();
    private static PowerManager.WakeLock sWakeLock;

    private TrackingWatchdog() {}

    public static void ensureWakeLock(Context context, boolean enabled) {
        if (!enabled) {
            releaseWakeLock();
            return;
        }
        synchronized (LOCK_GUARD) {
            try {
                if (sWakeLock == null) {
                    PowerManager pm = (PowerManager) context
                            .getApplicationContext()
                            .getSystemService(Context.POWER_SERVICE);
                    if (pm == null) return;
                    sWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "flt:active_tracking");
                    sWakeLock.setReferenceCounted(false);
                }
                if (!sWakeLock.isHeld()) {
                    sWakeLock.acquire(WAKELOCK_CAP_MS);
                }
            } catch (Exception e) {
                PointDatabase.getInstance(context).appendLog("WARN", "WAKELOCK_FAIL", String.valueOf(e.getMessage()));
            }
        }
    }

    public static void releaseWakeLock() {
        synchronized (LOCK_GUARD) {
            try {
                if (sWakeLock != null && sWakeLock.isHeld()) {
                    sWakeLock.release();
                }
            } catch (Exception ignored) {}
        }
    }

    public static void schedule(Context context, int intervalSeconds) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;

        long delayMs = Math.max(15, intervalSeconds) * 1000L;
        long triggerAt = System.currentTimeMillis() + delayMs;
        PendingIntent pi = buildPendingIntent(context, PendingIntent.FLAG_UPDATE_CURRENT);

        try {
            if (PowerHelper.canScheduleExactAlarms(context)) {
                AlarmManagerCompat.setExactAndAllowWhileIdle(am, AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } else {
                AlarmManagerCompat.setAndAllowWhileIdle(am, AlarmManager.RTC_WAKEUP, triggerAt, pi);
            }
        } catch (SecurityException se) {
            try {
                AlarmManagerCompat.setAndAllowWhileIdle(am, AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } catch (Exception ignored) {}
        } catch (Exception e) {
            PointDatabase.getInstance(context).appendLog("WARN", "ALARM_FAIL", String.valueOf(e.getMessage()));
        }
    }

    public static void cancel(Context context) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = buildPendingIntent(context, ACTION_WATCHDOG_CHECK, WATCHDOG_REQUEST_ID, PendingIntent.FLAG_NO_CREATE);
        if (pi != null) {
            am.cancel(pi);
            pi.cancel();
        }
        PendingIntent restartPi = buildPendingIntent(context, ACTION_WATCHDOG_CHECK, RESTART_REQUEST_ID, PendingIntent.FLAG_NO_CREATE);
        if (restartPi != null) {
            am.cancel(restartPi);
            restartPi.cancel();
        }
    }

    public static void scheduleImmediateRestart(Context context, long delayMs) {
        scheduleAction(context, ACTION_WATCHDOG_CHECK, RESTART_REQUEST_ID, Math.max(1_000L, delayMs));
    }

    public static void scheduleSyncRetry(Context context, long delayMs) {
        scheduleAction(context, ACTION_SYNC_RETRY, SYNC_RETRY_REQUEST_ID, Math.max(5_000L, delayMs));
    }

    public static void cancelSyncRetry(Context context) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = buildPendingIntent(context, ACTION_SYNC_RETRY, SYNC_RETRY_REQUEST_ID, PendingIntent.FLAG_NO_CREATE);
        if (pi != null) {
            am.cancel(pi);
            pi.cancel();
        }
    }

    private static void scheduleAction(Context context, String action, int requestId, long delayMs) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long triggerAt = System.currentTimeMillis() + delayMs;
        PendingIntent pi = buildPendingIntent(context, action, requestId, PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            if (PowerHelper.canScheduleExactAlarms(context)) {
                AlarmManagerCompat.setExactAndAllowWhileIdle(am, AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } else {
                AlarmManagerCompat.setAndAllowWhileIdle(am, AlarmManager.RTC_WAKEUP, triggerAt, pi);
            }
        } catch (SecurityException se) {
            try {
                AlarmManagerCompat.setAndAllowWhileIdle(am, AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } catch (Exception ignored) {}
        } catch (Exception e) {
            PointDatabase.getInstance(context).appendLog("WARN", "ALARM_FAIL", String.valueOf(e.getMessage()));
        }
    }

    private static PendingIntent buildPendingIntent(Context context, int baseFlags) {
        return buildPendingIntent(context, ACTION_WATCHDOG_CHECK, WATCHDOG_REQUEST_ID, baseFlags);
    }

    private static PendingIntent buildPendingIntent(Context context, String action, int requestId, int baseFlags) {
        Intent intent = new Intent(context, TrackingInternalReceiver.class);
        intent.setAction(action);
        int flags = baseFlags;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(context, requestId, intent, flags);
    }

    @SuppressWarnings("deprecation")
    public static boolean isServiceRunning(Context context) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return false;
        String target = TrackingService.class.getName();
        for (ActivityManager.RunningServiceInfo info : am.getRunningServices(Integer.MAX_VALUE)) {
            if (target.equals(info.service.getClassName())) {
                return true;
            }
        }
        return false;
    }

    public static boolean startService(Context context) {
        try {
            Intent intent = new Intent(context, TrackingService.class);
            ContextCompat.startForegroundService(context, intent);
            return true;
        } catch (Exception e) {
            PointDatabase.getInstance(context).appendLog("ERROR", "SERVICE_START_FAIL", String.valueOf(e.getMessage()));
            return false;
        }
    }

    public static void ensureChannels(Context context, TrackingConfig config) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (nm.getNotificationChannel(config.notificationChannelId) == null) {
            NotificationChannel tracking = new NotificationChannel(
                    config.notificationChannelId,
                    config.notificationChannelName,
                    NotificationManager.IMPORTANCE_LOW
            );
            tracking.setDescription("Persistent notification while background location tracking is active.");
            nm.createNotificationChannel(tracking);
        }

        if (nm.getNotificationChannel(config.alertChannelId) == null) {
            NotificationChannel alert = new NotificationChannel(
                    config.alertChannelId,
                    config.alertChannelName,
                    NotificationManager.IMPORTANCE_HIGH
            );
            alert.setDescription("Alerts when GPS stops, Battery Saver activates, or restrictions block tracking.");
            alert.enableVibration(true);
            nm.createNotificationChannel(alert);
        }
    }

    public static void showAlert(Context context, TrackingConfig config, String title, String body, boolean force) {
        long now = System.currentTimeMillis();
        long lastAlert = TrackingConfig.getLastAlertAtMs(context);
        if (!force && lastAlert > 0 && (now - lastAlert) < ALERT_COOLDOWN_MS) {
            return;
        }
        ensureChannels(context, config);

        Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        PendingIntent contentIntent = null;
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                piFlags |= PendingIntent.FLAG_IMMUTABLE;
            }
            contentIntent = PendingIntent.getActivity(context, 0, launch, piFlags);
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, config.alertChannelId)
                .setSmallIcon(context.getApplicationInfo().icon)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true);
        if (contentIntent != null) {
            builder.setContentIntent(contentIntent);
        }

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(ALERT_NOTIFICATION_ID, builder.build());
                TrackingConfig.setLastAlertAtMs(context, now);
            } catch (SecurityException ignored) {
                // POST_NOTIFICATIONS not granted.
            }
        }
    }

    public static void clearAlert(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(ALERT_NOTIFICATION_ID);
        }
        TrackingConfig.setLastAlertAtMs(context, 0L);
    }
}
