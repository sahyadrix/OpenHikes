#!/usr/bin/env python3
"""Independent second implementation of the headline numbers, for cross-checking.

This is NOT the Swift implementation and is not a substitute for it. It was
written from the Swift source (RouteGeometry.distanceMeters, GPXImport) in a
different language with a different XML parser and a different libm, so that a
porting slip in the Rust core cannot hide behind the same slip in the test.

It covers only what is simple enough to re-derive honestly: point count,
haversine length, lowest and highest height, first timestamp, and clock
duration of single-segment tracks. Everything else (statistics, RDP, matching)
is compared against real Swift output in golden/swift.json once
parity/swift/ParityDumpTests.swift has been run on a Mac.

    python parity/reference.py parity/golden/python-reference.json
"""

import json
import math
import pathlib
import sys
import xml.etree.ElementTree as ET
from datetime import datetime, timezone

ROOT = pathlib.Path(__file__).resolve().parent.parent
EARTH_RADIUS = 6_371_008.8  # RouteGeometry.earthRadiusMeters


def local(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def haversine(a, b):
    lat1, lat2 = a[0] * math.pi / 180.0, b[0] * math.pi / 180.0
    dlat = (b[0] - a[0]) * math.pi / 180.0
    dlon = math.fmod(b[1] - a[1], 360.0)
    if dlon > 180.0:
        dlon -= 360.0
    if dlon < -180.0:
        dlon += 360.0
    dlon *= math.pi / 180.0
    h = math.sin(dlat / 2) ** 2 + math.cos(lat1) * math.cos(lat2) * math.sin(dlon / 2) ** 2
    h = min(max(h, 0.0), 1.0)
    return 2.0 * EARTH_RADIUS * math.atan2(math.sqrt(h), math.sqrt(1.0 - h))


def parse_time(text):
    text = text.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    return datetime.fromisoformat(text).astimezone(timezone.utc).timestamp()


def tracks(path):
    root = ET.parse(path).getroot()
    for trk in (e for e in root.iter() if local(e.tag) == "trk"):
        name = next((c.text for c in trk if local(c.tag) == "name"), None)
        segments = []
        for seg in (e for e in trk if local(e.tag) == "trkseg"):
            pts = []
            for pt in (e for e in seg if local(e.tag) == "trkpt"):
                ele = next((c.text for c in pt if local(c.tag) == "ele"), None)
                time = next((c.text for c in pt if local(c.tag) == "time"), None)
                pts.append((float(pt.get("lat")), float(pt.get("lon")), None if ele is None else float(ele), None if time is None else parse_time(time)))
            segments.append(pts)
        yield name, segments


def summarize(path):
    out = []
    for name, segments in tracks(path):
        pts = [p for s in segments for p in s]
        entry = {"name": name, "points": len(pts), "segments": len(segments)}
        if len(segments) == 1 and len(pts) > 1:
            entry["distance_meters"] = sum(haversine(a, b) for a, b in zip(pts, pts[1:]))
        heights = [p[2] for p in pts if p[2] is not None]
        if heights:
            entry["low"], entry["high"] = min(heights), max(heights)
        times = [p[3] for p in pts if p[3] is not None]
        if times:
            entry["start"] = times[0]
            if len(segments) == 1:
                entry["duration"] = times[-1] - times[0]
        out.append(entry)
    return out


def main():
    fixtures = {}
    # placeholders_...: drops points on purpose (the Rust test pins that); route_only: <rte>, not <trk>.
    skip = {"placeholders_teleport_spike.gpx", "route_only.gpx"}
    for folder in ("real", "synthetic"):
        for path in sorted((ROOT / "fixtures" / folder).glob("*.gpx")):
            if path.name in skip:
                continue
            fixtures[f"{folder}/{path.name}"] = {"tracks": summarize(path)}
    document = {"producer": "python-reference", "fixtures": fixtures}
    out = open(sys.argv[1], "w", encoding="utf-8", newline="\n") if len(sys.argv) > 1 else sys.stdout
    json.dump(document, out, indent=1, sort_keys=True)
    out.write("\n")


if __name__ == "__main__":
    main()
