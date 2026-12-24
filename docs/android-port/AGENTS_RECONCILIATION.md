# AGENTS.md Reconciliation Report (Finding A-01)

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` @ `7181846e` (tracking `origin/feature/android-port`) |
| **Audit Finding** | A-01 (Repository integrity / contributor guide rewrite) |
| **Date** | 2026-12-24 |
| **Status** | **RESOLVED.** Original 1,944-line `AGENTS.md` restored from `HEAD`. IBM Bob rules preserved separately in `.bob/`. `.bob/` excluded via `.gitignore`. Step 15 not started. |

---

## 1. Original AGENTS.md Summary

The committed `AGENTS.md` at `HEAD` (`7181846e`, identical to `origin/feature/android-port` and `upstream/main`) is the authoritative contributor guide and engineering manual for OpenHikes.

- **Size**: 1,944 lines | 18,753 words | 125,381 characters (~125 KB).
- **Role**: Single source of truth for architectural contracts, settled design decisions, Apple platform integration rules, CloudKit schema moderation, FOSS map data licensing and attribution, energy policy, test isolation seams, and release gates.
- **Repository Citations**: Explicitly cited by section name in:
  - `README.md` (lines 49, 68, 81, 85)
  - `CONTRIBUTING.md` (lines 9, 24, 34, 50, 57, 61, 74)
  - `OPERATIONS.md` (lines 9, 11, 38, 67, 71, 137, 183, 200, 206, 233, 259)
  - `SECURITY.md` (line 31)
  - `.github/PULL_REQUEST_TEMPLATE.md` (lines 3, 20)
  - `.github/workflows/{ci,codeql,testflight}.yml`
  - Over 100 source code and unit test comments across `OpenHikes/`, `OpenHikesData/`, `OpenHikesShared/`, `OpenHikesWatch/`, and `OpenWidget/`.

### Key Sections in Original AGENTS.md
1. **House rules**: Critical non-negotiable rules (simulator pool usage, `-only-testing` scoping, synchronized target directories, render isolation, single suite per file, no sleep barriers, test seams, Watch app test policy).
2. **Build and test**: Complete reproducible command reference for SwiftLint, sim-pool allocation, unit tests, package tests, script tests, watch builds, UI automation, and release procedures.
3. **Architecture**: Subsystem layout, target dependency graph, widget/Live Activity constraints, persistence layers, and sync boundaries.
4. **Conventions**: Deployment floor, concurrency model, map modal placement, tile pipeline, offline country archive partitioning, accessibility requirements, and platform contracts.
5. **Render isolation, in practice**: High-frequency GPS state separation, `@Observable` view models, and `StoredSettings` rules.
6. **Energy policies in force**: GPS duty cycling, background execution, and battery conservation invariants.
7. **Schema and migration policy**: SwiftData and CloudKit production schema freeze rules, unmirrored local state isolation, and migration handling.
8. **The community feature**: CloudKit schema as moderation gate, OpenStreetMap and Wikimedia Commons attribution rules, trail squares, place squares, elevation squares (Copernicus DEM licence obligations).
9. **The watch app**: Connectivity, pass-through architecture, and independent test boundary.
10. **Settled decisions — do not re-raise**: List of permanently closed architectural and UX debates with rationale.
11. **Documentation**: Single-source-of-truth ownership table across the entire repository.

---

## 2. Local AGENTS.md Summary

Prior to resolution, the uncommitted working-copy `AGENTS.md` in the working tree was a condensed 71-line cheatsheet.

- **Size**: 71 lines | 358 words | 3,365 characters (~4.8 KB).
- **Structure**:
  - `## Commands`: 43 lines of common CLI commands (SwiftLint, sim-pool acquire/release, unit testing, package testing, UI testing, watch build).
  - `## Non-Obvious Project Conventions & Style`: 27 lines summarizing target synchronization, actor isolation, code formatting, testing assertions (`settleDelegateHop`, `isApproximatelyEqual`, `Fixture.hike`), UI patterns, and `Hike.replaceRoute(with:)`.
- **Origin and Cause**:
  - The content was byte-for-byte identical to `c:\IBM_Bob\AGENTS.md` and matched the mode-specific rule files in `OpenHikes/.bob/rules-{agent,ask,plan}/AGENTS.md`.
  - It was generated as an LLM context-window optimization for IBM Bob's workspace rules prompt injection (`<workspace_rules_agent>`), condensing repository rules into a compact summary.
  - During prior tool setup, the condensed rule summary replaced the root `AGENTS.md` in the workspace rather than residing strictly within tool-specific configuration directories (`.bob/`).

---

## 3. Differences

| Dimension | Committed `HEAD:AGENTS.md` | Local Working Copy `AGENTS.md` (Prior to Fix) |
|---|---|---|
| **Line Count** | 1,944 lines | 71 lines (-2,041 deletions, +49 insertions) |
| **File Size** | ~125 KB | ~4.8 KB |
| **Scope** | Complete contributor manual, architecture, licensing, and sync rules | Developer command & SwiftLint cheatsheet only |
| **Android / Rust Content** | None (pre-port iOS codebase) | None |
| **Cross-References** | All >100 internal and external citations valid | Broken (all cited section headings missing) |
| **CloudKit & Community** | Complete moderation & record schema specifications | Completely deleted |
| **Licensing & Attribution** | Detailed OSM, Wikimedia, Copernicus DEM contracts | Completely deleted |

