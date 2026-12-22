//
//  OpenHikesView.swift
//  OpenHikes
//
//  Single full-screen tiled map — OpenStreetMap by default, whichever
//  provider Settings selected otherwise — that zooms to the user's first fix.
//

import OpenHikesData
import OpenHikesShared
import PhotosUI
import SwiftData
import SwiftUI

struct OpenHikesView: View {
    /// Internal, like the state at the foot of this list, so the map's pin and
    /// line taps can be claimed from `OpenHikesView+MapTaps.swift` —
    /// `private` is file-scoped in Swift, and this file is at its length
    /// limit.
    @Environment(OpenHikesModel.self) var appModel
    @Environment(\.modelContext) var modelContext
    /// Holds the Home Screen quick actions this scene is handed. Absent where
    /// UIKit connected no scene of the app's: a preview, or a view a suite hosts.
    @Environment(HomeScreenSceneDelegate.self) private var sceneDelegate: HomeScreenSceneDelegate?

    @State private var highlight = RouteHighlight()
    /// The stretches of the drawn route a finished walk covered, observed
    /// directly by the map — see ``WalkHighlight``.
    @State private var walkHighlight = WalkHighlight()
    @State private var searchFailure: SearchFailure?
    /// Raised by the hikes list's refused *Delete*, presented by
    /// ``MapScreenAlerts``. Owned here rather than by the list, which is
    /// inside the sheet and rebuilt with it — see ``MapScreenRefusals``.
    @State private var hikeDeletionRefused = false
    /// Lets the hike detail view drive one-shot map commands (e.g. the Zoom button).
    @State private var mapController = MapController()
    /// The selected route's Core Location projection, made off the main actor
    /// when the selection changes and kept across unrelated body passes —
    /// see ``DisplayedRouteCoordinateCache``.
    @State private var displayedRouteCoordinateCache = DisplayedRouteCoordinateCache()
    /// The drawn route's tint and width, observed directly by the map. Both are
    /// written continuously — a `ColorPicker` drag and a `Slider` drag — so
    /// reading them here would put every drag sample through this body and the
    /// `.sheet` closure inside it. It follows the selected hike instead; see
    /// ``RouteStyle``.
    @State private var routeStyle = RouteStyle()

    /// The sheet's live top edge, observed directly by the map so dragging the
    /// sheet never re-renders this view or the sheet's contents.
    @State private var sheetMetrics = SheetMetrics()
    /// What the map's own controls open — *Map Modes*, the refused "my
    /// location" button's alert and the weather badge's forecast. A reference
    /// type for the reason ``SheetPresentation`` is one — and *presented*
    /// from inside `MapSheet`, because a modal attached beside a sheet that
    /// is never dismissed is never presented at all, or from a place card
    /// over it. See the `.mapControlModals` call below.
    @State private var mapControls = MapControlModals()
    /// Where the open hike's photos were taken, observed directly by the map.
    /// Owned here for the same reason ``photoCapture`` is: the pins are drawn
    /// on the map and the photos live on a screen inside the sheet.
    @State private var photoPins = PhotoMapPinController()

    // swiftlint:disable private_swiftui_state
    /// The hike whose route the map draws, and whose screen the sheet opens
    /// to when it is tapped there.
    @State var selectedHike: Hike?
    /// The sheet's navigation stack and the height it rests at, held here
    /// rather than inside `MapSheet` so a widget tap can push a hike's detail
    /// view (see `openHike(id:)`) and so the detent picker can be attached to
    /// the sheet from out here.
    ///
    /// A reference type rather than two pieces of `@State`, because `@State`
    /// invalidates the view that declares it whether or not its body reads it —
    /// which is what made opening a photo re-render this
    /// view, the sheet and the hikes list. Only the coarse flags on it are read
    /// below; see ``SheetPresentation``.
    @State var sheet = SheetPresentation(photoGallery: .live())
    /// Where a tap on the drawn route goes. Owned here for the reason
    /// ``photoPins`` is: the line is drawn by MapKit and the screen it opens
    /// is a push into the stack this view owns. See ``DrawnRouteTap``.
    @State var drawnRouteTap = DrawnRouteTap()
    /// Which screen a photo would be filed under. Owned here because the map's
    /// camera pill and the screens that offer it live on opposite sides of the
    /// sheet; see ``PhotoCaptureController``.
    ///
    /// Internal rather than private, along with everything else in this block
    /// and the two environment values above, so the actions split out into
    /// `OpenHikesView+Photos.swift` and `OpenHikesView+MapTaps.swift` can
    /// reach them — `private` is file-scoped in Swift, and those actions are
    /// long enough to have pushed this file past its length limit.
    @State var photoCapture = PhotoCaptureController()
    /// Camera and library presentation, driven by the pill's request tokens.
    /// Owned here because the pill and the screens that offer it sit on
    /// opposite sides of the sheet, but *presented* from inside `MapSheet` —
    /// a modal attached beside a sheet that is never dismissed is never
    /// presented at all. See the `.photoCapturePickers` call below.
    @State var photoPresentation = PhotoCaptureState()
    /// The question a multi-track GPX file asks before it becomes hikes —
    /// see ``GPXTrackChoice``. Presented from inside `MapSheet`, like the
    /// pickers above.
    @State var gpxTrackChoice = GPXTrackChoice()
    /// Set when a picked file couldn't become a hike, or became one without
    /// every place it marked; drives the alerts that say so. Empty the rest
    /// of the time — see ``HikeImportReport``.
    ///
    /// Its failure is wider than the parser's own, because a file that read
    /// perfectly and a store that refused to keep it are different sentences
    /// and only one of them is about the hiker's file. See
    /// ``HikeImportFailure``.
    @State var importReport = HikeImportReport()
    /// Invalidates an import's permission to replace the current selection
    /// when recording or navigation moves on while GPX parsing is off-main.
    @State var importSelectionGate = ImportSelectionGate()
    @State var didProcessLaunchFixture = false
    // swiftlint:enable private_swiftui_state

