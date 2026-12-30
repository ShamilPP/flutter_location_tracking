package com.flutterlocationtracking;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

public final class TrackingConfig {
    private static final String PREFS_NAME = "flt_native_prefs";
    private static final String KEY_CONFIG_JSON = "config_json";
    private static final String KEY_IS_TRACKING = "is_tracking";
    private static final String KEY_IS_STATIONARY = "is_stationary";
    private static final String KEY_LAST_POINT_MS = "last_point_at_ms";
    private static final String KEY_LAST_ALERT_MS = "last_alert_at_ms";
    private static final String KEY_SESSION_STARTED_MS = "session_started_at_ms";

    public final String sessionId;
    public final String deviceId;
    public final PositionFilter.Params filterParams;
    public final double stationaryRadiusM;
    public final long stopTimeoutMs;

    public final String syncUrl;
    public final String syncPayloadMode; // "envelope" or "array"
    public final Map<String, String> syncHeaders;
    public final int syncIntervalS;
    public final int batchSize;
    public final int autoSyncThreshold;
    public final int initialBackoffS;
    public final int maxBackoffS;
    public final Map<String, String> arrayFieldMap;

    public final String statusWebhookUrl;
    public final Map<String, String> statusWebhookHeaders;
    public final JSONObject statusWebhookExtra;

    public final String notificationChannelId;
    public final String notificationChannelName;
    public final String notificationTitle;
    public final String notificationText;
    public final String alertChannelId;
    public final String alertChannelName;

    public final int watchdogIntervalS;
    public final int heartbeatIntervalS;
    public final int staleAlertThresholdS;
    public final int providerFallbackS;
    public final int maxQueueSize;
    public final boolean wakeLockEnabled;
    public final boolean hardwareMotionEnabled;
    public final boolean stationaryGpsSleep;

    private TrackingConfig(
            String sessionId,
            String deviceId,
            PositionFilter.Params filterParams,
            double stationaryRadiusM,
            long stopTimeoutMs,
            String syncUrl,
            String syncPayloadMode,
            Map<String, String> syncHeaders,
            int syncIntervalS,
            int batchSize,
            int autoSyncThreshold,
            int initialBackoffS,
            int maxBackoffS,
            Map<String, String> arrayFieldMap,
            String statusWebhookUrl,
            Map<String, String> statusWebhookHeaders,
            JSONObject statusWebhookExtra,
            String notificationChannelId,
            String notificationChannelName,
            String notificationTitle,
            String notificationText,
            String alertChannelId,
            String alertChannelName,
            int watchdogIntervalS,
            int heartbeatIntervalS,
            int staleAlertThresholdS,
            int providerFallbackS,
            int maxQueueSize,
            boolean wakeLockEnabled,
            boolean hardwareMotionEnabled,
            boolean stationaryGpsSleep
    ) {
        this.sessionId = sessionId;
        this.deviceId = deviceId;
        this.filterParams = filterParams;
        this.stationaryRadiusM = stationaryRadiusM;
        this.stopTimeoutMs = stopTimeoutMs;
        this.syncUrl = syncUrl;
        this.syncPayloadMode = syncPayloadMode;
        this.syncHeaders = syncHeaders;
        this.syncIntervalS = Math.max(5, syncIntervalS);
        this.batchSize = Math.max(1, Math.min(batchSize, 500));
        this.autoSyncThreshold = Math.max(0, autoSyncThreshold);
        this.initialBackoffS = Math.max(2, initialBackoffS);
        this.maxBackoffS = Math.max(this.initialBackoffS, maxBackoffS);
        this.arrayFieldMap = arrayFieldMap != null ? arrayFieldMap : new HashMap<>();
        this.statusWebhookUrl = statusWebhookUrl;
        this.statusWebhookHeaders = statusWebhookHeaders;
        this.statusWebhookExtra = statusWebhookExtra;
        this.notificationChannelId = notificationChannelId;
        this.notificationChannelName = notificationChannelName;
        this.notificationTitle = notificationTitle;
        this.notificationText = notificationText;
        this.alertChannelId = alertChannelId;
        this.alertChannelName = alertChannelName;
        this.watchdogIntervalS = Math.max(15, watchdogIntervalS);
        this.heartbeatIntervalS = Math.max(10, heartbeatIntervalS);
        this.staleAlertThresholdS = Math.max(30, staleAlertThresholdS);
        this.providerFallbackS = Math.max(15, providerFallbackS);
        this.maxQueueSize = Math.max(500, maxQueueSize);
        this.wakeLockEnabled = wakeLockEnabled;
        this.hardwareMotionEnabled = hardwareMotionEnabled;
        this.stationaryGpsSleep = stationaryGpsSleep;
    }

    public static TrackingConfig fromMap(Map<String, Object> raw) {
        JSONObject json = new JSONObject(raw != null ? raw : new HashMap<>());
        return fromJson(json);
    }

