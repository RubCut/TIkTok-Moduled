# Material Design 3 Expressive UI

The manager uses Material 3 Expressive within the existing screen composition.
The destination hierarchy, block order, scrolling and saved state are retained.
The bottom navigation remains detached from the screen edges, with native
navigation items, Expressive motion, a tonal selection indicator, a subtle outline
and a floating shadow. Destination order, labels, state and click behavior remain
unchanged.

## Dependencies and compatibility

Compose BOM **2025.08.00** aligns the Compose libraries. Material 3 is explicitly
pinned to **1.5.0-alpha06** for its native Expressive APIs. Experimental usage is
opted into locally in the shared theme and component helpers.

This pin preserves the project's compile SDK **35**, AGP **8.6.1** and Kotlin
**2.0.21**. The selected Material 3 AAR declares minimum compile SDK 35 and AGP
8.6.0. The inspected stable 1.5.0 AAR instead requires compile SDK 37 and AGP
9.1.0; adopting it requires a separate build-tool migration. Do not update only
the Material 3 version without checking AAR metadata and transitive dependencies.

The bounded Gradle JVM heap is 2 GiB: the previous 768 MiB limit ran out of heap
during the first D8 merge of the updated Compose dependencies. The single worker,
two-processor cap and in-process Kotlin compiler settings are retained.

## Theme scopes

`ModuledTheme` supplies the existing shell palette, baseline type scale and
4/8/12/16/28 dp shapes. `ModuledExpressiveTheme` wraps each destination scaffold,
including its app bar and content, the update dialog and the floating bottom
navigation, with `MaterialExpressiveTheme` and `MotionScheme.expressive()`. The
wide-screen navigation rail retains its baseline shell scope. All scopes share
the same palette.

Both scopes use the existing light/dark brand palettes. The existing dynamic
color preference remains available and supplies the selected palette to both.

Expressive content uses emphasized variants for the two headline styles used by
the app, large/medium titles and action labels. Body text retains the standard
type scale, and configuration text remains monospaced. The content shape theme
uses the native `largeIncreased` (20 dp) token for medium shapes and the
`extraLarge` (28 dp) token for large shapes. These are app theming choices within
the Expressive shape system, rather than universal component requirements.

## Components

| Element | Implementation |
| --- | --- |
| Filled, tonal and outlined actions | Shared helpers call the native Expressive `shapes` overloads; the library animates the pressed shape, ripple and state colors |
| Standard action | Native small tokens: 40 dp visible container, 20 dp icon and size-aware content padding; at least 48 dp interactive area |
| Primary contextual action | Medium tokens: 56 dp container and 24 dp icon on the Home action, Edit config and Save |
| Dialog actions | Native `TextButton`; error-colored actions use component colors so disabled states remain correct |
| Indeterminate loading | Native morphing `LoadingIndicator` for screen/dialog loading |
| Task progress | Native `LinearWavyProgressIndicator`, including the patcher's determinate and error states |
| Compact inline activity | Small native circular indicators remain in constrained button/catalog rows |
| Prominent content icons | Native `MaterialShapes.Cookie6Sided.toShape()` container; the rail header retains its shell shape |
| Cards | Native surface/elevation defaults, themed 20/28 dp corners and 16 dp content padding |
| Top app bars | Native `MediumFlexibleTopAppBar` with emphasized headlines on main destinations; compact app bars with Back on nested screens |
| Floating navigation | Native `NavigationBar` items with a 64 dp tonal selection indicator, 28 dp corners, outline and elevation; existing detached placement |
| Status and introduction cards | Existing paired primary/secondary/tertiary container colors, with text explaining the status |
| Settings and filters | Native switches, radios and filter chips; existing selection behavior and row composition |
| Configuration input | Native outlined text field with its focus/disabled states and existing exact-byte editing behavior |

Settings rows own radio/switch semantics; passive children keep null callbacks.
Standalone module and repository switches have accessible names. Section
headings expose heading semantics. Existing wrapping action groups and scroll
containers accommodate narrower widths and larger text.

## Navigation preservation

The phone navigation remains inside its existing bottom-center overlay with
horizontal and vertical margins, safe-drawing insets, maximum width and content
clearance. It is not attached to the display edges. The native
`NavigationBar`/`NavigationBarItem` own item layout, selection, animation,
clicks and accessibility semantics. All four destinations retain
their existing order, icons, labels, selection state and callbacks; the new
secondary-container selection indicator and outlined floating surface are an
intentional visual redesign. The wide-screen navigation rail is unchanged.

`ShortNavigationBar` in the pinned alpha version did not lay out all four
destinations correctly in the emulator. The floating panel therefore uses
`NavigationBarItem` with the shared Expressive theme and a centered icon slot.

When updating these dependencies, verify the four destinations in light and dark
mode, including the floating margins, item labels, selected state, and 360 dp
large-font layout.

## Verification

The debug APK builds with JDK 17 and the existing API 35 toolchain:

```sh
./gradlew :manager:assembleDebug :manager:testDebugUnitTest :standalone-ui:testDebugUnitTest
```

All 97 unit tests pass (manager: 90; standalone UI: 7), and the APK signature
verifies. Emulator checks cover all four destinations in light and dark mode, module
details, the config editor, reset cancellation, back navigation, catalog sources,
Access, Diagnostics and switching System/Light/Dark/Dynamic themes. Responsive
checks cover a 360 dp viewport with font scale 1.3 and a 731 dp landscape viewport
using the existing rail. Physical-device verification remains separate.

## Official references reviewed

- [Material 3 Expressive and theming in Compose](https://developer.android.com/develop/ui/compose/designsystems/material3)
- [Compose Material 3 release notes](https://developer.android.com/jetpack/androidx/releases/compose-material3#1.5.0-alpha06)
- [Material motion](https://m3.material.io/styles/motion/overview/how-it-works)
- [Material typography](https://m3.material.io/styles/typography/overview)
- [Material shapes](https://m3.material.io/styles/shape/overview)
- [Compose accessibility defaults](https://developer.android.com/develop/ui/compose/accessibility/api-defaults)
- [Exact Material 3 1.5.0-alpha06 source archive](https://dl.google.com/dl/android/maven2/androidx/compose/material3/material3-android/1.5.0-alpha06/material3-android-1.5.0-alpha06-sources.jar)

The exact source archive was checked for `MaterialExpressiveTheme`, `Typography`,
`Shapes`, `MotionScheme`, `ButtonDefaults`, animated button overloads,
`LoadingIndicator`, `WavyProgressIndicator` and `MaterialShapes`, including their
generated tokens. Navigation sources/tokens were compared with the previous
1.3.1 dependency to identify defaults that required compatibility adjustments.
