package com.flutterlocationtracking;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.location.LocationManager;
import android.os.PowerManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Exported receiver handling ONLY protected OS system broadcasts (boot, update,
 * GPS toggle, Battery Saver change). Internal watchdog/retry alarms live in the
 * non-exported TrackingInternalReceiver to prevent third-party broadcast spoofing.
 */
public final class TrackingReceiver extends BroadcastReceiver {
    private static final String ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON";
    private static final String ACTION_POWER_SAVE_MODE_CHANGED = "android.os.action.POWER_SAVE_MODE_CHANGED";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        final String action = intent.getAction();

        // Only allow expected system broadcasts on this exported receiver.
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !ACTION_QUICKBOOT_POWERON.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && !LocationManager.PROVIDERS_CHANGED_ACTION.equals(action)
                && !ACTION_POWER_SAVE_MODE_CHANGED.equals(action)) {
            return;
        }

        // Guard against Direct Boot (locked phone after reboot before first unlock).
        if (!PowerHelper.isUserUnlocked(context)) {
            return;
        }

        final Context appCtx = context.getApplicationContext();
        final PendingResult pending = goAsync();

        EXECUTOR.execute(() -> {
            PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
            PowerManager.WakeLock wl = null;
            if (pm != null) {
                try {
                    wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "flt:system_receiver");
                    wl.acquire(10_000L);
                } catch (Exception ignored) {}
            }

            try {
                handleSystemEvent(appCtx, action);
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

    private static void handleSystemEvent(Context context, String action) {
        TrackingConfig config = TrackingConfig.load(context);
        if (config == null || !TrackingConfig.isTracking(context)) {
            TrackingWatchdog.cancel(context);
            TrackingWatchdog.releaseWakeLock();
            return;
        }

        PointDatabase db = PointDatabase.getInstance(context);
        if (TrackingConfig.isStationary(context) && config.stationaryGpsSleep) {
            TrackingWatchdog.releaseWakeLock();
        } else {
            TrackingWatchdog.ensureWakeLock(context, config.wakeLockEnabled);
        }
        TrackingWatchdog.schedule(context, config.watchdogIntervalS);

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || ACTION_QUICKBOOT_POWERON.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            db.appendLog("INFO", "RECOVERY_TRIGGER", action);
            if (!PowerHelper.hasLocationPermission(context)) {
                db.appendLog("ERROR", "PERMISSION_REVOKED", "Cannot restart after " + action);
                TrackingWatchdog.showAlert(
                        context,
                        config,
                        "Tracking Needs Permission",
                        "Tap to restore location permission and resume tracking.",
                        true
                );
                return;
            }
            if (!TrackingWatchdog.startService(context)) {
                TrackingWatchdog.showAlert(
                        context,
                        config,
                        "Tracking Needs Resume",
                        "Tap to reopen and resume background location tracking.",
                        true
                );
            }
            return;
        }

        if (LocationManager.PROVIDERS_CHANGED_ACTION.equals(action)) {
            if (!PowerHelper.isLocationEnabled(context)) {
                db.appendLog("WARN", "GPS_OFF", "Location provider disabled");
                TrackingWatchdog.showAlert(
                        context,
                        config,
                        "GPS Turned Off",
                        "Location service was turned off while tracking. Turn GPS back on to resume.",
                        true
                );
            } else {
                db.appendLog("INFO", "GPS_ON", "Location provider enabled");
                TrackingWatchdog.clearAlert(context);
                if (PowerHelper.hasLocationPermission(context) && !TrackingWatchdog.isServiceRunning(context)) {
                    TrackingWatchdog.startService(context);
                }
            }
            return;
        }

        if (ACTION_POWER_SAVE_MODE_CHANGED.equals(action)) {
            if (PowerHelper.isPowerSaveMode(context)) {
                db.appendLog("WARN", "POWER_SAVE_ON", "Battery Saver activated");
                TrackingWatchdog.showAlert(
                        context,
                        config,
                        "Battery Saver Active",
                        "Battery Saver / Power Saving may stop background GPS. Turn it off or set battery usage to Unrestricted.",
                        true
                );
            } else {
                db.appendLog("INFO", "POWER_SAVE_OFF", "Battery Saver disabled");
                TrackingWatchdog.clearAlert(context);
            }
            if (PowerHelper.hasLocationPermission(context) && !TrackingWatchdog.isServiceRunning(context)) {
                TrackingWatchdog.startService(context);
            }
        }
    }
}
