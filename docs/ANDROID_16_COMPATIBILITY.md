# Android 16 and later: compatibility checks

## What changed

`PineHookBackend` previously rejected every `SDK_INT > 35` before loading
the native backend. Android 16 is API 36, so that condition prevented all ART
hooks on Android 16 even when the native library could initialize.

The upper API gate is removed. The backend passes the actual `SDK_INT` to
`PineConfig.sdkLevel`; it does not clamp or spoof the API as Android 15.
Availability still requires supported ARM ABIs and successful
`Pine.ensureInitialized()`. Initialization failures remain cached and are
reported with the device API and original exception. The manager's minimum API
remains 28. No `maxSdkVersion` restriction was found in the source manifests.

This change affects the runtime injected into TikTok. Build the new manager,
patch the host APK with it and install that patched APK using the same patch
signing key as before. Updating only a module ZIP, or only the manager, cannot
replace an old runtime already embedded in an installed TikTok APK. Preserve
existing signing keys and app data.

## Automated regression checks

The external Pine AAR has been replaced by the local `:rubpine` module. See
[`rubpine/README.md`](../rubpine/README.md) and `rubpine/UPSTREAM.json` for source
provenance, fork changes and the real ART test command. The Java/JNI package
names remain compatible; the backend reports `rubpine-0.1.0`.

```sh
./gradlew :runtime:testDebugUnitTest --tests dev.moduled.runtime.PineHookBackendTest
```

The tests simulate API 35, 36, 37 and a future API number, verify that Pine sees
the real number, check ARM32/ARM64 admission, preserve unsupported-ABI and
minimum-API rejection, and check that a native initialization failure produces
`ERR_BACKEND_UNAVAILABLE` rather than a successful hook. They use a shadow
initializer under Robolectric API 28: they test the gate and error handling,
not real Android 16 ART or JNI loading.

The initial gate-only verification completed before the RubPine import:

- `PineHookBackendTest`: 5 tests, 0 failures, 0 errors, 0 skips.
- `./gradlew ciTest :manager:assembleDebug :runtime:lintDebug`: `BUILD SUCCESSFUL`;
  lint reported 0 errors and 15 existing warnings. The optional real-APK test
  was skipped in this run and then executed separately as described below.
- `RealApkPatchTest`: 1 test passed, 0 skips; both patch and repatch completed,
  keeping one runtime in `classes60.dex` and three existing bootstrap calls.
  The repatched TikTok APK retains `targetSdkVersion=36` and embeds the new
  runtime DEX byte for byte. APK v1/v2/v3 signature verification and
  `zipalign -c -P 16 4` succeeded. These are static checks, not app execution.
- The updated device instrumentation compiled with `javac`; the runner's
  minimum-API preflight was checked to reject API 35 when API 36 is required.

That initial, pre-RubPine local evidence is saved in
`build/android16-verification/local-evidence.json`; the rebuilt manager is
`manager/build/outputs/apk/debug/manager-debug.apk`.

After importing RubPine, `ciTest :runtime:lintDebug :manager:assembleDebug
:clipboard-module:packageModule` also completed successfully. The available
debug/JVM XML results contain 516 tests with no failures, errors or skips;
unchanged tasks can reuse their previous results. The real APK test executed
again with the RubPine payload and passed both patch/repatch operations.
The generated host retains target SDK 36, contains exactly the manager's
runtime DEX at `classes60.dex` and the matching ARM64 native payload, and passes
APK v1/v2/v3 signature verification and `zipalign -c -P 16 4`.
Lint still reports 0 errors and 15 warnings.

The updated ELF audit finds 270 ELF libraries passing 16 KB alignment. Another
28 entries ending in `.so` are ZIP/DEX or proprietary assets rather than ELF;
the report lists them separately and makes no ELF-alignment claim about them.
RubPine evidence and the new patched host are under
`build/rubpine-verification/`; see `static-evidence.json`, `host-alignment.json`
and `host/tiktok-repatched.apk`. These are static results, not app execution.

## Confirmed VM execution

On December 1, 2026, RubPine executed real ART hooks successfully in the official
Android 16 ARM64 16 KB image through `app_process`. The guest reported API 36
and page size 16384. The probe uses a separate `PathClassLoader` to load the
existing test APK and its native library, without overriding system library
paths. Native backend initialization, hidden-API access, argument/result
replacement, original invocation, unhook, early return, exception replacement,
constructor hooks and mixed register/stack arguments passed; the process exited
with code 0. Evidence is in
`build/rubpine-verification/android16-16k-cli-clean-loader/`.

The subsequent APK instrumentation also passed, at 17:39 UTC on December 1,
2026. Its report records actual API 36, target SDK 36, ARM64 and 16384-byte pages.
The hidden-API exemption method was restricted before initialization and
accessible afterwards. Every callback/original/unhook check passed, including
the actual `TelephonyManager.getNetworkCountryIso()` framework hook. Output
contains `PASS RubPine real ART acceptance` and `INSTRUMENTATION_CODE: -1`, with
no `FAIL:`; the ADB command exited with code 0. Evidence is in
`build/rubpine-verification/android16-16k-timeout10/`.

The original runner process was started before timeout-property and explicit
boot-state recording were added to the script. Its `post-pass-environment.json`
therefore supplements the original report with verified boot completion, API,
page size, boot ID, hardware timeout multiplier 10 and host memory limits. ART
and guest images are unchanged; the longer framework timeouts exclude timing
or performance claims. A manual installation attempted before boot completion
had correctly failed with `device is still booting`.

The same unchanged APK then passed the complete instrumentation on the
separate 4 KB VM at 21:04:45 UTC on December 1, 2026. Its report records actual
API 36, target SDK 36, ARM64 and 4096-byte pages, and every hook check above
passed again, including the telephony framework hook. Output contains
`PASS RubPine real ART acceptance` and `INSTRUMENTATION_CODE: -1`, no `FAIL:`,
and ADB exit code 0. Its APK SHA-256 matches the 16 KB run and its kernel boot
ID did not change during setup or execution. The framework timeout multiplier
is 10; the VM retains the 3 GiB memory cap and disk-backed storage. Evidence is
in `build/rubpine-verification/android16-4k-xmm-timeout10/`. Neither VM modifies
the guest ART or system image.

The shell probe alone does not establish application sandbox behavior; the
successful APK runs do. TikTok/module execution and execution of this RubPine
build on ARM32 still require their own results.

The first TikTok/module attempt stopped during manager installation, before
TikTok was installed: the package service disconnected when `surfaceflinger`
aborted in `mapper.ranchu.so`, asserting
`!rcEnc->featureInfo()->hasReadColorBufferDma`. The install command returned a
broken pipe. Its evidence is under
`build/rubpine-verification/android16-16k-tiktok/`. This is a separate emulator
graphics failure, not a failed RubPine hook test; the prior ART pass remains
valid. No host OOM occurred.

