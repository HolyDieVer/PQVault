# Android host feasibility (2026-12-04)

Host is aarch64 Arch Linux ARM under proot in Oma Launcher. No Android Studio,
systemd, Docker or kernel/binfmt setup is assumed.

Iced 0.14.0 was confirmed as the latest stable version in both the GitHub
release API and crates.io on 2026-12-04. Its upstream README describes experimental software and
lists Windows, macOS, Linux and Web as supported platforms. The presence of
Android support in lower-level winit/wgpu does not establish a working Iced
Android IME, lifecycle or accessibility implementation. No Android build or
runtime validation of Iced was achieved here; Compose is used. Sources:
https://github.com/iced-rs/iced/blob/0.14.0/README.md and
https://github.com/iced-rs/iced/issues?q=is%3Aissue+Android .

Pinned build stack: AGP 8.9.2, Gradle 8.11.1, Kotlin/Compose plugin 2.1.20,
Compose BOM 2025.04.01, JDK 17, SDK 35, NDK r27d (27.3.13750724), minSdk 26.
These are fixed stable versions, not a claim to use the newest Android tooling.

Google repository metadata:
https://dl.google.com/android/repository/repository2-1.xml . The SDK platform,
build-tools and NDK archives are fetched over HTTPS and checked against its
SHA-1 archive checksums. They stay under ignored `.tools/`, not system paths.
Official Linux NDK and SDK build-tool executables are x86_64. The NDK sysroot
and Android runtime archives are architecture-independent inputs; a native
aarch64 LLVM linker can use them for the Android Rust library. Actual APK
attempts and results are recorded in DEVELOPMENT.md and IMPLEMENTATION_STATUS.md.
