# TAK CAD (ATAK + WinTAK Dispatch System)

Cross-platform Computer-Aided Dispatch (CAD) plugin suite for the **TAK ecosystem** (**ATAK-CIV 5.8.0+** on Android and **WinTAK 5.8.0+** on Windows), operating natively over **Cursor-on-Target (CoT)** XML with zero external backend required.

## Key Features

### ATAK Plugin (Kotlin / Android)
- **Tactical HUD Overlay**: Glove-friendly bottom-left status toggle (`INACTIVE` / `PATROL` / `ASSIGNED`) and protected 1.5-second hold-to-trigger **SOS** button with automatic `<medevac>` CoT broadcast.
- **Side Panel (`DropDownReceiver`)**:
  - **Active Incident**: Single contextual stage button (`Accept` → `On Scene` → `Close`), native ATAK routing, ETA estimation, compressed photo attachments (`<= 1024 px`), and 1-tap quick reports (`Contact`, `Need Backup`, `All Clear`).
  - **Open Calls**: Priority-sorted call list with 1-tap self-assign.
  - **Create Call**: Category, priority, notes, and map coordinates.
  - **Tablet Dispatcher Mode**: Adaptive dispatcher tab on tablets (`sw >= 600dp`).
- **Radial Menu Integration**: Create a call directly from any map marker, shape, or friendly unit with dynamic `linked_uid` tracking.
- **Geofence Automation & Offline Queue**: Auto `ON_SCENE` at 50 m, patrol proximity alert at 200 m, Man Down sensor countdown, compact Mesh mode, and SQLite offline queue with timestamp-based conflict resolution.
- **Bilingual UI**: Instant `RU / EN` toggle.

### WinTAK Plugin (C# / .NET Framework 4.8 / WPF)
- **Bottom Incident Strip (`DockPane`)**: Filterable horizontal strip (`All`, `Unverified`, `Unassigned`, `Assigned`, `SOS`, `Archive`), live squad bar, premoderation (`Approve` / `Reject`), duplicate incident merge, and 1-click patrol assignment.
- **Detachable Personnel Window**: Multi-monitor roster with live status, squad, distance, ETA, battery, ping, and assign/unassign controls.
- **Incident Wallboard (TV Mode)**: Fullscreen (`F11`) multi-column incident wall and live report feed.
- **Map Pick & Context Menu**: Create incidents directly from the map (`Create from Map` mode or `Shift + Right-Click`).
- **AAR Export**: Export After-Action Report (HTML) of incidents and logs.

### Shared CoT Protocol
- Unified XML schema in [`docs/cot-schema.md`](docs/cot-schema.md) (`<dispatch_unit>`, `<dispatch_incident>`, `<medevac>`).
- Cross-platform parity tests in Kotlin (`dispatch-core`) and C# (`TakDispatch.Core.Tests`) verified against shared fixtures in [`docs/fixtures/`](docs/fixtures/).

## Repository Structure

```text
atak-cad/
├── atak-plugin/           # ATAK-CIV 5.8.0 Android plugin (Kotlin + Gradle)
│   ├── dispatch-core/     # Pure Kotlin CoT models, XML serializer & conflict resolver
│   └── app/               # ATAK plugin UI, HUD, radial menu, geofences, SQLite queue
├── wintak-plugin/         # WinTAK 5.8.0 Windows plugin (C# / .NET 4.8 / WPF)
│   ├── TakDispatch.Core/  # .NET Standard 2.0 CoT models & XML serializer
│   ├── TakDispatch.Core.Tests/
│   └── TakDispatch.WinTak/# MEF/Prism WPF plugin (DockPane, Wallboard, Personnel)
├── docs/                  # TZ, CoT XML schema, shared fixtures, QA & E2E reports
└── tools/                 # Release packager (package_release.py) & TAK simulator
```

## Building from Source

> **Note on Proprietary SDKs**: Neither the ATAK SDK nor the WinTAK SDK is included in this repository. Obtain them from [tak.gov](https://tak.gov).

### ATAK Plugin (ATAK-CIV 5.8.0)
1. Download the **ATAK-CIV 5.8.0 SDK** from [tak.gov](https://tak.gov).
2. Create `atak-plugin/local.properties`:
   ```properties
   sdk.dir=<path-to-android-sdk>
   sdk.path=<path-to-ATAK-CIV-5.8.0-SDK>
   takdev.plugin=<path-to-ATAK-CIV-5.8.0-SDK>/atak-gradle-takdev.jar
   ```
3. Build & test (JDK 17 required):
   ```bash
   cd atak-plugin
   ./gradlew assembleCivRelease testCivDebugUnitTest :dispatch-core:test
   ```
4. For production ATAK-CIV builds, package the clean source archive via `python tools/package_release.py` and submit `dist/TakCad-atak-source.zip` to the **TAK.gov Third Party Pipeline**.

### WinTAK Plugin (WinTAK 5.8.0)
1. Download the **WinTAK 5.8.0 SDK** from [tak.gov](https://tak.gov) and register its local NuGet folder:
   ```powershell
   dotnet nuget add source <path-to-wintak-sdk>\NuGet -n WinTakLocalSdk
   ```
2. Build & test:
   ```powershell
   cd wintak-plugin
   dotnet build -c Release
   dotnet test -c Release
   ```
3. Install into WinTAK:
   - Copy `TakDispatch.WinTak.dll` to `<WinTAK>\Plugins\`
   - Copy `TakDispatch.Core.dll` to `<WinTAK>\` (next to `WinTAK.exe`)
   - Launch WinTAK.

## License

Source code in this repository is original work for TAK CAD. Proprietary TAK SDK binaries and documentation are excluded and remain subject to their respective TAK Product Center licenses.
