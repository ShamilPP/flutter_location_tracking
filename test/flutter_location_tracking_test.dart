import 'package:flutter/services.dart';
import 'package:flutter_location_tracking/flutter_location_tracking.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const channel = MethodChannel('flutter_location_tracking/methods');
  final calls = <MethodCall>[];

  setUp(() {
    calls.clear();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      switch (call.method) {
        case 'start':
        case 'stop':
        case 'syncNow':
        case 'isTracking':
        case 'openOemAutoStartSettings':
          return true;
        case 'getUnsyncedCount':
          return 7;
        case 'getHealthStatus':
          return {
            'isTracking': true,
            'isLocationEnabled': true,
            'isPowerSaveMode': false,
            'isIgnoringBatteryOptimizations': true,
            'canScheduleExactAlarms': true,
            'batteryPercent': 84,
            'unsyncedCount': 3,
            'manufacturer': 'OnePlus',
            'model': 'CPH2581',
            'sdkInt': 35,
          };
        case 'getPoints':
          return [
            {
              'id': 1,
              'sessionId': 's1',
              'deviceId': 'd1',
              'latitude': 9.99168,
              'longitude': 76.31124,
              'accuracy': 5.2,
              'altitude': 12.0,
              'speed': 3.4,
              'heading': 90.0,
              'isMoving': true,
              'isMock': false,
              'distanceFromPrevM': 18.5,
              'recordedAtMs': 1700000000000,
              'synced': true,
              'provider': 'fused',
            },
          ];
        case 'getLogs':
          return [
            {
              'id': 10,
              'timestampMs': 1700000000000,
              'level': 'WARN',
              'event': 'PROVIDER_FAILOVER',
              'message': 'switching to raw',
            },
          ];
        default:
          return null;
      }
    });
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
  });

  test('start serializes TrackingConfig including sync & webhook fields', () async {
    final config = TrackingConfig(
      sessionId: 'ses-1',
      deviceId: 'dev-1',
      filter: const FilterConfig.highFrequency(),
      sync: const SyncConfig(
        url: 'https://example.com/points',
        payloadMode: SyncPayloadMode.array,
        headers: {'apikey': 'abc'},
        intervalS: 15,
        batchSize: 100,
        statusWebhookUrl: 'https://example.com/devices',
        statusWebhookExtra: {'name': 'Jithin'},
      ),
    );

    final ok = await FlutterLocationTracking.start(config);
    expect(ok, isTrue);
    expect(calls.single.method, 'start');
    final args = calls.single.arguments as Map;
    expect(args['sessionId'], 'ses-1');
    expect(args['deviceId'], 'dev-1');
    expect(args['sync']['payloadMode'], 'array');
    expect(args['sync']['statusWebhookExtra']['name'], 'Jithin');
    expect(args['filter']['movingIntervalS'], 5);
  });

  test('getHealthStatus parses native health snapshot', () async {
    final status = await FlutterLocationTracking.getHealthStatus();
    expect(status.isTracking, isTrue);
    expect(status.batteryPercent, 84);
    expect(status.unsyncedCount, 3);
    expect(status.manufacturer, 'OnePlus');
    expect(status.sdkInt, 35);
  });

  test('getPoints and getLogs deserialize records cleanly', () async {
    final pts = await FlutterLocationTracking.getPoints(sessionId: 's1');
    expect(pts, hasLength(1));
    expect(pts.first.latitude, closeTo(9.99168, 0.00001));
    expect(pts.first.provider, 'fused');
    expect(pts.first.isMock, isFalse);

    final logs = await FlutterLocationTracking.getLogs(limit: 50);
    expect(logs, hasLength(1));
    expect(logs.first.event, 'PROVIDER_FAILOVER');
    expect(logs.first.level, 'WARN');
  });

  test('getOemSetupGuide returns brand-specific instructions', () {
    expect(
      FlutterLocationTracking.getOemSetupGuide('OnePlus').brandLabel,
      contains('OnePlus'),
    );
    expect(
      FlutterLocationTracking.getOemSetupGuide('Xiaomi').brandLabel,
      contains('Xiaomi'),
    );
    expect(
      FlutterLocationTracking.getOemSetupGuide('samsung').brandLabel,
      contains('Samsung'),
    );
    expect(
      FlutterLocationTracking.getOemSetupGuide('vivo').brandLabel,
      contains('Vivo'),
    );
    expect(
      FlutterLocationTracking.getOemSetupGuide('Google').brandLabel,
      'Android Device',
    );
  });

  test('FilterConfig presets and copyWith helpers override cleanly', () {
    const shift = FilterConfig.fieldShift();
    expect(shift.movingIntervalS, 20);
    expect(shift.movingDistanceM, 35.0);
    expect(shift.stationaryIntervalS, 180);

    const saver = FilterConfig.batterySaver();
    expect(saver.movingIntervalS, 60);
    expect(saver.movingDistanceM, 75.0);
    expect(saver.elasticityMultiplier, 1.5);

    final custom = shift.copyWith(movingDistanceM: 50.0, maxFixAgeS: 10);
    expect(custom.movingDistanceM, 50.0);
    expect(custom.maxFixAgeS, 10);
    expect(custom.movingIntervalS, 20);

    final customSync = const SyncConfig().copyWith(intervalS: 90, batchSize: 200);
    expect(customSync.intervalS, 90);
    expect(customSync.batchSize, 200);

    final cfg = TrackingConfig(sessionId: 's', deviceId: 'd', filter: shift);
    final updated = cfg.copyWith(filter: custom, sync: customSync);
    expect(updated.filter.movingDistanceM, 50.0);
    expect(updated.sync.intervalS, 90);
  });
}
