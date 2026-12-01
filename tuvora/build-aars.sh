#!/bin/bash
# Builds every media3 AAR the Tuvora apps ship (NuvioTV app/libs, NuvioMobile composeApp/libs) from
# this checkout, stamps each AAR with the engine commit, and writes MANIFEST.txt (engine commit +
# sha256 per AAR). One engine commit -> one AAR set -> the same set in both apps.
#
# Usage: tuvora/build-aars.sh --native-from <checkout> --ffmpeg-aar <aar> [--out <dir>]
#   --native-from  a media checkout whose decoder native inputs are already built (gitignored:
#                  decoder_av1 jni/{cpu_features,dav1d,nativelib}, decoder_mpegh jni/libmpegh,
#                  decoder_iamf jni/{nativelib,iamf_tools/iamf/include}); see NUVIO_ENGINE.md for
#                  how to produce them. They are copied in; nothing in the source tree changes.
#   --ffmpeg-aar   the FFmpeg decoder AAR. It is not built here: Tuvora's FFmpeg decoder is NuvioTV's
#                  :ffmpeg-decoder-downmix module (FFmpeg n7.0.2 static libs, media3-decoder 1.11.0
#                  from Maven), so it is copied into the set and recorded as an external input.
#   --out          output dir (default: ../out/<version> next to this checkout)
# Env: JAVA_HOME (default openjdk@17), ANDROID_HOME, GRADLE_PREFIX (e.g. the machine's gradle lock:
#      "scripts/gradle-lock.sh media3-aars nice -n 10").
# Requires a clean work tree: the stamp must name exactly the source that was built.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"

NATIVE_FROM=""; FFMPEG_AAR=""; OUT=""
while [ $# -gt 0 ]; do
  case "$1" in
    --native-from) NATIVE_FROM=$2; shift 2 ;;
    --ffmpeg-aar) FFMPEG_AAR=$2; shift 2 ;;
    --out) OUT=$2; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
[ -n "$NATIVE_FROM" ] && [ -d "$NATIVE_FROM/libraries" ] || { echo "--native-from <media checkout> required" >&2; exit 2; }
[ -n "$FFMPEG_AAR" ] && [ -f "$FFMPEG_AAR" ] || { echo "--ffmpeg-aar <aar> required" >&2; exit 2; }

if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
  echo "work tree has uncommitted changes; commit first so the stamp names the built source" >&2
  exit 1
fi

export JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}
export ANDROID_HOME=${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}
NDK_VERSION=29.0.14206865

COMMIT=$(git rev-parse HEAD)
STOCK_TAG=$(git describe --tags --abbrev=0 --match '1.*' HEAD)
COUNT=$(git rev-list --count "$STOCK_TAG"..HEAD)
VERSION="$STOCK_TAG+tuvora.$COUNT.g${COMMIT:0:10}"
OUT=${OUT:-$ROOT/../out/$VERSION}
mkdir -p "$OUT"

# Decoder native inputs (gitignored) from the prepared checkout.
copy_native() { # <relative dir>
  local src="$NATIVE_FROM/$1" dst="$ROOT/$1"
  [ -e "$src" ] || { echo "missing native input: $src" >&2; exit 1; }
  mkdir -p "$(dirname "$dst")"
  rsync -a --delete "$src/" "$dst/"
}
copy_native libraries/decoder_av1/src/main/jni/cpu_features
copy_native libraries/decoder_av1/src/main/jni/dav1d
copy_native libraries/decoder_av1/src/main/jni/nativelib
copy_native libraries/decoder_mpegh/src/main/jni/libmpegh
copy_native libraries/decoder_iamf/src/main/jni/nativelib
copy_native libraries/decoder_iamf/src/main/jni/iamf_tools/iamf/include

INIT=$(mktemp -t tuvora-ndk-init.XXXXXX).gradle
cat > "$INIT" <<EOF
// Upstream pins no NDK for the decoder modules; use the engine's NDK instead of AGP's default.
allprojects {
  plugins.withId('com.android.library') { android { ndkVersion = '$NDK_VERSION' } }
}
EOF
trap 'rm -f "$INIT"' EXIT

