# Contributing to OpenHikes

Thanks for taking an interest. OpenHikes is a small, opinionated codebase, and
most of what a contribution needs to know is already written down — this file
points at it rather than repeating it.

- [`README.md`](README.md) — what the app is, what it needs, how to build and
  run it, and what lives where.
- [`AGENTS.md`](AGENTS.md) — the commands, the architecture rules, the
  conventions, and the decisions that have already been settled and should not
  be re-opened. It is written for coding agents and serves people just as well.
- [`docs/android-port/README.md`](docs/android-port/README.md) — contributor guide,
  architecture, developer setup, and roadmap for the Android port in `android/`.
- [GitHub issues](https://github.com/ZsomborRajki/OpenHikes/issues) — the open
  work: bugs, missing features, and product decisions that are still open. A
  good place to find something worth doing.

## Before you start

Open an issue first for anything larger than a fix. The app has a deliberate
scope — local-first, iPhone and iPad with an Apple Watch companion and nothing
else, no OpenHikes account — and a feature that does not fit it is better
discussed before it is written. Sharing a hike to the
community is the one thing that leaves the device for a database the developer
owns, and it is an exception argued for in *The community feature* in
[`AGENTS.md`](AGENTS.md) rather than a precedent for the next one.

## Setting up

See [Requirements](README.md#requirements) and [Setup](README.md#setup). For Android port development, see [Android Developer Setup](docs/android-port/DEVELOPER_SETUP.md).

## Before you open a pull request

Run strict SwiftLint (`Scripts/lint.sh`), the app and widget unit tests, and
both local packages with warnings as errors. Copy the commands from *Build and
test* in [`AGENTS.md`](AGENTS.md), which writes them the way CI runs them,
rather than from memory: the unit tests take a simulator from
`Scripts/sim-pool.sh` in the same shell and build into the checkout's own
`DerivedData` (*A second session on this machine* says why). Give the
simulator back with `Scripts/sim-pool.sh release` when you are done testing.

`Scripts/install-git-hooks.sh` installs an opt-in pre-push hook that runs the
linter for you.

Changing something under `Scripts/` rather than the app? CI runs the shell
scripts' own tests too (`Scripts/run-script-tests.sh`), and nothing above
touches them.

The functional UI automation stays out of CI because a shared runner makes real
gestures and timing-sensitive waits slow and unreliable. Run
`Scripts/run-ui-tests.sh --all` locally, on your pool device and derived data
(*UI automation* in `AGENTS.md`), when you touch recording, the map, or
anything on the render path.

A change on the render path is measured rather than argued: run the tests that
reach it under `Scripts/render-trace.sh` on `main` and on your branch, and
compare with `--baseline`. The report says which SwiftUI bodies each step of
each test made the app evaluate, and which property made them; *Render
isolation, in practice* in `AGENTS.md` says how to run and read it.

## Writing code here

Read *House rules* in [`AGENTS.md`](AGENTS.md) first: they are the ones that
catch people out. Then read *Conventions* and the section on the area you are
changing. The linter enforces what it can.

A new test suite goes in a file named after its type. Only `OpenHikesUITests`
uses XCTest, because Apple's UI automation and launch metrics are not available
through Swift Testing.

## Commits and pull requests

- Keep a pull request to one subject, and say what you did and how you know it
  works. The template asks for exactly that.
- Documentation is owned by exactly one file each — see the *Documentation*
  section of `AGENTS.md` before adding a fact to two places. Open work
  belongs in an issue, not in a checked-in list.
- Do not commit API keys, or anything else that belongs to you rather than to
  the repository.

## Licence

By contributing you agree that your contribution is licensed under the
[MIT License](LICENSE), like the rest of the repository.
