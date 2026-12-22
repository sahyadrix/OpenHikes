//
//  AppLaunchEnvironment.swift
//  OpenHikes
//
//  Facts about *how this process was launched* that app-scoped startup work
//  has to branch on. One definition, because two copies of the same guard
//  drift and only one of them gets fixed.
//

import CoreLocation
import Foundation

nonisolated enum AppLaunchEnvironment {
    /// Everything a `--ui-test-*` argument can say about a launch.
    ///
    /// The parsing below is compiled **only into `DEBUG` builds**. That was
    /// documented long before it was true: the flags were all inert without
    /// `--ui-testing`, and a Store-installed app cannot be handed launch
    /// arguments, so nothing was reachable — but "there is no way in" is a
    /// weaker statement than "the door is not built", and the two documents
    /// describing this made the stronger one. A release build now gets
    /// ``production`` and never looks at `ProcessInfo.arguments` at all.
    struct Configuration: Equatable, Sendable {
        let isUITesting: Bool
        let startsWithExpandedSheet: Bool
        let usesLiveLocation: Bool
        let importedGPXFixtureName: String?
        let trailGraphFixtureName: String?
        /// `nil` unless a launch asked for a stand-in public database — see
        /// ``AppLaunchEnvironment/communityScenarioName``.
        let communityScenarioName: String?
        /// `nil` unless a launch asked for a stand-in for the links' records
        /// — see ``AppLaunchEnvironment/hikeLinkScenarioName``.
        let hikeLinkScenarioName: String?
        /// `nil` unless a launch asked for a stand-in place search — see
        /// ``AppLaunchEnvironment/trailPointScenarioName``.
        let trailPointScenarioName: String?
        let seededPhotos: SeededPhotoRequest
        /// How many bare hikes a launch asked for — see
        /// ``AppLaunchEnvironment/seededLibraryHikeCount``.
        let seededLibraryHikeCount: Int
        /// Whether a launch asked for three trails side by side — see
        /// ``AppLaunchEnvironment/seedsNearbyTrails``.
        let seedsNearbyTrails: Bool
        /// `nil` unless a launch asked for a walk fixture — see
        /// ``AppLaunchEnvironment/seededWalkFixtureName``.
        let seededWalkFixtureName: String?
        /// `nil` unless a launch asked for a recording under way — see
        /// ``AppLaunchEnvironment/seededRecordingFixtureName``.
        let seededRecordingFixtureName: String?
        /// `nil` unless a launch asked for one route colour — see
        /// ``AppLaunchEnvironment/routeHue``.
        let routeHue: Double?
        /// `nil` unless a launch named where the map starts — see
        /// ``AppLaunchEnvironment/mapStart``.
        let mapStart: MapStart?
        let failsFirstSave: Bool
        let refusesTrailPhotoCopy: Bool
        let refusesPublicationReset: Bool
        let refusesHikeDeletion: Bool
        let refusesPhotoDeletion: Bool
        let losesImportSelection: Bool
        let stubsWeather: Bool
        let grantsPaidMaps: Bool
        /// Whether the trail maker may ask Apple and the tile server — see
        /// ``AppLaunchEnvironment/asksLiveMakerServices``.
        let asksLiveMakerServices: Bool
        /// `nil` when the real photo library should be read — see
        /// ``AppLaunchEnvironment/stubbedLibraryPhotoCount``.
        let stubbedLibraryPhotoCount: Int?
        /// Whether UI automation asked for the first-run tips — see
        /// ``AppLaunchEnvironment/showsTips``.
        let showsTips: Bool
        /// Whether a hike's first open finds the seeded Commons photographs —
        /// see ``AppLaunchEnvironment/seedsHikeCommonsPhotos``.
        let seedsHikeCommonsPhotos: Bool

        /// A coordinate, as plain numbers so the configuration stays
        /// `Equatable`, which `CLLocationCoordinate2D` is not.
        struct MapStart: Equatable, Sendable {
            let latitude: Double
            let longitude: Double
        }

        // periphery:ignore - read only from the `#else` branch below, which
        // a Debug-configuration scan never compiles.
        /// What every shipping launch gets, and what a debug launch with no
        /// arguments parses to.
        static let production = Self()

        // periphery:ignore - as above: only the `#else` branch reads this.
        /// What a release-configuration launch that is hosting a test bundle
        /// gets. Production in every respect except that Core Location stays
        /// dormant — see ``usesLiveLocation``.
        static let hostedTests = Self(usesLiveLocation: false)

        private init(usesLiveLocation: Bool = true) {
            isUITesting = false
            startsWithExpandedSheet = false
            self.usesLiveLocation = usesLiveLocation
            importedGPXFixtureName = nil
            trailGraphFixtureName = nil
            communityScenarioName = nil
            hikeLinkScenarioName = nil
            trailPointScenarioName = nil
            seededPhotos = SeededPhotoRequest()
            seededLibraryHikeCount = 0
            seedsNearbyTrails = false
            seededWalkFixtureName = nil
            seededRecordingFixtureName = nil
            routeHue = nil
            mapStart = nil
            failsFirstSave = false
            refusesTrailPhotoCopy = false
            refusesPublicationReset = false
            refusesHikeDeletion = false
            refusesPhotoDeletion = false
            losesImportSelection = false
            stubsWeather = false
            grantsPaidMaps = false
            asksLiveMakerServices = false
            stubbedLibraryPhotoCount = nil
            showsTips = false
            seedsHikeCommonsPhotos = false
        }

        #if DEBUG
        private static let uiTestingArgument = "--ui-testing"
        private static let expandedSheetArgument = "--ui-test-expanded-sheet"
        private static let liveLocationArgument = "--ui-test-enable-location"
        private static let importGPXPrefix = "--ui-test-import-gpx="
        private static let trailGraphPrefix = "--ui-test-trail-graph="
        private static let communityPrefix = "--ui-test-community="
        private static let hikeLinkPrefix = "--ui-test-hike-link="
        private static let trailPointsPrefix = "--ui-test-trail-points="
        private static let seedHikesPrefix = "--ui-test-seed-hikes="
        private static let nearbyTrailsArgument = "--ui-test-seed-nearby-trails"
        private static let seedWalksPrefix = "--ui-test-seed-walks="
        private static let seedRecordingPrefix = "--ui-test-seed-recording="
        private static let routeHuePrefix = "--ui-test-route-hue="
        private static let mapStartPrefix = "--ui-test-map-start="
        private static let failFirstSaveArgument = "--ui-test-fail-first-save"
        private static let refuseTrailPhotoCopyArgument = "--ui-test-refuse-trail-photo-copy"
        private static let refusePublicationResetArgument = "--ui-test-refuse-publication-reset"
        private static let refuseHikeDeletionArgument = "--ui-test-refuse-hike-deletion"
        private static let refusePhotoDeletionArgument = "--ui-test-refuse-photo-deletion"
        private static let loseImportSelectionArgument = "--ui-test-lose-import-selection"
        private static let stubWeatherArgument = "--ui-test-weather"
        private static let entitledArgument = "--ui-test-entitled"
        private static let liveMakerArgument = "--ui-test-live-maker"
        private static let photoLibraryPrefix = "--ui-test-photo-library="
        private static let tipsArgument = "--ui-test-tips"
        private static let hikeCommonsArgument = "--ui-test-hike-commons"
        /// Enough to fill the review grid and force it to scroll.
        private static let maximumStubbedLibraryPhotos = 24
        /// Enough to drag one row past several others and still see both
        /// ends of the list, and few enough that seeding them is not what a
        /// scenario spends its time on.
        private static let maximumSeededLibraryHikes = 12

        /// - Parameters:
        ///   - arguments: the process arguments to parse.
        ///   - isHostingTests: whether this process was launched to host a
        ///     test bundle. Not derivable from `arguments` — it is an
        ///     environment variable — so it is passed in, which is also what
        ///     lets a suite parse a hosted launch without being one.
        init(arguments: [String], isHostingTests: Bool = false) {
            isUITesting = arguments.contains(Self.uiTestingArgument)
            startsWithExpandedSheet = isUITesting
                && arguments.contains(Self.expandedSheetArgument)
            // A hosted test bundle never drives the real Core Location stack.
            // Both unit bundles are hosted by the app, so the host reaches
            // `.onAppear` before any test runs: it would put an authorization
            // alert in front of the run, and re-arm significant-change
            // monitoring against whatever the developer's own defaults say the
            // last selected trail was. UI tests are the opposite case — they
            // drive a real app out of process, and the scenarios that record a
            // hike ask for the live feed by name.
            usesLiveLocation = !isHostingTests
                && (!isUITesting || arguments.contains(Self.liveLocationArgument))
            importedGPXFixtureName = Self.fixtureName(
                in: arguments, prefix: Self.importGPXPrefix, isUITesting: isUITesting
            )
            trailGraphFixtureName = Self.fixtureName(
                in: arguments, prefix: Self.trailGraphPrefix, isUITesting: isUITesting
            )
            communityScenarioName = Self.fixtureName(
                in: arguments, prefix: Self.communityPrefix, isUITesting: isUITesting
            )
            hikeLinkScenarioName = Self.fixtureName(
                in: arguments, prefix: Self.hikeLinkPrefix, isUITesting: isUITesting
            )
            trailPointScenarioName = Self.fixtureName(
                in: arguments, prefix: Self.trailPointsPrefix, isUITesting: isUITesting
            )
            seededPhotos = SeededPhotoRequest(arguments: arguments, isUITesting: isUITesting)
            seededLibraryHikeCount = Self.count(
                in: arguments,
                prefix: Self.seedHikesPrefix,
                isUITesting: isUITesting,
                limit: Self.maximumSeededLibraryHikes
            )
            seedsNearbyTrails = isUITesting && arguments.contains(Self.nearbyTrailsArgument)
            seededWalkFixtureName = Self.fixtureName(
                in: arguments, prefix: Self.seedWalksPrefix, isUITesting: isUITesting
            )
            seededRecordingFixtureName = Self.fixtureName(
                in: arguments, prefix: Self.seedRecordingPrefix, isUITesting: isUITesting
            )
            routeHue = Self.hue(in: arguments, isUITesting: isUITesting)
            mapStart = Self.mapStart(in: arguments, isUITesting: isUITesting)
            failsFirstSave = isUITesting && arguments.contains(Self.failFirstSaveArgument)
            refusesTrailPhotoCopy = isUITesting && arguments.contains(Self.refuseTrailPhotoCopyArgument)
            refusesPublicationReset = isUITesting && arguments.contains(Self.refusePublicationResetArgument)
            refusesHikeDeletion = isUITesting && arguments.contains(Self.refuseHikeDeletionArgument)
            refusesPhotoDeletion = isUITesting && arguments.contains(Self.refusePhotoDeletionArgument)
            losesImportSelection = isUITesting && arguments.contains(Self.loseImportSelectionArgument)
            stubsWeather = isUITesting && arguments.contains(Self.stubWeatherArgument)
            grantsPaidMaps = isUITesting && arguments.contains(Self.entitledArgument)
            asksLiveMakerServices = isUITesting && arguments.contains(Self.liveMakerArgument)
            stubbedLibraryPhotoCount = Self.stubbedLibraryPhotoCount(
                in: arguments,
                isUITesting: isUITesting
            )
            showsTips = isUITesting && arguments.contains(Self.tipsArgument)
            seedsHikeCommonsPhotos = isUITesting && arguments.contains(Self.hikeCommonsArgument)
        }

        /// How many photos to put in the stand-in library, or `nil` to read
        /// the real one.
        ///
        /// `nil` rather than 0 when the argument is absent: zero is a real
        /// answer — a library with nothing in it — and the empty state is one
        /// of the things a scenario needs to be able to ask for.
        private static func stubbedLibraryPhotoCount(
            in arguments: [String],
            isUITesting: Bool
        ) -> Int? {
            let isAsked = isUITesting && arguments.contains { argument in
                argument.hasPrefix(Self.photoLibraryPrefix)
            }
            guard isAsked else { return nil }
            return count(
                in: arguments,
                prefix: Self.photoLibraryPrefix,
                isUITesting: isUITesting,
                limit: Self.maximumStubbedLibraryPhotos
            )
        }

        /// A place on the route colour wheel, 0…1, read out of
        /// `--ui-test-route-hue=`. Refused rather than wrapped when it is off
        /// the wheel: a scenario asking for 68 meant something, and it was not
        /// whatever colour 68 wraps round to.
        private static func hue(in arguments: [String], isUITesting: Bool) -> Double? {
            fixtureName(in: arguments, prefix: Self.routeHuePrefix, isUITesting: isUITesting)
                .flatMap(Double.init)
                .flatMap { hue in (0...1).contains(hue) ? hue : nil }
        }

        /// A coordinate read out of `--ui-test-map-start=<latitude>,<longitude>`.
        /// Refused rather than clamped when it is not one, for the reason
        /// ``hue(in:isUITesting:)`` gives: a scenario that asked for a place
        /// off the globe meant something, and it was not the nearest pole.
        private static func mapStart(in arguments: [String], isUITesting: Bool) -> MapStart? {
            guard let value = fixtureName(
                in: arguments, prefix: Self.mapStartPrefix, isUITesting: isUITesting
            ) else { return nil }
            let parts = value.split(separator: ",", omittingEmptySubsequences: false)
            guard parts.count == 2,
                  let latitude = Double(parts[0]),
                  let longitude = Double(parts[1]),
                  (-90...90).contains(latitude),
                  (-180...180).contains(longitude) else { return nil }
            return MapStart(latitude: latitude, longitude: longitude)
        }

        /// A bounded count read out of a `--flag=N` argument. Clamped rather
        /// than validated: the only caller that should ever set one is the UI
        /// test runner, and a scenario asking for a thousand of anything is a
        /// typo, not a request.
        static func count(
            in arguments: [String],
            prefix: String,
            isUITesting: Bool,
            limit: Int
        ) -> Int {
            fixtureName(
                in: arguments,
                prefix: prefix,
                isUITesting: isUITesting
            )
            .flatMap(Int.init)
            .map { count in min(max(0, count), limit) } ?? 0
        }

        /// Reads a name out of a launch argument, for a bundled fixture or a
        /// file this process will write. A name that could escape the bundle
        /// or the container is refused rather than sanitized, because the only
        /// caller that should ever set one is the UI test runner.
        static func fixtureName(
            in arguments: [String],
            prefix: String,
            isUITesting: Bool
        ) -> String? {
            guard isUITesting,
                  let argument = arguments.first(where: { argument in
                      argument.hasPrefix(prefix)
                  }) else { return nil }

            let name = String(argument.dropFirst(prefix.count))
            return name.isEmpty
                || name.contains("/")
                || name.contains("\\")
                ? nil
                : name
        }
        #endif
    }

    private static let configuration: Configuration = {
        #if DEBUG
        Configuration(
            arguments: ProcessInfo.processInfo.arguments,
            isHostingTests: isHostingTests
        )
        #else
        isHostingTests ? .hostedTests : .production
        #endif
    }()
    private static let uiTestingDefaultsSuite = "tappium.com.OpenHikes.UITesting"

    /// Whether this process was launched to host a test bundle.
    ///
    /// Both test bundles are hosted by the app, so it launches — and runs its
    /// `init`s and `.task`s — before a single test does. Startup work that
    /// writes shared state (a widget payload in the App Group, a recovered
    /// recording journal) therefore lands underneath suites whose whole
    /// subject is that state. It's a race no test can win, so the writers
    /// stay behind this flag.
    static let isHostingTests = ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil

    /// UI tests run in a separate runner, so the app process does not carry
    /// `XCTestConfigurationFilePath`; the launch argument is its explicit flag.
    static let isUITesting = configuration.isUITesting

    static let isRunningTests = isHostingTests || isUITesting
    static let startsWithExpandedSheet = configuration.startsWithExpandedSheet
    /// Whether this launch should drive the real Core Location stack.
    ///
    /// False for a hosted test launch and for any UI-test launch that did not
    /// ask for the live feed. A launch this is false for gets no fixes *and*
    /// no live manager: see ``DormantLocationSource``, which is what the app
    /// composes in place of `CLLocationManager`. Not calling `start()` is a
    /// weaker guarantee than not having one — the background tracker arms
    /// itself from `UserDefaults` in its own `init`, with nobody calling
    /// anything.
    static let usesLiveLocation = configuration.usesLiveLocation
    static let importedGPXFixtureName = configuration.importedGPXFixtureName
    /// Name of the bundled trail graph UI automation records against, so a
    /// review section does not depend on reaching Overpass.
    static let trailGraphFixtureName = configuration.trailGraphFixtureName

    /// Which stand-in public database this launch asked for, or `nil` for
    /// every launch that did not — which is all of them but the scenarios that
    /// name one.
    ///
    /// The community feature is the one part of the app with no sandbox to
    /// test against: a submission made from a test is a submission, in the
    /// developer's own container, waiting in a reviewer's queue. So the rule
    /// stays what it always was — a launch running tests gets no transport at
    /// all — and this is the single, explicit exception a scenario has to
    /// spell out by name. See ``SeededCommunityTransport``.
    static let communityScenarioName = configuration.communityScenarioName

    /// Which stand-in for the links' records this launch asked for, or `nil`
    /// for every launch that did not.
    ///
    /// The same shape as ``communityScenarioName`` and for the same reason:
    /// a link made from a test would be a record in the public database, so
    /// a launch running tests gets no publisher and no *Share Link*, unless a
    /// scenario names one. See ``SeededHikeLinkTransport``.
    static let hikeLinkScenarioName = configuration.hikeLinkScenarioName

    /// Which stand-in OpenStreetMap place search this launch asked for, or
    /// `nil` for every launch that did not.
    ///
    /// The same shape as ``communityScenarioName`` and for the same reason one
    /// service over: a launch running tests gets no place source at all, so
    /// *Places Around Trail* and the recording sheet's *Mapped Here* are
    /// absent from every suite unless a scenario names this. See
    /// ``SeededTrailPointSource``.
    static let trailPointScenarioName = configuration.trailPointScenarioName

    /// The synthetic photos to attach to the hike a launch imports.
    ///
    /// The photo pipeline is the one part of the app a UI test cannot reach on
    /// its own: the camera is unavailable on the Simulator and the library
    /// picker is a system process. Without seeding, every test sees a hike
    /// with an empty gallery — which is how the photo feature once shipped
    /// without appearing in a single performance number.
    ///
    /// These go through ``HikePhotoImport``, so what a test reads afterwards
    /// is the real store, the real files on disk and the real decode path;
    /// only the pixels are invented.
    static let seededPhotos = configuration.seededPhotos

    /// The name of a walk fixture to attach to the hike a launch imports, or
    /// `nil` for none — see `SeededWalkFixture` for the names.
    ///
    /// A walk is a record of a stroll, and a stroll in the Simulator is a
    /// minute of simulated fixes per scenario. The history and the summary
    /// are about what a *finished* walk looks like, and this puts one in
    /// front of them in the time it takes to import a GPX. The row goes
    /// through the real store, so what is read afterwards is the shipping
    /// query and the shipping cascade; only the walk is invented.
    static let seededWalkFixtureName = configuration.seededWalkFixtureName

    /// The name of a bundled GPX whose opening stretch should be a recording
    /// under way when the app comes up, or `nil` for none — see
    /// `SeededRecordingFixture`.
    ///
    /// A recording's figures are what its screen is about, and a recording a
    /// test starts reads zero for all of them until a walk's worth of fixes
    /// has gone in at a walk's pace, which is minutes per scenario. Fed
    /// faster, they read as a run: twenty fixes 22 m apart at four seconds
    /// was 18 km/h and no climb at all. This writes the journal a crash
    /// would have left behind and lets the recorder's own recovery pick it
    /// up, so what the screen shows is the shipping recovery path over a
    /// track with a walker's clock and heights in it.
    static let seededRecordingFixtureName = configuration.seededRecordingFixtureName

    /// One hue, 0…1 around ``RouteTint``'s wheel, for every route colour this
    /// launch would otherwise draw at random — or `nil` to draw them at random.
    ///
    /// For a set of pictures of one hike, which each import afresh: drawn at
    /// random, the same walk was orange in one frame, green in the next and
    /// pink in a third, and a green or orange draw sank its pins into the
    /// route's own steepness colours. Still a colour from the palette, so the
    /// frames show one a hiker could have been given.
    static let routeHue = configuration.routeHue

    /// Where the map should start, in place of the hiker's first fix, or `nil`
    /// to wait for the fix as every shipping launch does.
    ///
    /// For the community scenarios, which ask about the area the map is
    /// looking at and have nothing to ask until it is looking at the seeded
    /// one. Reaching it through a simulated fix made them depend on the
    /// location permission, which is the one piece of state a launch cannot
    /// set and whatever ran before it on the simulator left behind: on a
    /// device holding a refusal the map never moved, the browse said *Zoom in
    /// to look here*, and the seeded answers were never asked for (#1041).
    /// The map frames this coordinate exactly as it would that first fix, and
    /// the fix, if one comes, is spent — so a launch looks at the same place
    /// whether location is granted, undecided or refused. See
    /// ``MapView/Coordinator/launchMapStart``.
    static let mapStart: CLLocationCoordinate2D? = configuration.mapStart.map { start in
        CLLocationCoordinate2D(latitude: start.latitude, longitude: start.longitude)
    }

    /// Whether the first attempt to save a recording should fail.
    ///
    /// The retry path is the one branch of the recording screen that a test
    /// cannot reach by doing anything a hiker does: it needs SwiftData to
    /// refuse a write. The recorder already takes its save as a closure — the
    /// seam exists for the unit suites — so this is that closure, failing
    /// once, and everything downstream of it is the shipping state machine.
    static let failsFirstSave = configuration.failsFirstSave

    /// Refuses the maker's photo metadata writes so automation can exercise
    /// its retry and Skip buttons without depending on an actual disk fault.
    static let refusesTrailPhotoCopy = configuration.refusesTrailPhotoCopy

    /// Refuses the save that *Reset* makes on a hike whose listing is gone,
    /// so automation can reach the alert that says the hike is still as it
    /// was, without depending on an actual disk fault.
    static let refusesPublicationReset = configuration.refusesPublicationReset

    /// Refuses the save the hikes list's *Delete* makes, so automation can
    /// reach the alert that says the hike is still there, without depending
    /// on an actual disk fault.
    static let refusesHikeDeletion = configuration.refusesHikeDeletion

    /// Refuses the save the photo gallery's *Delete* makes, so automation can
    /// reach the alert that says the photo is still there — see
    /// ``PhotoViewerDeletion``.
    static let refusesPhotoDeletion = configuration.refusesPhotoDeletion

    /// Whether an import should give up the selection it would otherwise
    /// take.
    ///
    /// The gate in `OpenHikesView` decides whether an import that started a
    /// moment ago may still take over the map when its parse finishes, and
    /// losing that decision is unreachable from automation: it needs a tap to
    /// land inside the milliseconds a parse takes. Everything that happens to
    /// the imported hike *after* the gate — the launch fixture photographing
    /// it, for one — has to work on the losing side too, and this is how a
    /// scenario gets to stand there. The hike is persisted either way; only
    /// its claim on the map is dropped.
    static let losesImportSelection = configuration.losesImportSelection

    /// Whether the weather badge should be drawn from a fixed reading.
    ///
    /// WeatherKit needs an entitlement, a network round trip and a working
    /// token; none of the three is a thing a UI test should be deciding on,
    /// and `CurrentWeather` cannot be constructed to stand in for them.
    /// ``WeatherSnapshot`` is what the badge actually draws, and this
    /// publishes one.
    static let stubsWeather = configuration.stubsWeather

    /// Whether this launch should behave as though the Pro maps unlock has
    /// been purchased.
    ///
    /// A UI test cannot buy anything: `Product.purchase()` needs a StoreKit
    /// configuration and a sandbox account, and a test that had one would be
    /// testing the App Store rather than this app. This grants the entitlement
    /// directly, so a scenario can check that a paid source becomes selectable
    /// and that the paywall stops being offered — the two things the gate is
    /// actually for. Without it the app resolves the real entitlement, which
    /// on a fresh simulator is always "not entitled", so the locked path is
    /// the default a test gets for free.
    static let grantsPaidMaps = configuration.grantsPaidMaps

    /// Whether the trail maker should ask Apple Maps for directions and the
    /// elevation squares for heights, as a shipping launch does, rather than being
    /// handed the no-route answer and no climb every other test launch gets.
    ///
    /// For one caller: the App Store frame of a drawn trail, which is a
    /// picture of a Walking route following the Rinnkendlsteig and is not
    /// that picture with straight legs. Nothing asserts on what comes back —
    /// the frame waits for *a* route and *a* climb and shoots whatever they
    /// are — so the reason the other launches are stubbed, that an assertion
    /// would be about Apple's map data rather than this app, does not reach
    /// it. The climb comes from the elevation squares on the tile server
    /// (``ElevationSquareLibrary``), a few squares a run.
    ///
    /// The hiking router is not part of this: it asks a volunteer-run
    /// Overpass server, and no launch under automation may.
    static let asksLiveMakerServices = configuration.asksLiveMakerServices

    /// How many photographs a stubbed photo library should hold, or `nil` when
    /// the real one should be read.
    ///
    /// The photo library is the one dependency of this app that automation
    /// must not touch at all: reading it means a system permission alert about
    /// somebody's private data, and what is behind that alert is whatever the
    /// last person to use the Simulator left there. Neither is a thing a test
    /// should be deciding. See ``PhotoLibrarySource`` for what stands in.
    ///
    /// Zero is a real value and distinct from absent — it is the library with
    /// nothing in it, which is the empty state the review sheet has to be able
    /// to draw.
    static let stubbedLibraryPhotoCount = configuration.stubbedLibraryPhotoCount

    /// Whether this UI-testing launch should show the first-run tips.
    ///
    /// Every other UI-testing launch gets none, and gets no TipKit at all, so
    /// a tip is never what a suite about something else finds in its way —
    /// and never in an App Store screenshot. With this set the tips start from
    /// an empty store of their own (see ``tipDatastoreDirectory()``), so the
    /// scenario sees what a first launch does. See ``TipLaunch``.
    static let showsTips = configuration.showsTips

    /// Whether this UI-testing launch's hikes find the seeded Commons
    /// photographs the first time each is opened.
    ///
    /// Every other launch, UI tests included, asks Commons about no hike, so
    /// a suite about the photo strip never finds photographs it did not put
    /// there. See ``OpenHikesModel/makeHikeCommonsPhotoSource()``.
    static let seedsHikeCommonsPhotos = configuration.seedsHikeCommonsPhotos

    /// Gives UI automation fresh settings without erasing the normal
    /// simulator app's preferences.
    static func makeDefaults() -> UserDefaults {
        guard isUITesting else { return .standard }
        guard let defaults = UserDefaults(
            suiteName: uiTestingDefaultsSuite
        ) else {
            preconditionFailure("Could not create UI-testing defaults.")
        }
        defaults.removePersistentDomain(forName: uiTestingDefaultsSuite)
        return defaults
    }

    /// A per-launch, empty directory for the tips' store, for a launch that
    /// asked for them.
    ///
    /// Per launch rather than per simulator, so every scenario starts from a
    /// first launch whatever the one before it closed, and the simulator app's
    /// own tips — kept in TipKit's default store — are never what a scenario
    /// reads or writes.
    static func tipDatastoreDirectory() -> URL? {
        guard isUITesting else { return nil }
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent(
                "OpenHikesTips-\(ProcessInfo.processInfo.processIdentifier)",
                isDirectory: true
            )
        try? FileManager.default.createDirectory(
            at: directory,
            withIntermediateDirectories: true
        )
        return directory
    }

    /// Recording UI tests use the real Core Location source but keep their
    /// crash-recovery journal out of the app's durable recording directory.
    static func recordingJournalDirectory() -> URL? {
        guard isUITesting else { return nil }
        return FileManager.default.temporaryDirectory
            .appendingPathComponent(
                "OpenHikesUITesting-\(ProcessInfo.processInfo.processIdentifier)",
                isDirectory: true
            )
    }
}

