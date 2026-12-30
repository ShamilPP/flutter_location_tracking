package com.flutterlocationtracking;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Thread-safe SQLite WAL offline queue and diagnostic ring-buffer logger.
 */
public final class PointDatabase extends SQLiteOpenHelper {
    private static final String DB_NAME = "flutter_location_tracking.db";
    private static final int DB_VERSION = 1;
    private static final int MAX_LOG_ROWS = 1000;

    private static volatile PointDatabase sInstance;
    private int pointInsertsSincePrune = 0;
    private int logInsertsSincePrune = 0;

    public static PointDatabase getInstance(Context context) {
        if (sInstance == null) {
            synchronized (PointDatabase.class) {
                if (sInstance == null) {
                    sInstance = new PointDatabase(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private PointDatabase(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.enableWriteAheadLogging();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE IF NOT EXISTS points (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                        "session_id TEXT NOT NULL," +
                        "device_id TEXT NOT NULL," +
                        "latitude REAL NOT NULL," +
                        "longitude REAL NOT NULL," +
                        "accuracy REAL NOT NULL," +
                        "altitude REAL NOT NULL," +
                        "speed REAL NOT NULL," +
                        "heading REAL NOT NULL," +
                        "is_moving INTEGER NOT NULL," +
                        "is_mock INTEGER NOT NULL," +
                        "distance_from_prev_m REAL NOT NULL," +
                        "recorded_at_ms INTEGER NOT NULL," +
                        "synced INTEGER NOT NULL DEFAULT 0," +
                        "provider TEXT NOT NULL DEFAULT ''," +
                        "UNIQUE(session_id, recorded_at_ms, latitude, longitude)" +
                        ")"
        );
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_points_synced ON points(synced, id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_points_session ON points(session_id, recorded_at_ms)");

        db.execSQL(
                "CREATE TABLE IF NOT EXISTS logs (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                        "timestamp_ms INTEGER NOT NULL," +
                        "level TEXT NOT NULL," +
                        "event TEXT NOT NULL," +
                        "message TEXT NOT NULL" +
                        ")"
        );
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Future schema migrations go here.
    }

    public synchronized GeoPointRecord insertPoint(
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
            String provider,
            int maxQueueSize
    ) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("session_id", sessionId);
        cv.put("device_id", deviceId);
        cv.put("latitude", latitude);
        cv.put("longitude", longitude);
        cv.put("accuracy", accuracy);
        cv.put("altitude", altitude);
        cv.put("speed", speed);
        cv.put("heading", heading);
        cv.put("is_moving", isMoving ? 1 : 0);
        cv.put("is_mock", isMock ? 1 : 0);
        cv.put("distance_from_prev_m", distanceFromPrevM);
        cv.put("recorded_at_ms", recordedAtMs);
        cv.put("synced", 0);
        cv.put("provider", provider != null ? provider : "");

        long id = db.insertWithOnConflict("points", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
        if (id == -1L) {
            return null;
        }
        pointInsertsSincePrune++;
        if (pointInsertsSincePrune >= 100) {
            pointInsertsSincePrune = 0;
            pruneQueueIfNeeded(db, maxQueueSize);
        }
        return new GeoPointRecord(
                id, sessionId, deviceId, latitude, longitude, accuracy, altitude,
                speed, heading, isMoving, isMock, distanceFromPrevM, recordedAtMs, false, provider
        );
    }

    private void pruneQueueIfNeeded(SQLiteDatabase db, int maxQueueSize) {
        int cap = Math.max(500, maxQueueSize);
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM points", null);
        try {
            if (c.moveToFirst() && c.getInt(0) > cap) {
                int excess = c.getInt(0) - cap;
                db.execSQL(
                        "DELETE FROM points WHERE id IN (" +
                                "SELECT id FROM points ORDER BY synced DESC, id ASC LIMIT ?" +
                                ")",
                        new Object[]{excess}
                );
            }
        } finally {
            c.close();
        }
    }

    public synchronized GeoPointRecord getLastPoint(String sessionId) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT * FROM points WHERE session_id = ? ORDER BY recorded_at_ms DESC, id DESC LIMIT 1",
                new String[]{sessionId}
        );
        try {
            if (c.moveToFirst()) return readPoint(c);
            return null;
        } finally {
            c.close();
        }
    }

    public static final class SessionStats {
        public final long pointsCount;
        public final double totalDistanceM;

        public SessionStats(long pointsCount, double totalDistanceM) {
            this.pointsCount = pointsCount;
            this.totalDistanceM = totalDistanceM;
        }
    }

    public synchronized SessionStats getSessionStats(String sessionId) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT COUNT(*), COALESCE(SUM(distance_from_prev_m), 0) FROM points WHERE session_id = ?",
                new String[]{sessionId}
        );
        try {
            if (c.moveToFirst()) {
                return new SessionStats(c.getLong(0), c.getDouble(1));
            }
            return new SessionStats(0L, 0.0);
        } finally {
            c.close();
        }
    }

    public synchronized List<GeoPointRecord> getUnsyncedPoints(int limit) {
        List<GeoPointRecord> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT * FROM points WHERE synced = 0 ORDER BY id ASC LIMIT ?",
                new String[]{String.valueOf(Math.max(1, limit))}
        );
        try {
            while (c.moveToNext()) out.add(readPoint(c));
        } finally {
            c.close();
        }
        return out;
    }

    public synchronized void markPointsSynced(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues cv = new ContentValues();
            cv.put("synced", 1);
            for (Long id : ids) {
                if (id != null) {
                    db.update("points", cv, "id = ?", new String[]{String.valueOf(id)});
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public synchronized int countUnsynced() {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM points WHERE synced = 0", null);
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    public synchronized List<GeoPointRecord> getPointsForSession(String sessionId, int limit, int offset) {
        List<GeoPointRecord> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT * FROM points WHERE session_id = ? ORDER BY recorded_at_ms ASC, id ASC LIMIT ? OFFSET ?",
                new String[]{sessionId, String.valueOf(Math.max(1, limit)), String.valueOf(Math.max(0, offset))}
        );
        try {
            while (c.moveToNext()) out.add(readPoint(c));
        } finally {
            c.close();
        }
        return out;
    }

    public synchronized void appendLog(String level, String event, String message) {
        try {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("timestamp_ms", System.currentTimeMillis());
            cv.put("level", level != null ? level : "INFO");
            cv.put("event", event != null ? event : "");
            cv.put("message", message != null ? message : "");
            db.insert("logs", null, cv);

            logInsertsSincePrune++;
            if (logInsertsSincePrune >= 50) {
                logInsertsSincePrune = 0;
                db.execSQL(
                        "DELETE FROM logs WHERE id NOT IN (SELECT id FROM logs ORDER BY id DESC LIMIT ?)",
                        new Object[]{MAX_LOG_ROWS}
                );
            }
        } catch (Exception ignored) {
            // Diagnostics must never crash tracking.
        }
    }

    public synchronized List<Map<String, Object>> getLogs(int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT id, timestamp_ms, level, event, message FROM logs ORDER BY id DESC LIMIT ?",
                new String[]{String.valueOf(Math.max(1, limit))}
        );
        try {
            while (c.moveToNext()) {
                Map<String, Object> row = new HashMap<>();
                row.put("id", c.getLong(0));
                row.put("timestampMs", c.getLong(1));
                row.put("level", c.getString(2));
                row.put("event", c.getString(3));
                row.put("message", c.getString(4));
                out.add(row);
            }
        } finally {
            c.close();
        }
        return out;
    }

    public synchronized void clearLogs() {
        getWritableDatabase().delete("logs", null, null);
    }

    private GeoPointRecord readPoint(Cursor c) {
        return new GeoPointRecord(
                c.getLong(c.getColumnIndexOrThrow("id")),
                c.getString(c.getColumnIndexOrThrow("session_id")),
                c.getString(c.getColumnIndexOrThrow("device_id")),
                c.getDouble(c.getColumnIndexOrThrow("latitude")),
                c.getDouble(c.getColumnIndexOrThrow("longitude")),
                c.getDouble(c.getColumnIndexOrThrow("accuracy")),
                c.getDouble(c.getColumnIndexOrThrow("altitude")),
                c.getDouble(c.getColumnIndexOrThrow("speed")),
                c.getDouble(c.getColumnIndexOrThrow("heading")),
                c.getInt(c.getColumnIndexOrThrow("is_moving")) == 1,
                c.getInt(c.getColumnIndexOrThrow("is_mock")) == 1,
                c.getDouble(c.getColumnIndexOrThrow("distance_from_prev_m")),
                c.getLong(c.getColumnIndexOrThrow("recorded_at_ms")),
                c.getInt(c.getColumnIndexOrThrow("synced")) == 1,
                c.getString(c.getColumnIndexOrThrow("provider"))
        );
    }
}
