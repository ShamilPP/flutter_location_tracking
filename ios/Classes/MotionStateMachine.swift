import Foundation

/// Motion state machine matching Android's MOVING <-> STATIONARY transitions.
final class MotionStateMachine {
  enum State: String {
    case moving
    case stationary
  }

  private let stationaryRadiusM: Double
  private let stopTimeoutMs: Int64
  private let minMoveSpeedMps: Double

  private(set) var state: State = .moving
  private var hasAnchor = false
  private var anchorLat = 0.0
  private var anchorLng = 0.0
  private var anchorSinceMs: Int64 = 0

  init(stationaryRadiusM: Double, stopTimeoutMs: Int64, minMoveSpeedMps: Double) {
    self.stationaryRadiusM = max(5.0, stationaryRadiusM)
    self.stopTimeoutMs = max(10_000, stopTimeoutMs)
    self.minMoveSpeedMps = max(0.0, minMoveSpeedMps)
  }

  var isStationary: Bool { state == .stationary }

  func reset() {
    state = .moving
    hasAnchor = false
    anchorSinceMs = 0
  }

  /// Returns `(state, changed)`.
  func update(lat: Double, lng: Double, speedMps: Double, timestampMs: Int64) -> (State, Bool) {
    if !hasAnchor {
      hasAnchor = true
      anchorLat = lat
      anchorLng = lng
      anchorSinceMs = timestampMs
      return (state, false)
    }

    let dist = PositionFilter.distanceMeters(anchorLat, anchorLng, lat, lng)
    let outside = dist >= stationaryRadiusM
    let fastEnough = speedMps.isFinite && speedMps >= max(minMoveSpeedMps, 1.2)

    if outside || fastEnough {
      anchorLat = lat
      anchorLng = lng
      anchorSinceMs = timestampMs
      if state == .stationary {
        state = .moving
        return (state, true)
      }
      return (state, false)
    }

    if state == .moving && (timestampMs - anchorSinceMs) >= stopTimeoutMs {
      state = .stationary
      return (state, true)
    }

    return (state, false)
  }
}
