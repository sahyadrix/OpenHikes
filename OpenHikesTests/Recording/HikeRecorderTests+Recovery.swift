//
//  HikeRecorderTests.swift
//  OpenHikesTests
//
//  `source.deliver(…)` needs no settle: the recorder's `nonisolated` delegate
//  callback reaches main-actor state through `onMainActor`, which runs its
//  body synchronously when the caller is already on the main actor — and a
//  main-actor-isolated test always is. Whatever the callback then schedules
//  for later is waited for by name, at the call site that depends on it.
//

import CoreLocation
import Foundation
@testable import OpenHikes
import OpenHikesData
import OpenHikesShared
import SwiftData
import Testing

extension HikeRecorderTests {

    /// A walk stopped and then closed before it was saved used to come back
    /// to a review. It is saved at relaunch now, as Stop would have saved it.
    @Test("a completed ambiguous journal is saved at relaunch, with its stretch kept to check")
    func ambiguousCompletedJournalIsSavedAtRelaunch() async throws {
        let sessionID = UUID()
        let journal = TrackJournal(directory: directory, clock: clock.read)
        try await journal.start(
            sessionID: sessionID,
            startedAt: clock.now
        )
        try await journal.append(
            RecordingPoint(
                latitude: 47.63,
                longitude: 12.86,
                timestamp: clock.now,
                horizontalAccuracy: 8
            )
        )
        clock.advance(by: 720)
        try await journal.append(
            RecordingPoint(
                latitude: 47.63,
                longitude: 12.864,
                timestamp: clock.now,
                horizontalAccuracy: 8
            )
        )
        try await journal.finish(at: clock.now)

        let recorder = makeRecorder(
            trailGraphProvider: StubTrailGraphProvider(
                graph: ambiguityGraph()
            )
        )
        await recorder.recoverOpenSession()

        #expect(recorder.phase == .idle)
        let hikes = try context.fetch(FetchDescriptor<Hike>())
        #expect(hikes.count == 1)
        let hike = try #require(hikes.first)
        #expect(hike.id == sessionID)
        #expect(!hike.isRecording)
        #expect(hike.route.count == 2, "the measurement, until somebody says which way it went")
        let check = try #require(hike.routeEdit?.assembly?.checks.first)
        #expect(check.kind == .ambiguous)
        #expect(!check.isChecked)
        #expect(!FileManager.default.fileExists(atPath: journal.journalURL.path))
    }

    /// A start deletes the journal and its draft, so one that nobody has been
    /// told about yet is explained first.
    @Test("a recording the launch could not read back is shown from the Home Screen, not started over")
    func unreadableJournalIsNotStartedOver() async throws {
        let journal = TrackJournal(directory: directory, clock: clock.read)
        try await journal.start(sessionID: UUID(), startedAt: clock.now)
        try await journal.close()
        let points = try Data(contentsOf: journal.journalURL)
        let damaged = Data("not a recording".utf8)
        try damaged.write(to: journal.metadataURL)
        let recorder = makeRecorder(automaticallyRecovers: true)
        let requests = HikeOpenRequests()
        let sent = FeedReader(requests.links())
        let entry = RecordingEntry(
            recorder: recorder,
            walkSession: TrailWalkSession(context: context, clock: clock.read) { nil },
            openRequests: requests
        )

        entry.requestFromHomeScreen()
        await settleDelegateHop(until: "the screen to be asked for") { sent.received.count == 1 }

        #expect(sent.received.last == TrailWidgetDeepLink.recordingURL())
        #expect(recorder.hasStorageFailureToShow)
        #expect(recorder.hasScreenToShow, "the screen is where the failure is explained")
        #expect(source.startCount == 0)
        #expect(try Data(contentsOf: journal.metadataURL) == damaged)
        #expect(try Data(contentsOf: journal.journalURL) == points)

        // Told, the hiker may start over.
        recorder.dismissFailure()
        entry.requestFromHomeScreen()
        await settleDelegateHop(until: "the screen to be asked for again") { sent.received.count == 2 }
        #expect(source.startCount == 1)
    }

