//
//  MapSheet.swift
//  OpenHikes
//
//  Apple Maps–style persistent bottom sheet. Starts with a search field,
//  and surfaces a Hikes section once expanded past the compact detent.
//

import MapKit
import OpenHikesData
import SwiftData
import SwiftUI
import UniformTypeIdentifiers

struct MapSheet: View {
    private static let topPadding: CGFloat = 18
    /// How close the search field and the settings button have to come before
    /// their glass merges. Slightly under the 10pt gap between them, so they
    /// stay two shapes at rest and blend as the layout tightens.
    private static let chromeGlassSpacing: CGFloat = 8

    @Binding var selectedHike: Hike?
    /// Where the sheet rests and what is pushed into it. Owned by
    /// `OpenHikesView` rather than this view, so a widget tap can push a hike's
    /// detail view from outside the sheet and so the detent picker can be
    /// attached out there — but handed over by reference, so a push that
    /// changes neither the resting height nor whether anything is pushed at all
    /// re-evaluates neither that view nor this one. The path is typed as
    /// `[SheetRoute]` (not `NavigationPath`) because the caller has to be able
    /// to ask what's already on screen before deciding to navigate —
    /// `NavigationPath` can be appended to but never read back.
    var presentation: SheetPresentation

    /// What is typed in the field below, which lives on ``presentation``
    /// rather than here or in `OpenHikesView`.
    ///
    /// It was `@State` out there, handed down as a `@Binding`, and `@State`
    /// invalidates the view that declares it whether or not that view's body
    /// reads the value — so every keystroke re-evaluated the root view: the
    /// map, the side panel, the three alerts and the six `onChange` handlers
    /// attached alongside them. None of that draws a character of it. See
    /// ``SheetPresentation/searchText`` for why it is stored raw there when
    /// the path and the detent are not.
    ///
    /// Forwarded rather than read at each site so this view keeps writing the
    /// text the way it always did — clearing it on a tapped hike, filling it
    /// from a tapped completion — and `nonmutating` because the storage is a
    /// reference this struct merely points at.
    ///
    /// Never read in ``body``, nor in anything inlined into it: a read there
    /// would make every keystroke a pass of the navigation stack. The field
    /// and the hikes list read it in views of their own, ``MapSearchField``
    /// and ``MapSearchQuery``; this is for the actions, which read it when
    /// they run.
    private var searchText: String {
        get { presentation.searchText }
        nonmutating set { presentation.searchText = newValue }
    }

    var highlight: RouteHighlight
    /// Handed down so a walk's summary can draw what it covered on the map.
    /// See ``WalkHighlight``.
    var walkHighlight: WalkHighlight
    var mapController: MapController
    /// Handed down so a pushed screen can offer the map's camera pill, and
    /// taken away again when it goes. See ``PhotoCaptureController``.
    var photoCapture: PhotoCaptureController
    /// Handed down so a pushed hike can draw its photos on the map, and a
    /// tapped pin can open the gallery. See ``PhotoMapPinController``.
    var photoPins: PhotoMapPinController
    /// Handed down so a pushed hike can draw its marked places on the map, and
    /// taken away again when it goes. See ``TrailPlacePinController``.
    var placePins: TrailPlacePinController
    /// Handed down so the maker's screen can rename, cancel and save the draft
    /// the map is drawing, and so this view can tell it when it is on top. See
    /// ``TrailDraftController``.
    var trailMaker: TrailDraftController

    var onImportGPX: ([URL]) -> Void = { _ in /* no-op default */ }
    /// The document picker failed to produce a file at all.
    var onImportFailed: () -> Void = { /* no-op default */ }
    /// A place search reached MapKit and came back with an error.
    var onSearchFailed: (SearchFailure) -> Void = { _ in /* no-op default */ }
    /// The store refused a hike's deletion from the list, and put it all back.
    var onHikeDeletionRefused: () -> Void = { /* no-op default */ }
    /// Reports the sheet's top edge (global Y) as it's dragged, so the map can
    /// keep the "my location" button riding just above the sheet.
    var onSheetTopChange: (CGFloat) -> Void = { _ in /* no-op default */ }
    /// Reports the sheet coming to rest at (or leaving) its middle detent,
    /// which is the only one the map learns a resting height for.
    var onSheetDetentCommitted: (Bool) -> Void = { _ in /* no-op default */ }

