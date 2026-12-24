#!/usr/bin/env python3
"""Regenerates fixtures/synthetic and fixtures/hostile deterministically.

The real fixtures in fixtures/real are copies of the files the iOS app ships in
OpenHikes/SimulatedLocations and are never rewritten by this script.

Everything here is a few KB so that it can live in git; the 50 000-point
stress documents are built in memory by the tests and benchmarks instead.

    python fixtures/generate.py
"""

import math
import pathlib

ROOT = pathlib.Path(__file__).resolve().parent
NS = 'xmlns="http://www.topografix.com/GPX/1/1"'
HEAD = '<?xml version="1.0" encoding="UTF-8"?>\n'


def write(folder: str, name: str, text: str | bytes) -> None:
    path = ROOT / folder / name
    path.parent.mkdir(parents=True, exist_ok=True)
    data = text if isinstance(text, bytes) else text.encode("utf-8")
    path.write_bytes(data)


def trkpt(lat, lon, ele=None, time=None, extra=""):
    inner = ""
    if ele is not None:
        inner += f"<ele>{ele}</ele>"
    if time is not None:
        inner += f"<time>{time}</time>"
    return f'<trkpt lat="{lat:.7f}" lon="{lon:.7f}">{inner}{extra}</trkpt>'


def iso(seconds: int) -> str:
    h, rem = divmod(seconds, 3600)
    m, s = divmod(rem, 60)
    return f"2025-05-17T{6 + h:02d}:{m:02d}:{s:02d}Z"


# ---------------------------------------------------------------- synthetic

# Two segments with a 20 minute coffee stop between them.
pts_a = [trkpt(47.6000 + i * 0.0002, 12.8000 + i * 0.0001, 600 + i * 2, iso(i * 20)) for i in range(40)]
pts_b = [trkpt(47.6080 + i * 0.0002, 12.8040 + i * 0.0001, 680 - i * 1, iso(800 + 1200 + i * 20)) for i in range(40)]
write(
    "synthetic",
    "multi_segment_pause.gpx",
    HEAD + f'<gpx version="1.1" creator="fixture" {NS}><trk><name>Two segments</name>'
    f'<trkseg>{"".join(pts_a)}</trkseg><trkseg>{"".join(pts_b)}</trkseg></trk></gpx>',
)

# A planned route (rte) rather than a recorded track.
rtepts = "".join(
    f'<rtept lat="{47.55 + i * 0.001:.6f}" lon="{12.75 + i * 0.0007:.6f}"><ele>{500 + i * 5}</ele><name>RP{i}</name></rtept>'
    for i in range(12)
)
write("synthetic", "route_only.gpx", HEAD + f'<gpx version="1.1" creator="fixture" {NS}><rte><name>Planned</name>{rtepts}</rte></gpx>')

# Waypoints of every symbol, a photograph, and one off the track.
sym = ["Camp", "Caution", "Junction", "Parking", "Shelter", "Summit", "Viewpoint", "Water", "summit", "Flag"]
wpts = "".join(
    f'<wpt lat="{47.6 + i * 0.0004:.6f}" lon="{12.8 + i * 0.0002:.6f}"><name>Place {i}</name><sym>{s}</sym><desc>note {i} &amp; more</desc></wpt>'
    for i, s in enumerate(sym)
)
photo = '<wpt lat="47.600800" lon="12.800400"><name>Photo</name><sym>Photo</sym><time>2025-05-17T06:10:00Z</time></wpt>'
far = '<wpt lat="10.000000" lon="10.000000"><name>Far away</name></wpt>'
track = "".join(trkpt(47.6 + i * 0.0002, 12.8 + i * 0.0001, 600 + i, iso(i * 15)) for i in range(60))
write(
    "synthetic",
    "waypoints_symbols_photo.gpx",
    HEAD + f'<gpx version="1.1" creator="fixture" {NS}>{wpts}{photo}{far}<trk><name>With places</name><trkseg>{track}</trkseg></trk></gpx>',
)

# Garmin extensions, foreign namespaces, comments, CDATA and a prefixed root.
ext = "".join(
    trkpt(
        47.65 + i * 0.0003,
        12.9 + i * 0.0002,
        700 + i,
        iso(i * 10),
        '<extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>131</gpxtpx:hr><gpxtpx:cad>80</gpxtpx:cad></gpxtpx:TrackPointExtension></extensions>',
    )
    for i in range(30)
)
write(
    "synthetic",
    "foreign_extensions.gpx",
    HEAD
    + '<gpx version="1.1" creator="Garmin Connect" xmlns="http://www.topografix.com/GPX/1/1" '
    'xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1" xmlns:foo="urn:foo">'
    '<!-- exported by a watch --><metadata><name><![CDATA[Run & Climb <1>]]></name><author><name>Ann</name></author>'
    '<keywords>alpine, test</keywords></metadata>'
    f'<trk><name>Garmin</name><foo:note>ignored</foo:note><trkseg>{ext}</trkseg></trk></gpx>',
)
write(
    "synthetic",
    "prefixed_namespace.gpx",
    HEAD
    + '<g:gpx xmlns:g="http://www.topografix.com/GPX/1/1" version="1.1" creator="x"><g:trk><g:trkseg>'
    + "".join(f'<g:trkpt lat="{47.0 + i * 0.001}" lon="{11.0}"><g:ele>{900 + i}</g:ele></g:trkpt>' for i in range(10))
    + "</g:trkseg></g:trk></g:gpx>",
)

