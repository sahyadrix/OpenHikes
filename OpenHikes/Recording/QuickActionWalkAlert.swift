//
//  QuickActionWalkAlert.swift
//  OpenHikes
//
//  What the Home Screen's *Record a Hike* asks while a trail is being walked:
//  the record button's question and its words, in an alert because the
//  button's menu opens only from a tap on the button.
//
//  Presented with what the map's controls open, since a place card can be up
//  when the app comes forward — see ``MapControlModals``.
//

import SwiftUI

extension View {
    /// Presents the question from `presenter` — the map sheet's contents, or
    /// a place card over them.
    func quickActionWalkAlert(
        _ modals: MapControlModals,
        from presenter: MapControlModals.Presenter,
        entry: RecordingEntry
    ) -> some View {
        modifier(QuickActionWalkAlert(modals: modals, presenter: presenter, entry: entry))
    }
}

/// A modifier so that its own body, and nothing above it, reads the question
/// and builds the binding that reads it again — see ``LocationAccessPrompt``.
private struct QuickActionWalkAlert: ViewModifier {
    let modals: MapControlModals
    let presenter: MapControlModals.Presenter
    @Bindable var entry: RecordingEntry

    func body(content: Content) -> some View {
        content
            .photoGalleryGivesWay(while: entry.walkAskedAbout != nil)
            .alert(
                "Record a Hike",
                isPresented: modals.binding($entry.walkAskedAbout.isPresent(), for: presenter),
                presenting: entry.walkAskedAbout
            ) { asked in
                Button("End Hike and Record") { entry.endAskedWalkAndRecord(asked) }
                Button("Cancel", role: .cancel) { /* the walk goes on */ }
            } message: { asked in
                Text("End your hike on \(asked.trail) and start recording?")
            }
    }
}
