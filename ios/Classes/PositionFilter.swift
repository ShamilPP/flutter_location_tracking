import Foundation

/// Pure Swift GPS filtering, fix-age/clock guards, speed-consistency checks,
/// 1-fix boomerang spike confirmation, adaptive elasticity, and backoff math.
enum PositionFilter {
  private static let earthRadiusM = 6_371_000.0
  static let defaultMaxFixAgeS = 15
  static let zeroDeltaMaxJumpM = 30.0
  static let maxPreSessionSkewMs: Int64 = 2_000

  struct Params {
    var movingIntervalS: Int = 20
    var movingDistanceM: Double = 35.0
    var angleChangeDeg: Double = 30.0
    var stationaryIntervalS: Int = 180
    var normalMaxAccuracyM: Double = 35.0
    var fallbackMaxAccuracyM: Double = 55.0
    var extendedFallbackMaxAccuracyM: Double = 75.0
    var maxSpeedMps: Double = 36.0
    var minMoveSpeedMps: Double = 1.0
    var minMoveDistanceM: Double = 12.0
    var elasticityMultiplier: Double = 1.0
    var disableElasticity: Bool = false
    var maxFixAgeS: Int = defaultMaxFixAgeS

    static func fromDictionary(_ dict: [String: Any]?) -> Params {
      var p = Params()
      guard let d = dict else { return p }
      if let v = d["movingIntervalS"] as? NSNumber { p.movingIntervalS = max(1, v.intValue) }
      if let v = d["movingDistanceM"] as? NSNumber { p.movingDistanceM = max(0, v.doubleValue) }
      if let v = d["angleChangeDeg"] as? NSNumber { p.angleChangeDeg = max(0, v.doubleValue) }
      if let v = d["stationaryIntervalS"] as? NSNumber { p.stationaryIntervalS = max(1, v.intValue) }
      if let v = d["normalMaxAccuracyM"] as? NSNumber { p.normalMaxAccuracyM = max(1, v.doubleValue) }
      if let v = d["fallbackMaxAccuracyM"] as? NSNumber { p.fallbackMaxAccuracyM = max(p.normalMaxAccuracyM, v.doubleValue) }
      if let v = d["extendedFallbackMaxAccuracyM"] as? NSNumber { p.extendedFallbackMaxAccuracyM = max(p.fallbackMaxAccuracyM, v.doubleValue) }
      if let v = d["maxSpeedMps"] as? NSNumber { p.maxSpeedMps = max(1, v.doubleValue) }
      if let v = d["minMoveSpeedMps"] as? NSNumber { p.minMoveSpeedMps = max(0, v.doubleValue) }
      if let v = d["minMoveDistanceM"] as? NSNumber { p.minMoveDistanceM = max(0, v.doubleValue) }
      if let v = d["elasticityMultiplier"] as? NSNumber { p.elasticityMultiplier = min(max(v.doubleValue, 0.5), 10.0) }
      if let v = d["disableElasticity"] as? Bool { p.disableElasticity = v }
      if let v = d["maxFixAgeS"] as? NSNumber { p.maxFixAgeS = max(3, v.intValue) }
      return p
    }
  }

  struct FixSample {
    let latitude: Double
    let longitude: Double
    let accuracy: Double
    let altitude: Double
    let speed: Double
    let heading: Double
    let timestampMs: Int64
    let isMock: Bool
    let provider: String
  }

  struct SpikeDecision {
    let emitFirst: FixSample?
    let emitSecond: FixSample?
    let holdCurrent: Bool
    let droppedPending: Bool
  }

  final class SpikeGuard {
    private var pending: FixSample?

    func reset() {
      pending = nil
    }

    func process(
      params: Params,
      hasAnchor: Bool,
      anchorLat: Double,
      anchorLng: Double,
      anchorTsMs: Int64,
      candidate: FixSample
    ) -> SpikeDecision {
      guard hasAnchor else {
        pending = nil
        return SpikeDecision(emitFirst: candidate, emitSecond: nil, holdCurrent: false, droppedPending: false)
      }

      guard let p = pending else {
        if PositionFilter.isSuspiciousJump(prevLat: anchorLat, prevLng: anchorLng, prevTsMs: anchorTsMs, candidate: candidate) {
          pending = candidate
          return SpikeDecision(emitFirst: nil, emitSecond: nil, holdCurrent: true, droppedPending: false)
        }
        return SpikeDecision(emitFirst: candidate, emitSecond: nil, holdCurrent: false, droppedPending: false)
      }

      let distAP = PositionFilter.distanceMeters(anchorLat, anchorLng, p.latitude, p.longitude)
      let distAB = PositionFilter.distanceMeters(anchorLat, anchorLng, candidate.latitude, candidate.longitude)
      let distPB = PositionFilter.distanceMeters(p.latitude, p.longitude, candidate.latitude, candidate.longitude)
      let dtPB = max(0.0, Double(candidate.timestampMs - p.timestampMs) / 1000.0)
      let speedPB = dtPB > 0 ? (distPB / dtPB) : (distPB > zeroDeltaMaxJumpM ? .infinity : 0.0)

      let returnThreshold = max(35.0, distAP * 0.45)
      if distAB <= returnThreshold {
        pending = nil
        return SpikeDecision(emitFirst: candidate, emitSecond: nil, holdCurrent: false, droppedPending: true)
      }

      let realisticPB = speedPB <= params.maxSpeedMps
      let consistentWithP = distPB <= max(60.0, distAP * 0.9) || distAB >= distAP * 0.7
      if realisticPB && consistentWithP && !PositionFilter.isSuspiciousJump(prevLat: p.latitude, prevLng: p.longitude, prevTsMs: p.timestampMs, candidate: candidate) {
        pending = nil
        return SpikeDecision(emitFirst: p, emitSecond: candidate, holdCurrent: false, droppedPending: false)
      }

      pending = candidate
      return SpikeDecision(emitFirst: nil, emitSecond: nil, holdCurrent: true, droppedPending: true)
    }
  }

