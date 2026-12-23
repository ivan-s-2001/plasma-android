//! Size probe: the engine as a library behind one C function, without CLI, HTTP API or web UI.
//! The function walks the calls a core needs, so the linker cannot drop them.
use librqbit::{AddTorrent, Session, SessionOptions, api::TorrentIdOrHash};
use std::ffi::{CStr, c_char};
use tokio::io::{AsyncReadExt, AsyncSeekExt};

async fn play(directory: &str, magnet: &str) -> Result<u64, Box<dyn std::error::Error>> {
    let session = Session::new_with_opts(directory.into(), SessionOptions::default()).await?;
    let torrent = session
        .add_torrent(AddTorrent::from_url(magnet.to_string()), None)
        .await?
        .into_handle()
        .ok_or("no handle")?;
    torrent.wait_until_initialized().await?;
    let mut stream = torrent.clone().stream(0).await?;
    stream.seek(std::io::SeekFrom::Start(1)).await?;
    let mut buffer = vec![0; 64 * 1024];
    let read = stream.read(&mut buffer).await?;
    let fetched = torrent.stats().progress_bytes + read as u64;
    session.delete(TorrentIdOrHash::Id(torrent.id()), false).await?;
    session.stop().await;
    Ok(fetched)
}

/// # Safety
/// Both arguments are valid NUL-terminated UTF-8 strings.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn bench_engine_play(directory: *const c_char, magnet: *const c_char) -> i64 {
    let text = |p| unsafe { CStr::from_ptr(p) }.to_str().unwrap_or_default();
    let Ok(runtime) = tokio::runtime::Runtime::new() else {
        return -1;
    };
    match runtime.block_on(play(text(directory), text(magnet))) {
        Ok(bytes) => bytes as i64,
        Err(_) => -1,
    }
}