    @Test("a location refusal is asked about again, not shown in place of a start")
    func locationRefusalIsNotAStorageFailure() async {
        source.authorization = .denied
        let recorder = makeRecorder()
        await recorder.start()

        #expect(recorder.phase == .failed(.locationDenied))
        #expect(!recorder.hasStorageFailureToShow)
    }

    @Test("an explicitly paused session stays paused after relaunch")
    func pausedSessionDoesNotAutoResume() async throws {
        let journal = TrackJournal(directory: directory, clock: clock.read)
        try await journal.start(sessionID: UUID(), startedAt: clock.now)
        try await journal.append(
            RecordingPoint(
                latitude: 47.63,
                longitude: 12.86,
                timestamp: clock.now,
                horizontalAccuracy: 8
            )
        )
        try await journal.pause(at: clock.now)
        try await journal.close()

        let recorder = makeRecorder()
        await recorder.recoverOpenSession()

        #expect(recorder.phase == .paused)
        #expect(recorder.currentHike?.isRecording == true)
        #expect(source.startCount == 0)
        // The previous launch's activity session outlived it, and nothing here
        // resumes the recording that would reclaim it.
        #expect(source.releaseOrphanedBackgroundActivityCount == 1)
        guard case .needsDecision = recorder.recoveryState else {
            Issue.record("the recovered pause should be explained to the user")
            return
        }
    }

    @Test("a recent open session resumes after relaunch")
    func recentOpenSessionAutoResumes() async throws {
        let journal = TrackJournal(directory: directory, clock: clock.read)
        try await journal.start(sessionID: UUID(), startedAt: clock.now)
        try await journal.append(
            RecordingPoint(
                latitude: 47.63,
                longitude: 12.86,
                timestamp: clock.now,
                horizontalAccuracy: 8
            )
        )
        try await journal.close()

        let recorder = makeRecorder()
        await recorder.recoverOpenSession()

        #expect(recorder.phase == .recording)
        #expect(recorder.recoveryState == .resumed)
        #expect(recorder.currentHike?.isRecording == true)
        #expect(source.startCount == 1)
        #expect(recorder.stats.pointCount == 1)
        // Resuming reclaims the outstanding session by starting updates again.
        // Releasing it here would end the recording it belongs to.
        #expect(source.releaseOrphanedBackgroundActivityCount == 0)
    }

    /// Resumed, and ended by the system before its next fix: the relaunch
    /// learns of the Resume only from the journal, and its first fix is the
    /// one that opens the run. Unmarked, a fix, a pause and that fix were a
    /// leg walked across the pause, and Stop asked for a name.
    @Test("a recording resumed before the app ended marks its first fix after the relaunch")
    func resumeOutlivesARelaunch() async throws {
        let journal = TrackJournal(directory: directory, clock: clock.read)
        try await journal.start(sessionID: UUID(), startedAt: clock.now)
        try await journal.append(
            RecordingPoint(latitude: 47.63, longitude: 12.86, timestamp: clock.now, horizontalAccuracy: 8)
        )
        clock.advance(by: 10)
        try await journal.pause(at: clock.now)
        clock.advance(by: 600)
        try await journal.resume(at: clock.now)
        try await journal.close()
        clock.advance(by: 30)

        let recorder = makeRecorder()
        await recorder.recoverOpenSession()
        #expect(recorder.phase == .recording)
        source.deliver(fix(latitude: 47.64))

        #expect(recorder.stopStep == .endEmpty, "the live figures")
        #expect(await recorder.settledStopStep() == .endEmpty)
        let reopened = try #require(recorder.journal)
        let points = try #require(try await reopened.loadSession()).points
        #expect(points.map { $0.flags.contains(.resumed) } == [false, true])
    }

