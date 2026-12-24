#![no_main]
use libfuzzer_sys::fuzz_target;

fuzz_target!(|input: openhikes_fuzz::MatchInput| openhikes_fuzz::match_trace_input(&input));
