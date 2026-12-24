# OpenHikes Android & Wear OS Port: Porting Risks & Mitigation Strategy

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Risk analysis reference (Step 12 design with as-built Step 14C status notes) |
| **Last Reconciled** | 2026-12-24 |

> **Planning & Risk Reference**: This document identifies platform risks analyzed during Step 12 and the mitigation strategies implemented in the Android port. Section 2.1 notes the actual as-built decisions for background service lifecycles and permissions.

---

## 1. Risk Matrix Overview

| Risk Category | Risk Severity | Probability | Impact Area | Primary Mitigation |
|---|---|---|---|---|
| **OEM Background Process Killing** | **Critical (P0)** | Very High | GPS Recording & Live Navigation | Foreground Service + Room Checkpoint Crash Recovery |
| **Vector Tile Engine Performance** | **High (P1)** | High | Map Smoothness & Frame Rate | MapLibre Native SDK (OpenGL / Vulkan) |
| **CloudKit Backend Independence** | **High (P1)** | Certain | Community Sharing & Cloud Sync | CloudKit Web Services REST Bridge or Supabase/Firebase Adapter |
| **Health Connect Permission Churn** | **Medium (P2)** | High | Workout & Health Sync | Graceful degradation + Wear Health Services caching |
| **Floating Point & Geodesy Drift** | **Medium (P2)** | Moderate | Distance & Route Profile Parity | Shared Rust math core (`openhikes-core` with pure `libm`) |
| **Wear OS Battery & Thermal Throttling**| **High (P1)** | High | Standalone Smartwatch Recording | Batch GPS sampling + Passive Sensor Listeners |

---

## 2. Granular Risk Analysis & Mitigation

### 2.1 OEM Background Execution & Process Killing (P0)

- **Risk Description**:
  Android OEMs (specifically Samsung OneUI, Xiaomi HyperOS, Oppo ColorOS, Vivo Funtouch) enforce background process termination policies. Foreground Services can be killed if memory pressure occurs or background restrictions are enforced.
- **As-Built Mitigation (Step 14C)**:
  1. **Foreground Service**: `LocationTrackingService` runs with `foregroundServiceType="location"` and a persistent ongoing notification displaying live elapsed time and distance.
  2. **`START_NOT_STICKY` Strategy**: Rather than relying on `START_STICKY` OS service restarts (which can relaunch in an inconsistent state without intent extras), the service is `START_NOT_STICKY`.
  3. **Room Checkpoint Recovery**: `RecordingController` flushes periodic checkpoints and GPS fixes directly into `recording_sessions` and `recording_points` Room tables. If the process is terminated, `RecordingController.restore()` automatically recovers the session in `PAUSED` state upon next application launch.
  4. **Permissions**: Standard precise location (`ACCESS_FINE_LOCATION`) is required. Background location (`ACCESS_BACKGROUND_LOCATION`) is deliberately **not** requested, ensuring transparent foreground-only tracking while avoiding Play Store policy restrictions.

---

### 2.2 Vector Tile Engine & Shading Performance (P1)

- **Risk Description**:
  Executing high-performance vector tile rendering or protobuf decoding in pure JVM Kotlin would introduce garbage collection pressure and frame drops.
- **As-Built Mitigation (Steps 14A–14B)**:
  - **MapLibre Native Android SDK**: Map presentation is powered by MapLibre Native's C++ rendering engine (`MapView`), delivering 60 FPS OpenGL/Vulkan rendering.
  - **Rust Native Core (`openhikes-core`)**: Pure-Rust algorithms compiled via NDK for all 4 ABIs handle geodesy, RDP simplification, and GPX processing with zero GC overhead.

---

### 2.3 CloudKit Sync & Community Backend (P1)

- **Risk Description**:
  iOS relies on Apple CloudKit Private and Public Databases. Android lacks a first-party CloudKit client SDK.
- **Mitigation Strategy (Planned)**:
  - Interact with CloudKit Public Database via **CloudKit Web Services REST API** or an intermediate Cloudflare Worker proxy (`https://api.openhikes.app/v1/community`).
  - Provide local export/import via Storage Access Framework for private user backups.

---

### 2.4 Wear OS Battery & Sensor Coordination (P1)

- **Risk Description**:
  Continuous standalone GPS tracking on Wear OS smartwatches can deplete small batteries (300–450 mAh) rapidly.
- **Mitigation Strategy (Planned)**:
  - Leverage **Health Services for Wear OS** (`ExerciseClient`) to offload GPS acquisition to low-power co-processors.
  - Apply `WatchTrackerHandle` in Rust for efficient off-main route snapping.

---

### 2.5 Storage Scoping & Photo Access (P2)

- **As-Built Mitigation**:
  - App-specific internal storage (`context.filesDir` and Room SQLite database) is used for all internal hike metadata and checkpoints.
  - Storage Access Framework (SAF) document picker (`ACTION_OPEN_DOCUMENT` / `ACTION_CREATE_DOCUMENT`) will be used for GPX import/export.
  - Android Photo Picker (`ActivityResultContracts.PickVisualMedia`) will be used for photo selection without requiring broad storage permissions.
