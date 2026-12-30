import Foundation
import SQLite3

struct GeoPointRecord {
  let id: Int64
  let sessionId: String
  let deviceId: String
  let latitude: Double
  let longitude: Double
  let accuracy: Double
  let altitude: Double
  let speed: Double
  let heading: Double
  let isMoving: Bool
  let isMock: Bool
  let distanceFromPrevM: Double
  let recordedAtMs: Int64
  let synced: Bool
  let provider: String

  static func isoUtc(_ ms: Int64) -> String {
    let f = ISO8601DateFormatter()
    f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    return f.string(from: Date(timeIntervalSince1970: Double(ms) / 1000.0))
  }

  func toDictionary() -> [String: Any] {
    return [
      "id": id,
      "sessionId": sessionId,
      "deviceId": deviceId,
      "latitude": latitude,
      "longitude": longitude,
      "accuracy": accuracy,
      "altitude": altitude,
      "speed": speed,
      "heading": heading,
      "isMoving": isMoving,
      "isMock": isMock,
      "distanceFromPrevM": distanceFromPrevM,
      "recordedAtMs": recordedAtMs,
      "synced": synced,
      "provider": provider,
    ]
  }

  func toEnvelopeJson() -> [String: Any] {
    return [
      "id": id,
      "lat": latitude,
      "lng": longitude,
      "accuracy": accuracy,
      "altitude": altitude,
      "speed": speed,
      "heading": heading,
      "is_moving": isMoving,
      "is_mock": isMock,
      "distance_from_prev_m": distanceFromPrevM,
      "provider": provider,
      "recorded_at": Self.isoUtc(recordedAtMs),
    ]
  }

  func toRestRowJson(fieldMap: [String: String]) -> [String: Any] {
    func k(_ def: String) -> String {
      if let mapped = fieldMap[def], !mapped.isEmpty { return mapped }
      return def
    }
    return [
      k("session_id"): sessionId,
      k("device_id"): deviceId,
      k("local_point_id"): id,
      k("latitude"): latitude,
      k("longitude"): longitude,
      k("accuracy"): accuracy,
      k("altitude"): altitude,
      k("speed"): speed,
      k("heading"): heading,
      k("is_moving"): isMoving,
      k("distance_from_prev_m"): distanceFromPrevM,
      k("recorded_at"): Self.isoUtc(recordedAtMs),
    ]
  }
}

/// Thread-safe SQLite3 WAL offline queue and 1,000-row diagnostic log store (zero external pods).
final class PointDatabase {
  static let shared = PointDatabase()

  private let queue = DispatchQueue(label: "com.flutterlocationtracking.sqlite")
  private var db: OpaquePointer?
  private let maxLogRows = 1000
  private let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
  private var pointInsertsSincePrune = 0
  private var logInsertsSincePrune = 0

  private init() {
    openDatabase()
  }

  private func openDatabase() {
    queue.sync {
      let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
      try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
      let url = dir.appendingPathComponent("flutter_location_tracking.sqlite")
      if sqlite3_open(url.path, &db) != SQLITE_OK { return }
      exec("PRAGMA journal_mode = WAL;")
      exec("PRAGMA busy_timeout = 5000;")
      exec("""
        CREATE TABLE IF NOT EXISTS points (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          session_id TEXT NOT NULL,
          device_id TEXT NOT NULL,
          latitude REAL NOT NULL,
          longitude REAL NOT NULL,
          accuracy REAL NOT NULL,
          altitude REAL NOT NULL,
          speed REAL NOT NULL,
          heading REAL NOT NULL,
          is_moving INTEGER NOT NULL,
          is_mock INTEGER NOT NULL,
          distance_from_prev_m REAL NOT NULL,
          recorded_at_ms INTEGER NOT NULL,
          synced INTEGER NOT NULL DEFAULT 0,
          provider TEXT NOT NULL DEFAULT '',
          UNIQUE(session_id, recorded_at_ms, latitude, longitude)
        );
      """)
      exec("CREATE INDEX IF NOT EXISTS idx_pts_synced ON points(synced, id);")
      exec("CREATE INDEX IF NOT EXISTS idx_pts_session ON points(session_id, recorded_at_ms);")
      exec("""
        CREATE TABLE IF NOT EXISTS logs (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          timestamp_ms INTEGER NOT NULL,
          level TEXT NOT NULL,
          event TEXT NOT NULL,
          message TEXT NOT NULL
        );
      """)
    }
  }

  private func exec(_ sql: String) {
    guard let db = db else { return }
    sqlite3_exec(db, sql, nil, nil, nil)
  }