The first graphics adjustment disabled `HasSharedSlotsHostMemoryAllocator`
alongside `GLDirectMem`. Console output confirmed both effective gfxstream
features were 0, but this attempt reproduced the same mapper assertion. It
installed the manager and transferred the matching test signing key, then lost
the package service while installing the manager's test APK. TikTok and manager
preparation had not run. Evidence is under
`android16-16k-tiktok-graphics-fix/`; no host OOM occurred.

Inspection of Android 16's actual `hals/gralloc/mapper.cpp` corrected the initial
interpretation: `LOG_ALWAYS_FATAL_IF(!hasReadColorBufferDma)` aborts when the
feature is absent. The guest mapper requires DMA for non-YUV CPU readback.
Disabling it was not a fix. The launcher now explicitly enables `GLDirectMem`
and `HasSharedSlotsHostMemoryAllocator`, using the existing TCG GPA translator
shim. Guest ART and images remain unchanged. The new host driver requires PNG
screenshot readback and an unchanged surfaceflinger PID before fixture setup.
This configuration passed the graphics preflight: PNG readback was 480 by 800
pixels, and surfaceflinger PID 489 remained alive through the subsequent manager
test timeout. Both the existing manager and its test APK installed successfully;
the package service remained available, and no native crash was recorded.
Setup and host reports are `android16-16k-dma-enabled/` and
`android16-16k-tiktok-dma-enabled/`.
`graphics-dma-diagnosis.json` records the source and excludes the earlier
incorrect inference.

Default host modem, Bluetooth and UWB emulation is restored to provide the
channels expected by the unchanged guest HAL services. A Bluetooth HCI timeout
still occurred in the slow software VM. Only one VM is run at a time, with
disk-backed storage and a 3 GiB hard memory limit. Test APK installation uses
explicit non-incremental push mode to avoid switching through incremental and
streamed installer paths during diagnostics.

If a disconnected installation already committed the manager APK, the local
host driver can resume only after its installed APK SHA-256 matches the fixture.
It preserves existing signing keys and rejects mismatches; manager preparation
still requires an empty module store. The hardware timeout multiplier remains
10. The manager helper accepts `--install-timeout 600` separately from the
instrumentation timeout for this slow VM.

The DMA-enabled attempt then timed out after 600 seconds during cold manager
startup. Logcat showed continued AndroidX/Kotlin class verification; the guest
instrumentation continued after the host ADB deadline. Inspection found the
bundled region installed with the requested US config but disabled and untrusted,
with no published snapshot. This exposed a fixture error: the two booleans in
the manager's archive installer confirm replacement and author-key changes; they do not
enable a module or confirm trust. Production defaults were correct.

The fixture now calls the production `setTrustConfirmed` and `setEnabled` APIs
explicitly. `prepare-vm` retains its empty-store guard. For this exact partial
fixture, `complete-vm` requires one bundled region v3, the bundled archive hash,
the exact US config and matching DEX/config hashes, no active/previous/candidate
snapshot, and disabled/untrusted/unapplied state before completing and publishing
generation 1. Other state is rejected. `verify-vm` checks an already published
generation-1 fixture without changing module state. Existing signing keys are
still preserved and compared with the matching patch key.

The first continuation, `android16-16k-tiktok-fixture-recovery/`, passed another
graphics preflight but stopped when the read-only `pm path` inspection exceeded
30 seconds, before manager recovery ran. The driver now accepts a separate
`--adb-timeout`; this software VM uses 120 seconds for control commands and
2400 seconds for instrumentation. It requires a manager fixture PASS before
TikTok installation. A manager timeout now saves partial output and
warns that guest work may remain active. Compilation of the recovery harness and
15 mocked ADB driver guards passed; these are not Android execution acceptance.
The 16 host runner/ELF checks also passed, including preservation of partial
manager output on timeout and prevention of an automatic retry. The diagnosis
is saved in `build/rubpine-verification/manager-fixture-diagnosis.json`.
At that point TikTok/module, restart and 4 KB ART acceptance remained pending;
the separate 4 KB APK pass is recorded above.

The host harness's 15-second startup timer emits diagnostics only. It cannot
invoke checks while the application is attaching. The normal path starts from
instrumentation `onCreate`; a separate guarded path described below handles a
host that replaces instrumentation during application binding. The
clipboard check has a separate `--activity-timeout` (30 seconds by default,
600 for this VM) and still requires an actual resumed Activity, window focus,
and the expected clipboard contents. These longer deadlines establish no
performance claim. Both Java instrumentation harnesses compiled successfully.

At the next continuation, the external server restarted and cancelled both the
VM and driver while the report still showed boot readiness. No QEMU, driver or
ADB device remained at the observed time, 2026-12-01 19:00:18 UTC. That attempt is
recorded as interrupted in `android16-16k-tiktok-fixture-recovery-long-adb/`,
with no complete test result. The same AVD was restarted without wiping data;
setup is under `android16-16k-post-server-restart/`, and its continuation
report is `android16-16k-tiktok-fixture-recovery-post-restart/`. Completed builds,
the 16 KB ART pass and host test results were retained rather than rerun.

That continuation completed the guarded manager recovery on the real VM:
`PASS manager partial VM fixture completed using production state APIs`, bundled
region v3 enabled, country `us`, published generation 1, and
`INSTRUMENTATION_CODE: -1`. It then stopped at `install-tiktok` on
2026-12-01 19:40:42 UTC because the 900-second ADB install deadline expired.
The package session was still uncommitted; this does not establish TikTok
execution. Both the source APK and the guest staging file were 366,415,872
bytes; size alone is not integrity verification or successful installation.
The saved report, installation-session dump and thread traces preserve that
failure separately from the manager fixture pass. Subsequent recovery must
inspect the existing session and verify the APK hash before changing it.

The subsequent read-only inspection found that both guest copies have the exact
verified APK SHA-256, and `pm path com.zhiliaoapp.musically` still reported no
installed package. The driver now has explicit `--resume-host-session` and
`--install-timeout` options. Session continuation requires read-only verification
of the published fixture, shell ownership, an uncommitted single-package session,
the exact staging directory and the matching staged APK hash. It commits that
session once and requires the package manager's `Success` response before host
checks. It does not create a replacement session. The 24 mocked ADB guard checks
passed, including rejection of foreign, committed, missing and hash-mismatched
sessions; these are host control-flow tests, not device acceptance.
The first session-continuation report is `android16-16k-tiktok-resume-session/`
with a 2400-second host installation deadline. It stopped on 2026-12-01
20:01:19 UTC while reinstalling the existing 20,883-byte manager test APK:
the helper's 600-second install deadline expired before instrumentation or
the TikTok session commit ran. A subsequent package lookup still found the
manager test APK and no TikTok package.

