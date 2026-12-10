#!/data/data/com.termux/files/usr/bin/bash
set -u

MODEL_ID="${1:-}"
MODELS_ROOT="/storage/emulated/0/LocalFM/models"
mkdir -p "$MODELS_ROOT"

if [ -z "$MODEL_ID" ]; then
  echo "Dung: download-model.sh <model_id>"
  exit 1
fi

STATUS_FILE="$MODELS_ROOT/.dl_${MODEL_ID}.status"
LOCK_FILE="$MODELS_ROOT/.dl_${MODEL_ID}.lock"

write_status() {
  local st="$1" pct="$2" done_f="$3" tot_f="$4" msg="$5"
  printf '%s|%s|%s|%s|%s\n' "$st" "$pct" "$done_f" "$tot_f" "$msg" > "${STATUS_FILE}.tmp" \
    && mv -f "${STATUS_FILE}.tmp" "$STATUS_FILE"
}

if [ -f "$LOCK_FILE" ]; then
  OLD_PID="$(cat "$LOCK_FILE" 2>/dev/null || true)"
  if [ -n "$OLD_PID" ] && kill -0 "$OLD_PID" 2>/dev/null; then
    echo "Model $MODEL_ID dang tai (PID=$OLD_PID)"
    exit 0
  fi
fi
echo "$$" > "$LOCK_FILE"
trap 'rm -f "$LOCK_FILE"' EXIT

REPO=""
FILES=()
case "$MODEL_ID" in
  siglip2)
    REPO="onnx-community/siglip2-base-patch16-224-ONNX"
    FILES=("config.json" "preprocessor_config.json" "tokenizer.model" "onnx/vision_model_int8.onnx" "onnx/text_model_int8.onnx")
    ;;
  siglip2-large-256)
    REPO="onnx-community/siglip2-large-patch16-256-ONNX"
    FILES=("config.json" "preprocessor_config.json" "tokenizer.model" "onnx/vision_model_int8.onnx" "onnx/text_model_int8.onnx")
    ;;
  siglip2-so400m)
    REPO="onnx-community/siglip2-so400m-patch14-384-ONNX"
    FILES=("config.json" "preprocessor_config.json" "tokenizer.model" "onnx/vision_model_int8.onnx" "onnx/text_model_int8.onnx")
    ;;
  whisper-small)
    REPO="onnx-community/whisper-small"
    FILES=("config.json" "preprocessor_config.json" "vocab.json" "onnx/encoder_model_fp16.onnx" "onnx/decoder_model_merged_int8.onnx")
    ;;
  whisper-base)
    REPO="onnx-community/whisper-base"
    FILES=("config.json" "preprocessor_config.json" "vocab.json" "onnx/encoder_model_fp16.onnx" "onnx/decoder_model_merged_int8.onnx")
    ;;
  whisper-tiny)
    REPO="onnx-community/whisper-tiny"
    FILES=("config.json" "preprocessor_config.json" "vocab.json" "onnx/encoder_model_fp16.onnx" "onnx/decoder_model_merged_int8.onnx")
    ;;
  phowhisper-base)
    REPO="onnx-community/PhoWhisper-base-ONNX"
    FILES=("config.json" "preprocessor_config.json" "vocab.json" "onnx/encoder_model_fp16.onnx" "onnx/decoder_model_merged_int8.onnx")
    ;;
  *)
    write_status "ERROR" "0" "0" "0" "Model không có trong danh sách hỗ trợ: $MODEL_ID"
    exit 1
    ;;
esac

DEST_DIR="$MODELS_ROOT/$MODEL_ID"
mkdir -p "$DEST_DIR"
BASE_URL="https://huggingface.co/$REPO/resolve/main"
TOTAL="${#FILES[@]}"
DONE=0

write_status "DOWNLOADING" "1" "0" "$TOTAL" "Khởi tạo thư mục $MODEL_ID..."

for REL in "${FILES[@]}"; do
  BN="$(basename "$REL")"
  OUT="$DEST_DIR/$BN"
  PART="$DEST_DIR/.${BN}.part"
  PCT=$(( DONE * 100 / TOTAL ))
  if [ -s "$OUT" ]; then
    DONE=$(( DONE + 1 ))
    PCT=$(( DONE * 100 / TOTAL ))
    write_status "DOWNLOADING" "$PCT" "$DONE" "$TOTAL" "Đã có sẵn $BN ($DONE/$TOTAL)"
    continue
  fi
  write_status "DOWNLOADING" "$PCT" "$DONE" "$TOTAL" "Đang tải $BN ($((DONE+1))/$TOTAL)..."
  if ! curl -fL -C - --retry 3 --connect-timeout 20 --silent --show-error -o "$PART" "$BASE_URL/$REL"; then
    write_status "ERROR" "$PCT" "$DONE" "$TOTAL" "Lỗi tải $BN (kiểm tra mạng rồi bấm Tải lại để nối tiếp)"
    exit 1
  fi
  mv -f "$PART" "$OUT"
  DONE=$(( DONE + 1 ))
  PCT=$(( DONE * 100 / TOTAL ))
  write_status "DOWNLOADING" "$PCT" "$DONE" "$TOTAL" "Xong $BN ($DONE/$TOTAL)"
done

write_status "DONE" "100" "$TOTAL" "$TOTAL" "Tải xong $MODEL_ID — sẵn sàng chọn dùng!"
exit 0
