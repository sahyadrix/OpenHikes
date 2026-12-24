#![no_main]
use libfuzzer_sys::fuzz_target;

fuzz_target!(|input: openhikes_fuzz::NumericInput| openhikes_fuzz::numeric_surface(&input));
