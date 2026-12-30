/// How queued location points are formatted when uploaded to [SyncConfig.url].
enum SyncPayloadMode {
  /// Sends a single JSON object containing device/health fields and `points: [...]`.
  envelope,

  /// Sends a JSON array of location point objects (ideal for REST bulk endpoints
  /// such as Supabase PostgREST `/rest/v1/location_points`).
  array,
}

/// High-level motion state reported by the native motion state machine.
enum MotionState {
  moving,
  stationary;

  static MotionState fromRaw(Object? raw) {
    final s = (raw ?? '').toString().toLowerCase();
    return s == 'stationary' ? MotionState.stationary : MotionState.moving;
  }
}

/// Filtering and adaptive sampling thresholds for GPS fixes.
class FilterConfig {
  /// Minimum time between accepted fixes while moving (seconds).
  final int movingIntervalS;

  /// Minimum distance displacement to accept a fix while moving (meters).
  final double movingDistanceM;

  /// Minimum heading change to accept a fix while moving (degrees).
  final double angleChangeDeg;

  /// Heartbeat interval while stationary (seconds).
  final int stationaryIntervalS;

  /// Radius used by the motion state machine to keep a device anchored (meters).
  final double stationaryRadiusM;

  /// How long without movement before transitioning to stationary (seconds).
  final int stopTimeoutS;

  /// Maximum allowed horizontal accuracy normally (meters).
  final double normalMaxAccuracyM;

  /// Relaxed accuracy cap after 30s without an accepted fix (meters).
  final double fallbackMaxAccuracyM;

  /// Extended accuracy cap after 60s without an accepted fix (meters).
  final double extendedFallbackMaxAccuracyM;

  /// Maximum realistic speed before rejecting as a GPS teleport spike (m/s).
  final double maxSpeedMps;

  /// Minimum movement speed treated as active motion (m/s).
  final double minMoveSpeedMps;

  /// Minimum distance treated as movement rather than stationary drift (meters).
  final double minMoveDistanceM;

  /// Scales effective moving distance threshold upward at higher speeds.
  final double elasticityMultiplier;

  /// Disables speed-based distance elasticity when true.
  final bool disableElasticity;

  /// Maximum allowed age of an OS-delivered GPS fix (seconds).
  /// Older cached fixes are rejected to prevent snap-back jumps.
  final int maxFixAgeS;

  const FilterConfig({
    this.movingIntervalS = 20,
    this.movingDistanceM = 35.0,
    this.angleChangeDeg = 30.0,
    this.stationaryIntervalS = 180,
    this.stationaryRadiusM = 45.0,
    this.stopTimeoutS = 180,
    this.normalMaxAccuracyM = 35.0,
    this.fallbackMaxAccuracyM = 55.0,
    this.extendedFallbackMaxAccuracyM = 75.0,
    this.maxSpeedMps = 36.0,
    this.minMoveSpeedMps = 1.0,
    this.minMoveDistanceM = 12.0,
    this.elasticityMultiplier = 1.0,
    this.disableElasticity = false,
    this.maxFixAgeS = 15,
  });

  /// 8–10 hour field employee preset balancing clean routes, stay detection,
  /// low database usage, and all-day battery life.
  const FilterConfig.fieldShift()
      : movingIntervalS = 20,
        movingDistanceM = 35.0,
        angleChangeDeg = 30.0,
        stationaryIntervalS = 180,
        stationaryRadiusM = 45.0,
        stopTimeoutS = 180,
        normalMaxAccuracyM = 35.0,
        fallbackMaxAccuracyM = 55.0,
        extendedFallbackMaxAccuracyM = 75.0,
        maxSpeedMps = 36.0,
        minMoveSpeedMps = 1.0,
        minMoveDistanceM = 12.0,
        elasticityMultiplier = 1.0,
        disableElasticity = false,
        maxFixAgeS = 15;

  /// Ultra low-power preset for long patrols or multi-day background shifts.
  const FilterConfig.batterySaver()
      : movingIntervalS = 60,
        movingDistanceM = 75.0,
        angleChangeDeg = 45.0,
        stationaryIntervalS = 300,
        stationaryRadiusM = 60.0,
        stopTimeoutS = 240,
        normalMaxAccuracyM = 35.0,
        fallbackMaxAccuracyM = 55.0,
        extendedFallbackMaxAccuracyM = 75.0,
        maxSpeedMps = 36.0,
        minMoveSpeedMps = 1.2,
        minMoveDistanceM = 20.0,
        elasticityMultiplier = 1.5,
        disableElasticity = false,
        maxFixAgeS = 15;

