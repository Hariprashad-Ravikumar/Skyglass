#!/usr/bin/env python3
"""Builds the compact sky data files in skydata/ from public source catalogs.

Usage: python3 tools/build_data.py <source_dir> <out_dir>

Expected files in <source_dir>:
  hygdata_v41.csv               HYG database v4.1 (CC BY-SA 4.0), astronexus
  constellations.lines.json     d3-celestial (BSD 3-Clause), Olaf Frohn
  constellations.json           d3-celestial
  constellations.borders.json   d3-celestial (from Davenhall & Leggett 1989, VizieR VI/49)
  mw.json                       d3-celestial (Milky Way outlines, J. R. Vieira)
  NGC.csv                       OpenNGC (CC BY-SA 4.0), Mattia Verga
"""
import csv, json, math, struct, sys, os
import numpy as np

SRC, OUT = sys.argv[1], sys.argv[2]
os.makedirs(OUT, exist_ok=True)
MAG_LIMIT = 8.0

def ra_from_lon(lon):
    return lon + 360.0 if lon < 0 else lon

# ---------------------------------------------------------------- stars
def build_stars():
    rows = []
    with open(os.path.join(SRC, 'hygdata_v41.csv'), newline='') as f:
        for r in csv.DictReader(f):
            if r['proper'] == 'Sol':
                continue
            try:
                mag = float(r['mag'])
            except ValueError:
                continue
            if mag > MAG_LIMIT:
                continue
            rows.append(r)
    rows.sort(key=lambda r: float(r['mag']))
    out = bytearray()
    out += b'SGST' + struct.pack('<ii', 1, len(rows))
    names = []
    for i, r in enumerate(rows):
        ra = float(r['ra']) * 15.0  # hours -> degrees
        dec = float(r['dec'])
        pmra = float(r['pmra'] or 0)
        pmdec = float(r['pmdec'] or 0)
        mag = float(r['mag'])
        try:
            ci = float(r['ci'])
        except ValueError:
            ci = 0.6
        hip = int(r['hip']) if r['hip'] else 0
        hd = int(r['hd']) if r['hd'] else 0
        hr = int(r['hr']) if r['hr'] else 0
        dist = float(r['dist'] or 0)
        if dist >= 100000:  # HYG uses 100000 for unknown
            dist = 0.0
        out += struct.pack('<ffffhhiiif', math.radians(ra), math.radians(dec), pmra, pmdec,
                           int(round(mag * 100)), int(round(max(-1, min(3, ci)) * 1000)), hip, hd, hr, dist)
        proper = r['proper'].strip()
        bayer = r['bayer'].strip()
        flam = r['flam'].strip()
        con = r['con'].strip()
        spect = r['spect'].strip()
        var = r['var'].strip()
        if proper or bayer or flam or mag <= 6.5:
            names.append('\t'.join([str(i), proper, bayer, flam, con, spect, var]))
    with open(os.path.join(OUT, 'stars.bin'), 'wb') as f:
        f.write(out)
    with open(os.path.join(OUT, 'stars_names.tsv'), 'w') as f:
        f.write('\n'.join(names) + '\n')
    print('stars', len(rows), 'named rows', len(names))

# ---------------------------------------------------------------- constellations
def build_constellations():
    lines = {f['id']: f['geometry']['coordinates'] for f in json.load(open(os.path.join(SRC, 'constellations.lines.json')))['features']}
    out = []
    for f in json.load(open(os.path.join(SRC, 'constellations.json')))['features']:
        p = f['properties']
        lon, lat = f['geometry']['coordinates']
        out.append('C\t%s\t%s\t%s\t%s\t%.4f\t%.4f' % (f['id'], p['name'], p.get('gen', ''), p.get('rank', '3'), ra_from_lon(lon), lat))
        for pl in lines.get(f['id'], []):
            out.append('L\t' + '\t'.join('%.4f,%.4f' % (ra_from_lon(x), y) for x, y in pl))
    for f in json.load(open(os.path.join(SRC, 'constellations.borders.json')))['features']:
        for pl in f['geometry']['coordinates']:
            out.append('B\t' + '\t'.join('%.4f,%.4f' % (ra_from_lon(x), y) for x, y in pl))
    with open(os.path.join(OUT, 'constellations.tsv'), 'w') as fo:
        fo.write('\n'.join(out) + '\n')
    print('constellation rows', len(out))

# ---------------------------------------------------------------- deep sky
TYPE_MAP = {'G': 'galaxy', 'GPair': 'galaxy', 'GTrpl': 'galaxy', 'GGroup': 'galaxy', 'OCl': 'open_cluster',
            'GCl': 'globular_cluster', 'PN': 'planetary_nebula', 'Neb': 'nebula', 'HII': 'nebula',
            'EmN': 'nebula', 'RfN': 'nebula', 'Cl+N': 'cluster_nebula', 'SNR': 'supernova_remnant', '*Ass': 'asterism'}

def hms(s, hours):
    sign = -1 if s.strip().startswith('-') else 1
    a = [float(x) for x in s.strip().lstrip('+-').split(':')]
    v = a[0] + a[1] / 60 + a[2] / 3600
    return sign * v * (15 if hours else 1)

