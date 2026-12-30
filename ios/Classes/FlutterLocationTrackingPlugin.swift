import CoreLocation
import Flutter
import UIKit

/// Native iOS background location engine with CoreLocation, Significant Location
/// Change, stationary CLCircularRegion exit wake, SQLite3 WAL offline queue,
/// motion-aware filtering, and batched HTTP sync with exponential backoff.
public class FlutterLocationTrackingPlugin: NSObject, FlutterPlugin, FlutterStreamHandler, CLLocationManagerDelegate {
  private static let methodChannelName = "flutter_location_tracking/methods"
  private static let eventChannelName = "flutter_location_tracking/events"
  private static let trackingKey = "flt_is_tracking"
  private static let configKey = "flt_config_json"
  private static let sessionStartedKey = "flt_session_started_ms"
  private static let stationaryRegionId = "flt_stationary_region"
  private static let maxBatchesPerRun = 10

  private var eventSink: FlutterEventSink?
  private let locationManager = CLLocationManager()
  private let db = PointDatabase.shared
  private let syncQueue = DispatchQueue(label: "com.flutterlocationtracking.sync")

  private var configDict: [String: Any] = [:]
  private var filterParams = PositionFilter.Params()
  private var motionMachine = MotionStateMachine(stationaryRadiusM: 45, stopTimeoutMs: 180_000, minMoveSpeedMps: 1.0)
  private let spikeGuard = PositionFilter.SpikeGuard()
  private var sessionStartedAtMs: Int64 = 0
  private var lastAcceptedAtMs: Int64 = 0
  private var lastSyncMs: Int64 = 0
  private var syncInFlight = false
  private var syncPending = false
  private var syncFailures = 0
  private var nextSyncAllowedMs: Int64 = 0
  private var heartbeatTimer: Timer?

  public static func register(with registrar: FlutterPluginRegistrar) {
    let instance = FlutterLocationTrackingPlugin()
    let methodChannel = FlutterMethodChannel(name: methodChannelName, binaryMessenger: registrar.messenger())
    let eventChannel = FlutterEventChannel(name: eventChannelName, binaryMessenger: registrar.messenger())
    registrar.addMethodCallDelegate(instance, channel: methodChannel)
    eventChannel.setStreamHandler(instance)
  }

  public override init() {
    super.init()
    UIDevice.current.isBatteryMonitoringEnabled = true
    locationManager.delegate = self
    locationManager.desiredAccuracy = kCLLocationAccuracyBest
    locationManager.pausesLocationUpdatesAutomatically = false
    locationManager.allowsBackgroundLocationUpdates = true
    if let saved = loadSavedConfig() {
      applyConfig(saved)
    }
  }

  public func onListen(withArguments arguments: Any?, eventSink events: @escaping FlutterEventSink) -> FlutterError? {
    self.eventSink = events
    return nil
  }

  public func onCancel(withArguments arguments: Any?) -> FlutterError? {
    self.eventSink = nil
    return nil
  }

  private func emit(_ payload: [String: Any]) {
    DispatchQueue.main.async { [weak self] in
      self?.eventSink?(payload)
    }
  }

  private func saveConfig(_ dict: [String: Any]) {
    guard let data = try? JSONSerialization.data(withJSONObject: dict) else { return }
    UserDefaults.standard.set(data, forKey: Self.configKey)
  }

