# APK and split APK sets

The native patcher accepts an APK or an unencrypted ZIP-based APKM, XAPK or APKS
containing one base APK and its configuration/feature splits. Selection uses
Android's document picker. Download a coherent APK or bundle from a source you
trust before selecting it; the manager no longer downloads from APKMirror.

Every APK in a set is analyzed and its signature verified. Members must use the
same package, version code and signer certificates. There must be exactly one
base, unique split names, and every declared `uses-split`/`configForSplit`
dependency must be present and dependency cycles are rejected. Required split
types must also be supplied. Archive paths, entry CRCs, actual lengths, individual
APK limits (512 MiB), total APK bytes (1 GiB), and entry/member counts are checked.
Extraction uses generated filenames in a private temporary directory.

Only the base APK receives the runtime patch. Split manifests, DEX, resources,
assets and libraries remain in their original APKs. Old signatures are removed;
every member is signed with the same persistent or imported patching key and
verified again. Native ZIP alignment is checked for split APKs as well as the
base. A configuration/native split may have no DEX or resource table.

The output is a standard `.apks` ZIP containing `base.apk` and all split APKs.
The native Install action writes all members into one Android PackageInstaller
session and checks their SHA-256 while copying. Save/Share and previous-result
recovery retain the entire `.apks` file. They never extract only the base or
repatch the recovered result. `.apks` files use `application/zip` for export.

Select a coherent APK set for the target device. AAB source archives, encrypted
APKM, XAPK requiring OBB expansion files, and APK archives with multiple base or
duplicate split variants are rejected with an explanation. Device-variant
selection from a multi-device bundletool archive is not performed. Host code
compatibility still depends on the selected application; accepting a bundle does
not establish compatibility with every future TikTok release.

The manager includes no module ZIPs or automatic module-install offers. Install
modules explicitly from files or the official catalog:
`https://rubcut.github.io/TModuled-OFRepo/catalog.json`.
Existing module configuration, trust, and enabled state survive manager updates.

The project website reads the OFRepo presentation feed directly. Its old local
`site/data/catalog.json` contains no example downloads or placeholder hashes;
the official catalog is identified by its `catalogUrl` instead.

## Local acceptance — 5 December 2026

- 706 JVM test executions passed across core, patcher, runtime, standalone UI and
  manager; two tests requiring external APK fixtures were skipped. Six website
  tests and catalog configuration validation passed. Release lint had no errors.
- A signed Android fixture with a code-bearing base, resource-only split and
  native-only x86_64 split passed full-set patching and repatching. The production
  PackageInstaller route returned `STATUS_SUCCESS`; all three APKs were installed.
  Export and recovery preserved the verified `.apks` bytes.
- On Android, a forced GitHub API HTTP 403 successfully used the official release
  page and HTTPS HEAD fallback. The update verifier accepted a verification-only
  higher-version fixture signed with the main certificate, and rejected wrong
  hashes, sizes, versions, packages and signing certificates. The fixture was
  never installed as a manager update.
- Xvfb captures covered English, Russian and Ukrainian native screens, TikTok
  OLED black/pink colors, and the adaptive cube launcher icon without a white
  frame. No module ZIPs or obsolete bundled installer class were in the APK.
- APKMirror returned HTTP 403 from the test network. Its native discovery/download
  integration has since been removed, together with original TikTok update checks.
  Local file selection remains available. Full TikTok ARM/device acceptance is not
  established by the x86_64 bundle fixture.

That acceptance run used version `1.0.4` / version code `10`, signed with the
existing main certificate. Release publication was not part of that verification.