    /// Whether the sheet's contents belong in ``MapSidePanel`` rather than in
    /// the sheet: iPhone landscape, where the system ignores
    /// `.presentationDetents` and would present the sheet — the one this view
    /// keeps up permanently — over the whole map, and any window with room
    /// for the map beside a panel, such as an unfolded iPhone Duo or an iPad.
    /// See ``SheetLayout``.
    ///
    /// The flag, not the environment. `verticalSizeClass` and the window's
    /// size are read in ``SheetLayoutReader`` and reach this body as a coarse
    /// published property, which changes when the window changes shape and at
    /// no other time. Reading the environment here instead re-ran this body on
    /// every scene transition, and the measurement that says so is in that
    /// file.
    private var usesSidePanel: Bool { sheet.layout == .sidePanel }

    /// The selected tile provider, persisted by *Map Modes*.
    ///
    /// This and the two below are read from ``StoredSettings`` and never held
    /// as `@AppStorage`, which re-runs the view declaring it on every write any
    /// part of the app makes to its defaults — for this view, the whole map
    /// screen. See that type.
    private var tileProviderID: String { appModel.storedSettings.tileProviderID }
    /// Whether the hiking-route layer is drawn over that map, set on *Map
    /// Modes*.
    private var showsHikingRoutes: Bool { appModel.storedSettings.showsHikingRoutes }

    /// Opt-in second copy, in the system photo library, of every photo taken
    /// in OpenHikes. Off by default; ``SettingsSwitch/savePhotosToLibrary`` says
    /// which access it needs and when that is asked for. Read when a photo is
    /// filed, so nothing in this body depends on it.
    var savePhotosToLibrary: Bool { appModel.storedSettings.savesPhotosToLibrary }

    /// The route drawn on the map — always the currently selected hike, if any,
    /// once its projection has landed. Geometry only: its appearance reaches
    /// the map through ``routeStyle``, which is what keeps a colour or width
    /// drag out of this body, and the geometry itself is made off the main
    /// actor, started by the selection handler below or by the cache when the
    /// selected line is replaced, which is what keeps a long route's
    /// projection out of it.
    private var displayedRoute: DisplayedRoute? {
        DisplayedRoute.forSelection(
            selectedHike,
            cache: displayedRouteCoordinateCache,
            // The flag, not the path: a push inside the sheet that isn't the
            // recording screen leaves this alone, and the map's route with it.
            recordingPresented: sheet.isRecordingPresented
                || selectedHike?.belongsToActiveRecording(
                    currentHikeID: currentRecordingHikeID
                ) == true
        )
    }

    private var selectedHikeState: SelectedHikeState? {
        selectedHike.map { hike in
            SelectedHikeState(
                id: hike.id,
                isRecording: hike.isRecording,
                isRecorderOwned: hike.id == currentRecordingHikeID
            )
        }
    }

    var currentRecordingHikeID: UUID? {
        appModel.hikeRecorder.currentHike?.id
    }

    /// What the weather badge should be about when nothing outranks the
    /// selection. `nil` when nothing is selected, or when the selection has no
    /// geometry to be about yet.
    private var selectedTrailSubject: WeatherSubject? {
        guard let hike = selectedHike, let route = displayedRoute else { return nil }
        return .trail(id: hike.id, name: hike.displayTitle, along: route.coordinates)
    }

    /// Resolves the selected provider (with API key substituted) for the map,
    /// or which of MapKit's own maps to draw when the selection is one of
    /// those — which installs no overlay and starts none of the tile pipeline.
    ///
    /// Reads `entitlement.state` rather than letting `renderable` default to
    /// the process-wide ``MapEntitlement``, and that is what the parameter is
    /// for. The global is a `Mutex`, not an observable: a subscription
    /// resolving to `.notEntitled` after launch — or lapsing while the app is
    /// running — changed the answer here without invalidating this body, so
    /// the paid overlay stayed on screen until something unrelated re-rendered
    /// the map. An observable read inside a computed var is an input of the
    /// body that calls it, which is precisely what makes the overlay be
    /// replaced. Not a render-isolation cost: entitlement settles once per
    /// launch and changes at most on a purchase or a lapse.
    private var activeBase: MapBase {
        TileProvider.renderable(
            id: tileProviderID,
            entitlement: appModel.entitlement.state
        ).renderedBase
    }

