//
//  HomeScreenQuickAction.swift
//  OpenHikes
//
//  What a long press on the app's icon offers, and how the choice reaches the
//  root view.
//

import Foundation

/// A quick action on the app's Home Screen icon. The raw value is its
/// `UIApplicationShortcutItemType` in `Info.plist`, which also holds its
/// title and symbol, so that it is offered before the app is ever opened.
nonisolated enum HomeScreenQuickAction: String, CaseIterable, Sendable {
    case recordHike = "tappium.com.OpenHikes.record-hike"
}

/// The quick actions one scene has been handed, for its root view to read.
///
/// An ``EventFeed`` that keeps what comes before its reader does: the action
/// that launches the app arrives before there is a view to act on it.
@MainActor
final class HomeScreenQuickActions {
    private let feed = EventFeed<HomeScreenQuickAction>()
    private var unread: [HomeScreenQuickAction] = []

    /// Hands on the action with this `UIApplicationShortcutItemType`, and
    /// answers whether there is one.
    @discardableResult func send(type: String) -> Bool {
        guard let action = HomeScreenQuickAction(rawValue: type) else { return false }
        if feed.readerCount == 0 {
            unread.append(action)
        } else {
            feed.send(action)
        }
        return true
    }

    /// The actions not read yet, and then each one as it is chosen — see
    /// ``EventFeed/events(into:as:)``.
    func actions<Merged: Sendable>(
        into continuation: AsyncStream<Merged>.Continuation,
        as transform: @escaping @Sendable (HomeScreenQuickAction) -> Merged
    ) -> @Sendable () -> Void {
        for action in unread {
            continuation.yield(transform(action))
        }
        unread = []
        return feed.events(into: continuation, as: transform)
    }
}
