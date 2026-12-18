#!/data/data/com.termux/files/usr/bin/bash
set -Eeuo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
DEFAULT_PROJ_DIR="$(cd -- "$SCRIPT_DIR/.." && pwd -P)"
PROJ_DIR="${LOCALFM_PROJ_DIR:-$DEFAULT_PROJ_DIR}"
AB_BUILD="${LOCALFM_AB_BUILD:-/data/data/com.termux/files/home/android-build/bin/ab-build.sh}"
AB_SDK_ROOT="${LOCALFM_SDK_ROOT:-/data/data/com.termux/files/home/android-sdk}"
PROFILE="${LOCALFM_AB_PROFILE:-max-latest}"
PKG="dev.bosz.localfm"

usage() {
  cat <<'USAGE'
Local FM Build Wrapper (trỏ hệ build ~/android-build/bin/ab-build.sh)

Cách dùng:
  build.sh --check
  build.sh [debug|release|bundle|all] [--install] [-- <extra-gradle-args...>]

Chế độ:
  debug    (mặc định) :app:assembleDebug + hậu kiểm APK + kiểm 0 ACCESS_NETWORK_STATE
  release  :app:assembleRelease (đọc keystore PKCS12 qua AB_KEYSTORE_*) + hậu kiểm
  bundle   :app:bundleRelease + hậu kiểm AAB (unzip + cấu trúc + jarsigner)
  all      :app:assembleRelease + :app:bundleRelease + hậu kiểm APK & AAB

Tùy chọn:
  --check     Kiểm tra sức khỏe toolchain android-build & trạng thái sạch local.properties
  --install   Cài APK vừa build qua ADB động (CHỈ lấy IP động khớp cứng cổng :5555), mở app và kiểm 0 crash
USAGE
}

die() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }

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
    *)
      EXTRA_ARGS+=("$1"); shift ;;
  esac
done

[ -d "$PROJ_DIR" ] || die "Không thấy thư mục dự án: $PROJ_DIR"
[ -x "$AB_BUILD" ] || die "Không thấy ab-build.sh: $AB_BUILD"
[ ! -f "$PROJ_DIR/local.properties" ] || die "Phát hiện $PROJ_DIR/local.properties (có thể đè SDK của android-build); hãy bỏ tệp này trước khi build."

resolve_aapt2() {
  local bt_dir
  if [ -d "$AB_SDK_ROOT/build-tools" ]; then
    bt_dir="$(find "$AB_SDK_ROOT/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n1)"
    if [ -n "${bt_dir:-}" ] && [ -x "${bt_dir}/aapt2" ]; then
      printf '%s/aapt2\n' "$bt_dir"
      return 0
    fi
  fi
  command -v aapt2 2>/dev/null || die "Không tìm thấy aapt2 ARM64"
}

if [ "$CHECK_ONLY" -eq 1 ]; then
  "$AB_BUILD" --check --profile "$PROFILE"
  AAPT2_BIN="$(resolve_aapt2)"
  printf 'LOCALFM_PROJ=%s\n' "$(realpath "$PROJ_DIR")"
  printf 'LOCALFM_AAPT2=%s\n' "$AAPT2_BIN"
  printf 'LOCALFM_CHECK=PASS\n'
  exit 0
fi

case "$MODE" in
  debug)   TASKS=(":app:assembleDebug") ;;
  release) TASKS=(":app:assembleRelease") ;;
  bundle)  TASKS=(":app:bundleRelease") ;;
  all)     TASKS=(":app:assembleRelease" ":app:bundleRelease") ;;
esac

if [ "$MODE" != "debug" ] && [ -z "${AB_KEYSTORE_PATH:-}" ] && [ -f "$HOME/.android/localfm-release.env" ]; then
  set -a
  # shellcheck disable=SC1090
  source "$HOME/.android/localfm-release.env"
  set +a
fi


run_ab_build_compact() {
  local run_id run_dir wrapper_log gradle_log rc
  local warning_count aapt2_count

  run_id="$(date -u +%Y%m%dT%H%M%SZ)-$$"
  run_dir="$HOME/None/tmp/local-fm/$run_id"
  mkdir -p "$run_dir"
  chmod 700 "$run_dir"

  wrapper_log="$run_dir/ab-build-wrapper.log"

  printf 'BUILD_SESSION=%s\n' "$run_id"
  printf 'AB_BUILD_OUTPUT_LOG=%s\n' "$wrapper_log"

  set +e
  "$AB_BUILD" --project "$PROJ_DIR" --profile "$PROFILE" --verify -- "${TASKS[@]}" --no-daemon --console=plain ${EXTRA_ARGS[@]+"${EXTRA_ARGS[@]}"} >"$wrapper_log" 2>&1
  rc=$?
  set -e

  gradle_log="$(sed -n 's/^BUILD_LOG=//p' "$wrapper_log" | tail -n 1)"

  if [[ "$rc" -eq 0 ]]; then
    printf 'AB_BUILD=PASS\n'

    if [[ -n "$gradle_log" && -f "$gradle_log" ]]; then
      warning_count="$(grep -Eic '(^|[[:space:]])(w:|warning:|deprecated)' "$gradle_log" || true)"
      aapt2_count="$(grep -c 'No package ID 7f found' "$gradle_log" || true)"

      printf 'GRADLE_FULL_LOG=%s\n' "$gradle_log"
      printf 'GRADLE_WARNING_LINES=%s\n' "$warning_count"
      printf 'AAPT2_RESOURCE_LOOKUP_LINES=%s\n' "$aapt2_count"
    fi

    printf '%s\n' '--- BUILD SUMMARY ---'
    grep -Ei '^(PROJECT_REAL=|BUILD_LOG=|GRADLE_TASKS=|GRADLE_BUILD=|APK=|AAB=|ZIPALIGN=|SIGNATURE=|METADATA=|ARTIFACT_VERIFY=|.*_VERIFY=|.*_CHECK=|.*_BUILD=)' \
      "$wrapper_log" | tail -n 35 || true

    printf 'AB_BUILD_OUTPUT_LOG=%s\n' "$wrapper_log"
    return 0
  fi

  printf 'AB_BUILD=FAIL EXIT=%s\n' "$rc" >&2
  printf 'AB_BUILD_OUTPUT_LOG=%s\n' "$wrapper_log" >&2

  if [[ -n "$gradle_log" && -f "$gradle_log" ]]; then
    printf '%s\n' '--- GRADLE FAILURE CONTEXT: LAST 100 LINES ---' >&2
    tail -n 100 "$gradle_log" >&2
  fi

  printf '%s\n' '--- AB-BUILD FAILURE CONTEXT: LAST 35 LINES ---' >&2
  tail -n 35 "$wrapper_log" >&2

  return "$rc"
}