The manager helper now accepts explicit `--reuse-installed-tests`, forwarded
by the driver's `--reuse-manager-tests`. It compares every installed APK entry
with the freshly built harness, rejects duplicate entries, verifies both APK
signatures and requires matching signer certificate SHA-256 digests. Different
ZIP metadata alone does not require reinstallation. A mismatch fails without
installing or running tests. Six helper tests passed, covering equivalence,
changed code/manifest/extra entries, invalid or different signers, a missing
package and preservation of partial timeout output. These remain host tests.
The next report, `android16-16k-tiktok-reuse-manager-tests/`, confirmed on the
real VM that the existing harness contents and signer match. Instrumentation
then aborted with `INSTRUMENTATION_ABORTED: System has crashed`, before fixture
verification or the session commit completed. At 20:05:37 UTC the framework
watchdog killed `system_server` because its `android.io` handler had been
blocked for 610 seconds. The annotated stack is in
`NativeLibraryHelper.nativeCopyNativeBinaries`, reached through
`PackageInstallerSession.extractNativeLibraries`. The saved diagnostics are in
`android16-16k-system-crash-diagnosis/`; cgroup OOM and OOM-kill counts were zero.
This establishes the immediate abort cause, not the cause of the long native
copy and not an application hook result.

The APK contains 298 ARM64 native-path entries, 297 deflated, totaling
339,879,566 uncompressed bytes. Added to the 366,415,872-byte APK, that matches
the observed install-session reservation of 706,295,438 bytes. These ZIP
metadata facts do not establish completed extraction or successful installation.
The collected ANR at 20:01 shows native frames in `inflateImpl`,
`FileWriter::Append` and `write`. The saved log also names the exact staging
APK, `/data/app/vmdl1145710931.tmp/base.apk`, while the same `android.io`
thread processes successive library entries between 20:01 and 20:05. Thus the
extraction belongs to the preserved TikTok session; the evidence does not show
a completed install or establish a deadlock.

A bounded recovery completed a fresh framework boot on the same preserved AVD,
with `system_server` PID 5511 and the same kernel boot ID. Its first attempt used
the incorrect key `watchdog_timeout_millis`: Android stored the value, but the
watchdog did not apply it. The confirmation guard failed before application
acceptance was invoked, and the script restored the previous unset value. This
setup failure is recorded in `android16-16k-watchdog-recovery/environment.json`;
it is not another TikTok or module test result.

The corrected continuation uses the actual Global key
`system_server_watchdog_timeout_ms`, the string value of
`Settings.Global.WATCHDOG_TIMEOUT_MILLIS` in Android 16. It requests a
300,000 ms base timeout and requires a live
`system_server_dumper --name com.android.server.Watchdog` dump reporting
`WatchdogTimeoutMillis=300000`, with the same verified framework PID. Android
16's source multiplies the default checker deadline by
`Build.HW_TIMEOUT_MULTIPLIER`; with this VM's multiplier 10 the requested
deadline is 3,000,000 ms. The continuation reuses the already recovered
framework instead of booting it again. It retains the 2400-second host install
deadline, the fixture and session integrity guards, and every application pass
marker. It saves the prior setting and restores it after success or failure,
preserving any externally changed value instead of overwriting it. Seven mocked
recovery checks passed, including key spelling, actual dump verification,
framework reuse and detection of a changed PID. Setup is recorded in
`android16-16k-watchdog-correct-key/`, and application results belong in
`android16-16k-tiktok-watchdog300k/`.

After the framework recovery, TikTok session 1145710931 was sealed but still
uncommitted, with `committedMillis=0`. The driver therefore has a separate
`--recovered-sealed-session-from` continuation: it requires the recorded recovered
framework PID and boot ID, no data wipe, no committed/applied/failed session,
no open staging writers or in-use staging directory, the original shell owner,
and the exact APK SHA-256 before issuing one commit. Without this explicit
option a sealed session remains rejected. Android 16's `markAsSealed` permits
an already sealed session to update its status receiver and proceed; the helper
does not alter the session file or stage another APK. All 34 mocked host guard
checks passed, including refusal to replay a committed session.

These recoveries have no performance claim; neither TikTok/module execution
nor 4 KB/ARM32 acceptance is inferred from them.

The corrected-key attempt also stopped at its confirmation guard: throughout
the 300-second observation window the live watchdog still reported 60,000 ms.
The setting was restored to its prior unset value; application acceptance was
never invoked. The same framework remained alive. Its logs show long dispatches
on `android.bg` and repeated storage reset/mount callbacks, but they do not
establish why the watchdog observer did not apply the setting. This failure and
the post-failure logs are in `android16-16k-watchdog-correct-key/`.

At 20:42:02 UTC the 16 KB emulator accepted a normal `adb emu kill` shutdown
and its process exited; data and the integration fixture were retained. A
separate 4 KB run was then started on `RubPine36VM`, using the hash-verified
4 KB TCG copy, a 64 MiB code cache, disk-backed writable files and the same
3 GiB hard memory limit with no host swap. No two VMs run concurrently. Its
setup and real APK test results are recorded separately under
`android16-4k-xmm-timeout10/`. The ART APK must retain the exact SHA-256 from
the successful 16 KB run, and the test runner requires 4096-byte guest pages.
This run subsequently passed the full APK ART acceptance at 21:04:45 UTC, as
recorded in the confirmed VM execution section above.

After that pass the host cgroup showed sustained reclaim pressure at the
2816 MiB soft threshold. The soft threshold was raised to 2944 MiB at
21:06:57 UTC; the 3 GiB hard cap and zero host swap were unchanged, with no OOM
or OOM kill. This post-pass adjustment is recorded in
`android16-4k-xmm-timeout10/memory-high-adjustment.json` and does not change the
completed ART result. The fresh 4 KB TikTok environment check is recorded in
`android16-4k-host-environment/`; it must verify the live watchdog deadline
before invoking the existing guarded fixture and host/module driver. No
TikTok/module PASS is inferred from the ART pass or the environment setup.

The first 4 KB host attempt did confirm the live watchdog's requested
300,000 ms base timeout, then installed the manager and the repatched TikTok
successfully. The manager published and verified the US region-v3 fixture.
The host module test subsequently exceeded its 2400-second instrumentation
deadline without entering its test `onCreate`; it reported no complete PASS.
The watchdog setting and runtime deadline were restored to their previous
unset/60,000 ms values. Reports are in `android16-4k-tiktok/` and
`android16-4k-host-environment/`.