def build_dsos():
    out = []
    with open(os.path.join(SRC, 'NGC.csv'), newline='') as f:
        for r in csv.DictReader(f, delimiter=';'):
            t = TYPE_MAP.get(r['Type'])
            if not t or not r['RA']:
                continue
            mag = r['V-Mag'] or r['B-Mag']
            mag = float(mag) if mag else 99.0
            messier = r['M'].strip()
            if not messier and mag > 10.0:
                continue
            name = r['Name']
            if name.startswith('NGC'):
                name = 'NGC ' + str(int(name[3:7])) + name[7:]
            elif name.startswith('IC'):
                name = 'IC ' + str(int(name[2:6])) + name[6:]
            maj = float(r['MajAx']) if r['MajAx'] else 0
            mn = float(r['MinAx']) if r['MinAx'] else maj
            pa = float(r['PosAng']) if r['PosAng'] else 0
            m = ('M' + str(int(messier))) if messier else ''
            common = r['Common names'].split(',')[0].strip()
            out.append('\t'.join([name, m, t, '%.5f' % hms(r['RA'], True), '%.5f' % hms(r['Dec'], False),
                                  '%.1f' % mag, '%.1f' % maj, '%.1f' % mn, '%.0f' % pa, r['Const'], common]))
    # Messier objects missing from NGC/IC (M24, M40, M45, M73 etc. live in addendum or have no NGC)
    have = {l.split('\t')[1] for l in out}
    for f in json.load(open(os.path.join(SRC, 'messier.json')))['features']:
        p = f['properties']
        if p['name'] in have:
            continue
        lon, lat = f['geometry']['coordinates']
        t = {'oc': 'open_cluster', 'gc': 'globular_cluster', 'pn': 'planetary_nebula', 'bn': 'nebula', 'en': 'nebula',
             'rn': 'nebula', 'snr': 'supernova_remnant', 'sg': 'galaxy', 'eg': 'galaxy', 'ig': 'galaxy', 'as': 'asterism',
             'ds': 'asterism', 'sc': 'open_cluster', 'pos': 'asterism'}.get(p['type'], 'asterism')
        dim = p.get('dim', '') or '0'
        try:
            maj = float(dim.split('x')[0])
        except ValueError:
            maj = 0
        out.append('\t'.join([p['name'], p['name'], t, '%.5f' % ra_from_lon(lon), '%.5f' % lat, '%.1f' % float(p['mag']),
                              '%.1f' % maj, '%.1f' % maj, '0', '', p.get('alt', '')]))
    out.sort(key=lambda l: float(l.split('\t')[5]))
    with open(os.path.join(OUT, 'dsos.tsv'), 'w') as fo:
        fo.write('\n'.join(out) + '\n')
    print('dsos', len(out), 'messier', sum(1 for l in out if l.split('\t')[1]))

# ---------------------------------------------------------------- milky way
def build_milkyway(step=0.5):
    nx, ny = int(360 / step), int(180 / step) + 1
    total = np.zeros((ny, nx), np.float32)
    feats = json.load(open(os.path.join(SRC, 'mw.json')))['features']
    for f in feats:
        marks = np.zeros((ny + 1, nx), np.int32)
        for poly in f['geometry']['coordinates']:
            for ring in poly:
                pts = [(ra_from_lon(x), y) for x, y in ring]
                for (l0, b0), (l1, b1) in zip(pts, pts[1:] + pts[:1]):
                    if abs(l1 - l0) > 180:  # seam crossing: shift to make continuous
                        if l1 > l0: l1 -= 360
                        else: l1 += 360
                    if l0 == l1:
                        continue
                    lo, hi = min(l0, l1), max(l0, l1)
                    # columns whose centre lies in [lo, hi)
                    c0 = math.ceil(lo / step - 0.5)
                    c1 = math.ceil(hi / step - 0.5)
                    for c in range(c0, c1):
                        lc = (c + 0.5) * step
                        t = (lc - l0) / (l1 - l0)
                        b = b0 + t * (b1 - b0)
                        row = int(math.floor((90 - b) / step + 0.5))  # rows with dec below crossing are counted
                        row = max(0, min(ny, row))
                        marks[row, c % nx] += 1
        crossings = np.cumsum(marks, axis=0)[:ny]
        total += (crossings % 2).astype(np.float32)
    # blur with a separable gaussian (sigma ~ 1 deg), wrapping in RA
    sigma = 1.0 / step
    k = np.arange(-int(3 * sigma), int(3 * sigma) + 1)
    w = np.exp(-0.5 * (k / sigma) ** 2); w /= w.sum()
    blurred = sum(wi * np.roll(total, ki, axis=1) for ki, wi in zip(k, w))
    pad = np.pad(blurred, ((len(k), len(k)), (0, 0)), mode='edge')
    blurred = sum(wi * pad[len(k) + ki: len(k) + ki + ny] for ki, wi in zip(k, w))
    # downsample to 1 degree
    ds = 2
    small = blurred[::ds, ::ds]
    arr = np.clip(small / 5.0 * 255, 0, 255).astype(np.uint8)
    h, wdt = arr.shape
    with open(os.path.join(OUT, 'milkyway.bin'), 'wb') as fo:
        fo.write(b'SGMW' + struct.pack('<ii', wdt, h) + arr.tobytes())
    try:
        from PIL import Image
        Image.fromarray(arr[::-1, ::-1][::-1]).save('/tmp/mw_preview.png')
    except Exception as e:
        print(e)
    print('milkyway grid', wdt, h)

build_stars()
build_constellations()
build_dsos()
build_milkyway()