    /// Internal rather than private so the reviewer's two destinations, in
    /// `MapSheet+Review.swift`, can reach the transport and the queue.
    @Environment(OpenHikesModel.self) var appModel
    @FocusState private var searchFocused: Bool
    @State private var showImporter = false
    @State private var showSettings = false
    /// The hike whose takedown request is up, offered from the delete dialog.
    ///
    /// Held here rather than in ``MapSheetHikes`` because the form has to
    /// outlive the dialog that offered it: a `confirmationDialog` dismisses
    /// itself the moment a button is tapped, and a sheet presented from the
    /// view that dialog belongs to would be torn down with it.
    @State private var withdrawingHike: Hike?
    @State private var searchTask: Task<Void, Never>?

    /// Autocomplete for the search field. Owned by the model rather than held
    /// here, because the map is what tells it where the hiker is looking —
    /// see ``SearchCompleter/regionDidSettle(_:)``.
    private var completer: SearchCompleter {
        appModel.searchCompleter
    }

    private var autoSave: AutoSaveController {
        appModel.autoSaveController
    }

    /// Internal rather than private so *Places Nearby*, in
    /// `MapSheet+Places.swift`, can read the walk it frames.
    var hikeRecorder: HikeRecorder {
        appModel.hikeRecorder
    }