The retained TikTok runtime log shows snapshot generation 1, region-v3 module
startup, 19 RubPine telephony hook registrations and completed bootstrap in the
real host process. These are runtime observations, not a replacement for the
missing callback/result assertions. A subsequent native backtrace found the
main thread idle in `MessageQueue.next`, rather than still in the early class
initializer sampled by the diagnostic timer. The framework still listed the
test instrumentation as active. Evidence is under
`android16-4k-tiktok/startup-diagnosis/`.

The harness now posts a separate callback to the main queue after
`newApplication` returns. Android 16 performs provider installation and both
instrumentation/application `onCreate` calls within that same application-bind
message; the posted callback therefore waits for that message to return. It
requires the same `mInitialApplication` and application context, and only uses
this path if `mInstrumentation` actually differs from this test runner. It logs
the installed instrumentation class and atomically runs the same full checks
once. It neither replaces TikTok's instrumentation nor starts checks from the
diagnostic timer. Java compilation and 40 mocked host-driver guard checks
passed. Those checks include exact installed-host hash verification and refusal
to reinstall or commit a session on `--resume-installed-host`. The next device
attempt is recorded separately in `android16-4k-tiktok-postbind/`, with watchdog
setup/restoration in `android16-4k-postbind-environment/`.

That continuation confirmed the actual replacement class `X.03pR` from inside
TikTok and entered the guarded post-bind checks. The real
argument/result/original-call/unhook probe, installed region-v3 state and US
SIM/network results, sample DEX and in-app-manager DEX checks all passed. It
then failed at the isolated region probe's JP-country assertion and finished
with `INSTRUMENTATION_CODE: 0`. The clipboard test was not reached. The report
is retained as failed, with partial results in
`android16-4k-tiktok-postbind/partial-results.json`. Watchdog setup and runtime
values were restored successfully.

This fixture already has an active US region instance. Installing a second JP
instance over the same telephony methods creates competing early-return
callbacks; their ordering is not a valid isolated-module assertion. The harness
now verifies the installed instance instead when active region hooks exist:
it requires runnable state, an enabled matching snapshot entry, matching
version, exact packaged and private DEX hashes, explicit `--expected-country`,
and both actual SIM/network results. It reports that it did not install an
isolated JP instance over those active hooks. If no region hooks are active,
the original isolated JP/locale probe still runs. Sample, in-app manager and
clipboard retain their packaged DEX checks. The next separate attempt is
`android16-4k-tiktok-installed-region/`, with environment restoration evidence
under `android16-4k-installed-region-environment/`.

The installed-region attempt passed the ART probe, installed US configuration,
sample DEX, in-app-manager DEX and exact installed/package region DEX checks.
It loaded and unloaded the clipboard module, but failed because its observer
did not see a resumed, focused Activity within 600 seconds. The final result
was `INSTRUMENTATION_CODE: 0`; it is not a complete host/module PASS. The
watchdog setting was restored to unset and its live base timeout to 60,000 ms.
Retained system logs show an allowed Activity start, TikTok's main Activity
`onResume` and a displayed splash window during this attempt. Additional
diagnostics now compare the Activity's actual Application with the module
context and report lifecycle callbacks; the next attempt is stored separately
under `android16-4k-tiktok-clipboard-diagnosis/`.

At 22:51:49 UTC on December 1, 2026, the VM's resident anonymous allocation
exceeded its soft memory threshold and incurred sustained reclaim stalls.
`MemoryHigh` was raised to the existing 3 GiB `MemoryMax`; the hard cap and zero
permitted swap were retained, with no OOM or OOM kill before the adjustment.
This is recorded in the clipboard diagnostic environment's
`memory-high-adjustment.json`. The acceptance driver now requires a separate
PASS marker for the installed region state, each packaged module and the real
clipboard lifecycle/focus assertion. All 46 mocked driver guard checks passed;
these are control-flow checks, not device acceptance.

The diagnostic attempt reached the real main Activity's created, started and
resumed callbacks. It confirmed the same `AwemeHostApplication` instance for
the Activity and module context, so a different-Application explanation is not
supported. Before the clipboard focus/result assertion completed, the host
kernel killed QEMU at 22:55:16 UTC on December 1, 2026 because its 3 GiB memory
cgroup was exhausted. The emulator exited 137; no complete instrumentation
result was produced. Kernel and scope evidence are retained in
`android16-4k-clipboard-diagnosis-environment/oom-evidence.json`. This does not
invalidate the earlier completed ART results, but the interrupted attempt is
not a host/module PASS. The disconnected driver could not restore the
persistent temporary watchdog setting.

A separate preserved-AVD recovery starts with no other ARM64 VM running,
retains the 3 GiB hard cap and zero swap, and limits the host allocator to two
arenas (`MALLOC_ARENA_MAX=2`). It does not wipe data or replace installed APKs.
It must restore and verify the original unset watchdog setting, repeat ART
acceptance on the new boot, verify the existing manager fixture and installed
host hashes, then rerun module acceptance and manager restart. Its controller
records restoration and shuts down its VM after success or failure. Recovery
is recorded under `android16-4k-preserved-recovery/`; new ART, host and restart
reports have distinct `post-oom` names. No result from this recovery is assumed
before its reports complete.

The first preserved-AVD recovery stopped before ART execution because ADB was
available while Android's `settings` service was not yet published (`cmd:
Can't find service: settings`). Its memory peak was about 1.44 GiB with no
cgroup OOM, and it shut down its VM normally. The persistent watchdog setting
could not yet be checked. The recovery controller now prepares the software
emulator's framework timeout multiplier, then waits for boot completion and
working package/settings services with a bounded deadline; it also stops if
the emulator exits. All five mocked readiness-transition checks passed. The
new attempt is recorded separately in
`android16-4k-preserved-recovery-boot-ready/recovery.json`.

That boot-ready recovery completed another real 4 KB ART acceptance with the
unchanged APK (`android16-4k-post-oom-art/evidence.json`). Its enclosing recovery
still failed: the persistent watchdog setting was unset, but its subsequent
live dump showed 300000 ms rather than 60000 ms. TikTok/module tests did not
run. The controller shut down the VM normally, with no OOM kill and a memory
peak at the 3 GiB limit. The ART pass remains valid independently of that later
environment failure; it is listed separately in the ART summary's supplemental
reports. An unset setting alone is no longer sufficient for recovery: live
verification waits for an unambiguous 60000 ms dump on the same framework PID.

The next attempt is
`android16-4k-preserved-recovery-shared-ram/recovery.json`. The launcher now has
an explicit `--file-backed-ram` option using QEMU's `-mem-path` and
`-mem-file-shared`. It requires an ext4/xfs/btrfs filesystem, 2 GiB of free RAM
backing space plus 512 MiB headroom, and an empty private directory. QEMU's
unlinked backing file is temporary RAM, not a saved VM snapshot. The recovery
must verify an actual 2 GiB `rw-s` mapping before proceeding. Guest RAM remains
2048 MiB, the host hard cap remains 3 GiB and swap remains prohibited. All four
mocked launcher guards and five additional mocked watchdog verification checks
passed; they do not establish that this device attempt has passed. Each new
attempt stores ART, host, environment and restart reports in its own directory
so previous evidence is preserved.

