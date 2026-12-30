package com.flutterlocationtracking;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Non-exported receiver for internal AlarmManager watchdog and sync retry actions.
 * Runs off the main thread via goAsync() to avoid BroadcastReceiver ANRs on low-end devices.
 */
public final class TrackingInternalReceiver extends BroadcastReceiver {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        if (!PowerHelper.isUserUnlocked(context)) return;

        final String action = intent.getAction();
        final Context appCtx = context.getApplicationContext();
        final PendingResult pending = goAsync();

        EXECUTOR.execute(() -> {
            PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
            PowerManager.WakeLock wl = null;
            if (pm != null) {
                try {
                    wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "flt:internal_receiver");
                    wl.acquire(10_000L);
                } catch (Exception ignored) {}
            }
            try {
                handleAction(appCtx, action, intent);
            } finally {
                if (wl != null && wl.isHeld()) {
                    try {
                        wl.release();
                    } catch (Exception ignored) {}
                }
                pending.finish();
            }
        });
    }

    static void handleAction(Context context, String action, Intent intent) {
        PointDatabase db = PointDatabase.getInstance(context);

        if (TrackingWatchdog.ACTION_SYNC_RETRY.equals(action)) {
            if (db.countUnsynced() > 0) {
                db.appendLog("INFO", "SYNC_RETRY_ALARM", "Flushing queued offline points");
                SyncEngine.syncNowBlocking(context, true, null);
            } else {
                TrackingWatchdog.cancelSyncRetry(context);
            }
            return;
        }

        TrackingConfig config = TrackingConfig.load(context);
        if (config == null || !TrackingConfig.isTracking(context)) {
            StationaryGeofenceHelper.unregister(context);
            ActivityTransitionHelper.unregister(context);
            TrackingWatchdog.cancel(context);
            TrackingWatchdog.releaseWakeLock();
            return;
        }

        if (StationaryGeofenceHelper.ACTION_GEOFENCE_EXIT.equals(action)) {
            if (StationaryGeofenceHelper.isExitEvent(intent)) {
                db.appendLog("INFO", "GEOFENCE_EXIT_WAKE", "Left stationary fence; resuming high-accuracy GPS");
                wakeToMoving(context, config);
            }
            return;
        }

        if (ActivityTransitionHelper.ACTION_ACTIVITY_TRANSITION.equals(action)) {
            if (ActivityTransitionHelper.isMovingWakeEvent(intent)) {
                db.appendLog("INFO", "ACTIVITY_WAKE", "Activity Transition detected movement");
                wakeToMoving(context, config);
            }
            return;
        }

        // Only keep the long-lived CPU WakeLock held while MOVING (saves major battery when still).
        if (TrackingConfig.isStationary(context) && config.stationaryGpsSleep) {
            TrackingWatchdog.releaseWakeLock();
        } else {
            TrackingWatchdog.ensureWakeLock(context, config.wakeLockEnabled);
        }
        TrackingWatchdog.schedule(context, config.watchdogIntervalS);

        if (!TrackingWatchdog.ACTION_WATCHDOG_CHECK.equals(action)) return;

        if (!PowerHelper.hasLocationPermission(context)) {
            db.appendLog("ERROR", "PERMISSION_REVOKED", "Location permission revoked while tracking");
            TrackingWatchdog.showAlert(
                    context,
                    config,
                    "Location Permission Needed",
                    "Location permission was revoked while tracking. Tap to restore it.",
                    false
            );
            return;
        }

        if (!PowerHelper.isLocationEnabled(context)) {
            TrackingWatchdog.showAlert(
                    context,
                    config,
                    "GPS Turned Off",
                    "Location service is off while tracking.",
                    false
            );
            return;
        }

        boolean powerSaveOn = PowerHelper.isPowerSaveMode(context);
        boolean unrestricted = PowerHelper.isIgnoringBatteryOptimizations(context);

        if (powerSaveOn) {
            db.appendLog("WARN", "WATCHDOG_POWER_SAVE", "Power Save active");
            TrackingWatchdog.showAlert(
                    context,
                    config,
                    "Battery Saver Active",
                    "Power Saving mode is on and may freeze GPS tracking. Turn it off to continue.",
                    false
            );
        } else if (!unrestricted) {
            db.appendLog("WARN", "WATCHDOG_BATTERY_RESTRICTED", "Optimization re-enabled");
            TrackingWatchdog.showAlert(
                    context,
                    config,
                    "Battery Is Restricted",
                    "Battery optimization is turned on. Set this app to Unrestricted / Don't optimize.",
                    false
            );
        }

        if (!TrackingWatchdog.isServiceRunning(context)) {
            db.appendLog("WARN", "WATCHDOG_RESTART", "Restarting stopped TrackingService");
            if (!TrackingWatchdog.startService(context)) {
                TrackingWatchdog.showAlert(
                        context,
                        config,
                        "Tracking Service Stopped",
                        "Android stopped background tracking. Tap to reopen and resume.",
                        false
                );
                return;
            }
        }

        long lastPointMs = TrackingConfig.getLastPointAtMs(context);
        // Skip stale-GPS alerts while intentionally sleeping in STATIONARY mode
        // so indoor office/visit stays never trigger false alarms.
        if (lastPointMs > 0
                && !powerSaveOn
                && unrestricted
                && !(TrackingConfig.isStationary(context) && config.stationaryGpsSleep)) {
            long staleMs = System.currentTimeMillis() - lastPointMs;
            if (staleMs >= config.staleAlertThresholdS * 1000L) {
                long mins = staleMs / 60_000L;
                String label = mins >= 1 ? mins + "m" : (staleMs / 1000L) + "s";
                db.appendLog("WARN", "WATCHDOG_STALE", "No point for " + label);
                TrackingWatchdog.showAlert(
                        context,
                        config,
                        "GPS Storing Stopped",
                        "No new GPS point saved for " + label + ". Check GPS & OEM Smart Control settings.",
                        false
                );
            }
        }
    }

    private static void wakeToMoving(Context context, TrackingConfig config) {
        TrackingConfig.setStationary(context, false);
        StationaryGeofenceHelper.unregister(context);
        TrackingWatchdog.ensureWakeLock(context, config.wakeLockEnabled);
        TrackingWatchdog.schedule(context, config.watchdogIntervalS);
        if (!PowerHelper.hasLocationPermission(context)) return;
        try {
            Intent wake = new Intent(context, TrackingService.class);
            wake.setAction(TrackingService.ACTION_MOTION_WAKE);
            androidx.core.content.ContextCompat.startForegroundService(context, wake);
        } catch (Exception e) {
            PointDatabase.getInstance(context).appendLog("WARN", "WAKE_SERVICE_FAIL", String.valueOf(e.getMessage()));
        }
    }
}