// MARK: - The seeded library

/// In an extension, which the type's length limit leaves out, to make room in
/// the enum for the arguments' parsing.
nonisolated extension AppLaunchEnvironment {
    /// How many plain hikes to put in the library before anything else runs.
    ///
    /// A list scenario needs *several* hikes and does not care what is in
    /// them — the GPX fixture makes exactly one, and importing it repeatedly
    /// would spend a scenario's budget parsing the same file. See
    /// ``SeededLibraryFixture``.
    static let seededLibraryHikeCount = configuration.seededLibraryHikeCount

    /// Whether to put three trails that start near one another in the
    /// library, each with its own line and colour — see
    /// ``SeededLibraryFixture/seedNearbyTrails(in:)``.
    ///
    /// For the map rather than the list: the bare hikes above all walk one
    /// route, which the map draws as one line however many of them there are.
    static let seedsNearbyTrails = configuration.seedsNearbyTrails

}

// MARK: - A stand-in country list

/// Parsed here rather than in ``AppLaunchEnvironment/Configuration``, for the
/// room the extensions here were made for.
nonisolated extension AppLaunchEnvironment {
    private static let offlineCountriesPrefix = "--ui-test-offline-countries="

    /// Which stand-in list of countries to download this launch asked for, or
    /// `nil` for every launch that did not.
    ///
    /// The same shape as ``trailPointScenarioName``: a launch running tests
    /// gets no tile server and no download session, so *Offline Maps* lists
    /// nothing in any suite unless a scenario names this. Only the list is
    /// stood in for; the session stays absent, so nothing downloads. See
    /// ``SeededOfflineCountryServer``.
    static let offlineCountriesScenarioName = offlineCountriesScenarioName(
        askedFor: ProcessInfo.processInfo.arguments,
        isUITesting: isUITesting
    )

    /// The scenario `--ui-test-offline-countries=` names, only alongside
    /// `--ui-testing` in a `DEBUG` build, as every such argument is.
    static func offlineCountriesScenarioName(askedFor arguments: [String], isUITesting: Bool) -> String? {
        #if DEBUG
        guard isUITesting,
              let argument = arguments.first(where: { $0.hasPrefix(offlineCountriesPrefix) }) else { return nil }
        let name = String(argument.dropFirst(offlineCountriesPrefix.count))
        return name.isEmpty ? nil : name
        #else
        return nil
        #endif
    }
}

