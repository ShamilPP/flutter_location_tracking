# flutter_location_tracking

[![pub package](https://img.shields.io/pub/v/flutter_location_tracking.svg)](https://pub.dev/packages/flutter_location_tracking)
[![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

A native-first background location tracking plugin for Flutter with offline SQLite storage, motion-aware battery saving, GPS spike filtering, and automatic batch HTTP sync.

Collection, filtering, queuing, and syncing run directly inside native Android (Java) and iOS (Swift) code — no idle Dart isolate stays running in the background.

## Features

- **Native background engines** — Android foreground service (`START_STICKY`) and iOS `CLLocationManager` with significant-change updates.
- **Offline SQLite queue** — WAL-mode local database with deduplication, configurable queue cap, and automatic retry with exponential backoff.
- **Motion-aware GPS sleep** — Switches to low-power mode while stationary and wakes via accelerometer, geofence exit, and optional activity recognition.
- **GPS spike filtering** — Adaptive accuracy gates, speed checks, fix-age validation, heading-change sampling, and boomerang-spike filtering.
- **Flexible batch sync** — Upload JSON envelopes or flat arrays to any REST endpoint, with custom headers, token-refresh callbacks, and reconnect auto-flush.
- **Provider failover & recovery** — Automatically falls back from Fused Location to Android `LocationManager`, plus watchdog restart checks and diagnostic logs.
- **Battery & OEM helpers** — Check GPS, power saver, and battery-optimization status, with helpers for Android OEM settings screens and a Play Store disclosure dialog.

## Platform Support

| Android | iOS |
| :---: | :---: |
| SDK 24+ | iOS 13.0+ |

## Installation

Add `flutter_location_tracking` to your `pubspec.yaml`:

```yaml
dependencies:
  flutter_location_tracking: ^0.1.1
```

Then run:

```bash
flutter pub get
```

## Platform Setup

### Android

The plugin automatically merges the required foreground service, receivers, and standard location/battery permissions.

Before starting tracking, guide users through these steps in order:

1. Ensure Location Services (GPS) are turned on.
2. Request foreground precise location (`ACCESS_FINE_LOCATION`).
3. Request notification permission on Android 13+ (`POST_NOTIFICATIONS`).
4. Show a prominent disclosure dialog (`showLocationDisclosureDialog`) before requesting background location (`ACCESS_BACKGROUND_LOCATION`).
5. Check `getHealthStatus()` for power-saver and battery-optimization restrictions.

**Optional — Activity Recognition (Android 10+):** Declare and grant `android.permission.ACTIVITY_RECOGNITION` in your app manifest if you want activity transition wakeups in addition to accelerometer and geofence wakeups.

### iOS

Add the following keys to `ios/Runner/Info.plist`:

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

A privacy manifest (`PrivacyInfo.xcprivacy`) is included automatically.

## Usage

### Start tracking

```dart
import 'package:flutter_location_tracking/flutter_location_tracking.dart';

// Show a prominent disclosure before requesting background location (Android / Play Store)
final accepted = await showLocationDisclosureDialog(
  context,
  appName: 'My App',
);
if (!accepted) return;

await FlutterLocationTracking.start(
  TrackingConfig(
    sessionId: 'session-id',
    deviceId: 'device-id',
    filter: const FilterConfig.fieldShift(),
    sync: const SyncConfig(
      url: 'https://api.example.com/tracking/sync',
      headers: {'Authorization': 'Bearer <token>'},
      intervalS: 60,
      batchSize: 150,
    ),
  ),
);
```

### Listen to updates

```dart
FlutterLocationTracking.onLocation.listen((point) {
  print('${point.latitude}, ${point.longitude} (±${point.accuracy}m)');
});

FlutterLocationTracking.onMotionChange.listen((state) {
  print('Motion: ${state.name}'); // moving | stationary
});

FlutterLocationTracking.onHealthChange.listen((health) {
  print('Power saver: ${health.isPowerSaveMode}');
});

FlutterLocationTracking.onHeartbeat.listen((health) {
  print('Unsynced: ${health.unsyncedCount}, battery: ${health.batteryPercent}%');
});

// Refresh expired auth tokens without stopping tracking
FlutterLocationTracking.onAuthExpired.listen((statusCode) async {
  final token = await refreshToken();
  await FlutterLocationTracking.updateSyncHeaders({
    'Authorization': 'Bearer $token',
  });
});
```

### Stop tracking

```dart
await FlutterLocationTracking.stop(flushBeforeStop: true);
```

### Filter presets

Use a built-in preset and customize any value with `copyWith`:

| Preset | Moving (time / dist / angle) | Stationary (interval / radius / stop) | Best for |
| --- | --- | --- | --- |
| `FilterConfig.highFrequency()` | `5s / 4m / 15°` | `10s / 30m / 90s` | Delivery, live dispatch, testing |
| `FilterConfig.fieldShift()` *(default)* | `20s / 35m / 30°` | `180s / 45m / 180s` | 8–10h field shifts |
| `FilterConfig.batterySaver()` | `60s / 75m / 45°` | `300s / 60m / 240s` | Long patrols, low power |

```dart
final filter = const FilterConfig.fieldShift().copyWith(
  movingDistanceM: 50,
  normalMaxAccuracyM: 30,
);
```

### Sync modes

Set `payloadMode` on `SyncConfig`:

- **`SyncPayloadMode.envelope`** *(default)* — Sends a single JSON object containing device/health metadata (`device_id`, `session_id`, `is_tracking`, `gps_enabled`, `power_save_on`, `battery_unrestricted`, `exact_alarm_allowed`, `battery_pct`, `sent_at`) and `points: [...]`.
- **`SyncPayloadMode.array`** — Sends a JSON array of point objects (useful for REST bulk endpoints such as PostgREST / Supabase). Use `arrayFieldMap` to rename keys, and optionally set `statusWebhookUrl` to keep a device status row updated.

Leave `SyncConfig.url` empty to store points locally in SQLite without HTTP uploads.

### Diagnostics & OEM settings

```dart
final health = await FlutterLocationTracking.getHealthStatus();
final unsynced = await FlutterLocationTracking.getUnsyncedCount();
final logs = await FlutterLocationTracking.getLogs(limit: 100);

// Show brand-specific battery setup guidance
final guide = FlutterLocationTracking.getOemSetupGuide(health.manufacturer);
await FlutterLocationTracking.openOemAutoStartSettings();

// Trigger a manual sync
await FlutterLocationTracking.syncNow();
```

## API Overview

| Method / Stream | Description |
| --- | --- |
| `start(TrackingConfig)` | Starts background location tracking. |
| `stop({flushBeforeStop})` | Stops tracking and optionally flushes queued points. |
| `isTracking()` | Returns whether a tracking session is active. |
| `syncNow()` | Immediately uploads queued unsynced points. |
| `updateSyncHeaders(headers)` | Updates HTTP sync headers without restarting tracking. |
| `getPoints({sessionId, limit, offset})` | Reads stored points from the native SQLite queue. |
| `getUnsyncedCount()` | Returns the number of points pending upload. |
| `getHealthStatus()` | Returns GPS, battery, power-saver, and queue status. |
| `getLogs({limit})` / `clearLogs()` | Reads or clears the native diagnostic log buffer. |
| `getOemSetupGuide(manufacturer)` | Returns brand-specific Android background setup steps. |
| `requestIgnoreBatteryOptimizations()` | Opens the Android battery exemption prompt. |
| `open*Settings()` | Opens power saver, battery, exact alarm, OEM, or app settings. |
| `onLocation` | Stream of accepted `GeoPoint` updates while the UI is active. |
| `onMotionChange` | Stream of `MotionState` changes (`moving` / `stationary`). |
| `onHealthChange` | Stream of device/tracking health changes. |
| `onHeartbeat` | Periodic `HealthStatus` stream at `heartbeatIntervalS`. |
| `onAuthExpired` | Emitted on HTTP `401` so auth headers can be refreshed. |

## Notes

- **Android power limits:** No app or plugin can bypass Extreme Battery Saver / Super Power Saving or user-enforced OEM background freezes. Use `getHealthStatus()` and the OEM settings helpers to inform users before tracking starts.
- **Google Play policy:** Always display a clear prominent disclosure before requesting `ACCESS_BACKGROUND_LOCATION` and justify `FOREGROUND_SERVICE_LOCATION` in Play Console.
- **Maturity (`0.1.x`):** Android and iOS native engines are implemented; verify on target physical devices (especially OEM Android phones and Xcode-signed iOS builds) before production rollout.

## Example

See the [example app](example/) for a complete demo covering disclosure, start/stop, health status, OEM settings, manual sync, and log inspection.

## License

Licensed under the [Apache License 2.0](LICENSE).
