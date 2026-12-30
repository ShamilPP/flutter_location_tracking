package com.flutterlocationtracking;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single-threaded background HTTP batch uploader supporting envelope and array
 * payload modes, optional device status webhook, follow-up pending queueing,
 * exponential backoff, and AlarmManager retry scheduling after stop/offline.
 */
public final class SyncEngine {
    private static final int CONNECT_TIMEOUT_MS = 8_000;
    private static final int READ_TIMEOUT_MS = 10_000;
    private static final int MAX_BATCHES_PER_RUN = 10;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
    private static final AtomicBoolean SYNC_PENDING = new AtomicBoolean(false);
    private static final AtomicBoolean SYNC_PENDING_FORCE = new AtomicBoolean(false);
    private static volatile int sFailureCount = 0;
    private static volatile long sNextAllowedSyncMs = 0L;

    private SyncEngine() {}

    public static void syncAsync(Context context, boolean force, GeoPointRecord latestPoint) {
        final Context appCtx = context.getApplicationContext();
        if (IN_FLIGHT.get()) {
            SYNC_PENDING.set(true);
            if (force) SYNC_PENDING_FORCE.set(true);
            return;
        }
        EXECUTOR.execute(() -> syncNowBlocking(appCtx, force, latestPoint));
    }

    public static boolean syncNowBlocking(Context context, boolean force, GeoPointRecord latestPoint) {
        long now = System.currentTimeMillis();
        if (!force && now < sNextAllowedSyncMs) {
            return false;
        }
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            SYNC_PENDING.set(true);
            if (force) SYNC_PENDING_FORCE.set(true);
            return false;
        }

