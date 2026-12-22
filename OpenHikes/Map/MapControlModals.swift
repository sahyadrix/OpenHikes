//
//  MapControlModals.swift
//  OpenHikes
//
//  What the map's own controls open, and which sheet puts each of them up.
//
//  *Map Modes* comes from the pill's upper half, the refused "my location"
//  button's alert from its lower half, the forecast from the weather badge,
//  and the paywall from the trail maker's draw button
//  (``ProPaywallPresentation``). Each is raised on the map and presented from
//  inside the map sheet's contents, for the reason ``MapScreenAlerts`` gives:
//  a modal attached beside a sheet that is never dismissed is never presented.
//
//  A place card breaks that. *Places Around Trail*'s card and the trail
//  maker's leave the map live behind them, the pill and the badge included,
//  and the map sheet's contents are what present the card. So they are
//  already presenting something when one of those controls is tapped.
//  Measured on `--ui-testing` launches (#1403):
//
//  - A sheet asked for from under the card — the forecast, and *Map Modes*
//    before it went through here — waited, and came up when the card was
//    closed, over a map the hiker had moved on from.
//  - The alert came up at once, and took the card down with it.
//
//  So a card says when it is up, and while it is, it presents them over
//  itself. The counter lives here rather than on any one of them so that
//  anything else a map control opens has one place to join.
//
//  The question a walk asks once its hiker has left the trail
//  (``OffTrailQuestion``) is here too, though no control opens it. A fix
//  raises it, at any moment, a card's included, so it is put up by whichever
//  of the two is in front, for the reason the alert above is.
//
//  And so is what a control on the map and a screen's bar both open: the
//  question a recording's Stop asks (``RecordingStopQuestion``) and the
//  one a walk's End asks (``WalkEndQuestion``). The activity's capsule on the
//  map asks them, and so does the bar of its own screen, and one copy of
//  each is presented from whichever is in front.
//
//  And one thing *Map Modes* opens goes the other way: *Offline Maps* is
//  pushed onto the map sheet, and a push under a card lands behind it. So
//  over a card, the card closes first, and the list opens once it has gone.
//
//  The Home Screen's quick action finds whatever was open when the app was
//  left, and its screen is a push too. So everything over the map sheet
//  closes first — see ``MapControlModals/clearMap(then:)``.
//

import SwiftUI

/// What the map's own controls open, and which sheet puts each up.
///
/// A reference type the root view holds and both sides reach: the map raises
/// the presentations, and the sheets put them up. Each is a constant here, so
/// reading one off this object is no dependency of the body that does.
@Observable
final class MapControlModals {
    /// A sheet that can present what a map control opens.
    enum Presenter {
        /// The map sheet's contents, where nothing else is over the map.
        case mapSheet
        /// A place card that leaves the map live behind it.
        case card
    }

    /// Non-isolated so releasing the last reference never requires proving
    /// we're on the main actor — see ``LocationManager``'s deinit for why.
    nonisolated deinit { /* intentionally empty */ }

    /// *Map Modes*, from the pill's upper half.
    let mapModes = MapModesPresentation()
    /// Why the map cannot show where the hiker is, from the pill's lower half
    /// once location has been refused.
    let locationAccess = LocationAccessPrompt()
    /// The forecast, from the weather badge.
    let weatherDetail = WeatherDetailPresentation()
    /// The paywall, from the trail maker's draw button while drawing is not
    /// bought — see ``ProPaywallPresentation``.
    let proPaywall = ProPaywallPresentation()

    /// How many place cards are up over the map sheet: one or none.
    private(set) var cardsInFront = 0
    /// Whether the card is to close, for *Offline Maps* to open on the map
    /// sheet under it.
    private(set) var isClosingCard = false

    func cardDidAppear() {
        cardsInFront += 1
    }

    /// Never below none, so a card that says it went twice cannot leave the
    /// next card uncounted, and the map sheet presenting from under it.
    func cardDidDisappear() {
        cardsInFront = max(0, cardsInFront - 1)
        guard isClosingCard, cardsInFront == 0 else { return }
        isClosingCard = false
        mapModes.didDismiss()
    }

    /// *Map Modes* has gone, from whichever presenter put it up. Its row's
    /// *Offline Maps* waits for a card in front to go too.
    func mapModesDidDismiss() {
        guard cardsInFront > 0, mapModes.opensOfflineMapsOnDismiss else {
            mapModes.didDismiss()
            return
        }
        isClosingCard = true
    }

    /// How many screens that close for ``clearMap(then:)`` are up.
    @ObservationIgnored private var coversInFront = 0
    @ObservationIgnored private var whenClear: (() -> Void)?
    /// Whether those screens are to close.
    private(set) var isClearingMap = false

