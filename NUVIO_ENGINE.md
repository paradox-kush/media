# Nuvio engine on androidx/media (Tuvora fork notes)

Repo: https://github.com/paradox-kush/media (GitHub fork of androidx/media; default branch is the
current engine branch). `nuvio-engine/1.8.0-halibiram*` preserve the original upstream-Nuvio branches.

Branch `nuvio-engine/<media3-version>` = upstream tag `<media3-version>` + the Nuvio engine
patch set (originally `halibiram/media:feature/nuvio-engine-config-api`, 21 commits on 1.8.0):

- `NuvioEngineConfig` (lib-common): `stockMode()` / `nuvioMode()` — native off-heap allocation,
  zero-copy `ByteBufferDataReader` pipeline, 64 KB extractor scratch.
- `DefaultAllocator` + `DefaultAllocatorNative` + `Allocation.buffer/nativeHandle` (lib-exoplayer):
  JNI arena allocator (`src/main/jni/exoplayer_jni.cpp`, `libmedia3_exoplayer_jni.so`).
- `SampleDataQueue(Native)`: native copies between direct buffers.
- `ByteBufferDataReader` implemented across the DataSource family, `DefaultExtractorInput`,
  `IcyDataSource`, `LocalhostZeroCopyDataSource`; `Aes128DataSource` opts out (HLS AES freezes).
- `DefaultRenderersFactory.setMapDV7ToHevc` / `MediaCodecVideoRenderer.Builder.setMapDV7ToHevc`:
  Dolby Vision profile 7 (dvhe.dtb) → HEVC decoder mapping.
- Tuvora addition: `DefaultAllocator` returns native memory around `reset()` (post-reset trim
  window + native preallocations released on reset); see `DefaultAllocatorTest`.
- Tuvora clean-player addition: `ExoPlayer.releaseWithResult()` and
  `clearVideoSurfaceWithResult()` preserve the boolean acknowledgement already produced by
  `ExoPlayerImplInternal`. A false result is an explicit renderer release/detach timeout and must
  not satisfy a provider/surface ownership barrier. The ordinary void methods keep their upstream
  behavior by delegating to the result-bearing variants. Other `ExoPlayer` implementations inherit
  fail-closed defaults that perform the void operation but return false until they provide proof.
- `ExoPlayer.awaitReleaseWithResult()` waits on the original internal release condition without
  initiating release again. This is the only valid follow-up after a timed-out release; a second
  release call must not reinterpret `releasedOnApplicationThread` as renderer acknowledgement.

## Build the AARs consumed by NuvioTV and NuvioMobile

Use `tuvora/build-aars.sh --native-from <prepared checkout> --ffmpeg-aar <NuvioTV ffmpeg AAR>`: it
builds the whole set from a clean tree, stamps the engine commit into every AAR and writes
`MANIFEST.txt`; copy the AARs and `MANIFEST.txt` into both apps. `PATCHES.md` lists every patch on
the stock tag. The manual recipe below is what the script runs.

### Manual recipe (`app/libs/`)

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17      # build
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
./gradlew --no-configuration-cache \
  :lib-common:assembleRelease :lib-datasource:assembleRelease :lib-datasource-okhttp:assembleRelease \
  :lib-extractor:assembleRelease :lib-exoplayer:assembleRelease :lib-exoplayer-hls:assembleRelease
# outputs: libraries/<module>/buildout/outputs/aar/lib-*-release.aar  (gradle.properties: buildDir=buildout)
```

`lib-exoplayer` pins `ndkVersion = "29.0.14206865"` and CMake 3.22.1 (`build.gradle.kts`); the JNI
target is `media3_exoplayer_jni` (arm64-v8a, armeabi-v7a, x86, x86_64).

## Unit tests

Robolectric `sdk=NEWEST_SDK` (36) needs **JDK 21** (`brew install openjdk@21`):

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew --no-configuration-cache \
  :lib-exoplayer:testDebugUnitTest --tests 'androidx.media3.exoplayer.upstream.DefaultAllocatorTest' \
                                   --tests 'androidx.media3.exoplayer.DefaultLoadControlTest' \
  :lib-common:testDebugUnitTest   --tests 'androidx.media3.common.NuvioEngineConfigTest'
```

## Decoder AARs (NuvioTV ships them too; the app's media3 modules must all share one version)

- **ffmpeg**: built from NuvioTV's `:ffmpeg-decoder-downmix` module (Tuvora AC-3 transcode/downmix
  fork of `decoder_ffmpeg`), not from this repo: `./gradlew :ffmpeg-decoder-downmix:assembleRelease`
  in NuvioTV (FFmpeg n7.0.2 static libs under its `src/main/jni/ffmpeg/android-libs`).
- **av1 (dav1d)**: `git clone` `cpu_features` + `dav1d` into `libraries/decoder_av1/src/main/jni/`,
  then `libraries/decoder_av1/src/main/jni/build_dav1d_mac.sh <module/src/main> <NDK> darwin-x86_64`
  (bash-3.2 port of upstream `build_dav1d.sh`, which needs bash ≥ 4; needs meson/ninja/nasm from brew),
  then `./gradlew :lib-decoder-av1:assembleRelease`.
- **mpegh**: `git clone --branch r3.0.2 https://github.com/Fraunhofer-IIS/mpeghdec.git
  libraries/decoder_mpegh/src/main/jni/libmpegh`, then `./gradlew :lib-decoder-mpegh:assembleRelease`.
- **iamf**: 1.11.0 decodes via `iamf_tools` (bazel). `brew install bazelisk`; check out iamf_tools at the
  commit in `libraries/decoder_iamf/README.md` (e552e7d6) into `libraries/decoder_iamf/src/main/jni/iamf_tools`;
  run `libraries/decoder_iamf/src/main/jni/build_iamf_tools_mac.sh <module/src/main> <NDK>` (bash-3.2 port
  of upstream `build_iamf_tools.sh`; `JAVA_HOME` = JDK 17/21 for bazel), then
  `./gradlew :lib-decoder-iamf:assembleRelease`.
- Upstream pins no NDK for the decoder modules; pass an init script setting
  `android.ndkVersion = "29.0.14206865"` to avoid AGP downloading its default NDK.

## Porting to a newer media3

1. `git worktree add -b nuvio-engine/<new> ../engine-<new> <new-tag>`
2. `git cherry-pick` the engine commits from the previous `nuvio-engine/<old>` branch (or squash
   `release-<old>..nuvio-engine/<old>` and cherry-pick that) — expect conflicts in
   `DefaultAllocator`, `MediaCodecVideoRenderer`, `DefaultRenderersFactory`, import churn.
3. Build + run the three test classes above, rebuild the AARs and decoders, bump NuvioTV's
   `media3` catalog version to match, drop the AARs into `app/libs/`, compile and test NuvioTV.
