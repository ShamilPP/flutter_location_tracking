package com.flutterlocationtracking;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.embedding.engine.plugins.activity.ActivityAware;
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.plugin.common.EventChannel;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;

public final class FlutterLocationTrackingPlugin
        implements FlutterPlugin, MethodChannel.MethodCallHandler, EventChannel.StreamHandler, ActivityAware {

    private static final String METHOD_CHANNEL = "flutter_location_tracking/methods";
    private static final String EVENT_CHANNEL = "flutter_location_tracking/events";

    private Context appContext;
    private Activity activity;
    private MethodChannel methodChannel;
    private EventChannel eventChannel;
    private EventChannel.EventSink eventSink;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    public void onAttachedToEngine(@NonNull FlutterPluginBinding binding) {
        appContext = binding.getApplicationContext();
        methodChannel = new MethodChannel(binding.getBinaryMessenger(), METHOD_CHANNEL);
        methodChannel.setMethodCallHandler(this);
        eventChannel = new EventChannel(binding.getBinaryMessenger(), EVENT_CHANNEL);
        eventChannel.setStreamHandler(this);
    }

    @Override
    public void onDetachedFromEngine(@NonNull FlutterPluginBinding binding) {
        if (methodChannel != null) {
            methodChannel.setMethodCallHandler(null);
            methodChannel = null;
        }
        if (eventChannel != null) {
            eventChannel.setStreamHandler(null);
            eventChannel = null;
        }
        eventSink = null;
        TrackingService.setEventListener(null);
    }

    @Override
    public void onListen(Object arguments, EventChannel.EventSink events) {
        this.eventSink = events;
        TrackingService.setEventListener(event -> mainHandler.post(() -> {
            if (eventSink != null) {
                eventSink.success(event);
            }
        }));
    }

    @Override
    public void onCancel(Object arguments) {
        this.eventSink = null;
        TrackingService.setEventListener(null);
    }

    @Override
    public void onAttachedToActivity(@NonNull ActivityPluginBinding binding) {
        activity = binding.getActivity();
    }

    @Override
    public void onDetachedFromActivityForConfigChanges() {
        activity = null;
    }

    @Override
    public void onReattachedToActivityForConfigChanges(@NonNull ActivityPluginBinding binding) {
        activity = binding.getActivity();
    }

    @Override
    public void onDetachedFromActivity() {
        activity = null;
    }

    private Context uiContext() {
        return activity != null ? activity : appContext;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void onMethodCall(@NonNull MethodCall call, @NonNull MethodChannel.Result result) {
        switch (call.method) {
            case "start": {
                Map<String, Object> args = (Map<String, Object>) call.arguments;
                long nowMs = System.currentTimeMillis();
                TrackingConfig.saveRawMap(appContext, args);
                TrackingConfig.setStationary(appContext, false);
                TrackingConfig.setSessionStartedAtMs(appContext, nowMs);
                TrackingConfig.setLastPointAtMs(appContext, nowMs);
                TrackingConfig config = TrackingConfig.load(appContext);
                if (config != null) {
                    TrackingWatchdog.ensureChannels(appContext, config);
                    TrackingWatchdog.ensureWakeLock(appContext, config.wakeLockEnabled);
                    TrackingWatchdog.schedule(appContext, config.watchdogIntervalS);
                }
                boolean started = TrackingWatchdog.startService(appContext);
                result.success(started);
                break;
            }
            case "stop": {
                Boolean flush = call.argument("flushBeforeStop");
                TrackingConfig.setTracking(appContext, false);
                StationaryGeofenceHelper.unregister(appContext);
                ActivityTransitionHelper.unregister(appContext);
                TrackingWatchdog.cancel(appContext);
                TrackingWatchdog.releaseWakeLock();
                TrackingWatchdog.clearAlert(appContext);
                appContext.stopService(new Intent(appContext, TrackingService.class));
                if (Boolean.TRUE.equals(flush)) {
                    SyncEngine.syncAsync(appContext, true, null);
                }
                result.success(true);
                break;
            }
            case "isTracking": {
                result.success(TrackingConfig.isTracking(appContext));
                break;
            }
            case "getHealthStatus": {
                result.success(PowerHelper.getHealthStatusMap(appContext));
                break;
            }
            case "syncNow": {
                SyncEngine.syncAsync(appContext, true, null);
                result.success(true);
                break;
            }
            case "updateSyncHeaders": {
                Map<String, String> headers = call.argument("headers");
                Map<String, String> statusHeaders = call.argument("statusWebhookHeaders");
                TrackingConfig.updateSyncHeaders(appContext, headers, statusHeaders);
                result.success(null);
                break;
            }
            case "getPoints": {
                String sessionId = call.argument("sessionId");
                Number limitNum = call.argument("limit");
                Number offsetNum = call.argument("offset");
                int limit = limitNum != null ? limitNum.intValue() : 1000;
                int offset = offsetNum != null ? offsetNum.intValue() : 0;
                List<GeoPointRecord> pts = PointDatabase.getInstance(appContext)
                        .getPointsForSession(sessionId != null ? sessionId : "", limit, offset);
                List<Map<String, Object>> out = new ArrayList<>(pts.size());
                for (GeoPointRecord p : pts) out.add(p.toMap());
                result.success(out);
                break;
            }
            case "getUnsyncedCount": {
                result.success(PointDatabase.getInstance(appContext).countUnsynced());
                break;
            }
            case "getLogs": {
                Number limitNum = call.argument("limit");
                int limit = limitNum != null ? limitNum.intValue() : 200;
                result.success(PointDatabase.getInstance(appContext).getLogs(limit));
                break;
            }
            case "clearLogs": {
                PointDatabase.getInstance(appContext).clearLogs();
                result.success(null);
                break;
            }
            case "openRequestIgnoreBatteryOptimizations": {
                result.success(PowerHelper.openRequestIgnoreBatteryOptimizations(uiContext()));
                break;
            }
            case "openBatteryOptimizationSettings": {
                result.success(PowerHelper.openBatteryOptimizationSettings(uiContext()));
                break;
            }
            case "openPowerSaverSettings": {
                result.success(PowerHelper.openPowerSaverSettings(uiContext()));
                break;
            }
            case "openExactAlarmSettings": {
                result.success(PowerHelper.openExactAlarmSettings(uiContext()));
                break;
            }
            case "openOemAutoStartSettings": {
                result.success(PowerHelper.openOemAutoStartSettings(uiContext()));
                break;
            }
            case "openAppDetailsSettings": {
                result.success(PowerHelper.openAppDetailsSettings(uiContext()));
                break;
            }
            default:
                result.notImplemented();
                break;
        }
    }
}
