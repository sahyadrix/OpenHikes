#![no_main]
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| openhikes_fuzz::gpx_parse(data));