    var body: some View {
        // Every observable read here re-runs this whole body. The inputs that
        // move are `appModel.weatherManager.state` (a focus change, or ~15
        // min) and `appModel.hikeRecorder.currentHike` (start/stop). The
        // recorder's phase is not one: it moves at every pause and every stop
        // Auto-Pause calls, so ``WeatherFocusModifier`` reads it in a body of
        // its own. Everything high-frequency is passed by reference and read
        // inside MapKit instead. `locationManager.coordinate` in particular is deliberately
        // *not* an input, so this body re-running at the fix rate means
        // something upstream has started reading it, and neither is
        // `weatherFocus.subject`: the badge's subject reaches this body only
        // through the state above, which is written once per focus rather than
        // once per move.
        //
        // The landscape shape of the app's primary surface, beside the map
        // rather than over it — see ``MapSidePanel``. Nothing about it is
        // modal: the map keeps taking touches, and there is nothing to dismiss.
        //
        // A `ZStack` rather than one more overlay on the map, because an
        // overlay inherits the `.ignoresSafeArea()` below and would put the
        // panel under the Dynamic Island — which in landscape sits on the very
        // edge the panel is against. Here the map ignores the safe area on its
        // own and the panel is laid out inside it.
        //
        // At the top of that edge, where a panel shorter than the window
        // stands — see ``SidePanelFit``. Its search field and its bar stay
        // put while it grows and shrinks below them. In the middle, the field
        // the hiker was typing in moved with every keystroke that changed how
        // many suggestions there were.
        ZStack(alignment: .topLeading) {
            mapSurface
            if usesSidePanel {
                MapSidePanel(fit: sheet.panelFit) { mapSheet() }
            }
        }
            .overlay(alignment: .topLeading) {
                if appModel.weatherManager.state != .idle {
                    WeatherBadge(
                        state: appModel.weatherManager.state,
                        chrome: activeBase.chrome
                    ) {
                        mapControls.weatherDetail.present()
                    }
                        // Beside the panel in landscape, for the same reason
                        // the map's own controls are moved off that edge —
                        // this overlay is drawn under it otherwise, and a
                        // badge that cannot be tapped is a forecast withheld.
                        .padding(
                            .leading,
                            WeatherBadge.leadingPadding
                                + (usesSidePanel ? MapSidePanelLayout.mapInset : 0)
                        )
                        // Under *Search this area* in both shapes, measured
                        // inside the safe area as the pill's strip is. That
                        // puts it under the Dynamic Island in portrait and at
                        // the top of the map in landscape, where the island is
                        // on a side edge. See ``WeatherBadge/topPadding``.
                        .padding(.top, WeatherBadge.topPadding)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                }
            }
            // Handed the session and never reading it — see ``WalkStartedPill``.
            .overlay {
                WalkStartedPill(
                    session: appModel.walkSession,
                    usesSidePanel: usesSidePanel,
                    chrome: activeBase.chrome
                ) { openHike(id: $0) }
            }
            // Draws nothing. It is where the vertical size class is read —
            // out of this body, deliberately and at a measured cost if it
            // moves back in. See ``SheetLayoutReader``.
            .background {
                SheetLayoutReader(presentation: sheet, metrics: sheetMetrics)
            }
    }

