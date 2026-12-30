## 0.1.1

* Simplified and reorganized `README.md` with clear installation, platform setup, usage examples, and API reference for pub.dev.

## 0.1.0

* **Initial release of `flutter_location_tracking` (Apache 2.0).**
* **Android native engine (Java 17, zero background Dart isolate):**
  * Foreground location service (`foregroundServiceType="location"` on API 29+, `START_STICKY`) with `onTaskRemoved()` and `onDestroy()` restart alarms.
  * Automatic provider failover between `FusedLocationProviderClient` and raw Android `LocationManager` (works on devices without Google Play Services).
  * Stationary GPS sleep that releases `PARTIAL_WAKE_LOCK` while still and re-acquires it immediately on movement.
  * Triple wake stack while stationary: zero-permission accelerometer (`HardwareMotionDetector`), OS `GeofencingClient` circular `EXIT` fence (`StationaryGeofenceHelper`), and optional `ActivityRecognitionClient` Transition API (`ActivityTransitionHelper`).
  * `PositionFilter` & `MotionStateMachine` with speed-based `elasticityMultiplier` / `disableElasticity`, wrap-around heading `angleChangeDeg` trigger, adaptive accuracy gate, teleport/zero-delta spike guards, clock-skew clamping, and mock-GPS flagging.
  * Thread-safe **SQLite WAL** offline queue (`UNIQUE(session_id, recorded_at_ms, latitude, longitude)`, throttled pruning) + 1,000-row diagnostic ring buffer (`getLogs()` / `clearLogs()`).
  * `SyncEngine` with `envelope` and `array` payload modes, customizable `arrayFieldMap`, optional `statusWebhookUrl`, `autoSyncThreshold`, `SYNC_PENDING` follow-up queue, `ACTION_SYNC_RETRY` offline retry alarms, `ConnectivityManager.NetworkCallback` reconnect flush, exponential backoff, `401` `auth_expired` event, and hot-swap `updateSyncHeaders()`.
  * Low-end & security hardening: dedicated `dbExecutor` (no main-thread SQLite I/O), `goAsync()` receivers, Direct Boot `isUserUnlocked()` guard, `hasLocationPermission()` guard, `stoppedDueToDenial` loop guard, `Data Saver` logging, and split exported `TrackingReceiver` vs. non-exported `TrackingInternalReceiver`.
  * `PowerHelper` diagnostics (`isPowerSaveMode`, `isIgnoringBatteryOptimizations`, `canScheduleExactAlarms`, battery percent, unsynced count) and OEM Autostart / Smart Control / Exact Alarm / Battery Saver settings launchers.
  * R8/ProGuard `consumer-rules.pro`.
* **iOS native engine (Swift):**
  * `CLLocationManager` with `allowsBackgroundLocationUpdates`, Significant Location Change, and stationary `CLCircularRegion` exit wake.
  * Built-in `SQLite3` WAL offline queue (`PointDatabase.swift`) with zero extra CocoaPods.
  * `PositionFilter.swift`, `MotionStateMachine.swift`, batched `URLSession` HTTP sync (`envelope` & `array` + `arrayFieldMap` + `statusWebhookUrl` + backoff + `401` `auth_expired` + `updateSyncHeaders`), and `PrivacyInfo.xcprivacy`.
* **Dart API & Tooling:**
  * Typed config/models, `onLocation`, `onMotionChange`, `onHealthChange`, `onHeartbeat`, and `onAuthExpired` streams, brand-specific `getOemSetupGuide()`, and Google Play `showLocationDisclosureDialog()` helper.
  * Runnable `example/` app, Dart unit tests (4), Android JUnit tests (12), and GitHub Actions CI workflow.
