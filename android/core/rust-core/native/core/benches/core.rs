//! Benchmarks of the batch entry points the FFI exposes.
//!
//! Every input is generated deterministically in memory, so a run needs no
//! files and no network. `cargo bench -p openhikes-core -- --quick` gives a
//! fast read; omit `--quick` for statistics.

use std::collections::{BTreeMap, HashSet};
use std::fmt::Write as _;
use std::hint::black_box;

use criterion::{BatchSize, Criterion, Throughput, criterion_group, criterion_main};
use openhikes_core::elevation;
use openhikes_core::geo::{LatLon, length_meters};
use openhikes_core::gpx::{self, ParseOptions};
use openhikes_core::graph::{GraphEdge, GraphIndex, GraphNode, Network, TrailGraph};
use openhikes_core::matching::{RecordingPoint, match_trace};
use openhikes_core::routing::Router;
use openhikes_core::simplify::{decimated_indices, rdp_indices};
use openhikes_core::spatial::{EdgeGrid, Segment};
use openhikes_core::stats::route_statistics;
use openhikes_core::{RoutePoint, mercator};

/// A wandering, deterministic path (a fixed linear congruential generator).
fn walk(count: usize) -> Vec<RoutePoint> {
    let mut state: u64 = 0x9E37_79B9_7F4A_7C15;
    let mut next = move || {
        state = state.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1_442_695_040_888_963_407);
        #[allow(clippy::cast_precision_loss)]
        let unit = (state >> 11) as f64 / (1u64 << 53) as f64;
        unit
    };
    let (mut lat, mut lon, mut elevation, mut time) = (47.0_f64, 11.0_f64, 1200.0_f64, 1.7e9_f64);
    (0..count)
        .map(|_| {
            lat += (next() - 0.45) * 0.0001;
            lon += (next() - 0.45) * 0.0001;
            elevation += (next() - 0.5) * 3.0;
            time += 1.0 + next() * 4.0;
            RoutePoint { lat, lon, elevation: Some(elevation), timestamp: Some(time), ..RoutePoint::default() }
        })
        .collect()
}

