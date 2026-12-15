# Rymosh

Native arm64 Android video editor for datamoshing and frame interpolation

- **Datamosh**: Swap, Multiply (modeled on Datamosh 2)
- **Interpolation**: RIFE 4.6 on-device (ncnn + Vulkan, CPU fallback)

Built for `arm64-v8a`. A Vulkan-capable GPU is recommended.

## Build

```sh
./scripts/fetch-deps.sh
cp local.properties.example local.properties
export ANDROID_NDK_HOME=/path/to/ndk/25.2.9519653
./scripts/build-native.sh
./gradlew :androidApp:assembleRelease
```

More in [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)

## License

GPL-3.0, see [LICENSE](LICENSE). Third-party components and their license
texts are listed in [NOTICE](NOTICE) and [licenses/](licenses/)
