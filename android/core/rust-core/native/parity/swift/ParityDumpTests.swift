//
//  ParityDumpTests.swift
//
//  Dumps what the Swift implementation computes for every Rust parity fixture,
//  as JSON, so that `core/tests/parity_golden.rs` can compare the Rust core
//  against the original rather than against its own idea of it.
//
//  NOT COMPILED OR RUN where this was written (the Rust core was developed on
//  Windows, where there is no Swift toolchain). Run it on a Mac:
//
//      cp android/core/rust-core/native/parity/swift/ParityDumpTests.swift \
//         OpenHikesTests/Hikes/ParityDumpTests.swift
//      TEST_RUNNER_OPENHIKES_FIXTURES=$PWD/android/core/rust-core/native/fixtures \
//      TEST_RUNNER_OPENHIKES_PARITY_OUT=$PWD/android/core/rust-core/native/parity/golden/swift.json \
//      xcodebuild test -project OpenHikes.xcodeproj -scheme OpenHikes \
//        -destination "platform=iOS Simulator,id=$udid" -derivedDataPath DerivedData \
//        -only-testing:'OpenHikesTests/ParityDumpTests/dump()'
//
//  xcodebuild passes only variables prefixed `TEST_RUNNER_` to the test process
//  (and strips the prefix), so the test sees OPENHIKES_FIXTURES and
//  OPENHIKES_PARITY_OUT. The simulator shares the host file system, so the paths
//  are valid inside it. Then `cargo test -p openhikes-core --test parity_golden`
//  compares. `.github/workflows/swift-parity.yml` does all of this on a Mac runner.
//
//  If a property name below has drifted, the compiler says so; every other
//  line is a plain read of a value the app already computes.
//

import CoreLocation
import Foundation
@testable import OpenHikes
import OpenHikesData
import OpenHikesShared
import Testing

@Suite("Rust parity dump")
struct ParityDumpTests {
    private static let folders = ["real", "synthetic"]
    private static let tolerancesMeters: [Double] = [5, 25, 100]

    @Test("dump")
    func dump() throws {
        let environment = ProcessInfo.processInfo.environment
        let fixtures = try #require(environment["OPENHIKES_FIXTURES"], "set OPENHIKES_FIXTURES")
        let output = try #require(environment["OPENHIKES_PARITY_OUT"], "set OPENHIKES_PARITY_OUT")
        let root = URL(fileURLWithPath: fixtures)

        var all: [String: Any] = [:]
        for folder in Self.folders {
            let directory = root.appendingPathComponent(folder)
            let names = try FileManager.default.contentsOfDirectory(atPath: directory.path)
                .filter { $0.hasSuffix(".gpx") }
                .sorted()
            for name in names {
                let url = directory.appendingPathComponent(name)
                guard let contents = try? GPXImport.loadAll(from: url) else {
                    all["\(folder)/\(name)"] = ["refused": true]
                    continue
                }
                all["\(folder)/\(name)"] = ["tracks": contents.tracks.map(Self.summary)]
            }
        }
        let scenarios: [String: Any] = [
            "distance_cases": Self.distanceCases.map { RouteGeometry.distanceMeters(from: $0.0, to: $0.1) },
            "matching": Self.matchingScenario(),
        ]
        let document: [String: Any] = ["producer": "swift", "fixtures": all, "scenarios": scenarios]
        let data = try JSONSerialization.data(
            withJSONObject: document,
            options: [.prettyPrinted, .sortedKeys]
        )
        try data.write(to: URL(fileURLWithPath: output))
    }

