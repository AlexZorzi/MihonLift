# Translating MihonLift

MihonLift is available in English, German (Deutsch) and Italian (Italiano). Adding a language,
or fixing a translation, takes one file and one pull request. No code changes are needed.

## Where the text lives

| File | Language |
|---|---|
| [`app/src/main/res/values/strings.xml`](../app/src/main/res/values/strings.xml) | English, the original. Every other language is checked against it. |
| `app/src/main/res/values-de/strings.xml` | German |
| `app/src/main/res/values-it/strings.xml` | Italian |
| `app/src/main/res/values-<code>/strings.xml` | Your language |

The folder name is `values-` plus the language code: `values-fr` for French,
`values-es` for Spanish, `values-pt-rBR` for Brazilian Portuguese, `values-b+sr+Latn` for Serbian
in Latin script. Android picks it up automatically, and the app's language list
(Settings › Appearance › Language) shows it on the next build.

## Adding a language

1. Copy `app/src/main/res/values/strings.xml` to `app/src/main/res/values-<code>/strings.xml`.
2. Translate the text between the tags. Leave the `name="…"` attributes as they are.
3. Delete the `app_name` line (it is marked `translatable="false"`).
4. Open a pull request. Untranslated lines can simply be left out: those show in English.

You can also edit the file directly on GitHub (pencil icon) and let GitHub create the pull request.

## Rules for the text

These are checked automatically (`TranslationsTest`), so a mistake shows up as a failed check on
your pull request with the line to fix:

- **Placeholders stay as they are**: `%1$s` (text), `%1$d` (number), `%1$.1f` (decimal),
  `%2$02d` (two-digit number). You may move them within the sentence, but don't change, add or
  remove them. Numbered ones (`%1$s`, `%2$s`) can swap order if your language needs it.
- **Escape apostrophes and double quotes**: write `l\'originale` and `\"Mihon\"`. Typographic
  quotes like „…“, «…» or “…” need no escape.
- **`\n` is a line break**: keep it where the English has one.
- **`…` and `›`** are single characters. `›` separates menu steps, for example
  `More › Settings`. Use the names of the menus as they appear in your translation (and in Mihon,
  for Mihon's own menus).

## Plurals

Some lines change with a number. They look like this:

```xml
<plurals name="chapter_count">
    <item quantity="one">%d chapter</item>
    <item quantity="other">%d chapters</item>
</plurals>
```

Add the forms your language uses: `zero`, `one`, `two`, `few`, `many`, `other`. Polish, for
example, needs `one`, `few`, `many` and `other`. `other` is always required. The
[Unicode plural rules](https://www.unicode.org/cldr/charts/latest/supplemental/language_plural_rules.html)
list which forms each language has.

## Words to keep

- Product and model names stay as they are: MihonLift, Mihon, Real-CUGAN, Real-ESRGAN, waifu2x,
  SPAN, NomosUni, ncnn, Vulkan, NPU, GPU, CPU, Qualcomm, MediaTek, Google Tensor, Exynos, GitHub,
  Ko-fi, PayPal.
- `downloads`, `local` and `autobackup` are folder names inside Mihon's storage folder: keep them
  in English.
- File formats: JPEG, PNG, WebP, AVIF, HEIF, JXL, GIF, CBZ.

## Testing your translation

If you build the app (Android Studio, or `./gradlew assembleDebug`), set the language in the app
under Settings › Appearance › Language, or on Android 13+ under the phone's
Settings › Apps › MihonLift › Language. `./gradlew testDebugUnitTest` runs the same checks as the
pull request.

Logs, the exported log and bug reports stay in English on purpose: they are read by the
developer.
