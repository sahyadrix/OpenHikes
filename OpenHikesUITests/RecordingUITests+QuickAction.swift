//
//  RecordingUITests+QuickAction.swift
//  OpenHikesUITests
//
//  *Record a Hike*, chosen from a long press on the app's icon.
//
//  The app is put in the background rather than closed, because SpringBoard
//  launches it without the arguments that keep a UI test off the real store.
//  A launch by quick action is `HomeScreenQuickActionTests`' subject.
//

import CoreLocation
import XCTest

extension RecordingUITests {
    @MainActor
    func testTheHomeScreenQuickActionStartsARecording() {
        let app = launchedForQuickAction(arguments: [])

        chooseHomeScreenQuickAction("Record a Hike", of: app)

        assertRecording(in: app)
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

        chooseHomeScreenQuickAction("Record a Hike", of: app)

        let question = app.alerts["Record a Hike"]
        XCTAssertTrue(
            question.waitForExistence(timeout: UITestTimeout.navigation),
            "a walk under way should be asked about before anything records"
        )
        XCTAssertFalse(app.navigationBars["Record Hike"].exists, "and nothing should be recording yet")
        question.buttons["End Hike and Record"].tap()
        assertRecording(in: app)
    }

    /// Launches with location allowed for as long as the app is used: *Allow
    /// Once* lapses while the app is behind the Home Screen, and the prompt
    /// that follows covers whatever the quick action opened.
    @MainActor
    private func launchedForQuickAction(
        arguments: [String],
        at coordinate: CLLocationCoordinate2D = UITestFixture.trailheadCoordinate
    ) -> XCUIApplication {
        let app = makeApp(arguments: ["--ui-test-enable-location"] + arguments)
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
    private func assertRecording(in app: XCUIApplication) {
        XCTAssertTrue(
            app.navigationBars["Record Hike"].waitForExistence(timeout: UITestTimeout.navigation),
            "the recording's screen should open"
        )
        XCTAssertTrue(
            element("recording-stop", in: app).waitForExistence(timeout: UITestTimeout.navigation),
            "with the recording under way"
        )
    }

    /// Long-presses the icon of `app`, which is running, and taps the action.
    ///
    /// Slow, and once a test for that reason: an open icon menu never goes
    /// idle, so XCUITest waits out its minute after the press and again
    /// before the tap.
    @MainActor
    private func chooseHomeScreenQuickAction(_ title: String, of app: XCUIApplication) {
        XCUIDevice.shared.press(.home)
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let icon = springboard.icons["OpenHikes"].firstMatch
        XCTAssertTrue(icon.waitForExistence(timeout: UITestTimeout.navigation), "the app's icon is not on this page")
        icon.press(forDuration: Self.longPressSeconds)
        let action = springboard.buttons[title]
        XCTAssertTrue(
            action.waitForExistence(timeout: UITestTimeout.navigation),
            "a long press on the icon should offer \(title)"
        )
        action.tap()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: UITestTimeout.navigation))
    }

    /// Past the icon menu's own delay, and short of the one that starts
    /// rearranging the Home Screen.
    private static let longPressSeconds: TimeInterval = 1.2
}