  func insertPoint(
    sessionId: String,
    deviceId: String,
    latitude: Double,
    longitude: Double,
    accuracy: Double,
    altitude: Double,
    speed: Double,
    heading: Double,
    isMoving: Bool,
    isMock: Bool,
    distanceFromPrevM: Double,
    recordedAtMs: Int64,
    provider: String,
    maxQueueSize: Int
  ) -> GeoPointRecord? {
    return queue.sync {
      guard let db = db else { return nil }
      let sql = """
        INSERT OR IGNORE INTO points
        (session_id, device_id, latitude, longitude, accuracy, altitude, speed, heading,
         is_moving, is_mock, distance_from_prev_m, recorded_at_ms, synced, provider)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?);
      """
      var stmt: OpaquePointer?
      guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else { return nil }
      defer { sqlite3_finalize(stmt) }

      sqlite3_bind_text(stmt, 1, sessionId, -1, transient)
      sqlite3_bind_text(stmt, 2, deviceId, -1, transient)
      sqlite3_bind_double(stmt, 3, latitude)
      sqlite3_bind_double(stmt, 4, longitude)
      sqlite3_bind_double(stmt, 5, accuracy)
      sqlite3_bind_double(stmt, 6, altitude)
      sqlite3_bind_double(stmt, 7, speed)
      sqlite3_bind_double(stmt, 8, heading)
      sqlite3_bind_int(stmt, 9, isMoving ? 1 : 0)
      sqlite3_bind_int(stmt, 10, isMock ? 1 : 0)
      sqlite3_bind_double(stmt, 11, distanceFromPrevM)
      sqlite3_bind_int64(stmt, 12, recordedAtMs)
      sqlite3_bind_text(stmt, 13, provider, -1, transient)

      guard sqlite3_step(stmt) == SQLITE_DONE, sqlite3_changes(db) > 0 else { return nil }
      let rowId = sqlite3_last_insert_rowid(db)
      pointInsertsSincePrune += 1
      if pointInsertsSincePrune >= 100 {
        pointInsertsSincePrune = 0
        pruneIfNeeded(maxQueueSize: max(500, maxQueueSize))
      }
      return GeoPointRecord(
        id: rowId, sessionId: sessionId, deviceId: deviceId, latitude: latitude,
        longitude: longitude, accuracy: accuracy, altitude: altitude, speed: speed,
        heading: heading, isMoving: isMoving, isMock: isMock,
        distanceFromPrevM: distanceFromPrevM, recordedAtMs: recordedAtMs,
        synced: false, provider: provider
      )
    }
  }

  private func pruneIfNeeded(maxQueueSize: Int) {
    guard let db = db else { return }
    var stmt: OpaquePointer?
    guard sqlite3_prepare_v2(db, "SELECT COUNT(*) FROM points;", -1, &stmt, nil) == SQLITE_OK else { return }
    let count = sqlite3_step(stmt) == SQLITE_ROW ? Int(sqlite3_column_int64(stmt, 0)) : 0
    sqlite3_finalize(stmt)
    if count > maxQueueSize {
      let excess = count - maxQueueSize
      exec("DELETE FROM points WHERE id IN (SELECT id FROM points ORDER BY synced DESC, id ASC LIMIT \(excess));")
    }
  }

  func getLastPoint(sessionId: String) -> GeoPointRecord? {
    return queue.sync {
      guard let db = db else { return nil }
      let sql = "SELECT * FROM points WHERE session_id = ? ORDER BY recorded_at_ms DESC, id DESC LIMIT 1;"
      var stmt: OpaquePointer?
      guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else { return nil }
      defer { sqlite3_finalize(stmt) }
      sqlite3_bind_text(stmt, 1, sessionId, -1, transient)
      return sqlite3_step(stmt) == SQLITE_ROW ? readPoint(stmt) : nil
    }
  }

  func getUnsyncedPoints(limit: Int) -> [GeoPointRecord] {
    return queue.sync {
      guard let db = db else { return [] }
      var out: [GeoPointRecord] = []
      var stmt: OpaquePointer?
      let sql = "SELECT * FROM points WHERE synced = 0 ORDER BY id ASC LIMIT ?;"
      guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else { return [] }
      defer { sqlite3_finalize(stmt) }
      sqlite3_bind_int(stmt, 1, Int32(max(1, limit)))
      while sqlite3_step(stmt) == SQLITE_ROW {
        if let p = readPoint(stmt) { out.append(p) }
      }
      return out
    }
  }

  func markPointsSynced(_ ids: [Int64]) {
    guard !ids.isEmpty else { return }
    queue.sync {
      guard let db = db else { return }
      let list = ids.map { String($0) }.joined(separator: ",")
      sqlite3_exec(db, "UPDATE points SET synced = 1 WHERE id IN (\(list));", nil, nil, nil)
    }
  }

