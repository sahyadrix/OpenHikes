//
//  AppDelegate.swift
//  OpenHikes
//
//  The two UIKit delegates a Home Screen quick action needs. SwiftUI has no
//  API of its own for one: it is delivered to the scene's delegate, and only
//  an app delegate can say which class that is. Nothing else belongs here;
//  what the app does as it comes and goes is `OpenHikesModel+SceneLifecycle.swift`.
//

import UIKit

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        configurationForConnecting connectingSceneSession: UISceneSession,
        options: UIScene.ConnectionOptions
    ) -> UISceneConfiguration {
        let configuration = UISceneConfiguration(name: nil, sessionRole: connectingSceneSession.role)
        if connectingSceneSession.role == .windowApplication {
            configuration.delegateClass = HomeScreenSceneDelegate.self
        }
        return configuration
    }
}

/// Takes the quick actions its scene is handed. `@Observable` only because
/// that is what has SwiftUI put it in the scene's environment, where
/// ``OpenHikesView`` finds it; nothing on it changes.
@Observable
final class HomeScreenSceneDelegate: NSObject, UIWindowSceneDelegate {
    let quickActions = HomeScreenQuickActions()

    /// A quick action that launches the app, or that opens a scene in an app
    /// running without one, comes with the connection and nowhere else.
    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        guard let item = connectionOptions.shortcutItem else { return }
        quickActions.send(type: item.type)
    }

    func windowScene(
        _ windowScene: UIWindowScene,
        performActionFor shortcutItem: UIApplicationShortcutItem,
        completionHandler: (Bool) -> Void
    ) {
        completionHandler(quickActions.send(type: shortcutItem.type))
    }

    #if DEBUG
    @ObservationIgnored private var hasBeenInBackground = false

    func sceneDidEnterBackground(_ scene: UIScene) {
        hasBeenInBackground = true
    }

    /// See ``AppLaunchEnvironment/returnsByQuickAction``.
    func sceneWillEnterForeground(_ scene: UIScene) {
        guard AppLaunchEnvironment.returnsByQuickAction, hasBeenInBackground,
              let windowScene = scene as? UIWindowScene
        else { return }
        let type = HomeScreenQuickAction.recordHike.rawValue
        let item = UIApplicationShortcutItem(type: type, localizedTitle: type)
        self.windowScene(windowScene, performActionFor: item) { _ in /* no-op */ }
    }
    #endif
}
