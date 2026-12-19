#!/data/data/com.termux/files/usr/bin/bash
set -Eeuo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
DEFAULT_PROJ_DIR="$(cd -- "$SCRIPT_DIR/.." && pwd -P)"
PROJ_DIR="${LOCALFM_PROJ_DIR:-$DEFAULT_PROJ_DIR}"
SDK_ROOT="${LOCALFM_SDK_ROOT:-$HOME/android-sdk}"
JAVA_HOME="${LOCALFM_JAVA_HOME:-$PREFIX/lib/jvm/java-21-openjdk}"
GRADLE_BIN="${LOCALFM_GRADLE_BIN:-$PREFIX/bin/gradle}"
PKG="dev.bosz.localfm"
PROFILE_NAME="max-latest"

info() { printf '[INFO] %s\n' "$*"; }
ok()   { printf '[OK] %s\n' "$*"; }
warn() { printf '[WARN] %s\n' "$*" >&2; }
die()  { printf '[FAIL] %s\n' "$*" >&2; exit 2; }

need_cmd() {
  local c
  for c in "$@"; do
    command -v "$c" >/dev/null 2>&1 || die "Thiếu lệnh bắt buộc: $c"
  done
}

is_arm64_elf() {
  local desc
  [ -e "$1" ] || return 1
  desc="$(file -Lb "$1" 2>/dev/null || true)"
  printf '%s' "$desc" | grep -qi 'ARM aarch64'
}

latest_dir() {
  local root="$1"
  shift
  [ -d "$root" ] || return 1
  find "$root" -mindepth 1 -maxdepth 1 -type d "$@" \
    -exec basename {} \; 2>/dev/null | sort -V | tail -n 1
}

usage() {
  cat <<'USAGE'
Local FM Standalone Build Orchestrator

Cách dùng:
  build.sh --check
  build.sh [debug|release|bundle|all] [--install] [-- <extra-gradle-args...>]

Chế độ:
  debug    :app:assembleDebug, hậu kiểm APK và quyền
  release  :app:assembleRelease, hậu kiểm APK
  bundle   :app:bundleRelease, hậu kiểm AAB
  all      assembleRelease + bundleRelease, hậu kiểm APK và AAB

Tùy chọn:
  --check     Kiểm tra toolchain, không chạy Gradle build
  --install   Cài APK qua ADB, mở app và kiểm tra PID/crash
USAGE
}

MODE="debug"
CHECK_ONLY=0
DO_INSTALL=0
EXTRA_ARGS=()

while [ "$#" -gt 0 ]; do
  case "$1" in
    --help|-h) usage; exit 0 ;;
    --check) CHECK_ONLY=1; shift ;;
    --install) DO_INSTALL=1; shift ;;
    debug|release|bundle|all) MODE="$1"; shift ;;
    --)
      shift
      while [ "$#" -gt 0 ]; do EXTRA_ARGS+=("$1"); shift; done
      ;;
    *) EXTRA_ARGS+=("$1"); shift ;;
  esac
done

need_cmd bash realpath date mkdir chmod mktemp cp mv rm
need_cmd file grep sort find tail head sed awk stat sha256sum
need_cmd java timeout unzip zipinfo jarsigner
need_cmd tee

[ -d "$PROJ_DIR" ] || die "Không thấy thư mục dự án: $PROJ_DIR"
[ -d "$SDK_ROOT" ] || die "Không thấy Android SDK: $SDK_ROOT"
[ -x "$GRADLE_BIN" ] || die "Gradle không executable: $GRADLE_BIN"
[ -x "$JAVA_HOME/bin/java" ] || die "Java không executable: $JAVA_HOME/bin/java"
[ ! -f "$PROJ_DIR/local.properties" ] ||
  die "Phát hiện local.properties; file này có thể ghi đè SDK path."

BT_VERSION="${LOCALFM_BUILD_TOOLS_VERSION:-auto}"
PLATFORM_API="${LOCALFM_PLATFORM_API:-auto}"

if [ "$BT_VERSION" = "auto" ]; then
  BT_VERSION="$(latest_dir "$SDK_ROOT/build-tools")"
fi
[ -n "$BT_VERSION" ] || die "Không tìm thấy Android Build-tools."