    func coverDidAppear() {
        coversInFront += 1
    }

    /// Never below none, as ``cardDidDisappear()``.
    func coverDidDisappear() {
        coversInFront = max(0, coversInFront - 1)
        guard isClearingMap, coversInFront == 0 else { return }
        isClearingMap = false
        let act = whenClear
        whenClear = nil
        act?()
    }

    /// Closes what lies over the map sheet and runs `act` once it has gone,
    /// or at once with nothing there. A push made before that lands behind
    /// what is closing, and an alert raised before it takes its place.
    func clearMap(then act: @escaping () -> Void) {
        guard coversInFront > 0 else {
            act()
            return
        }
        whenClear = act
        isClearingMap = true
    }

    /// Whether `presenter` is the one to put up what a map control opens:
    /// the card while there is one, and the map sheet otherwise.
    func isPresenter(_ presenter: Presenter) -> Bool {
        switch presenter {
        case .mapSheet: cardsInFront == 0
        case .card: true
        }
    }

    /// Drives one of them from `presenter`: up while it is raised and
    /// `presenter` is the one to put it up. Closing it, from either, lowers
    /// the one flag.
    ///
    /// Building it reads the flag and the counter — `Binding(get:set:)`
    /// calls its getter as it is made — so the modifier that builds it in its
    /// body is their reader, and nothing above it. See *Render isolation, in
    /// practice* in the repository instructions.
    func binding(_ isRaised: Binding<Bool>, for presenter: Presenter) -> Binding<Bool> {
        Binding(
            get: { isRaised.wrappedValue && self.isPresenter(presenter) },
            set: { if !$0 { isRaised.wrappedValue = false } }
        )
    }
}

extension View {
    /// Attaches what the map's controls open to the view it can be presented
    /// from — the map sheet's contents — and hands it to the place cards
    /// presented from inside them.
    func mapControlModals(_ modals: MapControlModals, model: OpenHikesModel) -> some View {
        presentingMapControls(modals, from: .mapSheet, model: model)
            .environment(modals)
    }

    /// For a place card that leaves the map live behind it: presents what
    /// the map's controls open over the card while the card is up — see
    /// ``MapControlModals``.
    func presentsMapControlsOverCard() -> some View {
        modifier(MapControlsOverCard())
    }

    /// For a screen presented over the map sheet: closes it for
    /// ``MapControlModals/clearMap(then:)``.
    func closesToClearTheMap() -> some View {
        modifier(ClosesToClearTheMap())
    }
}

private extension View {
    /// What the map's controls open, attached to `presenter`, with the walk's
    /// off-trail question, the questions a Stop and an End ask, and the Home
    /// Screen quick action's.
    func presentingMapControls(
        _ modals: MapControlModals,
        from presenter: MapControlModals.Presenter,
        model: OpenHikesModel
    ) -> some View {
        weatherDetailSheet(modals, from: presenter, weather: model.weatherManager)
            .mapModesSheet(
                modals,
                from: presenter,
                entitlement: model.entitlement,
                locationManager: model.locationManager,
                offlineCountries: model.offlineCountries
            )
            .proPaywallSheet(modals, from: presenter, entitlement: model.entitlement)
            .locationAccessAlert(modals, from: presenter)
            .offTrailQuestionAlert(modals, from: presenter, model: model)
            .recordingStopAlerts(modals, from: presenter, question: model.recordingStop)
            .walkEndAlerts(modals, from: presenter, question: model.walkEnd)
            .quickActionWalkAlert(modals, from: presenter, entry: model.recordingEntry)
    }
}

/// Reads the modals and the model from the environment, so a card is handed
/// neither. Both are absent in a preview, which then presents nothing.
private struct MapControlsOverCard: ViewModifier {
    @Environment(MapControlModals.self) private var modals: MapControlModals?
    @Environment(OpenHikesModel.self) private var appModel: OpenHikesModel?

    func body(content: Content) -> some View {
        if let modals, let appModel {
            content
                .onAppear(perform: modals.cardDidAppear)
                .onDisappear(perform: modals.cardDidDisappear)
                .presentingMapControls(modals, from: .card, model: appModel)
                .dismiss(when: modals.isClosingCard)
                .closesToClearTheMap()
        } else {
            content
        }
    }
}

private struct ClosesToClearTheMap: ViewModifier {
    @Environment(MapControlModals.self) private var modals: MapControlModals?

    func body(content: Content) -> some View {
        if let modals {
            content
                .onAppear(perform: modals.coverDidAppear)
                .onDisappear(perform: modals.coverDidDisappear)
                .dismiss(when: modals.isClearingMap)
        } else {
            content
        }
    }
}