    private static func summary(of track: GPXImport.Track) -> [String: Any] {
        let statistics = HikeRouteStatistics(distanceMeters: track.distanceMeters, route: track.route)
        var entry: [String: Any] = [
            "points": track.route.count,
            "distance_meters": track.distanceMeters,
        ]
        func put(_ key: String, _ value: Double?) { if let value { entry[key] = value } }
        if let name = track.name { entry["name"] = name }
        put("start", track.startTime?.timeIntervalSince1970)
        put("duration", statistics.duration)
        put("moving_duration", statistics.movingDuration)
        put("low", statistics.elevation.lowMeters)
        put("high", statistics.elevation.highMeters)
        put("gain", statistics.elevation.gainMeters)
        put("loss", statistics.elevation.lossMeters)
        put("average_mps", statistics.averageMetersPerSecond)
        put("moving_average_mps", statistics.movingAverageMetersPerSecond)
        put("max_mps", statistics.maxMetersPerSecond)

        // The first twenty haversine legs, to see libm-level differences directly.
        let coordinates = track.route.map { CLLocationCoordinate2D(latitude: $0.latitude, longitude: $0.longitude) }
        entry["leg_distances_first_20"] = zip(coordinates, coordinates.dropFirst()).prefix(20).map {
            RouteGeometry.distanceMeters(from: $0, to: $1)
        }

        var kept: [String: Int] = [:]
        for tolerance in tolerancesMeters {
            kept[String(Int(tolerance))] = CommunityRouteOutline
                .simplify(coordinates, toleranceMeters: tolerance).count
        }
        entry["rdp_kept"] = kept
        entry["decimated_180"] = decimatedIndices(count: coordinates.count, maxPoints: 180)

        // Route profile: the same figures `parity_golden.rs` reads back from `RouteProfile` in Rust.
        let profile = RouteProfile(route: track.route)
        var profileEntry: [String: Any] = [
            "total_distance_meters": profile.totalDistanceMeters,
            "sample_count": profile.samples.count,
        ]
        if let middle = profile.coordinate(atDistance: profile.totalDistanceMeters / 2) {
            profileEntry["middle"] = [middle.latitude, middle.longitude]
        }
        if let last = coordinates.last, let nearest = profile.nearestPoint(to: last) {
            profileEntry["nearest_to_last"] = [nearest.distanceAlongRoute, nearest.offRouteMeters]
        }
        entry["profile"] = profileEntry
        return entry
    }

    // MARK: - Scenarios (same inputs as `scenario_*` in core/tests/parity_golden.rs)

    /// Pairs of (from, to), chosen for the edge cases of haversine: the equator, an
    /// antimeridian crossing, the poles, a zero-length leg, an ordinary hike leg.
    private static let distanceCases: [(CLLocationCoordinate2D, CLLocationCoordinate2D)] = [
        (.init(latitude: 0, longitude: 0), .init(latitude: 0, longitude: 1)),
        (.init(latitude: 47.6, longitude: 12.8), .init(latitude: 47.7, longitude: 12.95)),
        (.init(latitude: 0, longitude: 179.9), .init(latitude: 0, longitude: -179.9)),
        (.init(latitude: 89.9, longitude: 0), .init(latitude: 89.9, longitude: 180)),
        (.init(latitude: 47.6, longitude: 12.8), .init(latitude: 47.6, longitude: 12.8)),
    ]

    /// One straight way of two segments (nodes 1, 2, 3) walked east by eight fixes 5 s apart, a few metres north.
    /// Adjust `TrailGraph(points:ways:)` / `FixtureWay` if the test-support signatures have drifted.
    private static func matchingScenario() -> [String: Any] {
        let graph = TrailGraph(
            points: [1: (47.63, 12.860), 2: (47.63, 12.862), 3: (47.63, 12.864)],
            ways: [FixtureWay(id: 10, through: [1, 2, 3], name: "Straight Trail")]
        )
        let points = (0..<8).map { index in
            RecordingPoint(
                latitude: 47.63003,
                longitude: 12.8601 + 0.00009 * Double(index),
                timestamp: Date(timeIntervalSince1970: 1.7e9 + 5 * Double(index)),
                horizontalAccuracy: 5
            )
        }
        let result = TrailMatcher.match(points: points, graph: graph)
        return [
            "matched_trail_name": result.matchedTrailName ?? NSNull(),
            "leg_count": result.legs.count,
            "points": result.points.map { [$0.latitude, $0.longitude, $0.timestamp.timeIntervalSince1970] },
        ]
    }
}