  /// High-frequency configuration suitable for testing or delivery dispatch.
  const FilterConfig.highFrequency()
      : movingIntervalS = 5,
        movingDistanceM = 4.0,
        angleChangeDeg = 15.0,
        stationaryIntervalS = 10,
        stationaryRadiusM = 30.0,
        stopTimeoutS = 90,
        normalMaxAccuracyM = 35.0,
        fallbackMaxAccuracyM = 55.0,
        extendedFallbackMaxAccuracyM = 75.0,
        maxSpeedMps = 36.0,
        minMoveSpeedMps = 0.8,
        minMoveDistanceM = 4.0,
        elasticityMultiplier = 1.0,
        disableElasticity = true,
        maxFixAgeS = 15;

  /// Creates a modified copy while keeping all other fields unchanged.
  FilterConfig copyWith({
    int? movingIntervalS,
    double? movingDistanceM,
    double? angleChangeDeg,
    int? stationaryIntervalS,
    double? stationaryRadiusM,
    int? stopTimeoutS,
    double? normalMaxAccuracyM,
    double? fallbackMaxAccuracyM,
    double? extendedFallbackMaxAccuracyM,
    double? maxSpeedMps,
    double? minMoveSpeedMps,
    double? minMoveDistanceM,
    double? elasticityMultiplier,
    bool? disableElasticity,
    int? maxFixAgeS,
  }) {
    return FilterConfig(
      movingIntervalS: movingIntervalS ?? this.movingIntervalS,
      movingDistanceM: movingDistanceM ?? this.movingDistanceM,
      angleChangeDeg: angleChangeDeg ?? this.angleChangeDeg,
      stationaryIntervalS: stationaryIntervalS ?? this.stationaryIntervalS,
      stationaryRadiusM: stationaryRadiusM ?? this.stationaryRadiusM,
      stopTimeoutS: stopTimeoutS ?? this.stopTimeoutS,
      normalMaxAccuracyM: normalMaxAccuracyM ?? this.normalMaxAccuracyM,
      fallbackMaxAccuracyM: fallbackMaxAccuracyM ?? this.fallbackMaxAccuracyM,
      extendedFallbackMaxAccuracyM:
          extendedFallbackMaxAccuracyM ?? this.extendedFallbackMaxAccuracyM,
      maxSpeedMps: maxSpeedMps ?? this.maxSpeedMps,
      minMoveSpeedMps: minMoveSpeedMps ?? this.minMoveSpeedMps,
      minMoveDistanceM: minMoveDistanceM ?? this.minMoveDistanceM,
      elasticityMultiplier: elasticityMultiplier ?? this.elasticityMultiplier,
      disableElasticity: disableElasticity ?? this.disableElasticity,
      maxFixAgeS: maxFixAgeS ?? this.maxFixAgeS,
    );
  }

  Map<String, dynamic> toMap() => {
        'movingIntervalS': movingIntervalS,
        'movingDistanceM': movingDistanceM,
        'angleChangeDeg': angleChangeDeg,
        'stationaryIntervalS': stationaryIntervalS,
        'stationaryRadiusM': stationaryRadiusM,
        'stopTimeoutS': stopTimeoutS,
        'normalMaxAccuracyM': normalMaxAccuracyM,
        'fallbackMaxAccuracyM': fallbackMaxAccuracyM,
        'extendedFallbackMaxAccuracyM': extendedFallbackMaxAccuracyM,
        'maxSpeedMps': maxSpeedMps,
        'minMoveSpeedMps': minMoveSpeedMps,
        'minMoveDistanceM': minMoveDistanceM,
        'elasticityMultiplier': elasticityMultiplier,
        'disableElasticity': disableElasticity,
        'maxFixAgeS': maxFixAgeS,
      };
}

/// Optional native HTTP batch sync configuration.
///
/// When [url] is null or empty, points are still queued locally in SQLite WAL
/// and streamed to Dart via [FlutterLocationTracking.onLocation].
class SyncConfig {
  /// Target HTTP endpoint for uploading batches of GPS points.
  final String? url;

  /// Payload shape expected by [url].
  final SyncPayloadMode payloadMode;

  /// HTTP headers attached to every upload (e.g. Authorization, apikey, Prefer).
  final Map<String, String> headers;

  /// Minimum interval between scheduled sync attempts (seconds).
  final int intervalS;

  /// Maximum number of points sent per HTTP request.
  final int batchSize;

