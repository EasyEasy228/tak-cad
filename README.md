# TAK CAD — Cross-Platform Dispatch Suite (ATAK + WinTAK + TAKX)

Cross-platform **Computer-Aided Dispatch (CAD)** plugin suite for the **TAK ecosystem** (**ATAK-CIV 5.8.0+** on Android, **WinTAK 5.8.0+** on Windows, and **TAKX 5.8.0+** on Windows/Linux), operating natively over **Cursor-on-Target (CoT)** XML with zero external backend required.

> **Pre-built binaries** (including the **TAK.gov-signed ATAK-CIV 5.8.0 APK**, WinTAK 5.8.0 DLLs, and TAKX 5.8.0 JAR) are available in [**Releases**](https://github.com/EasyEasy228/tak-cad/releases).

## Key Features

### ATAK Plugin (Kotlin / Android — ATAK-CIV 5.8.0)
- **Tactical HUD Overlay**: Glove-friendly bottom-left status toggle (`INACTIVE` / `PATROL` / `ASSIGNED`) and protected 1.5-second hold-to-trigger **SOS** button with automatic `<medevac>` CoT broadcast.
- **Side Panel (`DropDownReceiver`)**:
  - **Active Incident**: Single contextual stage button (`Accept` → `On Scene` → `Close`), native ATAK routing, ETA estimation, compressed photo attachments (`<= 1024 px`), and 1-tap quick reports (`Contact`, `Need Backup`, `All Clear`).
  - **Open Calls**: Priority-sorted call list with 1-tap self-assign.
  - **Create Call**: Category, priority, notes, and map coordinates.
  - **Tablet Dispatcher Mode**: Adaptive dispatcher tab on tablets (`sw >= 600dp`).
- **Radial Menu Integration**: Create a call directly from any map marker, shape, or friendly unit with dynamic `linked_uid` tracking.
- **Geofence Automation & Offline Queue**: Auto `ON_SCENE` at 50 m, patrol proximity alert at 200 m, Man Down sensor countdown, compact Mesh mode, and SQLite offline queue with timestamp-based conflict resolution.
- **Bilingual UI**: Instant `RU / EN` toggle.

### WinTAK Plugin (C# / .NET Framework 4.8 / WPF — WinTAK 5.8.0)
- **Bottom Incident Strip (`DockPane`)**: Filterable horizontal strip (`All`, `Unverified`, `Unassigned`, `Assigned`, `SOS`, `Archive`), live squad bar, premoderation (`Approve` / `Reject`), duplicate incident merge, and 1-click patrol assignment.
- **Detachable Personnel Window**: Multi-monitor roster with live status, squad, distance, ETA, battery, ping, and assign/unassign controls.
- **Incident Wallboard (TV Mode)**: Fullscreen (`F11`) multi-column incident wall and live report feed.
- **Map Pick & Context Menu**: Create incidents directly from the map (`Create from Map` mode or `Shift + Right-Click`).
- **AAR Export**: Export After-Action Report (HTML) of incidents and logs.

### TAKX Plugin (Kotlin / JVM / Swing — TAKX 5.8.0)
- **Native TAKX Plugin (`plugin.takcad-1.0.0.jar`)**: Shares the exact `dispatch-core` CoT library with ATAK.
- **Dispatcher Strip & Squad Bar**: Docked bottom panel via `IUISpaceManager`, live CoT sync via `ICommonCommoManager`, and native SOS toast alerts via `INotificationService`.
- **Full Feature Parity**: Premoderation, duplicate merge, Wallboard TV mode (`F11`) with live report feed, detachable Personnel window (distance, ETA, ping, always-on-top), and HTML AAR export.

### Shared CoT Protocol
- Unified XML schema in [`docs/cot-schema.md`](docs/cot-schema.md) (`<dispatch_unit>`, `<dispatch_incident>`, `<medevac>`).
- Cross-platform parity tests in Kotlin (`dispatch-core`) and C# (`TakDispatch.Core.Tests`) verified against shared fixtures in [`docs/fixtures/`](docs/fixtures/).

## Repository Structure

```text
tak-cad/
├── atak-plugin/           # ATAK-CIV 5.8.0 Android plugin (Kotlin + Gradle)
│   ├── dispatch-core/     # Shared Kotlin/JVM CoT models, XML serializer & conflict resolver
│   └── app/               # ATAK UI, HUD, radial menu, geofences, SQLite queue
├── wintak-plugin/         # WinTAK 5.8.0 Windows plugin (C# / .NET 4.8 / WPF)
│   ├── TakDispatch.Core/  # .NET Standard 2.0 CoT models & XML serializer
│   ├── TakDispatch.Core.Tests/
│   └── TakDispatch.WinTak/# MEF/Prism WPF plugin (DockPane, Wallboard, Personnel)
├── takx-plugin/           # TAKX 5.8.0 desktop plugin (Kotlin / JVM / Swing, shares dispatch-core)
├── docs/                  # TZ, CoT XML schema, shared fixtures, QA & E2E reports
└── tools/                 # Release packager (package_release.py) & TAK simulator
```

## Quick Installation (Pre-built Releases)

Download the latest binaries from [**Releases**](https://github.com/EasyEasy228/tak-cad/releases):

- **ATAK-CIV 5.8.0**: Install `ATAK-Plugin-TakCad-1.0.0-ATAK-5.8.0-civ-signed.apk` → open ATAK → **Tools → Plugins** → sync & load **TAK CAD**.
- **WinTAK 5.8.0**: Unzip `TakCad-wintak-release.zip`, copy `TakDispatch.WinTak.dll` to `<WinTAK>\Plugins\` and `TakDispatch.Core.dll` to `<WinTAK>\` (next to `WinTAK.exe`), then launch WinTAK.
- **TAKX 5.8.0**: Copy `plugin.takcad-1.0.0.jar` into `<TAKX>\plugins\`, launch TAKX, and start **TAK CAD** in **Plugins**.

## Building from Source

> **Note on Proprietary SDKs**: ATAK, WinTAK, and TAKX SDKs/binaries are not included in this repository. Obtain them from [tak.gov](https://tak.gov).

### ATAK Plugin (ATAK-CIV 5.8.0)
1. Download the **ATAK-CIV 5.8.0 SDK** from [tak.gov](https://tak.gov).
2. Create `atak-plugin/local.properties`:
   ```properties
   sdk.dir=<path-to-android-sdk>
   sdk.path=<path-to-ATAK-CIV-5.8.0-SDK>
   takdev.plugin=<path-to-ATAK-CIV-5.8.0-SDK>/atak-gradle-takdev.jar
   ```
3. Build & test (JDK 17):
   ```bash
   cd atak-plugin
   ./gradlew assembleCivRelease testCivDebugUnitTest :dispatch-core:test
   ```
4. To sign for production ATAK-CIV, run `python tools/package_release.py` and submit `dist/TakCad-atak-source.zip` to the **TAK.gov Third Party Pipeline**.

### WinTAK Plugin (WinTAK 5.8.0)
1. Download the **WinTAK 5.8.0 SDK** from [tak.gov](https://tak.gov) and register its local NuGet feed:
   ```powershell
   dotnet nuget add source <path-to-wintak-sdk>\NuGet -n WinTakLocalSdk
   ```
2. Build & test:
   ```powershell
   cd wintak-plugin
   dotnet build -c Release
   dotnet test -c Release
   ```

### TAKX Plugin (TAKX 5.8.0)
1. Install **TAKX 5.8.0** (JDK 17) and set `TAKX_DIR` (or pass `-Ptakx.dir=<path-to-TAKX>`).
2. Build:
   ```bash
   cd takx-plugin
   ./gradlew jar :dispatch-core:test
   ```
3. Copy `takx-plugin/build/libs/plugin.takcad-1.0.0.jar` to `<TAKX>/plugins/`.

## License

Source code in this repository is original work for TAK CAD. Proprietary TAK SDK binaries and documentation are excluded and remain subject to their respective TAK Product Center licenses.
