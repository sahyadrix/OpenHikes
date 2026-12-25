//! GPX 1.1 writer: a port of Swift `GPXExport.xml(for:)`, byte for byte where
//! Rust's formatting and ICU agree (see `docs/NUMERICAL_DIFFERENCES.md`).
//!
//! Element order is the order GPX 1.1's schema demands; a point with neither a
//! finite elevation nor a timestamp is written self-closing.

use super::time::format_iso8601;
use super::{ExportTrack, OsmElement, PHOTOGRAPH_SYMBOL, PLACE_FALLBACK_NAME};
use crate::error::InputError;
use crate::route::RoutePoint;
use crate::trail_runs::TrailRuns;
use core::fmt::Write as _;

const CREATOR: &str = "OpenHikes";
const NAMESPACE: &str = "http://www.topografix.com/GPX/1/1";
const SCHEMA_NAMESPACE: &str = "http://www.w3.org/2001/XMLSchema-instance";
const SCHEMA_LOCATION: &str = "http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd";

const BYTES_PER_POINT: usize = 96;

/// Escapes text for element content or an attribute value; drops the control
/// characters XML 1.0 cannot carry and U+FFFE / U+FFFF.
#[must_use]
pub fn escaped(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&apos;"),
            c if (c as u32) < 0x20 => {
                if matches!(c as u32, 0x9 | 0xA | 0xD) {
                    out.push(c);
                }
            }
            '\u{FFFE}' | '\u{FFFF}' => {}
            c => out.push(c),
        }
    }
    out
}

/// A longitude as GPX 1.1 spells it: in `[-180, 180)`, seven decimals.
#[must_use]
pub fn formatted_longitude(degrees: f64) -> String {
    let in_range = if degrees >= 180.0 {
        degrees - 360.0
    } else if degrees < -180.0 {
        degrees + 360.0
    } else {
        degrees
    };
    let written = format!("{in_range:.7}");
    if written == "180.0000000" { "-180.0000000".to_owned() } else { written }
}

fn finite(value: f64, field: &'static str) -> Result<f64, InputError> {
    if value.is_finite() { Ok(value) } else { Err(InputError::InvalidParameter { field }) }
}

fn time_text(seconds: f64, field: &'static str) -> Result<String, InputError> {
    format_iso8601(seconds).ok_or(InputError::InvalidParameter { field })
}

/// Serializes `track` as a GPX 1.1 document.
///
/// # Errors
/// [`InputError::InvalidParameter`] if a latitude, longitude or timestamp is
/// NaN or infinite, or a timestamp is outside years 0000-9999. (Swift would
/// write `nan` and produce a file no strict reader accepts.) Also if a place's
/// OSM element is not a `node`, `way` or `relation` with a positive id: no
/// provenance is better than a made-up one.
pub fn write(track: &ExportTrack, photograph_name: &str) -> Result<String, InputError> {
    let mut xml =
        String::with_capacity(512 + track.route.len() * BYTES_PER_POINT + track.photographs.len() * 160 + track.places.len() * 220);
    xml.push_str("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    let _ = write!(xml, "<gpx version=\"1.1\" creator=\"{}\"", escaped(CREATOR));
    let _ = write!(xml, " xmlns=\"{NAMESPACE}\"");
    let _ = write!(xml, " xmlns:xsi=\"{SCHEMA_NAMESPACE}\"");
    let _ = writeln!(xml, " xsi:schemaLocation=\"{SCHEMA_LOCATION}\">");

    append_metadata(track, &mut xml)?;
    append_photographs(track, photograph_name, &mut xml)?;
    append_places(track, &mut xml)?;
    append_track(track, &mut xml)?;
    xml.push_str("</gpx>\n");
    Ok(xml)
}

fn append_metadata(track: &ExportTrack, xml: &mut String) -> Result<(), InputError> {
    xml.push_str("  <metadata>\n");
    let _ = writeln!(xml, "    <name>{}</name>", escaped(&track.name));
    if let Some(d) = &track.description {
        let _ = writeln!(xml, "    <desc>{}</desc>", escaped(d));
    }
    if let Some(a) = &track.author {
        xml.push_str("    <author>\n");
        let _ = writeln!(xml, "      <name>{}</name>", escaped(a));
        xml.push_str("    </author>\n");
    }
    let _ = writeln!(xml, "    <time>{}</time>", time_text(track.date, "date")?);
    if let Some(k) = &track.keywords {
        let _ = writeln!(xml, "    <keywords>{}</keywords>", escaped(k));
    }
    xml.push_str("  </metadata>\n");
    Ok(())
}

