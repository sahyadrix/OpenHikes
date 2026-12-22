//
//  OpenHikesApp.swift
//  OpenHikes
//
//  Created by Zsombor Rajki on 2026. 06. 18..
//

import AppIntents
import OpenHikesShared
import SwiftData
import SwiftUI

@main
struct OpenHikesApp: App {
    @Environment(\.scenePhase) private var scenePhase
    /// For the Home Screen's quick actions alone — see ``AppDelegate``.
    @UIApplicationDelegateAdaptor private var appDelegate: AppDelegate

    @State private var model: OpenHikesModel

    init() {
        #if DEBUG
        // UI automation keeps the watchdog off: its ping loop is one more
        // thread competing with the runner.
        if !AppLaunchEnvironment.isUITesting {
            MainThreadWatchdog.start()
        }
        #endif
        if !AppLaunchEnvironment.isRunningTests {
            TileCache.scheduleMaintenance {
                TileCache.shared.removeExpiredTiles()
                // After the TTL sweep, so a store only counts tiles it is
                // actually still keeping. This normally frees nothing — the
                // reservation on the write path is what holds the line — but it
                // is what brings an install saved before the ceiling existed
                // back under a provider's terms.
                TileCache.shared.enforceDurableByteLimits()
            }
        }

        // Constructed here, not lazily inside a view, because a background
        // relaunch (triggered by a significant-location-change event) runs
        // `init()` unconditionally but may never reach a view's `.task`/
        // `.onAppear` — `BackgroundTrailTracker`'s significant-change monitor
        // has to already be re-armed and delegated by the time this returns,
        // or the relaunch's one pending location event has nothing to deliver
        // to.
        let appModel = OpenHikesModel()
        _model = State(initialValue: appModel)
        // Here rather than in a view's `.task`, because TipKit has to be
        // configured before the first tip is drawn, and the first screen draws
        // one. Unguarded: whether this launch gets tips at all is decided
        // inside — see ``TipLaunch``.
        appModel.startTips()

        // The system may launch this process purely to run an App Intent, in
        // which case no view is ever built and nothing else registers the
        // coordinator — so it happens here, beside the model it is built from,
        // rather than in a `.task`.
        //
        // Behind the test guard for the reason the startup writers above are:
        // both unit-test bundles are hosted by the app, and a coordinator
        // registered here would hold the host's own recorder and store while
        // the suites run against theirs. Intent tests supply their own through
        // `HikeIntentContext.$override` and never read the registration.
        //
        // Built here and handed over, rather than inside the call: `add` takes
        // its dependency as an `@autoclosure @Sendable` the framework may run
        // anywhere, and a main-actor type cannot be constructed in one.
        if !AppLaunchEnvironment.isRunningTests {
            let coordinator = HikeIntentCoordinator(
                recorder: appModel.hikeRecorder,
                container: appModel.container,
                walkUnderWay: { [weak walkSession = appModel.walkSession] in walkSession?.walkUnderWayTitle },
                storageIsDurable: appModel.startupIssue == nil
            )
            AppDependencyManager.shared.add(dependency: coordinator)
            let recordingControl: any HikeRecordingControlHandling = coordinator
            AppDependencyManager.shared.add(dependency: recordingControl)
            // The App Group's copy of the library, a trail snapshot for every
            // hike a placed widget is pinned to, and Spotlight, which is the
            // half of ``HikeEntity`` a hiker gets without having to say
            // anything. Here beside the registration because it wants the
            // same coordinator, and off the main actor because it is a
            // whole-library fetch, and a decode of every route, that nothing
            // on screen waits for. One read of the library feeds the
            // catalogue, the watch and Spotlight, and each pinned trail is
            // read on its own — see ``SharedHikeCatalogPublisher``.
            SharedHikeCatalogPublisher.publish(
                from: coordinator,
                container: appModel.container,
                storageIsDurable: appModel.startupIssue == nil,
                writer: appModel.backgroundTracker.snapshotWriter,
                watch: appModel.watchLink
            )
            // The watch's own link, started here rather than in a `.task` for
            // the reason the intent registration above is: `WCSession` can
            // wake this process to deliver a walk a hiker recorded hours ago,
            // and a session activated by a view is a session that does not
            // exist on that launch.
            //
            // Handed the same coordinator everything else was, which is what
            // lets a button on the watch reach this phone's recorder through
            // the one seam the Control Center toggle and every Siri phrase
            // already use — see `WatchRecordingMirror`.
            appModel.watchLink?.register(coordinator)
            appModel.watchLink?.activate()
            // The Live Activity's own buttons, registered the same way and for
            // the same reason: the intent type is compiled into the widget
            // extension and performed here.
            let activityControl: any HikeActivityControlHandling = coordinator
            AppDependencyManager.shared.add(dependency: activityControl)
            // The one intent that reaches the view tree rather than the store.
            // Registered from the model's instance rather than a fresh one,
            // because a request sent on a second object is a request nothing
            // is listening to — see ``HikeOpenRequests``.
            AppDependencyManager.shared.add(dependency: appModel.hikeOpenRequests)
        }
    }

    var body: some Scene {
        WindowGroup {
            AppRoot(model: model)
        }
        .modelContainer(model.container)
        // The widget's basemaps need the network to render, so a trail
        // selected offline (or during a background relaunch) can end up
        // without them. Re-checking on every foreground is how that heals;
        // it's a bounds comparison and no work when they're already right.
        .onChange(of: scenePhase) { _, phase in
            model.scenePhaseChanged(to: phase)
        }
        // A launch the system made only to finish a country's download: the
        // session hands over what it has, and the next launch installs it.
        // See `OfflineCountryDownloader.swift`.
        .backgroundTask(.urlSession(BackgroundCountryDownloader.sessionIdentifier)) {
            await BackgroundCountryDownloader.shared.handleBackgroundEvents()
        }
    }
}

/// The window's content, as a view of its own.
///
/// `OpenHikesApp` declares `scenePhase`, so its body runs again on every phase
/// a scene passes through — several each time the app leaves the foreground or
/// comes back, and on every system alert over it. Built in that body, the root
/// screen was a new value each time: its `@State` and environment wrappers
/// never compare equal, so every pass of the scene was a pass of the whole map
/// screen, and it allocated a fresh set of the controllers its `@State`s start
/// from only for SwiftUI to throw them away. Here a pass of the scene builds
/// one of these, which holds nothing but the model and so is the same view
/// every time, and the screen underneath is left alone.
private struct AppRoot: View {
    let model: OpenHikesModel

    var body: some View {
        // No `.ignoresSafeArea()` here: the map asks for that itself, one
        // level down, and asking for it out here as well threw the safe
        // area away for everything else in the window — which is how the
        // landscape side panel came to sit under the Dynamic Island. See
        // ``MapSidePanel``.
        OpenHikesView()
            .environment(model)
            .defaultAppStorage(model.defaults)
            // Set once, here, and never written again — see ``AppTips``.
            .environment(\.appTips, model.tips)
            // Set once, here, for the same reason — see ``WikidataPlaceLookup``.
            .environment(\.wikidataLookup, model.wikidataLookup)
    }
}
