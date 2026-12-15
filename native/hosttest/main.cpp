// Host-side smoke test for the RIFE + FFmpeg pipeline.
// Builds the exact pipeline.cpp used by the app against a desktop ncnn/Vulkan
// and a desktop FFmpeg 7, then runs an interpolation job from the CLI.

#include "pipeline.h"

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>

static void progress(void*, const char* stage, int percent, const char* message,
                     int64_t current, int64_t total) {
    printf("[%-13s %3d%%] %s (%lld/%lld)\n", stage, percent, message,
           (long long)current, (long long)total);
    fflush(stdout);
}

static int cancel(void*) { return 0; }

int main(int argc, char** argv) {
    if (argc < 6) {
        fprintf(stderr,
                "usage: %s input model_dir model_name factor output [gpu_id]\n"
                "  gpu_id: -1 = CPU, 0 = first Vulkan device (default -1)\n",
                argv[0]);
        return 2;
    }

    if (getenv("RIFE_PROXY_TEST")) {
        char proxy_err[512] = {0};
        const int ret = rife_make_proxy(argv[1], argv[5], 540, proxy_err, sizeof(proxy_err));
        printf("proxy ret=%d err=%s\n", ret, proxy_err);
        return ret == 0 ? 0 : 1;
    }

    if (getenv("RIFE_PREVIEW_SEQ_TEST")) {
        const int maxw = 640, maxh = 640;
        std::vector<unsigned char> buf((size_t)maxw * maxh * 4);
        int w = 0, h = 0;
        const int fps = argc > 6 ? atoi(argv[6]) : 24;
        const int frames = argc > 7 ? atoi(argv[7]) : fps;
        const int64_t handle = rife_preview_open(argv[1]);
        if (!handle) {
            fprintf(stderr, "preview open failed\n");
            return 1;
        }
        unsigned long long prev = 0;
        int dup = 0;
        for (int i = 0; i < frames; i++) {
            const int64_t ms = (int64_t)(i * 1000.0 / fps);
            int n = rife_preview_read(handle, ms, maxw, maxh, buf.data(), (int)buf.size(),
                                      &w, &h);
            if (n <= 0) {
                fprintf(stderr, "seq read %d at %lldms failed: %d\n", i, (long long)ms, n);
                rife_preview_close(handle);
                return 1;
            }
            unsigned long long hash = 1469598103934665603ull;
            for (int p = 0; p < w * h * 4; p += 4) {
                hash ^= buf[p];
                hash *= 1099511628211ull;
            }
            const bool same = i > 0 && hash == prev;
            printf("seq %02d t=%lldms %dx%d hash=%016llx%s\n", i, (long long)ms, w, h,
                   hash, same ? " DUP" : "");
            if (same) dup++;
            prev = hash;
        }
        rife_preview_close(handle);
        printf("seq frames=%d dup=%d\n", frames, dup);
        return dup == 0 ? 0 : 1;
    }

    if (getenv("RIFE_PREVIEW_STRESS_TEST")) {
        // Repeatedly seek around one preview session. Used to check that the
        // native decoder does not accumulate frames/buffers during scrubbing.
        const int maxw = 640, maxh = 640;
        std::vector<unsigned char> buf((size_t)maxw * maxh * 4);
        int w = 0, h = 0;
        const int duration_ms = argc > 6 ? atoi(argv[6]) : 46000;
        const int iterations = argc > 7 ? atoi(argv[7]) : 2000;
        const int64_t handle = rife_preview_open(argv[1]);
        if (!handle) {
            fprintf(stderr, "stress preview open failed\n");
            return 1;
        }
        unsigned seed = 12345;
        for (int i = 0; i < iterations; i++) {
            seed = seed * 1664525u + 1013904223u;
            const int64_t ms = duration_ms > 0 ? (int64_t)(seed % (unsigned)duration_ms) : 0;
            const int n = rife_preview_read(handle, ms, maxw, maxh, buf.data(),
                                            (int)buf.size(), &w, &h);
            if (n <= 0) {
                fprintf(stderr, "stress read %d at %lldms failed: %d\n", i, (long long)ms, n);
                rife_preview_close(handle);
                return 1;
            }
            if (i < 12 || i % 200 == 0) {
                std::ifstream statm("/proc/self/statm");
                long pages = 0, resident = 0;
                statm >> pages >> resident;
                const long page_kb = 4;
                printf("stress %4d t=%lldms rss=%ldKB\n", i, (long long)ms,
                       resident * page_kb);
                fflush(stdout);
            }
        }
        rife_preview_close(handle);
        printf("stress done iterations=%d\n", iterations);
        return 0;
    }

    if (getenv("RIFE_PREVIEW_TEST")) {
        const int maxw = 640, maxh = 640;
        std::vector<unsigned char> buf((size_t)maxw * maxh * 4);
        int w = 0, h = 0;
        int n = rife_preview_frame(argv[1], 0, maxw, maxh, buf.data(), (int)buf.size(), &w, &h);
        printf("preview ret=%d w=%d h=%d\n", n, w, h);
        if (n > 0) {
            FILE* f = fopen((std::string(argv[5]) + ".ppm").c_str(), "wb");
            if (f) {
                fprintf(f, "P6\n%d %d\n255\n", w, h);
                for (int i = 0; i < w * h; i++) fwrite(&buf[i * 4], 1, 3, f);
                fclose(f);
            }
        }
        return n > 0 ? 0 : 1;
    }

    RifeVideoInfo info;
    char err[1024] = {0};
    if (rife_probe_video(argv[1], &info, err, sizeof(err)) != 0) {
        fprintf(stderr, "probe failed: %s\n", err);
        return 1;
    }
    printf("probe: %dx%d %d/%d fps %.1f ms codec=%s pix=%s profile=%s audio=%d(%s) size=%lld frames=%lld\n",
           info.width, info.height, info.fps_num, info.fps_den, (double)info.duration_ms,
           info.video_codec, info.pixel_format, info.profile, info.has_audio,
           info.audio_codec, (long long)info.size_bytes, (long long)info.frame_count);

    RifeJobConfig cfg;
    memset(&cfg, 0, sizeof(cfg));
    cfg.input_path = argv[1];
    cfg.output_path = argv[5];
    cfg.output_name = "hosttest";
    {
        const char* dot = strrchr(argv[5], '.');
        cfg.extension = dot ? dot + 1 : "mp4";
    }
    cfg.model_dir = argv[2];
    cfg.model_name = argv[3];
    cfg.temp_dir = "/tmp/rife-hosttest";
    cfg.factor = atoi(argv[4]);
    cfg.crf = 18;
    cfg.tta = 0;
    cfg.uhd = 0;
    cfg.threads = 2;
    cfg.gpu_id = argc > 6 ? atoi(argv[6]) : -1;
    cfg.keep_audio = 1;
    cfg.streaming = getenv("RIFE_FILE_PIPELINE") ? 0 : 1;    cfg.speed_mode = getenv("RIFE_SPEED_MODE") ? 1 : 0;
    cfg.fp16_arithmetic = getenv("RIFE_FP16") ? 1 : 0;

    printf("streaming=%d fp16=%d speed=%d\n", cfg.streaming, cfg.fp16_arithmetic, cfg.speed_mode);
    int ret = rife_run_job(&cfg, progress, cancel, nullptr, err, sizeof(err));
    printf("result=%d err=%s\n", ret, err);
    return ret == 0 ? 0 : 1;
}