# Crossing the antimeridian eastwards and back.
anti = "".join(trkpt(-17.0 + i * 0.01, 179.95 + i * 0.01 if 179.95 + i * 0.01 <= 180 else 179.95 + i * 0.01 - 360, 10 + i, iso(i * 30)) for i in range(20))
write("synthetic", "antimeridian.gpx", HEAD + f'<gpx version="1.1" creator="fixture" {NS}><trk><trkseg>{anti}</trkseg></trk></gpx>')

# Placeholder 0,0 fixes, a teleport, an elevation spike, a repeated time.
bad = []
for i in range(30):
    lat, lon, ele = 47.7 + i * 0.0002, 12.7 + i * 0.0001, 800 + i
    if i in (0, 1):
        lat, lon = 0.0, 0.0
    if i == 12:
        ele = 4000  # lone 3 km spike inside the plausible range
    if i == 20:
        lat, lon = 35.0, 139.0  # teleport
    bad.append(trkpt(lat, lon, ele, iso(i * 10 if i != 5 else 40)))
write("synthetic", "placeholders_teleport_spike.gpx", HEAD + f'<gpx version="1.1" creator="fixture" {NS}><trk><trkseg>{"".join(bad)}</trkseg></trk></gpx>')

# A loop that returns to the start (out and back along the same line).
loop = []
for i in range(60):
    t = i / 59 * 2 * math.pi
    loop.append(trkpt(47.5 + 0.01 * math.sin(t), 11.5 + 0.015 * (1 - math.cos(t)), 1000 + 50 * math.sin(t * 2), iso(i * 30)))
write("synthetic", "loop.gpx", HEAD + f'<gpx version="1.1" creator="fixture" {NS}><trk><trkseg>{"".join(loop)}</trkseg></trk></gpx>')

# ------------------------------------------------------------------ hostile

write(
    "hostile",
    "billion_laughs.gpx",
    HEAD
    + '<!DOCTYPE lolz [<!ENTITY lol "lol"><!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">'
    '<!ENTITY lol3 "&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;">'
    '<!ENTITY lol4 "&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;">]>'
    f'<gpx {NS}><metadata><name>&lol4;</name></metadata><trk><trkseg><trkpt lat="47.6" lon="12.8"/><trkpt lat="47.7" lon="12.9"/></trkseg></trk></gpx>',
)
write(
    "hostile",
    "external_entity.gpx",
    HEAD
    + '<!DOCTYPE gpx [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>'
    f'<gpx {NS}><metadata><name>&xxe;</name></metadata><trk><trkseg><trkpt lat="47.6" lon="12.8"/><trkpt lat="47.7" lon="12.9"/></trkseg></trk></gpx>',
)
write("hostile", "deep_nesting_5000.gpx", HEAD + f'<gpx {NS}>' + "<w>" * 5000 + "</w>" * 5000 + '<trk><trkseg><trkpt lat="47.6" lon="12.8"/><trkpt lat="47.7" lon="12.9"/></trkseg></trk></gpx>')
write("hostile", "huge_attribute.gpx", HEAD + f'<gpx {NS} creator="{"A" * 200000}"><trk><trkseg><trkpt lat="47.6" lon="12.8"/><trkpt lat="47.7" lon="12.9"/></trkseg></trk></gpx>')
write("hostile", "truncated_mid_tag.gpx", (HEAD + f'<gpx {NS}><trk><trkseg><trkpt lat="47.6" lon="12.8"/><trkpt lat="47.7" lo').encode())
write("hostile", "nul_in_attribute.gpx", HEAD.encode() + f'<gpx {NS}><trk><trkseg><trkpt lat="47.6" lon="1'.encode() + b"\x00" + b'2.8"/><trkpt lat="47.7" lon="12.9"/></trkseg></trk></gpx>')
write("hostile", "utf16_bom.gpx", b"\xff\xfe" + (HEAD + f'<gpx {NS}><trk><trkseg><trkpt lat="47.6" lon="12.8"/></trkseg></trk></gpx>').encode("utf-16-le"))
write("hostile", "not_text.bin", bytes([0xFF, 0xFE, 0x00, 0x00, 0xC0, 0x80, 0xED, 0xA0, 0x80, 0x41]))
nonfinite = ["NaN", "inf", "-Infinity", "1e400", "-1e400", "0x1p+1024"]
write(
    "hostile",
    "non_finite_values.gpx",
    HEAD + f'<gpx {NS}><trk><trkseg>'
    + "".join(f'<trkpt lat="{47.6 + i * 0.001:.4f}" lon="12.8"><ele>{v}</ele></trkpt>' for i, v in enumerate(nonfinite))
    + '<trkpt lat="NaN" lon="12.8"/><trkpt lat="47.6" lon="Infinity"/><trkpt lat="91" lon="12.8"/><trkpt lat="47.9" lon="12.9"><ele>700</ele></trkpt>'
    "</trkseg></trk></gpx>",
)
write("hostile", "attribute_flood.gpx", HEAD + f'<gpx {NS}><trk><trkseg><trkpt lat="47.6" lon="12.8" ' + " ".join(f'a{i}="v"' for i in range(5000)) + "/>" + '<trkpt lat="47.7" lon="12.9"/></trkseg></trk></gpx>')
print("fixtures written to", ROOT)
