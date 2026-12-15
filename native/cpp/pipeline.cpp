// RIFEVK native pipeline.
//
// Workflow (mirrors rife-ncnn-vulkan-termux's rife.sh):
//   probe video -> extract every frame to PNG -> run RIFE x2 passes (or one
//   arbitrary-timestep pass on v4 models) -> encode PNG sequence at the new
//   frame rate -> mux the original audio -> write to Movies/rifevulkan.
//
// FFmpeg 7 shared libraries are provided by the app (arm64-v8a); RIFE inference
// is the ncnn/Vulkan implementation from nihui/rife-ncnn-vulkan.

#include "pipeline.h"

#ifdef __ANDROID__
#include <android/log.h>
#endif

#include "gpu.h"
#include "net.h"

#include "rife.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <chrono>
#include <condition_variable>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <cstdlib>
#include <deque>
#include <filesystem>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavdevice/avdevice.h>
#include <libavfilter/avfilter.h>
#include <libavformat/avformat.h>
#include <libavutil/avutil.h>
#include <libavutil/imgutils.h>
#include <libavutil/opt.h>
#include <libavutil/pixdesc.h>
#include <libswresample/swresample.h>
#include <libswscale/swscale.h>
}

#ifdef __ANDROID__
// MediaCodec helpers (libavcodec/mediacodec.h is guarded by CONFIG_MEDIACODEC,
// which is not visible from the app-side headers).
extern "C" {
typedef struct AVMediaCodecBuffer AVMediaCodecBuffer;
typedef struct AVMediaCodecContext AVMediaCodecContext;
int av_jni_set_java_vm(void* vm, void* log_ctx);
AVMediaCodecContext* av_mediacodec_alloc_context(void);
int av_mediacodec_default_init(AVCodecContext* avctx, AVMediaCodecContext* ctx, void* surface);
void av_mediacodec_default_free(AVCodecContext* avctx);
int av_mediacodec_release_buffer(AVMediaCodecBuffer* buffer, int render);
}
#endif

#define STB_IMAGE_IMPLEMENTATION
#define STBI_NO_PSD
#define STBI_NO_TGA
#define STBI_NO_GIF
#define STBI_NO_HDR
#define STBI_NO_PIC
#include "stb_image.h"

#define STB_IMAGE_WRITE_IMPLEMENTATION
#include "stb_image_write.h"

namespace fs = std::filesystem;

namespace {

// -------------------------------------------------------------------- logging

RifeLogFn g_log_fn = nullptr;
void* g_log_user = nullptr;

void rymosh_log(int level, const char* fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
#ifdef __ANDROID__
    __android_log_print(level ? ANDROID_LOG_ERROR : ANDROID_LOG_INFO, "RIFEVK", "%s", buf);
#else
    fprintf(stderr, "%s/RIFEVK: %s\n", level ? "E" : "I", buf);
#endif
    if (g_log_fn) g_log_fn(g_log_user, level, buf);
}

#define LOGI(...) rymosh_log(0, __VA_ARGS__)
#define LOGE(...) rymosh_log(1, __VA_ARGS__)

// Route FFmpeg's own messages into the in-app log as well as logcat.
void av_log_bridge(void*, int level, const char* fmt, va_list vl) {
    if (level > AV_LOG_WARNING) return;
    char buf[1024];
    vsnprintf(buf, sizeof(buf), fmt, vl);
    size_t len = strlen(buf);
    while (len && (buf[len - 1] == '\n' || buf[len - 1] == '\r')) buf[--len] = 0;
    if (len == 0) return;
    rymosh_log(level <= AV_LOG_ERROR ? 1 : 0, "ffmpeg: %s", buf);
}

// ---------------------------------------------------------------- job helpers

void set_error(char* err, int err_size, const char* fmt, ...) {
    if (!err || err_size <= 0) return;
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(err, (size_t)err_size, fmt, ap);
    va_end(ap);
}

std::string ffmpeg_error(int code) {
    char buf[AV_ERROR_MAX_STRING_SIZE] = {0};
    av_strerror(code, buf, sizeof(buf));
    return std::string(buf);
}

struct JobCtx {
    const RifeJobConfig* cfg = nullptr;
    RifeProgressFn progress = nullptr;
    RifeCancelFn cancel = nullptr;
    void* user = nullptr;
    int64_t last_report_ms = 0;
};

bool cancelled(JobCtx& ctx) {
    return ctx.cancel && ctx.cancel(ctx.user) != 0;
}

void report(JobCtx& ctx, const char* stage, int percent, const char* message,
            int64_t current = 0, int64_t total = 0) {
    if (!ctx.progress) return;
    if (percent < 0) percent = 0;
    if (percent > 100) percent = 100;
    ctx.progress(ctx.user, stage, percent, message, current, total);
}

std::string join_path(const std::string& a, const std::string& b) {
    if (a.empty()) return b;
    if (a.back() == '/') return a + b;
    return a + "/" + b;
}

std::vector<std::string> list_images(const std::string& dir) {
    std::vector<std::string> out;
    std::error_code ec;
    for (auto& entry : fs::directory_iterator(dir, ec)) {
        if (!entry.is_regular_file()) continue;
        const std::string ext = entry.path().extension().string();
        if (ext == ".png" || ext == ".PNG" || ext == ".jpg" || ext == ".jpeg" ||
            ext == ".webp")
            out.push_back(entry.path().string());
    }
    std::sort(out.begin(), out.end());
    return out;
}

bool load_rgb(const std::string& path, int* w, int* h, std::vector<unsigned char>* pixels) {
    int channels = 0;
    unsigned char* data = stbi_load(path.c_str(), w, h, &channels, 3);
    if (!data) return false;
    pixels->assign(data, data + (size_t)(*w) * (*h) * 3);
    stbi_image_free(data);
    return true;
}

bool save_png(const std::string& path, int w, int h, const unsigned char* rgb) {
    return stbi_write_png(path.c_str(), w, h, 3, rgb, w * 3) != 0;
}

std::string frame_name(int index) {
    char buf[32];
    snprintf(buf, sizeof(buf), "%08d.png", index);
    return std::string(buf);
}

// Small bounded MPMC queue used to overlap image I/O with RIFE/encoder work.
template <typename T>
class BoundedQueue {
public:
    explicit BoundedQueue(size_t capacity) : capacity_(capacity) {}

    void push(T value) {
        std::unique_lock<std::mutex> lock(mutex_);
        not_full_.wait(lock, [&] { return closed_ || queue_.size() < capacity_; });
        if (closed_) return;
        queue_.push_back(std::move(value));
        not_empty_.notify_one();
    }

    bool pop(T& out) {
        std::unique_lock<std::mutex> lock(mutex_);
        not_empty_.wait(lock, [&] { return closed_ || !queue_.empty(); });
        if (queue_.empty()) return false;
        out = std::move(queue_.front());
        queue_.pop_front();
        not_full_.notify_one();
        return true;
    }