if [ "$PLATFORM_API" = "auto" ]; then
  PLATFORM_DIR="$(latest_dir "$SDK_ROOT/platforms" -name "android-*")"
  PLATFORM_API="${PLATFORM_DIR#android-}"
else
  PLATFORM_DIR="android-$PLATFORM_API"
fi

BT_DIR="$SDK_ROOT/build-tools/$BT_VERSION"
PLATFORM_DIR="$SDK_ROOT/platforms/$PLATFORM_DIR"
[ -d "$BT_DIR" ] || die "Không thấy Build-tools: $BT_DIR"
[ -f "$PLATFORM_DIR/android.jar" ] || die "Không thấy android.jar: $PLATFORM_DIR/android.jar"

for tool in aapt aapt2 aidl zipalign; do
  [ -x "$BT_DIR/$tool" ] || die "Thiếu executable: $BT_DIR/$tool"
  is_arm64_elf "$BT_DIR/$tool" || die "$tool không phải ELF ARM64 hợp lệ."
done

for tool in d8 apksigner; do
  [ -x "$BT_DIR/$tool" ] || die "Thiếu executable: $BT_DIR/$tool"
done

export JAVA_HOME
export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
export PATH="$JAVA_HOME/bin:$BT_DIR:$PATH"

AAPT_BIN="$BT_DIR/aapt"
AAPT2_BIN="$BT_DIR/aapt2"
ZIPALIGN_BIN="$BT_DIR/zipalign"
APKSIGNER_BIN="$BT_DIR/apksigner"

info "Profile logic: $PROFILE_NAME"
info "Project: $(realpath "$PROJ_DIR")"
info "SDK: $SDK_ROOT"
info "Java: $JAVA_HOME"
info "Gradle: $GRADLE_BIN"
info "Build-tools: $BT_VERSION"
info "Platform: $PLATFORM_API"

if [ "$CHECK_ONLY" -eq 1 ]; then
  java -version
  "$GRADLE_BIN" --version
  ok "LOCALFM_CHECK=PASS"
  printf 'LOCALFM_PROJ=%s\nLOCALFM_AAPT2=%s\n' \
    "$(realpath "$PROJ_DIR")" "$AAPT2_BIN"
  exit 0
fi

case "$MODE" in
  debug)   TASKS=(":app:assembleDebug") ;;
  release) TASKS=(":app:assembleRelease") ;;
  bundle)  TASKS=(":app:bundleRelease") ;;
  all)     TASKS=(":app:assembleRelease" ":app:bundleRelease") ;;
  *) die "Mode không hợp lệ: $MODE" ;;
esac

if [ "$MODE" != "debug" ] &&
   [ -z "${AB_KEYSTORE_PATH:-}" ] &&
   [ -f "$HOME/.android/localfm-release.env" ]; then
  set -a
  # shellcheck disable=SC1090
  source "$HOME/.android/localfm-release.env"
  set +a
fi

RUN_ID="$(date -u +%Y%m%dT%H%M%SZ)-$$"
RUN_DIR="$HOME/None/tmp/local-fm/$RUN_ID"
mkdir -p "$RUN_DIR"
chmod 700 "$RUN_DIR"
GRADLE_LOG="$RUN_DIR/gradle-full.log"
STAMP="$RUN_DIR/build-start.stamp"
touch "$STAMP"

printf 'BUILD_SESSION=%s\nBUILD_LOG=%s\n' "$RUN_ID" "$GRADLE_LOG"

GRADLE_ARGS=(
  -Pandroid.aapt2FromMavenOverride="$AAPT2_BIN"
  "${TASKS[@]}"
  --no-daemon
  --console=plain
  "${EXTRA_ARGS[@]}"
)

cd -- "$PROJ_DIR"
"$GRADLE_BIN" --version > "$RUN_DIR/gradle-version.log" 2>&1

"$GRADLE_BIN" \
  -Pandroid.aapt2FromMavenOverride="$AAPT2_BIN" \
  "${TASKS[@]}" --no-daemon --console=plain "${EXTRA_ARGS[@]}" \
  > "$GRADLE_LOG" 2>&1 &
GRADLE_PID=$!