  /// Trigger an immediate upload once queued unsynced points reach this count.
  /// Set to `0` to disable count-based triggering and sync only on [intervalS].
  final int autoSyncThreshold;

  /// Initial exponential backoff delay on network/5xx errors (seconds).
  final int initialBackoffS;

  /// Maximum exponential backoff delay (seconds).
  final int maxBackoffS;

  /// Optional field-name overrides for [SyncPayloadMode.array] JSON keys.
  ///
  /// Example: `{'latitude': 'lat', 'longitude': 'lng', 'recorded_at': 'ts'}`.
  final Map<String, String> arrayFieldMap;

  /// Optional secondary webhook called after each sync cycle (or heartbeat)
  /// with device status (`id`, `is_tracking`, `gps_enabled`, `last_seen_at`,
  /// last coordinates, and extra fields from [statusWebhookExtra]).
  final String? statusWebhookUrl;

  /// HTTP headers for [statusWebhookUrl].
  final Map<String, String> statusWebhookHeaders;

  /// Static extra JSON fields merged into the [statusWebhookUrl] body
  /// (for example `name`, `platform`, `app_version`).
  final Map<String, dynamic> statusWebhookExtra;

  const SyncConfig({
    this.url,
    this.payloadMode = SyncPayloadMode.envelope,
    this.headers = const {},
    this.intervalS = 60,
    this.batchSize = 150,
    this.autoSyncThreshold = 15,
    this.initialBackoffS = 10,
    this.maxBackoffS = 300,
    this.arrayFieldMap = const {},
    this.statusWebhookUrl,
    this.statusWebhookHeaders = const {},
    this.statusWebhookExtra = const {},
  });

  /// Creates a modified copy while keeping all other fields unchanged.
  SyncConfig copyWith({
    String? url,
    SyncPayloadMode? payloadMode,
    Map<String, String>? headers,
    int? intervalS,
    int? batchSize,
    int? autoSyncThreshold,
    int? initialBackoffS,
    int? maxBackoffS,
    Map<String, String>? arrayFieldMap,
    String? statusWebhookUrl,
    Map<String, String>? statusWebhookHeaders,
    Map<String, dynamic>? statusWebhookExtra,
  }) {
    return SyncConfig(
      url: url ?? this.url,
      payloadMode: payloadMode ?? this.payloadMode,
      headers: headers ?? this.headers,
      intervalS: intervalS ?? this.intervalS,
      batchSize: batchSize ?? this.batchSize,
      autoSyncThreshold: autoSyncThreshold ?? this.autoSyncThreshold,
      initialBackoffS: initialBackoffS ?? this.initialBackoffS,
      maxBackoffS: maxBackoffS ?? this.maxBackoffS,
      arrayFieldMap: arrayFieldMap ?? this.arrayFieldMap,
      statusWebhookUrl: statusWebhookUrl ?? this.statusWebhookUrl,
      statusWebhookHeaders: statusWebhookHeaders ?? this.statusWebhookHeaders,
      statusWebhookExtra: statusWebhookExtra ?? this.statusWebhookExtra,
    );
  }

  Map<String, dynamic> toMap() => {
        'url': url,
        'payloadMode': payloadMode.name,
        'headers': headers,
        'intervalS': intervalS,
        'batchSize': batchSize,
        'autoSyncThreshold': autoSyncThreshold,
        'initialBackoffS': initialBackoffS,
        'maxBackoffS': maxBackoffS,
        'arrayFieldMap': arrayFieldMap,
        'statusWebhookUrl': statusWebhookUrl,
        'statusWebhookHeaders': statusWebhookHeaders,
        'statusWebhookExtra': statusWebhookExtra,
      };
}

/// Android foreground service notification configuration.
class NotificationConfig {
  final String channelId;
  final String channelName;
  final String title;
  final String text;
  final String alertChannelId;
  final String alertChannelName;

  const NotificationConfig({
    this.channelId = 'flt_tracking_channel',
    this.channelName = 'Location Tracking',
    this.title = 'Tracking Active',
    this.text = 'Recording location in background',
    this.alertChannelId = 'flt_alert_channel',
    this.alertChannelName = 'Tracking Alerts',
  });

  Map<String, dynamic> toMap() => {
        'channelId': channelId,
        'channelName': channelName,
        'title': title,
        'text': text,
        'alertChannelId': alertChannelId,
        'alertChannelName': alertChannelName,
      };
}

/// Full configuration passed to [FlutterLocationTracking.start].
class TrackingConfig {
  final String sessionId;
  final String deviceId;
  final FilterConfig filter;
  final SyncConfig sync;
  final NotificationConfig notification;

