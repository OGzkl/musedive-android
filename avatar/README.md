# Muse avatar

The Compose face uses a 64 × 64 ARGB bitmap. The live and portrait renderers keep
separate palette state. Android uses NDK 27.2.12479018. JVM screenshot tests
use the host C compiler and JDK headers on macOS or Linux.

On Windows, put Git Bash on PATH before the WSL launcher. The build accepts
either shasum or sha256sum. Set MUSE_NDK_VERSION to select another installed
NDK for a local build. The Android JNI build is separate from host tests.

At build time, `fetch.sh` reads the following files from
[Muse Gadget SDK](https://github.com/facebookincubator/muse-gadget-sdk/tree/6a1630e38ee1444b648beea70b02a2ef10bc9ac1/esp32)
into `avatar/build/pixel/` and verifies each SHA-256 before compilation.

- `esp32/avatar/muse_pixel.c`
- `esp32/components/muse/muse_pixel.h`
- `esp32/components/muse/muse_speaking.h`
- `esp32/components/muse/muse_state.h`

Gradle offline mode uses only verified cached files. Without them the face is
omitted. Android libraries go in `avatar/build/jni/<abi>/` and the JVM library in
`avatar/build/host/`. Run `./gradlew :avatar:testDebugUnitTest :avatar:assembleDebug`
to exercise the clock, JNI and packaging.
