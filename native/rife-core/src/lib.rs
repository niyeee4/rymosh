//! Rust JNI bridge for the RIFEVK pipeline.
//!
//! Responsibilities:
//!  * parse the job configuration coming from the KMP shared module,
//!  * own the job registry and cancellation tokens,
//!  * bridge native progress callbacks back into the Kotlin callback,
//!  * marshal strings/structs into the C++ RIFE + FFmpeg pipeline.

use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_int, c_void};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread;

use jni::objects::{GlobalRef, JByteBuffer, JClass, JIntArray, JObject, JString, JValue};
use jni::sys::{jint, jlong, jstring, JavaVM as RawJavaVM, JNI_VERSION_1_6};
use jni::{JNIEnv, JavaVM};
use serde::Deserialize;
use serde_json::json;

// ------------------------------------------------------------------ C ABI types

#[repr(C)]
struct RifeVideoInfo {
    width: c_int,
    height: c_int,
    fps_num: c_int,
    fps_den: c_int,
    duration_ms: i64,
    frame_count: i64,
    size_bytes: i64,
    has_audio: c_int,
    video_codec: [c_char; 48],
    pixel_format: [c_char; 48],
    profile: [c_char; 96],
    audio_codec: [c_char; 48],
}

#[repr(C)]
struct RifeJobConfig {
    input_path: *const c_char,
    output_path: *const c_char,
    output_name: *const c_char,
    extension: *const c_char,
    model_dir: *const c_char,
    model_name: *const c_char,
    temp_dir: *const c_char,
    factor: c_int,
    crf: c_int,
    tta: c_int,
    uhd: c_int,
    threads: c_int,
    gpu_id: c_int,
    keep_audio: c_int,
    fp16_arithmetic: c_int,
    streaming: c_int,
    speed_mode: c_int,
    log: Option<LogFn>,
    log_user: *mut c_void,
}

type ProgressFn = extern "C" fn(
    user: *mut c_void,
    stage: *const c_char,
    percent: c_int,
    message: *const c_char,
    current: i64,
    total: i64,
);
type CancelFn = extern "C" fn(user: *mut c_void) -> c_int;
type LogFn = extern "C" fn(user: *mut c_void, level: c_int, message: *const c_char);

extern "C" {
    fn rife_probe_video(
        path: *const c_char,
        out: *mut RifeVideoInfo,
        err: *mut c_char,
        err_size: c_int,
    ) -> c_int;
    fn rife_preview_open(path: *const c_char) -> i64;
    fn rife_preview_read(
        handle: i64,
        time_ms: i64,
        max_w: c_int,
        max_h: c_int,
        out_rgba: *mut u8,
        out_size: c_int,
        out_w: *mut c_int,
        out_h: *mut c_int,
    ) -> c_int;
    fn rife_preview_close(handle: i64);
    fn rife_make_proxy(
        input: *const c_char,
        output: *const c_char,
        max_height: c_int,
        err: *mut c_char,
        err_size: c_int,
    ) -> c_int;
    fn rife_preview_set_surface(handle: i64, jsurface: *mut c_void) -> c_int;
    fn rife_set_java_vm(java_vm: *mut c_void);
    fn rife_run_job(
        cfg: *const RifeJobConfig,
        progress: Option<ProgressFn>,
        cancel: Option<CancelFn>,
        user: *mut c_void,
        err: *mut c_char,
        err_size: c_int,
    ) -> c_int;
    fn rife_gpu_info(buf: *mut c_char, size: c_int) -> c_int;
    fn rife_version() -> *const c_char;
}

// ---------------------------------------------------------------- global state

static JAVA_VM: OnceLock<JavaVM> = OnceLock::new();
static JOBS: OnceLock<Mutex<HashMap<i64, Arc<JobState>>>> = OnceLock::new();
static NEXT_ID: AtomicI64 = AtomicI64::new(1);

struct JobState {
    cancel: Arc<AtomicBool>,
    callback: GlobalRef,
    vm: Arc<JavaVM>,
}

struct CallbackCtx {
    vm: Arc<JavaVM>,
    callback: GlobalRef,
    cancel: Arc<AtomicBool>,
}

fn jobs() -> &'static Mutex<HashMap<i64, Arc<JobState>>> {
    JOBS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn cstr(ptr: *const c_char) -> String {
    if ptr.is_null() {
        return String::new();
    }
    unsafe { CStr::from_ptr(ptr) }.to_string_lossy().into_owned()
}

fn emit(ctx: &CallbackCtx, stage: &str, percent: i32, message: &str, current: i64, total: i64) {
    let Ok(mut env) = ctx.vm.attach_current_thread() else {
        return;
    };
    let payload = json!({
        "stage": stage,
        "percent": percent,
        "message": message,
        "current": current,
        "total": total,
    })
    .to_string();
    let Ok(string) = env.new_string(payload) else {
        return;
    };
    let arg = JObject::from(string);
    let _ = env.call_method(
        ctx.callback.as_obj(),
        "onEvent",
        "(Ljava/lang/String;)V",
        &[JValue::Object(&arg)],
    );
    if env.exception_check().unwrap_or(false) {
        let _ = env.exception_clear();
    }
    let _ = env.delete_local_ref(arg);
}