    /// The map, and everything presented over it.
    ///
    /// A computed property rather than a second `View` type, which changes
    /// nothing about what this body depends on: a `var` is inlined into the
    /// body that reads it, so the inputs are the same ones they were when this
    /// was written out in place. See *Render isolation, in practice*.
    private var mapSurface: some View {
        MapView(
            locationManager: appModel.locationManager,
            route: displayedRoute,
            routeStyle: routeStyle,
            highlight: highlight,
            walkHighlight: walkHighlight,
            routeShading: appModel.routeShading,
            recordingTrace: appModel.hikeRecorder.trace,
            sheetMetrics: sheetMetrics,
            base: activeBase,
            tileLayer: TileLayer.shown(isOn: showsHikingRoutes),
            hikingRouteSquares: appModel.hikingRouteSquares,
            mapController: mapController,
            drawnRouteTap: drawnRouteTap,
            locationAccessPrompt: mapControls.locationAccess,
            mapModes: mapControls.mapModes,
            photoCapture: photoCapture,
            photoPins: photoPins,
            placePins: appModel.placePins,
            trailMaker: appModel.trailMaker,
            recordingEntry: appModel.recordingEntry,
            activityCapsule: appModel.activityCapsule,
            community: appModel.community,
            searchCompleter: appModel.searchCompleter,
            libraryLines: appModel.libraryLines,
            walk: appModel.walkSession,
            junctionGuide: appModel.junctionGuide,
            countryOutlines: appModel.offlineCountries.outlines,
            routeTrim: appModel.routeTrim,
            weatherFocus: appModel.weatherFocus,
            // Keeps the credit line and the camera pill beside the landscape
            // panel instead of behind it.
            sidePanelInset: usesSidePanel ? MapSidePanelLayout.mapInset : 0
        )
            .equatable()
            .accessibilityIdentifier("trail-map")
            // The map fills the window. The weather
            // overlay belongs to the safe-area container above so its leading
            // edge agrees with the panel and the map's attribution guide.
            .ignoresSafeArea()
            .onAppear {
                restoreLastSelectedHike()
                claimMapTaps(mapModes: mapControls.mapModes, proPaywall: mapControls.proPaywall)
                photoPins.gallerySources = sheet.photoGallery.sources
                if AppLaunchEnvironment.usesLiveLocation {
                    appModel.locationManager.start()
                }
                // `isRunningTests`, not `isUITesting`: a hosted unit-test run
                // launches the app against the *real* on-disk store, so the
                // narrower flag would let a sweep delete a developer's tiles
                // and photos.
                //
                // `startupIssue` is the same argument for the same reason. A
                // launch on the in-memory fallback fetches zero hikes
                // *successfully*, so the "a failed fetch sweeps nothing" rule
                // never fires — the claim set is legitimately empty and every
                // photo past the grace period is deleted, permanently, even
                // though the persistent store may open again next launch.
                if !AppLaunchEnvironment.isRunningTests, appModel.startupIssue == nil {
                    appModel.trimTileCache(in: modelContext)
                    appModel.reclaimOrphanedPhotos(in: modelContext)
                    // After the trim, which reads the sidecars this deletes
                    // rows from — the ones it reads belong to hikes that are
                    // still here, and are never the ones swept.
                    appModel.reclaimOrphanedLocalStates(in: modelContext)
                    // The links of hikes deleted here that are still to be
                    // stopped, and unconfirmed links whose saves are over.
                    if let hikeLinks = appModel.hikeLinks {
                        let context = modelContext
                        Task { await hikeLinks.sweep(in: context) }
                    }
                }
            }
            // Last night's reading, put back after the first frame rather
            // than during app composition. It used to happen inside
            // ``WeatherManager``'s initializer, which put a JSON decode on the
            // main thread before anything was on screen — for a badge that has
            // nothing to draw against until a location fix arrives. See
            // ``WeatherManager/restoreLastReading()`` for why it is eager here
            // rather than lazy on the first focus.
            //
            // Unguarded by the test flags below it, because this is the launch
            // path working rather than a fixture: whichever of these tasks
            // runs first, the restore only claims a badge nothing else has.
            .task { appModel.weatherManager.restoreLastReading() }
            .task {
                if !AppLaunchEnvironment.isRunningTests {
                    await appModel.pollWeather()
                }
            }
            // Every hike's line, read off the main actor and kept current for
            // as long as the map is up — see ``LibraryLines``. At `.utility`,
            // which the reads inherit, so a long library does not compete
            // with the hiker's taps. Not for a hosted suite, whose host opens
            // the developer's own store.
            .task(priority: .utility) {
                if !AppLaunchEnvironment.isHostingTests {
                    await appModel.libraryLines.follow(in: modelContext.container)
                }
            }
            .task { await importRequestedGPXFixture() }
            .task { await seedRequestedLaunchFixtures() }
            // Up in a narrow window and nowhere else: in a wide one the
            // contents are in ``MapSidePanel`` and there is no sheet. Whether
            // it is up is read by the modifier and not here — see
            // `MapSheetPresenter.swift` — and it stays down until the window's
            // shape is known, so a launch straight into a wide window never
            // presents it.
            .presentsMapSheet(sheet) {
                mapSheet(
                    onSheetTopChange: { topY in
                        // Read when the sheet reports, not when this body runs:
                        // a drag reports at display rate, and this closure is
                        // called from a geometry change rather than evaluated
                        // here, so `isAtMiddleDetent` is not an input of this
                        // view.
                        sheetMetrics.report(topY: topY, atMiddleDetent: sheet.isAtMiddleDetent)
                    },
                    // The sheet settled at a new detent: let the map measure
                    // where the middle one rests, so the "my location" button
                    // knows how far it may follow the sheet up.
                    //
                    // Reported by the sheet rather than watched from here.
                    // Watching it would make the detent an input of this body
                    // again — and this view draws a map that does not move when
                    // the sheet does, which is the whole reason `SheetMetrics`
                    // exists.
                    onSheetDetentCommitted: { atMiddle in
                        sheetMetrics.detentCommitted(toMiddle: atMiddle)
                    }
                )
                    .presentationDetents(SheetPresentation.detents, selection: sheet.detentBinding)
                    .presentationBackgroundInteraction(.enabled(upThrough: .medium))
                    // Keep the system's adaptive sheet glass rather than
                    // replacing it with a separate clear-glass surface.
                    #if os(visionOS)
                    .presentationBackground(Color.clear)
                    #endif
                    .presentationDragIndicator(.visible)
                    .interactiveDismissDisabled()
                    // On the sheet and not on the panel, which is no
                    // presentation: the window's bars stay the system's.
                    .horizontalSheetToolbar()
            }
            .onOpenURL { url in openInboundURL(url) }
            // Navigation asked for from outside the view tree: an intent or
            // the record button asking for a hike, the maker's pill, the
            // camera pill's *Add Place*, a recording or a walk ending. Read
            // as events rather than observed as tokens — see ``EventFeed`` —
            // in one task — see ``RootNavigationRequest``.
            .task { await readNavigationRequests() }
            // What a recording and a walk feel like, on whatever screen is
            // up — see ``ActivityHaptics``.
            .background { ActivityHaptics(recorder: appModel.hikeRecorder, walk: appModel.walkSession) }
            // The pill posts a token; flipping the presentation flags is this
            // view's job because it owns `photoPresentation`. The pickers and
            // the alerts that report what they couldn't do both hang off
            // `mapSheet()` above — a modal attached beside a sheet that is
            // never dismissed is never presented at all.
            .onChange(of: photoCapture.cameraRequest) { _, _ in
                Task { await presentCamera() }
            }
            .onChange(of: photoCapture.libraryRequest) { _, _ in
                photoPresentation.pickedPhotos = []
                photoPresentation.showLibraryPicker = true
            }
            // Re-points map styling, auto-save and background route matching
            // at the new selection. A recording draft still styles its route;
            // `OpenHikesModel` filters it out of the rest.
            .onChange(of: selectedHikeState) { _, _ in
                importSelectionGate.invalidate()
                // First, so the line is being read, and then projected, off
                // the main actor before anything else here spends its time.
                // Auto-save, the colours and the widget below are handed the
                // same read — see ``SelectedLine``.
                displayedRouteCoordinateCache.prepare(for: selectedHike, from: appModel.selectedLine)
                // A covered stretch belongs to the route it was drawn over.
                walkHighlight.clear()
                // Hands the map the new route's appearance, and re-points the
                // tracking that keeps it current, without this body ever
                // reading either value — a change handler is not a body pass,
                // so nothing here becomes a dependency of this view.
                routeStyle.follow(selectedHike)
                appModel.selectedHikeDidChange(to: selectedHike)
            }
            // Switching to (or away from) the system base map turns the tile
            // pipeline off (or back on) for whatever is already selected.
            // Without this, picking Apple Maps would leave auto-save running
            // for a map that draws no tiles, and picking a tile source back
            // again would leave it off until the selection changed.
            .onChange(of: tileProviderID) { _, _ in
                appModel.tileProviderDidChange(selectedHike: selectedHike)
            }
            .onChange(of: currentRecordingHikeID) { _, id in
                importSelectionGate.invalidate()
                guard let id,
                      let hike = appModel.hikeRecorder.currentHike,
                      hike.id == id else { return }
                selectedHike = hike
                highlight.move(to: nil)
            }
            // Which place the weather badge is about — see ``WeatherFocus``.
            // `trail:` is read here, by this body, as any modifier's
            // arguments are. `isRecording` is called by the modifier's own
            // body, because it reads the recorder's phase, and `hiker` only
            // when `isRecording` is true as the view appears or turns true.
            .weatherFocus(
                appModel.weatherFocus,
                trail: selectedTrailSubject,
                isRecording: { appModel.hikeRecorder.isActive },
                hiker: {
                    appModel.locationManager.coordinate
                        ?? appModel.locationManager.lastMove?.coordinate
                }
            )
    }

