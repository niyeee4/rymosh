use std::env;

fn main() {
    let lib_dir = env::var("RIFE_NATIVE_LIB_DIR")
        .unwrap_or_else(|_| "../../build/arm64-v8a".to_string());
    println!("cargo:rustc-link-search=native={lib_dir}");
    let ffmpeg_dir =
        env::var("RIFE_FFMPEG_LIB_DIR").unwrap_or_else(|_| "../ffmpeg".to_string());
    println!("cargo:rustc-link-search=native={ffmpeg_dir}");

    // C++ RIFE pipeline first, then the FFmpeg shared libraries it depends on.
    for lib in [
        "rife_pipeline",
        "avformat",
        "avcodec",
        "avutil",
        "swscale",
        "swresample",
        "avfilter",
        "avdevice",
    ] {
        println!("cargo:rustc-link-lib=dylib={lib}");
    }
    for lib in ["log", "android", "z", "m", "dl"] {
        println!("cargo:rustc-link-lib=dylib={lib}");
    }
    println!("cargo:rerun-if-env-changed=RIFE_NATIVE_LIB_DIR");
}
