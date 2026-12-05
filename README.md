# ◈ TikTok-Moduled

### Patch TikTok APKs and manage Android modules

<p align="center">
  <strong>Patch · Sign · Install · Extend</strong><br>
  A transparent APK patcher, runtime bootstrap and module manager for Android.
</p>

<p align="center">
  <a href="https://github.com/RubCut/TIkTok-Moduled/actions/workflows/ci.yml"><img src="https://github.com/RubCut/TIkTok-Moduled/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-AGPL--3.0-6750A4.svg" alt="AGPL-3.0"></a>
  <img src="https://img.shields.io/badge/platform-Android-3DDC84.svg" alt="Android">
  <img src="https://img.shields.io/badge/UI-Material%203-6750A4.svg" alt="Material 3">
</p>

TModules is an Android app for patching a TikTok APK with a runtime, then
installing and managing DEX modules. It supports ARM64 and ARMv7 devices;
DEX modules do not need an architecture-specific rebuild.

> [!IMPORTANT]
> A patched TikTok APK may use a different signing certificate from the original.
> Android may require uninstalling the original TikTok before installing the
> patched APK. Back up anything important first.

**[Download TModules and read release notes](https://github.com/RubCut/TIkTok-Moduled/releases/latest)** · [All releases](https://github.com/RubCut/TIkTok-Moduled/releases)

## ✦ What is it?

TikTok-Moduled adds a small, inspectable module layer to an Android host. The
manager analyzes an APK without modifying the input, shows a patch plan, adds
the runtime payload, signs the result, and verifies the output before publishing it.

The project is designed around three principles:

| Principle | What it means in practice |
| --- | --- |
| **Visible changes** | The manager shows the manifest diff, selected ABI and runtime entry while keeping signing identifiers out of routine UI and reports. |
| **Safe failure** | The original APK is never overwritten; failed verification never publishes an output. |
| **Replaceable modules** | Modules are packaged separately, installed disabled, and enabled only after trust confirmation. |

## ◈ Features

- **Native Material 3 manager** with patcher, module storage, catalog, diagnostics and settings organized into six sections with explanations.
- **English, Russian and Ukrainian**, a black OLED theme, and Google Sans / Google Sans Flex screen titles.
- **APK analysis and planning** before any write operation.
- **Runtime DEX injection** as the next `classesN.dex` entry, with duplicate/repatch checks.
- **Host Application preserved** with bootstrap inserted after `attachBaseContext`.
- **ARM64 and ARMv7 support** for the manager, patcher and Pine ART hook backend.
- **Automatic first-run signing key** stored in the manager's private storage and reused for updates.
- **Custom signing** through an imported JKS or PKCS#12 keystore, alias selection and in-memory passwords.
- **APK Signature Scheme v1/v2/v3** signing followed by verification.
- **Safe mode, crash reports, module snapshots and a manager ↔ runtime bridge**.
- **Modules installed separately** from files or the official catalog; no module packages are bundled into the manager.
- **APK and split APK bundles** with verification, patching, installation and export of the complete APK set.
- **Per-module factory config files** applied on first install and restored with **Reset config**.
- **Official catalog with author-hosted modules** updated hourly from approved `module.json` URLs.

## ▲ Install and patch

1. Download and install the manager APK from the [latest release](https://github.com/RubCut/TIkTok-Moduled/releases/latest).
2. Open **Patcher**, select the original TikTok APK and choose the ABI for your device.
3. Review the patch plan, then tap **Patch and sign**.
4. Install the patched APK produced by TModules.
5. Install modules from **Modules** or **Catalog**, enable the ones you want, and tap **Apply changes**.

Updating the manager while keeping its data requires an APK signed with the same
certificate as the installed app. Check the [release notes](https://github.com/RubCut/TIkTok-Moduled/releases/latest)
for update instructions. The patched TikTok APK has its own signing key; keep
that key backed up for future patched APK updates.

## Build from source

### 1. Build the manager

Use the JDK configured in the [CI workflow](.github/workflows/ci.yml) and the
Android SDK versions defined in [`build.gradle`](build.gradle). Then run:

```bash
./gradlew :manager:assembleDebug
```

The source-built RubPine payload uses Android NDK `28.2.13676358` and CMake
`3.22.1`, pinned in [`rubpine/build.gradle`](rubpine/build.gradle). CI installs
both versions before building.

The APK is written to:

```text
manager/build/outputs/apk/debug/manager-debug.apk
```

No APKs are committed to this repository.

### 2. Patch a host APK

1. Install and open **TModules**.
2. Open **Patcher** and choose the original APK.
3. Select the ABI(s) required by the target device.
4. Review the generated plan and manifest diff.
5. Keep the generated signing key, or choose **Use custom keystore**.
6. Confirm **Patch and sign**.
7. Find the verified result in `/storage/emulated/0/tmoduled`.

The default development key is generated once on the first patcher start and is
reused. This allows later builds to update without changing the certificate.
For a release identity, import your own keystore; passwords are not written to
logs or reports.

> [!TIP]
> Keep the keystore and its backup safe. Android does not allow an update when
> the new APK is signed by a different certificate.

## ⌘ Build and test

```bash
# JVM tests
./gradlew ciTest

# Manager and demo APKs
./gradlew ciAssembleDebug

# Optional module packages
./gradlew :sample-module:packageModule \
  :region-module:packageModule \
  :inapp-manager:packageModule

# Standalone profile banner module
./gradlew :always-on-banner-module:test :always-on-banner-module:packageModule

# Standalone ad filtering module (import its ZIP through the manager)
./gradlew :ad-block-module:test :ad-block-module:packageModule

# TikTok You user badges (import its ZIP through the manager)
./gradlew :tiktok-you-badges-module:test :tiktok-you-badges-module:packageModule

# Standalone TikTok You community badges (import its ZIP through the manager)
./gradlew :tiktokyou-badges-module:test :tiktokyou-badges-module:packageModule
```

The runtime payload is assembled automatically by `:manager:bundleRuntimeDex`.
It contains the runtime, `core`, `module-api`, Pine classes and the native
libraries needed by the selected ARM ABIs.

Build memory, worker and compiler settings are defined in
[`gradle.properties`](gradle.properties). Forked test and D8 JVMs have separate
heap limits configured in [`build.gradle`](build.gradle) and
[`manager/build.gradle`](manager/build.gradle). These limits apply per process;
native memory and filesystem cache add to the total. Run one Gradle command at
a time. Raising a heap limit or starting several builds increases total memory use.

Keep SDK/JDK installations and temporary APK files on disk when `/tmp` is
tmpfs. Set `TMPDIR` and `JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=<on-disk-directory>`
for verification runs. See [TikTok acceptance](docs/TIKTOK_VERIFICATION.md) for
the real APK test, total memory limits and the remaining device checks.

## ◇ Project map

| Module | Responsibility |
| --- | --- |
| `manager` | TModules Android application, patcher UI, module storage and catalog |
| `patcher` | APK analysis, binary XML editing, repacking, signing and verification |
| `runtime` | Host bootstrap, DEX loading, module lifecycle, diagnostics and hooks |
| `core` | Limits, hashes, manifests, snapshots, bridge and validation rules |
| `module-api` | Stable author-facing module API (`apiVersion: 1`) |
| `standalone-ui` | Shared Material 3 components |
| `sample-module` | Minimal authoring example |
| `region-module` | Configurable region and telephony module |
| `always-on-banner-module` | Standalone profile banner flags with reader discovery across updates |
| `ad-block-module` | Standalone ad post/search-card filtering and splash ad flags ([details](docs/AD_BLOCK_MODULE.md)) |
| `tiktok-you-badges-module` | Public TikTok You user badges with custom images and offline cache ([details](docs/TIKTOK_YOU_BADGES_MODULE.md)) |
| `tiktokyou-badges-module` | TikTok You community badges by account UID, with an offline cache ([details](docs/TIKTOKYOU_BADGES_MODULE.md)) |
| `auto-streak-module` | TikTok streak auto-renewal |
| `video-date-module` | Video publication date display |
| `inapp-manager` | Optional manager module running inside the host |
| `site` | Static module catalog |

## ⚙ Compatibility

- **Android requirements:** SDK and minimum API settings are defined in
  [`build.gradle`](build.gradle).
- **Supported ABIs:** `arm64-v8a` and `armeabi-v7a` for the manager and runtime hook.
- **Hook backend:** dependencies and Android version checks are defined in
  [`runtime/build.gradle`](runtime/build.gradle) and
  [`PineHookBackend.java`](runtime/src/main/java/dev/moduled/runtime/PineHookBackend.java).
  See the [release notes](https://github.com/RubCut/TIkTok-Moduled/releases/latest)
  for device checks for the release you install.
- **Module formats:** Java/Kotlin DEX modules are ABI-independent. A module that
  includes its own native `.so` must provide a library for the device ABI.
- **Input:** APKs and supported split APK bundles are verified before patching;
  all APKs in a set are signed with the same key. See [supported formats and limits](docs/APK_SETS.md).
- **Target versions:** compatibility is analyzed from the selected APK. The
  project does not pretend that every TikTok release has the same internals.

An x86 emulator can build and inspect the manager, but it cannot validate ARM
native libraries or device-specific TikTok behavior. Device checks apply to the
tested configuration; module compatibility also depends on its code and the
TikTok version.

## ▣ Trust and privacy

Modules execute inside the host process and therefore have the host's Android
permissions. Installations from files or catalogs start **disabled**. Review a
module's descriptor, capabilities and archive hash before enabling it.

The manager keeps signing material in private app storage. Fingerprints, aliases,
private keys and passwords are not shown; technical reports are collapsed by
default. The input APK is copied to a working directory; it is not edited in
place.

## Documentation

- [`docs/MANAGER_SETTINGS.md`](docs/MANAGER_SETTINGS.md) — settings sections and behavior
- [`docs/manager-updates.md`](docs/manager-updates.md) — manager updates and release procedure
- [`docs/LOCALIZATION.md`](docs/LOCALIZATION.md) — supported languages
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — components and data flows
- [`docs/MODULE_AUTHORING.md`](docs/MODULE_AUTHORING.md) — module author guide
- [`docs/REGION_MODULE.md`](docs/REGION_MODULE.md) — region module config and limits
- [`docs/ALWAYS_ON_BANNER_MODULE.md`](docs/ALWAYS_ON_BANNER_MODULE.md) — profile banner module and update compatibility
- [`docs/DELIVERY.md`](docs/DELIVERY.md) — delivery and artifact checklist
- [`docs/NFR_METHOD.md`](docs/NFR_METHOD.md) — performance test method
- [`docs/adr/`](docs/adr/) — recorded architecture decisions
- [`site/descriptors/README.md`](site/descriptors/README.md) — catalog descriptors

## License

TikTok-Moduled is distributed under the [GNU AGPL v3.0](LICENSE).
