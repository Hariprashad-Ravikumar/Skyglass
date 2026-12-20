#!/usr/bin/env python3
"""Builds skydata/cities.tsv, the offline city list used for picking an observing location.

Usage: python3 -I tools/build_cities.py <ne_10m_populated_places_simple.geojson> <out_dir> [ne_10m_populated_places.geojson]

The optional third file (the full Natural Earth table) supplies an IANA time zone per place.

Source: Natural Earth 1:10m "Populated Places" (simple), public domain,
https://www.naturalearthdata.com/downloads/10m-cultural-vectors/10m-populated-places/

Output: one place per line, tab separated, no header, sorted by population (largest first):
  name, ascii name, admin1, country, ISO 3166-1 alpha-2, latitude, longitude, population
Latitude and longitude are WGS84 degrees with 4 decimals (about 11 m), north and east positive.
Empty fields stay empty. The ascii name is left empty when it equals the name.
A few country names are shortened or corrected (see COUNTRY_FIXES). Natural Earth marks places without an ISO code with "-99"; those become empty.
Uses only the Python standard library.
"""
import json
import os
import sys


# Natural Earth country names that read oddly in a location label, or carry a typo in the source.
COUNTRY_FIXES = {
    'United States of America': 'United States',
    'Necw Zealand': 'New Zealand',
    'Hong Kong S.A.R.': 'Hong Kong',
    'Macau S.A.R': 'Macau',
    'Guinea Bissau': 'Guinea-Bissau',
    'eSwatini': 'Eswatini',
}


def clean(value):
    """Turns a source value into a single-line field with no tabs."""
    if value is None:
        return ''
    text = str(value).strip()
    if text in ('-99', '-99.0'):
        return ''
    return ' '.join(text.replace('\t', ' ').split())


def load_zones(path):
    """IANA time zone per place from the full Natural Earth populated places file, keyed by ne_id."""
    with open(path, encoding='utf-8') as f:
        features = json.load(f)['features']
    zones = {}
    for feature in features:
        p = feature['properties']
        tz = clean(p.get('TIMEZONE'))
        ne_id = p.get('NE_ID') or p.get('ne_id')
        if tz and ne_id:
            zones[ne_id] = tz
    return zones


def fill_missing_zones(rows):
    """Places without a zone borrow the zone of the nearest place in the same country that has one."""
    import math
    with_zone = [(float(r[5]), float(r[6]), r[4], r[8]) for r in rows if r[8]]
    for i, r in enumerate(rows):
        if r[8] or not with_zone:
            continue
        lat, lon = float(r[5]), float(r[6])
        best, best_d = '', 1e18
        for la, lo, cc, tz in with_zone:
            if cc != r[4]:
                continue
            d = (la - lat) ** 2 + ((lo - lon) * math.cos(math.radians(lat))) ** 2
            if d < best_d:
                best, best_d = tz, d
        if best:
            rows[i] = r[:8] + (best,)


def main():
    if len(sys.argv) not in (3, 4):
        sys.exit(__doc__)
    src, out_dir = sys.argv[1], sys.argv[2]
    zones = load_zones(sys.argv[3]) if len(sys.argv) > 3 else {}
    with open(src, encoding='utf-8') as f:
        features = json.load(f)['features']

    rows = []
    seen = set()
    for feature in features:
        p = feature['properties']
        name = clean(p.get('name'))
        if not name:
            continue
        ascii_name = clean(p.get('nameascii'))
        if ascii_name == name:
            # Same text twice adds nothing; the reader falls back to the name.
            ascii_name = ''
        lat = float(p['latitude'])
        lon = float(p['longitude'])
        pop = p.get('pop_max')
        pop = int(pop) if pop is not None and pop > 0 else 0
        row = (name, ascii_name, clean(p.get('adm1name')), COUNTRY_FIXES.get(clean(p.get('adm0name')), clean(p.get('adm0name'))),
               clean(p.get('iso_a2')).upper(), '%.4f' % lat, '%.4f' % lon, str(pop),
               zones.get(p.get('ne_id'), ''))
        if row in seen:
            continue
        seen.add(row)
        rows.append(row)

    fill_missing_zones(rows)

    # Largest first; ties broken by name so the output is stable between runs.
    rows.sort(key=lambda r: (-int(r[7]), r[0], r[3], r[5], r[6]))

    os.makedirs(out_dir, exist_ok=True)
    path = os.path.join(out_dir, 'cities.tsv')
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        for r in rows:
            f.write('\t'.join(r) + '\n')
    print('cities.tsv: %d places, %d bytes' % (len(rows), os.path.getsize(path)))


if __name__ == '__main__':
    main()