  static func isSuspiciousJump(prevLat: Double, prevLng: Double, prevTsMs: Int64, candidate: FixSample) -> Bool {
    let dist = distanceMeters(prevLat, prevLng, candidate.latitude, candidate.longitude)
    if dist < 40.0 { return false }
    let dtS = max(0.0, Double(candidate.timestampMs - prevTsMs) / 1000.0)
    if dtS <= 0.0 { return true }
    let impliedSpeed = dist / dtS
    let chipSpeed = candidate.speed.isFinite && candidate.speed >= 0 ? candidate.speed : 0.0
    if impliedSpeed > max(chipSpeed * 2.5, 10.0) { return true }
    if dist >= 75.0 && chipSpeed < 1.0 { return true }
    if candidate.accuracy > 25.0 && dist >= 55.0 { return true }
    return false
  }

  struct Evaluation {
    let accepted: Bool
    let rejectReason: String?
    let distanceFromPrevM: Double
    let speedMps: Double
    let headingDeg: Double
    let isMoving: Bool
    let deltaSeconds: Int
  }

  static func distanceMeters(_ lat1: Double, _ lng1: Double, _ lat2: Double, _ lng2: Double) -> Double {
    let dLat = (lat2 - lat1) * .pi / 180.0
    let dLng = (lng2 - lng1) * .pi / 180.0
    let a = sin(dLat / 2.0) * sin(dLat / 2.0)
      + cos(lat1 * .pi / 180.0) * cos(lat2 * .pi / 180.0)
      * sin(dLng / 2.0) * sin(dLng / 2.0)
    return earthRadiusM * (2.0 * atan2(sqrt(a), sqrt(1.0 - a)))
  }

  static func angleDeltaDegrees(_ h1: Double, _ h2: Double) -> Double {
    guard h1.isFinite && h2.isFinite else { return 0.0 }
    let diff = abs(h1 - h2).truncatingRemainder(dividingBy: 360.0)
    return diff > 180.0 ? 360.0 - diff : diff
  }

  static func clampTimestampMs(rawTimeMs: Int64, nowWallMs: Int64) -> Int64 {
    if rawTimeMs <= 0 { return nowWallMs }
    if rawTimeMs < nowWallMs - (10 * 60 * 1000) { return nowWallMs }
    if rawTimeMs > nowWallMs + 5_000 { return nowWallMs }
    return rawTimeMs
  }

  static func computeEffectiveDistanceM(_ params: Params, speedMps: Double) -> Double {
    if params.disableElasticity || params.movingDistanceM <= 0 {
      return params.movingDistanceM
    }
    let safeSpeed = speedMps.isFinite && speedMps > 0 ? speedMps : 0.0
    if safeSpeed <= 5.0 { return params.movingDistanceM }
    let steps = floor(safeSpeed / 5.0)
    let scaled = params.movingDistanceM * (1.0 + steps * 0.5 * params.elasticityMultiplier)
    return min(scaled, params.movingDistanceM * 10.0)
  }

  static func computeBackoffS(attempt: Int, initialS: Int, maxS: Int) -> Int {
    let clamped = min(max(attempt, 0), 16)
    let shifted = Double(initialS) * pow(2.0, Double(clamped))
    return min(maxS, max(initialS, Int(shifted)))
  }

