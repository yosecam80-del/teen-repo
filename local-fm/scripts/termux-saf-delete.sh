#!/data/data/com.termux/files/usr/bin/bash
set -Eeuo pipefail

fail() {
    printf 'LOCALFM_SAF_DELETE=FAIL: %s\n' "$*" >&2
    exit 1
}

[[ "$#" -eq 2 ]] || fail "Sai số lượng tham số"

TARGET="${1%/}"
PARENT="${2%/}"

[[ -n "$TARGET" && -n "$PARENT" ]] || fail "Đường dẫn rỗng"
[[ -d "$HOME" && ! -L "$HOME" ]] || fail "HOME không hợp lệ hoặc là symlink"

HOME_REAL="$(cd -P -- "$HOME" && pwd -P)"
[[ "$HOME" == "$HOME_REAL" ]] || fail "HOME không phải đường dẫn vật lý chuẩn"

[[ "$TARGET" == "$HOME_REAL/"* ]] ||
    fail "Từ chối xóa ngoài Termux HOME"
[[ "$PARENT" == "$HOME_REAL" || "$PARENT" == "$HOME_REAL/"* ]] ||
    fail "Parent nằm ngoài Termux HOME"
[[ "${TARGET%/*}" == "$PARENT" ]] ||
    fail "Document ID không thuộc parentDocumentId đã truyền"
[[ "$TARGET" != "$HOME_REAL" ]] ||
    fail "Từ chối xóa gốc HOME"

RELATIVE="${TARGET#"$HOME_REAL"/}"
[[ -n "$RELATIVE" ]] || fail "Không có đường dẫn tương đối"

IFS='/' read -r -a PARTS <<< "$RELATIVE"
[[ "${#PARTS[@]}" -gt 0 ]] || fail "Đường dẫn không hợp lệ"

CUR="$HOME_REAL"
LAST_INDEX=$((${#PARTS[@]} - 1))

for ((i = 0; i <= LAST_INDEX; i++)); do
    PART="${PARTS[$i]}"

    [[ -n "$PART" && "$PART" != "." && "$PART" != ".." ]] ||
        fail "Phát hiện thành phần đường dẫn không hợp lệ"

    CUR="$CUR/$PART"

    if (( i < LAST_INDEX )); then
        [[ ! -L "$CUR" ]] ||
            fail "Phát hiện symlink trong đường dẫn cha; giữ nguyên nguồn"
        [[ -d "$CUR" ]] ||
            fail "Thành phần cha không phải thư mục tồn tại"
    else
        [[ -e "$CUR" || -L "$CUR" ]] ||
            fail "Nguồn không còn tồn tại"
    fi
done

[[ -d "$PARENT" && ! -L "$PARENT" ]] ||
    fail "Parent không phải thư mục an toàn"

# rm -rf không đi theo symlink con; symlink con bị gỡ như một directory entry.
if ! rm -rf -- "$TARGET"; then
    fail "Lệnh xóa nguồn thất bại"
fi

[[ ! -e "$TARGET" && ! -L "$TARGET" ]] ||
    fail "Nguồn vẫn còn sau thao tác xóa"

printf 'LOCALFM_SAF_DELETE=OK\n'