BUILD_START_EPOCH="$(date +%s)"
LAST_HEARTBEAT=0
while kill -0 "$GRADLE_PID" 2>/dev/null; do
  NOW="$(date +%s)"
  if (( NOW - LAST_HEARTBEAT >= 30 )); then
    printf '[BUILD] Gradle vẫn đang chạy; PID=%s; elapsed=%ss\n' \
      "$GRADLE_PID" "$((NOW - BUILD_START_EPOCH))"
    LAST_HEARTBEAT="$NOW"
  fi
  sleep 5
done

set +e
wait "$GRADLE_PID"
GRADLE_RC=$?
set -e

if [ "$GRADLE_RC" -ne 0 ]; then
  printf 'GRADLE_BUILD=FAIL EXIT=%s\n' "$GRADLE_RC" >&2
  printf '%s\n' '--- GRADLE FAILURE CONTEXT: LAST 100 LINES ---' >&2
  tail -n 100 "$GRADLE_LOG" >&2
  printf 'GRADLE_FULL_LOG=%s\n' "$GRADLE_LOG" >&2
  exit "$GRADLE_RC"
fi

ok "GRADLE_BUILD=PASS"
WARNING_COUNT="$(grep -Eic '(^|[[:space:]])(w:|warning:|deprecated)' "$GRADLE_LOG" || true)"
AAPT2_COUNT="$(grep -c 'No package ID 7f found' "$GRADLE_LOG" || true)"
printf 'GRADLE_WARNING_LINES=%s\nAAPT2_RESOURCE_LOOKUP_LINES=%s\n' \
  "$WARNING_COUNT" "$AAPT2_COUNT"

APK_TO_CHECK=()
AAB_TO_CHECK=()

case "$MODE" in
  debug)
    APK_TO_CHECK=("$PROJ_DIR/app/build/outputs/apk/debug/app-debug.apk")
    ;;
  release|all)
    RELEASE_APK="$PROJ_DIR/app/build/outputs/apk/release/app-release.apk"
    UNSIGNED_APK="$PROJ_DIR/app/build/outputs/apk/release/app-release-unsigned.apk"
    if [ -s "$RELEASE_APK" ]; then
      APK_TO_CHECK=("$RELEASE_APK")
    elif [ -s "$UNSIGNED_APK" ]; then
      APK_TO_CHECK=("$UNSIGNED_APK")
    fi
    ;;
esac

case "$MODE" in
  bundle|all)
    AAB_TO_CHECK=("$PROJ_DIR/app/build/outputs/bundle/release/app-release.aab")
    ;;
esac

for apk in "${APK_TO_CHECK[@]}"; do
  [ -s "$apk" ] || die "Không thấy APK đầu ra: $apk"

  "$ZIPALIGN_BIN" -c -v 4 "$apk" > "$RUN_DIR/zipalign.log" 2>&1 ||
    die "ZIPALIGN_VERIFY=FAIL: $apk"

  "$APKSIGNER_BIN" verify --verbose --print-certs "$apk" \
    > "$RUN_DIR/apksigner.log" 2>&1 ||
    die "SIGNATURE_VERIFY=FAIL: $apk"

  PERM_OUT="$("$AAPT2_BIN" dump permissions "$apk" 2>&1)" ||
    die "Không đọc được permissions từ APK: $apk"

  if printf '%s\n' "$PERM_OUT" |
      grep -q 'android\.permission\.ACCESS_NETWORK_STATE'; then
    printf '%s\n' "$PERM_OUT" >&2
    die "APK chứa ACCESS_NETWORK_STATE: $apk"
  fi

  "$AAPT_BIN" dump badging "$apk" > "$RUN_DIR/apk-badging.log" 2>&1 ||
    die "Không đọc được APK badging: $apk"

  ok "APK_VERIFY=PASS APK=$apk"
  ok "LOCALFM_PERM_CHECK=PASS (0 ACCESS_NETWORK_STATE)"
  printf 'APK_SHA256='
  sha256sum "$apk"
done