  static func evaluate(
    params: Params,
    hasLastPoint: Bool,
    lastLat: Double,
    lastLng: Double,
    lastHeading: Double,
    lastTimestampMs: Int64,
    latitude: Double,
    longitude: Double,
    accuracy: Double,
    speed: Double,
    heading: Double,
    timestampMs: Int64,
    staleSeconds: Int,
    currentlyStationary: Bool,
    fixAgeMs: Int64 = -1,
    sessionStartMs: Int64 = 0
  ) -> Evaluation {
    guard latitude.isFinite && longitude.isFinite && latitude >= -90 && latitude <= 90 && longitude >= -180 && longitude <= 180 else {
      return Evaluation(accepted: false, rejectReason: "invalid_coords", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }
    guard accuracy.isFinite && accuracy >= 0 else {
      return Evaluation(accepted: false, rejectReason: "invalid_accuracy", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }
    if fixAgeMs >= 0 && fixAgeMs > Int64(params.maxFixAgeS * 1000) {
      return Evaluation(accepted: false, rejectReason: "stale_fix", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }
    if sessionStartMs > 0 && timestampMs < sessionStartMs - maxPreSessionSkewMs {
      return Evaluation(accepted: false, rejectReason: "pre_session_fix", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }

    let safeSpeed = speed.isFinite && speed >= 0 ? speed : 0.0
    let safeHeading = heading.isFinite && heading >= 0 ? heading : 0.0

    if !hasLastPoint {
      let firstMaxAcc = staleSeconds >= 30 ? params.fallbackMaxAccuracyM : params.normalMaxAccuracyM
      if accuracy > firstMaxAcc {
        return Evaluation(accepted: false, rejectReason: "low_accuracy", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
      }
      return Evaluation(
        accepted: true,
        rejectReason: nil,
        distanceFromPrevM: 0,
        speedMps: safeSpeed,
        headingDeg: safeHeading,
        isMoving: safeSpeed >= params.minMoveSpeedMps,
        deltaSeconds: 0
      )
    }

    let maxAcc = staleSeconds >= 60
      ? params.extendedFallbackMaxAccuracyM
      : (staleSeconds >= 30 ? params.fallbackMaxAccuracyM : params.normalMaxAccuracyM)
    if accuracy > maxAcc {
      return Evaluation(accepted: false, rejectReason: "low_accuracy", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }

    if timestampMs < lastTimestampMs {
      return Evaluation(accepted: false, rejectReason: "out_of_order", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }

    let rawDeltaMs = timestampMs - lastTimestampMs
    let exactDeltaS = Double(rawDeltaMs) / 1000.0
    let deltaS = min(3600, Int(rawDeltaMs / 1000))
    let rawDist = distanceMeters(lastLat, lastLng, latitude, longitude)

    if exactDeltaS < 1.0 && rawDist > zeroDeltaMaxJumpM {
      return Evaluation(accepted: false, rejectReason: "zero_delta_jump", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }

    let impliedSpeed = exactDeltaS >= 1.0 ? (rawDist / exactDeltaS) : 0.0
    if exactDeltaS >= 1.0 && impliedSpeed > params.maxSpeedMps {
      return Evaluation(accepted: false, rejectReason: "teleport_spike", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }
    if exactDeltaS >= 1.0 && impliedSpeed > 12.0 && safeSpeed < 2.0 {
      return Evaluation(accepted: false, rejectReason: "speed_mismatch", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }
    if exactDeltaS >= 1.0 && exactDeltaS <= 30.0 && rawDist >= 60.0 && impliedSpeed > max(safeSpeed * 3.5, 12.0) {
      return Evaluation(accepted: false, rejectReason: "speed_ratio_spike", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }
    if rawDist > 35.0 && safeSpeed < 0.2 && accuracy > 12.0 && (exactDeltaS < 1.0 || impliedSpeed > 3.0) {
      return Evaluation(accepted: false, rejectReason: "static_drift", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }

    let angleDelta = angleDeltaDegrees(lastHeading, safeHeading)
    let noiseFloorM = max(params.minMoveDistanceM, min(accuracy * 0.75, 20.0))
    let isMoving = rawDist >= noiseFloorM || safeSpeed >= params.minMoveSpeedMps
    let effectiveDist = computeEffectiveDistanceM(params, speedMps: safeSpeed)

    if currentlyStationary && !isMoving {
      if deltaS < params.stationaryIntervalS {
        return Evaluation(accepted: false, rejectReason: "stationary_throttled", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
      }
    } else if isMoving {
      let timeDue = deltaS >= params.movingIntervalS
      let distDue = effectiveDist > 0 && rawDist >= effectiveDist
      let angleDue = params.angleChangeDeg > 0 && safeSpeed >= params.minMoveSpeedMps && angleDelta >= params.angleChangeDeg
      if !timeDue && !distDue && !angleDue {
        return Evaluation(accepted: false, rejectReason: "moving_throttled", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
      }
    } else if deltaS < params.movingIntervalS {
      return Evaluation(accepted: false, rejectReason: "interval_throttled", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }

    return Evaluation(
      accepted: true,
      rejectReason: nil,
      distanceFromPrevM: isMoving ? rawDist : 0.0,
      speedMps: safeSpeed,
      headingDeg: safeHeading,
      isMoving: isMoving,
      deltaSeconds: deltaS
    )
  }
}
