#!/bin/bash
# bash-3.2 port of media3's libraries/decoder_iamf/src/main/jni/build_iamf_tools.sh (no declare -A on macOS bash).
set -eu
IAMF_MODULE_PATH="$1"; NDK_PATH="${2:-}"
[ -n "$NDK_PATH" ] && export ANDROID_NDK_HOME="$NDK_PATH"
rm -rf "${IAMF_MODULE_PATH}/jni/nativelib"
cd "${IAMF_MODULE_PATH}/jni/iamf_tools"
command -v bazelisk >/dev/null || { echo "bazelisk missing"; exit 1; }
for config in android_armv7 android_arm64 android_x86_32 android_x86_64; do
  case "$config" in
    android_armv7)  ABI=armeabi-v7a ;;
    android_arm64)  ABI=arm64-v8a ;;
    android_x86_32) ABI=x86 ;;
    android_x86_64) ABI=x86_64 ;;
  esac
  echo "=== bazel build iamf_decoder_static for $config ($ABI)"
  bazelisk build \
    --experimental_cc_static_library \
    --copt=-femulated-tls \
    --config=$config \
    --compilation_mode=opt \
    --copt=-fvisibility=hidden \
    --copt=-fno-exceptions \
    --copt=-fno-rtti \
    //iamf/include/iamf_tools:iamf_decoder_static 2>&1 | tail -15
  OUTPUT_DIR="${IAMF_MODULE_PATH}/jni/nativelib/${ABI}"; mkdir -p "$OUTPUT_DIR"
  cp ./bazel-bin/iamf/include/iamf_tools/libiamf_decoder_static.a "$OUTPUT_DIR/"
  ls -la "$OUTPUT_DIR/libiamf_decoder_static.a"
done
echo "iamf_tools build finished for all architectures."