// MARK: - A shorter Auto-Pause stop

/// Parsed here rather than in ``AppLaunchEnvironment/Configuration``, for the
/// room the extension above was made for.
nonisolated extension AppLaunchEnvironment {
    private static let autoPauseSecondsPrefix = "--ui-test-auto-pause-seconds="
    /// A stop a scenario can wait out, and never minutes by a typo.
    private static let maximumAutoPauseStopSeconds = 60

    /// How many seconds at one place make a stop for this launch's Auto-Pause,
    /// in place of the five minutes that ship, or `nil` for those.
    ///
    /// A scenario cannot stand still for five minutes, and a simulated
    /// location is stamped as it is delivered, so the stop cannot be scripted
    /// into the past either. Only how long a stop takes is shortened: where
    /// it is, what ends it and what the recorder does about it are the
    /// shipping rule's — see ``AutoPausePolicy``.
    static let autoPauseStopSeconds = autoPauseStopSeconds(
        askedFor: ProcessInfo.processInfo.arguments,
        isUITesting: isUITesting
    )

    /// The seconds `--ui-test-auto-pause-seconds=` asks for, bounded, and
    /// only alongside `--ui-testing` in a `DEBUG` build, as every such
    /// argument is.
    static func autoPauseStopSeconds(askedFor arguments: [String], isUITesting: Bool) -> Int? {
        #if DEBUG
        guard isUITesting,
              let argument = arguments.first(where: { $0.hasPrefix(autoPauseSecondsPrefix) }),
              let seconds = Int(argument.dropFirst(autoPauseSecondsPrefix.count)),
              seconds > 0 else { return nil }
        return min(seconds, maximumAutoPauseStopSeconds)
        #else
        return nil
        #endif
    }
}

