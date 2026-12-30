package com.flutterlocationtracking;

import android.app.AlarmManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.UserManager;
import android.provider.Settings;

import androidx.core.content.ContextCompat;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Inspects Android power/GPS/alarm states and opens system or OEM battery settings.
 */
public final class PowerHelper {
    private PowerHelper() {}

    public static boolean isUserUnlocked(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return true;
        UserManager um = (UserManager) context.getSystemService(Context.USER_SERVICE);
        if (um == null) return true;
        try {
            return um.isUserUnlocked();
        } catch (Exception e) {
            return true;
        }
    }

    public static boolean hasLocationPermission(Context context) {
        boolean fine = ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED;
        boolean coarse = ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED;
        return fine || coarse;
    }

    public static boolean isDataSaverBlocking(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        try {
            return cm.getRestrictBackgroundStatus() == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isLocationEnabled(Context context) {
        LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return lm.isLocationEnabled();
        }
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
    }

    public static boolean isPowerSaveMode(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm == null) return false;
        try {
            return pm.isPowerSaveMode();
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isIgnoringBatteryOptimizations(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm == null) return true;
        try {
            return pm.isIgnoringBatteryOptimizations(context.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean canScheduleExactAlarms(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return false;
        try {
            return am.canScheduleExactAlarms();
        } catch (Exception e) {
            return false;
        }
    }

    public static int getBatteryPercent(Context context) {
        try {
            Intent status = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (status == null) return -1;
            int level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            if (level < 0 || scale <= 0) return -1;
            return Math.round((level * 100f) / scale);
        } catch (Exception e) {
            return -1;
        }
    }

    public static Map<String, Object> getHealthStatusMap(Context context) {
        Map<String, Object> map = new HashMap<>();
        map.put("isTracking", TrackingConfig.isTracking(context));
        map.put("isLocationEnabled", isLocationEnabled(context));
        map.put("isPowerSaveMode", isPowerSaveMode(context));
        map.put("isIgnoringBatteryOptimizations", isIgnoringBatteryOptimizations(context));
        map.put("canScheduleExactAlarms", canScheduleExactAlarms(context));
        map.put("batteryPercent", getBatteryPercent(context));
        map.put("unsyncedCount", PointDatabase.getInstance(context).countUnsynced());
        map.put("manufacturer", Build.MANUFACTURER != null ? Build.MANUFACTURER : "");
        map.put("model", Build.MODEL != null ? Build.MODEL : "");
        map.put("sdkInt", Build.VERSION.SDK_INT);
        return map;
    }

    private static boolean tryStartActivity(Context context, Intent intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static boolean openAppDetailsSettings(Context context) {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.fromParts("package", context.getPackageName(), null));
        return tryStartActivity(context, intent);
    }

    public static boolean openBatteryOptimizationSettings(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Intent intent = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            if (tryStartActivity(context, intent)) return true;
        }
        return openAppDetailsSettings(context);
    }

    public static boolean openRequestIgnoreBatteryOptimizations(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !isIgnoringBatteryOptimizations(context)) {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + context.getPackageName()));
            if (tryStartActivity(context, intent)) return true;
        }
        return openBatteryOptimizationSettings(context);
    }

    public static boolean openPowerSaverSettings(Context context) {
        Intent intent = new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS);
        if (tryStartActivity(context, intent)) return true;
        return openAppDetailsSettings(context);
    }

    public static boolean openExactAlarmSettings(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent intent = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
            intent.setData(Uri.parse("package:" + context.getPackageName()));
            if (tryStartActivity(context, intent)) return true;
        }
        return false;
    }

    public static boolean openOemAutoStartSettings(Context context) {
        String brand = (Build.MANUFACTURER != null ? Build.MANUFACTURER : "").toLowerCase(Locale.US);
        String pkg = context.getPackageName();

        ComponentName[] candidates;
        if (brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco")) {
            Intent powerIntent = new Intent("miui.intent.action.POWER_HIDE_MODE_APP_LIST");
            powerIntent.addCategory(Intent.CATEGORY_DEFAULT);
            if (tryStartActivity(context, powerIntent)) return true;
            candidates = new ComponentName[]{
                    new ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                    new ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"),
            };
        } else if (brand.contains("oppo") || brand.contains("realme") || brand.contains("oneplus")) {
            candidates = new ComponentName[]{
                    new ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                    new ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                    new ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"),
                    new ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
                    new ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
                    new ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            };
        } else if (brand.contains("vivo") || brand.contains("iqoo")) {
            candidates = new ComponentName[]{
                    new ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                    new ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                    new ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                    new ComponentName("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
            };
        } else if (brand.contains("huawei") || brand.contains("honor")) {
            candidates = new ComponentName[]{
                    new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                    new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
                    new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
            };
        } else if (brand.contains("samsung")) {
            candidates = new ComponentName[]{
                    new ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                    new ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
                    new ComponentName("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity"),
            };
        } else if (brand.contains("asus")) {
            candidates = new ComponentName[]{
                    new ComponentName("com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity"),
            };
        } else {
            candidates = new ComponentName[0];
        }

        for (ComponentName cn : candidates) {
            Intent intent = new Intent().setComponent(cn);
            intent.putExtra("package_name", pkg);
            intent.putExtra("package_label", context.getApplicationInfo().loadLabel(context.getPackageManager()).toString());
            if (tryStartActivity(context, intent)) return true;
        }
        openAppDetailsSettings(context);
        return false;
    }
}
