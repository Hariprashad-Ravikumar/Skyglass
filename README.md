# Skyglass

Skyglass is a free, open-source planetarium for Android. Hold your phone up and it shows the stars, planets and constellations in that part of the sky, for your location and the current time, or any other time you pick.

It runs offline, has no ads or accounts, and doesn't ask for internet access.

## What it does

- **Stars:** 41,487 stars down to magnitude 8, coloured by temperature, with names from the IAU list and Bayer letters when you zoom in. Each star's proper motion is applied for the date you're viewing.
- **Solar System:** the Sun, the Moon with its true phase and lit side, the eight planets and Pluto. Mercury, Venus and Mars show phases, Saturn's rings tilt the way they do in reality, and Jupiter's four large moons appear when you zoom in.
- **Constellations:** all 88, with stick figures, names and optional IAU boundaries.
- **Deep sky:** 541 galaxies, clusters and nebulae, including every Messier object, drawn at their real size and orientation.
- **The sky itself:** the Milky Way band, twilight and daylight colours that follow the Sun, moonlight, a light pollution setting from Bortle 1 to 9, dimming near the horizon and atmospheric refraction.
- **Point at the sky:** turn on Point mode and the view follows your phone using its rotation sensor, corrected from magnetic to true north.
- **Search:** type a name ("Vega"), a Bayer designation ("α Cen" or "alpha cen"), or a catalogue number ("M31", "NGC 7000", "HIP 32349") and the view swings to it.
- **Time travel:** jump to any date and time, step by minutes, hours or days, or run time at up to a day per second in either direction.
- **Details:** tap anything for its magnitude, distance, spectral type, coordinates and its next rise, transit and set. The Moon card also lists the next phases.
- **Night mode:** turns the whole screen red so your eyes stay dark-adapted.

## Install

Download the APK from the [Releases](../../releases) page, open it on your phone and allow the install. Android 10 or newer is needed.

Every push to `main` also builds an APK, which you can download from the Actions tab under the "CI" workflow.

## Accuracy

The Sun, Moon and planets come from [Astronomy Engine](https://github.com/cosinekitty/astronomy), which uses VSOP87 for the planets and a full lunar theory for the Moon, and agrees with NASA JPL Horizons to about an arcminute. Positions include light-time, aberration, precession, nutation and the observer's own place on Earth (topocentric parallax, which moves the Moon by up to a degree).

The test suite in `core/src/test` checks the engine against published events:

| Check | Source of the expected value |
|---|---|
| Sun declination at the June 2026 solstice equals the obliquity (23.44°) | USNO solstice time |
| Sun crosses the equator at the March 2026 equinox | USNO equinox time |
| Moon centred on the Sun at the 12 August 2026 total eclipse | NASA eclipse catalogue |
| Moon opposite the Sun at the 3 March 2026 lunar eclipse | NASA eclipse catalogue |
| Sunrise in San Jose on 21 December 2026 at 07:19 PST, within 3 minutes | USNO sun tables |
| Polaris stands at the observer's latitude, within 0.8° | Geometry |
| Arcturus moves −0.0555° in declination per century | Hipparcos proper motion |

Run them with `./gradlew :core:test`.

## How it's built

The project has three modules.

- `core` is plain Kotlin with no Android code: catalogues, astronomy, the stereographic projection, the renderer, search and object details. The renderer draws through a small `Painter` interface, so the same code runs on the phone and on a desktop JVM.
- `app` is the Android app: a custom `View` that implements `Painter` with Canvas, Jetpack Compose for the controls, and the rotation sensor for Point mode. It needs no Google Play services, so it can go on F-Droid.
- `desktop` renders test scenes to PNG files with Java2D. CI runs it on every push, which makes rendering changes easy to review without a phone.

The sky data in `skydata/` is generated from the source catalogues by `tools/build_data.py`.

## Building

You need JDK 17 and the Android SDK.

```
./gradlew :core:test            # engine tests, no Android SDK needed
./gradlew :desktop:run          # renders preview images into preview-out/
./gradlew :app:assembleDebug    # builds the APK
```

Without an Android SDK, Gradle skips the `app` module so the engine still builds and tests.

## Credits and licenses

The code is MIT licensed. The star and deep sky data are CC BY-SA 4.0 and the constellation and Milky Way data are BSD 3-Clause; [DATA-LICENSES.md](DATA-LICENSES.md) lists every source.

Thanks to David Nash for the HYG database, Mattia Verga for OpenNGC, Olaf Frohn for d3-celestial, and Don Cross for Astronomy Engine.
