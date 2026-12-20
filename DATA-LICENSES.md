# Data sources and licenses

The app code is MIT licensed (see `LICENSE`). The sky data in `skydata/` is built by
`tools/build_data.py` from the catalogues below, and each file keeps its source's license.

| File | Built from | License |
|---|---|---|
| `stars.bin`, `stars_names.tsv` | [HYG database v4.1](https://codeberg.org/astronexus/hyg) by David Nash (astronexus), a merge of the Hipparcos, Yale Bright Star and Gliese catalogues. Proper names follow the IAU Working Group on Star Names. | CC BY-SA 4.0 |
| `dsos.tsv` | [OpenNGC](https://github.com/mattiaverga/OpenNGC) by Mattia Verga (NGC, IC and Messier objects), plus Messier entries from d3-celestial for the few objects outside NGC/IC | CC BY-SA 4.0 (OpenNGC), BSD 3-Clause (d3-celestial) |
| `constellations.tsv` | [d3-celestial](https://github.com/ofrohn/d3-celestial) by Olaf Frohn: stick figures after the IAU constellation charts, label positions, and boundaries from Davenhall & Leggett (1989), VizieR VI/49 | BSD 3-Clause |
| `milkyway.bin` | Milky Way outline contours from d3-celestial, after the Milky Way Outline Catalog by José R. Vieira, rasterised and smoothed by `tools/build_data.py` | BSD 3-Clause (d3-celestial) |
| `cities.tsv` | [Natural Earth](https://www.naturalearthdata.com/downloads/10m-cultural-vectors/10m-populated-places/) 1:10m Populated Places (simple), 7,342 cities and towns with region, country, position and population; built by `tools/build_cities.py`, which shortens a few country names and fixes one source typo | Public domain |

Because two sources are CC BY-SA 4.0, anyone who redistributes changed versions of
`stars.bin`, `stars_names.tsv` or `dsos.tsv` must share them under the same license and keep the credits above.

## Code from others

`core/src/main/kotlin/io/github/cosinekitty/astronomy/astronomy.kt` is
[Astronomy Engine](https://github.com/cosinekitty/astronomy) by Don Cross, MIT licensed, included unchanged.
It computes the Sun, Moon and planets with VSOP87 and a full lunar theory, and is tested by its author
against JPL Horizons to within about one arcminute.