    void close() {
        std::lock_guard<std::mutex> lock(mutex_);
        closed_ = true;
        not_full_.notify_all();
        not_empty_.notify_all();
    }

private:
    std::mutex mutex_;
    std::condition_variable not_full_;
    std::condition_variable not_empty_;
    std::deque<T> queue_;
    size_t capacity_;
    bool closed_ = false;
};

// ----------------------------------------------------------------------- probe

int open_input(const char* path, AVFormatContext** fmt, char* err, int err_size) {
    *fmt = nullptr;
    int ret = avformat_open_input(fmt, path, nullptr, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot open input %s: %s", path, ffmpeg_error(ret).c_str());
        return -1;
    }
    ret = avformat_find_stream_info(*fmt, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot read stream info: %s", ffmpeg_error(ret).c_str());
        avformat_close_input(fmt);
        return -1;
    }
    return 0;
}

int probe_impl(const char* path, RifeVideoInfo* out, char* err, int err_size) {
    memset(out, 0, sizeof(*out));
    AVFormatContext* fmt = nullptr;
    if (open_input(path, &fmt, err, err_size) != 0) return -1;

    int vst = av_find_best_stream(fmt, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    int ast = av_find_best_stream(fmt, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (vst < 0 && ast < 0) {
        set_error(err, err_size, "no video or audio stream found");
        avformat_close_input(&fmt);
        return -1;
    }
    if (vst < 0) {
        // Audio-only input: expose duration/codec so the timeline can import it.
        if (fmt->streams[ast]->duration != AV_NOPTS_VALUE && fmt->streams[ast]->duration > 0)
            out->duration_ms = av_rescale_q(fmt->streams[ast]->duration,
                                            fmt->streams[ast]->time_base,
                                            (AVRational){1, 1000});
        else if (fmt->duration != AV_NOPTS_VALUE && fmt->duration > 0)
            out->duration_ms = fmt->duration / (AV_TIME_BASE / 1000);
        int64_t size = 0;
        if (fmt->pb) size = avio_size(fmt->pb);
        if (size <= 0) {
            std::error_code ec;
            size = (int64_t)fs::file_size(path, ec);
            if (ec) size = 0;
        }
        out->size_bytes = size;
        out->has_audio = 1;
        const char* acodec = avcodec_get_name(fmt->streams[ast]->codecpar->codec_id);
        snprintf(out->audio_codec, sizeof(out->audio_codec), "%s", acodec ? acodec : "");
        avformat_close_input(&fmt);
        return 0;
    }
    AVStream* vs = fmt->streams[vst];
    AVCodecParameters* par = vs->codecpar;

    out->width = par->width;
    out->height = par->height;
    AVRational fr = av_guess_frame_rate(fmt, vs, nullptr);
    if (fr.num <= 0 || fr.den <= 0) fr = (AVRational){30, 1};
    out->fps_num = fr.num;
    out->fps_den = fr.den;

    // Prefer the video stream duration: the container duration often includes
    // a longer audio track or trailing padding, which leaves a frozen tail at
    // the end of a timeline clip.
    if (vs->duration != AV_NOPTS_VALUE && vs->duration > 0)
        out->duration_ms = av_rescale_q(vs->duration, vs->time_base, (AVRational){1, 1000});
    else if (fmt->duration != AV_NOPTS_VALUE && fmt->duration > 0)
        out->duration_ms = fmt->duration / (AV_TIME_BASE / 1000);

    if (vs->nb_frames > 0)
        out->frame_count = vs->nb_frames;
    else if (out->duration_ms > 0)
        out->frame_count = (int64_t)llround(out->duration_ms / 1000.0 * fr.num / fr.den);

    int64_t size = 0;
    if (fmt->pb) size = avio_size(fmt->pb);
    if (size <= 0) {
        std::error_code ec;
        size = (int64_t)fs::file_size(path, ec);
        if (ec) size = 0;
    }
    out->size_bytes = size;

    const char* vcodec = avcodec_get_name(par->codec_id);
    snprintf(out->video_codec, sizeof(out->video_codec), "%s", vcodec ? vcodec : "");
    const char* pf = av_get_pix_fmt_name((AVPixelFormat)par->format);
    snprintf(out->pixel_format, sizeof(out->pixel_format), "%s", pf ? pf : "");
    const char* prof = par->profile >= 0
                           ? avcodec_profile_name(par->codec_id, par->profile)
                           : nullptr;
    snprintf(out->profile, sizeof(out->profile), "%s", prof ? prof : "");

    if (ast >= 0) {
        out->has_audio = 1;
        const char* acodec = avcodec_get_name(fmt->streams[ast]->codecpar->codec_id);
        snprintf(out->audio_codec, sizeof(out->audio_codec), "%s", acodec ? acodec : "");
    }

    avformat_close_input(&fmt);
    return 0;
}

// -------------------------------------------------------------------- extract

struct VideoMeta {
    int width = 0;
    int height = 0;
    int fps_num = 0;
    int fps_den = 1;
    int64_t duration_ms = 0;
    int has_audio = 0;
    char video_codec[48] = {0};
    char pixel_format[48] = {0};
    char profile[96] = {0};
    char audio_codec[48] = {0};
};

void meta_from_info(const RifeVideoInfo& info, VideoMeta* meta) {
    meta->width = info.width;
    meta->height = info.height;
    meta->fps_num = info.fps_num;
    meta->fps_den = info.fps_den;
    meta->duration_ms = info.duration_ms;
    meta->has_audio = info.has_audio;
    snprintf(meta->video_codec, sizeof(meta->video_codec), "%s", info.video_codec);
    snprintf(meta->pixel_format, sizeof(meta->pixel_format), "%s", info.pixel_format);
    snprintf(meta->profile, sizeof(meta->profile), "%s", info.profile);
    snprintf(meta->audio_codec, sizeof(meta->audio_codec), "%s", info.audio_codec);
}

int extract_frames(JobCtx& ctx, const std::string& input, const std::string& out_dir,
                   const VideoMeta& meta, int64_t* frame_count, char* err, int err_size) {
    AVFormatContext* fmt = nullptr;
    if (open_input(input.c_str(), &fmt, err, err_size) != 0) return -1;

    int vst = av_find_best_stream(fmt, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    if (vst < 0) {
        set_error(err, err_size, "no video stream");
        avformat_close_input(&fmt);
        return -1;
    }
    AVStream* vs = fmt->streams[vst];
    const AVCodec* decoder = avcodec_find_decoder(vs->codecpar->codec_id);
    if (!decoder) {
        set_error(err, err_size, "no decoder for %s",
                  avcodec_get_name(vs->codecpar->codec_id));
        avformat_close_input(&fmt);
        return -1;
    }
    AVCodecContext* dec = avcodec_alloc_context3(decoder);
    avcodec_parameters_to_context(dec, vs->codecpar);
    dec->thread_count = 0;
    int ret = avcodec_open2(dec, decoder, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot open decoder: %s", ffmpeg_error(ret).c_str());
        avcodec_free_context(&dec);
        avformat_close_input(&fmt);
        return -1;
    }

    const int w = dec->width;
    const int h = dec->height;
    SwsContext* sws = sws_getContext(w, h, dec->pix_fmt, w, h, AV_PIX_FMT_RGB24,
                                    SWS_BILINEAR, nullptr, nullptr, nullptr);
    if (!sws) {
        set_error(err, err_size, "cannot create scaler");
        avcodec_free_context(&dec);
        avformat_close_input(&fmt);
        return -1;
    }

    AVFrame* frame = av_frame_alloc();
    AVFrame* rgb = av_frame_alloc();
    AVPacket* pkt = av_packet_alloc();
    rgb->format = AV_PIX_FMT_RGB24;
    rgb->width = w;
    rgb->height = h;
    av_frame_get_buffer(rgb, 32);

    std::error_code ec;
    fs::create_directories(out_dir, ec);

    const int64_t total = meta.duration_ms > 0
                              ? (int64_t)llround(meta.duration_ms / 1000.0 * meta.fps_num /
                                                 (meta.fps_den > 0 ? meta.fps_den : 1))
                              : 0;

    // Decode on this thread, compress PNGs on a writer thread.
    struct FrameTask {
        int index = 0;
        int w = 0;
        int h = 0;
        std::vector<unsigned char> rgb;
    };
    BoundedQueue<FrameTask> save_queue(2);
    std::atomic<int> failed{0};
    std::atomic<int> saved{0};
    std::thread writer([&] {
        FrameTask task;
        while (save_queue.pop(task)) {
            if (failed.load()) continue;
            const std::string path = join_path(out_dir, frame_name(task.index));
            if (!save_png(path, task.w, task.h, task.rgb.data())) {
                failed.store(1);
                save_queue.close();
                break;
            }
            const int done = ++saved;
            if (done == 1 || done % 4 == 0) {
                int percent = total > 0 ? (int)((int64_t)done * 100 / total) : 0;
                if (total > 0 && percent > 99) percent = 99;
                char msg[128];
                snprintf(msg, sizeof(msg), "Extracting frame %d/%lld", done,
                         (long long)total);
                report(ctx, "EXTRACTING", percent, msg, done, total);
            }
        }
    });

    int index = 0;
    while (av_read_frame(fmt, pkt) >= 0) {
        if (failed.load()) break;
        if (pkt->stream_index != vst) {
            av_packet_unref(pkt);
            continue;
        }
        if (avcodec_send_packet(dec, pkt) < 0) {
            av_packet_unref(pkt);
            break;
        }
        av_packet_unref(pkt);
        while (avcodec_receive_frame(dec, frame) == 0) {
            if (failed.load()) break;
            av_frame_make_writable(rgb);
            sws_scale(sws, frame->data, frame->linesize, 0, h, rgb->data, rgb->linesize);
            av_frame_unref(frame);
            FrameTask task;
            task.index = index++;
            task.w = w;
            task.h = h;
            task.rgb.assign(rgb->data[0], rgb->data[0] + (size_t)w * h * 3);
            save_queue.push(std::move(task));
        }
    }
    // flush the decoder so the last buffered frames are written too
    avcodec_send_packet(dec, nullptr);
    while (avcodec_receive_frame(dec, frame) == 0) {
        if (failed.load()) break;
        av_frame_make_writable(rgb);
        sws_scale(sws, frame->data, frame->linesize, 0, h, rgb->data, rgb->linesize);
        av_frame_unref(frame);
        FrameTask task;
        task.index = index++;
        task.w = w;
        task.h = h;
        task.rgb.assign(rgb->data[0], rgb->data[0] + (size_t)w * h * 3);
        save_queue.push(std::move(task));
    }
    save_queue.close();
    writer.join();

    av_packet_free(&pkt);
    av_frame_free(&rgb);
    av_frame_free(&frame);
    sws_freeContext(sws);
    avcodec_free_context(&dec);
    avformat_close_input(&fmt);

    if (failed.load()) {
        set_error(err, err_size, "cannot write extracted frames");
        return -1;
    }
    *frame_count = index;
    report(ctx, "EXTRACTING", 100, "Frames extracted", index, index);
    return index > 0 ? 0 : -1;
}

// ---------------------------------------------------------------- RIFE passes

struct RifeParams {
    std::string model_dir;
    std::string model_name;
    int factor = 2;
    int threads = 2;
    int gpu_id = 0;
    bool tta = false;
    bool uhd = false;
    bool is_v4 = false;
    bool is_v2 = false;
    bool fp16_arithmetic = false;
    bool streaming = false;
    bool speed_mode = false;
    int width = 0;
    int height = 0;
};

RifeParams rife_params_from(const RifeJobConfig* cfg) {
    RifeParams p;
    p.model_dir = cfg->model_dir ? cfg->model_dir : "";
    p.model_name = cfg->model_name ? cfg->model_name : "rife";
    p.factor = cfg->factor > 1 ? cfg->factor : 2;
    p.threads = cfg->threads > 0 ? cfg->threads : 2;
    p.gpu_id = cfg->gpu_id;
    p.tta = cfg->tta != 0;
    p.uhd = cfg->uhd != 0;
    p.fp16_arithmetic = cfg->fp16_arithmetic != 0;
    p.streaming = cfg->streaming != 0;
    p.speed_mode = cfg->speed_mode != 0;
    p.is_v4 = p.model_name.find("rife-v4") != std::string::npos;
    p.is_v2 = p.model_name.find("rife-v2") != std::string::npos ||
              p.model_name.find("rife-v3") != std::string::npos;
    return p;
}

// Interpolate `out_count` frames from `files`. `scale` = files.size()/out_count.
struct InterpTask {
    int index = 0;
    ncnn::Mat in0;
    ncnn::Mat in1;
    ncnn::Mat out;
    float timestep = 0.5f;
    bool inferred = false;
    std::string copy_path;
};

int interpolate_pass(RIFE& rife, const RifeParams& params,
                     const std::vector<std::string>& files, const std::string& out_dir,
                     int out_count, JobCtx& ctx, int64_t pass_done, int64_t pass_total,
                     char* err, int err_size) {
    const int count = (int)files.size();
    if (count < 2 || out_count <= 0) {
        set_error(err, err_size, "not enough frames to interpolate");
        return -1;
    }

    // Three-stage pipeline (load -> RIFE -> save) so the GPU never waits for
    // PNG decoding/encoding, like rife-ncnn-vulkan's own worker threads.
    BoundedQueue<InterpTask> load_queue(2);
    BoundedQueue<InterpTask> save_queue(2);
    std::atomic<int> failed{0};
    std::mutex error_mutex;
    std::string error_message;

    auto fail = [&](const std::string& message) {
        {
            std::lock_guard<std::mutex> lock(error_mutex);
            if (error_message.empty()) error_message = message;
        }
        failed.store(1);
        load_queue.close();
        save_queue.close();
    };

    std::thread loader([&] {
        const double scale = (double)count / (double)out_count;
        ncnn::Mat cached0, cached1;
        int index0 = -1;
        int index1 = -1;

        // RIFE expects interleaved packed RGB (elemsize 3, elempack 3), exactly
        // like rife-ncnn-vulkan's main.cpp - not the planar Mat from_pixels makes.
        auto load_mat = [](const std::string& path, ncnn::Mat& dst) -> bool {
            int w = 0, h = 0;
            std::vector<unsigned char> pixels;
            if (!load_rgb(path, &w, &h, &pixels)) return false;
            dst = ncnn::Mat(w, h, (size_t)3, 3);
            memcpy(dst.data, pixels.data(), (size_t)w * h * 3);
            return true;
        };

        for (int i = 0; i < out_count && !failed.load(); i++) {
            if (cancelled(ctx)) {
                fail("cancelled");
                break;
            }
            double fx = i * scale;
            int sx = (int)floor(fx);
            float timestep = (float)(fx - sx);
            if (sx < 0) {
                sx = 0;
                timestep = 0.f;
            }
            if (sx >= count - 1) {
                sx = count - 2;
                timestep = 1.f;
            }

            InterpTask task;
            task.index = i;
            task.timestep = timestep;

            if (timestep <= 0.0001f) {
                task.copy_path = files[sx];
            } else if (timestep >= 0.9999f) {
                task.copy_path = files[sx + 1];
            } else {
                if (index0 != sx) {
                    if (index1 == sx) {
                        cached0 = cached1;
                        index0 = sx;
                    } else if (!load_mat(files[sx], cached0)) {
                        fail("cannot read " + files[sx]);
                        break;
                    } else {
                        index0 = sx;
                    }
                }
                if (index1 != sx + 1) {
                    if (!load_mat(files[sx + 1], cached1)) {
                        fail("cannot read " + files[sx + 1]);
                        break;
                    }
                    index1 = sx + 1;
                }
                task.in0 = cached0;
                task.in1 = cached1;
            }
            load_queue.push(std::move(task));
        }
        load_queue.close();
    });

    std::thread saver([&] {
        InterpTask task;
        while (save_queue.pop(task)) {
            if (failed.load()) continue;
            const std::string path = join_path(out_dir, frame_name(task.index + 1));
            bool ok = false;
            if (!task.copy_path.empty()) {
                std::error_code ec;
                fs::copy_file(task.copy_path, path, fs::copy_options::overwrite_existing, ec);
                ok = !ec;
            } else if (task.inferred) {
                // already interleaved RGB
                ok = save_png(path, task.out.w, task.out.h,
                              (const unsigned char*)task.out.data);
            } else {
                ok = save_png(path, task.in0.w, task.in0.h,
                              (const unsigned char*)task.in0.data);
            }
            if (!ok) {
                fail("cannot write " + path);
                break;
            }

            const int64_t done = pass_done + task.index + 1;
            if (task.index == 0 || (task.index + 1) % 2 == 0 || done == pass_total) {
                int percent = pass_total > 0 ? (int)(done * 100 / pass_total) : 0;
                if (percent > 99 && done < pass_total) percent = 99;
                char msg[128];
                snprintf(msg, sizeof(msg), "Interpolating frame %lld/%lld",
                         (long long)done, (long long)pass_total);
                report(ctx, "INTERPOLATING", percent, msg, done, pass_total);
            }
        }
    });

    InterpTask task;
    while (load_queue.pop(task)) {
        if (failed.load()) break;
        if (!task.copy_path.empty()) {
            save_queue.push(std::move(task));
            continue;
        }
        ncnn::Mat out;
        out.create(task.in0.w, task.in0.h, (size_t)3, 3);
        // RIFE::process() dispatches to the Vulkan or CPU implementation and
        // handles v1/v2/v4 correctly (process_v4() has a broken CPU branch).
        const float ts = params.is_v4 ? task.timestep : 0.5f;
        if (rife.process(task.in0, task.in1, ts, out) != 0) {
            fail("RIFE inference failed on frame " + std::to_string(task.index + 1));
            break;
        }
        task.out = out;
        task.inferred = true;
        save_queue.push(std::move(task));
    }
    save_queue.close();
    loader.join();
    saver.join();

    if (failed.load()) {
        set_error(err, err_size, "%s",
                  error_message.empty() ? "interpolation failed" : error_message.c_str());
        return -1;
    }
    return 0;
}

int resize_frames(RIFE& rife, const std::string& dir, int outw, int outh,
                  JobCtx& ctx, const char* label, int percent) {
    std::vector<std::string> files = list_images(dir);
    const int64_t total = (int64_t)files.size();
    for (int64_t i = 0; i < total; i++) {
        if (cancelled(ctx)) return -1;
        int w = 0, h = 0;
        std::vector<unsigned char> pixels;
        if (!load_rgb(files[(size_t)i], &w, &h, &pixels)) return -1;
        if (w == outw && h == outh) continue;
        ncnn::Mat in(w, h, (size_t)3, 3);
        memcpy(in.data, pixels.data(), (size_t)w * h * 3);
        ncnn::Mat out;
        if (rife.resize_image(in, out, outw, outh) != 0) return -1;
        if (!save_png(files[(size_t)i], outw, outh, (const unsigned char*)out.data)) return -1;
        char msg[128];
        snprintf(msg, sizeof(msg), "%s (%lld/%lld)", label, (long long)(i + 1), (long long)total);
        report(ctx, "INTERPOLATING", percent, msg, i + 1, total);
    }
    return 0;
}

int interpolate_all(JobCtx& ctx, const RifeParams& params, const std::string& frames_dir,
                    const std::string& work_tmp, const std::string& work_out, int64_t frames,
                    char* err, int err_size) {
    // v4 models can produce any multiplier in one pass; older models only x2
    // passes, so 6x is rejected for them.
    const bool single_pass = params.is_v4;
    int passes = 0;
    if (single_pass) {
        passes = 1;
    } else {
        int f = params.factor;
        while (f > 1 && f % 2 == 0) {
            passes++;
            f /= 2;
        }
        if (f != 1) {
            set_error(err, err_size, "%dx interpolation requires RIFE 4.6", params.factor);
            return -1;
        }
    }

    const int64_t total_out = frames * params.factor;
    const int64_t total_work = single_pass ? total_out : (int64_t)frames * ((1 << (passes + 1)) - 2);
    int64_t done_work = 0;

    std::error_code ec;
    fs::remove_all(work_tmp, ec);
    fs::create_directories(work_tmp, ec);
    for (auto& entry : fs::directory_iterator(frames_dir, ec)) {
        if (!entry.is_regular_file()) continue;
        fs::copy_file(entry.path(), fs::path(work_tmp) / entry.path().filename(),
                      fs::copy_options::overwrite_existing, ec);
    }

    int gpu_id = params.gpu_id;
    if (gpu_id >= 0 && ncnn::get_gpu_count() <= 0) {
        LOGI("No Vulkan device detected, falling back to CPU");
        gpu_id = -1;
    }
    if (gpu_id >= 0) {
        const ncnn::VulkanDevice* dev = ncnn::get_gpu_device(gpu_id);
        const char* name = (dev && dev->info.device_name()) ? dev->info.device_name() : "unknown";
        LOGI("RIFE device: GPU %d (%s), threads=%d", gpu_id, name, params.threads);
    } else {
        LOGI("RIFE device: CPU, threads=%d", params.threads);
    }

    bool fp16a = params.fp16_arithmetic && gpu_id >= 0;
    if (fp16a) {
        const ncnn::VulkanDevice* dev = ncnn::get_gpu_device(gpu_id);
        if (!dev || !dev->info.support_fp16_arithmetic()) fp16a = false;
    }
    RIFE rife(gpu_id, params.tta, false, params.uhd, params.threads, params.is_v2,
              params.is_v4, fp16a);
    if (rife.load(params.model_dir) != 0) {
        set_error(err, err_size, "cannot load model %s", params.model_dir.c_str());
        return -1;
    }

    // Speed mode: interpolate at half resolution, then Lanczos-upscale the
    // result back to the source resolution before encoding.
    const bool speed_mode = params.speed_mode && params.width > 1 && params.height > 1;
    const int half_w = std::max(1, params.width / 2);
    const int half_h = std::max(1, params.height / 2);
    if (speed_mode) {
        LOGI("speed mode: interpolating at %dx%d, upscaling back to %dx%d",
             half_w, half_h, params.width, params.height);
        LOGI("speed mode resize: %s", rife.has_gpu_resize() ? "GPU" : "CPU");
        if (resize_frames(rife, work_tmp, half_w, half_h, ctx,
                          "Speed mode: downscaling", 0) != 0) {
            set_error(err, err_size, "speed mode downscale failed");
            return -1;
        }
    }

    for (int pass = 0; pass < passes; pass++) {
        std::vector<std::string> files = list_images(work_tmp);
        if (files.size() < 2) {
            set_error(err, err_size, "not enough frames after pass %d", pass + 1);
            return -1;
        }
        fs::remove_all(work_out, ec);
        fs::create_directories(work_out, ec);

        const int out_count = single_pass ? (int)(files.size() * params.factor)
                                          : (int)(files.size() * 2);
        if (interpolate_pass(rife, params, files, work_out, out_count, ctx, done_work,
                             total_work, err, err_size) != 0)
            return -1;
        done_work += out_count;

        fs::remove_all(work_tmp, ec);
        fs::rename(work_out, work_tmp, ec);
        if (ec) {
            set_error(err, err_size, "cannot rotate work dirs: %s", ec.message().c_str());
            return -1;
        }
    }

    if (speed_mode) {
        if (resize_frames(rife, work_tmp, params.width, params.height, ctx,
                          "Speed mode: upscaling", 100) != 0) {
            set_error(err, err_size, "speed mode upscale failed");
            return -1;
        }
    }

    report(ctx, "INTERPOLATING", 100, "Interpolation finished", total_work, total_work);
    (void)total_out;
    return 0;
}

// --------------------------------------------------------------------- encode

const char* encoder_for_codec(const char* codec) {
    if (!codec) return "libx264";
    if (!strcmp(codec, "h264")) return "libx264";
    if (!strcmp(codec, "hevc")) return "libx265";
    if (!strcmp(codec, "vp9")) return "libvpx-vp9";
    if (!strcmp(codec, "vp8")) return "libvpx";
    if (!strcmp(codec, "av1")) return "libaom-av1";
    // Lossless / mezzanine formats keep their native encoder.
    if (!strcmp(codec, "huffyuv") || !strcmp(codec, "rawvideo")) return "huffyuv";
    if (!strcmp(codec, "ffv1")) return "ffv1";
    if (!strcmp(codec, "utvideo")) return "utvideo";
    if (!strcmp(codec, "prores")) return "prores_ks";
    if (!strcmp(codec, "dnxhd")) return "dnxhd";
    // Everything else (mpeg4, mjpeg, mpeg2, wmv, theora, ...) goes through
    // libx264: the old native encoders are unreliable on FFmpeg 7.
    return "libx264";
}

bool encoder_supports_pix_fmt(const AVCodec* codec, AVPixelFormat fmt) {
    if (!codec->pix_fmts) return true;
    for (int i = 0; codec->pix_fmts[i] != AV_PIX_FMT_NONE; i++)
        if (codec->pix_fmts[i] == fmt) return true;
    return false;
}

AVPixelFormat choose_pix_fmt(const AVCodec* codec, AVPixelFormat source) {
    if (source != AV_PIX_FMT_NONE && encoder_supports_pix_fmt(codec, source)) return source;
    const AVPixelFormat preferred[] = {AV_PIX_FMT_YUV420P, AV_PIX_FMT_YUV444P,
                                       AV_PIX_FMT_RGB24, AV_PIX_FMT_NONE};
    for (int i = 0; preferred[i] != AV_PIX_FMT_NONE; i++)
        if (encoder_supports_pix_fmt(codec, preferred[i])) return preferred[i];
    return codec->pix_fmts ? codec->pix_fmts[0] : AV_PIX_FMT_YUV420P;
}

int encode_video(JobCtx& ctx, const std::string& frames_dir, const VideoMeta& meta,
                 int factor, int crf, int threads, const std::string& output,
                 int64_t* encoded_frames, char* err, int err_size) {
    std::vector<std::string> files = list_images(frames_dir);
    if (files.empty()) {
        set_error(err, err_size, "no frames to encode");
        return -1;
    }

    const AVCodec* codec = avcodec_find_encoder_by_name(encoder_for_codec(meta.video_codec));
    if (!codec) codec = avcodec_find_encoder_by_name("libx264");
    if (!codec) codec = avcodec_find_encoder(AV_CODEC_ID_MPEG4);
    if (!codec) {
        set_error(err, err_size, "no video encoder available");
        return -1;
    }
    LOGI("encoder: %s", codec->name);

    AVCodecContext* enc = avcodec_alloc_context3(codec);
    enc->width = meta.width & ~1;
    enc->height = meta.height & ~1;
    if (enc->width <= 0 || enc->height <= 0) {
        enc->width = meta.width;
        enc->height = meta.height;
    }
    const int fps_num = (meta.fps_num > 0 ? meta.fps_num : 30) * factor;
    const int fps_den = meta.fps_den > 0 ? meta.fps_den : 1;
    enc->time_base = (AVRational){fps_den, fps_num};
    enc->framerate = (AVRational){fps_num, fps_den};
    enc->gop_size = 12;
    enc->max_b_frames = 2;
    enc->thread_count = 0; // let the encoder use all cores like the FFmpeg CLI

    AVPixelFormat source_fmt = AV_PIX_FMT_NONE;
    {
        // First PNG gives the real frame size; use probed fmt as a hint.
        int w = 0, h = 0;
        std::vector<unsigned char> px;
        if (load_rgb(files[0], &w, &h, &px)) {
            if (enc->width > w) enc->width = w;
            if (enc->height > h) enc->height = h;
            enc->width &= ~1;
            enc->height &= ~1;
        }
    }
    enc->pix_fmt = choose_pix_fmt(codec, source_fmt);
    if (enc->pix_fmt == AV_PIX_FMT_RGB24) {
        // Fine, sws will convert RGB->RGB.
    }

    // Quality knobs, mirroring the Termux script's CRF choices.
    const AVOption* crf_opt = av_opt_find(enc->priv_data, "crf", nullptr, 0, 0);
    if (crf_opt) {
        char value[16];
        snprintf(value, sizeof(value), "%d", std::max(0, std::min(crf, 51)));
        av_opt_set(enc->priv_data, "crf", value, 0);
        if (!strcmp(codec->name, "libaom-av1") || !strncmp(codec->name, "libvpx", 6))
            av_opt_set(enc->priv_data, "b", "0", 0);
    } else {
        enc->bit_rate = 8 * 1000 * 1000;
    }
    if (!strcmp(codec->name, "libx264") || !strcmp(codec->name, "libx265"))
        av_opt_set(enc->priv_data, "preset", "medium", 0);
    if (!strcmp(codec->name, "libx265") && enc->pix_fmt == AV_PIX_FMT_YUV420P10LE)
        av_opt_set(enc->priv_data, "profile", "main10", 0);

    // Container wants the extradata out of band; must be set before opening.
    enc->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;

    int ret = avcodec_open2(enc, codec, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot open encoder %s: %s", codec->name,
                  ffmpeg_error(ret).c_str());
        avcodec_free_context(&enc);
        return -1;
    }

    AVFormatContext* ofmt = nullptr;
    ret = avformat_alloc_output_context2(&ofmt, nullptr, nullptr, output.c_str());
    if (ret < 0 || !ofmt) {
        set_error(err, err_size, "cannot create output: %s", ffmpeg_error(ret).c_str());
        avcodec_free_context(&enc);
        return -1;
    }
    AVStream* ost = avformat_new_stream(ofmt, nullptr);
    ost->time_base = enc->time_base;
    avcodec_parameters_from_context(ost->codecpar, enc);

    if (!(ofmt->oformat->flags & AVFMT_NOFILE)) {
        ret = avio_open(&ofmt->pb, output.c_str(), AVIO_FLAG_WRITE);
        if (ret < 0) {
            set_error(err, err_size, "cannot open output %s: %s", output.c_str(),
                      ffmpeg_error(ret).c_str());
            avformat_free_context(ofmt);
            avcodec_free_context(&enc);
            return -1;
        }
    }
    ret = avformat_write_header(ofmt, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot write header: %s", ffmpeg_error(ret).c_str());
        if (ofmt->pb) avio_closep(&ofmt->pb);
        avformat_free_context(ofmt);
        avcodec_free_context(&enc);
        return -1;
    }

    AVFrame* frame = av_frame_alloc();
    frame->format = enc->pix_fmt;
    frame->width = enc->width;
    frame->height = enc->height;
    av_frame_get_buffer(frame, 0);

    SwsContext* sws = sws_getContext(enc->width, enc->height, AV_PIX_FMT_RGB24,
                                    enc->width, enc->height, enc->pix_fmt,
                                    SWS_BILINEAR, nullptr, nullptr, nullptr);

    AVPacket* pkt = av_packet_alloc();
    int64_t written = 0;
    const int64_t total = (int64_t)files.size();
    bool failed = false;

    auto write_packets = [&]() -> int {
        while (true) {
            int r = avcodec_receive_packet(enc, pkt);
            if (r == AVERROR(EAGAIN) || r == AVERROR_EOF) return 0;
            if (r < 0) return -1;
            av_packet_rescale_ts(pkt, enc->time_base, ost->time_base);
            pkt->stream_index = ost->index;
            r = av_interleaved_write_frame(ofmt, pkt);
            av_packet_unref(pkt);
            if (r < 0) return -1;
        }
    };

    for (size_t i = 0; i < files.size() && !failed; i++) {
        if (cancelled(ctx)) {
            set_error(err, err_size, "cancelled");
            failed = true;
            break;
        }
        int w = 0, h = 0;
        std::vector<unsigned char> pixels;
        if (!load_rgb(files[i], &w, &h, &pixels)) {
            set_error(err, err_size, "cannot read %s", files[i].c_str());
            failed = true;
            break;
        }
        if (w != enc->width || h != enc->height) {
            // keep the pipeline robust when a frame does not match the comp
            av_frame_unref(frame);
            frame = av_frame_alloc();
            frame->format = enc->pix_fmt;
            frame->width = w & ~1;
            frame->height = h & ~1;
            av_frame_get_buffer(frame, 0);
            if (sws) sws_freeContext(sws);
            sws = sws_getContext(w, h, AV_PIX_FMT_RGB24, frame->width, frame->height,
                                enc->pix_fmt, SWS_BILINEAR, nullptr, nullptr, nullptr);
        }
        av_frame_make_writable(frame);
        const uint8_t* src[1] = {pixels.data()};
        int src_linesize[1] = {w * 3};
        sws_scale(sws, src, src_linesize, 0, h, frame->data, frame->linesize);
        frame->pts = written++;
        ret = avcodec_send_frame(enc, frame);
        if (ret < 0) {
            set_error(err, err_size, "encode failed: %s", ffmpeg_error(ret).c_str());
            failed = true;
            break;
        }
        if (write_packets() != 0) {
            set_error(err, err_size, "cannot write encoded video");
            failed = true;
            break;
        }
        if ((i + 1) % 4 == 0 || i + 1 == files.size()) {
            int percent = total > 0 ? (int)((int64_t)(i + 1) * 100 / total) : 0;
            if (percent > 99 && i + 1 < files.size()) percent = 99;
            char msg[128];
            snprintf(msg, sizeof(msg), "Encoding frame %lld/%lld", (long long)(i + 1),
                     (long long)total);
            report(ctx, "ENCODING", percent, msg, (int64_t)(i + 1), total);
        }
    }

    if (!failed) {
        avcodec_send_frame(enc, nullptr);
        if (write_packets() != 0) failed = true;
    }
    if (!failed) av_write_trailer(ofmt);

    if (sws) sws_freeContext(sws);
    av_packet_free(&pkt);
    av_frame_free(&frame);
    if (ofmt->pb) avio_closep(&ofmt->pb);
    avformat_free_context(ofmt);
    avcodec_free_context(&enc);

    if (failed) return -1;
    *encoded_frames = written;
    report(ctx, "ENCODING", 100, "Video encoded", written, written);
    return 0;
}

// ------------------------------------------------------------------ streaming

// Decode -> RIFE -> encode in one pass, without PNG intermediates. RIFE 4.x
// supports arbitrary timesteps, so every output frame can be produced directly
// from its two source neighbours.
int run_streaming(JobCtx& ctx, const RifeParams& params, const std::string& input,
                  const std::string& output, const VideoMeta& meta, int factor, int crf,
                  int64_t* output_frames, char* err, int err_size) {
    AVFormatContext* ifmt = nullptr;
    if (open_input(input.c_str(), &ifmt, err, err_size) != 0) return -1;

    int vst = av_find_best_stream(ifmt, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    if (vst < 0) {
        set_error(err, err_size, "no video stream");
        avformat_close_input(&ifmt);
        return -1;
    }
    const AVCodec* decoder = avcodec_find_decoder(ifmt->streams[vst]->codecpar->codec_id);
    if (!decoder) {
        set_error(err, err_size, "no decoder for %s",
                  avcodec_get_name(ifmt->streams[vst]->codecpar->codec_id));
        avformat_close_input(&ifmt);
        return -1;
    }
    AVCodecContext* dec = avcodec_alloc_context3(decoder);
    avcodec_parameters_to_context(dec, ifmt->streams[vst]->codecpar);
    dec->thread_count = 0;
    int ret = avcodec_open2(dec, decoder, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot open decoder: %s", ffmpeg_error(ret).c_str());
        avcodec_free_context(&dec);
        avformat_close_input(&ifmt);
        return -1;
    }
    const int proc_w = params.speed_mode ? std::max(1, dec->width / 2) : dec->width;
    const int proc_h = params.speed_mode ? std::max(1, dec->height / 2) : dec->height;
    SwsContext* dec_sws = sws_getContext(dec->width, dec->height, dec->pix_fmt, proc_w,
                                        proc_h, AV_PIX_FMT_RGB24,
                                        params.speed_mode ? SWS_AREA : SWS_BILINEAR,
                                        nullptr, nullptr, nullptr);
    if (!dec_sws) {
        set_error(err, err_size, "cannot create decoder scaler");
        avcodec_free_context(&dec);
        avformat_close_input(&ifmt);
        return -1;
    }

    int result = -1;
    {
        // ---- RIFE
        int gpu_id = params.gpu_id;
        if (gpu_id >= 0 && ncnn::get_gpu_count() <= 0) gpu_id = -1;
        bool fp16a = params.fp16_arithmetic && gpu_id >= 0;
        if (fp16a) {
            const ncnn::VulkanDevice* dev = ncnn::get_gpu_device(gpu_id);
            if (!dev || !dev->info.support_fp16_arithmetic()) fp16a = false;
        }
        RIFE rife(gpu_id, params.tta, false, params.uhd, params.threads, params.is_v2,
                  params.is_v4, fp16a);
        if (rife.load(params.model_dir) != 0) {
            set_error(err, err_size, "cannot load model %s", params.model_dir.c_str());
            sws_freeContext(dec_sws);
            avcodec_free_context(&dec);
            avformat_close_input(&ifmt);
            return -1;
        }
        if (params.speed_mode)
            LOGI("speed mode resize: %s", rife.has_gpu_resize() ? "GPU" : "CPU");

        // ---- encoder (same settings as the file based path)
        const AVCodec* codec = avcodec_find_encoder_by_name(encoder_for_codec(meta.video_codec));
        if (!codec) codec = avcodec_find_encoder_by_name("libx264");
        if (!codec) codec = avcodec_find_encoder(AV_CODEC_ID_MPEG4);
        if (!codec) {
            set_error(err, err_size, "no video encoder available");
            sws_freeContext(dec_sws);
            avcodec_free_context(&dec);
            avformat_close_input(&ifmt);
            return -1;
        }
        LOGI("encoder: %s", codec->name);

        AVCodecContext* enc = avcodec_alloc_context3(codec);
        enc->width = dec->width & ~1;
        enc->height = dec->height & ~1;
        if (enc->width <= 0 || enc->height <= 0) {
            enc->width = dec->width;
            enc->height = dec->height;
        }
        const int fps_num = (meta.fps_num > 0 ? meta.fps_num : 30) * factor;
        const int fps_den = meta.fps_den > 0 ? meta.fps_den : 1;
        enc->time_base = (AVRational){fps_den, fps_num};
        enc->framerate = (AVRational){fps_num, fps_den};
        enc->gop_size = 12;
        enc->max_b_frames = 2;
        enc->thread_count = 0;
        enc->pix_fmt = choose_pix_fmt(codec, AV_PIX_FMT_NONE);

        const AVOption* crf_opt = av_opt_find(enc->priv_data, "crf", nullptr, 0, 0);
        if (crf_opt) {
            char value[16];
            snprintf(value, sizeof(value), "%d", std::max(0, std::min(crf, 51)));
            av_opt_set(enc->priv_data, "crf", value, 0);
            if (!strcmp(codec->name, "libaom-av1") || !strncmp(codec->name, "libvpx", 6))
                av_opt_set(enc->priv_data, "b", "0", 0);
        } else {
            enc->bit_rate = 8 * 1000 * 1000;
        }
        if (!strcmp(codec->name, "libx264") || !strcmp(codec->name, "libx265"))
            av_opt_set(enc->priv_data, "preset", "medium", 0);
        enc->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;

        ret = avcodec_open2(enc, codec, nullptr);
        if (ret >= 0) {
            LOGI("encoder: %s %dx%d fps=%d/%d pix_fmt=%s threads=%d",
                 codec->name, enc->width, enc->height, fps_num, fps_den,
                 av_get_pix_fmt_name(enc->pix_fmt), enc->thread_count);
        }
        if (ret < 0) {
            set_error(err, err_size, "cannot open encoder %s: %s", codec->name,
                      ffmpeg_error(ret).c_str());
            avcodec_free_context(&enc);
            sws_freeContext(dec_sws);
            avcodec_free_context(&dec);
            avformat_close_input(&ifmt);
            return -1;
        }

        AVFormatContext* ofmt = nullptr;
        ret = avformat_alloc_output_context2(&ofmt, nullptr, nullptr, output.c_str());
        if (ret < 0 || !ofmt) {
            set_error(err, err_size, "cannot create output: %s", ffmpeg_error(ret).c_str());
            avcodec_free_context(&enc);
            sws_freeContext(dec_sws);
            avcodec_free_context(&dec);
            avformat_close_input(&ifmt);
            return -1;
        }
        AVStream* ost = avformat_new_stream(ofmt, nullptr);
        ost->time_base = enc->time_base;
        avcodec_parameters_from_context(ost->codecpar, enc);
        if (!(ofmt->oformat->flags & AVFMT_NOFILE)) {
            ret = avio_open(&ofmt->pb, output.c_str(), AVIO_FLAG_WRITE);
            if (ret < 0) {
                set_error(err, err_size, "cannot open output %s: %s", output.c_str(),
                          ffmpeg_error(ret).c_str());
                avformat_free_context(ofmt);
                avcodec_free_context(&enc);
                sws_freeContext(dec_sws);
                avcodec_free_context(&dec);
                avformat_close_input(&ifmt);
                return -1;
            }
        }
        ret = avformat_write_header(ofmt, nullptr);
        if (ret < 0) {
            set_error(err, err_size, "cannot write header: %s", ffmpeg_error(ret).c_str());
            if (ofmt->pb) avio_closep(&ofmt->pb);
            avformat_free_context(ofmt);
            avcodec_free_context(&enc);
            sws_freeContext(dec_sws);
            avcodec_free_context(&dec);
            avformat_close_input(&ifmt);
            return -1;
        }

        AVFrame* enc_frame = av_frame_alloc();
        enc_frame->format = enc->pix_fmt;
        enc_frame->width = enc->width;
        enc_frame->height = enc->height;
        av_frame_get_buffer(enc_frame, 0);
        AVPacket* pkt = av_packet_alloc();
        SwsContext* enc_sws = nullptr;
        int enc_sws_w = 0;
        int enc_sws_h = 0;

        auto clock_now = [] {
            return std::chrono::duration_cast<std::chrono::nanoseconds>(
                       std::chrono::steady_clock::now().time_since_epoch())
                .count();
        };
        const int64_t job_start = clock_now();
        int64_t rife_ns = 0;
        int64_t encode_ns = 0;
        int64_t resize_ns = 0;

        auto write_packets = [&]() -> int {
            while (true) {
                int r = avcodec_receive_packet(enc, pkt);
                if (r == AVERROR(EAGAIN) || r == AVERROR_EOF) return 0;
                if (r < 0) return -1;
                av_packet_rescale_ts(pkt, enc->time_base, ost->time_base);
                pkt->stream_index = ost->index;
                r = av_interleaved_write_frame(ofmt, pkt);
                av_packet_unref(pkt);
                if (r < 0) return -1;
            }
        };

        // ---- decode on a worker thread
        std::atomic<int> reader_stop{0};
        BoundedQueue<ncnn::Mat> frame_queue(2);
        std::thread reader([&] {
            AVFrame* f = av_frame_alloc();
            AVPacket* p = av_packet_alloc();
            std::vector<unsigned char> rgb((size_t)proc_w * proc_h * 3);
            uint8_t* rgb_data[1] = {rgb.data()};
            int rgb_linesize[1] = {proc_w * 3};
            auto push_frame = [&]() {
                sws_scale(dec_sws, f->data, f->linesize, 0, dec->height, rgb_data,
                          rgb_linesize);
                ncnn::Mat m(proc_w, proc_h, (size_t)3, 3);
                memcpy(m.data, rgb.data(), rgb.size());
                frame_queue.push(std::move(m));
            };
            while (!reader_stop.load()) {
                int r = av_read_frame(ifmt, p);
                if (r == AVERROR_EOF) break;
                if (r < 0) break;
                if (p->stream_index == vst) {
                    r = avcodec_send_packet(dec, p);
                    if (r < 0 && r != AVERROR(EAGAIN)) {
                        av_packet_unref(p);
                        break;
                    }
                    while (avcodec_receive_frame(dec, f) == 0) {
                        push_frame();
                        av_frame_unref(f);
                    }
                }
                av_packet_unref(p);
            }
            if (!reader_stop.load()) {
                avcodec_send_packet(dec, nullptr);
                while (avcodec_receive_frame(dec, f) == 0) {
                    push_frame();
                    av_frame_unref(f);
                }
            }
            av_packet_free(&p);
            av_frame_free(&f);
            frame_queue.close();
        });
        struct ReaderGuard {
            std::thread& thread;
            BoundedQueue<ncnn::Mat>& queue;
            std::atomic<int>& stop;
            ~ReaderGuard() {
                stop.store(1);
                queue.close();
                if (thread.joinable()) thread.join();
            }
        } reader_guard{reader, frame_queue, reader_stop};

        // ---- main loop
        int64_t total_out = 0;
        if (meta.duration_ms > 0 && meta.fps_num > 0 && meta.fps_den > 0)
            total_out = (int64_t)llround(meta.duration_ms / 1000.0 * meta.fps_num /
                                        meta.fps_den) * factor;
        int64_t out_index = 0;
        int last_percent = -1;
        bool failed = false;
        ncnn::Mat prev;
        ncnn::Mat cur;

        auto push_output = [&](const ncnn::Mat& image_in) -> int {
            ncnn::Mat upscaled;
            const ncnn::Mat* image = &image_in;
            if (params.speed_mode) {
                const int64_t resize_start = clock_now();
                if (rife.resize_image(image_in, upscaled, enc->width, enc->height) != 0)
                    return -1;
                resize_ns += clock_now() - resize_start;
                image = &upscaled;
            }
            if (!enc_sws || enc_sws_w != image->w || enc_sws_h != image->h) {
                if (enc_sws) sws_freeContext(enc_sws);
                enc_sws = sws_getContext(image->w, image->h, AV_PIX_FMT_RGB24, enc->width,
                                        enc->height, enc->pix_fmt, SWS_BILINEAR, nullptr,
                                        nullptr, nullptr);
                enc_sws_w = image->w;
                enc_sws_h = image->h;
            }
            if (!enc_sws) return -1;
            av_frame_make_writable(enc_frame);
            const uint8_t* src[1] = {(const uint8_t*)image->data};
            int linesize[1] = {image->w * 3};
            sws_scale(enc_sws, src, linesize, 0, image->h, enc_frame->data,
                      enc_frame->linesize);
            enc_frame->pts = out_index++;
            int r = avcodec_send_frame(enc, enc_frame);
            if (r < 0) return -1;
            return write_packets();
        };

        if (!frame_queue.pop(prev)) {
            set_error(err, err_size, "no frames decoded");
            failed = true;
        }

        while (!failed && frame_queue.pop(cur)) {
            if (cancelled(ctx)) {
                set_error(err, err_size, "cancelled");
                failed = true;
                break;
            }
            for (int j = 0; j < factor && !failed; j++) {
                if (j == 0) {
                    const int64_t enc_start = clock_now();
                    if (push_output(prev) != 0) failed = true;
                    encode_ns += clock_now() - enc_start;
                    continue;
                }
                ncnn::Mat out;
                out.create(prev.w, prev.h, (size_t)3, 3);
                const int64_t rife_start = clock_now();
                const int ret = rife.process(prev, cur, (float)j / factor, out);
                rife_ns += clock_now() - rife_start;
                if (ret != 0) {
                    set_error(err, err_size, "RIFE inference failed");
                    failed = true;
                    break;
                }
                const int64_t enc_start = clock_now();
                if (push_output(out) != 0) failed = true;
                encode_ns += clock_now() - enc_start;
            }
            prev = cur;

            int percent = total_out > 0 ? (int)(out_index * 100 / total_out) : 0;
            if (percent > 99) percent = 99;
            if (percent != last_percent) {
                last_percent = percent;
                char msg[128];
                snprintf(msg, sizeof(msg), "Interpolating frame %lld/%lld",
                         (long long)out_index, (long long)total_out);
                report(ctx, "INTERPOLATING", percent, msg, out_index, total_out);
            }
        }

        // keep the same frame count as the file based workflow: N * factor
        if (!failed) {
            for (int j = 0; j < factor; j++) {
                if (j > 0 && cancelled(ctx)) {
                    set_error(err, err_size, "cancelled");
                    failed = true;
                    break;
                }
                if (push_output(prev) != 0) {
                    failed = true;
                    break;
                }
            }
        }

        reader_stop.store(1);
        frame_queue.close();
        reader_guard.stop.store(1);
        frame_queue.close();
        if (reader.joinable()) reader.join();

        if (!failed) {
            avcodec_send_frame(enc, nullptr);
            if (write_packets() != 0) {
                set_error(err, err_size, "mux failed while flushing");
                failed = true;
            }
        }
        if (!failed) av_write_trailer(ofmt);

        if (enc_sws) sws_freeContext(enc_sws);
        av_packet_free(&pkt);
        av_frame_free(&enc_frame);
        if (ofmt->pb) avio_closep(&ofmt->pb);
        avformat_free_context(ofmt);
        avcodec_free_context(&enc);

        if (!failed) {
            const double total_s = (clock_now() - job_start) / 1e9;
            const double rife_s = rife_ns / 1e9;
            const double encode_s = encode_ns / 1e9;
            const double resize_s = resize_ns / 1e9;
            LOGI("timing: total=%.2fs rife=%.2fs encode=%.2fs other=%.2fs frames=%lld "
                 "rife_avg=%.1fms encode_avg=%.1fms fps=%.2f resize=%.2fs",
                 total_s, rife_s, encode_s, total_s - rife_s - encode_s,
                 (long long)out_index,
                 out_index ? rife_s * 1000.0 / out_index : 0.0,
                 out_index ? encode_s * 1000.0 / out_index : 0.0,
                 total_s > 0 ? out_index / total_s : 0.0,
                 resize_s);
            *output_frames = out_index;
            report(ctx, "ENCODING", 100, "Video encoded", out_index, out_index);
            result = 0;
        }
    }

    sws_freeContext(dec_sws);
    avcodec_free_context(&dec);
    avformat_close_input(&ifmt);
    return result;
}

// ------------------------------------------------------------------------ mux

int remux_with_audio(JobCtx& ctx, const std::string& video_path, const std::string& original,
                     const std::string& output, char* err, int err_size) {
    AVFormatContext* vfmt = nullptr;
    AVFormatContext* afmt = nullptr;
    AVFormatContext* ofmt = nullptr;
    int ret = avformat_open_input(&vfmt, video_path.c_str(), nullptr, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot open encoded video: %s", ffmpeg_error(ret).c_str());
        return -1;
    }
    avformat_find_stream_info(vfmt, nullptr);
    ret = avformat_open_input(&afmt, original.c_str(), nullptr, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot open original audio: %s", ffmpeg_error(ret).c_str());
        avformat_close_input(&vfmt);
        return -1;
    }
    avformat_find_stream_info(afmt, nullptr);

    ret = avformat_alloc_output_context2(&ofmt, nullptr, nullptr, output.c_str());
    if (ret < 0 || !ofmt) {
        set_error(err, err_size, "cannot create mux output");
        avformat_close_input(&vfmt);
        avformat_close_input(&afmt);
        return -1;
    }

    const int vst = av_find_best_stream(vfmt, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    const int ast = av_find_best_stream(afmt, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (vst < 0 || ast < 0) {
        set_error(err, err_size, "cannot find streams to mux");
        avformat_free_context(ofmt);
        avformat_close_input(&vfmt);
        avformat_close_input(&afmt);
        return -1;
    }

    AVStream* ost_v = avformat_new_stream(ofmt, nullptr);
    avcodec_parameters_copy(ost_v->codecpar, vfmt->streams[vst]->codecpar);
    ost_v->codecpar->codec_tag = 0;
    AVStream* ost_a = avformat_new_stream(ofmt, nullptr);
    avcodec_parameters_copy(ost_a->codecpar, afmt->streams[ast]->codecpar);
    ost_a->codecpar->codec_tag = 0;

    if (!(ofmt->oformat->flags & AVFMT_NOFILE)) {
        ret = avio_open(&ofmt->pb, output.c_str(), AVIO_FLAG_WRITE);
        if (ret < 0) {
            set_error(err, err_size, "cannot open output %s: %s", output.c_str(),
                      ffmpeg_error(ret).c_str());
            avformat_free_context(ofmt);
            avformat_close_input(&vfmt);
            avformat_close_input(&afmt);
            return -1;
        }
    }
    ret = avformat_write_header(ofmt, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot write mux header: %s", ffmpeg_error(ret).c_str());
        if (ofmt->pb) avio_closep(&ofmt->pb);
        avformat_free_context(ofmt);
        avformat_close_input(&vfmt);
        avformat_close_input(&afmt);
        return -1;
    }

    AVPacket* pkt_v = av_packet_alloc();
    AVPacket* pkt_a = av_packet_alloc();
    AVPacket* pending_v = av_packet_alloc();
    AVPacket* pending_a = av_packet_alloc();
    bool have_v = false, have_a = false, done_v = false, done_a = false;
    bool failed = false;
    int64_t v_count = 0, a_count = 0;

    auto read_packet = [&](AVFormatContext* fmt, int stream, AVPacket* pkt, AVStream* ost,
                          bool* have, bool* done) {
        if (*have || *done) return;
        while (av_read_frame(fmt, pkt) >= 0) {
            if (pkt->stream_index != stream) {
                av_packet_unref(pkt);
                continue;
            }
            av_packet_rescale_ts(pkt, fmt->streams[stream]->time_base, ost->time_base);
            pkt->stream_index = ost->index;
            *have = true;
            return;
        }
        *done = true;
    };

    while (!failed && (!done_v || !done_a)) {
        read_packet(vfmt, vst, pending_v, ost_v, &have_v, &done_v);
        read_packet(afmt, ast, pending_a, ost_a, &have_a, &done_a);

        const bool write_v = have_v && (!have_a || pending_v->dts <= pending_a->dts);
        if (write_v) {
            ret = av_interleaved_write_frame(ofmt, pending_v);
            av_packet_unref(pending_v);
            have_v = false;
            v_count++;
        } else if (have_a) {
            ret = av_interleaved_write_frame(ofmt, pending_a);
            av_packet_unref(pending_a);
            have_a = false;
            a_count++;
        } else {
            break;
        }
        if (ret < 0) failed = true;
        if ((v_count + a_count) % 16 == 0) {
            char msg[96];
            snprintf(msg, sizeof(msg), "Muxing audio (%lld video, %lld audio)",
                     (long long)v_count, (long long)a_count);
            report(ctx, "MUXING", 50, msg, v_count + a_count, 0);
        }
    }

    if (!failed) {
        av_write_trailer(ofmt);
        report(ctx, "MUXING", 100, "Audio muxed", 0, 0);
    }

    av_packet_free(&pkt_v);
    av_packet_free(&pkt_a);
    av_packet_free(&pending_v);
    av_packet_free(&pending_a);
    if (ofmt->pb) avio_closep(&ofmt->pb);
    avformat_free_context(ofmt);
    avformat_close_input(&vfmt);
    avformat_close_input(&afmt);
    return failed ? -1 : 0;
}


} // namespace

// ------------------------------------------------------------------ public API

extern "C" int rife_probe_video(const char* path, RifeVideoInfo* out, char* err, int err_size) {
    if (!path || !out) return -1;
    av_log_set_level(AV_LOG_ERROR);
    return probe_impl(path, out, err, err_size);
}

namespace {

// Reusable decode session for the timeline preview: frames are decoded forward
// instead of seeking and re-decoding from the start for every playhead move.
struct PreviewSession {
    AVFormatContext* fmt = nullptr;
    AVCodecContext* dec = nullptr;
    AVFrame* frame = nullptr;
    AVFrame* best = nullptr;
    AVFrame* next = nullptr;
    AVPacket* pkt = nullptr;
    SwsContext* sws = nullptr;
    int sws_src_w = 0, sws_src_h = 0, sws_src_fmt = -1, sws_dst_w = 0, sws_dst_h = 0;
    int vst = -1;
    AVRational tb{1, 1000};
    double fps = 30.0;
    int64_t best_ms = -1;
    int64_t next_ms = -1;
    bool have_best = false;
    bool have_next = false;
    bool eof = false;
    bool draining = false;

#ifdef __ANDROID__
    AVCodecContext* hw_dec = nullptr;
    AVFrame* hw_best = nullptr;
    int64_t hw_last_ms = -1;
    bool hw_rendered = false;
    bool hw_eof = false;
    bool hw_draining = false;
#endif
};

std::mutex g_preview_mutex;
std::map<int64_t, PreviewSession*> g_preview_sessions;
int64_t g_preview_next = 1;

void preview_free_hw(PreviewSession* s) {
#ifdef __ANDROID__
    if (s->hw_best) {
        if (s->hw_best->format == AV_PIX_FMT_MEDIACODEC && s->hw_best->data[3])
            av_mediacodec_release_buffer((AVMediaCodecBuffer*)s->hw_best->data[3], 0);
        av_frame_free(&s->hw_best);
    }
    if (s->hw_dec) {
        av_mediacodec_default_free(s->hw_dec);
        avcodec_free_context(&s->hw_dec);
    }
    s->hw_last_ms = -1;
    s->hw_rendered = false;
    s->hw_eof = false;
    s->hw_draining = false;
#endif
}

void preview_free(PreviewSession* s) {
    if (!s) return;
    preview_free_hw(s);
    if (s->sws) sws_freeContext(s->sws);
    av_packet_free(&s->pkt);
    av_frame_free(&s->best);
    av_frame_free(&s->next);
    av_frame_free(&s->frame);
    avcodec_free_context(&s->dec);
    if (s->fmt) avformat_close_input(&s->fmt);
    delete s;
}

// av_frame_move_ref() requires the destination to be empty: it does not free
// an existing frame, it overwrites it. Missing this unref leaked one decoded
// frame per decoded picture, which made long scrubbing sessions consume GBs.
static inline void preview_move_frame(AVFrame* dst, AVFrame* src) {
    av_frame_unref(dst);
    av_frame_move_ref(dst, src);
}

void preview_seek(PreviewSession* s, int64_t time_ms) {
    const int64_t ts = av_rescale_q(time_ms, AVRational{1, 1000}, s->tb);
    if (av_seek_frame(s->fmt, s->vst, ts, AVSEEK_FLAG_BACKWARD) < 0)
        av_seek_frame(s->fmt, s->vst, 0, AVSEEK_FLAG_BACKWARD);
    avcodec_flush_buffers(s->dec);
    av_frame_unref(s->best);
    av_frame_unref(s->next);
    s->have_best = false;
    s->have_next = false;
    s->best_ms = -1;
    s->next_ms = -1;
    s->eof = false;
    s->draining = false;
}

int preview_read(PreviewSession* s, int64_t time_ms, int max_w, int max_h,
                 unsigned char* out_rgba, int out_size, int* out_w, int* out_h) {
    *out_w = 0;
    *out_h = 0;

    // Seek backwards or far forwards; small forward steps just decode ahead.
    if (!s->have_best || time_ms < s->best_ms || time_ms > s->best_ms + 1500)
        preview_seek(s, time_ms);

    const int64_t frame_dur_ms =
        (int64_t)llround(1000.0 / (s->fps > 0.5 ? s->fps : 30.0));
    const int64_t half_frame = std::max<int64_t>(1, frame_dur_ms / 2);

    // The frame decoded during the previous call belongs to this playhead:
    // promote it instead of decoding the same picture twice.
    if (s->have_next && time_ms + half_frame >= s->next_ms) {
        preview_move_frame(s->best, s->next);
        s->best_ms = s->next_ms;
        s->have_best = true;
        s->have_next = false;
        s->next_ms = -1;
    }

    // Decode until the first frame *after* the playhead is known, then keep it
    // for the next call. This avoids dropping frames when a source timestamp
    // rounds slightly past the requested time (the old path re-showed the
    // previous frame and skipped the next one, which looked like judder).
    while (!s->eof) {
        if (s->have_next && s->next_ms > time_ms + half_frame) break;

        int ret = avcodec_receive_frame(s->dec, s->frame);
        if (ret == 0) {
            int64_t pts = s->frame->pts != AV_NOPTS_VALUE ? s->frame->pts
                                                         : s->frame->best_effort_timestamp;
            const int64_t ms = pts != AV_NOPTS_VALUE
                                   ? av_rescale_q(pts, s->tb, AVRational{1, 1000})
                                   : time_ms;
            if (ms <= time_ms + half_frame) {
                preview_move_frame(s->best, s->frame);
                s->best_ms = ms;
                s->have_best = true;
                if (s->have_next && s->next_ms <= ms) {
                    av_frame_unref(s->next);
                    s->have_next = false;
                    s->next_ms = -1;
                }
            } else {
                preview_move_frame(s->next, s->frame);
                s->next_ms = ms;
                s->have_next = true;
                break;
            }
            continue;
        }
        if (ret == AVERROR(EAGAIN)) {
            int r = av_read_frame(s->fmt, s->pkt);
            if (r < 0) {
                // Flush the decoder: with frame threading the last frames are
                // still buffered after the demuxer hits EOF.
                if (!s->draining) {
                    avcodec_send_packet(s->dec, nullptr);
                    s->draining = true;
                    continue;
                }
                s->eof = true;
                break;
            }
            if (s->pkt->stream_index == s->vst) avcodec_send_packet(s->dec, s->pkt);
            av_packet_unref(s->pkt);
            continue;
        }
        s->eof = true;
        break;
    }

    if (!s->have_best || s->best->width <= 0 || s->best->height <= 0) return -1;

    const int src_w = s->best->width;
    const int src_h = s->best->height;
    int dst_w = src_w;
    int dst_h = src_h;
    if (max_w > 0 && max_h > 0) {
        const double scale = std::min((double)max_w / src_w, (double)max_h / src_h);
        if (scale < 1.0) {
            dst_w = std::max(1, (int)(src_w * scale));
            dst_h = std::max(1, (int)(src_h * scale));
        }
    }
    const int need = dst_w * dst_h * 4;
    *out_w = dst_w;
    *out_h = dst_h;
    if (!out_rgba || out_size < need) return need;

    if (!s->sws || s->sws_src_w != src_w || s->sws_src_h != src_h ||
        s->sws_src_fmt != s->best->format || s->sws_dst_w != dst_w || s->sws_dst_h != dst_h) {
        if (s->sws) sws_freeContext(s->sws);
        // Area averaging: nearest neighbour on a large downscale produced a
        // regular dot grid (moiré / fake ordered dithering) on fine detail.
        s->sws = sws_getContext(src_w, src_h, (AVPixelFormat)s->best->format, dst_w, dst_h,
                               AV_PIX_FMT_RGBA, SWS_AREA, nullptr, nullptr, nullptr);
        s->sws_src_w = src_w;
        s->sws_src_h = src_h;
        s->sws_src_fmt = s->best->format;
        s->sws_dst_w = dst_w;
        s->sws_dst_h = dst_h;
    }
    if (!s->sws) return -1;

    uint8_t* dst_data[1] = {out_rgba};
    int dst_linesize[1] = {dst_w * 4};
    sws_scale(s->sws, s->best->data, s->best->linesize, 0, src_h, dst_data, dst_linesize);
    return need;
}

#ifdef __ANDROID__
int preview_set_surface(PreviewSession* s, void* jsurface) {
    preview_free_hw(s);
    if (!jsurface) return 0;

    const AVCodecID id = s->fmt->streams[s->vst]->codecpar->codec_id;
    const char* name = nullptr;
    switch (id) {
    case AV_CODEC_ID_H264: name = "h264_mediacodec"; break;
    case AV_CODEC_ID_HEVC: name = "hevc_mediacodec"; break;
    case AV_CODEC_ID_MPEG4: name = "mpeg4_mediacodec"; break;
    case AV_CODEC_ID_VP8: name = "vp8_mediacodec"; break;
    case AV_CODEC_ID_VP9: name = "vp9_mediacodec"; break;
    case AV_CODEC_ID_AV1: name = "av1_mediacodec"; break;
    default: break;
    }
    if (!name) return -1;
    const AVCodec* codec = avcodec_find_decoder_by_name(name);
    if (!codec) return -1;

    AVCodecContext* dec = avcodec_alloc_context3(codec);
    if (!dec) return -1;
    avcodec_parameters_to_context(dec, s->fmt->streams[s->vst]->codecpar);
    AVMediaCodecContext* mc = av_mediacodec_alloc_context();
    if (!mc || av_mediacodec_default_init(dec, mc, jsurface) < 0) {
        av_free(mc);
        avcodec_free_context(&dec);
        return -1;
    }
    dec->thread_count = 0;
    if (avcodec_open2(dec, codec, nullptr) < 0) {
        av_mediacodec_default_free(dec);
        avcodec_free_context(&dec);
        return -1;
    }
    s->hw_dec = dec;
    s->hw_best = av_frame_alloc();
    if (!s->hw_best) {
        av_mediacodec_default_free(dec);
        avcodec_free_context(&s->hw_dec);
        return -1;
    }
    s->hw_last_ms = -1;
    s->hw_rendered = false;
    s->hw_eof = false;
    s->hw_draining = false;
    return 0;
}

// Hardware path: decode with MediaCodec and render the covering frame to the
// attached Surface. Returns 0 when a frame was rendered.
int preview_read_hw(PreviewSession* s, int64_t time_ms) {
    const int64_t frame_dur_ms = (int64_t)(1000.0 / (s->fps > 0.5 ? s->fps : 30.0));

    if (s->hw_rendered && time_ms >= s->hw_last_ms && time_ms < s->hw_last_ms + frame_dur_ms)
        return 0;

    if (!s->hw_rendered || time_ms < s->hw_last_ms || time_ms > s->hw_last_ms + 1500) {
        const int64_t ts = av_rescale_q(time_ms, AVRational{1, 1000}, s->tb);
        if (av_seek_frame(s->fmt, s->vst, ts, AVSEEK_FLAG_BACKWARD) < 0)
            av_seek_frame(s->fmt, s->vst, 0, AVSEEK_FLAG_BACKWARD);
        avcodec_flush_buffers(s->hw_dec);
        if (s->hw_best->format == AV_PIX_FMT_MEDIACODEC && s->hw_best->data[3])
            av_mediacodec_release_buffer((AVMediaCodecBuffer*)s->hw_best->data[3], 0);
        av_frame_unref(s->hw_best);
        s->hw_eof = false;
        s->hw_draining = false;
        s->hw_rendered = false;
        s->hw_last_ms = -1;
    }

    while (!s->hw_eof) {
        int ret = avcodec_receive_frame(s->hw_dec, s->frame);
        if (ret == 0) {
            int64_t pts = s->frame->pts != AV_NOPTS_VALUE ? s->frame->pts
                                                         : s->frame->best_effort_timestamp;
            const int64_t ms = pts != AV_NOPTS_VALUE
                                   ? av_rescale_q(pts, s->tb, AVRational{1, 1000})
                                   : time_ms;
            if (ms <= time_ms) {
                if (s->hw_best->format == AV_PIX_FMT_MEDIACODEC && s->hw_best->data[3])
                    av_mediacodec_release_buffer((AVMediaCodecBuffer*)s->hw_best->data[3], 0);
                av_frame_unref(s->hw_best);
                av_frame_ref(s->hw_best, s->frame);
                s->hw_last_ms = ms;
                av_frame_unref(s->frame);
            } else {
                av_frame_unref(s->frame);
                break;
            }
            continue;
        }
        if (ret == AVERROR(EAGAIN)) {
            int r = av_read_frame(s->fmt, s->pkt);
            if (r < 0) {
                if (!s->hw_draining) {
                    avcodec_send_packet(s->hw_dec, nullptr);
                    s->hw_draining = true;
                    continue;
                }
                s->hw_eof = true;
                break;
            }
            if (s->pkt->stream_index == s->vst) avcodec_send_packet(s->hw_dec, s->pkt);
            av_packet_unref(s->pkt);
            continue;
        }
        s->hw_eof = true;
        break;
    }

    if (s->hw_best->format == AV_PIX_FMT_MEDIACODEC && s->hw_best->data[3]) {
        av_mediacodec_release_buffer((AVMediaCodecBuffer*)s->hw_best->data[3], 1);
        s->hw_rendered = true;
        av_frame_unref(s->hw_best);
        return 0;
    }
    return -1;
}
#endif // __ANDROID__

} // namespace

extern "C" int64_t rife_preview_open(const char* path) {
    if (!path) return 0;

    std::lock_guard<std::mutex> lock(g_preview_mutex);

    PreviewSession* s = new PreviewSession();
    if (open_input(path, &s->fmt, nullptr, 0) != 0) {
        preview_free(s);
        return 0;
    }
    s->vst = av_find_best_stream(s->fmt, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    if (s->vst < 0) {
        preview_free(s);
        return 0;
    }
    const AVCodec* decoder = avcodec_find_decoder(s->fmt->streams[s->vst]->codecpar->codec_id);
    if (!decoder) {
        preview_free(s);
        return 0;
    }
    s->dec = avcodec_alloc_context3(decoder);
    if (!s->dec) {
        preview_free(s);
        return 0;
    }
    avcodec_parameters_to_context(s->dec, s->fmt->streams[s->vst]->codecpar);
    s->dec->thread_count = 0;
    // Preview quality tolerates skipping the loop filter and it is a big win
    // for high resolution sources.
    s->dec->skip_loop_filter = AVDISCARD_ALL;
    if (avcodec_open2(s->dec, decoder, nullptr) < 0) {
        preview_free(s);
        return 0;
    }
    s->frame = av_frame_alloc();
    s->best = av_frame_alloc();
    s->next = av_frame_alloc();
    s->pkt = av_packet_alloc();
    if (!s->frame || !s->best || !s->next || !s->pkt) {
        preview_free(s);
        return 0;
    }
    s->tb = s->fmt->streams[s->vst]->time_base;
    AVRational fr = av_guess_frame_rate(s->fmt, s->fmt->streams[s->vst], nullptr);
    if (fr.num > 0 && fr.den > 0) s->fps = (double)fr.num / fr.den;

    const int64_t handle = g_preview_next++;
    g_preview_sessions[handle] = s;
    return handle;
}

extern "C" int rife_preview_read(int64_t handle, int64_t time_ms, int max_w, int max_h,
                                 unsigned char* out_rgba, int out_size, int* out_w,
                                 int* out_h) {
    std::lock_guard<std::mutex> lock(g_preview_mutex);
    auto it = g_preview_sessions.find(handle);
    if (it == g_preview_sessions.end() || !out_w || !out_h) return -1;
#ifdef __ANDROID__
    if (it->second->hw_dec) return preview_read_hw(it->second, time_ms);
#endif
    return preview_read(it->second, time_ms, max_w, max_h, out_rgba, out_size, out_w, out_h);
}

extern "C" int rife_preview_set_surface(int64_t handle, void* jsurface) {
#ifdef __ANDROID__
    std::lock_guard<std::mutex> lock(g_preview_mutex);
    auto it = g_preview_sessions.find(handle);
    if (it == g_preview_sessions.end()) return -1;
    return preview_set_surface(it->second, jsurface);
#else
    (void)handle;
    (void)jsurface;
    return -1;
#endif
}

extern "C" void rife_set_java_vm(void* java_vm) {
#ifdef __ANDROID__
    // FFmpeg's MediaCodec helpers need the JavaVM to reach the Surface object.
    av_jni_set_java_vm(java_vm, nullptr);
#else
    (void)java_vm;
#endif
}

extern "C" void rife_preview_close(int64_t handle) {
    std::lock_guard<std::mutex> lock(g_preview_mutex);
    auto it = g_preview_sessions.find(handle);
    if (it == g_preview_sessions.end()) return;
    preview_free(it->second);
    g_preview_sessions.erase(it);
}

extern "C" int rife_preview_frame(const char* path, int64_t time_ms, int max_w, int max_h,
                                  unsigned char* out_rgba, int out_size, int* out_w,
                                  int* out_h) {
    const int64_t handle = rife_preview_open(path);
    if (handle == 0) return -1;
    const int ret = rife_preview_read(handle, time_ms, max_w, max_h, out_rgba, out_size,
                                      out_w, out_h);
    rife_preview_close(handle);
    return ret;
}

extern "C" int rife_gpu_info(char* buf, int size) {
    if (!buf || size <= 0) return -1;
    ncnn::create_gpu_instance();
    const int count = ncnn::get_gpu_count();
    int written = snprintf(buf, (size_t)size, "{\"count\":%d,\"devices\":[", count);
    for (int i = 0; i < count && written < size; i++) {
        const ncnn::VulkanDevice* dev = ncnn::get_gpu_device(i);
        const char* name = (dev && dev->info.device_name()) ? dev->info.device_name() : "unknown";
        written += snprintf(buf + written, (size_t)(size - written), "%s\"%s\"",
                            i ? "," : "", name);
    }
    if (written < size) written += snprintf(buf + written, (size_t)(size - written), "]}");
    ncnn::destroy_gpu_instance();
    return 0;
}

extern "C" const char* rife_version(void) {
    return "RIFEVK 1.0.0";
}

extern "C" int rife_run_job(const RifeJobConfig* cfg, RifeProgressFn progress,
                            RifeCancelFn cancel, void* user, char* err, int err_size) {
    if (!cfg || !cfg->input_path || !cfg->model_dir || !cfg->temp_dir) {
        set_error(err, err_size, "invalid job configuration");
        return -1;
    }
    g_log_fn = cfg->log;
    g_log_user = cfg->log_user;
    av_log_set_level(AV_LOG_WARNING);
    av_log_set_callback(av_log_bridge);
    struct AvLogGuard {
        ~AvLogGuard() { av_log_set_callback(av_log_default_callback); }
    } av_log_guard;
    LOGI("FFmpeg %s", av_version_info());
    struct LogGuard {
        ~LogGuard() {
            g_log_fn = nullptr;
            g_log_user = nullptr;
        }
    } log_guard;
    stbi_write_png_compression_level = 2;
    JobCtx ctx;
    ctx.cfg = cfg;
    ctx.progress = progress;
    ctx.cancel = cancel;
    ctx.user = user;

    const std::string input = cfg->input_path;
    const std::string temp = cfg->temp_dir;
    const std::string extension = (cfg->extension && cfg->extension[0]) ? cfg->extension : "mp4";
    const std::string frames_dir = join_path(temp, "frames");
    const std::string work_tmp = join_path(temp, "tmp");
    const std::string work_out = join_path(temp, "out");
    struct TempGuard {
        std::string path;
        ~TempGuard() {
            if (getenv("RIFE_KEEP_TEMP")) return;
            std::error_code ec;
            fs::remove_all(path, ec);
        }
    } temp_guard{temp};

    report(ctx, "PROBING", 0, "Analysing video");
    RifeVideoInfo info;
    if (probe_impl(input.c_str(), &info, err, err_size) != 0) return -1;
    VideoMeta meta;
    meta_from_info(info, &meta);
    LOGI("input: %s", input.c_str());
    LOGI("video: %dx%d %.3f fps, codec=%s/%s profile=%s, audio=%s, duration=%lld ms, %lld bytes",
         meta.width, meta.height,
         meta.fps_den > 0 ? (double)meta.fps_num / meta.fps_den : 0.0,
         meta.video_codec, meta.pixel_format, meta.profile,
         meta.audio_codec[0] ? meta.audio_codec : "none",
         (long long)meta.duration_ms, (long long)info.size_bytes);
    report(ctx, "PROBING", 100, "Video analysed");

    if (cancelled(ctx)) {
        set_error(err, err_size, "cancelled");
        return -1;
    }

    std::error_code ec;
    fs::remove_all(temp, ec);
    fs::create_directories(temp, ec);

    // Output path: Movies/rifevulkan/<name>_x<factor>.<ext>, unique if needed.
    std::string final_path;
    if (cfg->output_path && cfg->output_path[0]) {
        final_path = cfg->output_path;
    } else {
        std::string name = cfg->output_name ? cfg->output_name : "output";
        std::string base = name + "_x" + std::to_string(cfg->factor);
        final_path = base + "." + extension;
    }
    {
        fs::path p(final_path);
        fs::create_directories(p.parent_path(), ec);
        if (fs::exists(p, ec)) {
            std::string stem = p.stem().string();
            int n = 1;
            do {
                p = p.parent_path() / (stem + "_" + std::to_string(n) + "." + extension);
                n++;
            } while (fs::exists(p, ec) && n < 1000);
            final_path = p.string();
        }
    }

    const int factor = cfg->factor > 1 ? cfg->factor : 2;
    const bool need_audio = meta.has_audio && cfg->keep_audio;
    const std::string video_only = join_path(temp, std::string("video_only.") + extension);
    RifeParams params = rife_params_from(cfg);
    params.width = meta.width;
    params.height = meta.height;
    int64_t encoded = 0;
    LOGI("job: model=%s factor=%d crf=%d threads=%d gpu=%d fp16=%d streaming=%d tta=%d uhd=%d speed=%d",
         params.model_name.c_str(), factor, cfg->crf, cfg->threads, cfg->gpu_id,
         params.fp16_arithmetic ? 1 : 0, params.streaming ? 1 : 0, params.tta ? 1 : 0,
         params.uhd ? 1 : 0, params.speed_mode ? 1 : 0);
    LOGI("output: %s", final_path.c_str());
    LOGI("temp: %s", temp.c_str());

    if (params.streaming && params.is_v4) {
        LOGI("pipeline: streaming (no PNG intermediate)");
        ncnn::create_gpu_instance();
        int ret = run_streaming(ctx, params, input, need_audio ? video_only : final_path,
                                meta, factor, cfg->crf, &encoded, err, err_size);
        ncnn::destroy_gpu_instance();
        if (ret != 0) {
            if (!need_audio) fs::remove(final_path, ec);
            return -1;
        }
    } else {
        fs::create_directories(frames_dir, ec);
        fs::create_directories(work_tmp, ec);
        fs::create_directories(work_out, ec);

        int64_t frame_count = 0;
        if (extract_frames(ctx, input, frames_dir, meta, &frame_count, err, err_size) != 0)
            return -1;
        if (frame_count < 2) {
            set_error(err, err_size, "video has less than 2 frames");
            return -1;
        }
        LOGI("extracted %lld frames", (long long)frame_count);

        if (cancelled(ctx)) {
            set_error(err, err_size, "cancelled");
            return -1;
        }

        ncnn::create_gpu_instance();
        int ret = interpolate_all(ctx, params, frames_dir, work_tmp, work_out, frame_count,
                                  err, err_size);
        ncnn::destroy_gpu_instance();
        if (ret != 0) return -1;

        if (encode_video(ctx, work_tmp, meta, factor, cfg->crf, cfg->threads,
                         need_audio ? video_only : final_path, &encoded, err, err_size) != 0) {
            if (!need_audio) fs::remove(final_path, ec);
            return -1;
        }
    }

    if (need_audio) {
        char mux_err[512] = {0};
        if (remux_with_audio(ctx, video_only, input, final_path, mux_err, sizeof(mux_err)) != 0) {
            LOGI("audio mux failed (%s), keeping video only", mux_err);
            report(ctx, "ENCODING", 100, "Audio mux failed, keeping video only", encoded, encoded);
            fs::remove(final_path, ec);
            fs::copy_file(video_only, final_path, fs::copy_options::overwrite_existing, ec);
            if (ec) {
                set_error(err, err_size, "cannot save output: %s", ec.message().c_str());
                return -1;
            }
        }
    }

    report(ctx, "DONE", 100, final_path.c_str(), encoded, encoded);
    LOGI("done: %s", final_path.c_str());
    return 0;
}

extern "C" int rife_make_proxy(const char* input, const char* output, int max_height,
                               char* err, int err_size) {
    if (!input || !output) return -1;

    AVFormatContext* ifmt = nullptr;
    if (open_input(input, &ifmt, err, err_size) != 0) return -1;

    const int vst = av_find_best_stream(ifmt, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    if (vst < 0) {
        set_error(err, err_size, "no video stream");
        avformat_close_input(&ifmt);
        return -1;
    }

    const AVCodec* decoder = avcodec_find_decoder(ifmt->streams[vst]->codecpar->codec_id);
    AVCodecContext* dec = decoder ? avcodec_alloc_context3(decoder) : nullptr;
    if (!dec) {
        set_error(err, err_size, "no decoder for proxy");
        avformat_close_input(&ifmt);
        return -1;
    }
    avcodec_parameters_to_context(dec, ifmt->streams[vst]->codecpar);
    dec->thread_count = 0;
    int ret = avcodec_open2(dec, decoder, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot open proxy decoder: %s", ffmpeg_error(ret).c_str());
        avcodec_free_context(&dec);
        avformat_close_input(&ifmt);
        return -1;
    }

    AVRational fr = av_guess_frame_rate(ifmt, ifmt->streams[vst], nullptr);
    if (fr.num <= 0 || fr.den <= 0) fr = AVRational{30, 1};

    const int src_w = dec->width;
    const int src_h = dec->height;
    int dst_h = max_height > 0 ? std::min(max_height, src_h) : src_h;
    dst_h &= ~1;
    if (dst_h < 2) dst_h = 2;
    int dst_w = (int)llround((double)src_w * dst_h / src_h);
    dst_w &= ~1;
    if (dst_w < 2) dst_w = 2;

    const AVCodec* codec = avcodec_find_encoder_by_name("libx264");
    if (!codec) codec = avcodec_find_encoder(AV_CODEC_ID_MPEG4);
    if (!codec) {
        set_error(err, err_size, "no proxy encoder available");
        avcodec_free_context(&dec);
        avformat_close_input(&ifmt);
        return -1;
    }

    AVCodecContext* enc = avcodec_alloc_context3(codec);
    enc->width = dst_w;
    enc->height = dst_h;
    enc->pix_fmt = AV_PIX_FMT_YUV420P;
    enc->time_base = (AVRational){fr.den, fr.num};
    enc->framerate = fr;
    enc->gop_size = 12;
    enc->max_b_frames = 0;
    enc->thread_count = 0;
    av_opt_set(enc->priv_data, "preset", "ultrafast", 0);
    if (av_opt_find(enc->priv_data, "crf", nullptr, 0, 0)) {
        av_opt_set(enc->priv_data, "crf", "30", 0);
    } else {
        enc->bit_rate = 1500 * 1000;
    }
    enc->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
    ret = avcodec_open2(enc, codec, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot open proxy encoder: %s", ffmpeg_error(ret).c_str());
        avcodec_free_context(&enc);
        avcodec_free_context(&dec);
        avformat_close_input(&ifmt);
        return -1;
    }

    AVFormatContext* ofmt = nullptr;
    ret = avformat_alloc_output_context2(&ofmt, nullptr, "mp4", output);
    if (ret < 0 || !ofmt) {
        set_error(err, err_size, "cannot create proxy output: %s", ffmpeg_error(ret).c_str());
        avcodec_free_context(&enc);
        avcodec_free_context(&dec);
        avformat_close_input(&ifmt);
        return -1;
    }
    AVStream* ost = avformat_new_stream(ofmt, nullptr);
    ost->time_base = enc->time_base;
    avcodec_parameters_from_context(ost->codecpar, enc);
    ret = avio_open(&ofmt->pb, output, AVIO_FLAG_WRITE);
    if (ret < 0) {
        set_error(err, err_size, "cannot open proxy file: %s", ffmpeg_error(ret).c_str());
        avformat_free_context(ofmt);
        avcodec_free_context(&enc);
        avcodec_free_context(&dec);
        avformat_close_input(&ifmt);
        return -1;
    }
    ret = avformat_write_header(ofmt, nullptr);
    if (ret < 0) {
        set_error(err, err_size, "cannot write proxy header: %s", ffmpeg_error(ret).c_str());
        avio_closep(&ofmt->pb);
        avformat_free_context(ofmt);
        avcodec_free_context(&enc);
        avcodec_free_context(&dec);
        avformat_close_input(&ifmt);
        return -1;
    }

    SwsContext* sws = sws_getContext(src_w, src_h, dec->pix_fmt, dst_w, dst_h,
                                    AV_PIX_FMT_YUV420P, SWS_FAST_BILINEAR, nullptr, nullptr,
                                    nullptr);

    AVFrame* frame = av_frame_alloc();
    AVFrame* enc_frame = av_frame_alloc();
    enc_frame->format = enc->pix_fmt;
    enc_frame->width = enc->width;
    enc_frame->height = enc->height;
    av_frame_get_buffer(enc_frame, 0);
    AVPacket* pkt = av_packet_alloc();
    AVPacket* ipkt = av_packet_alloc();
    int64_t pts = 0;
    int failed = 0;

    auto write_packets = [&]() {
        while (avcodec_receive_packet(enc, pkt) == 0) {
            av_packet_rescale_ts(pkt, enc->time_base, ost->time_base);
            pkt->stream_index = ost->index;
            av_interleaved_write_frame(ofmt, pkt);
            av_packet_unref(pkt);
        }
    };

    auto handle_frame = [&]() -> int {
        av_frame_make_writable(enc_frame);
        sws_scale(sws, frame->data, frame->linesize, 0, src_h, enc_frame->data,
                  enc_frame->linesize);
        enc_frame->pts = pts++;
        if (avcodec_send_frame(enc, enc_frame) < 0) return -1;
        write_packets();
        return 0;
    };

    while (!failed && av_read_frame(ifmt, ipkt) >= 0) {
        if (ipkt->stream_index != vst) {
            av_packet_unref(ipkt);
            continue;
        }
        if (avcodec_send_packet(dec, ipkt) < 0) {
            av_packet_unref(ipkt);
            break;
        }
        av_packet_unref(ipkt);
        while (avcodec_receive_frame(dec, frame) == 0) {
            if (handle_frame() < 0) failed = 1;
            av_frame_unref(frame);
            if (failed) break;
        }
    }
    if (!failed) {
        // flush the decoder (frame threading delays the last frames)
        avcodec_send_packet(dec, nullptr);
        while (avcodec_receive_frame(dec, frame) == 0) {
            if (handle_frame() < 0) failed = 1;
            av_frame_unref(frame);
            if (failed) break;
        }
    }
    if (!failed) {
        avcodec_send_frame(enc, nullptr);
        write_packets();
    }
    av_write_trailer(ofmt);

    av_packet_free(&ipkt);
    av_packet_free(&pkt);
    av_frame_free(&enc_frame);
    av_frame_free(&frame);
    if (sws) sws_freeContext(sws);
    avio_closep(&ofmt->pb);
    avformat_free_context(ofmt);
    avcodec_free_context(&enc);
    avcodec_free_context(&dec);
    avformat_close_input(&ifmt);

    if (failed) {
        set_error(err, err_size, "proxy encoding failed");
        return -1;
    }
    return 0;
}
