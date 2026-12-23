//! Upstream librqbit as a process: commands on stdin, JSON lines on stdout, the library's own
//! HTTP API for the stream. Usage: bench-rqbit DIR ram|disk [default|REQUESTS]
//! Without `default` no file is selected, so only open streams are downloaded, and REQUESTS (500)
//! are allowed per peer. With `default` the library's own values apply: all files, 128 requests.
use librqbit::{
    AddTorrent, AddTorrentOptions, Api, ListenerMode, ListenerOptions, ManagedTorrent, PeerConnectionOptions,
    Session, SessionOptions,
    api::TorrentIdOrHash,
    http_api::HttpApi,
    storage::{StorageFactoryExt, examples::inmemory::InMemoryExampleStorageFactory},
};
use serde_json::json;
use std::{sync::Arc, time::Duration};
use tokio::io::{AsyncBufReadExt, BufReader};

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().collect();
    let ram = args[2] == "ram";
    let default = args.get(3).is_some_and(|v| v == "default");
    let window = args.get(3).and_then(|v| v.parse().ok()).unwrap_or(500);
    let session = Session::new_with_opts(
        args[1].clone().into(),
        SessionOptions {
            dht: None,
            persistence: None,
            disable_local_service_discovery: true,
            ipv4_only: true,
            listen: Some(ListenerOptions {
                mode: ListenerMode::TcpOnly,
                listen_addr: "0.0.0.0:5701".parse()?,
                enable_upnp_port_forwarding: false,
                ipv4_only: true,
                ..Default::default()
            }),
            default_storage_factory: ram.then(|| InMemoryExampleStorageFactory::default().boxed()),
            peer_limit: Some(120),
            ..Default::default()
        },
    )
    .await?;
    let port = 3030;
    let listener =
        librqbit_dualstack_sockets::TcpListener::bind_tcp(([127, 0, 0, 1], port).into(), Default::default())?;
    let http = HttpApi::new(Api::new(session.clone(), None, None), None);
    tokio::spawn(http.make_http_api_and_run(listener, None));
    println!("{}", json!({"event": "ready", "version": "9.1.0"}));

    let mut lines = BufReader::new(tokio::io::stdin()).lines();
    let mut handle: Option<Arc<ManagedTorrent>> = None;
    let mut adding: Option<tokio::task::JoinHandle<Option<Arc<ManagedTorrent>>>> = None;
    loop {
        if adding.as_ref().is_some_and(|task| task.is_finished()) {
            handle = adding.take().unwrap().await?;
            if let Some(torrent) = &handle {
                torrent.wait_until_initialized().await?;
                let files = torrent.with_metadata(|m| {
                    m.file_infos
                        .iter()
                        .enumerate()
                        .map(|(index, f)| {
                            json!({"index": index, "size": f.len, "path": f.relative_filename.to_string_lossy()})
                        })
                        .collect::<Vec<_>>()
                })?;
                println!("{}", json!({"event": "metadata", "files": files}));
            }
        }
        let line = match tokio::time::timeout(Duration::from_millis(5), lines.next_line()).await {
            Err(_) => continue,
            Ok(line) => match line? {
                Some(line) => line,
                None => break,
            },
        };
        let (command, argument) = line.split_once(' ').unwrap_or((line.as_str(), ""));
        match command {
            "torrent" | "magnet" => {
                let add = if command == "torrent" {
                    AddTorrent::from_bytes(std::fs::read(argument)?)
                } else {
                    AddTorrent::from_url(argument.to_string())
                };
                let session = session.clone();
                let options = AddTorrentOptions {
                    overwrite: true,
                    only_files: (!default).then(Vec::new),
                    peer_opts: (!default)
                        .then(|| PeerConnectionOptions { max_request_window: Some(window), ..Default::default() }),
                    ..Default::default()
                };
                adding = Some(tokio::spawn(async move {
                    match session.add_torrent(add, Some(options)).await {
                        Ok(response) => response.into_handle(),
                        Err(error) => {
                            println!("{}", json!({"event": "error", "what": format!("{error:#}")}));
                            None
                        }
                    }
                }));
            }
            "stream" => {
                let id = handle.as_ref().expect("metadata").id();
                println!(
                    "{}",
                    json!({"event": "stream", "stream": "", "url": format!("http://127.0.0.1:{port}/torrents/{id}/stream/{argument}")})
                );
            }
            "stop" => {}
            "stats" => {
                let stats = handle.as_ref().map(|t| serde_json::to_value(t.stats())).transpose()?;
                let peers = stats.as_ref().map(|s| s["live"]["snapshot"]["peer_stats"]["live"].clone());
                println!("{}", json!({"event": "stats", "peers": peers,
                    "downloaded": stats.as_ref().map(|s| s["live"]["snapshot"]["fetched_bytes"].clone())}));
            }
            "close" => {
                // Before metadata there is no handle: dropping the add is the only cancel.
                if let Some(task) = adding.take() {
                    task.abort();
                }
                if let Some(torrent) = handle.take() {
                    session.delete(TorrentIdOrHash::Id(torrent.id()), false).await?;
                }
                session.stop().await;
                println!("{}", json!({"event": "closed"}));
                break;
            }
            _ => println!("{}", json!({"event": "error", "what": "unknown command"})),
        }
    }
    std::process::exit(0);
}
