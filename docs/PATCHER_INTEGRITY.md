# APK integrity and version-independent patching

Local verification on December 5, 2026; no release was published.

The supplied TikTok 48.1.3 (`2024801030`) APK had the correct file length
(491,783,073 bytes), but its `resources.arsc` contained a 17,979,388-byte range
filled with zeroes. Its resource CRC was `e73b72d6` instead of `06f36b42`.
`aapt2` rejected the resource string pool, and `apksigner` rejected the original
v3 content digest. The supplied file had no TModules patch markers.

The old raw ZIP copy path preserved that damage while signing the result.
Installing that result on Android 15 reproduced
`INSTALL_PARSE_FAILED_NOT_APK: Failed to load asset path`.

The patcher now verifies resource size and CRC during input analysis, and
verifies the decoded size and CRC of retained entries before copying their
original compressed bytes. It retains the cumulative decompression limit and
does not recompress valid untouched entries. The published APK must also match
the verified signed file by SHA-256, as well as length and entry count.
The legitimate first ZIP local-header offset of zero is handled normally.

These checks depend on APK contents, not a TikTok version allowlist. Regression
fixtures cover manifest versions 30.4.3, 48.1.3 and 111.2.3; these synthetic
fixtures test version independence, not compatibility with future TikTok code.

All 64 patcher tests passed with both optional real-APK tests enabled: the
supplied damaged file was rejected without modification, and a verified clean
48.1.3 source was patched and patched again. Both outputs passed `aapt2`,
`apksigner` and 16-KiB ZIP-alignment checks; their resource table matched the
clean source byte for byte. Android parsed both and reached
`INSTALL_FAILED_NO_MATCHING_ABIS`, expected for ARM-only APKs on the x86_64
diagnostic emulator. This does not establish a complete installation on an
ARM device or promise compatibility with every future host version.

Damaged resource contents cannot be reconstructed generically from their CRC.
The user must select a complete original APK again. The patcher must not
silently substitute resources from another version or present the damaged
input as a successful patch.