    public static TrackingConfig fromJson(JSONObject json) {
        String sessionId = json.optString("sessionId", "");
        String deviceId = json.optString("deviceId", "");

        JSONObject filter = json.optJSONObject("filter");
        if (filter == null) filter = new JSONObject();
        PositionFilter.Params filterParams = new PositionFilter.Params(
                filter.optInt("movingIntervalS", 20),
                filter.optDouble("movingDistanceM", 35.0),
                filter.optDouble("angleChangeDeg", 30.0),
                filter.optInt("stationaryIntervalS", 180),
                filter.optDouble("normalMaxAccuracyM", 35.0),
                filter.optDouble("fallbackMaxAccuracyM", 55.0),
                filter.optDouble("extendedFallbackMaxAccuracyM", 75.0),
                filter.optDouble("maxSpeedMps", 36.0),
                filter.optDouble("minMoveSpeedMps", 1.0),
                filter.optDouble("minMoveDistanceM", 12.0),
                filter.optDouble("elasticityMultiplier", 1.0),
                filter.optBoolean("disableElasticity", false),
                filter.optInt("maxFixAgeS", PositionFilter.DEFAULT_MAX_FIX_AGE_S)
        );
        double stationaryRadiusM = filter.optDouble("stationaryRadiusM", 45.0);
        long stopTimeoutMs = filter.optLong("stopTimeoutS", 180L) * 1000L;

        JSONObject sync = json.optJSONObject("sync");
        if (sync == null) sync = new JSONObject();
        String syncUrl = sync.isNull("url") ? "" : sync.optString("url", "");
        String payloadMode = sync.optString("payloadMode", "envelope");
        Map<String, String> headers = readStringMap(sync.optJSONObject("headers"));
        Map<String, String> arrayFieldMap = readStringMap(sync.optJSONObject("arrayFieldMap"));
        String statusWebhookUrl = sync.isNull("statusWebhookUrl") ? "" : sync.optString("statusWebhookUrl", "");
        Map<String, String> statusHeaders = readStringMap(sync.optJSONObject("statusWebhookHeaders"));
        JSONObject statusExtra = sync.optJSONObject("statusWebhookExtra");
        if (statusExtra == null) statusExtra = new JSONObject();

        JSONObject notif = json.optJSONObject("notification");
        if (notif == null) notif = new JSONObject();

        return new TrackingConfig(
                sessionId,
                deviceId,
                filterParams,
                stationaryRadiusM,
                stopTimeoutMs,
                syncUrl,
                payloadMode,
                headers,
                sync.optInt("intervalS", 60),
                sync.optInt("batchSize", 150),
                sync.optInt("autoSyncThreshold", 15),
                sync.optInt("initialBackoffS", 10),
                sync.optInt("maxBackoffS", 300),
                arrayFieldMap,
                statusWebhookUrl,
                statusHeaders,
                statusExtra,
                notif.optString("channelId", "flt_tracking_channel"),
                notif.optString("channelName", "Location Tracking"),
                notif.optString("title", "Tracking Active"),
                notif.optString("text", "Recording location in background"),
                notif.optString("alertChannelId", "flt_alert_channel"),
                notif.optString("alertChannelName", "Tracking Alerts"),
                json.optInt("watchdogIntervalS", 120),
                json.optInt("heartbeatIntervalS", 120),
                json.optInt("staleAlertThresholdS", 300),
                json.optInt("providerFallbackS", 60),
                json.optInt("maxQueueSize", 50000),
                json.optBoolean("wakeLockEnabled", true),
                json.optBoolean("hardwareMotionEnabled", true),
                json.optBoolean("stationaryGpsSleep", true)
        );
    }

    private static Map<String, String> readStringMap(JSONObject obj) {
        Map<String, String> out = new HashMap<>();
        if (obj == null) return out;
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!obj.isNull(key)) {
                out.put(key, obj.optString(key, ""));
            }
        }
        return out;
    }

    public static void saveRawMap(Context context, Map<String, Object> raw) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String json = new JSONObject(raw).toString();
        prefs.edit().putString(KEY_CONFIG_JSON, json).putBoolean(KEY_IS_TRACKING, true).apply();
    }

    public static void updateSyncHeaders(
            Context context,
            Map<String, String> headers,
            Map<String, String> statusHeaders
    ) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_CONFIG_JSON, null);
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONObject root = new JSONObject(raw);
            JSONObject sync = root.optJSONObject("sync");
            if (sync == null) {
                sync = new JSONObject();
                root.put("sync", sync);
            }
            if (headers != null) {
                sync.put("headers", new JSONObject(headers));
            }
            if (statusHeaders != null) {
                sync.put("statusWebhookHeaders", new JSONObject(statusHeaders));
            }
            prefs.edit().putString(KEY_CONFIG_JSON, root.toString()).apply();
        } catch (JSONException ignored) {}
    }

    public static TrackingConfig load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String json = prefs.getString(KEY_CONFIG_JSON, null);
        if (json == null || json.isEmpty()) return null;
        try {
            return fromJson(new JSONObject(json));
        } catch (JSONException e) {
            return null;
        }
    }

    public static boolean isTracking(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_IS_TRACKING, false);
    }

    public static void setTracking(Context context, boolean tracking) {
        SharedPreferences.Editor editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_IS_TRACKING, tracking);
        if (!tracking) {
            editor.remove(KEY_LAST_ALERT_MS);
            editor.remove(KEY_SESSION_STARTED_MS);
            editor.putBoolean(KEY_IS_STATIONARY, false);
        }
        editor.apply();
    }

    public static long getSessionStartedAtMs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_SESSION_STARTED_MS, 0L);
    }

    public static void setSessionStartedAtMs(Context context, long tsMs) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_SESSION_STARTED_MS, tsMs)
                .apply();
    }

    public static boolean isStationary(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_IS_STATIONARY, false);
    }

    public static void setStationary(Context context, boolean stationary) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_IS_STATIONARY, stationary)
                .apply();
    }

    public static long getLastPointAtMs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_POINT_MS, 0L);
    }

    public static void setLastPointAtMs(Context context, long tsMs) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_POINT_MS, tsMs)
                .apply();
    }

    public static long getLastAlertAtMs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_ALERT_MS, 0L);
    }

    public static void setLastAlertAtMs(Context context, long tsMs) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_ALERT_MS, tsMs)
                .apply();
    }
}