fn gpx_document(route: &[RoutePoint]) -> Vec<u8> {
    let mut text = String::with_capacity(route.len() * 120);
    text.push_str("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"bench\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><name>bench</name><trkseg>\n");
    for point in route {
        let elevation = point.elevation.unwrap_or(0.0);
        let seconds = point.timestamp.unwrap_or(0.0);
        // Whole-second timestamps keep the document valid ISO 8601 without a calendar.
        #[allow(clippy::cast_possible_truncation, clippy::cast_sign_loss)]
        let total = seconds as u64;
        let (day, rest) = (total / 86_400, total % 86_400);
        let _ = writeln!(
            text,
            "<trkpt lat=\"{:.7}\" lon=\"{:.7}\"><ele>{elevation:.1}</ele><time>2023-11-{:02}T{:02}:{:02}:{:02}Z</time></trkpt>",
            point.lat,
            point.lon,
            1 + day % 28,
            rest / 3600,
            rest % 3600 / 60,
            rest % 60,
        );
    }
    text.push_str("</trkseg></trk></gpx>\n");
    text.into_bytes()
}

/// A square lattice of footways, `side` nodes on a side, about 20 m apart.
fn lattice(side: usize) -> TrailGraph {
    const STEP: f64 = 0.0002;
    let node_id = |row: usize, column: usize| i64::try_from(row * side + column).unwrap_or(0);
    let mut nodes = Vec::new();
    let mut edges = Vec::new();
    for row in 0..side {
        for column in 0..side {
            #[allow(clippy::cast_precision_loss)]
            nodes.push(GraphNode { id: node_id(row, column), lat: 47.0 + row as f64 * STEP, lon: 11.0 + column as f64 * STEP });
        }
    }
    let mut way = 0_i64;
    let mut connect = |a: (usize, usize), b: (usize, usize)| {
        way += 1;
        let from = &nodes[a.0 * side + a.1];
        let to = &nodes[b.0 * side + b.1];
        let length = openhikes_core::geo::distance_meters(LatLon::new(from.lat, from.lon), LatLon::new(to.lat, to.lon));
        edges.push(GraphEdge {
            way_id: way,
            from_node: node_id(a.0, a.1),
            to_node: node_id(b.0, b.1),
            length_meters: length,
            highway: Some("footway".into()),
            ..GraphEdge::default()
        });
    };
    for row in 0..side {
        for column in 0..side {
            if column + 1 < side {
                connect((row, column), (row, column + 1));
            }
            if row + 1 < side {
                connect((row, column), (row + 1, column));
            }
        }
    }
    TrailGraph::new(nodes, edges).expect("lattice is valid")
}

fn bench_geometry(c: &mut Criterion) {
    let route = walk(100_000);
    let coordinates: Vec<LatLon> = route.iter().map(RoutePoint::coordinate).collect();

    let mut group = c.benchmark_group("geometry");
    group.throughput(Throughput::Elements(coordinates.len() as u64));
    group.bench_function("haversine_path_length_100k", |b| b.iter(|| length_meters(black_box(&coordinates))));
    group.bench_function("route_statistics_100k", |b| b.iter(|| route_statistics(black_box(&route))));
    group.bench_function("rdp_100k_tolerance_5m", |b| b.iter(|| rdp_indices(black_box(&coordinates), 5.0)));
    group.bench_function("decimate_100k_to_1000", |b| b.iter(|| decimated_indices(black_box(coordinates.len()), 1000)));
    let flat: Vec<f64> = coordinates.iter().flat_map(|p| [p.lat, p.lon]).collect();
    group.bench_function("mercator_project_batch_100k", |b| b.iter(|| mercator::project_batch(black_box(&flat))));
    group.finish();
}

fn bench_elevation(c: &mut Criterion) {
    let route = walk(100_000);
    let mut group = c.benchmark_group("elevation");
    group.throughput(Throughput::Elements(route.len() as u64));
    group.bench_function("summarize_100k", |b| b.iter(|| elevation::summarize(black_box(&route))));
    group.bench_function("despiked_100k", |b| b.iter(|| elevation::despiked(black_box(&route))));
    group.finish();
}

fn bench_gpx(c: &mut Criterion) {
    let document = gpx_document(&walk(100_000));
    let options = ParseOptions::new(1.7e9);
    let mut group = c.benchmark_group("gpx");
    group.throughput(Throughput::Bytes(document.len() as u64));
    group.sample_size(20);
    group.bench_function("parse_100k_points", |b| {
        b.iter(|| gpx::parse(black_box(&document), &options).map(|contents| contents.tracks.len()))
    });
    group.finish();
}

fn bench_spatial_and_matching(c: &mut Criterion) {
    let graph = lattice(60);
    let index = GraphIndex::new(&graph, Network::Trails);

    // A trace along one lattice row, a fix about every 10 m, a few metres off.
    let trace: Vec<RecordingPoint> = (0..1000_u32)
        .map(|i| RecordingPoint {
            lat: 47.0006 + 0.000_002 * f64::from(i % 3),
            lon: 11.0 + 0.000_01 * f64::from(i % 1100),
            timestamp: 1.7e9 + f64::from(i) * 8.0,
            horizontal_accuracy: 6.0,
            elevation: None,
            course: None,
            speed: None,
            flags: 0,
        })
        .collect();

    let segments: Vec<Segment> = (0..20_000_u32)
        .map(|i| {
            let (row, column) = (f64::from(i / 150), f64::from(i % 150));
            let start = LatLon::new(47.0 + row * 0.0001, 11.0 + column * 0.0001);
            Segment { start, end: LatLon::new(start.lat + 0.00005, start.lon + 0.00005) }
        })
        .collect();

    let mut group = c.benchmark_group("spatial");
    group.bench_function("edge_grid_build_20k", |b| b.iter(|| EdgeGrid::new(black_box(&segments))));
    let grid = EdgeGrid::new(&segments);
    group.bench_function("edge_grid_query_1000", |b| {
        b.iter(|| {
            let mut hits = 0_usize;
            for i in 0..1000_u32 {
                let probe = LatLon::new(47.0 + f64::from(i % 130) * 0.0001, 11.0 + f64::from(i % 140) * 0.0001);
                grid.for_each_near(black_box(probe), 30.0, |_| hits += 1);
            }
            hits
        })
    });
    group.bench_function("graph_index_build_lattice_60", |b| {
        b.iter_batched(|| (), |()| GraphIndex::new(black_box(&graph), Network::Trails), BatchSize::SmallInput)
    });
    group.bench_function("graph_candidates", |b| b.iter(|| index.candidates(black_box(LatLon::new(47.003, 11.003)), 15.0)));
    group.finish();

    // Corner to corner of the 60 x 60 lattice (3 600 nodes, 7 080 edges). A fresh router per
    // iteration, so the answer is computed rather than read from the router's cache.
    let mut group = c.benchmark_group("routing");
    let (start, end) = (0_i64, 60 * 60 - 1);
    let none = HashSet::new();
    group.bench_function("shortest_path_corner_to_corner_lattice_60", |b| {
        b.iter(|| Router::new(black_box(&index)).shortest_path(start, end, 1.0e9, &none, &HashSet::new()).map(|path| path.distance))
    });
    group.bench_function("path_options_3_lattice_60", |b| {
        b.iter(|| Router::new(black_box(&index)).path_options(start, 30 * 60 + 30, 1.0e9, 3).len())
    });
    group.finish();

    let mut group = c.benchmark_group("matching");
    group.sample_size(20);
    group.throughput(Throughput::Elements(trace.len() as u64));
    group.bench_function("match_trace_1000_fixes_lattice_60", |b| {
        b.iter(|| match_trace(black_box(&index), black_box(&trace), &BTreeMap::new()).map(|result| result.legs.len()))
    });
    group.finish();
}

criterion_group!(benches, bench_geometry, bench_elevation, bench_gpx, bench_spatial_and_matching);
criterion_main!(benches);
