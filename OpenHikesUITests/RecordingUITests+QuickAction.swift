//
//  RecordingUITests+QuickAction.swift
//  OpenHikesUITests
//
//  The Home Screen's *Record a Hike*, on the app's way back from the
//  background. `--ui-test-quick-action` stands in for the press on the icon:
//  the argument's own comment in `AppLaunchEnvironment` says why.
//

import CoreLocation
import XCTest

extension RecordingUITests {
    @MainActor
    func testTheHomeScreenQuickActionStartsARecording() {
        let app = launchedForQuickAction()

        returnByQuickAction(to: app)

        assertRecording(in: app)
    }

    /// *Map Modes* is still up from before the app was left, and the
    /// recording's screen is pushed onto the sheet under it.
    @MainActor
    func testTheHomeScreenQuickActionClosesWhatWasOpenOverTheMap() {
        let app = launchedForQuickAction()
        openMapModes(in: app)

        returnByQuickAction(to: app)

        assertRecording(in: app)
        XCTAssertFalse(element("map-modes-title", in: app).exists, "Map Modes should have closed")
    }

    /// A hiker walks or records, never both, and the record button's menu is
    /// not there to ask from the Home Screen.
    @MainActor
    func testTheHomeScreenQuickActionAsksBeforeEndingAWalk() {
        let app = launchedForQuickAction(
            arguments: ["--ui-test-import-gpx=\(UITestFixture.gpxName)", "--ui-test-seed-walks=LeftTrail"],
            at: UITestFixture.offTrailCoordinate
        )
        // The seeded walk is under way once its own question is answered.
        let offTrail = app.alerts["Off the trail"]
        XCTAssertTrue(offTrail.waitForExistence(timeout: UITestTimeout.navigation))
        offTrail.buttons["Keep Following"].tap()
        XCTAssertTrue(waitUntil { !offTrail.exists })

        let question = app.alerts["Record a Hike"]
        returnByQuickAction(to: app)
        XCTAssertTrue(
            question.waitForExistence(timeout: UITestTimeout.navigation),
            "a walk under way should be asked about before anything records"
        )
        question.buttons["Cancel"].tap()
        XCTAssertTrue(waitUntil { !question.exists })
        XCTAssertTrue(element("activity-capsule-pause", in: app).exists, "Cancel should leave the walk under way")
        XCTAssertFalse(app.navigationBars["Record Hike"].exists, "and nothing recording")

        returnByQuickAction(to: app)
        XCTAssertTrue(question.waitForExistence(timeout: UITestTimeout.navigation), "and be asked about again")
        question.buttons["End Hike and Record"].tap()
        assertRecording(in: app)
    }

    /// Location is allowed for as long as the app is used: *Allow Once*
    /// lapses in the background, and the prompt that follows covers whatever
    /// the quick action opened.
    @MainActor
    private func launchedForQuickAction(
        arguments: [String] = [],
        at coordinate: CLLocationCoordinate2D = UITestFixture.trailheadCoordinate
    ) -> XCUIApplication {
        let app = makeApp(arguments: ["--ui-test-enable-location", "--ui-test-quick-action"] + arguments)
        app.resetAuthorizationStatus(for: .location)
        addUIInterruptionMonitor(withDescription: "Location while using the app") { alert in
            let allow = alert.buttons["Allow While Using App"]
            guard allow.exists else { return false }
            allow.tap()
            return true
        }
        setSimulatedLocation(coordinate)
        addTeardownBlock { @MainActor in XCUIDevice.shared.location = nil }
        launch(app)
        answerLaunchPrompt(in: app)
        return app
    }

    @MainActor
    private func returnByQuickAction(to app: XCUIApplication) {
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(
            app.wait(for: .runningBackground, timeout: UITestTimeout.navigation),
            "Home should put the app in the background"
        )
        app.activate()
    }

    @MainActor
    private func assertRecording(in app: XCUIApplication) {
        XCTAssertTrue(
            app.navigationBars["Record Hike"].waitForExistence(timeout: UITestTimeout.navigation),
            "the recording's screen should open"
        )
        let stop = element("recording-stop", in: app)
        XCTAssertTrue(stop.waitForExistence(timeout: UITestTimeout.navigation), "with the recording under way")
        XCTAssertTrue(waitUntil { stop.isHittable }, "and nothing over it")
    }
}