MODULES="lib-common lib-datasource lib-datasource-okhttp lib-extractor lib-exoplayer lib-exoplayer-hls lib-decoder-av1 lib-decoder-mpegh lib-decoder-iamf"
TASKS=""
for m in $MODULES; do TASKS="$TASKS :$m:assembleRelease"; done
# shellcheck disable=SC2086
${GRADLE_PREFIX:-} ./gradlew --no-daemon --no-configuration-cache -I "$INIT" $TASKS

module_dir() { # lib-foo-bar -> libraries/foo_bar
  local name=${1#lib-}
  echo "libraries/$(echo "$name" | tr '-' '_')"
}

stamp() { # <aar> <artifact name> <built_from>
  python3 -I - "$1" "$2" "$3" "$COMMIT" "$STOCK_TAG" "$VERSION" <<'PY'
import io, sys, zipfile
aar, artifact, built_from, commit, tag, version = sys.argv[1:7]
props = (
    "# Tuvora media3 engine build stamp (written by tuvora/build-aars.sh)\n"
    f"artifact={artifact}\nengine_commit={commit}\nengine_version={version}\n"
    f"stock_tag={tag}\nbuilt_from={built_from}\nsource=https://github.com/paradox-kush/media\n"
).encode()
resource = "androidx/media3/tuvora-engine/" + artifact.replace(".aar", ".properties")
def rewrite(data, extra_name, extra_bytes, inner=None):
    src = zipfile.ZipFile(io.BytesIO(data))
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as dst:
        for info in src.infolist():
            if info.filename == extra_name:
                continue
            body = src.read(info.filename)
            if inner and info.filename == "classes.jar":
                body = inner(body)
            zi = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            zi.compress_type = info.compress_type
            zi.external_attr = info.external_attr
            dst.writestr(zi, body)
        zi = zipfile.ZipInfo(extra_name, date_time=(1980, 2, 1, 0, 0, 0))
        zi.compress_type = zipfile.ZIP_DEFLATED
        dst.writestr(zi, extra_bytes)
    return buf.getvalue()
data = open(aar, "rb").read()
# Inside classes.jar (reaches the APK as a Java resource the app can read at runtime) and at the
# AAR root (readable with unzip -p without unpacking classes.jar).
data = rewrite(data, "tuvora-engine-build.properties", props,
               inner=lambda jar: rewrite(jar, resource, props))
open(aar, "wb").write(data)
PY
}

rm -f "$OUT"/*.aar
for m in $MODULES; do
  src="$ROOT/$(module_dir "$m")/buildout/outputs/aar/$m-release.aar"
  [ -f "$src" ] || { echo "missing build output: $src" >&2; exit 1; }
  cp "$src" "$OUT/$m-release.aar"
  stamp "$OUT/$m-release.aar" "$m-release.aar" "paradox-kush/media@$COMMIT"
done
cp "$FFMPEG_AAR" "$OUT/lib-decoder-ffmpeg-release.aar"
FFMPEG_SRC_SHA=$(shasum -a 256 "$FFMPEG_AAR" | cut -d' ' -f1)
stamp "$OUT/lib-decoder-ffmpeg-release.aar" "lib-decoder-ffmpeg-release.aar" \
  "external:NuvioTV ffmpeg-decoder-downmix (input sha256 $FFMPEG_SRC_SHA)"

{
  echo "# Tuvora media3 AAR set. Generated by tuvora/build-aars.sh; do not edit."
  echo "engine_commit=$COMMIT"
  echo "engine_version=$VERSION"
  echo "stock_tag=$STOCK_TAG"
  echo "source=https://github.com/paradox-kush/media"
  echo "ffmpeg_input=NuvioTV :ffmpeg-decoder-downmix AAR, input sha256 $FFMPEG_SRC_SHA"
  echo "# sha256  artifact"
  (cd "$OUT" && shasum -a 256 ./*.aar | sed 's#\./##' | sort -k2)
} > "$OUT/MANIFEST.txt"

echo "Built $VERSION into $OUT"
cat "$OUT/MANIFEST.txt"
