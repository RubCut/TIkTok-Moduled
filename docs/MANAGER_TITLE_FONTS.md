# Manager screen title fonts

Screen app bars use packaged fonts and work offline:

- Cyrillic Unicode script (including Russian and Ukrainian): Google Sans.
- Other characters: Google Sans Flex.
- Combining marks inherit the preceding script. Mixed titles choose the family
  per script run, so Latin product names keep Google Sans Flex in a Cyrillic title.

`ScreenTitle.kt` shares the selection between Compose app bars and the native
View toolbar in `BaseScreenActivity`. Existing title sizes, weights, colors,
line heights, truncation and app bar animations are retained. Body text and
navigation labels retain their existing typography.

Compose font entries explicitly set the variable `wght` axis to 400, 500, 600,
or 700 to match the requested weight. Weight metadata alone does not select a
variable font instance in the resource-font overload used by Compose 1.9.0.

The original variable TTFs come from the official Google Fonts repository:

| Family | Source under `https://github.com/google/fonts/tree/main/ofl/` | SHA-256 |
| --- | --- | --- |
| Google Sans | `googlesans/GoogleSans[GRAD,opsz,wght].ttf` | `d0a87d835a944b8b40d0e82a5651bb59ab97b936a2aeed5946eb57e7b2a3a90a` |
| Google Sans Flex | `googlesansflex/GoogleSansFlex[ROND,opsz,slnt,wdth,wght].ttf` | `a9ac770798857d5e8ac593ced42b22e40a7c08cec98319f92b0eccc2783a77ba` |

Both fonts are distributed under the SIL Open Font License. The unmodified
license and copyright notices are included in the APK at
`assets/font-licenses/googlesans-OFL.txt` and
`assets/font-licenses/googlesansflex-OFL.txt`.

Resource validation checks the font name tables, variable axes, Latin coverage,
and Google Sans coverage of Russian and Ukrainian Cyrillic, including
`ЁёҐЄІЇґєії`.
