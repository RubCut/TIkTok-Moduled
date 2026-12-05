# RubPine

RubPine 0.1.0 is the source-built Pine fork used by this project's ART hook
backend. Upstream authorship, headers and the `top.canyie.pine` Java/JNI names
are retained. The default native library and log tag are `rubpine` / `RubPine`.
The patcher packages it as `libtmoduled-hook.so` for compatibility with existing
payload loading. This directory is a local fork; it has not been published to
a remote repository or Maven.

## Source provenance

`UPSTREAM.json` pins the Pine and XZ Embedded commits and source archive hashes.
`UPSTREAM_README.md` preserves Pine's original README and license reference.
`LICENSE` is the unmodified Anti 996 text linked by that README. XZ Embedded's
own copyright and licensing files are retained alongside its source.

## Fork changes

- NDK r28c (`28.2.13676358`), CMake 3.22.1 and static NDK libc++.
- ARM64 and ARM32 shared objects with 16 KB maximum/common linker page size;
  allocation and `mprotect` use the actual `sysconf(_SC_PAGESIZE)` value.
- Android 16 hidden-API function signatures, with legacy symbol fallback for
  older ART releases and APEX updates. Failed native hook installation is
  included in fallback selection rather than ignored.
- Explicit Android 16 ArtMethod defaults matching AOSP's field layout.
- Correct C++ includes and hidden ARM assembly symbols for linking with NDK 28.
- One Ninja compile/link job and one ThinLTO worker to bound native build memory.

## Build and check

Use JDK 17 and an Android SDK with platform/build-tools 35, NDK r28c and
CMake 3.22.1. Set `ANDROID_HOME`; keep `TMPDIR` on a disk-backed filesystem.

```sh
./gradlew :rubpine:assembleRelease :manager:assembleDebug --max-workers=1
python3 scripts/check-elf-alignment.py rubpine/build/outputs/aar/rubpine-release.aar
python3 scripts/check-elf-alignment.py manager/build/outputs/apk/debug/manager-debug.apk
./gradlew :runtime:testDebugUnitTest --tests dev.moduled.runtime.PineHookBackendTest
```

For real JNI/ART checks on an ARM Android 16+ system (including an ARM VM):

```sh
./gradlew :runtime:assembleDebugAndroidTest --max-workers=1
adb -s DEVICE_SERIAL install -r runtime/build/outputs/apk/androidTest/debug/runtime-debug-androidTest.apk
adb -s DEVICE_SERIAL shell am instrument -w -r -e minApi 36 \
  dev.moduled.runtime.test/dev.moduled.runtime.RubPineInstrumentation
```

The test APK targets API 36. It records whether the hidden-API exemption method
was visible before RubPine initialization and checks visibility afterwards.
The report must contain `PASS RubPine real ART acceptance`, no `FAIL:`, and
`INSTRUMENTATION_CODE: -1`. The runner checks native initialization with the real
SDK, hidden API reflection, instance/static/constructor hooks, original calls,
argument/result/exception replacement, register/stack parameters, unhook and
the actual telephony API used by the region module. To require a 16 KB guest,
add `-e pageSize 16384`; a 4 KB guest must fail that requirement.

For a Linux/x86_64 host, `scripts/run-rubpine-vm.py` starts an extracted official
ARM64 SDK image using software emulation and the emulator's `virt` board. It
uses 2048 MB guest RAM, a 64 MB translated-code cache, a 3 GB systemd scope
limit and disk-backed AVD data. Direct graphics memory and the shared-slot
allocator are enabled because the Android 16 mapper requires DMA for CPU
readback; the host TCG translator workaround below is needed on the tested
emulator. No guest API properties or system image metadata are changed. First
boot under software emulation can be slow.
Run only one VM at a time when conserving memory:

```sh
python3 scripts/run-rubpine-vm.py --image /disk/android-36-arm64 --name RubPine36VM
# In a second terminal, with ANDROID_HOME set:
python3 scripts/run-rubpine-tests.py --serial emulator-5570 --page-size 4096
```