At 23:32:15 UTC on December 1, 2026, the shared-RAM attempt had an actual
2147483648-byte `rw-s` mapping to QEMU's unlinked file on ext4. Its cgroup used
1159888896 bytes, including 389349376 anonymous bytes and 743628800 file-backed
bytes, with zero OOM events. The hard cap was still 3221225472 bytes and the
swap cap zero. This one-time resource observation is saved in
`host-resource-snapshot.json`; it establishes the mapping, not completed
acceptance or a sustained memory bound below the cap. The 4 KB host wrapper
also waits for its original live watchdog timeout during final restoration;
five mocked wrapper checks passed, including rejection of a stale live timeout
after otherwise passing application tests.

The shared-RAM attempt finished at 00:19:44 UTC on December 2, 2026 without
executing ART instrumentation. It did restore and verify the live 60000 ms
watchdog before the ART stage. However, that stage restarted zygote again and
attempted to reinstall the already installed 10 MB ART test APK. Installation
lost the package service (`Broken pipe (32)`, ADB exit 224); subsequent logs
showed missing activity/settings services and `DeadSystemException`. Those
logs do not establish the framework failure's root cause. The host cgroup had
zero OOM events and a 3016757248-byte peak (about 2.81 GiB). QEMU was shut down
normally. Final watchdog verification could not run because `settings` was
unavailable; its earlier verified recovery must not be presented as a final
restoration check. No TikTok/module or restart checks ran in this attempt.

The next attempt, `android16-4k-preserved-recovery-reuse-art/`, retains the
shared disk-backed RAM and collects preserved framework crash/watchdog
DropBox entries. It reuses the prepared framework with boot/multiplier/PID
guards, rather than restarting zygote a second time. The ART runner's explicit
`--reuse-installed-apk` option requires exactly one installed base APK and its
exact SHA-256 match to the unchanged local ART artifact. Missing, split or
mismatched APKs stop the run without installing anything. The recovery still
requires fresh real ART execution on the new boot before application tests;
a framework PID change invalidates reuse. All 20 runner/alignment unit checks
(including six new APK reuse cases), five prepared-framework checks and five
4 KB watchdog wrapper checks passed. These mocked checks are distinct from
the pending device result.

The installed-ART reuse attempt ended at 00:43:30 UTC on December 2, 2026,
before ART setup or application tests. Boot, package and settings services
became available, but `pidof system_server` returned `684 1530`. The controller
rejected that ambiguous identity instead of choosing a PID. It did not reach
the installed-APK hash check or ART execution. The watchdog setting remained
unset, its final live verification was blocked by the same ambiguous PID list,
and the VM shut down normally. Host cgroup OOM remained zero, with a
2429857792-byte peak (about 2.26 GiB). The saved output does not yet establish
whether both candidates were active framework processes.

Live framework diagnosis is now separate from acceptance. One bounded VM is
launched by `launch-live-4k-diagnosis.py`; its controller has a three-hour
graceful-shutdown deadline. `diagnose-live-4k-framework.py` verifies the AVD,
emulator hash, hard memory/swap caps and actual shared RAM mapping, then
collects candidate `/proc` states, parents, command lines and SELinux domains,
the activity service PID output, and preserved crash/watchdog DropBox entries.
It changes no watchdog setting and makes no acceptance claim. After successful
diagnostics it intentionally retains that same VM for live review, avoiding
another cold boot; a diagnostic failure requests shutdown. Evidence is under
`android16-4k-live-framework-diagnosis/` and the independent VM controller's
records under `android16-4k-live-vm-launcher/`. No ambiguous PID has been ignored
or accepted by the ART or host/module guards.

The first live diagnosis ended at 01:09:35 UTC on December 2, 2026. Android
completed boot and resolved package/settings services; the watchdog setting
was unset. `pidof system_server` returned only `697`. Partial `/proc` output
identified that process as running, UID 1000, parent 577, with the
`u:r:system_server:s0` SELinux domain. The metadata command exceeded its
90-second deadline after emitting status, stat, command line, domain and
wait-channel output. Its exact blocking subcommand is not established. The
diagnostic controller then explicitly sent `emu kill`; the emulator console
confirmed that request. QEMU's resulting native exit was `-10`, which the old
launcher classified as failure. This was a controller-triggered stop after a
diagnostic timeout, not evidence of an ART-hook failure. ART, application and
restart tests did not execute. The single-PID observation does not resolve the
earlier two-PID case. Final live watchdog and cgroup counters were not captured;
only the earlier resource sample records zero OOM events.

The next run uses `android16-4k-live-framework-guarded/` with the separate
`android16-4k-live-vm-guarded/` controller. Optional metadata commands preserve
partial output and record timeouts without immediately shutting down the VM;
the process metadata command now uses a single `cat` and omits `readlink`.
Mandatory checks still require one stable framework PID, an unchanged boot ID,
an unset watchdog setting and exactly one live 60000 ms watchdog value.
Twelve mocked diagnostic helper checks passed, including rejection of PID
ambiguity, PID changes, reboot, stale watchdog values and a child process that
exits zero without a passing report. These are controller checks, not device
acceptance. APK hashes and the preserved AVD marker were rechecked before
launch. No watchdog setting is changed by the diagnostic stage.

With explicit `--continue-acceptance`, a valid baseline now leads directly to
fresh real ART execution with exact installed-APK reuse, then the existing
guarded host/module runner and, only after its full PASS, the manager restart
runner in the same VM. Each stage needs its own passing report. Final baseline
and memory captures precede the requested VM shutdown; failed restoration or
shutdown invalidates acceptance. The independent VM controller retains its
three-hour shutdown deadline. A console-confirmed stop with native SIGUSR1 is
reported as normal VM shutdown and does not itself imply acceptance. Device
results for this new run are pending.

The guarded live run ended at 01:31:30 UTC on December 2, 2026 before ART.
The initial single candidate was PID 681, but its `/proc` status was
`t (tracing stop)` with `TracerPid: 1460`. Retained logcat identifies PID 1460
as `crash_dump64` collecting a native backtrace of PID 681. During baseline
verification the PID list changed from `681` to `681 1518`; the controller
rejected that change. This establishes overlapping backtrace collection, not
a framework restart or the identity of PID 1518. The watchdog setting was
unset and a live dump returned 60000 ms, but neither a stable baseline nor the
final baseline was verified. ART, host/module and restart tests did not run.
The VM was stopped through its console normally. The host cgroup recorded
zero OOM and OOM-kill events, a 2370326528-byte peak (about 2.21 GiB), the same
3 GiB cap and zero permitted host swap. The earlier two-PID case remains
unresolved; no candidate has been silently excluded.