    /// Restores an active recording draft when recovery has already found it;
    /// otherwise restores the last selected finished hike across launches.
    ///
    /// The stored-selection half is skipped while any test bundle is running:
    /// restoring a selection publishes a widget payload into the App Group and
    /// reloads the widget's timelines, underneath suites whose whole subject is
    /// that one file. The guard itself is in
    /// ``OpenHikesModel/restoreLastSelectedHike(in:)``; see
    /// ``AppLaunchEnvironment``.
    private func restoreLastSelectedHike() {
        if let recordingHike = appModel.hikeRecorder.currentHike {
            selectedHike = recordingHike
            highlight.move(to: nil)
            sheet.makeRoomForTheMap()
            return
        }
        guard selectedHike == nil else { return }
        selectedHike = appModel.restoreLastSelectedHike(in: modelContext)
        // A restored selection draws its route, and drawing a route frames it
        // against the map that is not behind the sheet — which is only the
        // right framing if the sheet is where the framing assumes. Launch is
        // the one place those two could disagree: the sheet starts at its
        // compact detent, so a route fitted for a middle-detent sheet would
        // land in the top of the screen with the bottom half empty. Every
        // other route this app draws is drawn by something that has already
        // asked for the same room. See ``SheetPresentation/makeRoomForTheMap()``.
        if selectedHike != nil { sheet.makeRoomForTheMap() }
    }
}

// MARK: - The primary surface

/// The sheet's contents and everything presented over them, kept out of the
/// view's own body so `type_body_length` measures the screen rather than the
/// plumbing — the same move the import helpers below made. Same file, so
/// these still reach the view's `private` state.
extension OpenHikesView {
    /// The app's primary surface, built once for both shapes it is drawn in.
    ///
    /// The two callbacks are the whole difference: a side panel does not move,
    /// rests at no detent, and has nothing to report to ``SheetMetrics``.
    ///
    /// The camera, the library picker and what the map's own controls open
    /// are attached here rather than beside the presentation, for the reason the
    /// repository instructions give under *Present modals from inside the
    /// sheet's contents*: a view
    /// can only have one modal up at a time, and in portrait this sheet is
    /// never taken down, so a picker attached alongside it is never presented
    /// at all. In landscape there is no sheet and the panel is an ordinary
    /// overlay — attaching them to the contents is what keeps one answer right
    /// in both shapes. Same reason the GPX importer hangs off ``MapSheet``.
    private func mapSheet(
        onSheetTopChange: @escaping (CGFloat) -> Void = { _ in /* no-op default */ },
        onSheetDetentCommitted: @escaping (Bool) -> Void = { _ in /* no-op default */ }
    ) -> some View {
        MapSheet(
            selectedHike: $selectedHike,
            presentation: sheet,
            highlight: highlight,
            walkHighlight: walkHighlight,
            mapController: mapController,
            photoCapture: photoCapture,
            photoPins: photoPins,
            placePins: appModel.placePins,
            trailMaker: appModel.trailMaker,
            onImportGPX: importGPX,
            onImportFailed: { importReport.failure = .file(.unreadable) },
            onSearchFailed: { failure in searchFailure = failure },
            onHikeDeletionRefused: { hikeDeletionRefused = true },
            onSheetTopChange: onSheetTopChange,
            onSheetDetentCommitted: onSheetDetentCommitted
        )
            // Rebuilt only when it is handed something new — see
            // `MapSheet+Equatable.swift` for what that saves a push.
            .equatable()
            .photoCapturePickers(
                $photoPresentation,
                onCaptured: attachCapturedPhoto,
                onPicked: attachPickedPhotos
            )
            .mapControlModals(mapControls, model: appModel)
            .gpxTrackChoice(gpxTrackChoice)
            .mapScreenAlerts(
                importReport: $importReport,
                searchFailure: $searchFailure,
                startupIssue: showingStorageStartupIssue,
                photoCapture: $photoPresentation,
                refusals: MapScreenRefusals(
                    walkEnd: Bindable(appModel.recordingEntry).walkEndRefused,
                    hikeDeletion: $hikeDeletionRefused
                )
            )
            .trailDraftPhotoCopyAlert(appModel.trailMaker.photos.photoCopy)
            // Outside everything presented from here, so the questions above
            // can put an open photograph away — see
            // ``SwiftUICore/View/photoGalleryGivesWay(while:)``.
            .environment(\.photoGallery, sheet.photoGallery)
    }
}