    var body: some View {
        // Deliberately reads no `Hike`, and no `path` or `detent` either. This
        // body is the `NavigationStack` the hike detail view — with its
        // touch-frequency tint and width sliders — is pushed into, and
        // `MapSheetHikes` holds the `@Query`, which has no per-property
        // granularity; keeping both out of here is what stops a slider drag,
        // and a push two screens deep, re-evaluating the search field and the
        // navigation stack. The three flags below are coarse on purpose — see
        // ``SheetPresentation``.
        NavigationStack(path: presentation.pathBinding) {
            VStack(spacing: 0) {
                searchChrome
                // The query is read in a view of its own, so a keystroke is
                // never an input of this body — see ``MapSearchQuery``.
                MapSearchQuery(presentation: presentation) { query in
                    MapSheetHikes(
                        searchText: query,
                        isSearchFocused: searchFocused,
                        isCompact: presentation.isCompact,
                        completer: completer,
                        recorder: hikeRecorder,
                        walkSession: appModel.walkSession,
                        community: appModel.community,
                        review: appModel.communityReview,
                        settings: appModel.storedSettings,
                        history: presentation.history,
                        selectedHike: selectedHike,
                        onOpen: open,
                        onSelectResult: select,
                        onSelectCompletion: select,
                        onSubmitQuery: performSearch,
                        onSelectListing: select,
                        onSelectPending: { presentation.path.append(.pendingSubmission($0)) },
                        onSelectPendingPhotos: { presentation.path.append(.pendingPhotos($0)) },
                        onOpenTotals: { presentation.path.append(.totals) },
                        onOpenWalk: openWalk,
                        onDelete: delete,
                        onWithdraw: { withdrawingHike = $0 },
                        onImport: presentImporter
                    )
                        // The list of every hike, rebuilt only when one of the
                        // values above actually differs. Without this it is rebuilt
                        // whenever this body runs, because the action closures are
                        // new objects every pass — which made a photo tap three
                        // screens away redraw every row on the map screen.
                        .equatable()
                }
            }
            // The root on the panel's glass too. A sheet's root is clear
            // without asking, but ``MapSidePanel`` is no presentation, so
            // there the stack drew its opaque system background under the
            // search field and both lists: a white slab beside the map, and
            // glass again on every screen pushed over it.
            .containerBackground(.clear, for: .navigation)
            // The root of the stack, for the side panel's height — see
            // ``SidePanelFit``.
            .sidePanelScreen(depth: 0)
            .navigationDestination(for: SheetRoute.self, destination: pushedScreen)
            #if os(iOS)
            // The sheet's own screen has no navigation bar: the search field
            // and the settings button are its chrome, and they are drawn at
            // the top of the sheet rather than under a bar.
            //
            // Said outright rather than left to be inferred from "this view
            // sets no title". The inferred answer is right until a pushed
            // screen that *does* set one is popped programmatically — a
            // discarded recording, which pops from inside its confirmation
            // dialog's own dismissal — and then the bar the pushed screen
            // brought stays behind, 54 points of empty glass above the search
            // field. Pushing anything else and coming back cleared it, which
            // is what made it look like padding that came and went. An
            // explicit hidden bar is a preference the root re-asserts every
            // time it is shown, so the pop has something to restore *to*
            // rather than an absence to infer from.
            .toolbar(.hidden, for: .navigationBar)
            // Set the title mode at the stack level so it's resolved before
            // any push — avoids the large-title bar expanding/flicking in.
            .navigationBarTitleDisplayMode(.inline)
            #endif
        }
        .accessibilityIdentifier("map-sheet")
        // Presented from inside the sheet so it isn't blocked by the sheet's
        // own presentation context.
        .gpxFileImporter(isPresented: $showImporter, onImport: onImportGPX, onFailed: onImportFailed)
        // Presented from here rather than from the row that offered it, for
        // the reason ``withdrawingHike`` gives: the dialog is already gone by
        // the time this opens.
        .sheet(item: $withdrawingHike) { hike in
            if let withdrawal = CommunityWithdrawal(hike: hike) {
                CommunityWithdrawalSheet(withdrawal: withdrawal)
            }
        }
        // Also presented from inside the sheet so it layers above it.
        .sheet(isPresented: $showSettings) {
            SettingsView(
                autoSave: appModel.autoSaveController,
                backgroundTracker: appModel.backgroundTracker,
                locationManager: appModel.locationManager,
                blocks: appModel.communityBlocks,
                cloudSync: appModel.cloudSync,
                entitlement: appModel.entitlement
            )
            .closesToClearTheMap()
        }
        // Focusing the search field expands the sheet to full height.
        //
        // And asks the words still in it again, should the map have moved
        // since they were asked: the routes from OpenStreetMap are found
        // around the map, so the matches standing are the last area's. Over
        // the same map this asks nothing — see
        // ``CommunityBrowser/search(matching:)``. The text is read in the
        // action, which no body evaluates, so this body still never reads it
        // (see ``MapSearchQuery``).
        .onChange(of: searchFocused) { _, focused in
            if focused {
                withAnimation { presentation.detent = .large }
                appModel.community.search(matching: presentation.searchText)
            }
        }
        // Collapsing below full height (e.g. dragging to medium) drops focus.
        //
        // The flag rather than the detent itself: this only ever asks whether
        // the sheet is still at `.large`, and reading the detent here would put
        // every drag that settles somewhere new through this body.
        .onChange(of: presentation.isFullHeight) { _, isFullHeight in
            if !isFullHeight {
                searchFocused = false
            }
        }
        // Whether anything is pushed, and whether the maker is, told to the
        // map's controllers — from a modifier of their own so this body never
        // reads either flag. See ``PushedScreenReport``.
        .modifier(PushedScreenReport(
            presentation: presentation,
            photoCapture: photoCapture,
            photoPins: photoPins,
            placePins: placePins,
            trailMaker: trailMaker
        ))
        // Track the sheet's top edge continuously (including during interactive
        // drags) and hand it to the map so it can position the location button.
        .onTopEdgeChange(perform: onSheetTopChange)
        .onChange(of: presentation.isAtMiddleDetent) { _, atMiddle in
            onSheetDetentCommitted(atMiddle)
        }
        .onDisappear {
            searchTask?.cancel()
            searchTask = nil
        }
    }

    /// The search field and the settings button, across the top of the root.
    ///
    /// One container for the two pieces of chrome side by side: they sample
    /// the map behind them once between them, and the field's capsule and the
    /// button's circle blend as the keyboard pushes them together rather than
    /// sliding past each other as two unrelated panes.
    private var searchChrome: some View {
        GlassStack(spacing: Self.chromeGlassSpacing) {
            HStack(spacing: 10) {
                searchField
                settingsButton
            }
        }
            .padding(.horizontal)
            .padding(.top, Self.topPadding)
    }

    /// The field itself is a view of its own, so typing re-runs it and not
    /// this body — see ``MapSearchField``.
    private var searchField: some View {
        MapSearchField(
            presentation: presentation,
            completer: completer,
            community: appModel.community,
            isFocused: $searchFocused,
            onSubmit: performSearch,
            onClear: clearSearch
        )
    }

    private func clearSearch() {
        searchTask?.cancel()
        searchTask = nil
        searchText = ""
    }

