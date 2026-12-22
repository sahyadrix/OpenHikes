//
//  RecordingEntryTests.swift
//  OpenHikesTests
//
//  What the map's record button does with a tap: start a recording only when
//  none is under way, and then ask for its screen the way a widget tap does —
//  and, mid-walk, only once the hiker has said to end the walk. And what the
//  hiker's *Record Instead* does, off the trail they were walking: the same,
//  with what the walk covered handed to the recording.
//

import Foundation
@testable import OpenHikes
import OpenHikesShared
import Testing

@Suite("Recording entry")
struct RecordingEntryTests {
    @Test("with nothing recording, a tap starts one and then asks for its screen")
    func startsThenOpens() async {
        let requests = HikeOpenRequests()
        let sent = MarkedFeedReader<URL> { requests.links(into: $0) { .message($0) } }
        var live = false
        var starts = 0
        // How many requests had been sent when the recording started — the
        // order is the claim, not only that both happened. Read once a marker
        // put in at the start has been read: requests arrive on the reader's
        // task, so a count taken straight away would read 0 even if the
        // request had gone first.
        var requestsAtStart: Int?
        let entry = RecordingEntry(
            isLive: { live },
            start: { _ in
                starts += 1
                await sent.drain()
                requestsAtStart = sent.received.count
                live = true
            },
            openRequests: requests
        )
        #expect(!entry.isRecording)

        entry.requestRecording()
        await settleDelegateHop(until: "the screen to be asked for") { sent.received.count == 1 }

        #expect(starts == 1)
        #expect(requestsAtStart == 0, "the screen was asked for before the recording started")
        #expect(sent.received.count == 1)
        #expect(sent.received.last == TrailWidgetDeepLink.recordingURL())
        #expect(entry.isRecording)
    }

    @Test("with a recording under way, a tap reopens it and starts nothing")
    func reopensWithoutStarting() async {
        let requests = HikeOpenRequests()
        let sent = FeedReader(requests.links())
        var starts = 0
        let entry = RecordingEntry(
            isLive: { true },
            start: { _ in starts += 1 },
            openRequests: requests
        )

        entry.requestRecording()
        await settleDelegateHop(until: "the screen to be asked for") { sent.received.count == 1 }

        #expect(starts == 0)
        #expect(sent.received.count == 1)
        #expect(sent.received.last == TrailWidgetDeepLink.recordingURL())
    }

    /// A hiker walks or records, never both: mid-walk the button asks first,
    /// and a tap that reaches here anyway starts nothing beside the walk.
    @Test("with a walk under way, a tap starts nothing and the button asks first")
    func walkUnderWayAsksFirst() {
        var starts = 0
        let entry = RecordingEntry(
            isLive: { false },
            start: { _ in starts += 1 },
            walkUnderWay: { "Ridge Loop" },
            endWalk: { true },
            openRequests: HikeOpenRequests()
        )
        #expect(entry.walkToEnd == "Ridge Loop")

        entry.requestRecording()

        #expect(starts == 0, "refused before any task is made")
    }

    @Test("with a recording live, a walk asks nothing: the tap only reopens it")
    func liveRecordingAsksNothing() {
        let entry = RecordingEntry(
            isLive: { true },
            start: { _ in /* already live, never called */ },
            walkUnderWay: { "Ridge Loop" },
            endWalk: { true },
            openRequests: HikeOpenRequests()
        )
        #expect(entry.walkToEnd == nil)
    }

    @Test("ending the walk to record ends it, then starts the recording and asks for its screen")
    func endWalkAndRecord() async {
        let requests = HikeOpenRequests()
        let sent = FeedReader(requests.links())
        var walking: String? = "Ridge Loop"
        var startsMidWalk = 0
        var starts = 0
        let entry = RecordingEntry(
            isLive: { false },
            start: { _ in
                starts += 1
                if walking != nil { startsMidWalk += 1 }
            },
            walkUnderWay: { walking },
            endWalk: {
                walking = nil
                return true
            },
            openRequests: requests
        )

        entry.endWalkAndRecord()
        await settleDelegateHop(until: "the screen to be asked for") { sent.received.count == 1 }

        #expect(starts == 1)
        #expect(startsMidWalk == 0, "the walk ended before the recording began")
        #expect(sent.received.last == TrailWidgetDeepLink.recordingURL())
    }

    /// A commit the store refused leaves the walk under way, so recording now
    /// would be the overlap all over again — and is said, as the detail's End
    /// says it, rather than leaving a menu choice that did nothing.
    @Test("a walk the store would not end starts no recording, and says so")
    func refusedEndStartsNothing() {
        var starts = 0
        let entry = RecordingEntry(
            isLive: { false },
            start: { _ in starts += 1 },
            walkUnderWay: { "Ridge Loop" },
            endWalk: { false },
            openRequests: HikeOpenRequests()
        )

        #expect(!entry.walkEndRefused)

        entry.endWalkAndRecord()

        #expect(starts == 0)
        #expect(entry.walkToEnd == "Ridge Loop")
        #expect(entry.walkEndRefused)
    }

    @Test("the Home Screen's Record a Hike waits for the launch's recovery before it asks what is recording")
    func homeScreenWaitsForRecovery() async {
        let requests = HikeOpenRequests()
        let sent = FeedReader(requests.links())
        // As a cold launch reads: live while it looks for a recording to
        // recover, and then not, because there was none.
        var isRecovering = true
        var starts = 0
        let entry = RecordingEntry(
            isLive: { isRecovering },
            start: { _ in starts += 1 },
            settleRecovery: { isRecovering = false },
            openRequests: requests
        )

        entry.requestFromHomeScreen()
        await settleDelegateHop(until: "the screen to be asked for") { sent.received.count == 1 }

        #expect(starts == 1)
        #expect(sent.received.last == TrailWidgetDeepLink.recordingURL())
        #expect(entry.walkAskedAbout == nil)
    }