// MARK: - Navigation requests

/// The reader of the ``EventFeed``s that ask this view to navigate.
///
/// The loop outlives the body pass that started it, and that is safe only
/// because everything the handlers read is `@State` or an environment object
/// — storage that is shared, not a value copied into this struct when the task
/// began.
private extension OpenHikesView {
    /// Every request, in one loop and in the order it was sent — see
    /// ``RootNavigationRequest``.
    ///
    /// An intent's hike, or the record button's recording, goes to the same
    /// router the widget's taps go through rather than a second way in — see
    /// ``HikeOpenRequests``. The maker's pill shares the camera's slot, and
    /// its push belongs here because this view owns the sheet's navigation
    /// stack.
    ///
    /// The capsule follows this view's sheet from here, before anything is
    /// read, for as long as this view reads what the activities end with: it
    /// stands down on the activity's own screen, which only the sheet's path
    /// can say is in front.
    func readNavigationRequests() async {
        appModel.activityCapsule.follow(sheet)
        await RootNavigationRequest.read { requests in
            [
                appModel.hikeOpenRequests.links(into: requests) { .hike($0) },
                appModel.trailMaker.openRequests(into: requests, as: .maker),
                photoCapture.placeRequests(into: requests, as: .place),
                appModel.activityEndings.events(into: requests) { .ending($0) },
                sceneDelegate?.quickActions.actions(into: requests) { .quickAction($0) },
            ].compactMap(\.self)
        } handle: { request in
            switch request {
            case .hike(let url): openInboundURL(url)
            case .maker: openMaker()
            case .place: openPlaceAdder()
            case .ending(let ending): end(ending)
            case .quickAction(.recordHike):
                mapControls.clearMap(then: appModel.recordingEntry.requestFromHomeScreen)
            }
        }
    }

    /// A Stop or an End, from the activity's bar or from its capsule on the
    /// map — see ``ActivityEnding``. A saved recording opens its hike, a
    /// discarded one takes its screen and its selection with it, and a walk
    /// kept opens its summary over its trail's screen.
    func end(_ ending: ActivityEnding) {
        switch ending {
        case let .recordingSaved(hikeID): openHike(id: hikeID)
        case let .recordingDiscarded(hikeID):
            // The selection first and the path last, in one write — see
            // ``SheetPresentation/path``.
            var path = sheet.path
            if SheetRoute.removeDiscardedRecording(hikeID, selectedHike: &selectedHike, from: &path) {
                highlight.move(to: nil)
            }
            sheet.path = path
        case let .walkKept(hikeID, walkID): openHike(id: hikeID, showingWalk: walkID)
        }
    }

    /// Assigned rather than appended — the maker is only ever offered when
    /// nothing is pushed, so there is nothing to push it onto, and an
    /// assignment cannot stack a second copy behind a double tap.
    func openMaker() {
        // The map is the maker's canvas, and a hike left selected would still
        // be drawn across it. Let go of it rather than hide it: a new trail is
        // not about the old one, and a saved drawing selects itself anyway —
        // see `showSavedHike`.
        selectedHike = nil
        // The compact detent is only tall enough for the search field, and
        // `.large` covers the map the maker is drawn on. See
        // ``SheetPresentation/makeRoomForTheMap()``.
        sheet.makeRoomForTheMap()
        // The path last — see ``SheetPresentation/path``, which this is the
        // measurement behind.
        sheet.path = [.trailDraft]
    }
}

// MARK: - Inbound URLs

/// What the system hands the app: a file to import, or a widget tap. Held
/// apart from the view's body for length, and because none of it draws.
private extension OpenHikesView {
    /// Routes a URL the system hands the app.
    ///
    /// Two unrelated things arrive here now that OpenHikes declares the GPX
    /// document type: a file opened from Files, AirDrop or a share sheet, and
    /// a widget tap. A file URL is never a widget link, so the split is on
    /// that rather than on a scheme this app doesn't own.
    private func openInboundURL(_ url: URL) {
        // Either one is a screen to look at, or a question about a file, and
        // an open photograph lies over both.
        sheet.photoGallery.close(.givingWay)
        if url.isFileURL {
            openImportedFile(url)
        } else {
            openWidgetLink(url)
        }
    }

    /// Imports a file the system opened the app for, then discards it if it
    /// arrived as a copy. Unlike the document picker's file, this one may be
    /// the app's to clean up — see ``GPXInbox``.
    ///
    /// The copy goes when the file became a hike *and* when it never could:
    /// one that couldn't parse still won't on the next launch, and leaving it
    /// behind only hides it in a directory nothing else reads. The exception
    /// is a save the store refused, where this copy is the only source the app
    /// controls and the file itself was never the problem — see
    /// ``HikeImportOutcome/discardsSourceCopy``.
    private func openImportedFile(_ url: URL) {
        Task {
            let outcome = await performImport(from: url)
            if outcome.discardsSourceCopy {
                await GPXInbox.discardCopy(at: url)
            }
        }
    }