The next attempt, `android16-4k-quiet-framework/`, adds a bounded startup
readiness phase after boot/package/settings readiness. It requires two
consecutive complete baselines separated by a five-second wait: exactly one
PID, matching process identity and UID 1000, running/sleeping state, no tracer,
unchanged boot ID, unset watchdog setting and one live 60000 ms value. It can
wait up to ten minutes for readiness, with individual ADB commands separately
bounded. Ambiguous startup samples preserve both candidates and tracer
metadata and cannot satisfy the readiness condition. After the first complete
ready baseline, a different framework identity is rejected. All subsequent
ART, host/module, restart and final baseline guards remain required. Failure
handling now also captures candidate/tracer states and persisted watchdog
DropBox output before shutdown. Twenty-one mocked helper checks passed,
including traced/stopped process rejection, transient startup ambiguity,
bounded readiness failure and a PID change after initial readiness. Device
results are pending; the VM controller is `android16-4k-quiet-vm/` and retains
the same memory, host-swap and three-hour shutdown limits.

The quiet-framework attempt completed at 03:06:38 UTC on December 2, 2026.
Startup initially returned candidates `689 1459`. Metadata recorded PID 1459
with parent 1, one thread and zero virtual memory in `/proc/stat`; its exact
role is not established. It disappeared before the readiness phase completed.
The controller accepted two complete untraced baselines for the sole PID 689,
and the activity service PID also matched 689. It did not pick one candidate
from an ambiguous list. No framework change was observed through shutdown.

Fresh real ART acceptance passed at 02:17:34 UTC with all ten required markers,
instrumentation exit 0 and `INSTRUMENTATION_CODE: -1`. The installed single APK
was reused only after SHA-256 matched the unchanged 4 KB/16 KB acceptance
artifact. Native initialization, hidden API reflection, argument/result
callbacks, original invocation, unhook, early result, exceptions, constructors,
mixed arguments and actual telephony interception all passed. This additional
pass is recorded in `art-acceptance-summary.json`; its evidence is
`android16-4k-quiet-framework/art/evidence.json`.

The subsequent patched TikTok instrumentation did not report a full host/module
PASS. Android recorded a startup ANR for PID 2876, error ID
`ed914960-9dc0-4ee3-ae7a-d28fa06d144a`, with reason `failed to complete startup`,
then explicitly killed it for `bg anr`. The instrumentation returned
`Process crashed.` and code 0 without harness status output. This run did not
reach a recorded clipboard assertion or manager restart. The retained output
does not establish the startup blocking stack or an ART-hook failure. Host
cgroup OOM/OOM-kill remained zero, but memory reached the 3221225472-byte cap
and `memory.events max` reached 766. Guest `lmkd` separately killed the cached
Settings process for a low-watermark breach. Zero host OOM must not be used as
evidence that this run was free of memory pressure.

Visual review of this run's `host/graphics-preflight.png` shows the system
`Phone is starting…` screen. The PNG readback test confirms graphics transport;
it does not confirm that the user interface is ready for a focused application
window. This observation requires a separate live UI-readiness check before
the next clipboard attempt, and does not establish the startup ANR cause.

The host wrapper restored the watchdog to unset/live 60000 ms, and the outer
controller independently confirmed that baseline on untraced PID 689 before
normal console shutdown. No wipe occurred. Full evidence and limits are in
`android16-4k-quiet-framework/partial-results.json`. Preserved DropBox output
also contains a December 2 00:16:56 UTC system-server exception for lost network
stack, corresponding to the earlier shared-RAM failure; that exception itself
states it is secondary to an earlier crash, so the original cause remains
unestablished.

The saved-ANR readback attempt, `android16-4k-startup-anr-readback/`, finished
at 03:41:30 UTC on December 2, 2026. It recovered the TikTok ANR with the exact
error ID above from both `/data/anr` and `data_app_anr` DropBox. The sampled main
thread was `Runnable` in
`AwemeAppComponentFactory.instantiateClassLoader`, through
`LoadedApk.createOrUpdateClassLoaderLocked` and `ActivityThread.handleBindApplication`.
The sample precedes Application creation and the test harness entry. Its
scheduling counters record 19.971 seconds of execution and 246.407 seconds
waiting on the CPU run queue; the saved guest CPU pressure `some avg10` was
78.59. These observations establish the sampled startup location and CPU
contention, but not the root cause or a RubPine-hook failure.

This diagnostic boot initially passed both untraced PID-680 baselines with
unset/live-60000 watchdog. After optional diagnostics, `pidof system_server`
returned no PID. Logcat records a fatal `Lost network stack` exception in PID
680 at 03:38:03 UTC. A retained earlier ANR from this boot shows TetheringService
startup waiting 233499 ms and the network-stack main thread in a Wi-Fi service
lookup; the original network-stack death cause is not established. The final
live watchdog baseline could not be verified. No ART, module or restart test
ran in this boot, no watchdog setting was changed, and the VM shut down normally.
The host cgroup recorded no max/OOM/OOM-kill events and a 2573234176-byte peak
(about 2.40 GiB). Full scope and evidence are in this run's `partial-results.json`.

The four-vCPU attempt, `android16-4k-cpu4-ui-acceptance/`, finished at
04:33:03 UTC on December 2, 2026 without reaching ART or application tests.
Both the emulator arguments and the guest online CPU list (`0-3`) confirm
four cores. Guest RAM remained 2 GiB, the host cap 3 GiB, host swap prohibited
and the TCG cache 64 MiB; only one VM ran. The standard launcher default remains
two cores. Two complete untraced baselines passed on PID 740 with unset/live
60000-ms watchdog. The subsequent post-diagnostics baseline returned
`740 1809`, and the final baseline returned `740 1897`. The guard rejected both
lists without choosing a PID. Separate failure evidence still shows original
PID 740 untraced; the additional PIDs' roles and a framework restart are not
established. The diagnostic's raw last stage is `wait-quiet-framework` because
it loaded before the later stage-label update; the failed operation is identified
by `baseline-after-diagnostics-pid.txt`.