    /// Profile/settings entry point, sitting to the right of the search field —
    /// where Apple Maps puts its account button, but drawn as a gear because
    /// what it opens is Settings, not a profile.
    ///
    /// The circular glass here is the real button style rather than a glass
    /// background under a `.plain` button, so it picks up the press and
    /// morph response the style draws and the search field's chrome cannot.
    private var settingsButton: some View {
        Button {
            searchFocused = false
            showSettings = true
        } label: {
            Image(systemName: "gearshape")
                .font(.title2)
                .foregroundStyle(.secondary)
                .minimumTapTarget()
        }
        .glassButtonStyle()
        .buttonBorderShape(.circle)
        .accessibilityLabel("Profile and settings")
        .accessibilityIdentifier("settings-button")
    }

    /// The screens about the shared list rather than the library: a
    /// stranger's hike and the reviewer's two queue rows. The
    /// Commons photographs the list's search found are
    /// `MapSheet+CommonsPhotos.swift`'s.
    ///
    /// A switch of its own so the one above stays a list the linter allows —
    /// it passed the complexity limit when *Route Style* joined it.
    @ViewBuilder
    private func communityDestination(for route: SheetRoute) -> some View {
        switch route {
        case let .communityHike(listing):
            communityHikeDestination(listing)
        case let .pendingSubmission(pending):
            pendingSubmissionDestination(pending)
        case let .pendingPhotos(pending):
            pendingPhotosDestination(pending)
        case .commonsPhoto, .commonsPhotos, .hike, .newPlace, .place, .placesAround, .offlineCountries,
            .placesNearby, .recording, .routeEdit, .routeStyle, .totals, .trailDraft, .walk:
            EmptyView()
        }
    }

    /// Somebody else's hike, or nothing at all on a launch that must not reach
    /// CloudKit — see ``OpenHikesModel/makeCommunityTransport(retryDeadline:)``.
    ///
    /// Its own method rather than a case body: it is the only destination that
    /// takes two closures, and folding them into the switch pushed the
    /// surrounding function past what the linter allows.
    @ViewBuilder
    private func communityHikeDestination(_ listing: CommunityListing) -> some View {
        if let transport = appModel.communityTransport {
            CommunityHikeView(
                // The visit to this listing, kept until the route is popped,
                // so the screen a turn of the phone builds in the other host
                // is the same visit — see ``CommunityPreviewSession``.
                session: presentation.communityPreview(of: listing),
                transport: transport,
                blockList: appModel.communityBlocks,
                // Written by the screen, never read by it: it is what puts
                // this hike's real route on the map behind the sheet — see
                // ``CommunityHikeView``'s `browser`.
                browser: appModel.community,
                // Read for one thing: whether to offer *Take Down*. See
                // ``CommunityReviewQueue/isReviewer``.
                review: appModel.communityReview,
                // `open` assigns the whole path rather than appending to it, so
                // the preview is replaced rather than left underneath — which
                // is what should happen: backing out of a hike that is now in
                // the library, into a screen offering to add it, describes a
                // decision already made. That same assignment is why it is
                // guarded — see ``openImported(_:from:)``.
                onImport: { openImported($0, from: listing) },
                // Back to the list, which the block has already taken this hike
                // out of — ``CommunityBrowser`` filters on read, so the row is
                // gone by the time the pop lands. The refresh is for the case
                // where it took *every* row with it.
                onBlock: {
                    appModel.community.refreshAfterBlock()
                    presentation.path.removeAll()
                },
                onOpenPhoto: { photos, index in openGallery(of: listing, photos: photos, at: index) },
                // Asked while the screen is going, to tell a push over it or a
                // turn of the phone from the hiker leaving: the pop has
                // already taken the route out of the path by then, and the
                // other two have not.
                remainsPushed: { presentation.isPresentingCommunityHike(listing) },
                // The same graph the hiker's own hikes are measured against,
                // and the same region cache — so a shared trail through a
                // valley they have already walked costs nothing to describe.
                trailGraphProvider: appModel.trailGraphProvider
            )
            // One screen per listing. A pin tapped over an open preview
            // replaces it in place — `[A]` becomes `[B]`, see
            // ``SheetPresentation/showCommunityHike(_:)`` — and the stack
            // handed B's listing to A's view rather than building a new one.
            // The title followed and nothing else did: the screen's `@State`
            // still held A's detail — its route, its photographs — and its
            // `.task` never ran for B. A new identity is a new visit, which is
            // what B's own ``CommunityPreviewSession`` already assumes one is.
            // See `CommunityUITests+SwitchingPreviews.swift`.
            .id(listing.id)
        }
    }