    /// Handles a widget tap, opening either the live recording or a hike.
    /// The Live Activity's Stop opens the recording too, and asks what its
    /// bar's Stop asks — see ``TrailWidgetDeepLink/stopRecordingURL()``.
    ///
    /// A hike whose detail view is already on screen is left alone — coming
    /// back to the app you were already looking at shouldn't reshuffle it.
    /// Otherwise the hike is selected (drawing its route on the map) and
    /// pushed, replacing rather than stacking onto whatever was open, since
    /// the widget is a jump to one trail and not a step in a journey.
    private func openWidgetLink(_ url: URL) {
        guard let destination = TrailWidgetDeepLink.destination(from: url) else { return }
        switch destination {
        case .recording, .stopRecording:
            guard appModel.hikeRecorder.hasScreenToShow else { return }
            openRecordingScreen(selecting: appModel.hikeRecorder.currentHike)
            if destination == .stopRecording { Task { await appModel.recordingStop.ask() } }
        case .hike(let id): openHike(id: id)
        }
    }

    /// - Parameter walkID: A walk of the hike's to open over its screen: one
    ///   just ended, whose summary the bar's End has always pushed.
    private func openHike(id: UUID, showingWalk walkID: UUID? = nil) {
        let walk = walkID.flatMap { walkID in
            try? modelContext.fetch(FetchDescriptor<HikeWalk>(predicate: #Predicate { $0.id == walkID })).first
        }
        if case let .hike(current)? = sheet.path.last, current.id == id {
            if let walk { sheet.path.append(.walk(walk)) }
            return
        }

        let descriptor = FetchDescriptor<Hike>(predicate: #Predicate { $0.id == id })
        // A hike deleted while the widget still showed it: open the app and
        // leave the user on the search page rather than acting on a ghost.
        guard let hike = try? modelContext.fetch(descriptor).first else { return }

        if hike.belongsToActiveRecording(
            currentHikeID: currentRecordingHikeID
        ), appModel.hikeRecorder.isActive {
            openRecordingScreen(selecting: hike)
            return
        }

        // Clearing the query drops the search results the sheet would
        // otherwise still be showing over the detail view.
        sheet.searchText = ""
        selectedHike = hike
        // The compact detent is only tall enough for the search field, so a
        // push there would arrive off-screen.
        sheet.makeRoomForTheMap()
        // The path last — see ``SheetPresentation/path``.
        sheet.path = [.hike(hike)] + (walk.map { [.walk($0)] } ?? [])
    }

    /// The recording's screen, with `hike` selected when there is one.
    private func openRecordingScreen(selecting hike: Hike?) {
        sheet.searchText = ""
        let path = SheetRoute.openRecording(hike: hike, selectedHike: &selectedHike)
        highlight.move(to: nil)
        sheet.makeRoomForTheMap()
        // The path last — see ``SheetPresentation/path``.
        sheet.path = path
    }
}

// MARK: - Launch fixtures

/// The bundled stand-ins a UI-testing launch can ask for, held apart from the
/// view's own body: none of it draws anything, and none of it exists in a
/// shipping build. Internal rather than private so the import in
/// `OpenHikesView+GPXImport.swift` can hand its hike to them.
extension OpenHikesView {
    /// Gives the imported hike the photos a walk would have come home with.
    ///
    /// After the import rather than inside it, because the selection race
    /// `performImport` arbitrates is about which hike owns the map — a hike
    /// that lost it still persisted, and is still the one to photograph. Which
    /// is why the hike is passed in: reading the selection here would
    /// photograph whatever won that race, and on a launch where the import
    /// lost it there is nothing selected to photograph at all.
    func seedRequestedPhotos(for hike: Hike?) async {
        #if DEBUG
        guard let hike else { return }
        await SeededPhotoFixture.attach(AppLaunchEnvironment.seededPhotos, to: hike)
        #endif
    }

    /// Gives the imported hike the walks a hiker would have come home with,
    /// so the History segment and the summary can be checked in seconds
    /// rather than after a simulated stroll. Mirrors ``seedRequestedPhotos``.
    func seedRequestedWalks(for hike: Hike?) {
        #if DEBUG
        guard let name = AppLaunchEnvironment.seededWalkFixtureName, let hike else { return }
        SeededWalkFixture.attach(named: name, to: hike, in: modelContext, session: appModel.walkSession)
        #endif
    }

    /// The launch fixtures that belong to no imported hike: a library of bare
    /// hikes or of trails side by side, a weather reading and a recording
    /// under way.
    ///
    /// Separate from the GPX task because none of them depends on an import
    /// having happened, and making them wait on a fixture they do not use
    /// would tie two unrelated scenarios together.
    func seedRequestedLaunchFixtures() async {
        #if DEBUG
        // First, so a scenario that also imports a GPX gets the imported hike
        // *above* these: it is the newest, and the list is newest-first.
        SeededLibraryFixture.seed(
            count: AppLaunchEnvironment.seededLibraryHikeCount,
            in: modelContext
        )
        if AppLaunchEnvironment.seedsNearbyTrails {
            SeededLibraryFixture.seedNearbyTrails(in: modelContext)
        }
        if AppLaunchEnvironment.stubsWeather {
            appModel.weatherManager.applyUITestSnapshot()
        }
        await seedRequestedRecording()
        #endif
    }

    #if DEBUG
    /// Leaves the journal a recording under way would have, and hands it to
    /// the recorder's own recovery — which a UI-testing launch otherwise
    /// skips, since its recorder is built without automatic recovery. See
    /// ``SeededRecordingFixture``.
    private func seedRequestedRecording() async {
        guard let name = AppLaunchEnvironment.seededRecordingFixtureName,
              let directory = AppLaunchEnvironment.recordingJournalDirectory(),
              await SeededRecordingFixture.write(fixture: name, into: directory) else { return }
        await appModel.hikeRecorder.recoverOpenSession(automaticallyResume: true)
    }
    #endif
}

private struct SelectedHikeState: Equatable {
    let id: UUID
    let isRecording: Bool
    let isRecorderOwned: Bool
}

private extension OpenHikesView {
    /// Whether this launch is on temporary storage. The alert's dismissal
    /// clears the model's own issue rather than a second flag the two could
    /// disagree on — ``Binding/isPresent()``, as for the two failures
    /// ``MapScreenAlerts`` owns a value for.
    var showingStorageStartupIssue: Binding<Bool> {
        Bindable(appModel).startupIssue.isPresent()
    }
}

/// Whether an import that was started a moment ago is still allowed to take
/// over the map and the sheet by the time it finishes parsing.
///
/// A navigation move needs no explicit invalidation: a token carries the
/// destination it was taken at, and ``permits(token:selectedHikeID:path:currentRecordingHikeID:recordingPresented:)``
/// compares it against where the sheet is now. ``invalidate()`` is for the
/// things a path can't answer — the selection changing under the import, and a
/// recording claiming it.
struct ImportSelectionGate {
    struct Token: Equatable {
        let revision: UInt64
        let selectedHikeID: UUID?
        let destination: Destination
    }

    enum Destination: Equatable {
        case root
        case recording
        /// The trail maker. Its own case rather than folded into ``root`` for
        /// the reason ``communityHike(_:)`` has one: a hiker part way through
        /// drawing a line must not have the map's selection — and the route
        /// drawn on it — replaced by a GPX arriving from Files.
        case trailDraft
        /// The library's totals. Its own case so an import finishing while
        /// they are open does not pull the screen out from under them.
        case totals
        /// *Offline Maps*, for the reason ``totals`` has a case.
        case offlineCountries
        case hike(UUID)
        /// A published hike's preview, keyed by its listing.
        ///
        /// Its own case rather than folded into ``root``, because an import
        /// that finishes while one is open must not take the map: the hiker
        /// is looking at somebody else's trail and deciding whether to keep
        /// it, and a GPX arriving from Files is a different hike entirely.
        /// Folding it into `.root` would make the gate say the screen never
        /// changed.
        case communityHike(String)
        /// A submission being reviewed, keyed by its queue entry.
        ///
        /// Its own case for the reason above, sharpened: a reviewer is part
        /// way through deciding whether a stranger's hike goes in front of
        /// everybody, and an arriving GPX must not pull the screen out from
        /// under that. Distinct from ``communityHike(_:)`` because the two
        /// names come from different record types and mean different things,
        /// even though no two of them would ever collide.
        case pendingSubmission(String)
        /// A Wikimedia Commons photograph's screen, keyed by its Commons page.
        /// Its own case for the reason ``communityHike(_:)`` has one: the
        /// hiker is deciding whether to plan a walk to it.
        case commonsPhoto(URL)
        /// A group of them as a grid, keyed by their pages: apart from the
        /// photograph a tile opens over it, so that push is a move too.
        case commonsPhotos([URL])
    }

    private(set) var revision: UInt64 = 0

    func token(
        selectedHikeID: UUID?,
        path: [SheetRoute]
    ) -> Token {
        Token(
            revision: revision,
            selectedHikeID: selectedHikeID,
            destination: destination(for: path)
        )
    }

    mutating func invalidate() {
        revision &+= 1
    }

    func permits(
        token: Token,
        selectedHikeID: UUID?,
        path: [SheetRoute],
        currentRecordingHikeID: UUID?,
        recordingPresented: Bool
    ) -> Bool {
        token.revision == revision
            && token.selectedHikeID == selectedHikeID
            && token.destination == destination(for: path)
            && currentRecordingHikeID == nil
            && !recordingPresented
    }
}

#Preview {
    let container: ModelContainer
    do {
        container = try ModelContainer.openHikes(isStoredInMemoryOnly: true)
    } catch {
        preconditionFailure("Failed to create preview container: \(error)")
    }
    let model = OpenHikesModel(
        container: container,
        backgroundTracker: BackgroundTrailTracker(container: container),
        autoSaveController: AutoSaveController(),
        hikeRecorder: HikeRecorder(
            container: container,
            journalDirectory: FileManager.default.temporaryDirectory
                .appendingPathComponent("recording-preview", isDirectory: true),
            automaticallyRecovers: false
        ),
        locationManager: LocationManager(),
        // Inert for the reason the location source below is dormant: a
        // preview must not reach anything outside itself — here, the App
        // Group the hiker's own widget reads.
        weatherManager: WeatherManager(widgetPublisher: .inert)
    )
    return OpenHikesView()
        .environment(model)
        .modelContainer(container)
}

// MARK: - Add Place

// In this file rather than beside the photo handlers, because the map's
// controller is private to it.
private extension OpenHikesView {
    /// Opens *Add Place* at the spot the pill resolved, with a pin standing
    /// there and the map on it.
    ///
    /// The spot is read at the tap, as a photograph's is at the shutter: the
    /// live match while auto-follow has one, otherwise wherever the elevation
    /// graph's tracker is — see
    /// ``PhotoTrailAnchor/placeCoordinate(profile:live:scrubbed:)``. The
    /// sheet goes to its middle detent, because that is the height the map
    /// frames the pin above — see ``SheetPresentation/makeRoomForTheMap()``. The map
    /// moves itself onto the spot when the form's pin appears — see
    /// `MapPlacePlacement.swift`.
    func openPlaceAdder() {
        guard let spot = photoCapture.placeSpot() else { return }
        sheet.makeRoomForTheMap()
        // The path last — see ``SheetPresentation/path``.
        sheet.path.append(.newPlace(spot.hike, HikePlaceSpot(spot.coordinate)))
    }
}