  /// How often the native watchdog verifies service & GPS health (seconds).
  final int watchdogIntervalS;

  /// How often a periodic `heartbeat` event is emitted to Dart (seconds).
  final int heartbeatIntervalS;

  /// Time without a saved point before raising a stale-GPS alert (seconds).
  final int staleAlertThresholdS;

  /// Silence duration before switching between Fused and LocationManager (seconds).
  final int providerFallbackS;

  /// Maximum number of retained points in the local SQLite queue.
  final int maxQueueSize;

  /// Whether to hold a bounded partial CPU WakeLock while tracking.
  final bool wakeLockEnabled;

  /// Use low-power accelerometer monitoring to wake instantly from stationary sleep.
  final bool hardwareMotionEnabled;

  /// Switch GPS to balanced low-power polling while stationary (wakes on motion).
  final bool stationaryGpsSleep;

  const TrackingConfig({
    required this.sessionId,
    required this.deviceId,
    this.filter = const FilterConfig(),
    this.sync = const SyncConfig(),
    this.notification = const NotificationConfig(),
    this.watchdogIntervalS = 120,
    this.heartbeatIntervalS = 120,
    this.staleAlertThresholdS = 300,
    this.providerFallbackS = 60,
    this.maxQueueSize = 50000,
    this.wakeLockEnabled = true,
    this.hardwareMotionEnabled = true,
    this.stationaryGpsSleep = true,
  });

  /// Creates a modified copy while keeping all other fields unchanged.
  TrackingConfig copyWith({
    String? sessionId,
    String? deviceId,
    FilterConfig? filter,
    SyncConfig? sync,
    NotificationConfig? notification,
    int? watchdogIntervalS,
    int? heartbeatIntervalS,
    int? staleAlertThresholdS,
    int? providerFallbackS,
    int? maxQueueSize,
    bool? wakeLockEnabled,
    bool? hardwareMotionEnabled,
    bool? stationaryGpsSleep,
  }) {
    return TrackingConfig(
      sessionId: sessionId ?? this.sessionId,
      deviceId: deviceId ?? this.deviceId,
      filter: filter ?? this.filter,
      sync: sync ?? this.sync,
      notification: notification ?? this.notification,
      watchdogIntervalS: watchdogIntervalS ?? this.watchdogIntervalS,
      heartbeatIntervalS: heartbeatIntervalS ?? this.heartbeatIntervalS,
      staleAlertThresholdS: staleAlertThresholdS ?? this.staleAlertThresholdS,
      providerFallbackS: providerFallbackS ?? this.providerFallbackS,
      maxQueueSize: maxQueueSize ?? this.maxQueueSize,
      wakeLockEnabled: wakeLockEnabled ?? this.wakeLockEnabled,
      hardwareMotionEnabled:
          hardwareMotionEnabled ?? this.hardwareMotionEnabled,
      stationaryGpsSleep: stationaryGpsSleep ?? this.stationaryGpsSleep,
    );
  }

  Map<String, dynamic> toMap() => {
        'sessionId': sessionId,
        'deviceId': deviceId,
        'filter': filter.toMap(),
        'sync': sync.toMap(),
        'notification': notification.toMap(),
        'watchdogIntervalS': watchdogIntervalS,
        'heartbeatIntervalS': heartbeatIntervalS,
        'staleAlertThresholdS': staleAlertThresholdS,
        'providerFallbackS': providerFallbackS,
        'maxQueueSize': maxQueueSize,
        'wakeLockEnabled': wakeLockEnabled,
        'hardwareMotionEnabled': hardwareMotionEnabled,
        'stationaryGpsSleep': stationaryGpsSleep,
      };
}

/// A single filtered GPS point recorded by the native engine.
class GeoPoint {
  final int? id;
  final String sessionId;
  final String deviceId;
  final double latitude;
  final double longitude;
  final double accuracy;
  final double altitude;
  final double speed;
  final double heading;
  final bool isMoving;
  final bool isMock;
  final double distanceFromPrevM;
  final DateTime recordedAt;
  final bool synced;
  final String provider;

  const GeoPoint({
    this.id,
    required this.sessionId,
    required this.deviceId,
    required this.latitude,
    required this.longitude,
    required this.accuracy,
    required this.altitude,
    required this.speed,
    required this.heading,
    required this.isMoving,
    required this.isMock,
    required this.distanceFromPrevM,
    required this.recordedAt,
    required this.synced,
    this.provider = '',
  });

