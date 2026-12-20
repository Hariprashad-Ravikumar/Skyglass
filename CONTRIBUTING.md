# Contributing to Skyglass

Thanks for helping. Bug reports, accuracy checks against published data, and code changes are all welcome. Please open an issue before starting on a large change so we can agree on the approach first.

## Building

You need JDK 17. The Android SDK is needed only for the `app` module.

```
./gradlew :core:test            # engine tests, no Android SDK needed
./gradlew :desktop:run          # renders preview images into preview-out/
./gradlew :app:assembleDebug    # builds the APK
```

Without an Android SDK, Gradle skips the `app` module, so you can still build and test the engine. To build the app, install the SDK (compile SDK 35) and point `ANDROID_HOME` or `local.properties` at it.

CI runs the same commands on every push, plus `:app:testDebugUnitTest`, `:app:lintDebug` and a release build.

## How the code is split

- `core` is plain Kotlin with no Android code. It holds the catalogues, the astronomy, the stereographic projection, the renderer, search and object details. The renderer draws through a small `Painter` interface, so the same code runs on the phone and on a desktop JVM.
- `app` is the Android app: a custom `View` that implements `Painter` with Canvas, Jetpack Compose for the controls, and the rotation sensor for Point mode. It must not depend on Google Play services, so it can stay on F-Droid.
- `desktop` renders test scenes to PNG files with Java2D. Use it to check rendering changes without a phone, and attach before and after images to pull requests that change how the sky looks.

Astronomy belongs in `core`. If a change needs the phone, keep the Android part in `app` and the logic in `core` where it can be tested.

## Regenerating the sky data

The files in `skydata/` are generated. Do not edit them by hand. Rebuild them with:

```
python3 tools/build_data.py <source_dir> skydata
```

The script needs Python 3 with NumPy. Pillow is optional and only used to write a preview image of the Milky Way. Put these files in `<source_dir>`:

| File | Source |
|---|---|
| `hygdata_v41.csv` | HYG database v4.1 (astronexus) |
| `NGC.csv` | OpenNGC (Mattia Verga) |
| `constellations.json` | d3-celestial (Olaf Frohn) |
| `constellations.lines.json` | d3-celestial |
| `constellations.borders.json` | d3-celestial |
| `messier.json` | d3-celestial |
| `mw.json` | d3-celestial |

Download them from the projects listed in [DATA-LICENSES.md](DATA-LICENSES.md). If you change the script or update a source version, say which version you used in the pull request and update DATA-LICENSES.md to match. Run `./gradlew :core:test` afterwards, since the catalogue tests check star counts, names, the 88 constellations and the 110 Messier objects.

## Tests

Every pull request must keep `./gradlew :core:test` passing. Add tests for new behaviour in `core/src/test`.

Accuracy tests need a citable source for the expected value. Put a comment in the test that names the source and the published value, for example:

```kotlin
// Solstice 2026 June 21 08:24 UTC (USNO). Declination then equals the obliquity, 23.44 degrees.
```

Good sources are USNO, NASA (eclipse catalogue, JPL Horizons), IMCCE and the Hipparcos catalogue. Set the tolerance from how precisely the source tabulates the value. Do not widen a tolerance to make a failing test pass, and do not copy the expected value from what the code currently prints.

If you change a test in the table in README.md, update the table too.

## Pull requests

- Keep each pull request to one change, with a short description of what it does and why.
- Run `./gradlew :core:test` and, if you touched rendering, `./gradlew :desktop:run` before you push.
- The app must keep working offline. Do not add the internet permission, analytics, ads or tracking libraries.
- Match the style of the code around your change.

## Licensing

The code is MIT licensed (see `LICENSE`). By sending a pull request you agree that your code is released under the same license.

The sky data keeps the license of its source, as listed in [DATA-LICENSES.md](DATA-LICENSES.md). The star and deep sky files are CC BY-SA 4.0, so changed versions of `stars.bin`, `stars_names.tsv` and `dsos.tsv` must be shared under the same license with the credits kept. The constellation and Milky Way data are BSD 3-Clause. Do not add data from a source whose license does not allow redistribution in an open-source app.