  private func loadSavedConfig() -> [String: Any]? {
    guard let data = UserDefaults.standard.data(forKey: Self.configKey),
          let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
      return nil
    }
    return obj
  }

  private func applyConfig(_ dict: [String: Any]) {
    configDict = dict
    let f = dict["filter"] as? [String: Any]
    filterParams = PositionFilter.Params.fromDictionary(f)
    let radius = (f?["stationaryRadiusM"] as? NSNumber)?.doubleValue ?? 45.0
    let timeoutS = (f?["stopTimeoutS"] as? NSNumber)?.int64Value ?? 180
    motionMachine = MotionStateMachine(
      stationaryRadiusM: radius,
      stopTimeoutMs: timeoutS * 1000,
      minMoveSpeedMps: filterParams.minMoveSpeedMps
    )
    sessionStartedAtMs = Int64(UserDefaults.standard.double(forKey: Self.sessionStartedKey))
  }

  private var sessionId: String { (configDict["sessionId"] as? String) ?? "" }
  private var deviceId: String { (configDict["deviceId"] as? String) ?? "" }
  private var syncConfig: [String: Any] { (configDict["sync"] as? [String: Any]) ?? [:] }
  private var maxQueueSize: Int { (configDict["maxQueueSize"] as? NSNumber)?.intValue ?? 50_000 }
  private var heartbeatIntervalS: TimeInterval { max(10, (configDict["heartbeatIntervalS"] as? NSNumber)?.doubleValue ?? 60) }

  private func startHeartbeatTimer() {
    heartbeatTimer?.invalidate()
    heartbeatTimer = Timer.scheduledTimer(withTimeInterval: heartbeatIntervalS, repeats: true) { [weak self] _ in
      guard let self = self, UserDefaults.standard.bool(forKey: Self.trackingKey) else { return }
      var hb = self.healthStatusMap()
      hb["type"] = "heartbeat"
      self.emit(hb)
      self.syncAsync(force: false)
    }
  }

  private func healthStatusMap() -> [String: Any] {
    let pct = UIDevice.current.batteryLevel >= 0 ? Int(UIDevice.current.batteryLevel * 100) : -1
    return [
      "isTracking": UserDefaults.standard.bool(forKey: Self.trackingKey),
      "isLocationEnabled": CLLocationManager.locationServicesEnabled(),
      "isPowerSaveMode": ProcessInfo.processInfo.isLowPowerModeEnabled,
      "isIgnoringBatteryOptimizations": true,
      "canScheduleExactAlarms": true,
      "batteryPercent": pct,
      "unsyncedCount": db.countUnsynced(),
      "manufacturer": "Apple",
      "model": UIDevice.current.model,
      "sdkInt": 0,
    ]
  }

  public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
    switch call.method {
    case "start":
      if let args = call.arguments as? [String: Any] {
        saveConfig(args)
        applyConfig(args)
      }
      let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
      UserDefaults.standard.set(true, forKey: Self.trackingKey)
      UserDefaults.standard.set(Double(nowMs), forKey: Self.sessionStartedKey)
      sessionStartedAtMs = nowMs
      lastAcceptedAtMs = nowMs
      spikeGuard.reset()
      motionMachine.reset()
      locationManager.desiredAccuracy = kCLLocationAccuracyBest
      locationManager.startUpdatingLocation()
      locationManager.startMonitoringSignificantLocationChanges()
      startHeartbeatTimer()
      db.appendLog(level: "INFO", event: "SERVICE_STARTED", message: "session=\(sessionId)")
      syncAsync(force: true)
      result(true)
    case "stop":
      let flush = ((call.arguments as? [String: Any])?["flushBeforeStop"] as? Bool) ?? true
      UserDefaults.standard.set(false, forKey: Self.trackingKey)
      UserDefaults.standard.removeObject(forKey: Self.sessionStartedKey)
      spikeGuard.reset()
      heartbeatTimer?.invalidate()
      heartbeatTimer = nil
      clearStationaryRegion()
      locationManager.stopUpdatingLocation()
      locationManager.stopMonitoringSignificantLocationChanges()
      db.appendLog(level: "INFO", event: "SERVICE_STOPPED", message: "clean stop")
      if flush { syncAsync(force: true) }
      result(true)
    case "isTracking":
      result(UserDefaults.standard.bool(forKey: Self.trackingKey))
    case "getHealthStatus":
      result(healthStatusMap())
    case "syncNow":
      syncAsync(force: true)
      result(true)
    case "updateSyncHeaders":
      if let args = call.arguments as? [String: Any] {
        var sync = syncConfig
        if let headers = args["headers"] as? [String: String] {
          sync["headers"] = headers
        }
        if let statusHeaders = args["statusWebhookHeaders"] as? [String: String] {
          sync["statusWebhookHeaders"] = statusHeaders
        }
        configDict["sync"] = sync
        saveConfig(configDict)
      }
      result(nil)
    case "getPoints":
      let args = call.arguments as? [String: Any]
      let sid = (args?["sessionId"] as? String) ?? ""
      let limit = (args?["limit"] as? NSNumber)?.intValue ?? 1000
      let offset = (args?["offset"] as? NSNumber)?.intValue ?? 0
      result(db.getPointsForSession(sid, limit: limit, offset: offset).map { $0.toDictionary() })
    case "getUnsyncedCount":
      result(db.countUnsynced())
    case "getLogs":
      let limit = ((call.arguments as? [String: Any])?["limit"] as? NSNumber)?.intValue ?? 200
      result(db.getLogs(limit: limit))
    case "clearLogs":
      db.clearLogs()
      result(nil)
    case "openAppDetailsSettings",
         "openBatteryOptimizationSettings",
         "openRequestIgnoreBatteryOptimizations",
         "openPowerSaverSettings",
         "openExactAlarmSettings",
         "openOemAutoStartSettings":
      if let url = URL(string: UIApplication.openSettingsURLString) {
        UIApplication.shared.open(url)
      }
      result(false)
    default:
      result(FlutterMethodNotImplemented)
    }
  }

  private func setStationaryRegion(center: CLLocationCoordinate2D) {
    clearStationaryRegion()
    let radius = max(100.0, (configDict["filter"] as? [String: Any]).flatMap { ($0["stationaryRadiusM"] as? NSNumber)?.doubleValue } ?? 100.0)
    let region = CLCircularRegion(center: center, radius: min(radius, locationManager.maximumRegionMonitoringDistance), identifier: Self.stationaryRegionId)
    region.notifyOnExit = true
    region.notifyOnEntry = false
    locationManager.startMonitoring(for: region)
  }

  private func clearStationaryRegion() {
    for region in locationManager.monitoredRegions where region.identifier == Self.stationaryRegionId {
      locationManager.stopMonitoring(for: region)
    }
  }

  public func locationManager(_ manager: CLLocationManager, didExitRegion region: CLRegion) {
    guard region.identifier == Self.stationaryRegionId, UserDefaults.standard.bool(forKey: Self.trackingKey) else { return }
    db.appendLog(level: "INFO", event: "STATIONARY_EXIT", message: "Waking high-accuracy GPS")
    motionMachine.reset()
    spikeGuard.reset()
    locationManager.desiredAccuracy = kCLLocationAccuracyBest
    locationManager.startUpdatingLocation()
    emit(["type": "motion", "state": "moving"])
  }

  public func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
    guard UserDefaults.standard.bool(forKey: Self.trackingKey), !locations.isEmpty else { return }
    let sorted = locations.sorted { $0.timestamp < $1.timestamp }
    for loc in sorted {
      processLocation(loc)
    }
  }

  private func processLocation(_ loc: CLLocation) {
    // CoreLocation marks invalid coordinates with negative horizontalAccuracy.
    guard loc.horizontalAccuracy >= 0 else {
      db.appendLog(level: "INFO", event: "FIX_REJECTED", message: "invalid_accuracy")
      return
    }
    let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
    let rawTsMs = Int64(loc.timestamp.timeIntervalSince1970 * 1000)
    let fixAgeMs = max(0, nowMs - rawTsMs)
    let tsMs = PositionFilter.clampTimestampMs(rawTimeMs: rawTsMs, nowWallMs: nowMs)
    let speed = max(0, loc.speed)
    let heading = max(0, loc.course)

    let last = db.getLastPoint(sessionId: sessionId)
    let staleS = lastAcceptedAtMs > 0 ? max(0, Int((nowMs - lastAcceptedAtMs) / 1000)) : 0
    let eval = PositionFilter.evaluate(
      params: filterParams,
      hasLastPoint: last != nil,
      lastLat: last?.latitude ?? 0,
      lastLng: last?.longitude ?? 0,
      lastHeading: last?.heading ?? 0,
      lastTimestampMs: last?.recordedAtMs ?? 0,
      latitude: loc.coordinate.latitude,
      longitude: loc.coordinate.longitude,
      accuracy: loc.horizontalAccuracy,
      speed: speed,
      heading: heading,
      timestampMs: tsMs,
      staleSeconds: staleS,
      currentlyStationary: motionMachine.isStationary,
      fixAgeMs: fixAgeMs,
      sessionStartMs: sessionStartedAtMs
    )
    guard eval.accepted else { return }

    let candidate = PositionFilter.FixSample(
      latitude: loc.coordinate.latitude,
      longitude: loc.coordinate.longitude,
      accuracy: loc.horizontalAccuracy,
      altitude: loc.altitude,
      speed: eval.speedMps,
      heading: eval.headingDeg,
      timestampMs: tsMs,
      isMock: false,
      provider: "corelocation"
    )
    let decision = spikeGuard.process(
      params: filterParams,
      hasAnchor: last != nil,
      anchorLat: last?.latitude ?? 0,
      anchorLng: last?.longitude ?? 0,
      anchorTsMs: last?.recordedAtMs ?? 0,
      candidate: candidate
    )
    if decision.droppedPending {
      db.appendLog(level: "INFO", event: "SPIKE_DROPPED", message: "boomerang/outlier dropped")
    }
    if decision.holdCurrent { return }
    if let first = decision.emitFirst {
      commitSample(first, nowMs: nowMs)
    }
    if let second = decision.emitSecond {
      commitSample(second, nowMs: nowMs)
    }
  }

  private func commitSample(_ sample: PositionFilter.FixSample, nowMs: Int64) {
    let last = db.getLastPoint(sessionId: sessionId)
    if let l = last, sample.timestampMs < l.recordedAtMs { return }
    let rawDist = last.map { PositionFilter.distanceMeters($0.latitude, $0.longitude, sample.latitude, sample.longitude) } ?? 0.0
    let noiseFloorM = max(filterParams.minMoveDistanceM, min(sample.accuracy * 0.75, 20.0))
    let isMoving = last == nil
      ? sample.speed >= filterParams.minMoveSpeedMps
      : (rawDist >= noiseFloorM || sample.speed >= filterParams.minMoveSpeedMps)
    let acceptedDist = isMoving ? rawDist : 0.0

    guard let saved = db.insertPoint(
      sessionId: sessionId,
      deviceId: deviceId,
      latitude: sample.latitude,
      longitude: sample.longitude,
      accuracy: sample.accuracy,
      altitude: sample.altitude,
      speed: sample.speed,
      heading: sample.heading,
      isMoving: isMoving,
      isMock: sample.isMock,
      distanceFromPrevM: acceptedDist,
      recordedAtMs: sample.timestampMs,
      provider: sample.provider,
      maxQueueSize: maxQueueSize
    ) else { return }

    // Update motion state ONLY after validation so spikes never poison the stationary anchor.
    let (motionState, changed) = motionMachine.update(
      lat: sample.latitude,
      lng: sample.longitude,
      speedMps: sample.speed,
      timestampMs: sample.timestampMs
    )
    if changed {
      emit(["type": "motion", "state": motionState.rawValue])
      db.appendLog(level: "INFO", event: "MOTION_CHANGE", message: motionState.rawValue)
      if motionState == .stationary {
        setStationaryRegion(center: CLLocationCoordinate2D(latitude: sample.latitude, longitude: sample.longitude))
        locationManager.desiredAccuracy = kCLLocationAccuracyHundredMeters
      } else {
        clearStationaryRegion()
        locationManager.desiredAccuracy = kCLLocationAccuracyBest
      }
    }

    lastAcceptedAtMs = nowMs
    var payload = saved.toDictionary()
    payload["type"] = "location"
    emit(payload)

    let threshold = (syncConfig["autoSyncThreshold"] as? NSNumber)?.intValue ?? 15
    let intervalS = (syncConfig["intervalS"] as? NSNumber)?.int64Value ?? 60
    let thresholdMet = threshold > 0 && db.countUnsynced() >= threshold
    if thresholdMet || (nowMs - lastSyncMs) >= intervalS * 1000 {
      lastSyncMs = nowMs
      syncAsync(force: thresholdMet)
    }
  }

  private func syncAsync(force: Bool) {
    syncQueue.async { [weak self] in
      guard let self = self else { return }
      if self.syncInFlight {
        self.syncPending = true
        return
      }
      let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
      if !force && nowMs < self.nextSyncAllowedMs { return }

      let urlStr = (self.syncConfig["url"] as? String) ?? ""
      let statusUrl = (self.syncConfig["statusWebhookUrl"] as? String) ?? ""
      if urlStr.isEmpty && statusUrl.isEmpty { return }

      self.syncInFlight = true
      let group = DispatchGroup()
      var allOk = true

      let mode = (self.syncConfig["payloadMode"] as? String) ?? "envelope"
      let batchSize = min(max((self.syncConfig["batchSize"] as? NSNumber)?.intValue ?? 150, 1), 500)
      let headers = (self.syncConfig["headers"] as? [String: String]) ?? [:]
      let fieldMap = (self.syncConfig["arrayFieldMap"] as? [String: String]) ?? [:]

      var lastPoint = self.db.getLastPoint(sessionId: self.sessionId)
      if !urlStr.isEmpty {
        var sentAny = false
        for _ in 0..<Self.maxBatchesPerRun {
          let batch = self.db.getUnsyncedPoints(limit: batchSize)
          if batch.isEmpty {
            if !sentAny && UserDefaults.standard.bool(forKey: Self.trackingKey) && mode.lowercased() == "envelope" {
              let hbBody: [String: Any] = [
                "device_id": self.deviceId,
                "session_id": self.sessionId,
                "is_tracking": true,
                "gps_enabled": CLLocationManager.locationServicesEnabled(),
                "power_save_on": ProcessInfo.processInfo.isLowPowerModeEnabled,
                "sent_at": GeoPointRecord.isoUtc(nowMs),
                "points": [],
              ]
              group.enter()
              self.postJson(urlStr: urlStr, body: hbBody, headers: headers, tag: "SYNC_HEARTBEAT") { ok in
                if !ok { allOk = false }
                group.leave()
              }
              group.wait()
            }
            break
          }
          let bodyObj: Any = mode.lowercased() == "array"
            ? batch.map { $0.toRestRowJson(fieldMap: fieldMap) }
            : [
                "device_id": self.deviceId,
                "session_id": self.sessionId,
                "is_tracking": UserDefaults.standard.bool(forKey: Self.trackingKey),
                "gps_enabled": CLLocationManager.locationServicesEnabled(),
                "power_save_on": ProcessInfo.processInfo.isLowPowerModeEnabled,
                "sent_at": GeoPointRecord.isoUtc(nowMs),
                "points": batch.map { $0.toEnvelopeJson() },
              ]
          var batchOk = false
          group.enter()
          self.postJson(urlStr: urlStr, body: bodyObj, headers: headers, tag: "SYNC_BATCH") { ok in
            batchOk = ok
            if ok {
              self.db.markPointsSynced(batch.map { $0.id })
              lastPoint = batch.last
            } else {
              allOk = false
            }
            group.leave()
          }
          group.wait()
          if !batchOk { break }
          sentAny = true
          if batch.count < batchSize { break }
        }
      }

      if !statusUrl.isEmpty {
        let isTrackingNow = UserDefaults.standard.bool(forKey: Self.trackingKey)
        let statusHeaders = (self.syncConfig["statusWebhookHeaders"] as? [String: String]) ?? [:]
        var body = (self.syncConfig["statusWebhookExtra"] as? [String: Any]) ?? [:]
        body["id"] = self.deviceId
        body["is_tracking"] = isTrackingNow
        body["gps_enabled"] = CLLocationManager.locationServicesEnabled()
        body["last_seen_at"] = GeoPointRecord.isoUtc(nowMs)
        if let lp = lastPoint {
          body["last_latitude"] = lp.latitude
          body["last_longitude"] = lp.longitude
          body["last_accuracy"] = lp.accuracy
          body["last_altitude"] = lp.altitude
          body["last_speed_mps"] = isTrackingNow ? lp.speed : 0.0
          body["last_heading"] = lp.heading
          body["last_is_moving"] = isTrackingNow && lp.isMoving
        } else if !isTrackingNow {
          body["last_is_moving"] = false
        }
        group.enter()
        self.postJson(urlStr: statusUrl, body: body, headers: statusHeaders, tag: "STATUS_WEBHOOK") { ok in
          if !ok { allOk = false }
          group.leave()
        }
        group.wait()
      }
      let intervalS = (self.syncConfig["intervalS"] as? NSNumber)?.int64Value ?? 60
      if allOk {
        self.syncFailures = 0
        self.nextSyncAllowedMs = Int64(Date().timeIntervalSince1970 * 1000) + intervalS * 1000
      } else {
        let initS = (self.syncConfig["initialBackoffS"] as? NSNumber)?.intValue ?? 10
        let maxS = (self.syncConfig["maxBackoffS"] as? NSNumber)?.intValue ?? 300
        let backoff = PositionFilter.computeBackoffS(attempt: self.syncFailures, initialS: initS, maxS: maxS)
        self.syncFailures = min(self.syncFailures + 1, 16)
        self.nextSyncAllowedMs = Int64(Date().timeIntervalSince1970 * 1000) + Int64(backoff) * 1000
      }
      self.syncInFlight = false
      if self.syncPending {
        self.syncPending = false
        self.syncAsync(force: false)
      }
    }
  }

  private func postJson(urlStr: String, body: Any, headers: [String: String], tag: String, completion: @escaping (Bool) -> Void) {
    guard let url = URL(string: urlStr),
          let data = try? JSONSerialization.data(withJSONObject: body) else {
      completion(false)
      return
    }
    var req = URLRequest(url: url)
    req.httpMethod = "POST"
    req.timeoutInterval = 10
    req.httpBody = data
    req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
    for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }

    URLSession.shared.dataTask(with: req) { [weak self] _, resp, err in
      if let err = err {
        self?.db.appendLog(level: "WARN", event: "\(tag)_FAIL", message: err.localizedDescription)
        completion(false)
        return
      }
      let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
      if (200..<300).contains(code) {
        completion(true)
      } else {
        if code == 401 {
          self?.emit(["type": "auth_expired", "statusCode": 401])
        }
        self?.db.appendLog(level: "WARN", event: "\(tag)_HTTP_\(code)", message: "Non-2xx response")
        completion(false)
      }
    }.resume()
  }
}
