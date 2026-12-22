# OpenHikes

[![Download on the App Store](https://openhikes.app/about/images/app-store-badge.svg)](https://apps.apple.com/app/openhikes/id6787467479)

OpenHikes is a private, local-first hiking app for iPhone, iPad and Apple Watch, built with SwiftUI, SwiftData and MapKit. Record a hike, import a GPX file or draw a trail, then walk it and read its elevation profile. Download the offline map of any country before you go, free and with no account, and the map is there with no signal.

There is no OpenHikes account and no server holding your hikes: they live on the device and sync through your own private iCloud database. The exceptions are the two ways to share a hike: publishing it to the community, where a person reviews it before other hikers can browse it, and sharing a link, which anybody who has it can open at openhikes.app until you stop sharing it, even after you delete the app. [The privacy policy](https://openhikes.app/privacy/) says exactly what each sends.

## Features

- **Offline maps of any country**, free and with no account, the largest by state or province. The waymarked trails, places and trail network come with the map, so searching, recording and planning work with no signal.
- **Recording** in the background, with crash recovery, barometric elevation and Auto-Pause. The track is matched to OpenStreetMap's paths, and you can check any section that moved.
- **GPX import and export**: open files from Files, AirDrop or any share sheet, one hike per track, and share any hike back as GPX, with its places as waypoints.
- **Links to a hike**: share a link that opens the hike at openhikes.app, for anybody without the app or at a computer, and stop it whenever you like.
- **Drawing a trail**: drop stops or search for them, and each leg follows the paths OpenStreetMap has mapped. With Pro, draw it with your finger.
- **Editing a route**: cut its ends, pull a stretch onto another path, reverse it, and revert to the original at any time.
- **Places** along a trail: huts, springs and waterfalls from OpenStreetMap, or your own, with your photographs and an extract from Wikipedia where there is one.
- **Walking a saved trail**, with progress along it, the time left shown on the line ahead, a history of past walks and a shareable photo card.
- **Junction warnings** while you follow a trail: the phone says which way to go before each fork, and the watch taps. Off until you turn them on from the map.
- **Statistics**: an interactive elevation profile, segments, average speeds, surface and Swiss Alpine Club difficulty, with totals and a history of every recording and walk.
- **Maps**: the OpenHikes map in light, dark and shaded relief, openstreetmap.org's tiles, Apple's maps, and Stadia and Thunderforest styles, with OpenStreetMap's hiking routes as a layer. Tilt any but Apple's standard map for terrain in 3D.
- **Photos** taken on a walk or picked from the library, pinned to where on the trail they were taken.
- **Weather** from WeatherKit: now, the next twelve hours and the week ahead.
- **Widgets and Live Activity**: the trail, or the recording in progress, as a map or as its figures on the Home Screen, and on the Lock Screen and in the Dynamic Island.
- **Siri and Shortcuts** start, pause, resume and stop a recording, and a Control Center toggle starts and stops one. A long press on the app's icon offers *Record a Hike*.
- **Apple Watch**: follow a trail from the wrist, drive the phone's recording, or record on the watch alone.
- **iCloud sync** across your devices, through your private CloudKit database. Photo files and saved map tiles stay on the device that made them.
- **Health**: a finished hike can be saved as a workout, behind a switch that starts off.
- **Community**: browse hikes others published, with no account, beside OpenStreetMap's waymarked routes with photos from Wikimedia Commons. Publish your own, which a person reviews before anyone else sees it.
- **English, German, French, Spanish, Italian, Russian, Polish, Ukrainian, Romanian, Dutch, Croatian, Turkish, Greek, Hungarian, Czech, Swedish, Japanese, and Portuguese for Brazil and for Portugal**, following the device's language.

**OpenHikes Pro**, a monthly subscription, unlocks the paid map styles (OpenHikes Dark, OpenHikes Terrain Dark, Stadia Outdoors, Stamen Terrain and Thunderforest Outdoors), offline Stadia maps (Thunderforest's can't be downloaded ahead) and drawing a route with your finger in the trail maker. Everything else is free, elevation for trails that have none and the community included.

## Requirements

- Xcode 27 or later. The app deploys to iOS 18.4 on iPhone and iPad, and its embedded watch app to watchOS 11.0. An Apple silicon Mac runs it as an iPad app (*My Mac (Designed for iPad)* in Xcode).
- An Apple development team that can sign WeatherKit, both App Groups, the iCloud container, push and Time Sensitive Notifications, and HealthKit.
- Optionally, API keys for Stadia and Thunderforest, each with a paid plan from its vendor. Every other map works without one, and a build without keys shows those vendors' styles locked.

## Setup

1. Open `OpenHikes.xcodeproj` and set your team on the four shipping targets: `OpenHikes`, `OpenWidgetExtension`, `OpenHikesWatch` and `OpenHikesWatchWidgets`. On a team other than the project's, also replace the `tappium.com.OpenHikes` prefix of their bundle identifiers and of `WKCompanionAppBundleIdentifier` in `OpenHikesWatch/Info.plist`.
2. Enable WeatherKit for the app's App ID under both **App Services** and **App Capabilities** in Certificates, Identifiers & Profiles, then refresh signing. Until then WeatherKit answers HTTP 401.
3. If your team can't use the two App Groups, replace each one in its entitlements and its constant. A mismatch fails silently, leaving the widget or the complication nothing to draw.
   - `group.tappium.com.OpenHikes` (app and widget): `OpenHikes/OpenHikes.entitlements`, `OpenWidgetExtension.entitlements` and `SharedStore.appGroupID`
   - `group.tappium.com.OpenHikes.watch` (watch and complication): `OpenHikesWatch/OpenHikesWatch.entitlements`, `OpenHikesWatchWidgets/OpenHikesWatchWidgets.entitlements` and `WatchGlanceStore.appGroupID`
4. Xcode creates the iCloud container, `iCloud.tappium.com.OpenHikes`, on the first signed build, and SwiftData creates its development schema on first run. To use another container, replace it in `OpenHikes/OpenHikes.entitlements` and `CloudSyncCoordinator.containerIdentifier`.
5. For the paid map styles, `cp Secrets.example.plist OpenHikes/Secrets.plist` and add your keys. The copy is gitignored and must never be committed.
6. Build and run. The shared scheme runs against `OpenHikes.storekit`, so the Pro paywall works locally with no App Store Connect setup.

HealthKit and Time Sensitive Notifications need a portal step only if signing refuses them. Without the Time Sensitive entitlement, the severe-weather and off-trail warnings arrive at the ordinary level, which Focus silences. Keep your team's identifiers out of pull requests. Shipping Pro needs a matching subscription in App Store Connect and a Paid Apps agreement; *Platform contracts* in [`AGENTS.md`](AGENTS.md) has the rules.

## Recording demo

Take a simulator from the project's pool and run the app on it from Xcode. Tap the record button on the map (*Record a hike*, under *Make a trail*) and replay the bundled Thumsee route on that simulator:

```sh
udid="$(Scripts/sim-pool.sh acquire)"   # once, before running the app: every acquire closes it
Scripts/sim-pool.sh status              # which OpenHikes Pool <n> to choose in Xcode

Scripts/simulate-hike.sh start --device "$udid"              # ~1.7 km accelerated preview
Scripts/simulate-hike.sh --full --speed 4 --device "$udid"   # the complete 9.3 km route
Scripts/simulate-hike.sh stop --device "$udid"               # stop and clear location playback

Scripts/sim-pool.sh release             # when you are done: shut it down and give it back
```

`OpenHikes/SimulatedLocations/ThumseeWalkWithStop.gpx` is a walk with a six-minute stop in it, for watching Auto-Pause: replay it with `--route`, `--full`, `--speed 1.4` and the same `--device`.

`--help` lists the options for another route, speed, interval or point count. *A second session on this machine* in [`AGENTS.md`](AGENTS.md) has the pool's rules.

## Build and test

```sh
# The app with its widget and watch app; a generic destination needs no simulator
xcodebuild build -project OpenHikes.xcodeproj -scheme OpenHikes \
  -destination 'generic/platform=iOS Simulator' -derivedDataPath DerivedData

# Strict SwiftLint, as CI runs it (--fix corrects what it can)
Scripts/lint.sh
```

The tests, the optional tools and what CI runs are under *Build and test* in [`AGENTS.md`](AGENTS.md), with each command written the way CI runs it.

## Documentation

- [`AGENTS.md`](AGENTS.md): how code is written here, with the commands, the architecture and the decisions already settled.
- [`CONTRIBUTING.md`](CONTRIBUTING.md): the short path to a first change.
- [`OPERATIONS.md`](OPERATIONS.md): what is run by hand around the app, such as making a release, promoting the CloudKit schema and refreshing the tile server.
- [`SECURITY.md`](SECURITY.md): reporting a vulnerability, and what would be one in the public community database.
- [`Screenshots/README.md`](Screenshots/README.md): the App Store screenshot set.
- [Issues](https://github.com/ZsomborRajki/OpenHikes/issues): the open work.

## Project layout

| Path | What it holds |
|---|---|
| `OpenHikes/` | The iPhone and iPad app, one folder per product domain (`Hikes/`, `Recording/`, `Map/`, `Tiles/`, `Community/`…), with `App/` as the composition root |
| `OpenHikesData/` | A local package: what a hike is, with the SwiftData models, the schema and the route index |
| `OpenHikesShared/` | A local package compiled by the app, the widget and the watch |
| `OpenWidget/` | The Home Screen widget, the Live Activity and the Control Center toggle |
| `OpenHikesWatch/`, `OpenHikesWatchWidgets/` | The watch app, and its complication and Smart Stack widget |
| `OpenHikesTests/`, `OpenWidgetTests/` | App-hosted unit tests, in folders that mirror the app's |
| `OpenHikesUITests/` | UI automation |
| `Scripts/` | Lint, the test runners, the simulated hike, the screenshot capture, the build of the community's OpenStreetMap routes and the gates CI runs |
| `Screenshots/` | The App Store screenshot set |
| `docs/` | Pages that forward the old GitHub Pages addresses to [openhikes.app](https://openhikes.app/about/), where the app's page, privacy policy, terms and support page live, published from the [OpenHikes Web](https://github.com/ZsomborRajki/OpenHikesWeb) repository |

## License

The source is released under the [MIT License](LICENSE). The data and imagery the app shows are not ours to license:

- OpenStreetMap data is © OpenStreetMap contributors, under the [Open Database License](https://www.openstreetmap.org/copyright).
- The Stadia Maps and Thunderforest styles are used under their own terms.
- The heights given to a route that has none are produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved.
- The two *Hiking Routes* pictures on *Map Modes* (`OpenHikes/Assets.xcassets/MapModes*.imageset`) are crops of OpenStreetMap's standard map, one with the app's own hiking-route layer drawn over it, under the terms on OpenStreetMap's [copyright page](https://www.openstreetmap.org/copyright).
- Wikimedia Commons photographs are shown under the licence each one names, with its credit. The Wikipedia text on a place's card is CC BY-SA 4.0, linked to its article, and is never stored or shared.

The app displays the credit each provider requires (`OpenHikes/Tiles/TileAttribution.swift`). A fork that changes tile providers, or redistributes cached tiles, takes on those obligations itself.

The app ships `swift-algorithms`, `swift-collections`, `swift-async-algorithms` and `swift-numerics`, all Apache-2.0. SwiftLint runs at build time and is not linked.

## Contact

For feedback and suggestions, email [zsombor.rajki@gmail.com](mailto:zsombor.rajki@gmail.com) or open an [issue](https://github.com/ZsomborRajki/OpenHikes/issues).
