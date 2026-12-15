# Third-party licenses

The Rymosh application itself is licensed under GPL-3.0 (see ../LICENSE).
The following components are used by Rymosh. Full license texts are in this
directory.

| Component | Source | License | Text |
|---|---|---|---|
| FFmpeg 7 (prebuilt arm64 libraries) | https://ffmpeg.org | LGPL-2.1+, or GPL-2.0+ when built with `--enable-gpl` | `FFmpeg-LGPLv2.1.txt`, `FFmpeg-GPLv2.txt` |
| x264 (linked into the FFmpeg/FFglitch builds) | https://www.videolan.org/developers/x264.html | GPL-2.0 | `x264-GPLv2.txt` |
| FFglitch (`libffgac.so`, `libffedit.so`) | https://ffglitch.org | LGPL-2.1 | `FFmpeg-LGPLv2.1.txt` |
| QuickJS (inside ffedit) | https://bellard.org/quickjs/ | MIT | `QuickJS-MIT.txt` |
| ncnn | https://github.com/Tencent/ncnn | BSD-3-Clause | `ncnn-BSD-3-Clause.txt` |
| glslang (ncnn Vulkan backend) | https://github.com/KhronosGroup/glslang | BSD-3-Clause | `glslang-BSD-3-Clause.txt` |
| RIFE 4.6 model and inference | https://github.com/nihui/rife-ncnn-vulkan | MIT | `rife-ncnn-vulkan-MIT.txt` |
| stb_image | https://github.com/nothings/stb | MIT | `stb-MIT.txt` |
| ImageUpscale (speed mode Lanczos resize) | https://github.com/Domqwerty/ImageUpscale | MIT | `ImageUpscale-MIT.txt` |

When an APK is distributed, the corresponding source for the GPL components
must be made available:

- FFmpeg: https://ffmpeg.org/download.html
- x264: https://www.videolan.org/developers/x264.html
- FFglitch: https://ffglitch.org