// MARK: - The tile server

/// Parsed here rather than in ``AppLaunchEnvironment/Configuration``, for the
/// room the extensions above were made for.
nonisolated extension AppLaunchEnvironment {
    private static let tileServerArgument = "--ui-test-tile-server"

    /// Whether the OpenHikes map should be drawn from the tile server's
    /// vector archives, as a shipping launch draws it, rather than from the
    /// openstreetmap.org raster tiles every other test launch is given.
    ///
    /// For one caller: the App Store frames, which are pictures of the map a
    /// hiker gets. Nothing asserts on what the server draws — a frame waits
    /// for tiles and shoots them — so the reason the other launches stay off
    /// the server, that a run would be decided by its builds and its uptime
    /// rather than by this app, does not reach them. See
    /// ``VectorTileArchives/forThisLaunch()``.
    static let asksTileServer = asksTileServer(
        askedFor: ProcessInfo.processInfo.arguments,
        isUITesting: isUITesting
    )

    /// Whether `--ui-test-tile-server` was passed, only alongside
    /// `--ui-testing` in a `DEBUG` build, as every such argument is.
    static func asksTileServer(askedFor arguments: [String], isUITesting: Bool) -> Bool {
        #if DEBUG
        isUITesting && arguments.contains(tileServerArgument)
        #else
        false
        #endif
    }

    private static let hikingRoutesArgument = "--ui-test-hiking-routes"

    /// Whether the hiking-routes layer may read its squares from the tile
    /// server, as a shipping launch does, where every other test launch
    /// draws no routes at all.
    ///
    /// For one caller: the App Store frame of *Map Modes*, the one picture
    /// the layer is named in. An argument of its own rather than the tile
    /// server's, so the other frames keep their maps clear of every route
    /// but the walk each is about. See ``HikingRouteSquares/forThisLaunch()``.
    static let asksHikingRoutes = asksHikingRoutes(
        askedFor: ProcessInfo.processInfo.arguments,
        isUITesting: isUITesting
    )

    /// Whether `--ui-test-hiking-routes` was passed, only alongside
    /// `--ui-testing` in a `DEBUG` build, as every such argument is.
    static func asksHikingRoutes(askedFor arguments: [String], isUITesting: Bool) -> Bool {
        #if DEBUG
        isUITesting && arguments.contains(hikingRoutesArgument)
        #else
        false
        #endif
    }

    private static let quickActionArgument = "--ui-test-quick-action"

    /// Whether each return from the background is made by the Home Screen's
    /// *Record a Hike*. A test that pressed the icon would have SpringBoard
    /// launch the app without `--ui-testing`, over the real store, if the
    /// system had ended it meanwhile. See ``HomeScreenSceneDelegate``.
    static let returnsByQuickAction = returnsByQuickAction(
        askedFor: ProcessInfo.processInfo.arguments,
        isUITesting: isUITesting
    )

    /// Whether `--ui-test-quick-action` was passed, only alongside
    /// `--ui-testing` in a `DEBUG` build, as every such argument is.
    static func returnsByQuickAction(askedFor arguments: [String], isUITesting: Bool) -> Bool {
        #if DEBUG
        isUITesting && arguments.contains(quickActionArgument)
        #else
        false
        #endif
    }
}