run_ab_build_compact


AAPT2_BIN="$(resolve_aapt2)"
APK_TO_CHECK=()
case "$MODE" in
  debug)
    APK_TO_CHECK=("$PROJ_DIR/app/build/outputs/apk/debug/app-debug.apk")
    ;;
  release|all)
    if [ -f "$PROJ_DIR/app/build/outputs/apk/release/app-release.apk" ]; then
      APK_TO_CHECK=("$PROJ_DIR/app/build/outputs/apk/release/app-release.apk")
    elif [ -f "$PROJ_DIR/app/build/outputs/apk/release/app-release-unsigned.apk" ]; then
      APK_TO_CHECK=("$PROJ_DIR/app/build/outputs/apk/release/app-release-unsigned.apk")
    fi
    ;;
esac

for apk in "${APK_TO_CHECK[@]}"; do
  [ -s "$apk" ] || die "Không thấy APK đầu ra: $apk"
  PERM_OUT="$("$AAPT2_BIN" dump permissions "$apk" 2>&1)"
  if printf '%s\n' "$PERM_OUT" | grep -q 'android\.permission\.ACCESS_NETWORK_STATE'; then
    printf '%s\n' "$PERM_OUT" >&2
    die "APK chứa android.permission.ACCESS_NETWORK_STATE: $apk"
  fi
  printf 'LOCALFM_PERM_CHECK=PASS (0 ACCESS_NETWORK_STATE) APK=%s\n' "$apk"
done

if [ "$DO_INSTALL" -eq 1 ]; then
  [ "${#APK_TO_CHECK[@]}" -ge 1 ] || die "Chế độ $MODE không có APK để cài (--install chỉ áp dụng cho debug/release/all)"
  TARGET_APK="${APK_TO_CHECK[0]}"
  DEV="$(timeout 15 adb devices 2>/dev/null | awk 'NR>1 && $2=="device" && $1 ~ /:5555$/ {print $1; exit}' || true)"
  if [ -z "$DEV" ] && [ -f "$HOME/.bashrc" ]; then
    (
      set +Eeuo pipefail
      source "$HOME/.bashrc" </dev/null >/dev/null 2>&1 || true
      if declare -F adbb >/dev/null 2>&1; then
        adbb >/dev/null 2>&1 || true
      fi
    ) || true
    DEV="$(timeout 15 adb devices 2>/dev/null | awk 'NR>1 && $2=="device" && $1 ~ /:5555$/ {print $1; exit}' || true)"
  fi
  [ -n "$DEV" ] || die "Không thấy thiết bị ADB nào đang kết nối ở cổng :5555 (luật cứng: luôn check adb devices lấy IP động chỉ khớp cứng cổng :5555)"

  BADGING="$("$AAPT2_BIN" dump badging "$TARGET_APK")"
  APK_VER="$(printf '%s\n' "$BADGING" | sed -n "s/^package: name='[^']*' versionCode='[0-9]*' versionName='\([^']*\)'.*/\1/p")"
  printf 'LOCALFM_INSTALL_DEVICE=%s APK=%s\n' "$DEV" "$TARGET_APK"
  timeout 45 adb -s "$DEV" install -r "$TARGET_APK" | tr -d '\r' | grep -q '^Success$' || die "adb install thất bại"
  timeout 15 adb -s "$DEV" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  timeout 20 adb -s "$DEV" shell am start -W -n "$PKG/.MainActivity" | tr -d '\r' | grep -q 'Status: ok' || die "am start thất bại"
  sleep 3
  PID="$(timeout 15 adb -s "$DEV" shell pidof "$PKG" 2>/dev/null | tr -d '\r' || true)"
  INST_VER="$(timeout 15 adb -s "$DEV" shell dumpsys package "$PKG" 2>/dev/null | tr -d '\r' | grep -m1 'versionName=' || true)"
  CRASH="$(timeout 15 adb -s "$DEV" shell logcat -d -b crash -t 100 2>/dev/null | grep -i "$PKG" || true)"
  [ -n "$PID" ] || die "App không giữ được PID sống sau khi mở"
  [ -z "$APK_VER" ] || printf '%s\n' "$INST_VER" | grep -q "versionName=$APK_VER" || die "Lệch versionName sau khi cài ($INST_VER vs $APK_VER)"
  if [ -n "$CRASH" ]; then
    printf '%s\n' "$CRASH" >&2
    die "Phát hiện crash trong logcat"
  fi
  printf 'LOCALFM_RUNTIME_CHECK=PASS pid=%s %s\n' "$PID" "$INST_VER"
fi

printf 'LOCALFM_BUILD=PASS mode=%s\n' "$MODE"
