/// Native-first background location tracking plugin for Flutter.
///
/// Runs collection, motion detection, filtering, SQLite WAL offline queuing,
/// watchdog recovery, and batch HTTP sync inside pure native Android/iOS code
/// with no idle Flutter/Dart isolate running in the background.
library;

export 'src/flutter_location_tracking_client.dart';
export 'src/models.dart';
export 'src/oem_guides.dart';
export 'src/prominent_disclosure.dart';