for aab in "${AAB_TO_CHECK[@]}"; do
  [ -s "$aab" ] || die "Không thấy AAB đầu ra: $aab"
  unzip -tq "$aab" > "$RUN_DIR/aab-unzip.log" 2>&1 ||
    die "AAB_UNZIP_VERIFY=FAIL: $aab"

  AAB_ENTRIES="$(unzip -Z1 "$aab")"
  for required in \
    BundleConfig.pb \
    base/manifest/AndroidManifest.xml \
    base/resources.pb; do
    printf '%s\n' "$AAB_ENTRIES" | grep -Fxq "$required" ||
      die "AAB thiếu entry bắt buộc: $required"
  done

  printf '%s\n' "$AAB_ENTRIES" |
    grep -Eq '^base/dex/classes([0-9]+)?\.dex$' ||
    die "AAB không có classes.dex trong base/dex."

  JAR_VERIFY="$(jarsigner -verify -verbose -certs "$aab" 2>&1)" ||
    die "AAB_SIGNATURE_VERIFY=FAIL: $aab"
  printf '%s\n' "$JAR_VERIFY" | grep -qi 'jar verified\.' ||
    die "jarsigner không xác nhận AAB đã verified."

  ok "AAB_VERIFY=PASS AAB=$aab"
  printf 'AAB_SHA256='
  sha256sum "$aab"
done

if [ "$DO_INSTALL" -eq 1 ]; then
  [ "${#APK_TO_CHECK[@]}" -ge 1 ] ||
    die "Mode $MODE không có APK để cài."

  need_cmd adb timeout awk tr
  TARGET_APK="${APK_TO_CHECK[0]}"
  DEV="$(timeout 15 adb devices 2>/dev/null |
    awk 'NR>1 && $2=="device" && $1 ~ /:5555$/ {print $1; exit}' || true)"

  if [ -z "$DEV" ] && [ -f "$HOME/.bashrc" ]; then
    (
      set +Eeuo pipefail
      source "$HOME/.bashrc" </dev/null >/dev/null 2>&1 || true
      if declare -F adbb >/dev/null 2>&1; then
        adbb >/dev/null 2>&1 || true
      fi
    ) || true
    DEV="$(timeout 15 adb devices 2>/dev/null |
      awk 'NR>1 && $2=="device" && $1 ~ /:5555$/ {print $1; exit}' || true)"
  fi

  [ -n "$DEV" ] ||
    die "Không thấy ADB device trạng thái device khớp cổng :5555."

  BADGING="$("$AAPT2_BIN" dump badging "$TARGET_APK")"
  APK_VER="$(printf '%s\n' "$BADGING" |
    sed -n "s/^package: name='[^']*' versionCode='[0-9]*' versionName='\\([^']*\\)'.*/\\1/p")"

  printf 'LOCALFM_INSTALL_DEVICE=%s APK=%s\n' "$DEV" "$TARGET_APK"

  timeout 45 adb -s "$DEV" install -r "$TARGET_APK" |
    tr -d '\r' | grep -q '^Success$' ||
    die "adb install thất bại."

  timeout 15 adb -s "$DEV" shell am force-stop "$PKG" \
    >/dev/null 2>&1 || true

  timeout 20 adb -s "$DEV" shell am start -W -n "$PKG/.MainActivity" |
    tr -d '\r' | grep -q 'Status: ok' ||
    die "am start thất bại."

  sleep 3
  PID="$(timeout 15 adb -s "$DEV" shell pidof "$PKG" 2>/dev/null |
    tr -d '\r' || true)"
  INST_VER="$(timeout 15 adb -s "$DEV" shell dumpsys package "$PKG" 2>/dev/null |
    tr -d '\r' | grep -m1 'versionName=' || true)"
  CRASH="$(timeout 15 adb -s "$DEV" shell logcat -d -b crash -t 100 2>/dev/null |
    grep -i "$PKG" || true)"

  [ -n "$PID" ] || die "App không giữ được PID sau khi mở."
  if [ -n "$APK_VER" ]; then
    printf '%s\n' "$INST_VER" | grep -q "versionName=$APK_VER" ||
      die "Lệch versionName sau cài đặt."
  fi
  if [ -n "$CRASH" ]; then
    printf '%s\n' "$CRASH" >&2
    die "Phát hiện crash trong logcat."
  fi

  ok "LOCALFM_RUNTIME_CHECK=PASS pid=$PID $INST_VER"
fi

printf '%s\n' '--- BUILD SUMMARY ---'
grep -Ei '^(> Task |BUILD SUCCESSFUL|BUILD FAILED|w:|warning:)' \
  "$GRADLE_LOG" | tail -n 35 || true
printf 'GRADLE_FULL_LOG=%s\n' "$GRADLE_LOG"
ok "LOCALFM_BUILD=PASS mode=$MODE"
