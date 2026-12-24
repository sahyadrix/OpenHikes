//! Stable, cross-platform replay of the fuzz targets.
//!
//! libFuzzer finds new inputs; this keeps the ones already known honest. It feeds every
//! seed in `corpus/` (and every `crashes/` or `artifacts/` file a fuzzing session left
//! behind, once committed there) through the target bodies, then a large seeded stream
//! of pseudo-random and mutated inputs, so a regression is caught by `cargo test` on a
//! machine that cannot run libFuzzer.
//!
//!     cargo test --no-default-features --release
#![allow(missing_docs)]

use arbitrary::{Arbitrary, Unstructured};
use std::path::Path;

/// SplitMix64: fixed, so the "random" stream is the same on every machine.
struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }
    fn bytes(&mut self, len: usize) -> Vec<u8> {
        (0..len).map(|_| self.next() as u8).collect()
    }
}

fn corpus_files(dir: &str) -> Vec<Vec<u8>> {
    let root = Path::new(env!("CARGO_MANIFEST_DIR")).join(dir);
    let Ok(entries) = std::fs::read_dir(root) else { return Vec::new() };
    let mut paths: Vec<_> = entries.filter_map(|e| e.ok().map(|e| e.path())).filter(|p| p.is_file()).collect();
    paths.sort();
    paths.into_iter().filter_map(|p| std::fs::read(p).ok()).collect()
}

#[test]
fn gpx_seed_corpus_holds_the_contract() {
    let seeds = corpus_files("corpus/gpx_parse");
    assert!(seeds.len() >= 25, "the seed corpus is missing ({} files)", seeds.len());
    for seed in &seeds {
        openhikes_fuzz::gpx_parse(seed);
    }
}

#[test]
fn gpx_mutated_corpus_holds_the_contract() {
    // The libFuzzer loop in miniature: take a valid seed, flip, insert and delete bytes.
    let mut rng = Rng(0x00C0_FFEE);
    let seeds: Vec<_> = corpus_files("corpus/gpx_parse").into_iter().filter(|s| s.len() < 60_000).collect();
    for round in 0..4_000 {
        let mut data = seeds[round % seeds.len()].clone();
        for _ in 0..(1 + rng.next() % 6) {
            if data.is_empty() {
                break;
            }
            let at = (rng.next() as usize) % data.len();
            match rng.next() % 4 {
                0 => data[at] = rng.next() as u8,
                1 => data.insert(at, rng.next() as u8),
                2 => {
                    data.remove(at);
                }
                _ => data.truncate(at),
            }
        }
        openhikes_fuzz::gpx_parse(&data);
    }
}

#[test]
fn gpx_random_bytes_hold_the_contract() {
    let mut rng = Rng(7);
    for _ in 0..3_000 {
        let len = (rng.next() % 600) as usize;
        openhikes_fuzz::gpx_parse(&rng.bytes(len));
    }
}

#[test]
fn matching_survives_structured_hostile_input() {
    let mut rng = Rng(11);
    let mut ran = 0;
    for _ in 0..3_000 {
        let len = 64 + (rng.next() % 1500) as usize;
        let bytes = rng.bytes(len);
        if let Ok(input) = openhikes_fuzz::MatchInput::arbitrary(&mut Unstructured::new(&bytes)) {
            openhikes_fuzz::match_trace_input(&input);
            ran += 1;
        }
    }
    assert!(ran > 1_000, "only {ran} inputs were structured enough to run");
}

#[test]
fn the_numeric_surface_survives_structured_hostile_input() {
    let mut rng = Rng(13);
    let mut ran = 0;
    for _ in 0..3_000 {
        let len = 64 + (rng.next() % 2500) as usize;
        let bytes = rng.bytes(len);
        if let Ok(input) = openhikes_fuzz::NumericInput::arbitrary(&mut Unstructured::new(&bytes)) {
            openhikes_fuzz::numeric_surface(&input);
            ran += 1;
        }
    }
    assert!(ran > 1_000, "only {ran} inputs were structured enough to run");
}