        PointDatabase db = PointDatabase.getInstance(context);
        boolean lastResult = false;
        try {
            TrackingConfig config = TrackingConfig.load(context);
            if (config == null) return false;

            boolean hasPointsUrl = config.syncUrl != null && !config.syncUrl.isEmpty();
            boolean hasStatusUrl = config.statusWebhookUrl != null && !config.statusWebhookUrl.isEmpty();
            if (!hasPointsUrl && !hasStatusUrl) {
                return true;
            }

            if (PowerHelper.isDataSaverBlocking(context)) {
                db.appendLog("WARN", "DATA_SAVER_ON", "Background data saver enabled; sync may be deferred");
            }

            boolean allOk = true;
            GeoPointRecord lastSent = latestPoint != null ? latestPoint : db.getLastPoint(config.sessionId);

            if (hasPointsUrl) {
                boolean sentAny = false;
                for (int round = 0; round < MAX_BATCHES_PER_RUN; round++) {
                    List<GeoPointRecord> batch = db.getUnsyncedPoints(config.batchSize);
                    if (batch.isEmpty()) {
                        if (!sentAny
                                && TrackingConfig.isTracking(context)
                                && "envelope".equalsIgnoreCase(config.syncPayloadMode)) {
                            String body = buildEnvelopeBody(context, config, batch);
                            boolean ok = postJson(config.syncUrl, body, config.syncHeaders, db, "SYNC_HEARTBEAT");
                            if (!ok) allOk = false;
                        }
                        break;
                    }

                    String body = "array".equalsIgnoreCase(config.syncPayloadMode)
                            ? buildArrayBody(batch, config.arrayFieldMap)
                            : buildEnvelopeBody(context, config, batch);

                    boolean ok = postJson(config.syncUrl, body, config.syncHeaders, db, "SYNC_BATCH");
                    if (!ok) {
                        allOk = false;
                        break;
                    }

                    sentAny = true;
                    List<Long> ids = new ArrayList<>(batch.size());
                    for (GeoPointRecord p : batch) ids.add(p.id);
                    db.markPointsSynced(ids);
                    lastSent = batch.get(batch.size() - 1);

                    if (batch.size() < config.batchSize) {
                        break;
                    }
                }
            }

            if (hasStatusUrl) {
                String statusBody = buildStatusWebhookBody(context, config, lastSent);
                boolean statusOk = postJson(
                        config.statusWebhookUrl,
                        statusBody,
                        config.statusWebhookHeaders,
                        db,
                        "STATUS_WEBHOOK"
                );
                if (!statusOk) allOk = false;
            }

            int remaining = db.countUnsynced();
            if (allOk && remaining == 0) {
                sFailureCount = 0;
                sNextAllowedSyncMs = System.currentTimeMillis() + (config.syncIntervalS * 1000L);
                TrackingWatchdog.cancelSyncRetry(context);
            } else {
                long delayMs = allOk
                        ? 5_000L
                        : PositionFilter.computeBackoffMs(
                                sFailureCount,
                                config.initialBackoffS * 1000L,
                                config.maxBackoffS * 1000L
                        );
                if (!allOk) {
                    sFailureCount = Math.min(sFailureCount + 1, 16);
                }
                sNextAllowedSyncMs = System.currentTimeMillis() + delayMs;
                if (remaining > 0 || !allOk) {
                    TrackingWatchdog.scheduleSyncRetry(context, delayMs);
                }
            }
            lastResult = allOk;
            return allOk;
        } catch (Exception e) {
            db.appendLog("ERROR", "SYNC_EXCEPTION", String.valueOf(e.getMessage()));
            TrackingWatchdog.scheduleSyncRetry(context, 30_000L);
            return false;
        } finally {
            IN_FLIGHT.set(false);
            if (SYNC_PENDING.compareAndSet(true, false)) {
                boolean followUpForce = SYNC_PENDING_FORCE.compareAndSet(true, false);
                syncAsync(context, followUpForce, null);
            }
        }
    }

    private static String buildArrayBody(List<GeoPointRecord> batch, Map<String, String> fieldMap) throws JSONException {
        JSONArray arr = new JSONArray();
        for (GeoPointRecord p : batch) {
            arr.put(p.toRestRowJson(fieldMap));
        }
        return arr.toString();
    }

    private static String buildEnvelopeBody(
            Context context,
            TrackingConfig config,
            List<GeoPointRecord> batch
    ) throws JSONException {
        JSONObject root = new JSONObject();
        root.put("device_id", config.deviceId);
        root.put("session_id", config.sessionId);
        root.put("is_tracking", TrackingConfig.isTracking(context));
        root.put("gps_enabled", PowerHelper.isLocationEnabled(context));
        root.put("power_save_on", PowerHelper.isPowerSaveMode(context));
        root.put("battery_unrestricted", PowerHelper.isIgnoringBatteryOptimizations(context));
        root.put("exact_alarm_allowed", PowerHelper.canScheduleExactAlarms(context));
        root.put("battery_pct", PowerHelper.getBatteryPercent(context));
        root.put("sent_at", GeoPointRecord.toIsoUtc(System.currentTimeMillis()));

        JSONArray arr = new JSONArray();
        for (GeoPointRecord p : batch) {
            arr.put(p.toEnvelopePointJson());
        }
        root.put("points", arr);
        return root.toString();
    }

    private static String buildStatusWebhookBody(
            Context context,
            TrackingConfig config,
            GeoPointRecord lastPoint
    ) throws JSONException {
        JSONObject root = new JSONObject();
        Iterator<String> keys = config.statusWebhookExtra.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            root.put(key, config.statusWebhookExtra.get(key));
        }

        root.put("id", config.deviceId);
        boolean isTracking = TrackingConfig.isTracking(context);
        root.put("is_tracking", isTracking);
        root.put("gps_enabled", PowerHelper.isLocationEnabled(context));
        root.put("last_seen_at", GeoPointRecord.toIsoUtc(System.currentTimeMillis()));

        if (lastPoint != null) {
            root.put("last_latitude", lastPoint.latitude);
            root.put("last_longitude", lastPoint.longitude);
            root.put("last_accuracy", lastPoint.accuracy);
            root.put("last_altitude", lastPoint.altitude);
            root.put("last_speed_mps", isTracking ? lastPoint.speed : 0.0);
            root.put("last_heading", lastPoint.heading);
            root.put("last_is_moving", isTracking && lastPoint.isMoving);
        } else if (!isTracking) {
            root.put("last_is_moving", false);
        }
        return root.toString();
    }

    private static boolean postJson(
            String urlStr,
            String jsonBody,
            Map<String, String> headers,
            PointDatabase db,
            String tag
    ) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        conn.setRequestProperty(entry.getKey(), entry.getValue());
                    }
                }
            }

            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
                os.flush();
            }

            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                return true;
            }
            if (code == HttpURLConnection.HTTP_UNAUTHORIZED) {
                Map<String, Object> ev = new HashMap<>();
                ev.put("type", "auth_expired");
                ev.put("statusCode", code);
                TrackingService.emitExternal(ev);
            }
            db.appendLog("WARN", tag + "_HTTP_" + code, "Non-2xx response from endpoint");
            return false;
        } catch (Exception e) {
            db.appendLog("WARN", tag + "_FAIL", String.valueOf(e.getMessage()));
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
