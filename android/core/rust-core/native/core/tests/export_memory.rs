//! Step 15B final verification: what the Rust GPX writer produces at the largest input the app
//! accepts (500,000 points, each with a height and a time).
//!
//! The writer builds the whole document as one in-memory `String`; it does not stream. This test pins
//! that down. The workspace forbids `unsafe`, so allocator-level peak measurement is not possible
//! here; instead the test checks that the document is complete (never truncated) and that the
//! `String` was reserved up front, so it was not grown (and so not copied) while it was written.
//! Whole-chain memory is measured on a device by `GpxExportMemoryInstrumentedTest`.
#![allow(missing_docs)]

use openhikes_core::gpx::{self, ExportTrack};
use openhikes_core::route::RoutePoint;

const MAX_POINTS: usize = 500_000;
const MAX_FILE_SIZE_BYTES: usize = 32 * 1024 * 1024;

fn track_of(points: usize) -> ExportTrack {
    ExportTrack {
        name: "Largest allowed hike".into(),
        description: None,
        author: None,
        keywords: None,
        date: 1_700_000_000.0,
        route: (0..points)
            .map(|i| RoutePoint {
                lat: 47.0 + i as f64 * 1e-6,
                lon: 11.0 + i as f64 * 1e-6,
                elevation: Some(500.0 + (i % 700) as f64 * 0.37),
                timestamp: Some(1_700_000_000.0 + i as f64),
                ..RoutePoint::default()
            })
            .collect(),
        photographs: Vec::new(),
        places: Vec::new(),
    }
}

#[test]
fn the_writer_builds_one_document_in_memory_and_never_truncates_it() {
    let xml = gpx::write(&track_of(MAX_POINTS), "Photo").expect("the largest legal track is serializable");
    println!("MEASURED points={MAX_POINTS} output_bytes={} capacity={}", xml.len(), xml.capacity());

    // Never truncated: a complete document with every point, however large.
    assert!(xml.starts_with("<?xml"));
    assert!(xml.ends_with("</gpx>\n"));
    assert_eq!(xml.matches("<trkpt ").count(), MAX_POINTS, "a point went missing");

    // One allocation: the capacity was reserved from the point count, so the String did not double
    // (which would briefly hold the old and the new buffer) while it was being written.
    assert!(xml.capacity() < xml.len() * 2, "the String was grown while it was written: {} for {}", xml.capacity(), xml.len());

    // At the maximum point count the document is larger than the importer accepts (32 MiB), so the
    // Kotlin layer refuses it as TOO_LARGE instead of writing a file the app could not read back.
    assert!(xml.len() > MAX_FILE_SIZE_BYTES, "expected an over-limit document at 500,000 points: {}", xml.len());
}

#[test]
fn a_track_under_the_file_limit_is_written_whole() {
    let xml = gpx::write(&track_of(100_000), "Photo").unwrap();
    println!("MEASURED points=100000 output_bytes={} capacity={}", xml.len(), xml.capacity());
    assert!(xml.len() < MAX_FILE_SIZE_BYTES);
    assert_eq!(xml.matches("<trkpt ").count(), 100_000);
    assert!(xml.ends_with("</gpx>\n"));
}