    @ViewBuilder
    private func navigationDestinationView(for route: SheetRoute) -> some View {
        switch route {
        case .hike(let hike):
            HikeDetailView(
                hike: hike,
                highlight: highlight,
                mapController: mapController,
                autoSave: appModel.autoSaveController,
                entitlement: appModel.entitlement,
                settings: appModel.storedSettings,
                locationManager: appModel.locationManager,
                backgroundTracker: appModel.backgroundTracker,
                selectedLine: appModel.selectedLine,
                lineStoreWatch: appModel.selectedLineStoreWatch,
                trailGraphProvider: appModel.trailGraphProvider,
                routeShading: appModel.routeShading,
                walkSession: appModel.walkSession,
                photoCapture: photoCapture,
                photoPins: photoPins,
                placePins: placePins,
                communityTransport: appModel.communityTransport,
                hikeLinks: appModel.hikeLinks,
                watchLink: appModel.watchLink,
                onOpenPhoto: { photo in openGallery(of: hike, at: photo.id) },
                onOpenPlace: { placeID in openPlace(placeID, of: hike) },
                onFindPlaces: { presentation.path.append(.placesAround(hike)) },
                onOpenWalk: { walk in presentation.path.append(.walk(walk)) },
                onZoomToRoute: presentation.makeRoomForTheMap,
                onDelete: deleteFromItsScreen,
                onWithdraw: { withdrawingHike = $0 },
                isSheetCompact: presentation.isCompact,
                interaction: presentation.hikeInteraction(for: hike)
            )
            // A push over the hike runs this builder again, and the closures
            // above make every copy a new view — see
            // `HikeDetailView+Equatable.swift`.
            .equatable()
        case .commonsPhoto, .commonsPhotos:
            commonsDestination(for: route, among: appModel.community.areaPhotos)
        case .communityHike, .pendingSubmission, .pendingPhotos:
            communityDestination(for: route)
        case .place, .newPlace, .placesAround, .placesNearby:
            placesDestination(for: route)
        case .trailDraft: trailDraftDestination
        case .recording: recordingDestination
        case .totals, .offlineCountries: overviewDestination(for: route)
        case .routeEdit, .routeStyle: routeDestination(for: route)
        case let .walk(walk): walkDestination(walk, route: route)
        }
    }
}

// MARK: - The pushed screens

private extension MapSheet {
    /// A destination on the sheet's own glass.
    ///
    /// A pushed screen otherwise gets the stack's opaque system background,
    /// which the sheet's root never has: the sheet was clear glass on the
    /// search screen and a white slab on every screen pushed over it, plainest
    /// at the compact detent where only the bar shows. Cleared here, once, so
    /// every destination shares the root's glass rather than each opting in.
    /// The panel's root needs the same, and has it in ``body``.
    func pushedScreen(for route: SheetRoute) -> some View {
        // `nil` on the pass a pop makes for the screen it is taking away,
        // whose route has already left the path.
        let index = presentation.path.firstIndex(of: route)
        return navigationDestinationView(for: route)
            .containerBackground(.clear, for: .navigation)
            // How deep the screen is, which decides whose claim on the map's
            // pins and camera pill is in force — see ``ScreenClaims``.
            .environment(\.sheetDepth, (index ?? 0) + 1)
            // And whose height the side panel takes, which a screen being
            // popped has no say in — see ``SidePanelFit``.
            .sidePanelScreen(depth: index.map { $0 + 1 })
    }
}

// MARK: - The recorder

private extension MapSheet {
    /// The recording screen.
    ///
    /// Its own property for the reason ``trailDraftDestination`` and the two
    /// reviewer methods in `MapSheet+Review.swift` are: the switch they came
    /// out of is at the length the linter allows, and it reads as a list of
    /// destinations rather than as the destinations themselves.
    var recordingDestination: some View {
        RecordingView(
            recorder: appModel.hikeRecorder,
            entry: appModel.recordingEntry,
            stopQuestion: appModel.recordingStop,
            mapController: mapController,
            photoCapture: photoCapture,
            photoPins: photoPins,
            onOpenPhoto: { hike, photo in openGallery(of: hike, at: photo.id) },
            placePins: placePins,
            placeSource: appModel.placeSource,
            onOpenPlace: { hike, placeID in openPlace(placeID, of: hike) },
            onAddOwnPlace: { hike, coordinate in
                presentation.makeRoomForTheMap()
                presentation.path.append(.newPlace(hike, HikePlaceSpot(coordinate)))
            },
            onFindPlacesNearby: { hike in presentation.path.append(.placesNearby(hike)) }
        )
    }
}