    @Test("the Home Screen's Record a Hike asks about a walk under way, and starts nothing beside it")
    func homeScreenAsksAboutAWalk() async throws {
        let requests = HikeOpenRequests()
        let sent = FeedReader(requests.links())
        let walk = WalkIdentity(hikeID: UUID(), startedAt: Date(timeIntervalSince1970: 1_750_000_000))
        var walking: String? = "Ridge Loop"
        var starts = 0
        let entry = RecordingEntry(
            isLive: { false },
            start: { _ in starts += 1 },
            walkUnderWay: { walking },
            endWalk: {
                walking = nil
                return true
            },
            walkIdentity: { walking == nil ? nil : walk },
            openRequests: requests
        )

        entry.requestFromHomeScreen()
        await settleDelegateHop(until: "the walk to be asked about") { entry.walkAskedAbout != nil }

        let asked = try #require(entry.walkAskedAbout)
        #expect(asked == RecordingEntry.AskedWalk(trail: "Ridge Loop", walk: walk))
        #expect(starts == 0)

        entry.endAskedWalkAndRecord(asked)
        await settleDelegateHop(until: "the screen to be asked for") { sent.received.count == 1 }

        #expect(starts == 1)
        #expect(sent.received.count == 1, "asking opened nothing")
    }

    @Test("an answer about one walk does not end the walk that replaced it")
    func homeScreenAnswerIsForItsOwnWalk() async throws {
        let startedAt = Date(timeIntervalSince1970: 1_750_000_000)
        var walk = WalkIdentity(hikeID: UUID(), startedAt: startedAt)
        var starts = 0
        var ends = 0
        let entry = RecordingEntry(
            isLive: { false },
            start: { _ in starts += 1 },
            walkUnderWay: { "Ridge Loop" },
            endWalk: {
                ends += 1
                return true
            },
            walkIdentity: { walk },
            openRequests: HikeOpenRequests()
        )
        entry.requestFromHomeScreen()
        await settleDelegateHop(until: "the walk to be asked about") { entry.walkAskedAbout != nil }
        let asked = try #require(entry.walkAskedAbout)

        // The same trail, set out on again while the question was up.
        walk = WalkIdentity(hikeID: walk.hikeID, startedAt: startedAt.addingTimeInterval(60))
        entry.endAskedWalkAndRecord(asked)

        #expect(ends == 0)
        #expect(starts == 0)
    }

    @Test("recording instead of a walk ends it, then starts the recording with what the walk covered")
    func recordInsteadCarriesTheWalk() async {
        let requests = HikeOpenRequests()
        let sent = FeedReader(requests.links())
        let startedAt = Date(timeIntervalSince1970: 1_750_000_000)
        let seed = RecordingSeed(
            startedAt: startedAt,
            points: [RecordingPoint(latitude: 47.63, longitude: 12.86, timestamp: startedAt, horizontalAccuracy: 10)]
        )
        var walking: String? = "Ridge Loop"
        var started: [RecordingSeed?] = []
        var startsMidWalk = 0
        let entry = RecordingEntry(
            isLive: { false },
            start: { carried in
                started.append(carried)
                if walking != nil { startsMidWalk += 1 }
            },
            walkUnderWay: { walking },
            takeOverWalk: {
                walking = nil
                return .ended(carrying: seed)
            },
            openRequests: requests
        )

        entry.recordInsteadOfWalk()
        await settleDelegateHop(until: "the screen to be asked for") { sent.received.count == 1 }

        #expect(started == [seed], "one start, handed the walk")
        #expect(startsMidWalk == 0, "the walk ended before the recording began")
        #expect(sent.received.last == TrailWidgetDeepLink.recordingURL())
        #expect(!entry.walkEndRefused)
    }

    /// The same refusal ``refusedEndStartsNothing()`` holds for the record
    /// button's menu: nothing records beside a walk still under way. Nor
    /// beside one that took the place of the walk the hiker answered about.
    /// Neither is said here: a walk that could not be handed over asks its
    /// question again, saying so, and an End that nobody refused is not one
    /// to report.
    @Test(
        "a walk that was not handed over starts no recording, opens nothing and raises no refusal",
        arguments: [WalkTakeover.refused, .overtaken]
    )
    func takeoverThatEndedNothingStartsNothing(_ takeover: WalkTakeover) async {
        let requests = HikeOpenRequests()
        let sent = FeedReader(requests.links())
        var starts = 0
        var answered = false
        let entry = RecordingEntry(
            isLive: { false },
            start: { _ in starts += 1 },
            walkUnderWay: { "Ridge Loop" },
            takeOverWalk: {
                answered = true
                return takeover
            },
            openRequests: requests
        )

        entry.recordInsteadOfWalk()
        await settleDelegateHop(until: "the takeover to be answered") { answered }

        #expect(starts == 0)
        #expect(sent.received.isEmpty)
        #expect(!entry.walkEndRefused)
    }

    /// Two taps are two requests, for the reason ``HikeOpenRequests`` sends
    /// each one: a recording screen closed and asked for again has to open.
    @Test("each tap is its own request")
    func eachTapCounts() async {
        let requests = HikeOpenRequests()
        let sent = FeedReader(requests.links())
        let entry = RecordingEntry(
            isLive: { true },
            start: { _ in /* already live, never called */ },
            openRequests: requests
        )

        entry.requestRecording()
        entry.requestRecording()
        await settleDelegateHop(until: "both requests to land") { sent.received.count == 2 }

        #expect(sent.received.count == 2)
    }
}
