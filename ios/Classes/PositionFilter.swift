import Foundation

/// Pure Swift GPS filtering, adaptive speed-based elasticity, and backoff math.
enum PositionFilter {
  private static let earthRadiusM = 6_371_000.0

  struct Params {
    var movingIntervalS: Int = 10
    var movingDistanceM: Double = 15.0
    var angleChangeDeg: Double = 25.0
    var stationaryIntervalS: Int = 60
    var normalMaxAccuracyM: Double = 45.0
    var fallbackMaxAccuracyM: Double = 100.0
    var extendedFallbackMaxAccuracyM: Double = 150.0
    var maxSpeedMps: Double = 50.0
    var minMoveSpeedMps: Double = 0.8
    var minMoveDistanceM: Double = 5.0
    var elasticityMultiplier: Double = 1.0
    var disableElasticity: Bool = false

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
      return p
    }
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
    currentlyStationary: Bool
  ) -> Evaluation {
    guard latitude.isFinite && longitude.isFinite && latitude >= -90 && latitude <= 90 && longitude >= -180 && longitude <= 180 else {
      return Evaluation(accepted: false, rejectReason: "invalid_coords", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }
    guard accuracy.isFinite && accuracy >= 0 else {
      return Evaluation(accepted: false, rejectReason: "invalid_accuracy", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }

    let safeSpeed = speed.isFinite && speed >= 0 ? speed : 0.0
    let safeHeading = heading.isFinite && heading >= 0 ? heading : 0.0

    if !hasLastPoint {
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

    let deltaS = min(3600, max(0, Int((timestampMs - lastTimestampMs) / 1000)))
    let rawDist = distanceMeters(lastLat, lastLng, latitude, longitude)
    if deltaS > 0 && (rawDist / Double(deltaS)) > params.maxSpeedMps {
      return Evaluation(accepted: false, rejectReason: "teleport_spike", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }
    if deltaS == 0 && rawDist > 200.0 {
      return Evaluation(accepted: false, rejectReason: "zero_delta_jump", distanceFromPrevM: 0, speedMps: 0, headingDeg: 0, isMoving: false, deltaSeconds: 0)
    }

    let angleDelta = angleDeltaDegrees(lastHeading, safeHeading)
    let isMoving = rawDist >= params.minMoveDistanceM || safeSpeed >= params.minMoveSpeedMps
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