  func countUnsynced() -> Int {
    return queue.sync {
      guard let db = db else { return 0 }
      var stmt: OpaquePointer?
      guard sqlite3_prepare_v2(db, "SELECT COUNT(*) FROM points WHERE synced = 0;", -1, &stmt, nil) == SQLITE_OK else { return 0 }
      defer { sqlite3_finalize(stmt) }
      return sqlite3_step(stmt) == SQLITE_ROW ? Int(sqlite3_column_int64(stmt, 0)) : 0
    }
  }

  func getPointsForSession(_ sessionId: String, limit: Int, offset: Int) -> [GeoPointRecord] {
    return queue.sync {
      guard let db = db else { return [] }
      var out: [GeoPointRecord] = []
      var stmt: OpaquePointer?
      let sql = "SELECT * FROM points WHERE session_id = ? ORDER BY recorded_at_ms ASC, id ASC LIMIT ? OFFSET ?;"
      guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else { return [] }
      defer { sqlite3_finalize(stmt) }
      sqlite3_bind_text(stmt, 1, sessionId, -1, transient)
      sqlite3_bind_int(stmt, 2, Int32(max(1, limit)))
      sqlite3_bind_int(stmt, 3, Int32(max(0, offset)))
      while sqlite3_step(stmt) == SQLITE_ROW {
        if let p = readPoint(stmt) { out.append(p) }
      }
      return out
    }
  }

  func appendLog(level: String, event: String, message: String) {
    queue.sync {
      guard let db = db else { return }
      var stmt: OpaquePointer?
      let sql = "INSERT INTO logs (timestamp_ms, level, event, message) VALUES (?, ?, ?, ?);"
      guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else { return }
      sqlite3_bind_int64(stmt, 1, Int64(Date().timeIntervalSince1970 * 1000))
      sqlite3_bind_text(stmt, 2, level, -1, transient)
      sqlite3_bind_text(stmt, 3, event, -1, transient)
      sqlite3_bind_text(stmt, 4, message, -1, transient)
      sqlite3_step(stmt)
      sqlite3_finalize(stmt)
      logInsertsSincePrune += 1
      if logInsertsSincePrune >= 50 {
        logInsertsSincePrune = 0
        exec("DELETE FROM logs WHERE id NOT IN (SELECT id FROM logs ORDER BY id DESC LIMIT \(maxLogRows));")
      }
    }
  }

  func getLogs(limit: Int) -> [[String: Any]] {
    return queue.sync {
      guard let db = db else { return [] }
      var out: [[String: Any]] = []
      var stmt: OpaquePointer?
      let sql = "SELECT id, timestamp_ms, level, event, message FROM logs ORDER BY id DESC LIMIT ?;"
      guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else { return [] }
      defer { sqlite3_finalize(stmt) }
      sqlite3_bind_int(stmt, 1, Int32(max(1, limit)))
      while sqlite3_step(stmt) == SQLITE_ROW {
        let level = sqlite3_column_text(stmt, 2).map { String(cString: $0) } ?? "INFO"
        let event = sqlite3_column_text(stmt, 3).map { String(cString: $0) } ?? ""
        let message = sqlite3_column_text(stmt, 4).map { String(cString: $0) } ?? ""
        out.append([
          "id": sqlite3_column_int64(stmt, 0),
          "timestampMs": sqlite3_column_int64(stmt, 1),
          "level": level,
          "event": event,
          "message": message,
        ])
      }
      return out
    }
  }

  func clearLogs() {
    queue.sync { exec("DELETE FROM logs;") }
  }

  private func readPoint(_ stmt: OpaquePointer?) -> GeoPointRecord? {
    guard let stmt = stmt else { return nil }
    let sessionId = sqlite3_column_text(stmt, 1).map { String(cString: $0) } ?? ""
    let deviceId = sqlite3_column_text(stmt, 2).map { String(cString: $0) } ?? ""
    let provider = sqlite3_column_text(stmt, 14).map { String(cString: $0) } ?? ""
    return GeoPointRecord(
      id: sqlite3_column_int64(stmt, 0),
      sessionId: sessionId,
      deviceId: deviceId,
      latitude: sqlite3_column_double(stmt, 3),
      longitude: sqlite3_column_double(stmt, 4),
      accuracy: sqlite3_column_double(stmt, 5),
      altitude: sqlite3_column_double(stmt, 6),
      speed: sqlite3_column_double(stmt, 7),
      heading: sqlite3_column_double(stmt, 8),
      isMoving: sqlite3_column_int(stmt, 9) == 1,
      isMock: sqlite3_column_int(stmt, 10) == 1,
      distanceFromPrevM: sqlite3_column_double(stmt, 11),
      recordedAtMs: sqlite3_column_int64(stmt, 12),
      synced: sqlite3_column_int(stmt, 13) == 1,
      provider: provider
    )
  }
}
