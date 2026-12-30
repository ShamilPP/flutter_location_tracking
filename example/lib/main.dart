import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter_location_tracking/flutter_location_tracking.dart';

void main() {
  runApp(const MaterialApp(home: ExampleTrackingPage()));
}

class ExampleTrackingPage extends StatefulWidget {
  const ExampleTrackingPage({super.key});

  @override
  State<ExampleTrackingPage> createState() => _ExampleTrackingPageState();
}

class _ExampleTrackingPageState extends State<ExampleTrackingPage> {
  HealthStatus _health = HealthStatus.defaults;
  MotionState _motion = MotionState.moving;
  GeoPoint? _lastPoint;
  List<TrackingLog> _logs = const [];
  StreamSubscription<GeoPoint>? _locSub;
  StreamSubscription<MotionState>? _motionSub;
  StreamSubscription<HealthStatus>? _healthSub;

  @override
  void initState() {
    super.initState();
    _refresh();
    _locSub = FlutterLocationTracking.onLocation.listen((pt) {
      if (mounted) setState(() => _lastPoint = pt);
    });
    _motionSub = FlutterLocationTracking.onMotionChange.listen((m) {
      if (mounted) setState(() => _motion = m);
    });
    _healthSub = FlutterLocationTracking.onHealthChange.listen((h) {
      if (mounted) setState(() => _health = h);
    });
  }

  @override
  void dispose() {
    _locSub?.cancel();
    _motionSub?.cancel();
    _healthSub?.cancel();
    super.dispose();
  }

  Future<void> _refresh() async {
    final health = await FlutterLocationTracking.getHealthStatus();
    final logs = await FlutterLocationTracking.getLogs(limit: 50);
    if (!mounted) return;
    setState(() {
      _health = health;
      _logs = logs;
    });
  }

  Future<void> _start() async {
    final accepted = await showLocationDisclosureDialog(
      context,
      appName: 'FLT Example',
    );
    if (!accepted) return;
    await FlutterLocationTracking.start(
      TrackingConfig(
        sessionId: 'demo-session-${DateTime.now().millisecondsSinceEpoch}',
        deviceId: 'demo-device',
        filter: const FilterConfig(),
        sync: const SyncConfig(),
      ),
    );
    await _refresh();
  }

  Future<void> _stop() async {
    await FlutterLocationTracking.stop(flushBeforeStop: true);
    await _refresh();
  }

  @override
  Widget build(BuildContext context) {
    final guide = FlutterLocationTracking.getOemSetupGuide(_health.manufacturer);
    return Scaffold(
      appBar: AppBar(title: const Text('flutter_location_tracking Demo')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          Text('Tracking: ${_health.isTracking} | Motion: ${_motion.name}'),
          Text('GPS: ${_health.isLocationEnabled} | PowerSave: ${_health.isPowerSaveMode} | Unrestricted: ${_health.isIgnoringBatteryOptimizations}'),
          Text('Battery: ${_health.batteryPercent}% | Unsynced: ${_health.unsyncedCount}'),
          if (_lastPoint != null)
            Text('Last: ${_lastPoint!.latitude.toStringAsFixed(6)}, ${_lastPoint!.longitude.toStringAsFixed(6)} (±${_lastPoint!.accuracy.toStringAsFixed(1)}m)'),
          const SizedBox(height: 12),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              ElevatedButton(onPressed: _start, child: const Text('Start')),
              ElevatedButton(onPressed: _stop, child: const Text('Stop')),
              OutlinedButton(onPressed: _refresh, child: const Text('Refresh')),
              OutlinedButton(
                onPressed: FlutterLocationTracking.openOemAutoStartSettings,
                child: Text('OEM (${guide.brandLabel})'),
              ),
              OutlinedButton(
                onPressed: FlutterLocationTracking.syncNow,
                child: const Text('Sync Now'),
              ),
            ],
          ),
          const Divider(height: 24),
          Text('Logs (${_logs.length})', style: Theme.of(context).textTheme.titleMedium),
          for (final l in _logs)
            Text('[${l.level}] ${l.event}: ${l.message}', style: const TextStyle(fontSize: 12)),
        ],
      ),
    );
  }
}