  factory GeoPoint.fromMap(Map<dynamic, dynamic> map) {
    final tsMs = (map['recordedAtMs'] as num?)?.toInt() ?? 0;
    return GeoPoint(
      id: (map['id'] as num?)?.toInt(),
      sessionId: (map['sessionId'] ?? '').toString(),
      deviceId: (map['deviceId'] ?? '').toString(),
      latitude: (map['latitude'] as num?)?.toDouble() ?? 0.0,
      longitude: (map['longitude'] as num?)?.toDouble() ?? 0.0,
      accuracy: (map['accuracy'] as num?)?.toDouble() ?? 0.0,
      altitude: (map['altitude'] as num?)?.toDouble() ?? 0.0,
      speed: (map['speed'] as num?)?.toDouble() ?? 0.0,
      heading: (map['heading'] as num?)?.toDouble() ?? 0.0,
      isMoving: map['isMoving'] == true,
      isMock: map['isMock'] == true,
      distanceFromPrevM: (map['distanceFromPrevM'] as num?)?.toDouble() ?? 0.0,
      recordedAt: DateTime.fromMillisecondsSinceEpoch(tsMs, isUtc: true),
      synced: map['synced'] == true,
      provider: (map['provider'] ?? '').toString(),
    );
  }
}

/// Snapshot of device power, permission, and service health.
class HealthStatus {
  final bool isTracking;
  final bool isLocationEnabled;
  final bool isPowerSaveMode;
  final bool isIgnoringBatteryOptimizations;
  final bool canScheduleExactAlarms;
  final int batteryPercent;
  final int unsyncedCount;
  final String manufacturer;
  final String model;
  final int sdkInt;

  const HealthStatus({
    required this.isTracking,
    required this.isLocationEnabled,
    required this.isPowerSaveMode,
    required this.isIgnoringBatteryOptimizations,
    required this.canScheduleExactAlarms,
    required this.batteryPercent,
    required this.unsyncedCount,
    required this.manufacturer,
    required this.model,
    required this.sdkInt,
  });

  static const HealthStatus defaults = HealthStatus(
    isTracking: false,
    isLocationEnabled: true,
    isPowerSaveMode: false,
    isIgnoringBatteryOptimizations: true,
    canScheduleExactAlarms: true,
    batteryPercent: -1,
    unsyncedCount: 0,
    manufacturer: '',
    model: '',
    sdkInt: 0,
  );

  factory HealthStatus.fromMap(Map<dynamic, dynamic> map) => HealthStatus(
        isTracking: map['isTracking'] == true,
        isLocationEnabled: map['isLocationEnabled'] != false,
        isPowerSaveMode: map['isPowerSaveMode'] == true,
        isIgnoringBatteryOptimizations:
            map['isIgnoringBatteryOptimizations'] != false,
        canScheduleExactAlarms: map['canScheduleExactAlarms'] != false,
        batteryPercent: (map['batteryPercent'] as num?)?.toInt() ?? -1,
        unsyncedCount: (map['unsyncedCount'] as num?)?.toInt() ?? 0,
        manufacturer: (map['manufacturer'] ?? '').toString(),
        model: (map['model'] ?? '').toString(),
        sdkInt: (map['sdkInt'] as num?)?.toInt() ?? 0,
      );
}

/// Diagnostic log entry emitted by the native engine.
class TrackingLog {
  final int id;
  final DateTime timestamp;
  final String level;
  final String event;
  final String message;

  const TrackingLog({
    required this.id,
    required this.timestamp,
    required this.level,
    required this.event,
    required this.message,
  });

  factory TrackingLog.fromMap(Map<dynamic, dynamic> map) => TrackingLog(
        id: (map['id'] as num?)?.toInt() ?? 0,
        timestamp: DateTime.fromMillisecondsSinceEpoch(
          (map['timestampMs'] as num?)?.toInt() ?? 0,
          isUtc: true,
        ),
        level: (map['level'] ?? 'INFO').toString(),
        event: (map['event'] ?? '').toString(),
        message: (map['message'] ?? '').toString(),
      );
}

/// Brand-specific user setup instructions for OEM battery managers.
class OemSetupGuide {
  final String brandLabel;
  final List<String> steps;

  const OemSetupGuide({
    required this.brandLabel,
    required this.steps,
  });
}

/// Raw typed event pushed from the native engine over the EventChannel.
class TrackingEvent {
  final String type;
  final Map<dynamic, dynamic> payload;

  const TrackingEvent({
    required this.type,
    required this.payload,
  });
}
