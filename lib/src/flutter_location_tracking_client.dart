import 'dart:async';

import 'package:flutter/services.dart';

import 'models.dart';
import 'oem_guides.dart' as guides;

/// Main entry point for the native-first background location tracking plugin.
class FlutterLocationTracking {
  FlutterLocationTracking._();

  static const MethodChannel _method =
      MethodChannel('flutter_location_tracking/methods');
  static const EventChannel _events =
      EventChannel('flutter_location_tracking/events');

  static Stream<TrackingEvent>? _eventStream;

  /// Broadcast stream of raw events pushed by the native engine.
  static Stream<TrackingEvent> get events {
    return _eventStream ??= _events.receiveBroadcastStream().map((raw) {
      if (raw is Map) {
        final type = (raw['type'] ?? '').toString();
        return TrackingEvent(type: type, payload: raw);
      }
      return const TrackingEvent(type: 'unknown', payload: {});
    }).asBroadcastStream();
  }

  /// Stream of accepted [GeoPoint] updates emitted while a UI engine is attached.
  static Stream<GeoPoint> get onLocation => events
      .where((e) => e.type == 'location')
      .map((e) => GeoPoint.fromMap(e.payload));

  /// Stream of [MotionState] transitions (`moving` <-> `stationary`).
  static Stream<MotionState> get onMotionChange => events
      .where((e) => e.type == 'motion')
      .map((e) => MotionState.fromRaw(e.payload['state']));

  /// Stream of health changes (`gps_off`, `power_save_on`, `battery_restricted`, etc.).
  static Stream<HealthStatus> get onHealthChange => events
      .where((e) => e.type == 'health')
      .map((e) => HealthStatus.fromMap(e.payload));

  /// Stream of periodic heartbeat health snapshots emitted every `heartbeatIntervalS`.
  static Stream<HealthStatus> get onHeartbeat => events
      .where((e) => e.type == 'heartbeat')
      .map((e) => HealthStatus.fromMap(e.payload));

  /// Stream emitted when the sync endpoint responds with HTTP `401`, so the app
  /// can refresh its JWT and call [updateSyncHeaders] without stopping tracking.
  static Stream<int> get onAuthExpired => events
      .where((e) => e.type == 'auth_expired')
      .map((e) => (e.payload['statusCode'] as num?)?.toInt() ?? 401);

  /// Starts the native foreground location service with [config].
  static Future<bool> start(TrackingConfig config) async {
    final ok = await _method.invokeMethod<bool>('start', config.toMap());
    return ok == true;
  }

  /// Stops background tracking, disarms the watchdog, and releases WakeLocks.
  ///
  /// When [flushBeforeStop] is true, attempts one final HTTP sync before halting.
  static Future<bool> stop({bool flushBeforeStop = true}) async {
    final ok = await _method.invokeMethod<bool>('stop', {
      'flushBeforeStop': flushBeforeStop,
    });
    return ok == true;
  }

  /// Returns whether the native tracking session is currently active.
  static Future<bool> isTracking() async {
    final active = await _method.invokeMethod<bool>('isTracking');
    return active == true;
  }

  /// Returns current GPS, power-saver, battery-optimization, and queue health.
  static Future<HealthStatus> getHealthStatus() async {
    try {
      final raw = await _method.invokeMethod<Map<dynamic, dynamic>>(
        'getHealthStatus',
      );
      if (raw == null) return HealthStatus.defaults;
      return HealthStatus.fromMap(raw);
    } on MissingPluginException {
      return HealthStatus.defaults;
    }
  }

  /// Triggers an immediate upload of unsynced points in the native SQLite queue.
  static Future<bool> syncNow() async {
    final ok = await _method.invokeMethod<bool>('syncNow');
    return ok == true;
  }

  /// Replaces HTTP sync headers (for example after refreshing an expired JWT)
  /// without restarting active background tracking.
  static Future<void> updateSyncHeaders(
    Map<String, String> headers, {
    Map<String, String>? statusWebhookHeaders,
  }) async {
    await _method.invokeMethod<void>('updateSyncHeaders', {
      'headers': headers,
      if (statusWebhookHeaders != null)
        'statusWebhookHeaders': statusWebhookHeaders,
    });
  }

  /// Reads stored points for [sessionId] from the native SQLite WAL database.
  static Future<List<GeoPoint>> getPoints({
    required String sessionId,
    int limit = 1000,
    int offset = 0,
  }) async {
    final raw = await _method.invokeMethod<List<dynamic>>('getPoints', {
      'sessionId': sessionId,
      'limit': limit,
      'offset': offset,
    });
    if (raw == null) return const [];
    return raw
        .whereType<Map<dynamic, dynamic>>()
        .map(GeoPoint.fromMap)
        .toList();
  }

  /// Returns the number of queued points waiting to be uploaded.
  static Future<int> getUnsyncedCount() async {
    final count = await _method.invokeMethod<int>('getUnsyncedCount');
    return count ?? 0;
  }

  /// Returns recent diagnostic ring-buffer logs recorded by the native engine.
  static Future<List<TrackingLog>> getLogs({int limit = 200}) async {
    final raw = await _method.invokeMethod<List<dynamic>>('getLogs', {
      'limit': limit,
    });
    if (raw == null) return const [];
    return raw
        .whereType<Map<dynamic, dynamic>>()
        .map(TrackingLog.fromMap)
        .toList();
  }

  /// Clears stored diagnostic ring-buffer logs.
  static Future<void> clearLogs() async {
    await _method.invokeMethod<void>('clearLogs');
  }

  /// Returns brand-specific OEM instructions for [manufacturer].
  static OemSetupGuide getOemSetupGuide(String manufacturer) {
    return guides.getOemSetupGuide(manufacturer);
  }

  /// Opens the Android dialog to ignore battery optimizations, falling back to
  /// Battery Optimization list or App Info if suppressed by the OEM.
  static Future<bool> requestIgnoreBatteryOptimizations() async {
    final ok = await _method.invokeMethod<bool>(
      'openRequestIgnoreBatteryOptimizations',
    );
    return ok == true;
  }

  /// Opens Android's Battery Optimization Settings list.
  static Future<bool> openBatteryOptimizationSettings() async {
    final ok = await _method.invokeMethod<bool>(
      'openBatteryOptimizationSettings',
    );
    return ok == true;
  }

  /// Opens Android's Battery Saver / Power Saving Settings screen.
  static Future<bool> openPowerSaverSettings() async {
    final ok = await _method.invokeMethod<bool>('openPowerSaverSettings');
    return ok == true;
  }

  /// Opens Android 12+ Alarms & Reminders settings for exact watchdog wakeups.
  static Future<bool> openExactAlarmSettings() async {
    final ok = await _method.invokeMethod<bool>('openExactAlarmSettings');
    return ok == true;
  }

  /// Attempts to open the OEM Autostart / Smart Control screen, falling back
  /// to App Info. Returns `true` only if a vendor-specific screen opened.
  static Future<bool> openOemAutoStartSettings() async {
    final ok = await _method.invokeMethod<bool>('openOemAutoStartSettings');
    return ok == true;
  }

  /// Opens this app's system App Info settings screen.
  static Future<bool> openAppDetailsSettings() async {
    final ok = await _method.invokeMethod<bool>('openAppDetailsSettings');
    return ok == true;
  }
}
