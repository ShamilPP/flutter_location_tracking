# flutter_location_tracking

[![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

A **100% open-source, native-first** background location tracking plugin for Flutter. Collection, motion detection, filtering, offline SQLite WAL queuing, watchdog recovery, and batch HTTP sync all run inside **pure native Android (Java 17) and iOS (Swift)** — with **zero idle Flutter/Dart isolate sitting in background RAM**.

---

## Features

| Capability | Android | iOS |
| --- | :---: | :---: |
| Pure native background engine (no idle Dart isolate) | ✅ Java 17 | ✅ Swift |
| Foreground service (`foregroundServiceType="location"`, API 29+) | ✅ `START_STICKY` | ✅ `allowsBackgroundLocationUpdates` |
| Automatic provider failover (`FusedLocationProviderClient` ↔ `LocationManager`) | ✅ | ✅ CoreLocation + SLC |
| Stationary GPS sleep + `WakeLock` release while still | ✅ | ✅ `CLCircularRegion` |
| Hardware accelerometer motion wake (zero extra permissions) | ✅ | — |
| OS stationary `EXIT` geofence wake | ✅ `GeofencingClient` | ✅ `CLCircularRegion` |
| Optional `ActivityRecognitionClient` Transition API | ✅ | — |
| Speed-based `elasticityMultiplier` + heading `angleChangeDeg` trigger | ✅ | ✅ |
| Adaptive accuracy gate + `SpikeGuard` boomerang buffer + fix-age & clock-skew checks | ✅ | ✅ |
| Mock-GPS flagging (`isMock`) | ✅ | — |
| Thread-safe **SQLite WAL** offline queue + deduplication + queue cap | ✅ | ✅ built-in `SQLite3` |
| Batch HTTP sync (`envelope` & `array` modes + `arrayFieldMap` + `statusWebhookUrl`) | ✅ | ✅ |
| Reconnect auto-flush (`NetworkCallback`), `autoSyncThreshold`, exponential backoff | ✅ | ✅ |
| `401` `onAuthExpired` event + hot-swap `updateSyncHeaders()` | ✅ | ✅ |
| `onTaskRemoved` / `onDestroy` restart alarms + boot/update/GPS/PowerSave receivers | ✅ | — |
| Direct Boot (`isUserUnlocked`), permission-revocation & ANR-safe background threading | ✅ | — |
| Security split: exported system receiver vs. non-exported internal receiver | ✅ | — |
| 1,000-row diagnostic ring buffer (`getLogs()` / `clearLogs()`) | ✅ | ✅ |
| OEM Smart Control / Autostart / Battery Saver / Exact Alarm helpers | ✅ | Settings link |
| Google Play prominent disclosure dialog helper | ✅ | ✅ |
| R8 / ProGuard `consumer-rules.pro` & Apple `PrivacyInfo.xcprivacy` | ✅ | ✅ |

---

## Installation

Add `flutter_location_tracking` to your `pubspec.yaml`:

```yaml
dependencies:
  flutter_location_tracking: ^0.1.0
```

Then run:

```bash
flutter pub get
```

---

## Platform Setup

### Android
The plugin merges the required foreground service, receivers, and standard location/battery permissions automatically.

1. Request permissions in order before calling `start()`:
   - Turn ON GPS / Location Services
   - Request foreground **Precise** location (`ACCESS_FINE_LOCATION`)
   - Request notification permission on Android 13+ (`POST_NOTIFICATIONS`)
   - Show the **prominent disclosure dialog** (`showLocationDisclosureDialog`) before requesting **`ACCESS_BACKGROUND_LOCATION`** ("Allow all the time")
   - Check `getHealthStatus()` for `isPowerSaveMode == false` and `isIgnoringBatteryOptimizations == true`
2. **Optional — Activity Transition API (Android 10+):** If your app wants Play Services `STILL` / `IN_VEHICLE` / `WALKING` transition wakes in addition to the built-in zero-permission accelerometer + geofence wake, declare and grant `android.permission.ACTIVITY_RECOGNITION` in your host app manifest. If omitted, the plugin skips it cleanly.
3. **OEM Smart Control / Autostart:** Call `getOemSetupGuide(status.manufacturer)` and `openOemAutoStartSettings()` to guide users on OnePlus / Oppo / Realme, Xiaomi / Redmi / POCO, Vivo / iQOO, Samsung, and Huawei / Honor phones.

### iOS
Add the following keys to your `ios/Runner/Info.plist`:

```xml
<key>NSLocationWhenInUseUsageDescription</key>
<string>Tracks your route, distance, and stops while tracking is active.</string>
<key>NSLocationAlwaysAndWhenInUseUsageDescription</key>
<string>Continues tracking your route in the background while tracking is active.</string>
<key>UIBackgroundModes</key>
<array>
  <string>location</string>
  <string>fetch</string>
</array>
```

`PrivacyInfo.xcprivacy` is bundled automatically.

---

## Quick Start

```dart
import 'package:flutter_location_tracking/flutter_location_tracking.dart';

// 1. Show Google Play prominent disclosure before requesting background location
final accepted = await showLocationDisclosureDialog(
  context,
  appName: 'My Field App',
);
if (!accepted) return;

// 2. Start native background tracking (pick a preset and customize with copyWith)
await FlutterLocationTracking.start(
  TrackingConfig(
    sessionId: 'session-uuid',
    deviceId: 'device-uuid',
    filter: const FilterConfig.fieldShift().copyWith(
      movingDistanceM: 35,
      movingIntervalS: 20,
    ),
    sync: const SyncConfig(
      url: 'https://your-api.example.com/tracking/sync',
      payloadMode: SyncPayloadMode.envelope,
      headers: {'Authorization': 'Bearer <token>'},
      intervalS: 60,
      batchSize: 150,
      autoSyncThreshold: 15,
    ),
    heartbeatIntervalS: 120,
    watchdogIntervalS: 120,
    staleAlertThresholdS: 300,
    hardwareMotionEnabled: true,
    stationaryGpsSleep: true,
  ),
);
```

### Filter Presets (No Plugin Changes Needed)

Host apps can tune every sampling, accuracy, and sync setting directly via `FilterConfig`, `SyncConfig`, `TrackingConfig`, and `.copyWith(...)`:

| Preset | Moving (`time / dist / angle`) | Stationary (`interval / radius / stop`) | Best For |
| --- | --- | --- | --- |
| `FilterConfig.highFrequency()` | `5s / 4m / 15°` | `10s / 30m / 90s` | Delivery dispatch, testing |
| `FilterConfig.fieldShift()` *(default)* | `20s / 35m / 30°` | `180s / 45m / 180s` | 8–10h field employee shifts |
| `FilterConfig.batterySaver()` | `60s / 75m / 45°` | `300s / 60m / 240s` | Long patrols, ultra low-power |

All presets enforce strict spike safety (`35m / 55m / 75m` accuracy caps, `36 m/s` max speed, `15s` max fix age, and the 1-fix `SpikeGuard` boomerang confirmation buffer).

```dart
// Customize any single knob cleanly
final custom = const FilterConfig.fieldShift().copyWith(
  movingDistanceM: 50,
  normalMaxAccuracyM: 30,
  maxFixAgeS: 10,
);
```

### Listen to live events

```dart
FlutterLocationTracking.onLocation.listen((point) {
  print('${point.latitude}, ${point.longitude} (±${point.accuracy}m)');
});

FlutterLocationTracking.onMotionChange.listen((state) {
  print('Motion state: ${state.name}'); // moving | stationary
});

FlutterLocationTracking.onHealthChange.listen((health) {
  print('PowerSave=${health.isPowerSaveMode}, Unrestricted=${health.isIgnoringBatteryOptimizations}');
});

FlutterLocationTracking.onHeartbeat.listen((health) {
  print('Heartbeat — unsynced=${health.unsyncedCount}, battery=${health.batteryPercent}%');
});

FlutterLocationTracking.onAuthExpired.listen((statusCode) async {
  final freshToken = await refreshMyJwt();
  await FlutterLocationTracking.updateSyncHeaders({
    'Authorization': 'Bearer $freshToken',
  });
});
```

### Sync Modes

1. **`SyncPayloadMode.envelope` (recommended for custom APIs / RPCs):**
   Posts a single JSON object containing device health (`device_id`, `session_id`, `is_tracking`, `gps_enabled`, `power_save_on`, `battery_unrestricted`, `exact_alarm_allowed`, `battery_pct`, `sent_at`) plus `points: [...]`.
2. **`SyncPayloadMode.array` (for REST bulk endpoints like Supabase PostgREST):**
   Posts a JSON array of point rows. Override column names via `SyncConfig.arrayFieldMap`, and optionally pass `statusWebhookUrl` to keep a separate device `last_seen_at` row fresh even when the Flutter UI is terminated.

### Stop & Inspect Diagnostics

```dart
// Flush remaining offline points and stop cleanly
await FlutterLocationTracking.stop(flushBeforeStop: true);

// Inspect native ring-buffer logs (kills, restarts, failovers, HTTP errors)
final logs = await FlutterLocationTracking.getLogs(limit: 200);
for (final log in logs) {
  print('[${log.level}] ${log.event}: ${log.message}');
}
```

---

## OS Limits & Honest Reliability Notes
- **No app or SDK** on Android can bypass **Super Power Saving / Extreme Battery Saver** or user-enforced **OEM Smart Control** restrictions. Use `getHealthStatus()`, `getOemSetupGuide()`, and the built-in `open*Settings()` helpers to detect restrictions early and guide users directly to the right Settings screen.
- **Play Store compliance:** Always show a clear prominent disclosure before requesting `ACCESS_BACKGROUND_LOCATION` and document your `FOREGROUND_SERVICE_LOCATION` justification in Play Console.
- **Status (`0.1.0`):** Android engine is unit-tested and Gradle-verified; iOS engine is implemented and Swift-parsed — full Xcode device build and real-world 8-hour OEM benchmarks are planned before `1.0.0`.

## Example
See the runnable demo app in [`example/`](example/) demonstrating permissions disclosure, Start/Stop, health status, OEM settings launch, manual sync, and native log viewing.

## License
Apache License 2.0 — see [LICENSE](LICENSE).