    @Test("a stale open session waits for a recovery decision")
    func staleOpenSessionDoesNotAutoResume() async throws {
        let sessionID = UUID()
        let journal = TrackJournal(directory: directory, clock: clock.read)
        try await journal.start(
            sessionID: sessionID,
            startedAt: clock.now
        )
        try await journal.append(
            RecordingPoint(
                latitude: 47.63,
                longitude: 12.86,
                timestamp: clock.now,
                horizontalAccuracy: 8
            )
        )
        try await journal.close()
        clock.advance(by: 24 * 60 * 60)

        let sharedStore = StubRecordingSharedStateStore()
        await sharedStore.setPendingFixes([
            SharedRecordingFix(
                sessionID: sessionID,
                latitude: 47.6302,
                longitude: 12.86,
                timestamp: clock.now.addingTimeInterval(-60),
                horizontalAccuracy: 50
            ),
        ])
        let recorder = makeRecorder(sharedStateStore: sharedStore)

        await recorder.recoverOpenSession()

        #expect(recorder.phase == .paused)
        #expect(recorder.currentHike?.id == sessionID)
        #expect(source.startCount == 0)
        #expect(recorder.stats.pointCount == 2)
        #expect(source.releaseOrphanedBackgroundActivityCount == 1)
        guard case .needsDecision(let summary) = recorder.recoveryState else {
            Issue.record("a stale session should require a recovery decision")
            return
        }
        #expect(summary.lastUpdatedAt == clock.now.addingTimeInterval(-86_400))
    }

    @Test("automatic recovery claims the journal before Start can replace it")
    func automaticRecoveryBlocksStart() async throws {
        let sessionID = UUID()
        let journal = TrackJournal(directory: directory, clock: clock.read)
        try await journal.start(sessionID: sessionID, startedAt: clock.now)
        try await journal.append(
            RecordingPoint(
                latitude: 47.63,
                longitude: 12.86,
                timestamp: clock.now,
                horizontalAccuracy: 8
            )
        )
        try await journal.close()

        let recorder = makeRecorder(automaticallyRecovers: true)

        #expect(recorder.phase == .recovering)
        #expect(recorder.isActive)
        await recorder.start()
        // The claim is released asynchronously, so name what Start is waiting
        // on rather than counting sleeps: a hundred 10 ms turns is a budget
        // that shrinks with machine load, and this one guards four assertions.
        await settleDelegateHop(until: "the claimed journal to finish recovering") {
            recorder.phase != .recovering
        }

        #expect(recorder.phase == .recording)
        #expect(recorder.stats.pointCount == 1)
        #expect(recorder.currentHike?.id == sessionID)
        let recovered = try #require(try await journal.loadSession())
        #expect(recovered.metadata.sessionID == sessionID)
        #expect(recovered.points.count == 1)
    }

    @Test("a second Stop cannot start another persistence operation")
    func stopIsNotReentrant() async throws {
        let recorder = makeRecorder(
            trailGraphProvider: StubTrailGraphProvider(
                graph: .empty,
                cachedGraphDelay: .milliseconds(100)
            )
        )
        await recorder.start()
        source.deliver(fix(latitude: 47.63))
        clock.advance(by: 10)
        source.deliver(fix(latitude: 47.6302))

        // The id rather than the hike: a model does not cross out of a task.
        let firstStop = Task { try await recorder.stop().id }
        // A bare `while … { await Task.yield() }` has no deadline: if the
        // phase never arrives the test hangs instead of failing.
        await settleDelegateHop(until: "the first Stop to reach saving") {
            recorder.phase == .saving
        }
        do {
            _ = try await recorder.stop()
            Issue.record("a second Stop should be refused while saving")
        } catch let failure as RecordingFailure {
            guard case .save = failure else {
                Issue.record("the second Stop returned the wrong failure")
                return
            }
        } catch {
            Issue.record("the second Stop returned an unexpected error")
            return
        }
        let savedID = try await firstStop.value
        let saved = try context.fetch(FetchDescriptor<Hike>())
        let hike = try #require(saved.first { $0.id == savedID })

        #expect(hike.route.count == 2)
        #expect(try context.fetch(FetchDescriptor<Hike>()).count == 1)
        #expect(recorder.phase == .idle)
    }

