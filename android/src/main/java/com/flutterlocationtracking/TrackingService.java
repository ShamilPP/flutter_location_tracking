package com.flutterlocationtracking;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import androidx.core.app.NotificationCompat;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pure native Android foreground location service.
 * Features: zero background Dart isolate, Fused <-> LocationManager failover,
 * low-power accelerometer stationary wake, ConnectivityManager reconnect flush,
 * onTaskRemoved recovery, SQLite session stats restore, and live health events.
 */
public final class TrackingService extends Service {
    public static final String ACTION_MOTION_WAKE = "com.flutterlocationtracking.ACTION_MOTION_WAKE";

    public interface EventListener {
        void onEvent(Map<String, Object> event);
    }

    private static volatile EventListener sListener;

    public static void setEventListener(EventListener listener) {
        sListener = listener;
    }

    public static void emitExternal(Map<String, Object> event) {
        emit(event);
    }

    private static void emit(Map<String, Object> event) {
        EventListener listener = sListener;
        if (listener != null) {
            listener.onEvent(event);
        }
    }

    private Handler handler;
    private ExecutorService dbExecutor;
    private TrackingConfig config;
    private MotionStateMachine motionMachine;
    private HardwareMotionDetector motionDetector;
    private PointDatabase db;

    private FusedLocationProviderClient fusedClient;
    private LocationCallback fusedCallback;
    private LocationManager locationManager;
    private LocationListener rawListener;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;

