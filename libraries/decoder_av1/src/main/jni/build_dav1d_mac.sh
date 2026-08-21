#!/bin/bash
# bash-3.2 port of media3's libraries/decoder_av1/src/main/jni/build_dav1d.sh (macOS /bin/bash has no declare -A).
set -eu
AV1_MODULE_PATH="$1"; NDK_PATH="$2"; HOST_PLATFORM="$3"
DAV1D_SOURCE_PATH="${AV1_MODULE_PATH}/jni/dav1d"
CROSS_FILES_PATH="${DAV1D_SOURCE_PATH}/package/crossfiles"
TOOLCHAIN_PREFIX="${NDK_PATH}/toolchains/llvm/prebuilt/${HOST_PLATFORM}/bin"
[ -d "$DAV1D_SOURCE_PATH" ] || { echo "no dav1d source"; exit 1; }
[ -d "$TOOLCHAIN_PREFIX" ] || { echo "bad NDK toolchain $TOOLCHAIN_PREFIX"; exit 1; }
rm -rf "${AV1_MODULE_PATH}/jni/nativelib"
cd "${DAV1D_SOURCE_PATH}"
BUILD_ROOT=$(mktemp -d); trap 'rm -rf "${BUILD_ROOT}"' EXIT
for android_abi in arm64-v8a armeabi-v7a x86_64 x86; do
  case "$android_abi" in
    arm64-v8a)   ndk_target=aarch64-linux-android21;     cross=aarch64-android ;;
    armeabi-v7a) ndk_target=armv7a-linux-androideabi21;  cross=arm-android ;;
    x86_64)      ndk_target=x86_64-linux-android21;      cross=x86_64-android ;;
    x86)         ndk_target=i686-linux-android21;        cross=x86-android ;;
  esac
  echo "=== Building dav1d for ${android_abi} (${ndk_target}, ${cross}.meson)"
  ABI_BUILD_DIR="${BUILD_ROOT}/${android_abi}"; mkdir -p "${ABI_BUILD_DIR}"
  TEMP_CROSS_FILE="${ABI_BUILD_DIR}/temp-android-cross-file.meson"
  cp "$CROSS_FILES_PATH/${cross}.meson" "${TEMP_CROSS_FILE}"
  sed -i.bak \
    -e "s|c = .*|c = '${TOOLCHAIN_PREFIX}/${ndk_target}-clang'|g" \
    -e "s|cpp = .*|cpp = '${TOOLCHAIN_PREFIX}/${ndk_target}-clang++'|g" \
    -e "s|ar = .*|ar = '${TOOLCHAIN_PREFIX}/llvm-ar'|g" \
    -e "s|strip = .*|strip = '${TOOLCHAIN_PREFIX}/llvm-strip'|g" \
    "${TEMP_CROSS_FILE}"
  rm "${TEMP_CROSS_FILE}.bak"
  meson setup "${ABI_BUILD_DIR}" --cross-file="${TEMP_CROSS_FILE}" --default-library=static > "${ABI_BUILD_DIR}/meson-setup.log" 2>&1 || { tail -30 "${ABI_BUILD_DIR}/meson-setup.log"; exit 1; }
  ninja -C "${ABI_BUILD_DIR}" > "${ABI_BUILD_DIR}/ninja.log" 2>&1 || { tail -30 "${ABI_BUILD_DIR}/ninja.log"; exit 1; }
  OUTPUT_DIR="${AV1_MODULE_PATH}/jni/nativelib/${android_abi}"; mkdir -p "$OUTPUT_DIR"
  cp "${ABI_BUILD_DIR}/src/libdav1d.a" "$OUTPUT_DIR/"
  ls -la "$OUTPUT_DIR/libdav1d.a"
done
echo "dav1d build finished for all architectures."
