//
//  AppLaunchEnvironmentTests+QuickAction.swift
//  OpenHikesTests
//
//  `--ui-test-quick-action`, apart from the suite's other seams for length.
//

@testable import OpenHikes
import Testing

extension AppLaunchEnvironmentTests {
    @Test("a return from the background is the quick action's only when automation asks for it by name")
    func quickActionIsOptIn() {
        func returns(_ argument: String?, isUITesting: Bool = true) -> Bool {
            AppLaunchEnvironment.returnsByQuickAction(
                askedFor: ["OpenHikes", argument].compactMap(\.self),
                isUITesting: isUITesting
            )
        }

        #expect(returns("--ui-test-quick-action"))
        #expect(!returns(nil))
        #expect(!returns("--ui-test-quick-action", isUITesting: false))
    }
}
