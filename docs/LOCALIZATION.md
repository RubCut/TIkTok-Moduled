# Manager localization

The manager supports English (`en`), Russian (`ru`) and Ukrainian (`uk`).
English in `values/` is the fallback for other device languages. The manager
packages these locales explicitly; it no longer strips non-English resources.
The shared standalone UI also translates confirmation dialogs, trust warnings,
clipboard messages and readable time/size descriptions.
There are 513 manager strings and 24 shared strings in each translated locale.

The interface follows the device language. On Android 13 and later,
Settings → Language → Choose app language opens Android's native per-app
language picker. The supported language list comes from `locales_config.xml`.
On older Android versions, change the device language in system settings.
Changing the app language does not change the TikTok locale or module config.

User-facing patch stages, errors, Save/Share actions, catalog categories and
operation notices, updater screens and notifications use Android resources.
Technical logs, identifiers, third-party module names/descriptions and release
notes retain their original content. Notification channel names are refreshed
when the application starts in the selected language.

`LocalizationResourcesTest` checks complete translation key sets for the
manager and shared UI, format arguments, paragraph breaks, accidental English
copies and English fallback consistency. `LocalizedUiTest` checks Android
resource resolution for Russian, Ukrainian, English and an unsupported locale.

Add a new language only after translating every localizable string in both
modules and preserving format arguments such as `%1$s`, `%2$d` and `%%`.
Then update `locales_config.xml`, the manager's `resourceConfigurations` and the
locale assertions, and inspect the installed APK's screens at narrow widths.

Local verification on December 5, 2026: 437 tests passed across core, patcher,
runtime, standalone UI and manager, with no failures or skips. Release lint
reported zero errors and 106 warnings. The release APK remains version 1.0.4,
versionCode 10, signed with the existing primary certificate; no release was
published. An installed-APK instrumentation check resolves all three locales,
English fallback for German, the native language configuration and notification
channel names.

The signed APK was installed over the previous manager on the Android 15
diagnostic emulator. Home, Settings, catalog, patcher and updater screens were
captured in all three languages under Xvfb. The native per-app language picker
opened successfully. Russian/Ukrainian Save and Share buttons were checked at
320 dp width and in landscape, including the OLED theme and recovered output.
Temporary language, theme, display and rotation changes were restored after QA.
The final manager again rejected the supplied damaged APK and reached system
installation confirmation for the verified clean-source patch result. A full
ARM installation/runtime check remains outside the x86_64 emulator's coverage.
