//
//  HomeScreenQuickActionTests.swift
//  OpenHikesTests
//
//  A quick action chosen on the app's icon reaches the root view whether it
//  launched the app, before there was a view to read it, or brought it back.
//

@testable import OpenHikes
import Testing

@MainActor
@Suite("Home Screen quick actions")
struct HomeScreenQuickActionTests {
    private let quickActions = HomeScreenQuickActions()
    private let recordHike = HomeScreenQuickAction.recordHike

    private func reader() -> MarkedFeedReader<HomeScreenQuickAction> {
        MarkedFeedReader { quickActions.actions(into: $0) { .message($0) } }
    }

    @Test("an action chosen before anything reads is kept for the first reader, and handed on once")
    func launchActionIsKept() async {
        #expect(quickActions.send(type: recordHike.rawValue))

        let first = reader()
        await first.drain()
        let second = reader()
        await second.drain()

        #expect(first.received == [recordHike])
        #expect(second.received.isEmpty, "a root view built again must not record again")
    }

    @Test("an action chosen while the root view reads is handed on each time, and not kept as well")
    func laterActionsArrive() async {
        let first = reader()
        #expect(quickActions.send(type: recordHike.rawValue))
        #expect(quickActions.send(type: recordHike.rawValue))
        await first.drain()
        let second = reader()
        await second.drain()

        #expect(first.received == [recordHike, recordHike])
        #expect(second.received.isEmpty)
    }

    @Test("an action this build does not know is refused, and nothing is handed on")
    func unknownActionIsRefused() async {
        #expect(!quickActions.send(type: "tappium.com.OpenHikes.something-newer"))

        let first = reader()
        await first.drain()

        #expect(first.received.isEmpty)
    }
}