extern "C" fn progress_cb(
    user: *mut c_void,
    stage: *const c_char,
    percent: c_int,
    message: *const c_char,
    current: i64,
    total: i64,
) {
    let ctx = unsafe { &*(user as *const CallbackCtx) };
    emit(&ctx, &cstr(stage), percent, &cstr(message), current, total);
}

extern "C" fn cancel_cb(user: *mut c_void) -> c_int {
    let ctx = unsafe { &*(user as *const CallbackCtx) };
    if ctx.cancel.load(Ordering::Relaxed) {
        1
    } else {
        0
    }
}

extern "C" fn log_cb(user: *mut c_void, level: c_int, message: *const c_char) {
    let ctx = unsafe { &*(user as *const CallbackCtx) };
    emit(ctx, "LOG", 0, &cstr(message), level as i64, 0);
}

// -------------------------------------------------------------------- JNI glue

#[no_mangle]
pub extern "system" fn JNI_OnLoad(vm: *mut RawJavaVM, _reserved: *mut c_void) -> jint {
    unsafe { rife_set_java_vm(vm as *mut c_void) };
    let vm = unsafe { JavaVM::from_raw(vm) };
    if let Ok(vm) = vm {
        let _ = JAVA_VM.set(vm);
    }
    JNI_VERSION_1_6
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct JobConfigJson {
    input_path: String,
    #[serde(default)]
    output_path: String,
    output_name: String,
    #[serde(default = "def_extension")]
    extension: String,
    #[serde(default = "def_factor")]
    factor: i32,
    #[serde(default)]
    model_id: String,
    #[serde(default)]
    model_dir: String,
    #[serde(default = "def_crf")]
    crf: i32,
    #[serde(default)]
    tta: bool,
    #[serde(default)]
    uhd: bool,
    #[serde(default = "def_threads")]
    threads: i32,
    #[serde(default)]
    gpu_id: i32,
    #[serde(default = "def_true")]
    keep_audio: bool,
    #[serde(default)]
    fp16_arithmetic: bool,
    #[serde(default = "def_true")]
    streaming: bool,
    #[serde(default)]
    speed_mode: bool,
    temp_dir: String,
}

fn def_extension() -> String {
    "mp4".to_string()
}
fn def_factor() -> i32 {
    2
}
fn def_crf() -> i32 {
    18
}
fn def_threads() -> i32 {
    2
}
fn def_true() -> bool {
    true
}

#[no_mangle]
pub extern "system" fn Java_com_rifevk_nie_core_NativeBridge_runJob(
    mut env: JNIEnv,
    _class: JClass,
    config_json: JString,
    callback: JObject,
) -> jlong {
    let raw: String = match env.get_string(&config_json) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    let config: JobConfigJson = match serde_json::from_str(&raw) {
        Ok(c) => c,
        Err(_) => return 0,
    };
    let Ok(vm) = env.get_java_vm() else {
        return 0;
    };
    let Ok(callback) = env.new_global_ref(callback) else {
        return 0;
    };

    let id = NEXT_ID.fetch_add(1, Ordering::Relaxed);
    let state = Arc::new(JobState {
        cancel: Arc::new(AtomicBool::new(false)),
        callback,
        vm: Arc::new(vm),
    });
    jobs().lock().unwrap().insert(id, state.clone());

    thread::spawn(move || {
        let ctx = CallbackCtx {
            vm: Arc::clone(&state.vm),
            callback: state.callback.clone(),
            cancel: state.cancel.clone(),
        };
        run_job_blocking(config, &ctx, id);
        jobs().lock().unwrap().remove(&id);
    });

    id
}

fn run_job_blocking(config: JobConfigJson, ctx: &CallbackCtx, _id: i64) {
    let keep = |s: &str| CString::new(s).unwrap_or_default();

    if config.model_dir.is_empty() {
        emit(ctx, "FAILED", 0, "Model directory is missing", 0, 0);
        return;
    }

    let input = keep(&config.input_path);
    let output_path = keep(&config.output_path);
    let output_name = keep(&config.output_name);
    let extension = keep(&config.extension);
    let model_dir = keep(&config.model_dir);
    let model_name = keep(&config.model_id);
    let temp_dir = keep(&config.temp_dir);

    let cfg = RifeJobConfig {
        input_path: input.as_ptr(),
        output_path: output_path.as_ptr(),
        output_name: output_name.as_ptr(),
        extension: extension.as_ptr(),
        model_dir: model_dir.as_ptr(),
        model_name: model_name.as_ptr(),
        temp_dir: temp_dir.as_ptr(),
        factor: config.factor,
        crf: config.crf,
        tta: config.tta as c_int,
        uhd: config.uhd as c_int,
        threads: config.threads,
        gpu_id: config.gpu_id,
        keep_audio: config.keep_audio as c_int,
        fp16_arithmetic: config.fp16_arithmetic as c_int,
        streaming: config.streaming as c_int,
        speed_mode: config.speed_mode as c_int,
        log: Some(log_cb),
        log_user: ctx as *const CallbackCtx as *mut c_void,
    };

    let mut err = [0 as c_char; 1024];
    let ret = unsafe {
        rife_run_job(
            &cfg,
            Some(progress_cb),
            Some(cancel_cb),
            ctx as *const CallbackCtx as *mut c_void,
            err.as_mut_ptr(),
            err.len() as c_int,
        )
    };

    if ret != 0 {
        let message = cstr(err.as_ptr());
        if ctx.cancel.load(Ordering::Relaxed) {
            emit(ctx, "CANCELLED", 0, "Job cancelled", 0, 0);
        } else if message.is_empty() {
            emit(ctx, "FAILED", 0, "Native pipeline failed", 0, 0);
        } else {
            emit(ctx, "FAILED", 0, &message, 0, 0);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rifevk_nie_core_NativeBridge_cancelJob(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Some(state) = jobs().lock().unwrap().get(&(handle as i64)) {
        state.cancel.store(true, Ordering::Relaxed);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rifevk_nie_core_NativeBridge_probeVideo(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jstring {
    let path_str: String = match env.get_string(&path) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let Ok(path_c) = CString::new(path_str.clone()) else {
        return std::ptr::null_mut();
    };
    let mut info: RifeVideoInfo = unsafe { std::mem::zeroed() };
    let mut err = [0 as c_char; 512];
    let ret = unsafe { rife_probe_video(path_c.as_ptr(), &mut info, err.as_mut_ptr(), err.len() as c_int) };

    let payload = if ret != 0 {
        json!({ "error": cstr(err.as_ptr()) })
    } else {
        let name = path_str.rsplit('/').next().unwrap_or(&path_str).to_string();
        json!({
            "path": path_str,
            "displayName": name,
            "width": info.width,
            "height": info.height,
            "fpsNum": info.fps_num,
            "fpsDen": info.fps_den,
            "durationMs": info.duration_ms,
            "frameCount": info.frame_count,
            "videoCodec": cstr(info.video_codec.as_ptr()),
            "pixelFormat": cstr(info.pixel_format.as_ptr()),
            "profile": cstr(info.profile.as_ptr()),
            "audioCodec": cstr(info.audio_codec.as_ptr()),
            "sizeBytes": info.size_bytes,
            "hasAudio": info.has_audio != 0,
        })
    }
    .to_string();

    match env.new_string(payload) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rifevk_nie_core_NativeBridge_gpuInfo(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let mut buf = vec![0u8; 2048];
    unsafe {
        rife_gpu_info(buf.as_mut_ptr() as *mut c_char, buf.len() as c_int);
    }
    let text = cstr(buf.as_ptr() as *const c_char);
    match env.new_string(text) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rifevk_nie_core_NativeBridge_version(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = cstr(unsafe { rife_version() });
    match env.new_string(text) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rifevk_nie_core_NativeBridge_previewOpen(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jlong {
    let path_str: String = match env.get_string(&path) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    let Ok(path_c) = CString::new(path_str) else {
        return 0;
    };
    unsafe { rife_preview_open(path_c.as_ptr()) }
}

#[no_mangle]
pub extern "system" fn Java_com_rifevk_nie_core_NativeBridge_previewRead(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    time_ms: jlong,
    max_w: jint,
    max_h: jint,
    buffer: JByteBuffer,
    size: JIntArray,
) -> jint {
    let Ok(ptr) = env.get_direct_buffer_address(&buffer) else {
        return -1;
    };
    let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);

    let mut w: c_int = 0;
    let mut h: c_int = 0;
    let ret = unsafe {
        rife_preview_read(
            handle,
            time_ms,
            max_w,
            max_h,
            ptr,
            capacity as c_int,
            &mut w,
            &mut h,
        )
    };

    if let Ok(mut elems) = unsafe { env.get_array_elements(&size, jni::objects::ReleaseMode::CopyBack) } {
        elems[0] = w as jint;
        elems[1] = h as jint;
        // dropping the guard copies the values back into the Java array
    }
    ret as jint
}

#[no_mangle]
pub extern "system" fn Java_com_rifevk_nie_core_NativeBridge_previewClose(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    unsafe { rife_preview_close(handle) }
}

#[no_mangle]
pub extern "system" fn Java_com_rifevk_nie_core_NativeBridge_makeProxy(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
    output: JString,
    max_height: jint,
) -> jstring {
    let input_str: String = match env.get_string(&input) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let output_str: String = match env.get_string(&output) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let (Ok(input_c), Ok(output_c)) = (CString::new(input_str), CString::new(output_str)) else {
        return std::ptr::null_mut();
    };
    let mut err = [0 as c_char; 512];
    let ret = unsafe {
        rife_make_proxy(
            input_c.as_ptr(),
            output_c.as_ptr(),
            max_height,
            err.as_mut_ptr(),
            err.len() as c_int,
        )
    };
    let message = if ret == 0 { String::new() } else { cstr(err.as_ptr()) };
    match env.new_string(message) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rifevk_nie_core_NativeBridge_previewSetSurface(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    surface: JObject,
) -> jint {
    unsafe { rife_preview_set_surface(handle, surface.into_raw() as *mut c_void) as jint }
}