This boot retained SystemUI and telephony startup ANRs and a TetheringService
ANR after 360513 ms. The network-stack main-thread sample is in a synchronous
ActivityManager receiver-registration call during Tethering startup, with
30.102 seconds of execution and 384.444 seconds of run-queue wait. At
04:26:54.864 UTC, ActivityManager explicitly killed network-stack PID 1229 for
`bg anr`; its death is recorded at 04:28:09.620 UTC. Thus this boot establishes
an ANR/kill sequence, but not the cause of that ANR or of earlier boots' network
failures. The retained `system_server_crash` DropBox entries belong to earlier
boots; a new `Lost network stack` fatal exception is not established here.
Guest CPU pressure `some avg10` in this ANR report was 74.68. The watchdog also
reported the system-server main handler blocked for 618 seconds. Four vCPUs
did not establish a healthy framework or improve application acceptance.

The failure-time WindowManager dump has
`mSystemBooted=true mDisplayEnabled=true` while showing a visible Settings
`FallbackHome` startup window and an ANR dialog for SystemUI. The live
`--require-display-ready` stage was not reached, and these flags alone cannot
establish UI readiness. The follow-up guard now additionally rejects a visible
FallbackHome and any ANR window, while retaining framework identity checks
before and after a ready dump. The clipboard test must still prove a real
resumed, focused host window. Reference sources for the dump fields are retained
with hashes in `android16-ui-readiness-source/`.

The final live watchdog baseline could not be verified because the PID list
was ambiguous. The controller did not change the watchdog setting. The VM shut
down normally without wiping data; host max/OOM/OOM-kill events were all zero,
with a 2614988800-byte peak (about 2.44 GiB). The bounded ANR trace command
timed out after 120 seconds and retained 181817 bytes of partial output. Scope
and source reports are in this run's `partial-results.json` and
`android16-4k-cpu4-ui-vm/launcher.json`. No ART, clipboard/module or manager
restart PASS is claimed for this boot; previous ART PASS results remain valid.

The diagnostic now preserves the exact PID list that failed a baseline and
collects metadata for those observed PIDs without issuing a replacement `pidof`.
This addresses the evidence gap when a later failure snapshot sees only the
original PID; it does not permit ambiguous identities. Thirty-five helper
checks passed, including a regression using the saved failure WindowManager
dump, observed-PID preservation and partial-output guards; results are in
`cpu4-failure-evidence-guards.txt`. Six launcher/resource checks also passed
in `four-core-memory-guards.txt`; a fresh combined ART-runner/VM-launcher suite
passed all 26 checks in `post-cpu4-runner-checks.txt`. These checks do not execute
ART or establish that the VM failure is fixed. No further boot was started
after this failure.

Android 16 AOSP startup-timeout reference sources are retained separately in
`android16-startup-timeout-source/`; no additional timeout change was applied.

Host reclaim pressure grew during installation. At 19:45:55 UTC the running
VM's `MemoryHigh` was raised from 2816 to 2944 MiB while retaining the 3 GiB
`MemoryMax`, zero permitted swap and one-VM limit. There had been no cgroup OOM
or OOM kill; this adjustment makes no performance or application-acceptance
claim. The before/after values are in `memory-high-adjustment.json` alongside
the failed continuation report.

## Required device acceptance

Use an ARM device running Android 16 (API 36) or later, with USB debugging
authorized, the rebuilt manager and a host patched with the new runtime.
The existing device test runner requires a debug manager and its patch signing
key; it signs a separate instrumentation APK without replacing the installed
host or its saved module configs. It stops and starts the host for testing.
Set `JAVA_HOME` to JDK 17, `ANDROID_HOME` to the SDK, and `TMPDIR` to an existing
temporary directory on disk. Build the packaged module fixtures first:

```sh
./gradlew :manager:assembleDebug :clipboard-module:packageModule
python3 scripts/device-tests/run.py --serial DEVICE_SERIAL --min-api 36 --hook-probe
```

`--min-api 36` rejects older devices before building or installing tests.
`--hook-probe` runs a real Pine hook inside the host process: it checks the
original method, modifies an argument in `before`, modifies the original result
in `after`, checks that both callbacks ran, then unhooks and checks the original
result again. The existing checks then load the current snapshot and module
DEX fixtures and exercise the region module's actual telephony hooks. The report
includes the device API, supported ABIs and memory page size.

Keep `build/device-verification/module-tests.txt`. A passing run must contain
`PASS actual ART hook`, the module checks and `INSTRUMENTATION_CODE: -1`, with
no `FAIL:`. Also exercise the enabled modules' actual TikTok screens, restart
and inspect runtime diagnostics/crash logs. Repeat on each newer Android/ART
release to claim device support; future Android behavior cannot be guaranteed
from a version-number check.

## Native-library alignment

The previously used `top.canyie.pine:core:0.3.0` AAR contains ARM libraries with
`PT_LOAD` alignment `0x1000` (4 KB), not `0x4000` (16 KB). The patcher's ZIP
alignment of native entries is already 16 KB, but ZIP alignment does not change
ELF segment alignment. Do not claim native 16 KB compatibility from a passing
`zipalign` check or force-enable compatibility mode as a substitute for testing.
An ELF audit of the repatched ARM64 TikTok found 269 libraries with at least
16 KB LOAD alignment and one below it: `libtmoduled-hook.so`, with three LOAD
segments aligned to 4096 bytes. RubPine replaces that dependency with locally
built ARM32/ARM64 libraries: each has three LOAD segments aligned to 16384 bytes.
The manager's embedded copies have also passed this audit. The fork uses NDK
r28c, CMake 3.22.1 and static NDK libc++; it includes the Android 16 hidden-API
signatures with fallback to the older symbols.

Reproduce the ELF audit with:

```sh
python3 scripts/check-elf-alignment.py rubpine/build/outputs/aar/rubpine-release.aar
python3 scripts/check-elf-alignment.py manager/build/outputs/apk/debug/manager-debug.apk
```

To establish native 16 KB support, use a properly rebuilt/updated hook library
and check every native library in the host APK, then run the ART/module tests
on a 16 KB ARM64 system. Android's page-size compatibility mode may allow some
older libraries to run, but is not proof of native 16 KB support.

Sources checked:

- [Pine upstream README](https://github.com/canyie/pine)
- [Pine Android 16 hidden-API report](https://github.com/canyie/pine/issues/110)
- [Pine 16 KB alignment report](https://github.com/canyie/pine/issues/107)
- [Android's 16 KB page-size guidance](https://developer.android.com/guide/practices/page-sizes)

No Android device was connected during the initial gate fix (`adb devices -l`
returned an empty device list). ARM64 Android 16 virtual-machine acceptance is
being run separately; the initial gate-only evidence is not a device result.
Reports from `scripts/run-rubpine-tests.py` belong under
`build/rubpine-verification/` and record the real device API, fingerprint,
page size, test APK hash and instrumentation output. Only a successful report
establishes the corresponding ART execution result.

The test APK targets API 36 using `android.testOptions.targetSdk 36`; its
instrumentation also rejects a lower target SDK. It records hidden-API
reflection visibility before native initialization. The host runner preserves
partial output on timeout and replaces stale results before a new attempt.
Its failure handling and the ELF auditor have 14 host-side unit tests:

```sh
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/tests -p test_rubpine_verification.py
```

For a fresh emulator, the manager helper supports `--action prepare-vm` with
`--test-timeout 600`. This action requires emulator hardware and an empty module
store with no published generation. It installs the bundled region module
through the manager's archive installer, writes a US test configuration through
`ModuleStore.writeConfig`, enables it and publishes a snapshot through
`SnapshotStore`. Existing manager module stores are rejected. After this setup,
the host harness can check `--expected-country us` as well as `--hook-probe`.
Preserve the manager's signing key; a separately patched host and its
instrumentation must share their signing certificate.

The ARM64 4 KB run with Emulator 37.4.2, the host TCG accelerator workaround,
two guest CPUs and multithreaded TCG did not complete Android boot. The host
emulator survived its earlier address-space-device crash, but guest `zygote64`
repeatedly received SIGSEGV in `libart.so` at
`art::ClassLinker::AddImageSpaces+180`, during `InitFromBootImage`. The RubPine
test APK had not been installed. The run was stopped to conserve resources;
it establishes no RubPine ART result. Logs and the tombstone are saved under
`build/rubpine-verification/android16-4k/`, including `boot-diagnosis.json`.
A separate run with `--cores 1 --tcg-thread single` reproduced the guest
`AddImageSpaces` crash and was also stopped. Its evidence is under
`android16-4k-tcg-single/`. An isolated ARM64 scalar/NEON arithmetic probe
passed in that guest; this does not prove complete TCG or ART correctness.
Emulator 35.4.9 with the same host translator workaround reproduced the 4 KB
`AddImageSpaces` failure. Its evidence is under `android16-4k-emulator35/`.
The system `libart.so` relocation routine passed when called separately on
copies and private mappings of the image header. A debugger trace of a separate
JNI VM startup captured an invalid scalar value at the image-header store;
this is diagnostic evidence, not a hook or complete ART acceptance result.

The original official Android 36 16 KB image, revision 7, initially produced
no kernel output with the emulator's default CPU. That attempt was stopped;
see `android16-16k/`. The emulator's Cortex-A57 CPU initializer advertises
`ID_AA64MMFR0_EL1.TGran16=0`, while its software MMU has 16 KB translation-table
walk support. A separate diagnostic host-emulator copy changes that feature
advertisement to 1. Only two bytes in the copied host executable were changed;
the original executable and Android kernel, system and vendor images were
preserved. The new run reaches kernel and Android init, and the guest reports
16384-byte pages. It then reproduces the same `AddImageSpaces+180` SIGSEGV
with the same `libart.so` Build ID as the 4 KB image. The acceptance waiter and
zygote restart loop were stopped. No RubPine APK was installed by that run;
That attempt did not verify Android boot completion, ART hooks or TikTok
execution. Its separate evidence
is under `android16-16k-cpufix/`; the exact host hashes and byte changes are in
`cpu16k-emulator-diagnosis.json`.

A separate host copy skipping `tcg_optimize()` still reproduced the boot
failure; see `android16-16k-noopt/`. Instruction-by-instruction execution of
the image relocation routine produced the expected header values, so it was
used only as a diagnostic. A subsequent fixed-address JNI diagnostic captured
the normal TCG intermediate operations and generated x86 code in
`android16-16k-codegen-fresh/`. That code retains the scalar relocation delta
in host `xmm0` across software-MMU helpers, whereas the register allocator's
`0x00000fc7` call-clobber mask excludes every XMM register. A new isolated
host-emulator copy adds XMM0..15 to the mask (`0xffff0fc7`), with the optimizer
enabled. With the same freshly uploaded JNI helper and unchanged guest ART,
`JNI_CreateJavaVM` returned 0 instead of aborting. The corrected generated code
spills the live scalar before the memory helper; a separate scalar/vector
regression also passes. These diagnostics are under
`android16-16k-xmm-codegen/`. They establish that Java VM startup now works in
that diagnostic, but do not establish RubPine hook acceptance. The full Android
acceptance attempt is under `android16-16k-xmm/` and must be checked separately.

The first code-generation diagnostic accidentally executed a stale guest helper
and is excluded from the comparison. The replacement runner uploads the helper
again and verifies its guest SHA-256 before execution; the compared fresh runs
use SHA-256 `2e094686a46a9056115e0e1aba7062759600e7dce8e22bd977cc1f9a2855b236`.

The isolated host workaround can be reproduced with the hash-guarded preparer:

```sh
python3 scripts/prepare-rubpine-emulator.py \
  --emulator-home "$ANDROID_HOME/emulator" \
  --output /disk/emulator-rubpine-tcg --enable-16k-cpu
python3 scripts/run-rubpine-vm.py \
  --image /disk/android-36-arm64-16k --name RubPine36_16K \
  --emulator-home /disk/emulator-rubpine-tcg --tcg-accel-workaround
```

Only the exact tested Linux/x86-64 Emulator 37.4.2 binary is accepted. The
preparer changes eight bytes in its separate executable and writes a manifest
with both hashes and every changed instruction. It rejects overlapping paths
and unrelated existing output directories. Omit `--enable-16k-cpu` for a 4 KB
guest. `scripts/emulator-tcg-xmm-clobber.patch` records the corresponding source
change. These host emulator workarounds are separate from RubPine and are not
required by an ARM device running without this emulator.

The first full boot with the XMM correction was interrupted after the host's
unbounded translation cache triggered sustained memory throttling. The launcher
now uses a 64 MB TCG cache, a 2816 MiB soft memory threshold and the same 3 GiB
hard limit, without swap. The subsequent `android16-16k-xmm-cache64/` run timed
out waiting for boot: its watchdog reports show `system_server` killed after
71–80 second main-thread delays under software-emulated CPU load. This was not
the earlier ART image relocation fault, and RubPine instrumentation had still
not started.

The next attempt, `android16-16k-timeout10/`, sets the guest's existing hardware
timeout multiplier to 10 before a fresh zygote starts. This lengthens framework
timeouts for the slow software emulator; it does not modify ART, API levels or
hidden-API policy. The runner records the property alongside the real SDK and
page size. For the same disposable userdebug VM, reproduce the adjustment after
ADB connects and before running acceptance:

```sh
adb -s emulator-5570 shell su 0 setprop ro.hw_timeout_multiplier 10
adb -s emulator-5570 shell su 0 stop zygote
adb -s emulator-5570 shell su 0 start zygote
```

The read-only property is set only for that running VM and must be configured
again after a full reboot. A direct global-settings override was attempted
first but failed because the settings service was unavailable; it was not
applied. No timing or performance acceptance is claimed with the longer
framework timeouts.
