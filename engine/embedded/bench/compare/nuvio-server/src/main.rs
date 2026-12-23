//! nuvio-engine as a process: the app's configuration, commands on stdin, JSON lines on stdout.
//! The engine serves the stream itself on 127.0.0.1.
#[allow(non_upper_case_globals, non_camel_case_types, non_snake_case, dead_code)]
mod ffi {
    include!(concat!(env!("OUT_DIR"), "/nuvio.rs"));
}

use ffi::*;
use serde_json::json;
use std::{
    ffi::{CStr, CString},
    io::BufRead,
    os::raw::c_char,
    sync::mpsc,
    time::Duration,
};

fn text(raw: &[c_char]) -> String {
    unsafe { CStr::from_ptr(raw.as_ptr()) }.to_string_lossy().into_owned()
}

fn check(status: nuvio_engine_status, what: &str) {
    if status != NUVIO_ENGINE_STATUS_OK {
        println!("{}", json!({"event": "error", "what": what, "status": status}));
    }
}

unsafe fn sized<T>(init: unsafe extern "C" fn(*mut T, u32)) -> T {
    let mut value: T = std::mem::zeroed();
    init(&mut value, std::mem::size_of::<T>() as u32);
    value
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let data = CString::new(args[1].clone()).unwrap();
    let memory_mib: u64 = args.get(2).and_then(|v| v.parse().ok()).unwrap_or(256);
    let (tx, commands) = mpsc::channel::<String>();
    std::thread::spawn(move || {
        for line in std::io::stdin().lock().lines().map_while(Result::ok) {
            if tx.send(line).is_err() {
                break;
            }
        }
    });
    unsafe {
        // Same values as EmbeddedEngineConfig.kt; port mapping off for the bench.
        let mut config: nuvio_engine_config = sized(nuvio_engine_config_init_sized);
        config.data_directory = data.as_ptr();
        config.cache_directory = data.as_ptr();
        config.memory_cache_capacity_bytes = 64 << 20;
        config.disk_cache_capacity_bytes = 0;
        config.listen_port = 5700;
        config.upload_mode = NUVIO_ENGINE_UPLOAD_UNLIMITED;
        config.stream_inactivity_timeout_milliseconds = 0;
        config.torrent_profile = NUVIO_ENGINE_TORRENT_PROFILE_BALANCED;
        config.storage_mode = NUVIO_ENGINE_STORAGE_MEMORY;
        config.memory_storage_capacity_bytes = memory_mib << 20;
        config.enable_port_mapping = 0;
        let mut engine: *mut nuvio_engine = std::ptr::null_mut();
        check(nuvio_engine_create(&config, &mut engine), "create");
        println!("{}", json!({"event": "ready",
            "version": CStr::from_ptr(nuvio_engine_version_string()).to_string_lossy(),
            "backend": CStr::from_ptr(nuvio_engine_protocol_backend_version()).to_string_lossy()}));
        let mut torrent = String::new();
        let mut closing = false;
        let mut request = 0u64;
        loop {
            let mut event: nuvio_engine_event = sized(nuvio_engine_event_init_sized);
            while nuvio_engine_poll_event(engine, &mut event) == NUVIO_ENGINE_STATUS_OK {
                match event.type_ {
                    NUVIO_ENGINE_EVENT_TORRENT_ADDED => torrent = text(&event.torrent_id),
                    NUVIO_ENGINE_EVENT_TORRENT_METADATA_READY => {
                        torrent = text(&event.torrent_id);
                        let id = CString::new(torrent.clone()).unwrap();
                        let mut count = 0usize;
                        check(nuvio_engine_get_file_count(engine, id.as_ptr(), &mut count), "count");
                        let files: Vec<_> = (0..count)
                            .map(|index| {
                                let mut file: nuvio_engine_file = sized(nuvio_engine_file_init_sized);
                                check(nuvio_engine_get_file(engine, id.as_ptr(), index, &mut file), "file");
                                json!({"index": file.index, "size": file.size, "path": text(&file.path)})
                            })
                            .collect();
                        println!("{}", json!({"event": "metadata", "files": files}));
                    }
                    NUVIO_ENGINE_EVENT_STREAM_PREPARED => println!(
                        "{}",
                        json!({"event": "stream", "url": text(&event.stream_url), "stream": text(&event.stream_id)})
                    ),
                    NUVIO_ENGINE_EVENT_TORRENT_ERROR => {
                        println!("{}", json!({"event": "error", "what": text(&event.message)}))
                    }
                    NUVIO_ENGINE_EVENT_TORRENT_REMOVED if closing => {
                        nuvio_engine_destroy(engine);
                        println!("{}", json!({"event": "closed"}));
                        return;
                    }
                    _ => {}
                }
                event = sized(nuvio_engine_event_init_sized);
            }
            let line = match commands.recv_timeout(Duration::from_millis(5)) {
                Ok(line) => line,
                Err(mpsc::RecvTimeoutError::Timeout) => continue,
                Err(mpsc::RecvTimeoutError::Disconnected) => return,
            };
            let (command, argument) = line.split_once(' ').unwrap_or((line.as_str(), ""));
            match command {
                "torrent" | "magnet" => {
                    let bytes = if command == "torrent" {
                        std::fs::read(argument).expect("torrent file")
                    } else {
                        Vec::new()
                    };
                    let magnet = CString::new(argument).unwrap();
                    let mut add: nuvio_engine_torrent_request = sized(nuvio_engine_torrent_request_init_sized);
                    if command == "torrent" {
                        add.source_type = NUVIO_ENGINE_TORRENT_SOURCE_DATA;
                        add.torrent_data = bytes.as_ptr();
                        add.torrent_data_size = bytes.len();
                    } else {
                        add.source_type = NUVIO_ENGINE_TORRENT_SOURCE_MAGNET;
                        add.magnet_uri = magnet.as_ptr();
                        // A magnet's id is known before metadata: needed to remove it early.
                        if let Some(rest) = argument.split("urn:btih:").nth(1) {
                            torrent = rest.chars().take_while(|c| c.is_ascii_hexdigit()).collect();
                        }
                    }
                    check(nuvio_engine_add_torrent(engine, &add, &mut request), "add");
                }
                "stream" => {
                    let id = CString::new(torrent.clone()).unwrap();
                    let mut prepare: nuvio_engine_stream_request = sized(nuvio_engine_stream_request_init_sized);
                    prepare.torrent_id = id.as_ptr();
                    prepare.file_index = argument.parse().unwrap();
                    check(nuvio_engine_prepare_stream(engine, &prepare, &mut request), "prepare");
                }
                "stop" => {
                    let id = CString::new(argument).unwrap();
                    check(nuvio_engine_stop_stream(engine, id.as_ptr(), &mut request), "stop");
                }
                "stats" => {
                    let id = CString::new(torrent.clone()).unwrap();
                    let mut stats: nuvio_engine_torrent_stats = sized(nuvio_engine_torrent_stats_init_sized);
                    let status = nuvio_engine_get_torrent_stats(engine, id.as_ptr(), &mut stats);
                    let ok = status == NUVIO_ENGINE_STATUS_OK;
                    let mut total: nuvio_engine_stats = sized(nuvio_engine_stats_init_sized);
                    check(nuvio_engine_get_stats(engine, &mut total), "stats");
                    println!("{}", json!({"event": "stats",
                        "peers": if ok { stats.connected_peers } else { 0 },
                        "seeds": if ok { stats.connected_seeds } else { 0 },
                        "down_bps": if ok { stats.download_rate_bytes_per_second } else { 0 },
                        "downloaded": if ok { stats.total_payload_download_bytes } else { 0 },
                        "finished_events": total.torrent_finished_events}));
                }
                "close" => {
                    closing = true;
                    let id = CString::new(torrent.clone()).unwrap();
                    if torrent.is_empty()
                        || nuvio_engine_remove_torrent(engine, id.as_ptr(), &mut request) != NUVIO_ENGINE_STATUS_OK
                    {
                        nuvio_engine_destroy(engine);
                        println!("{}", json!({"event": "closed"}));
                        return;
                    }
                }
                _ => println!("{}", json!({"event": "error", "what": "unknown command"})),
            }
        }
    }
}