fn append_photographs(track: &ExportTrack, name: &str, xml: &mut String) -> Result<(), InputError> {
    for p in &track.photographs {
        let lat = finite(p.lat, "latitude")?;
        let lon = finite(p.lon, "longitude")?;
        let _ = writeln!(xml, "  <wpt lat=\"{lat:.7}\" lon=\"{}\">", formatted_longitude(lon));
        let _ = writeln!(xml, "    <time>{}</time>", time_text(p.captured_at, "captured_at")?);
        let _ = writeln!(xml, "    <name>{}</name>", escaped(name));
        let _ = writeln!(xml, "    <sym>{}</sym>", escaped(PHOTOGRAPH_SYMBOL));
        xml.push_str("  </wpt>\n");
    }
    Ok(())
}

/// The place-page URL of an OSM element (`TrailPlaceOSM.url`), or an error when the element is not one
/// the parser would read back: a type other than `node`/`way`/`relation`, or an id that is not positive.
fn osm_href(element: &OsmElement) -> Result<String, InputError> {
    if !matches!(element.element_type.as_str(), "node" | "way" | "relation") || element.element_id <= 0 {
        return Err(InputError::InvalidParameter { field: "osm_element" });
    }
    Ok(format!("https://www.openstreetmap.org/{}/{}", element.element_type, element.element_id))
}

fn append_places(track: &ExportTrack, xml: &mut String) -> Result<(), InputError> {
    for place in &track.places {
        let lat = finite(place.lat, "latitude")?;
        let lon = finite(place.lon, "longitude")?;
        let href = place.osm.as_ref().map(osm_href).transpose()?;
        let _ = writeln!(xml, "  <wpt lat=\"{lat:.7}\" lon=\"{}\">", formatted_longitude(lon));
        let display = if !place.name.is_empty() {
            place.name.as_str()
        } else if let Some(symbol) = place.symbol {
            symbol.raw_value()
        } else {
            PLACE_FALLBACK_NAME
        };
        let _ = writeln!(xml, "    <name>{}</name>", escaped(display));
        if !place.note.is_empty() {
            let _ = writeln!(xml, "    <desc>{}</desc>", escaped(&place.note));
        }
        if let Some(href) = href {
            let _ = writeln!(xml, "    <link href=\"{}\"/>", escaped(&href));
        }
        if let Some(symbol) = place.symbol {
            let _ = writeln!(xml, "    <sym>{}</sym>", escaped(symbol.raw_value()));
        }
        xml.push_str("  </wpt>\n");
    }
    Ok(())
}

fn append_track(track: &ExportTrack, xml: &mut String) -> Result<(), InputError> {
    xml.push_str("  <trk>\n");
    let _ = writeln!(xml, "    <name>{}</name>", escaped(&track.name));
    if let Some(d) = &track.description {
        let _ = writeln!(xml, "    <desc>{}</desc>", escaped(d));
    }
    xml.push_str("    <trkseg>\n");
    // One segment per piece of the route cut at its pauses, a lone fix
    // between two pauses included: GPX's own way of saying "stopped".
    for piece in TrailRuns::of_route(&track.route).pieces {
        if piece.start > 0 {
            xml.push_str("    </trkseg>\n    <trkseg>\n");
        }
        for point in &track.route[piece] {
            append_point(point, xml)?;
        }
    }
    xml.push_str("    </trkseg>\n  </trk>\n");
    Ok(())
}

fn append_point(point: &RoutePoint, xml: &mut String) -> Result<(), InputError> {
    let lat = finite(point.lat, "latitude")?;
    let lon = finite(point.lon, "longitude")?;
    let attributes = format!("lat=\"{lat:.7}\" lon=\"{}\"", formatted_longitude(lon));
    let elevation = point.elevation.filter(|e| e.is_finite());
    if elevation.is_none() && point.timestamp.is_none() {
        let _ = writeln!(xml, "      <trkpt {attributes}/>");
        return Ok(());
    }
    let _ = writeln!(xml, "      <trkpt {attributes}>");
    if let Some(e) = elevation {
        let _ = writeln!(xml, "        <ele>{e:.2}</ele>");
    }
    if let Some(t) = point.timestamp {
        let _ = writeln!(xml, "        <time>{}</time>", time_text(t, "timestamp")?);
    }
    xml.push_str("      </trkpt>\n");
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn escapes_markup_and_drops_controls() {
        assert_eq!(escaped("a&b<c>\"d'"), "a&amp;b&lt;c&gt;&quot;d&apos;");
        assert_eq!(escaped("x\u{0}\u{1}y\tz\n\u{FFFE}"), "xy\tz\n");
    }

    #[test]
    fn antimeridian_is_only_ever_written_west() {
        assert_eq!(formatted_longitude(180.0), "-180.0000000");
        assert_eq!(formatted_longitude(-180.0), "-180.0000000");
        assert_eq!(formatted_longitude(179.999_999_96), "-180.0000000");
        assert_eq!(formatted_longitude(190.0), "-170.0000000");
        assert_eq!(formatted_longitude(-190.5), "169.5000000");
        assert_eq!(formatted_longitude(11.5), "11.5000000");
    }
}