    @Test("a failed direct save retains the completed hike for retry")
    func directSaveFailureCanRetry() async throws {
        let saver = ScriptedModelContextSaver(failedSaveNumbers: [2])
        let recorder = makeRecorder(saveModelContext: saver.save)
        await recorder.start()
        source.deliver(fix(latitude: 47.63))
        clock.advance(by: 10)
        source.deliver(fix(latitude: 47.6302))

        do {
            _ = try await recorder.stop(
                customName: "  Retried Direct Hike  "
            )
            Issue.record("the injected persistence failure was ignored")
        } catch let failure as RecordingFailure {
            guard case .save = failure else {
                Issue.record("the direct save returned the wrong failure")
                return
            }
        }

        #expect(recorder.canRetrySave)
        #expect(recorder.currentHike?.isRecording == true)
        guard case .failed = recorder.phase else {
            Issue.record("the failed save did not remain recoverable")
            return
        }

        let hike = try await recorder.retrySave()

        #expect(hike.customName == "Retried Direct Hike")
        #expect(!hike.isRecording)
        #expect(recorder.phase == .idle)
        #expect(saver.saveCount == 3)
        let freshContext = ModelContext(container)
        let reloaded = try freshContext.fetch(FetchDescriptor<Hike>())
        #expect(reloaded.first?.customName == "Retried Direct Hike")
    }

    @Test("pending widget anchors are merged before recovery resumes")
    func pendingWidgetFixesMergeDuringRecovery() async throws {
        let sessionID = UUID()
        let journal = TrackJournal(directory: directory, clock: clock.read)
        try await journal.start(sessionID: sessionID, startedAt: clock.now)
        try await journal.append(
            RecordingPoint(
                latitude: 47.63,
                longitude: 12.86,
                timestamp: clock.now,
                horizontalAccuracy: 8
            )
        )
        try await journal.close()

        let sharedStore = StubRecordingSharedStateStore()
        let widgetFix = SharedRecordingFix(
            sessionID: sessionID,
            latitude: 47.6302,
            longitude: 12.86,
            timestamp: clock.now.addingTimeInterval(20),
            horizontalAccuracy: 50
        )
        await sharedStore.setPendingFixes([widgetFix])
        let recorder = makeRecorder(sharedStateStore: sharedStore)

        await recorder.recoverOpenSession()

        #expect(recorder.phase == .recording)
        #expect(recorder.stats.pointCount == 2)
        #expect(recorder.trace.tail.count == 2)
        #expect(await sharedStore.removedIDs().contains(widgetFix.id))
        let recovered = try #require(try await journal.loadSession())
        #expect(recovered.points.count == 2)
        #expect(recovered.points.last?.flags.contains(.widgetSourced) == true)
    }

    @Test("recovery does not duplicate a hike saved before journal cleanup")
    func completedJournalRecoveryIsIdempotent() async throws {
        let sessionID = UUID()
        context.insert(
            Hike(
                title: "Already Saved",
                distanceMeters: 10,
                id: sessionID,
                route: Fixture.ridgeRoute
            )
        )
        try context.save()

        let journal = TrackJournal(directory: directory, clock: clock.read)
        try await journal.start(sessionID: sessionID, startedAt: clock.now)
        try await journal.append(
            RecordingPoint(
                latitude: 47.63,
                longitude: 12.86,
                timestamp: clock.now,
                horizontalAccuracy: 8
            )
        )
        clock.advance(by: 720)
        try await journal.append(
            RecordingPoint(
                latitude: 47.63,
                longitude: 12.864,
                timestamp: clock.now,
                horizontalAccuracy: 8
            )
        )
        try await journal.finish(at: clock.now)

        let recorder = makeRecorder(
            trailGraphProvider: StubTrailGraphProvider(
                graph: ambiguityGraph()
            )
        )
        await recorder.recoverOpenSession()

        let hikes = try context.fetch(FetchDescriptor<Hike>())
        #expect(hikes.count == 1)
        #expect(hikes.first?.title == "Already Saved")
        #expect(recorder.phase == .idle)
        #expect(!FileManager.default.fileExists(atPath: journal.journalURL.path))
    }

    @Test("every recorder failure carries user-facing copy", arguments: [
        RecordingFailure.locationDenied,
        .preciseLocationRequired,
        .storageUnavailable,
        .storage("Disk full"),
        .tooShort,
        .save("Store unavailable"),
    ])
    func failuresAreExplained(_ failure: RecordingFailure) throws {
        #expect(!(try #require(failure.errorDescription)).isEmpty)
        #expect(!(try #require(failure.recoverySuggestion)).isEmpty)
    }
}