---

## 4. Missing Original Sections (Identified During Audit)

The local rewrite had removed approximately 96% of the original document, including:
1. `## House rules` (expanded architectural and operational invariants)
2. `## Build and test` sub-sections: *Before trusting a run*, *CI*, *A second session on this machine*, *The iPhone Duo*, *The iPad*, *The Mac*, *UI automation*, *Writing tests*, *Lint and tools*, *Releasing*
3. `## Architecture`: *Layout and targets*, *The app*, *First-run tips*, *The widget and the Live Activity*, *Persistence and sync*
4. `## Conventions`: *Deployment floor*, *Concurrency*, *The map screen*, *Tiles*, *The offline countries*, *Accessibility*, *Platform contracts*
5. `## Render isolation, in practice`
6. `## Energy policies in force`
7. `## Schema and migration policy` (`### CloudKit`)
8. `## The community feature`: *The schema is the moderation gate*, *Rules that hold it up*, *Links to a hike*, *OpenStreetMap and Wikimedia Commons*, *The trail squares*, *The hiking-routes layer*, *The place squares*, *The trail graph*, *The elevation squares*
9. `## The watch app`
10. `## Settled decisions — do not re-raise`
11. `## Documentation`

---

## 5. Useful Local Instructions

Every rule in the 71-line local `AGENTS.md` was a faithful, high-density distillation of rules found in the original document:
- Fast CLI reference with exact flags (`-only-testing:`, `--package-path`, `-derivedDataPath DerivedData`).
- Core actor invariants (`SWIFT_DEFAULT_ACTOR_ISOLATION` defaults, `OpenHikesShared` nonisolation, and `onMainActor` delivery).
- Testing seams (`settleDelegateHop`, `Fixture.hike`, `isApproximatelyEqual(to:absoluteTolerance:)`).
- Persistence and mutation bottleneck (`Hike.replaceRoute(with:)` and `ModelContainer.openHikes(...)`).

**Assessment**: The local instructions contained no novel or uncommitted project facts. Their value was purely structural: providing a compact rule prompt that fits within LLM context limits without token bloat.

---

## 6. Resolution Summary (Finding A-01 Resolved)

With explicit user authorization, finding A-01 was resolved on 2026-12-24:

1. **Restoration of `AGENTS.md` from `HEAD`**:
   - Command executed: `git restore AGENTS.md`
   - Verified that working copy `AGENTS.md` is byte-for-byte identical to `HEAD:AGENTS.md` (`git diff HEAD -- AGENTS.md` is empty).
   - All 1,944 lines and >100 external cross-references from `README.md`, `CONTRIBUTING.md`, `OPERATIONS.md`, PR templates, workflows, and test files are completely intact.

2. **Preservation of IBM Bob Rules in Dedicated Directories**:
   - The concise, mode-specific agent rules were inspected and confirmed intact under:
     - `.bob/rules-agent/AGENTS.md` (1,528 bytes)
     - `.bob/rules-ask/AGENTS.md` (1,135 bytes)
     - `.bob/rules-plan/AGENTS.md` (1,162 bytes)
   - These files remain active for IBM Bob's `<workspace_rules_agent>` prompt injection without affecting repository tracked files.

3. **Exclusion of `.bob/` in `.gitignore`**:
   - Added `.bob/` to the repository's root `.gitignore` directly following `.codex/`.
   - Verified with `git check-ignore -v .bob/ .bob/rules-agent/AGENTS.md AGENTS.md` that `.bob/` is ignored while `AGENTS.md` remains tracked.

---

## 7. Architectural Decision: Future Instruction Placement

To prevent future collisions between repository-wide contributor documentation, tool-specific configurations, and the ongoing Android port:

```
┌────────────────────────────────────────────────────────┐
│               Repository AGENTS.md (Root)              │
│       Committed, Full Contributor & Architecture       │
│       Specification (1,944 lines) + High-Level Index   │
└───────────────────────────────────┬────────────────────┘
                                    │
             ┌──────────────────────┴──────────────────────┐
             │                                             │
             ▼                                             ▼
┌──────────────────────────────┐             ┌──────────────────────────────┐
│  AI Agent Prompt Overlays    │             │  docs/android-port/ Guides   │
│  (.bob/rules-*/, ignored)    │             │  DEVELOPER_SETUP.md (Setup)  │
│  Compact, mode-specific rule │             │  ARCHITECTURE.md (As-Built)  │
│  summaries (Untracked)       │             │  TESTING.md, CI.md, etc.     │
└──────────────────────────────┘             └──────────────────────────────┘
```

1. **Root `AGENTS.md`**: Remains the authoritative contributor guide and architectural manual for the project. When Android port documentation is integrated, `AGENTS.md` will link to dedicated Android port documents rather than replacing existing iOS contracts.
2. **Android & Rust Developer Setup**: Detailed build toolchain requirements (JDK 17, Android SDK 35, NDK 26.1, Rust 1.100.1, CMake, Windows linker workarounds) belong in `docs/android-port/DEVELOPER_SETUP.md`.
3. **Android & Rust Architecture**: As-built module graph, Room database schemas, MapLibre integration, foreground service recording state machine, and UniFFI/JNA bindings belong in `docs/android-port/ARCHITECTURE.md`.
4. **IBM Bob Rules**: Agent-specific prompt rule summaries remain isolated under `.bob/` and are excluded from Git via `.gitignore`.
