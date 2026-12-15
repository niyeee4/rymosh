// RIFEVK native pipeline: FFmpeg 7 + RIFE ncnn/Vulkan.
// C ABI consumed by the Rust JNI layer (native/rife-core).

#ifndef RYMOSH_PIPELINE_H
#define RYMOSH_PIPELINE_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct RifeVideoInfo {
    int width;
    int height;
    int fps_num;
    int fps_den;
    int64_t duration_ms;
    int64_t frame_count;
    int64_t size_bytes;
    int has_audio;
    char video_codec[48];
    char pixel_format[48];
    char profile[96];
    char audio_codec[48];
} RifeVideoInfo;

// stage: PROBING / EXTRACTING / INTERPOLATING / ENCODING / MUXING / DONE / FAILED / CANCELLED
// percent is 0..100 for the current stage.
typedef void (*RifeProgressFn)(void* user, const char* stage, int percent,
                               const char* message, int64_t current, int64_t total);
// Return non-zero to cancel the job.
typedef int (*RifeCancelFn)(void* user);

// level: 0 = info, 1 = error. Forwards native pipeline logs to the app log.
typedef void (*RifeLogFn)(void* user, int level, const char* message);

typedef struct RifeJobConfig {
    const char* input_path;
    const char* output_path;   // final destination, may be empty -> derived from output_name
    const char* output_name;
    const char* extension;
    const char* model_dir;     // absolute path to model folder (flownet.param/bin...)
    const char* model_name;    // "rife", "rife-anime", "rife-v2.4", "rife-v4.6"
    const char* temp_dir;      // app cache dir for this job
    int factor;               // 2, 4, 6, 8
    int crf;                  // 5..25 when the encoder supports it
    int tta;
    int uhd;
    int threads;
    int gpu_id;               // -1 = CPU
    int keep_audio;
    int fp16_arithmetic;      // faster inference on fp16-capable GPUs
    int streaming;            // decode -> RIFE -> encode without PNG temp files
    int speed_mode;           // interpolate at half resolution, then Lanczos x2 upscale
    RifeLogFn log;            // optional
    void* log_user;           // optional
} RifeJobConfig;

int rife_probe_video(const char* path, RifeVideoInfo* out, char* err, int err_size);

// Decode the frame at (or just after) time_ms and scale it into out_rgba as
// RGBA, preserving the aspect ratio within max_w x max_h. Returns the number of
// bytes required (w*h*4), or -1 on error. out_w/out_h receive the frame size.
int rife_preview_frame(const char* path, int64_t time_ms, int max_w, int max_h,
                       unsigned char* out_rgba, int out_size, int* out_w, int* out_h);

// Transcode a small, silent proxy used by the timeline preview. Returns 0 on
// success. max_height <= 0 keeps the source height.
int rife_make_proxy(const char* input, const char* output, int max_height, char* err,
                    int err_size);

// Persistent preview decoder: open once per media file, read frames while the
// playhead moves (forward decoding is cheap), close when done.
int64_t rife_preview_open(const char* path);
int rife_preview_read(int64_t handle, int64_t time_ms, int max_w, int max_h,
                      unsigned char* out_rgba, int out_size, int* out_w, int* out_h);
void rife_preview_close(int64_t handle);

// FFmpeg MediaCodec helpers need the JavaVM (call from JNI_OnLoad).
void rife_set_java_vm(void* java_vm);

// Attach an android/view/Surface (raw jobject) to a preview session so the
// hardware decoder can render straight to it. Pass 0 to detach.
int rife_preview_set_surface(int64_t handle, void* jsurface);

int rife_run_job(const RifeJobConfig* cfg, RifeProgressFn progress, RifeCancelFn cancel,
                 void* user, char* err, int err_size);

int rife_gpu_info(char* buf, int size);

const char* rife_version(void);

#ifdef __cplusplus
}
#endif

#endif // RYMOSH_PIPELINE_H
