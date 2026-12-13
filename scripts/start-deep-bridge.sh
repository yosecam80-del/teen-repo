#!/data/data/com.termux/files/usr/bin/env bash
set -euo pipefail

PKG="dev.bosz.localfm"

# Cong gac dau script: chay adbb de luon co ket noi ADB dong
run_adbb_gate() {
  if declare -F adbb >/dev/null 2>&1; then
    adbb
    return $?
  fi
  [ -f "$HOME/.bashrc" ] || { echo "ERR: Khong thay ~/.bashrc de nap ham adbb"; return 1; }
  (
    set +euo pipefail
    source "$HOME/.bashrc" </dev/null >/dev/null 2>&1 || true
    declare -F adbb >/dev/null 2>&1 || { echo "ERR: Khong thay ham adbb trong ~/.bashrc"; exit 1; }
    adbb
  )
}

if ! run_adbb_gate; then
  echo "ERR: adbb that bai — chay tay 'adbb -k' ben ngoai de khoa cong 5555 roi chay lai."
  exit 1
fi

DEV="$(timeout 10 adb devices 2>&1 | tr -d '\r' | awk 'NR>1 && $2=="device" && $1 ~ /:5555$/ {print $1; exit}')"
if [ -z "$DEV" ]; then
  echo "ERR: adbb xong nhung khong lay duoc thiet bi ADB o trang thai device."
  exit 1
fi

echo "ADB_DEV=$DEV"

timeout 20 adb -s "$DEV" shell sh -s <<'REMOTE_EOF' | tr -d '\r'
set -e
PKG="dev.bosz.localfm"
PIDFILE="/data/local/tmp/localfm_deep_bridge.pid"
LOGFILE="/data/local/tmp/localfm_deep_bridge.log"

APK_PATH="$(pm path "$PKG" | head -n 1 | sed 's/^package://')"
[ -n "$APK_PATH" ] || { echo "ERR: Chua cai $PKG"; exit 1; }

APP_UID="$(dumpsys package "$PKG" | grep -E 'appId=|userId=' | head -n 1 | sed -E 's/.*(appId|userId)=([0-9]+).*/\2/')"
[ -n "$APP_UID" ] || { echo "ERR: Khong doc duoc UID cua $PKG"; exit 1; }

# Tat tram cu neu con chay (nhanh qua PIDFILE + ps -A, khong tu giet vo sh)
if [ -f "$PIDFILE" ]; then
  OLD_PID="$(cat "$PIDFILE" 2>/dev/null || true)"
  if [ -n "$OLD_PID" ] && kill -0 "$OLD_PID" 2>/dev/null; then
    kill "$OLD_PID" 2>/dev/null || true
    sleep 0.3
  fi
  rm -f "$PIDFILE"
fi
ps -A -o PID,ARGS 2>/dev/null | while read -r op args; do
  case "$args" in
    *app_process*dev.bosz.localfm.DeepBridgeDaemon*)
      [ "$op" = "$$" ] && continue
      kill "$op" 2>/dev/null || true
      ;;
  esac
done || true
rm -f "$LOGFILE"

# Khoi chay tram phu tro duoi nen (tach hoan toan khoi phien shell)
CLASSPATH="$APK_PATH" nohup /system/bin/app_process64 /system/bin dev.bosz.localfm.DeepBridgeDaemon "--app-uid=$APP_UID" </dev/null >"$LOGFILE" 2>&1 &
DAEMON_PID=$!
echo "$DAEMON_PID" > "$PIDFILE"

# Doi tram day Binder sang local-fm thanh cong (toi da 6 giay)
READY=0
for i in 1 2 3 4 5 6 7 8 9 10 11 12; do
  if grep -q "DEEP_BRIDGE_READY" "$LOGFILE" 2>/dev/null; then
    READY=1
    break
  fi
  if ! kill -0 "$DAEMON_PID" 2>/dev/null; then
    break
  fi
  sleep 0.5
done

if [ "$READY" -ne 1 ] || ! kill -0 "$DAEMON_PID" 2>/dev/null; then
  echo "ERR: Tram phu tro khong len song!"
  cat "$LOGFILE" 2>/dev/null || true
  exit 1
fi

cat "$LOGFILE"
REMOTE_EOF