    private volatile boolean usingRawManager = false;
    private volatile boolean gpsSleeping = false;
    private volatile boolean stoppedDueToDenial = false;
    private volatile long lastRawFixEventMs = 0L;
    private volatile long lastAcceptedAtMs = 0L;
    private volatile long lastProviderSwitchMs = 0L;
    private volatile long lastSyncTickMs = 0L;
    private volatile long lastHeartbeatEmitMs = 0L;
    private volatile long sessionPointsCount = 0L;
    private volatile double sessionDistanceM = 0.0;
    private volatile String activeSessionId = "";
    private volatile long sessionStartedAtMs = 0L;
    private final PositionFilter.SpikeGuard spikeGuard = new PositionFilter.SpikeGuard();
    private String lastHealthKey = "";
    private boolean heartbeatScheduled = false;

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (!TrackingConfig.isTracking(TrackingService.this) || config == null) {
                heartbeatScheduled = false;
                return;
            }
            onHeartbeatTick();
            handler.postDelayed(this, 10_000L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        dbExecutor = Executors.newSingleThreadExecutor();
        db = PointDatabase.getInstance(this);
        locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        motionDetector = new HardwareMotionDetector(this, this::onHardwareMotionWake);
        try {
            fusedClient = LocationServices.getFusedLocationProviderClient(this);
        } catch (Throwable t) {
            fusedClient = null;
        }
        registerNetworkCallback();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!PowerHelper.isUserUnlocked(this)) {
            stoppedDueToDenial = true;
            stopSelf();
            return START_NOT_STICKY;
        }
        stoppedDueToDenial = false;
        config = TrackingConfig.load(this);
        if (config == null || !TrackingConfig.isTracking(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!PowerHelper.hasLocationPermission(this)) {
            stoppedDueToDenial = true;
            db.appendLog("ERROR", "PERMISSION_REVOKED", "Location permission missing on start");
            TrackingWatchdog.showAlert(
                    this,
                    config,
                    "Location Permission Needed",
                    "Location permission was revoked while tracking. Tap to restore it.",
                    true
            );
            stopSelf();
            return START_NOT_STICKY;
        }

        TrackingWatchdog.ensureChannels(this, config);
        Notification notification = buildNotification(
                config.notificationTitle + (sessionPointsCount > 0 ? " • " + formatDistance(sessionDistanceM) : ""),
                sessionPointsCount > 0 ? sessionPointsCount + " pts • Active" : config.notificationText
        );
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                        TrackingWatchdog.NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                );
            } else {
                startForeground(TrackingWatchdog.NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            stoppedDueToDenial = true;
            db.appendLog("ERROR", "FGS_START_DENIED", String.valueOf(e.getMessage()));
            TrackingWatchdog.showAlert(
                    this,
                    config,
                    "Tracking Needs Resume",
                    "Android blocked background tracking start. Tap to reopen and resume.",
                    true
            );
            stopSelf();
            return START_NOT_STICKY;
        }

        // Reset in-memory session state whenever a new session starts in a live process.
        final String incomingSessionId = config.sessionId != null ? config.sessionId : "";
        final boolean sessionChanged = !incomingSessionId.equals(activeSessionId);
        if (sessionChanged) {
            activeSessionId = incomingSessionId;
            sessionPointsCount = 0L;
            sessionDistanceM = 0.0;
            lastAcceptedAtMs = 0L;
            lastRawFixEventMs = 0L;
            lastProviderSwitchMs = 0L;
            lastHeartbeatEmitMs = 0L;
            spikeGuard.reset();
            motionMachine = new MotionStateMachine(
                    config.stationaryRadiusM,
                    config.stopTimeoutMs,
                    config.filterParams.minMoveSpeedMps
            );
            long storedStart = TrackingConfig.getSessionStartedAtMs(this);
            sessionStartedAtMs = storedStart > 0L ? storedStart : System.currentTimeMillis();
        }

        // Load cumulative stats off main thread so low-end eMMC flash cannot cause ANR.
        final String activeSid = activeSessionId;
        if (dbExecutor != null && !dbExecutor.isShutdown()) {
            dbExecutor.execute(() -> {
                PointDatabase.SessionStats stats = db.getSessionStats(activeSid);
                sessionPointsCount = stats.pointsCount;
                sessionDistanceM = stats.totalDistanceM;
                db.appendLog("INFO", "SERVICE_STARTED", "session=" + activeSid + " restoredPts=" + stats.pointsCount);
                if (stats.pointsCount > 0) {
                    handler.post(() -> updateNotification(
                            config.notificationTitle + " • " + formatDistance(sessionDistanceM),
                            sessionPointsCount + " pts • Active"
                    ));
                }
            });
        }

        if (motionMachine == null) {
            motionMachine = new MotionStateMachine(
                    config.stationaryRadiusM,
                    config.stopTimeoutMs,
                    config.filterParams.minMoveSpeedMps
            );
        }

        boolean isWakeIntent = intent != null && ACTION_MOTION_WAKE.equals(intent.getAction());
        if (isWakeIntent) {
            motionMachine.reset();
            TrackingConfig.setStationary(this, false);
            StationaryGeofenceHelper.unregister(this);
            Map<String, Object> m = new HashMap<>();
            m.put("type", "motion");
            m.put("state", "moving");
            emit(m);
        }

        if (TrackingConfig.isStationary(this) && config.stationaryGpsSleep && !isWakeIntent) {
            TrackingWatchdog.releaseWakeLock();
        } else {
            TrackingWatchdog.ensureWakeLock(this, config.wakeLockEnabled);
        }
        TrackingWatchdog.schedule(this, config.watchdogIntervalS);
        ActivityTransitionHelper.register(this);

        long now = System.currentTimeMillis();
        if (lastAcceptedAtMs == 0L) {
            long saved = TrackingConfig.getLastPointAtMs(this);
            lastAcceptedAtMs = saved > 0L ? saved : now;
        }
        if (lastRawFixEventMs == 0L) {
            lastRawFixEventMs = now;
            lastProviderSwitchMs = now;
            lastHeartbeatEmitMs = now;
        }

        gpsSleeping = false;
        motionDetector.stop();
        startLocationUpdates(false);
        ensureHeartbeat();
        checkAndEmitHealthIfChanged(true);
        SyncEngine.syncAsync(this, true, null);
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (TrackingConfig.isTracking(this) && config != null) {
            db.appendLog("WARN", "TASK_REMOVED", "User/OEM removed task; scheduling immediate restart");
            TrackingWatchdog.scheduleImmediateRestart(this, 2_000L);
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        stopLocationUpdates();
        motionDetector.stop();
        unregisterNetworkCallback();
        handler.removeCallbacks(heartbeatRunnable);
        heartbeatScheduled = false;

        if (!TrackingConfig.isTracking(this)) {
            StationaryGeofenceHelper.unregister(this);
            ActivityTransitionHelper.unregister(this);
            TrackingWatchdog.cancel(this);
            TrackingWatchdog.releaseWakeLock();
            dbExecutor.execute(() -> db.appendLog("INFO", "SERVICE_STOPPED", "clean stop"));
        } else if (!stoppedDueToDenial) {
            dbExecutor.execute(() -> db.appendLog("WARN", "SERVICE_DESTROYED", "destroyed while tracking"));
            TrackingWatchdog.scheduleImmediateRestart(this, 3_000L);
        }
        dbExecutor.shutdown();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void registerNetworkCallback() {
        if (connectivityManager == null || networkCallback != null) return;
        try {
            NetworkRequest req = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    if (db.countUnsynced() > 0) {
                        db.appendLog("INFO", "NETWORK_AVAILABLE", "Flushing queued points");
                        SyncEngine.syncAsync(TrackingService.this, true, null);
                    }
                }
            };
            connectivityManager.registerNetworkCallback(req, networkCallback);
        } catch (Exception e) {
            db.appendLog("WARN", "NET_CALLBACK_FAIL", String.valueOf(e.getMessage()));
        }
    }

    private void unregisterNetworkCallback() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {}
            networkCallback = null;
        }
    }

    private void onHardwareMotionWake() {
        handler.post(() -> {
            if (!TrackingConfig.isTracking(TrackingService.this) || config == null) return;
            if (!gpsSleeping && (motionMachine == null || !motionMachine.isStationary())) return;

            db.appendLog("INFO", "HARDWARE_MOTION_WAKE", "Accelerometer woke GPS from stationary sleep");
            gpsSleeping = false;
            TrackingConfig.setStationary(TrackingService.this, false);
            StationaryGeofenceHelper.unregister(TrackingService.this);
            TrackingWatchdog.ensureWakeLock(TrackingService.this, config.wakeLockEnabled);
            if (motionMachine != null) {
                motionMachine.reset();
            }
            spikeGuard.reset();
            Map<String, Object> m = new HashMap<>();
            m.put("type", "motion");
            m.put("state", "moving");
            emit(m);
            startLocationUpdates(usingRawManager);
        });
    }

    private void ensureHeartbeat() {
        if (!heartbeatScheduled) {
            heartbeatScheduled = true;
            handler.postDelayed(heartbeatRunnable, 10_000L);
        }
    }

    @SuppressLint("MissingPermission")
    private void startLocationUpdates(boolean forceRawManager) {
        stopLocationUpdates();
        if (config == null) return;

        boolean stationary = motionMachine != null && motionMachine.isStationary();
        boolean useRaw = forceRawManager || fusedClient == null;
        usingRawManager = useRaw;
        gpsSleeping = false;

        // If stationary sleep is enabled, release the long-lived CPU WakeLock,
        // drop an OS stationary EXIT geofence, and use balanced low-power polling
        // while hardware sensors watch for movement.
        boolean lowPowerStationary = stationary && config.stationaryGpsSleep;
        if (lowPowerStationary) {
            TrackingConfig.setStationary(this, true);
            TrackingWatchdog.releaseWakeLock();
            if (config.hardwareMotionEnabled && motionDetector.isAvailable()) {
                motionDetector.start();
            }
            gpsSleeping = true;
            final TrackingConfig cfgRef = config;
            if (dbExecutor != null && !dbExecutor.isShutdown()) {
                dbExecutor.execute(() -> {
                    GeoPointRecord last = db.getLastPoint(cfgRef.sessionId);
                    if (last != null) {
                        StationaryGeofenceHelper.register(
                                TrackingService.this,
                                last.latitude,
                                last.longitude,
                                cfgRef.stationaryRadiusM
                        );
                    }
                });
            }
        } else {
            TrackingConfig.setStationary(this, false);
            StationaryGeofenceHelper.unregister(this);
            TrackingWatchdog.ensureWakeLock(this, config.wakeLockEnabled);
            motionDetector.stop();
        }

        long intervalMs = (stationary
                ? config.filterParams.stationaryIntervalS
                : config.filterParams.movingIntervalS) * 1000L;

        if (!useRaw) {
            try {
                int priority = lowPowerStationary
                        ? Priority.PRIORITY_BALANCED_POWER_ACCURACY
                        : Priority.PRIORITY_HIGH_ACCURACY;
                long minUpdateMs = lowPowerStationary
                        ? intervalMs
                        : Math.max(5_000L, Math.min(10_000L, intervalMs / 2L));
                LocationRequest req = new LocationRequest.Builder(priority, intervalMs)
                        .setMinUpdateIntervalMillis(minUpdateMs)
                        .setMinUpdateDistanceMeters(0f)
                        .setMaxUpdateAgeMillis(lowPowerStationary ? 30_000L : 10_000L)
                        .build();

                fusedCallback = new LocationCallback() {
                    @Override
                    public void onLocationResult(LocationResult result) {
                        if (result == null) return;
                        java.util.List<Location> list = result.getLocations();
                        if (list == null || list.isEmpty()) {
                            Location loc = result.getLastLocation();
                            if (loc != null) handleLocation(loc, "fused");
                            return;
                        }
                        java.util.List<Location> ordered = new java.util.ArrayList<>(list);
                        ordered.sort((a, b) -> Long.compare(a.getTime(), b.getTime()));
                        for (Location loc : ordered) {
                            if (loc != null) handleLocation(loc, "fused");
                        }
                    }
                };
                fusedClient.requestLocationUpdates(req, fusedCallback, Looper.getMainLooper())
                        .addOnFailureListener(e -> {
                            db.appendLog("WARN", "FUSED_FAIL", String.valueOf(e.getMessage()));
                            startLocationUpdates(true);
                        });
                db.appendLog("INFO", "PROVIDER_FUSED",
                        "intervalMs=" + intervalMs + " lowPower=" + lowPowerStationary);
                return;
            } catch (Exception e) {
                db.appendLog("WARN", "FUSED_EXCEPTION", String.valueOf(e.getMessage()));
                usingRawManager = true;
            }
        }

        if (locationManager == null) return;
        try {
            rawListener = new LocationListener() {
                @Override
                public void onLocationChanged(Location location) {
                    handleLocation(location, location.getProvider() != null ? location.getProvider() : "raw");
                }

                @Override
                public void onStatusChanged(String provider, int status, Bundle extras) {}

                @Override
                public void onProviderEnabled(String provider) {}

                @Override
                public void onProviderDisabled(String provider) {}
            };

            boolean registered = false;
            if (!lowPowerStationary && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, intervalMs, 0f, rawListener, Looper.getMainLooper());
                registered = true;
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, intervalMs, 0f, rawListener, Looper.getMainLooper());
                registered = true;
            }
            if (!registered && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, intervalMs, 0f, rawListener, Looper.getMainLooper());
                registered = true;
            }
            db.appendLog("INFO", "PROVIDER_RAW", "registered=" + registered + " lowPower=" + lowPowerStationary);
        } catch (Exception e) {
            db.appendLog("ERROR", "RAW_PROVIDER_FAIL", String.valueOf(e.getMessage()));
        }
    }

    private void stopLocationUpdates() {
        try {
            if (fusedClient != null && fusedCallback != null) {
                fusedClient.removeLocationUpdates(fusedCallback);
            }
        } catch (Exception ignored) {}
        fusedCallback = null;

        try {
            if (locationManager != null && rawListener != null) {
                locationManager.removeUpdates(rawListener);
            }
        } catch (Exception ignored) {}
        rawListener = null;
    }

    private boolean isLocationMocked(Location loc) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return loc.isMock();
        }
        return loc.isFromMockProvider();
    }

    private void handleLocation(Location loc, String provider) {
        if (config == null || !TrackingConfig.isTracking(this)) return;
        if (dbExecutor == null || dbExecutor.isShutdown()) return;
        final long nowWall = System.currentTimeMillis();
        lastRawFixEventMs = nowWall;

        final double lat = loc.getLatitude();
        final double lng = loc.getLongitude();
        // Treat missing accuracy as invalid instead of 0.0 (perfect GPS).
        final double accuracy = loc.hasAccuracy() ? loc.getAccuracy() : -1.0;
        final double altitude = loc.hasAltitude() ? loc.getAltitude() : 0.0;
        final double speed = loc.hasSpeed() ? loc.getSpeed() : 0.0;
        final double heading = loc.hasBearing() ? loc.getBearing() : 0.0;
        final long rawTime = loc.getTime();
        final long tsMs = PositionFilter.clampTimestampMs(rawTime, nowWall);
        final long elapsedNanos = loc.getElapsedRealtimeNanos();
        final long fixAgeMs = elapsedNanos > 0L
                ? Math.max(0L, (SystemClock.elapsedRealtimeNanos() - elapsedNanos) / 1_000_000L)
                : (rawTime > 0L ? Math.max(0L, nowWall - rawTime) : -1L);
        final boolean mocked = isLocationMocked(loc);
        final TrackingConfig cfg = config;
        final long sessStartMs = sessionStartedAtMs;

        // Offload SQLite reads/writes off main thread to prevent ANRs on low-end eMMC flash.
        try {
            dbExecutor.execute(() -> processLocationBackground(
                    cfg, lat, lng, accuracy, altitude, speed, heading, tsMs, nowWall,
                    fixAgeMs, sessStartMs, mocked, provider
            ));
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Service is shutting down.
        }
    }

    private void processLocationBackground(
            TrackingConfig cfg,
            double lat,
            double lng,
            double accuracy,
            double altitude,
            double speed,
            double heading,
            long tsMs,
            long nowWall,
            long fixAgeMs,
            long sessStartMs,
            boolean mocked,
            String provider
    ) {
        if (!TrackingConfig.isTracking(this)) return;
        if (mocked) {
            db.appendLog("WARN", "MOCK_LOCATION", "provider=" + provider);
        }

        GeoPointRecord last = db.getLastPoint(cfg.sessionId);
        int staleSeconds = lastAcceptedAtMs > 0
                ? (int) Math.max(0L, (nowWall - lastAcceptedAtMs) / 1000L)
                : 0;

        PositionFilter.Evaluation eval = PositionFilter.evaluate(
                cfg.filterParams,
                last != null,
                last != null ? last.latitude : 0.0,
                last != null ? last.longitude : 0.0,
                last != null ? last.heading : 0.0,
                last != null ? last.recordedAtMs : 0L,
                lat,
                lng,
                accuracy,
                speed,
                heading,
                tsMs,
                staleSeconds,
                motionMachine.isStationary(),
                fixAgeMs,
                sessStartMs
        );

        if (!eval.accepted) {
            if ("low_accuracy".equals(eval.rejectReason)
                    || "teleport_spike".equals(eval.rejectReason)
                    || "speed_mismatch".equals(eval.rejectReason)
                    || "speed_ratio_spike".equals(eval.rejectReason)
                    || "static_drift".equals(eval.rejectReason)
                    || "stale_fix".equals(eval.rejectReason)
                    || "out_of_order".equals(eval.rejectReason)
                    || "pre_session_fix".equals(eval.rejectReason)) {
                db.appendLog("INFO", "FIX_REJECTED", eval.rejectReason + " acc=" + Math.round(accuracy));
            }
            return;
        }

        // 1-point boomerang spike confirmation buffer (eliminates A -> fake B -> A triangles).
        PositionFilter.FixSample candidate = new PositionFilter.FixSample(
                lat, lng, accuracy, altitude, eval.speedMps, eval.headingDeg, tsMs, mocked, provider
        );
        PositionFilter.SpikeDecision decision = spikeGuard.process(
                cfg.filterParams,
                last != null,
                last != null ? last.latitude : 0.0,
                last != null ? last.longitude : 0.0,
                last != null ? last.recordedAtMs : 0L,
                candidate
        );
        if (decision.droppedPending) {
            db.appendLog("INFO", "SPIKE_DROPPED", "boomerang/outlier dropped by confirmation buffer");
        }
        if (decision.holdCurrent) {
            return;
        }

        if (decision.emitFirst != null) {
            commitAcceptedSample(cfg, decision.emitFirst, nowWall);
        }
        if (decision.emitSecond != null) {
            commitAcceptedSample(cfg, decision.emitSecond, nowWall);
        }
    }

    private void commitAcceptedSample(TrackingConfig cfg, PositionFilter.FixSample sample, long nowWall) {
        GeoPointRecord last = db.getLastPoint(cfg.sessionId);
        if (last != null && sample.timestampMs < last.recordedAtMs) {
            return;
        }
        double rawDist = last != null
                ? PositionFilter.distanceMeters(last.latitude, last.longitude, sample.latitude, sample.longitude)
                : 0.0;
        double noiseFloorM = Math.max(cfg.filterParams.minMoveDistanceM, Math.min(sample.accuracy * 0.75, 20.0));
        boolean isMoving = last == null
                ? sample.speed >= cfg.filterParams.minMoveSpeedMps
                : (rawDist >= noiseFloorM || sample.speed >= cfg.filterParams.minMoveSpeedMps);
        double acceptedDist = isMoving ? rawDist : 0.0;

        GeoPointRecord saved = db.insertPoint(
                cfg.sessionId,
                cfg.deviceId,
                sample.latitude,
                sample.longitude,
                sample.accuracy,
                sample.altitude,
                sample.speed,
                sample.heading,
                isMoving,
                sample.mocked,
                acceptedDist,
                sample.timestampMs,
                sample.provider,
                cfg.maxQueueSize
        );
        if (saved == null) {
            return;
        }

        // Update MotionStateMachine ONLY with validated, accepted points so bad fixes
        // can never poison the stationary anchor or break GPS sleep.
        MotionStateMachine.Transition transition = motionMachine.update(
                sample.latitude, sample.longitude, sample.speed, sample.timestampMs
        );
        if (transition.changed) {
            Map<String, Object> m = new HashMap<>();
            m.put("type", "motion");
            m.put("state", transition.state == MotionStateMachine.State.STATIONARY ? "stationary" : "moving");
            emit(m);
            db.appendLog("INFO", "MOTION_CHANGE", transition.state.name());
            handler.post(() -> {
                if (TrackingConfig.isTracking(this) && !stoppedDueToDenial) {
                    startLocationUpdates(usingRawManager);
                }
            });
        }

        lastAcceptedAtMs = nowWall;
        sessionPointsCount++;
        sessionDistanceM += acceptedDist;
        TrackingConfig.setLastPointAtMs(this, nowWall);
        TrackingWatchdog.clearAlert(this);

        final long ptsNow = sessionPointsCount;
        final double distNow = sessionDistanceM;
        handler.post(() -> updateNotification(
                cfg.notificationTitle + " • " + formatDistance(distNow),
                ptsNow + " pts • " + (isMoving ? "Moving" : (gpsSleeping ? "Stationary (Low Power)" : "Stationary"))
        ));

        Map<String, Object> event = saved.toMap();
        event.put("type", "location");
        emit(event);

        boolean thresholdMet = cfg.autoSyncThreshold > 0
                && db.countUnsynced() >= cfg.autoSyncThreshold;
        if (thresholdMet || (nowWall - lastSyncTickMs) >= cfg.syncIntervalS * 1000L) {
            lastSyncTickMs = nowWall;
            SyncEngine.syncAsync(this, thresholdMet, saved);
        }
    }

    private void checkAndEmitHealthIfChanged(boolean force) {
        boolean gps = PowerHelper.isLocationEnabled(this);
        boolean powerSave = PowerHelper.isPowerSaveMode(this);
        boolean unrestricted = PowerHelper.isIgnoringBatteryOptimizations(this);
        boolean exactAlarm = PowerHelper.canScheduleExactAlarms(this);
        String key = gps + "|" + powerSave + "|" + unrestricted + "|" + exactAlarm;
        if (!force && key.equals(lastHealthKey)) return;

        lastHealthKey = key;
        if (dbExecutor != null && !dbExecutor.isShutdown()) {
            dbExecutor.execute(() -> {
                Map<String, Object> h = PowerHelper.getHealthStatusMap(this);
                h.put("type", "health");
                emit(h);
            });
        }
    }

    @SuppressLint("MissingPermission")
    private void onHeartbeatTick() {
        if (config == null) return;
        long now = System.currentTimeMillis();

        checkAndEmitHealthIfChanged(false);

        if ((now - lastHeartbeatEmitMs) >= config.heartbeatIntervalS * 1000L) {
            lastHeartbeatEmitMs = now;
            Map<String, Object> hb = PowerHelper.getHealthStatusMap(this);
            hb.put("type", "heartbeat");
            emit(hb);
        }

        if (!PowerHelper.isLocationEnabled(this)) {
            TrackingWatchdog.showAlert(
                    this,
                    config,
                    "GPS Turned Off",
                    "Location service is off while tracking. Turn GPS back on to resume.",
                    false
            );
            updateNotification("Tracking Paused • GPS Off", "Turn on location services to resume");
            return;
        }

        long silentMs = now - lastRawFixEventMs;
        long sinceSwitchMs = now - lastProviderSwitchMs;
        long fallbackThresholdMs = gpsSleeping
                ? Math.max(config.providerFallbackS, config.filterParams.stationaryIntervalS * 2) * 1000L
                : config.providerFallbackS * 1000L;
        if (silentMs >= fallbackThresholdMs && sinceSwitchMs >= fallbackThresholdMs) {
            lastProviderSwitchMs = now;
            boolean nextRaw = !usingRawManager;
            db.appendLog("WARN", "PROVIDER_FAILOVER", "switching to " + (nextRaw ? "raw" : "fused"));
            startLocationUpdates(nextRaw);
        }

        if (now - lastSyncTickMs >= config.syncIntervalS * 1000L) {
            lastSyncTickMs = now;
            SyncEngine.syncAsync(this, false, null);
        }

        long staleMs = now - lastAcceptedAtMs;
        if (!gpsSleeping && staleMs >= config.staleAlertThresholdS * 1000L && locationManager != null) {
            try {
                Location lastKnown = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                if (lastKnown == null) {
                    lastKnown = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                }
                if (lastKnown != null && (now - lastKnown.getTime()) < Math.max(20_000L, config.filterParams.maxFixAgeS * 1000L)) {
                    handleLocation(lastKnown, "last_known");
                }
            } catch (Exception ignored) {}
        }
    }

    private Notification buildNotification(String title, String text) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent pi = null;
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            pi = PendingIntent.getActivity(this, 0, launch, flags);
        }

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, config.notificationChannelId)
                .setSmallIcon(getApplicationInfo().icon)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW);
        if (pi != null) b.setContentIntent(pi);
        return b.build();
    }

    private void updateNotification(String title, String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && config != null) {
            try {
                nm.notify(TrackingWatchdog.NOTIFICATION_ID, buildNotification(title, text));
            } catch (SecurityException ignored) {}
        }
    }

    private static String formatDistance(double meters) {
        if (meters >= 1000.0) {
            return String.format(Locale.US, "%.2f km", meters / 1000.0);
        }
        return Math.round(meters) + " m";
    }
}
