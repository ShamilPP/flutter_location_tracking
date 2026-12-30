package com.flutterlocationtracking;

import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

public final class GeoPointRecord {
    public final long id;
    public final String sessionId;
    public final String deviceId;
    public final double latitude;
    public final double longitude;
    public final double accuracy;
    public final double altitude;
    public final double speed;
    public final double heading;
    public final boolean isMoving;
    public final boolean isMock;
    public final double distanceFromPrevM;
    public final long recordedAtMs;
    public final boolean synced;
    public final String provider;

    public GeoPointRecord(
            long id,
            String sessionId,
            String deviceId,
            double latitude,
            double longitude,
            double accuracy,
            double altitude,
            double speed,
            double heading,
            boolean isMoving,
            boolean isMock,
            double distanceFromPrevM,
            long recordedAtMs,
            boolean synced,
            String provider
    ) {
        this.id = id;
        this.sessionId = sessionId;
        this.deviceId = deviceId;
        this.latitude = latitude;
        this.longitude = longitude;
        this.accuracy = accuracy;
        this.altitude = altitude;
        this.speed = speed;
        this.heading = heading;
        this.isMoving = isMoving;
        this.isMock = isMock;
        this.distanceFromPrevM = distanceFromPrevM;
        this.recordedAtMs = recordedAtMs;
        this.synced = synced;
        this.provider = provider != null ? provider : "";
    }

    public static String toIsoUtc(long epochMs) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date(epochMs));
    }

    public JSONObject toRestRowJson() throws JSONException {
        return toRestRowJson(null);
    }

    public JSONObject toRestRowJson(Map<String, String> fieldMap) throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put(keyFor(fieldMap, "session_id"), sessionId);
        obj.put(keyFor(fieldMap, "device_id"), deviceId);
        obj.put(keyFor(fieldMap, "local_point_id"), id);
        obj.put(keyFor(fieldMap, "latitude"), latitude);
        obj.put(keyFor(fieldMap, "longitude"), longitude);
        obj.put(keyFor(fieldMap, "accuracy"), accuracy);
        obj.put(keyFor(fieldMap, "altitude"), altitude);
        obj.put(keyFor(fieldMap, "speed"), speed);
        obj.put(keyFor(fieldMap, "heading"), heading);
        obj.put(keyFor(fieldMap, "is_moving"), isMoving);
        obj.put(keyFor(fieldMap, "distance_from_prev_m"), distanceFromPrevM);
        obj.put(keyFor(fieldMap, "recorded_at"), toIsoUtc(recordedAtMs));
        return obj;
    }

    private static String keyFor(Map<String, String> fieldMap, String defaultKey) {
        if (fieldMap != null) {
            String mapped = fieldMap.get(defaultKey);
            if (mapped != null && !mapped.isEmpty()) {
                return mapped;
            }
        }
        return defaultKey;
    }

    public JSONObject toEnvelopePointJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("lat", latitude);
        obj.put("lng", longitude);
        obj.put("accuracy", accuracy);
        obj.put("altitude", altitude);
        obj.put("speed", speed);
        obj.put("heading", heading);
        obj.put("is_moving", isMoving);
        obj.put("is_mock", isMock);
        obj.put("distance_from_prev_m", distanceFromPrevM);
        obj.put("provider", provider);
        obj.put("recorded_at", toIsoUtc(recordedAtMs));
        return obj;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new HashMap<>();
        map.put("id", id);
        map.put("sessionId", sessionId);
        map.put("deviceId", deviceId);
        map.put("latitude", latitude);
        map.put("longitude", longitude);
        map.put("accuracy", accuracy);
        map.put("altitude", altitude);
        map.put("speed", speed);
        map.put("heading", heading);
        map.put("isMoving", isMoving);
        map.put("isMock", isMock);
        map.put("distanceFromPrevM", distanceFromPrevM);
        map.put("recordedAtMs", recordedAtMs);
        map.put("synced", synced);
        map.put("provider", provider);
        return map;
    }
}