// MARK: - The maker

private extension MapSheet {
    /// The trail maker.
    ///
    /// Its own property rather than a case body, for the reason the two
    /// reviewer destinations have their own methods: the switch it comes
    /// out of is at the length the linter allows, and a destination taking
    /// five arguments is what pushes it past.
    var trailDraftDestination: some View {
        TrailDraftView(
            maker: trailMaker,
            // The same completer the sheet's own field uses, which the map
            // feeds its settled region to — see ``SearchCompleter``.
            completer: completer,
            mapController: mapController,
            locationManager: appModel.locationManager,
            claimsFirstFraming: { presentation.claimsFirstFraming(of: .trailDraft) },
            onClose: closeTrailDraft,
            // A drawn trail lands exactly where a saved recording lands:
            // selected, drawn, and open at its own screen.
            onSaved: showSavedHike
        )
    }
}

// MARK: - Actions

private extension MapSheet {
private func delete(_ hike: Hike, among hikes: [Hike]) {
    // An abandoned draft deletes like any other hike rather than bouncing to
    // the recorder: the screen it would open cannot adopt one — recovery
    // needs a journal this device does not have — so this was the second half
    // of a dead end. See ``Hike/canBeDeletedFromLibrary(currentHikeID:)``.
    guard canDeleteFromLibrary(hike) else {
        openRecording()
        return
    }

    // Everything that has to happen while the hike is still in the store, in
    // the order it has to happen in: auto-save stood down, its offline tiles
    // planned, then the sidecar, the row and the photo files. `HikeDeletion`
    // owns that order and puts all of it back — auto-save included — if the
    // store refuses the save, which is why nothing on screen is touched until
    // it answers: a refusal leaves the sheet exactly as the user left it,
    // showing a hike that is still there.
    // Read while the hike is still in the store: its links are stopped after
    // the deletion lands, and the hike is gone by then.
    let hikeID = hike.id
    let context = hike.modelContext
    guard case let .committed(deletionPlan) = HikeDeletion.delete(
        hike,
        among: hikes,
        autoSave: autoSave,
        // The fourth store this hike may be in. Taken from the recorder
        // because that is where the writer lives — it is the same instance
        // that wrote the workout — and passed rather than reached for inside
        // `HikeDeletion`, which has no composition root to ask.
        workouts: hikeRecorder.workoutWriter,
        save: Self.deletionSave
    ) else {
        // And says so. The hike still in the list is the right answer for
        // the list, but a Delete that changed nothing, with nothing said,
        // reads as one that was never made.
        onHikeDeletionRefused()
        return
    }

    // Clearing the selection stops the *map* drawing a deleted trail; clearing
    // the path stops its detail view staying pushed, showing a hike that no
    // longer exists — stats, elevation chart, and live Offline controls
    // writing to a detached object nothing will persist. SwiftData
    // detaches rather than invalidates, so it's a stale screen rather than a
    // crash, because the deletion read what that screen reads before the
    // delete — see `Hike.resolveDecodedColumns()`. The pop still draws the
    // screen once more, after the save. `SheetRoute.removeHike` owns both,
    // including why the path is cleared unconditionally where the selection
    // is not.
    //
    // Safe to leave until after the save because no body runs in between:
    // this method holds the main actor from the delete to here, and SwiftUI
    // cannot draw the intervening state.
    if SheetRoute.removeHike(hike.id, selectedHike: &selectedHike, from: &presentation.path) {
        highlight.move(to: nil)
    }
    // After the commit: the sidecar column went with the hike, and what is
    // left is the session's memory of it and the pin on the tracker.
    appModel.walkSession.discardWalk(forDeletedHike: hike.id)
    // Off the watch, which lets go of the trail sent to it, and off the
    // list of hikes sent, whose place it would otherwise hold.
    appModel.watchLink?.removeFromWatch(hikeID)
    // The deleted hike's links, stopped now, and at every launch until they
    // are — see ``HikeLinkSharing``.
    if let context, let hikeLinks = appModel.hikeLinks {
        Task { await hikeLinks.stopLinks(ofDeletedHike: hikeID, in: context) }
    }

    if let deletionPlan {
        // Enumerating a route's tile grid is real CPU work, per download
        // record, for every hike involved — all of it belongs off the
        // main thread.
        Task(priority: .utility) {
            await deletionPlan.removeExclusiveTiles(from: .shared)
        }
    }
}

/// *Delete Hike* at the foot of the hike's own screen, which has no list of
/// the other hikes to hand. Read here, at the tap, rather than kept: the
/// list is what tells the deletion which offline tiles another hike still
/// claims. A read that fails deletes nothing — taking it for an empty
/// library would free tiles other hikes are drawn from — and is said the way
/// a refused save is.
private func deleteFromItsScreen(_ hike: Hike) {
    guard let context = hike.modelContext,
          let hikes = try? context.fetch(FetchDescriptor<Hike>())
    else {
        onHikeDeletionRefused()
        return
    }
    delete(hike, among: hikes)
}

/// The save *Delete* commits through. A refused write is not something
/// automation can ask a disk for, so `--ui-test-refuse-hike-deletion`
/// supplies one.
private static var deletionSave: (ModelContext) throws -> Void {
    #if DEBUG
    if AppLaunchEnvironment.refusesHikeDeletion {
        return { _ in throw CocoaError(.fileWriteUnknown) }
    }
    #endif
    return { try $0.save() }
}

/// Opens a tapped hike suggestion straight to its detail view.
private func select(_ hike: Hike) {
    searchTask?.cancel()
    searchTask = nil
    searchText = ""
    searchFocused = false
    completer.clear()
    open(hike)
}

/// Opens a tapped published hike: the hiker's own copy of it when they have
/// one, and the preview of a stranger's when they do not.
///
/// The search field is left alone, unlike a tapped hike or place: browsing the
/// community list is a detour rather than an answer, and a hiker who backs out
/// of one of these should find the query they typed still there.
///
/// Through ``SheetPresentation/open(_:importedAs:selectedHike:)`` rather than
/// deciding here, so this row and the map's pins answer the same tap the same
/// way — and, for the preview half, push on the same terms. Appending was the
/// half that did not check: a second tap on a row before the push commits put
/// one listing on the stack twice, and a preview whose twin is still on the
/// stack disposes of nothing when it goes.
private func select(_ listing: CommunityListing, importedAs imported: Hike?) {
    searchFocused = false
    presentation.open(listing, importedAs: imported, selectedHike: &selectedHike)
}

/// Resolves a tapped suggestion to a place and zooms the map to it.
private func select(_ completion: MKLocalSearchCompletion) {
    searchText = completion.title
    searchFocused = false
    completer.commit(query: completion.title)
    startSearch(request: .init(completion: completion), fallbackName: completion.title)
}

/// Geocodes the raw search text (when the user hits Return without picking a
/// suggestion) and zooms the map to the matching region.
private func performSearch() {
    let query = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !query.isEmpty else { return }
    appModel.community.search(matching: query)
    searchFocused = false
    // Return ends autocomplete as a tapped suggestion does: the search below
    // moves the camera, and its settle would re-ask a fragment still set.
    completer.commit(query: query)
    let request = MKLocalSearch.Request()
    request.naturalLanguageQuery = query
    // The three the suggestions are drawn from — see ``SearchCompleter`` for
    // why a summit or a lake is one of them.
    request.resultTypes = [.address, .pointOfInterest, .physicalFeature]
    // The same bias the completer's suggestions already carry. Without it a
    // typed Return is answered globally while the suggestions above it are
    // answered locally, so the two halves of one search field disagree.
    if let region = completer.region {
        request.region = region
        // `.default` for the reason ``SearchCompleter`` gives: a distant exact
        // match stays reachable.
        request.regionPriority = .default
    }
    startSearch(request: request, fallbackName: query)
}

/// Cancels and invalidates the previous request before starting another, and
/// cancelling the task cancels MapKit's request with it (`LocalSearchRun.swift`).
/// The explicit cancellation check also protects against a MapKit request
/// that finishes after cancellation rather than throwing immediately.
///
/// A failure is reported rather than swallowed. No network, a rate limit or a
/// query MapKit cannot resolve all used to produce the same thing — nothing at
/// all — which reads as a search field that has simply stopped working.
private func startSearch(request: MKLocalSearch.Request, fallbackName: String) {
    searchTask?.cancel()
    searchTask = Task {
        let response: MKLocalSearch.Response
        do {
            response = try await MKLocalSearch(request: request).startCancellingWithTask()
        } catch {
            guard !Task.isCancelled else { return }
            onSearchFailed(SearchFailure(underlying: error))
            return
        }
        guard !Task.isCancelled else { return }
        // An empty response is a successful request with nothing in it, and
        // its `boundingRegion` is not a place — zooming to it would move the
        // map somewhere the user never asked for.
        guard !response.mapItems.isEmpty else {
            onSearchFailed(SearchFailure(reason: .noResults))
            return
        }
        mapController.show(response.boundingRegion)
        // The map moved, so the weather badge moves with it: a hiker who has
        // just zoomed to Budapest is asking about Budapest. Ignored while a
        // recording holds the badge, which `WeatherFocus` decides rather than
        // this call site.
        //
        // The region's centre rather than the first result's coordinate — the
        // badge is about the place the map is now showing, and a search for a
        // city resolves to a region whose centre is the city. MapKit's own
        // name for the first result is preferred over what was typed, so
        // "budapest" is drawn as "Budapest".
        appModel.weatherFocus.focus(
            on: .place(
                response.boundingRegion.center,
                name: response.mapItems.first?.name ?? fallbackName
            )
        )
        // Drop to the detent the map framed the result against.
        presentation.makeRoomForTheMap()
    }
}

/// A method rather than a closure at the call site, so the sheet's content
/// view is constructed from named actions throughout.
private func presentImporter() {
    showImporter = true
}

/// The recording screen, for a library row that is a recording's draft — see
/// ``open(_:)`` and ``delete(_:among:)``.
private func openRecording() {
    // Up for that row, so its Start is a recording of its own and not the
    // retry of a *Record Instead* whose start failed — see
    // ``RecordingEntry/recordingScreenOpenedForRow()``.
    appModel.recordingEntry.recordingScreenOpenedForRow()
    let path = SheetRoute.openRecording(hike: hikeRecorder.currentHike, selectedHike: &selectedHike)
    highlight.move(to: nil)
    presentation.makeRoomForTheMap()
    // The path last: an import can land here from a task — see
    // ``SheetPresentation/path``.
    presentation.path = path
}

/// Leaves the maker. The draft itself is the maker's to keep or throw away —
/// this only takes the screen down.
private func closeTrailDraft() {
    presentation.path.removeAll { $0 == .trailDraft }
}

/// Where a drawn trail lands once it is saved: selected, drawn on the map,
/// and open at its own screen, as a saved recording lands through
/// ``ActivityEnding``.
private func showSavedHike(_ hike: Hike) {
    selectedHike = hike
    presentation.makeRoomForTheMap()
    // The path last: a new trail's save finishes on a task, not in a tap —
    // see ``SheetPresentation/path``.
    presentation.path = [.hike(hike)]
}

/// A hike a published preview has just added to the library.
///
/// Navigated to only while that preview is still the screen in front. The
/// import is unstructured on purpose — a stranger's photographs are still
/// being copied when the hiker may walk away, and that copy is finished
/// rather than abandoned — so its success can arrive after they went Back and
/// opened something else. The hike is saved either way; what is skipped is
/// replacing a newer navigation with an older screen's answer.
private func openImported(_ hike: Hike, from listing: CommunityListing) {
    guard presentation.isShowingCommunityHike(listing) else { return }
    open(hike)
}

private func open(_ hike: Hike) {
    selectedHike = hike
    if belongsToActiveRecording(hike) {
        openRecording()
    } else {
        presentation.path = [.hike(hike)]
    }
}

private func belongsToActiveRecording(_ hike: Hike) -> Bool {
    hike.belongsToActiveRecording(
        currentHikeID: hikeRecorder.currentHike?.id
    )
}

private func canDeleteFromLibrary(_ hike: Hike) -> Bool {
    hike.canBeDeletedFromLibrary(
        currentHikeID: hikeRecorder.currentHike?.id
    )
}
}
