// Links the host build of nuvio-engine (see ../README.md) through its public C ABI.
use std::{env, path::PathBuf};

fn var(name: &str) -> PathBuf {
    println!("cargo:rerun-if-env-changed={name}");
    PathBuf::from(env::var(name).unwrap_or_else(|_| panic!("set {name}")))
}

fn main() {
    let source = var("NUVIO_SOURCE_DIR");
    let build = var("NUVIO_BUILD_DIR");
    let openssl = var("OPENSSL_DIR");
    let include = source.join("include");
    // export.h is generated-free: the header tree is used as is.
    bindgen::Builder::default()
        .header(include.join("nuvio_engine/nuvio_engine.h").display().to_string())
        .clang_arg(format!("-I{}", include.display()))
        .allowlist_item("(nuvio|NUVIO)_.*")
        .prepend_enum_name(false)
        .generate()
        .expect("bindgen")
        .write_to_file(PathBuf::from(env::var("OUT_DIR").unwrap()).join("nuvio.rs"))
        .expect("write bindings");
    for dir in [build.clone(), build.join("_deps/nuvio_libtorrent-build"), openssl.join("lib")] {
        println!("cargo:rustc-link-search=native={}", dir.display());
    }
    for lib in ["nuvio_engine", "torrent-rasterbar", "ssl", "crypto"] {
        println!("cargo:rustc-link-lib=static={lib}");
    }
    println!("cargo:rustc-link-lib=stdc++");
}