On Linux/x86_64, Emulator 37.4.2 can select its host KVM address translator even
while the ARM64 core runs through TCG. A traced run returned a null host address
for guest physical address `0x618f1000` in the graphics address-space device and
then crashed on the host. If affected, add `--tcg-accel-workaround` to the VM
launcher. This requires a host C compiler and preloads
`scripts/emulator-tcg-accel.c` into the emulator process to select its existing
TCG translator. It applies only to this Linux/x86_64 ARM64 software-emulation
launcher; it must not be used for a VM running with hardware acceleration.
The shim changes the host emulator's accelerator detector, not guest Android
properties, hidden-API policy or ART code. A successful build or shim load is
not a successful boot or ART test; inspect the runner's evidence file.

For 16 KB acceptance, stop the first VM and use the official
`google_apis_ps16k;arm64-v8a` Android 36 image with a different `--name`, then run
the same test command with `--page-size 16384`. The actual API and page size
are verified from the guest, independently of the AVD name.

The initial 4 KB and 16 KB attempts hit a system `zygote64` crash before RubPine
installation. Generated-code tracing identified a host TCG call-clobber mask
that omitted XMM registers holding live scalar values. An isolated host copy
corrects that mask; `JNI_CreateJavaVM` now succeeds with unchanged guest ART.
The 16 KB guest also needs the CPU's 16 KB translation-granule advertisement
corrected. Prepare the exact tested Emulator 37.4.2 build with:

```sh
python3 scripts/prepare-rubpine-emulator.py \
  --output /disk/emulator-rubpine-tcg --enable-16k-cpu
python3 scripts/run-rubpine-vm.py --image /disk/android-36-arm64-16k \
  --name RubPine36_16K --emulator-home /disk/emulator-rubpine-tcg \
  --tcg-accel-workaround
```

Omit `--enable-16k-cpu` when preparing a copy for a 4 KB image. The preparer
pins the original executable hash, preserves the SDK and guest images, and
records the separate executable's changed bytes. The launcher bounds the TCG
cache to avoid memory throttling during first-boot package extraction. Full
RubPine instrumentation remains a separate requirement; a successful JNI VM
diagnostic is not its result. See the compatibility document and saved reports
for the acceptance status and exact limitations.

On December 1, 2026, both a supplemental `app_process` probe and the complete
target-SDK-36 APK instrumentation passed on Android 16 ARM64 with 16384-byte
pages. The APK run verified native initialization with the actual API, access
to a previously restricted hidden API, argument/result replacement, original
invocation, unhook, early return, exception replacement, constructors, mixed
register/stack arguments and the region module's actual telephony framework
hook. It reported `PASS RubPine real ART acceptance` and
`INSTRUMENTATION_CODE: -1`, with exit code 0. Evidence is under
`build/rubpine-verification/android16-16k-timeout10/`; the earlier shell probe is
under `android16-16k-cli-clean-loader/`. The software VM used framework timeout
multiplier 10 and a 3 GiB host memory cap; no performance claim is made.

The same unchanged APK also passed the complete instrumentation on the
separate Android 16 ARM64 4096-byte-page VM at 21:04:45 UTC on December 1,
2026, including every hook check above. Its report records API/target SDK 36,
`PASS RubPine real ART acceptance`, `INSTRUMENTATION_CODE: -1` and exit code 0.
The APK SHA-256 matches the 16 KB run; the kernel boot ID remained unchanged.
Evidence is under `build/rubpine-verification/android16-4k-xmm-timeout10/`.
The same timeout multiplier and memory cap apply. These results do not
establish TikTok/module acceptance or ARM32 execution of this build.

These focused checks do not by themselves prove every TikTok screen or future
ART release. See `../docs/ANDROID_16_COMPATIBILITY.md` for the host acceptance.
