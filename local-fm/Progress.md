# Progress — Local FM

## 0. Hạ tầng Git & Chuyển đổi Build sang `android-build` (2026-12-10 12:22 +0700)

- **Trạng thái nguồn:** **SẠCH** (Git `main` @ `a048a3c`, baseline trước chuyển đổi `434884d`, chưa gắn remote).
- **Chuyển đổi build hoàn tất (PASS):**
  - Loại bỏ bộ build cũ (`gradlew`, `gradle/wrapper`, `build.gradle`, `settings.gradle`, `app/build.gradle`, `local.properties`, `.gradle`, `.kotlin`, `app/build`, `artifacts/build_verify.sh`) sang `/data/data/com.termux/files/home/None/tmp/local-fm/migrate_ab_20261210_121928_1186/legacy-build-removed`.
  - Nâng cấp sang `android-build` `max-latest` (Gradle `9.9.3` / AGP `9.5.3` Built-in Kotlin `2.5.0` / Compose BOM `2026.12.00` / `compileSdk 37.2` / `targetSdk 37` / `buildTools 37.0.0`).
  - Tạo script build mới ngoài source tại `~/None/active/local-fm/artifacts/build.sh` (gọi `~/android-build/bin/ab-build.sh` + chốt `0 ACCESS_NETWORK_STATE`).
  - **Bằng chứng kiểm chứng:** `artifacts/build.sh debug` PASS (`app-debug.apk`, `62560366` bytes, SHA256 `054b3927edee9860ffa602d634f9dee211e4ad34497f24880b35a525ffb25502`, `zipalign` + `apksigner` + `metadata` + `0 ACCESS_NETWORK_STATE` PASS).
  - Đã cập nhật hướng dẫn build, Git và SHA256 lõi vào `Anchor.md`.
  - **Kiểm chứng thực chiến Bước 1 + Bước 2 (2026-12-10 14:55 +0700):**
    - **Bước 1 — Chạy thật Android 17 (Debug APK):** `artifacts/build.sh debug --install` PASS trên `192.168.1.68:5555` (`targetSdk=37`, `pid=20757`, cold start `616ms`, 0 crash).
    - **Bước 2 — Release R8 + AAB (`tmp-smoke-pkcs12`):** `artifacts/build.sh all` PASS — Release APK `40611977` bytes (`-35.1%` so với Debug `62560366` bytes, SHA256 `ac4d46a307030faea18d0eb08bf0cb3a2d27f9c4382b1ace08ef5627ad458727`, ký PKCS12 v2+v3 + 0 `ACCESS_NETWORK_STATE`); Release AAB `27608510` bytes (SHA256 `a4f84e3edbe59e2008bbe5d28c6a4e2d833339a813b97bb78dfc2cfbe7ba3ec1`, `jar verified.`).


  - **Hoàn thiện sổ neo & dọn dẹp Mức B (2026-12-10 15:18 +0700):** Cập nhật trọn bộ hướng dẫn build Debug + Release (đã PASS, kèm tạo keystore PKCS12, bảng lệnh đủ chế độ và bằng chứng 3 artifact) vào `Anchor.md`; dọn sạch `~/None/tmp/local-fm/` (`2.2G`, `100` mục -> `0` mục; cấu hình gốc vẫn khóa trong Git baseline `434884d`).

  - **Quy ước vận hành ADB & UI Automation (2026-12-13 12:04 +0700):** Mọi lệnh/kịch bản ADB phải dùng **IP động chỉ khớp cứng cổng `:5555`** lấy từ `adb devices` (không hardcode IP, không fallback cổng khác; gọi `adbb` nếu chưa nối `:5555`); mọi lượt chạy **UI automatic qua ADB**, sau khi chạy xong **dù PASS hay FAIL đều phải tự kéo Termux lên tiền cảnh** (`trap ... EXIT` gọi `am start -n com.termux/.app.TermuxActivity`) để báo hiệu hoàn tất.

## 0B. Checkpoint Đợt 1 + 1B + 2A — RAM AI, An toàn & Chính xác Tìm kiếm (2026-12-13 12:38 +0700)

- **Git source (`~/local-fm`):** `main @ eb0dc30` (11 file `+249/-25`, từ `a048a3c`, `0 local.properties`, `0 ACCESS_NETWORK_STATE`).
- **Git hồ sơ 2 sổ (`~/None/active/local-fm`):** `main` (khởi tạo từ `e6c3ec8`, theo dõi `.gitignore`, `Anchor.md`, `Progress.md`).
- **Trụ cột 4 (Mượt — RAM AI `F-010`) — ĐẠT TRẦN (PASS):**
  - Bọc `ReentrantReadWriteLock` (`unloadIfIdle`) trong `Siglip2Engine` & `WhisperAsrEngine`, gắn cờ `AiIndexService.isRunningNow()`, xả tức thì tại `MainActivity.onTrimMemory(TRIM_MEMORY_UI_HIDDEN)` (vượt rào `cached_apps_freezer` Android 17), cộng trần cache đĩa `VideoThumbCache` (`32 MB` / `600` tệp).
  - **Đo động thật trên Android 17 (`192.168.1.6:5555`, Debug APK `SHA256=8723ca8b...`):** Native Heap PSS `512,465 KB` → sau bấm `KEYCODE_HOME` + `5s` tụt thẳng **`36,363 KB` (`-92.9%`)**, Alloc `884,010 → 32,893 KB` (`-96.3%`), Total PSS `763,938 → 222,970 KB`; mở lại gọi `ai_test #2` nạp lại sạch (`text_ok=true`, `vision_ok=true`, `cosine=0.11762665`, `0 crash`).
- **Trụ cột 2 (Chính xác — FTS/OCR) — PASS:**
  - Đồng bộ tách từ `Regex("[^a-z0-9]+")` khớp SQLite FTS4 `simple` tokenizer, chặn ứng viên `subHits < matchWords.size`, xóa sạch `3/3` cảnh báo `Condition is always 'true'`.
  - **Đo động thật:** `fts_test --arg zzz_khong_ton_tai_999` → **`count=0`** (`30ms`, trước lỗi `count=1, sc=55`); `ocr_test --arg zzz_khong_ton_tai_999` → **`count=0`** (`18ms`); truy vấn thật `"địa chỉ ip"` giữ nguyên `FTS 23 hit (180ms)` & `OCR 17 hit (7ms)`.
- **Trụ cột 6 (Xịn — An toàn & Toàn vẹn) — PASS:**
  - Khóa 6 test hook `DeepBridgeProvider` chỉ chạy trên Debug (`FLAG_DEBUGGABLE`), xóa đường dẫn TikTok cá nhân hardcode (`asr_test` không arg → `file_exists=false`); đổi `DeepBridge.normalizePath` sang fail-closed; chặn mất symlink khi move & dọn file ghi dở trong `copyRecursive`; khóa cứng `:5555` trong `scripts/start-deep-bridge.sh`; gắn `maxSdkVersion="32"` cho `READ/WRITE_EXTERNAL_STORAGE` và bỏ `<files-path>` dư trong `file_paths.xml`.
- **Đợt kế tiếp (Đợt 3):** Khảo sát & tối ưu **Trụ cột 4 (Mượt cuộn 120 Hz `F-011`)** + **Trụ cột 5 (Sang UI: nút chạm `>=48dp` `F-012` & nâng cấp Compose API deprecated)**.

## 0C. Checkpoint Đợt 3 (3.0 + 3.2) — Mượt 120 Hz & Sang UI (2026-12-13 16:28 +0700)

- **Git source (`~/local-fm`):** `main @ 5aec7d0` (6 file `+295/-170`, từ `eb0dc30`, `0 local.properties`, `0 ACCESS_NETWORK_STATE`).
- **Trụ cột 5 (Sang — Nút chạm `>=48dp` `F-012` & API 37) — ĐẠT TRẦN (PASS):**
  - Đặt `Modifier.weight(1f)` cụm trái TopBar (`FileBrowserUi.kt`) để trả đủ `>=148dp` cho 3 nút phải; nâng `ModeChip`, `SmallBtn`, nút `⋮` của `FileListRow` và nút `⋮` trên thẻ lưới `FileGridBody` (`MediaGridUi.kt`) đạt chuẩn chạm **`48.0×48.0dp`** kèm `contentDescription` giữ nguyên độ gọn Obsidian/Ember.
  - Dọn API deprecated: `quadraticBezierTo` → `quadraticTo` (`ObsidianTheme.kt`), `LocalLifecycleOwner` sang `androidx.lifecycle.compose` (`MediaViewerUi.kt`), bỏ `WebSettings.databaseEnabled` (`WebRunnerUi.kt`) — **`0` cảnh báo deprecated còn lại ở 3 nhóm đã sửa**.
  - **Đo động thật (`adb exec-out`, `density=520`, Debug APK `SHA256=b04a1697...`):** Màn Home **`0` nút `<48dp`** (`2 → 0`), **`0` thiếu nhãn**, TopBar cân đối 2 mép `[39..1241]`; màn Danh sách/Lưới `'Bộ nhớ'` **`0` nút đầy đủ `<48dp`** (`8 → 0`), 100% nút `⋮` rộng `48.0dp`.
- **Trụ cột 4 (Mượt 120 Hz `F-011`) — PASS (Debug):**
  - Chuyển `obsidianBackdrop` & `emberGlassCard` sang `drawWithCache`; thay `SimpleDateFormat` bằng `DateTimeFormatter` bất biến + tối ưu `formatSize`/`formatGb` (`FileOps.kt`); bọc `remember` cho `getPackageInfo`, `subtitle`, Coil `ImageRequest`, `asImageBitmap()` và `formatSize`; nhấc tính top-5 recent O(N) ra khỏi từng dòng/ô và thêm `contentType`.
  - **Đo động 20 vòng cuộn 120 Hz trên `'Bộ nhớ'` (`eb0dc30` → Đợt 3.2):** `1704 → 1810` khung; `Janky frames` giảm **`10 (0.59%) → 7 (0.39%)`** (**99.61% khung mượt**, `-30%` jank cứng); `Slow UI thread` `10 → 7`; `P50 = 5ms` (`< 8.33ms`), GPU `P99 = 6ms`, `0 crash` (`CRASH_DELTA = 0`). Đuôi `P95/P99` trên Debug sẽ đối chiếu lại sau R8 ở Chặng 4B.
- **Đợt kế tiếp (Đợt 4A → 4B):** Kiểm chứng động `hub_archive_test` (`C1`), rà `runCatching` 5 engine lõi & ngưỡng FTS `223 MB`, rồi vá nốt + build **Release R8 APK & AAB** (`artifacts/build.sh all`) chốt bảng nghiệm thu 6 trụ cột.

## 0D. Checkpoint Đợt 4 (4A + 4B) & Tổng nghiệm thu 6 Trụ cột (2026-12-13 21:25 +0700)

- **Git source (`~/local-fm`):** `main @ e8e6bf1` (3 file `+62/-8` từ `5aec7d0`: `app/proguard-rules.pro`, `FileTransferEngine.kt`, `SearchIndexStore.kt`; `0 local.properties`, `0 ACCESS_NETWORK_STATE`).
- **Vá chốt kỹ thuật Đợt 4B:**
  - Thêm `-keep class dev.bosz.localfm.DeepBridgeDaemon` (+ `$*`) trong `app/proguard-rules.pro` chặn lỗi R8 xóa entry point `app_process64` của vùng `DEEP`.
  - Bổ sung `.onFailure` mở gói `ExecutionException` và cộng bộ đếm lỗi ở cả 7 khối `workerPool.invokeAll` trong `FileTransferEngine.kt` (triệt nguy cơ báo xóa/chuyển thành công giả) và gắn `.onFailure { Log.w(...) }` tại 4 khối DB/PDFBox trong `SearchIndexStore.kt`.
- **Kiểm chứng sống Debug trên Android 17 (`192.168.1.36:5555`, `pid=19572`, `0 crash`):**
  - `app-debug.apk`: `64802664` bytes (`SHA256=0470b91db87b1e2901381ec4f33e3c6e5c368144b650e4a8b3aa88114192063f`), bảo toàn nguyên `249 MB` DB chỉ mục.
  - `hub_archive_test`: `zip_aes_ok=true`, `zip_bad_pwd_blocked=true`, `tgz_ok=true`, `zip_slip_blocked=true`, `slot_b_after_clear=0`, bảo toàn `siglip2 = 4260 → 4260`.
  - `FTS/OCR`: âm tính `zzz_khong_ton_tai_999` → `count=0` (`32ms`/`18ms`), dương tính `"địa chỉ ip"` → `23` hit.
  - `DEEP` (`scripts/start-deep-bridge.sh` + `self_test`): `connected=true`, `daemon_uid=2000`, khớp độc lập 1-đối-1 **`Android/data = 143/143`** và **`Android/obb = 5/5`**, `data_err=''`, `obb_err=''`.
- **Kiểm chứng xuất xưởng Release R8 (`artifacts/build.sh all`, smoke PKCS12 tạm đã xóa sạch, không cài đè Debug):**
  - `app-release.apk`: `40611961` bytes (`-37.3%`, `v2+v3`, `0 ACCESS_NETWORK_STATE`, `SHA256=2060252b35f122480d73d7fc3175b36dc84b78709c5356df51bbbf0350ea9440`).
  - `app-release.aab`: `27634913` bytes (`ZIP/AAB_STRUCTURE=PASS`, `jar verified.`, `SHA256=af9a25ea779145f72a0039a678a5138c3c141cf4c8cd3c39b1e21f6cae2bac48`).
  - Soi lõi DEX sau R8: `dex_count=1`, giữ nguyên `Ldev/bosz/localfm/DeepBridgeDaemon;` & `Lai/onnxruntime/OrtSession;`, `R8_MISSING_RULES=EMPTY_OR_NONE`.
- **Bảng nghiệm thu 6 Trụ cột (`a048a3c` → `e8e6bf1`):**
  | Trụ cột | Kết quả chốt | Bằng chứng đo động |
  | :--- | :---: | :--- |
  | 1. Nhanh | **PASS** | Hot `45ms`, OCR `7ms`, FTS `180ms` (có trần trích xuất `512KB`/`25MB`/`40p`), Release R8 `-37.3%` (`40.6 MB`, 1 DEX). |
  | 2. Chính xác | **PASS** | FTS/OCR `0` dương tính giả, `hub_archive_test` PASS, `DEEP` khớp `143/143` data & `5/5` obb, 7 `invokeAll` không nuốt lỗi. |
  | 3. Thông minh | **PASS** | ONNX API 37 PASS (`SigLIP2` + `Whisper` + `MLKit OCR`), cô lập slot bảo toàn `4260` vector, tự xả/nạp sạch. |
  | 4. Mượt mà | **PASS** | `F-010`: Native RAM AI `-92.9%` (`512.5 → 36.4 MB` sau `HOME 5s`); `F-011`: `99.61%` khung mượt 120 Hz (`Janky 0.39%`, `P50=5ms`). |
  | 5. Sang | **PASS** | `F-012`: `0` nút `<48dp` trên Home & `'Bộ nhớ'`, TopBar cân `[39..1241]`, `0` thiếu nhãn, sạch deprecated ở 3 nhóm. |
  | 6. Xịn | **PASS** | Khóa 6 test hook bản Release, `normalizePath` fail-closed, cứng `:5555`, `0 ACCESS_NETWORK_STATE`, giữ trọn quyền cá nhân, Release R8 DEX PASS, `0 crash`. |

## 0E. Checkpoint Chặng C + B1 — Dọn 5.8 GB & Lên Release R8 Chính Chủ (2026-12-14 00:07 +0700)

- **Git source (`~/local-fm`):** `main @ 5143476` (6 file từ `e8e6bf1`: mới `LocalDataBackup.kt` + 5 file `AudioAsrStore.kt`, `FileBrowserUi.kt`, `MediaOcrStore.kt`, `SearchIndexStore.kt`, `SemanticAiStore.kt`; `0 local.properties`).
- **Chặng C (PASS):** Xóa 23 thư mục ngày `2026-12-04` trong `~/None/backup/local-fm` (`5.7G → 21M`, giải phóng `~5,804 MB`, còn 41 thư mục nhỏ & `BACKUP.sha256` sổ neo `OK`).
- **Chặng B1 (PASS 5/5 trên Android 17 `192.168.1.90:5555`):**
  - Tạo keystore cố định `~/.android/localfm-release.p12` (`mode=600`, `CN=Local FM Personal`) + tự nạp env trong `artifacts/build.sh`.
  - Thêm nút `💾 Sao lưu / Khôi phục DB` (`LocalDataBackup.kt`) + `checkpointForBackup()`/`closeAndReset()` cho 4 DB singleton; build `app-release.apk` (`40628345` bytes, SHA256 `f45846e383a06cc3562ac94cb30e6f3d05d652964bd7ce0171e58228faf0755d`, `0 ACCESS_NETWORK_STATE`, `1` DEX giữ `DeepBridgeDaemon` & `OrtSession`).
  - Trích xuất & xác minh `8/8 SHA-256` (`269.1 MiB`, `PRAGMA integrity_check=ok`), gỡ Debug, cài Release R8 chính chủ (non-debuggable, `fts_test` trả `SecurityException`), khôi phục thành công qua hộp thoại mới (`2s`), xác minh `AI Hub` đọc lại **`4260`** vector `SigLIP2`.
  - **Đo động thực chiến trên Release R8:**
    - **120 Hz (`'Bộ nhớ'`, 20 vòng):** `1,968` khung · **Janky `1 (0.05%)` (`99.95%` mượt)** · Legacy `6 (0.30%)` · **`Slow UI thread = 0`** · **P50 `5ms` / P90 `6ms` / P95 `6ms` / P99 `8ms`** · GPU P99 **`4ms`**.
    - **Vùng `DEEP`:** `DEEP_BRIDGE_READY uid=2000`, màn `'● Vùng sâu'` hiển thị sống `142 TM` (`com.android.deskclock`, `com.google.android.apps.maps`, `com.shopee.vn`, `com.zing.zalo`...).
    - **UI Sang & RAM:** Home & `'Bộ nhớ'` `0` nút `<48dp`, `0` thiếu nhãn, cân `[39..1241]`; sau `HOME 5s`: `Native Heap = 28.1 MB`, `TOTAL PSS = 108.4 MB`; `CRASH_DELTA = 0`.
  - **Lưu ý tay 1 lần:** Khi vào `Termux ~/` lần đầu trên bản Release mới, chọn lại thư mục Home Termux 1 lần để cấp quyền SAF.
- **Bước kế tiếp (Chặng D):** Kiểm toán sâu logic các tính năng File Manager theo 5 cụm **D1 (`FileOps`+`FileTransferEngine`) → D2 → D3 → D4 → D5**.

## 0F. Checkpoint Chặng D — Cụm D1 PASS & Chuẩn UI Automation (2026-12-14 02:21 +0700)

- **Git source (`~/local-fm`):** `main @ 85060a2` (3 file `+572/-207` từ `5143476`: `FileOps.kt`, `FileTransferEngine.kt`, `FileBrowserUi.kt`; `0 local.properties`).
- **8 lỗi logic Cụm D1 đã vá sạch:** Deadlock đệ quy `workerPool` khi CUT `>= 8` thư mục Local; race trùng tên đích cùng đợt dán (case-insensitive trên FUSE); xóa/chép/quét xuyên symlink & bỏ sót broken symlink; xóa nhầm nguồn khi `listFiles()==null`/`mkdirs()` lỗi; rác 0-byte khi hủy/lỗi SAF; đếm sai kết quả theo mục gốc ở `runDeleteDeep`; đổi tên 2 bước hoa-thường FUSE + `validateName` + giữ `lastModified` + `MediaScannerConnection`; lọc `isDir` & `showHidden` (`TERMUX`/`DEEP`) + `SIZE > 0`/`isFile`/`isBlackholeDirName` trong Danh mục.
- **Kiểm chứng sống sau cài đè Release R8 (`artifacts/build.sh release --install`):**
  - `app-release.apk`: `40628345` bytes (SHA256 `fb04cd08753d4d63490922f511601f8a0194786038dbc1a058fd219a319c4c72`, `CN=Local FM Personal`, `0 ACCESS_NETWORK_STATE`, `1` DEX giữ `DeepBridgeDaemon` & `OrtSession`, `0` missing rules, non-debuggable).
  - **Bảo toàn DB 100%:** `AI Hub` giữ nguyên **`4260`** vector `SigLIP2` sau cài đè không gỡ app.
  - **Cầu `DEEP`:** `DEEP_BRIDGE_READY uid=2000` sống bình thường sau nâng cấp.
  - **Đổi tên hoa-thường FUSE sống (dùng `find_node_with_scroll` tự cuộn `ScrollView` lần `1/4`):** `d1_case_test.txt -> D1_Case_Test.txt` (nội dung `localfm_d1_ok` nguyên vẹn), `CRASH_DELTA = 0`.
- **Chuẩn UI Automation:** Đã chuẩn hóa và neo cố định vào `Anchor.md` (`dump_ui_xml` + `find_node_with_scroll` tự kiểm `scrollable="true"` + vân tay chống cuộn thừa + `trap cleanup_and_front EXIT`) để tái dùng/mở rộng cho D2–D5 và sau này.
- **Bước kế tiếp (Chặng D):** Mở Pha A kiểm toán logic **Cụm D2** (`FileBrowserUi.kt` + `MediaGridUi.kt` + `WhitelistUi.kt`), kế đến D3 → D4 → D5.

## 0G. Checkpoint Công cụ Dùng chung — `~/ui-auto/` v2 PASS 6 Tiêu chí (2026-12-14 02:57 +0700)

- **Repo công cụ độc lập (`~/ui-auto`):** `main @ cd02e08` (10 tệp sạch, symlink `$PREFIX/bin/ui-auto -> ~/ui-auto/bin/ui-auto`; không chạm `~/.bashrc` hay `~/local-fm @ 85060a2`).
- **Kiểm chứng động thực chiến trên Android 17 (SDK 37) + Local FM Release R8:**
  - **`ui-auto doctor`:** `yadb_layout` (`21.5 KB`), `screencap_ram` (`1.02 MB`), `yadb_screenshot` (`1.05 MB`), `yadb_clipboard_ok=true`, `clipboard_toast_wait_sec=4.2`, `OpenCV 5.1.0` (`2` luồng), `Tesseract 5.5.5` (`eng+vie`).
  - **Song song + Lọc trùng (`ui-auto scan`):** `t_tree=583ms`, `t_vision=1635ms`, `t_total=1662ms` (tiết kiệm **`573.4ms`**), `dedup_merged=23` (`17 fused`, `4 tree`, `11 vision_only`), tự nhận `dark_mode=true`, **`0` dấu vết toast clipboard** sau `--toast-wait 4.2`.
  - **Thao tác & A11y:** `ui-auto assert-a11y --min-dp 48` PASS (`0` nút `<48dp`, `0` thiếu nhãn, `top_max_x2=1241`); `ui-auto tap "☰"` + `ui-auto find "Sao lưu / Khôi phục DB"` PASS (`fused`).
  - **Dọn rác 2 đầu (`ui-auto gc` + Auto-GC):** `device_uiauto_leftover=0`, `termux_uiauto_leftover=0`, `/data/local/tmp/yadb` nguyên vẹn, `CRASH_DELTA=0`.
- **Chuẩn neo:** Đã nâng cấp mục `Chuẩn UI Automation v2` trong `Anchor.md` để tái dùng cho D2–D5 và mọi dự án Android về sau.
- **Bước kế tiếp (Chặng D):** Hoàn tất đọc 3 đầu nối cuối (Pha A-3) → trình và vá trọn 5 lỗi logic **Cụm D2** (`FileBrowserUi` + `MediaGridUi` + `WhitelistUi`), kiểm chứng sống bằng chính `ui-auto`.

## 1. Trạng thái hiện tại

- Trạng thái kế hoạch: **ĐANG TRIỂN KHAI CHẶNG D — D2-1B.1 đã có trong source Cloud `main @ 596e23d`; D2-1B.2 chưa hoàn tất.**
- Phạm vi: kiểm toán toàn diện Local FM, bao gồm `LOCAL`, `TERMUX`, `DEEP`; AI tiếp tục là phạm vi riêng, không phải điều kiện để chức năng quản lý tệp cốt lõi hoạt động.
- **D2-1A — hợp đồng định danh SAF:** đã chốt tách document identity `(providerAuthority, documentId)`, access scope `treeUri` và occurrence `(treeUri, parentDocumentId, documentId)`. Quyết định kiến trúc nằm trong `Anchor.md`.
- **D2-1B.1 — truyền parentDocumentId:** source Cloud đã ghi nhận tại commit `596e23dd68ff7dc6092af8b2f4a396f8592ef68d` trên `main`; thay đổi 8 file, tập trung truyền `parentDocumentId` qua `FileItem`, `DocSource.Saf`, các luồng SAF/Search/Document/Web và dữ liệu Whitelist. Nhánh mở HTML SAF dùng parent ID tường minh, fail-closed khi thiếu parent.
- **D2-1B.2 — còn tồn tại trong source tại baseline trên:** cache `FolderMetaCache` vẫn khóa theo `docId`; snapshot SAF vẫn duyệt/đánh dấu visited theo `docId`; CUT vẫn gọi xóa document thay vì gỡ occurrence; kiểm tra ancestry SAF→SAF còn dựa vào tiền tố chuỗi `docId`; kết quả xóa và clipboard pruning vẫn dùng `deletedSafIds` theo `docId`. Chưa được tính là đã xử lý.
- **Local hậu kiểm sau sự cố lệnh:** phiên `20261219T062026Z-postfail`, branch `main`, HEAD và `origin/main` cùng `596e23dd68ff7dc6092af8b2f4a396f8592ef68d`, Git `CLEAN`; bảy file trọng tâm đã được đo SHA256 và ghi trong output người dùng.
- **Giới hạn kiểm chứng:** hậu kiểm trên chỉ xác nhận baseline Git và file; không phải bằng chứng build, cài đặt hoặc runtime. Build, cài app và kiểm thử runtime cho D2-1B: **NOT_RUN / UNKNOWN**.
- Ưu tiên: đúng định danh, toàn vẹn dữ liệu và an toàn trước tối ưu hiệu năng; không suy diễn PASS khi chưa có bằng chứng.

## 2. Sáu trụ cột đánh giá

Anchor.md định nghĩa năm tiêu chí chính thức: Nhanh, Chính xác, Smart, Mượt, Xịn. Kế hoạch kiểm toán tách thành sáu trụ cột vận hành để đánh giá chi tiết hơn. Đây là cách tổ chức kiểm toán, không phải sửa tiêu chí chính thức trong Anchor.md.

### 2.1. Tốc độ xử lý và độ phản hồi

Đánh giá riêng hai chiều:

- **Thông lượng và thời gian xử lý:** quét, duyệt, tìm kiếm, phân loại, đọc metadata, phân tích dung lượng, phát hiện trùng lặp, xem trước, sao chép, di chuyển và tác vụ hàng loạt.
- **Độ trễ tương tác:** thời gian từ lúc chạm hoặc nhập đến khi có phản hồi nhìn thấy được; mở màn hình, mở thư mục, nhập truy vấn tìm kiếm, đổi vùng dữ liệu, hiển thị tiến trình và phản hồi lỗi.

Đo trên dữ liệu nhỏ, vừa, lớn; lần chạy đầu và các lần chạy lặp; trạng thái dữ liệu nóng/lạnh và khi có tác vụ nền. Ghi nhận thời gian, độ trễ, RAM, CPU và I/O khi có thể đo. Thiết lập đường cơ sở trước khi đặt ngưỡng mục tiêu; không tự bịa số liệu.

### 2.2. Chính xác và đúng chức năng

- Kết quả phản ánh đúng dữ liệu thực tế.
- Đường dẫn, nội dung, metadata, quyền truy cập và trạng thái thao tác phải chính xác.
- Không bỏ sót, nhân đôi bản ghi, báo thành công giả hoặc làm hỏng dữ liệu.
- Kiểm tra cả kết quả hiển thị và dữ liệu thực tế sau thao tác.

### 2.3. Thông minh

Đánh giá riêng năng lực không dùng AI và phần AI tùy chọn:

- Phân loại, lọc, tìm kiếm, nhận biết ngữ cảnh, phát hiện trùng lặp và gợi ý.
- OCR, ASR, tìm kiếm ngữ nghĩa, phân tích nội dung và phân loại bằng AI.
- Đo độ chính xác, tính hữu ích, độ trễ và tài nguyên tiêu thụ.
- Kiểm tra hành vi khi AI, mô hình hoặc dịch vụ liên quan không khả dụng.
- AI phải tạo ra giá trị đo được và không làm suy giảm chức năng cốt lõi.

### 2.4. Mượt mà

- Không treo giao diện hoặc khựng đáng kể khi tải dữ liệu lớn.
- Điều hướng, danh sách dài, chuyển màn hình và đổi vùng dữ liệu phải ổn định.
- Tiến trình, hủy thao tác và xử lý lỗi phải nhất quán.
- Kiểm tra mất trạng thái và khôi phục khi Android dừng tiến trình ứng dụng.

### 2.5. Sang

Đánh giá chất lượng trình bày ở mức hoàn thiện cao:

- Bản sắc hình ảnh, màu sắc, kiểu chữ, khoảng cách, biểu tượng và phân cấp thông tin.
- Điều hướng, bố cục, hộp thoại và thành phần tương tác.
- Trạng thái tải, rỗng, lỗi, hoàn tất và phản hồi thao tác.
- Chuyển động giao diện có mục đích, không gây rối hoặc làm chậm thao tác.
- Tính nhất quán giữa các màn hình và ba vùng dữ liệu.

### 2.6. Xịn

Đánh giá chất lượng sản phẩm tổng thể:

- Tính đầy đủ, độ tin cậy, an toàn và độ hoàn thiện.
- Hủy thao tác an toàn, không mất dữ liệu, không báo thành công giả.
- Quyền truy cập tối thiểu cần thiết.
- Quản lý bộ nhớ đệm hợp lý và hoạt động ổn định trong điều kiện lỗi.
- Trải nghiệm nhất quán, dễ hiểu và có thể dự đoán.

## 3. Các giai đoạn kiểm toán

### Giai đoạn 1 — Phục hồi trạng thái và thiết lập đường cơ sở

- Đọc lại toàn bộ Anchor.md và Progress.md.
- Xác minh realpath, cấu trúc dự án và SHA256 các file cốt lõi đã ghi trong Anchor.
- Khảo sát cây thư mục, trạng thái build và thay đổi chưa được ghi nhận.
- Ghi nhận phiên bản ứng dụng, thiết bị, Android và môi trường build khi có bằng chứng.
- Không mặc định trạng thái từ phiên trước vẫn còn đúng.

### Giai đoạn 2 — Khảo sát kiến trúc toàn diện

Lần theo luồng từ giao diện đến logic và thao tác dữ liệu:

- Mô-đun, thành phần, phụ thuộc và luồng gọi.
- Tác vụ nền, luồng xử lý, cache và chỉ mục tìm kiếm.
- Cơ chế truy cập từng vùng dữ liệu.
- Quyền Android và cầu nối DEEP.
- Cơ chế đọc, ghi, sao chép, di chuyển và xử lý lỗi.

Phân biệt kết luận từ đọc mã tĩnh với hành vi đã kiểm chứng lúc chạy. Không coi tìm kiếm tĩnh là bằng chứng đầy đủ về phụ thuộc hoặc hành vi runtime.

### Giai đoạn 3 — Đo hiệu năng và độ phản hồi

- Đo các thao tác chính trên tập dữ liệu nhỏ, vừa và lớn.
- So sánh lần chạy đầu với lần chạy lặp.
- Kiểm tra dữ liệu nóng/lạnh và tác vụ đồng thời.
- Ghi thời gian xử lý, độ trễ tương tác, RAM, CPU và I/O khi đo được.
- Xác định điểm nghẽn bằng bằng chứng trước khi đề xuất tối ưu.
- Không đặt chỉ tiêu số học tùy tiện trước khi có đường cơ sở.

### Giai đoạn 4 — Kiểm chứng độ chính xác

Chuẩn bị dữ liệu có kết quả kỳ vọng đã biết để kiểm tra:

- Đường dẫn, nội dung, metadata, số lượng và thứ tự.
- Tìm kiếm, phân loại và nhận diện loại file.
- Sao chép, di chuyển, đổi tên và xóa.
- Tên Unicode, tên dài, file rỗng, file lỗi, file lớn.
- Các trường hợp trùng tên nhưng khác nội dung và trùng nội dung nhưng khác tên.

### Giai đoạn 5 — Kiểm toán năng lực thông minh

- Đánh giá chức năng nền không dùng AI trước.
- Đánh giá riêng OCR, ASR, tìm kiếm ngữ nghĩa, phân tích và phân loại AI.
- So sánh kết quả khi AI hoạt động và khi AI không khả dụng.
- Đo độ chính xác, tính hữu ích, độ trễ và mức tiêu thụ tài nguyên.
- Kiểm tra khả năng suy giảm có kiểm soát, không làm hỏng chức năng cốt lõi.

### Giai đoạn 6 — Kiểm toán độ mượt và trải nghiệm

- Điều hướng, danh sách dài, chuyển màn hình và đổi vùng.
- Hiển thị tải, tiến trình, hủy và quay lại.
- Khôi phục trạng thái sau khi Android dừng ứng dụng.
- Kiểm tra tình trạng khựng, treo, mất trạng thái và phản hồi không nhất quán.

### Giai đoạn 7 — Bảo mật và độ tin cậy

- Quyền tối thiểu và ranh giới giữa ba vùng dữ liệu.
- Kiểm tra đường dẫn, symlink và truy cập vượt phạm vi.
- Lỗi quyền, file không tồn tại, file bị khóa và thao tác đồng thời.
- Ghi dở dang, ghi đè, hủy giữa chừng và phục hồi.
- Rủi ro mất dữ liệu, báo thành công giả và trạng thái không nhất quán.
- Không tự cấp thêm quyền hoặc thay đổi cấu hình thiết bị khi chưa được duyệt.

### Giai đoạn 8 — Tổng hợp và ưu tiên phát hiện

Mỗi phát hiện phải có:

- Bằng chứng và cách tái hiện.
- Ảnh hưởng thực tế đến người dùng.
- Mức độ nghiêm trọng và phạm vi ảnh hưởng.
- Nguyên nhân đã xác minh hoặc giả thuyết chưa xác minh.
- Điều kiện xảy ra và phương pháp kiểm chứng.
- Thứ tự ưu tiên xử lý dựa trên mức độ ảnh hưởng.

### Giai đoạn 9 — Sửa lỗi từng bước

- Mỗi thay đổi phải có đề xuất và được duyệt riêng.
- Sao lưu trước khi sửa.
- Có diff, kiểm tra sau sửa và kiểm thử hồi quy.
- Không gom nhiều sửa đổi không liên quan vào một lượt.
- Không tự sửa hoặc rollback khi kết quả FAIL/UNKNOWN.

### Giai đoạn 10 — Đánh giá cuối

- Chạy lại các kiểm thử bị ảnh hưởng và các kiểm thử từng thất bại.
- So sánh với đường cơ sở trước thay đổi.
- Kết luận riêng cho cả sáu trụ cột.
- Giải thích mọi suy giảm hoặc thay đổi bất thường.
- Build thành công không đồng nghĩa sản phẩm đạt yêu cầu.

## 4. Phạm vi chức năng bắt buộc

### 4.1. Ba vùng dữ liệu

- `LOCAL`: bộ nhớ dùng chung Android.
- `TERMUX`: vùng dữ liệu riêng của Termux.
- `DEEP`: Android/data và Android/obb thông qua cầu nối Termux.

Với từng vùng, kiểm tra khả năng duyệt, đọc, ghi, quyền truy cập, giới hạn Android và tính nhất quán kết quả.

### 4.2. Quản lý file

- Duyệt thư mục và xem thông tin file.
- Tạo, đổi tên, sao chép, di chuyển và xóa.
- Chia sẻ và chuyển dữ liệu.
- Kiểm tra kết quả thực tế sau từng thao tác.

### 4.3. Khám phá dữ liệu

- Tìm kiếm và bộ lọc.
- Phân loại, nhóm và sắp xếp.
- Xem trước và nhận diện loại file.

### 4.4. Phân tích dữ liệu

- Phân tích dung lượng lưu trữ.
- Tìm file lớn.
- Phát hiện file trùng lặp.
- Thống kê và kiểm tra chỉ mục tìm kiếm.

### 4.5. AI

- OCR.
- ASR.
- Tìm kiếm ngữ nghĩa.
- Phân tích nội dung.
- Phân loại bằng AI.
- Kiểm tra riêng chế độ AI tắt hoặc mô hình không có sẵn.

### 4.6. Chuyển dữ liệu liên vùng

Kiểm tra các chiều:

- `LOCAL` ↔ `TERMUX`.
- `TERMUX` ↔ `DEEP`.
- `LOCAL` ↔ `DEEP`.

Với mỗi lượt chuyển, xác minh nguồn, đích, nội dung, metadata, quyền và kết quả cuối.

## 5. Dữ liệu thử nghiệm và nguyên tắc an toàn

- Dùng dữ liệu thử có định danh rõ ràng, có thể khôi phục.
- Không dùng file cá nhân làm đối tượng cho kiểm thử phá hủy.
- Bao gồm dữ liệu nhỏ/vừa/lớn, nhiều định dạng, Unicode, tên dài, file rỗng, file lỗi, trường hợp trùng tên và trùng nội dung.
- Mỗi kiểm thử ghi điều kiện đầu, thao tác, kết quả kỳ vọng, kết quả thực tế và cách xác minh.
- Xóa, ghi đè, di chuyển hoặc ngắt giữa chừng chỉ thực hiện trên dữ liệu thử đã chuẩn bị và có đường lui.
- Không tự cấp thêm quyền, thay đổi cấu hình thiết bị hoặc tải dữ liệu ra ngoài khi chưa được duyệt.

## 6. Quy ước trạng thái kiểm thử

- `PASS`: kiểm tra đạt và có bằng chứng.
- `FAIL`: kiểm tra bắt buộc thất bại.
- `PARTIAL`: chỉ đạt một phần.
- `BLOCKED`: không thể tiến hành do điều kiện hoặc phụ thuộc.
- `UNKNOWN`: chưa đủ bằng chứng để kết luận.
- `N/A`: không áp dụng, có giải thích.

Không được tính trường hợp chưa kiểm thử là PASS.

## 7. Hồ sơ đầu ra dự kiến

Các hồ sơ sau là kế hoạch, chưa được tạo:

1. `Product-Audit.md`
2. `Architecture-Recon.md`
3. `Performance-Baseline.md`
4. `Accuracy-Test.md`
5. `Intelligence-Audit.md`
6. `UX-Design-Audit.md`
7. `Reliability-Security-Audit.md`
8. `Improvement-Roadmap.md`
9. `Regression-Results.md`

Chỉ tạo từng hồ sơ khi đến giai đoạn tương ứng và đã xác định phạm vi, dữ liệu cùng bằng chứng cần ghi.

## 8. Điều kiện hoàn thành — Definition of Done

- Toàn bộ phạm vi áp dụng có bằng chứng kiểm thử.
- Lỗi nghiêm trọng về toàn vẹn dữ liệu và bảo mật đã được xử lý hoặc có quyết định rõ ràng.
- Hiệu năng và trải nghiệm được đo trước/sau khi thay đổi.
- Không còn suy giảm hồi quy chưa giải thích.
- Cả sáu trụ cột đều có kết luận và bằng chứng.
- Build thành công chỉ là một điều kiện kỹ thuật, không phải tiêu chí hoàn thành toàn bộ sản phẩm.

## 9. Trạng thái tiếp theo

- Công việc hiện tại: hoàn tất D2-1B theo hợp đồng SAF đã chốt trong `Anchor.md`.
- Đã có: D2-1A chốt kiến trúc định danh; D2-1B.1 truyền `parentDocumentId` trong source Cloud tại `596e23dd68ff7dc6092af8b2f4a396f8592ef68d`.
- Còn lại: D2-1B.2 — scope cache/snapshot theo `treeUri`, định danh occurrence theo parent + document, sửa traversal/visited, chuyển CUT sang remove occurrence chính xác, sửa ancestry SAF bằng provider traversal, và prune clipboard theo occurrence.
- Bước tiếp theo: re-fetch source Cloud và đối chiếu Local đúng baseline trước khi trình bản vá D2-1B.2; không dựa vào suy luận từ `docId` như đường dẫn.
- Chưa có bằng chứng build hoặc runtime cho D2-1B.1/1B.2 trong checkpoint này. Không tự build, cài app, cấp quyền mới hoặc thực hiện thao tác phá hủy nếu chưa có duyệt riêng.

## 0E. Checkpoint Migration & Path Alignment (20261218T153735Z)

- **Cloud baseline đã đối chiếu:** branch `main`, HEAD `129ebce388373d86f9e807295f6920c213befa31`, upstream `origin/main` tại thời điểm chạy; HEAD khớp upstream và Git worktree sạch trước thay đổi.
- **Bản đồ Local hiện hành:** Git root `~/teen-repo`; source root và hai sổ sống `~/teen-repo/local-fm`; build wrapper `local-fm/artifacts/build.sh`; script vận hành `local-fm/scripts/`.
- **Path alignment:** `build.sh` tự suy ra project root từ vị trí script, vẫn giữ biến override `LOCALFM_PROJ_DIR`; `DeepBridge.kt` dùng chung `TERMUX_PROJECT_ROOT` cho ba script và `WORKDIR`.
- **Phạm vi thay đổi:** `artifacts/build.sh`, `DeepBridge.kt`, `Anchor.md`, `Progress.md`. Ba script vận hành không bị sửa.
- **Legacy được bảo toàn:** `~/local-fm` và `~/None/active/local-fm` giữ nguyên, không còn là source/runtime root hoặc hồ sơ sống chính thức.
- **Lịch sử:** các đường dẫn cũ trong checkpoint trước mục này là thông tin lịch sử tại thời điểm ghi, không phải hướng dẫn vận hành hiện hành.
- **Git trạng thái trước thay đổi:** branch `main`, HEAD `129ebce388373d86f9e807295f6920c213befa31`, upstream `origin/main` @ `129ebce388373d86f9e807295f6920c213befa31`; trạng thái sạch. Kết quả sau thay đổi được xác nhận bằng log phiên `path-align-20261218T153735Z-22640`.
- **Giới hạn:** checkpoint này chỉ xác nhận đồng nhất đường dẫn và hồ sơ; chưa xác nhận build, cài đặt hay runtime Android/DEEP.

## Checkpoint Build Debug sau compact log — 2026-12-18 17:04:46 UTC

- **Mục tiêu:** xác minh bản vá lọc log trong `local-fm/artifacts/build.sh` không làm thay đổi kết quả build và không làm mất log đầy đủ.
- **Mã nguồn tại thời điểm ghi:** branch `main`, HEAD `ff680f3d3a4e91c9db0e581aade77a8efb254df0`; SHA256 build wrapper đo tại phiên ghi: `b57b2de73149073b54b584cfd0faeb8f6c63823de89131488397542e83a161cc`.
- **Kết quả chạy Debug do người dùng cung cấp:** runner session `20261218T164943Z-24728`, build session `20261218T164944Z-24806`; runner exit `0`, thời lượng `16.66s`, đầu ra `47` dòng, không bị truncate/incomplete.
- **Build:** `AB_BUILD=PASS`, `GRADLE_BUILD=PASS`, `BUILD_EXIT=0`, `ARTIFACT_VERIFY=PASS`, `LOCALFM_PERM_CHECK=PASS` với `0 ACCESS_NETWORK_STATE`, `LOCALFM_BUILD=PASS mode=debug`.
- **Log:** Gradle warning `2` dòng; AAPT2 resource lookup `0` dòng. Log wrapper: `/data/data/com.termux/files/home/None/tmp/local-fm/20261218T164944Z-24806/ab-build-wrapper.log`; log Gradle: `/data/data/com.termux/files/home/None/tmp/android-build/build_20261218_234944_24838/build.log`; log runner: `/data/data/com.termux/files/home/None/tmp/local-fm/20261218T164943Z-24728/debug-build.log`.
- **Artifact:** Debug APK `62,625,902` bytes; SHA256 `95fbe9d722dc81c9f0c6b13513326cf894b177fa341866adea6a615d6a534369`.
- **Git sau build:** worktree `CLEAN`, HEAD không đổi theo output người dùng. Cài đặt APK và runtime Android: `NOT_RUN`.
- **Giới hạn kiểm chứng:** nhánh log thất bại (in tail log) chưa được thử nghiệm; kết quả này chỉ xác nhận nhánh build thành công và log đầu ra gọn.
- **Lỗi công cụ trong hai lượt cập nhật hồ sơ trước:** lượt đầu không khớp indentation dòng Anchor; lượt sau đặt staging trong Source root khiến Git nhận file tạm. Cả hai dừng trước bước thay thế hồ sơ; không có bằng chứng hai sổ bị ghi đè.

## Checkpoint Khép hồ sơ compact log — 2026-12-18 17:19:00 UTC

- **Lượt cập nhật hồ sơ:** `20261218T170446Z-1156` đã thay thế cả `Anchor.md` và `Progress.md`; hậu kiểm dừng với exit `22` vì `git diff --check` phát hiện một dòng trống thừa ở EOF của `Progress.md`. Không có rollback.
- **Đồng bộ Cloud theo output người dùng:** push thành công trên nhánh `main`, commit `eeed44c4c3380abfdc63194d5d68f88299e780cf`; Local và origin/main được báo khớp tại thời điểm push.
- **Khép lỗi định dạng:** checkpoint này chuẩn hóa phần cuối file, loại bỏ dòng trống thừa; kết quả chỉ được xác nhận sau hậu kiểm của phiên hiện tại.
- **Giới hạn:** việc push trước đó không thay thế hậu kiểm Local; không suy diễn PASS cho đến khi `git diff --check` và kiểm tra trạng thái sau thay đổi đạt.

## D2-1A — Chốt hợp đồng định danh SAF

- Phiên ghi hồ sơ: `20261218T181657Z-27357`.
- Cloud: đã đọc hai sổ mới nhất trên default branch và rà source SAF liên quan; Cloud chỉ dùng đọc, không ghi.
- Quyết định: tách document identity `(providerAuthority, documentId)`, access scope `treeUri` và occurrence `(treeUri, parentDocumentId, documentId)`.
- Migration: khóa `saf:<docId>` và exclusion legacy thiếu ngữ cảnh phải được bảo toàn; không tự gán authority/parent, không prune khi snapshot không hoàn chỉnh.
- Source Local: chưa sửa Kotlin, chưa đổi schema DB, chưa chạy migration, chưa build, chưa cài app và chưa kiểm thử runtime trong chặng này.
- Lệnh hiện tại chỉ ghi hợp đồng vào `Anchor.md` và checkpoint vào `Progress.md`; backup, snapshot, diff, hash và Git state được giữ theo session.
- Trạng thái sau lệnh phải được xác định bằng hậu kiểm động; nếu bất kỳ bước nào lỗi thì dừng, giữ nguyên bằng chứng và không rollback.
- Bước tiếp theo sau khi checkpoint này PASS: D2-1B — triển khai model SAF cốt lõi và các luồng cache/clipboard/transfer; trước khi vá phải re-fetch đúng source Cloud và đối chiếu Local baseline.

## D2-1B.1 — Checkpoint source SAF và baseline Local (2026-12-19)

- **Cloud:** branch `main`, HEAD `596e23dd68ff7dc6092af8b2f4a396f8592ef68d`; `Anchor.md` blob `9a01b555f97116601a4c053ab1760016294b479a`; `Progress.md` trước checkpoint blob `5acd0d669465be5b1f7c1b5c2ffda5780c128992`.
- **Commit source:** `596e23dd68ff7dc6092af8b2f4a396f8592ef68d` (`giit push: sync local state (main)`), thay đổi 8 file: `DocumentStudioUi.kt`, `FileBrowserUi.kt`, `FileOps.kt`, `SearchEngine.kt`, `SearchUi.kt`, `TermuxSafOps.kt`, `WebRunnerUi.kt`, `WhitelistStore.kt`.
- **Nội dung đã có:** bổ sung/truyền `parentDocumentId` qua các mô hình và luồng SAF; Search/Media/Document/Web nhận parent ID từ nguồn; HTML SAF không còn tự suy ra parent bằng `substringBeforeLast('/')` mà yêu cầu parent ID rõ ràng; Whitelist lưu và đọc lại `parentDocumentId`.
- **Phần chưa hoàn tất:** `FolderMetaCache` còn khóa theo `docId`; `rebuildFromSafEntries` chưa nhận scope; `scanSafSnapshot` dùng visited theo `docId`; CUT vẫn gọi `deleteItem`/`deleteDocument`; SAF→SAF còn so sánh tiền tố `docId` và suy parent từ chuỗi; `TransferSummary.deletedSafIds` và clipboard pruning còn dùng `docId`. Xóa chủ động của người dùng vẫn phải giữ semantics `deleteDocument`, không nhập nhằng với CUT/remove occurrence.
- **Local sau lỗi sinh lệnh trước:** hậu kiểm session `20261219T062026Z-postfail` exit `0`; branch `main`, Local HEAD = remote HEAD = `596e23dd68ff7dc6092af8b2f4a396f8592ef68d`; Git `CLEAN`. Không có bằng chứng source bị lệnh lỗi trước sửa đổi.
- **Kiểm chứng:** chỉ xác nhận source baseline và trạng thái Git; chưa build, chưa cài app, chưa kiểm thử runtime hoặc dữ liệu SAF thực tế. Các trạng thái này vẫn `NOT_RUN`.
- **Điểm tiếp tục:** D2-1B.2 — hoàn thiện scope/document/occurrence identity, cache, snapshot, CUT/remove occurrence, ancestry traversal và clipboard pruning; giữ nguyên luồng xóa chủ động riêng.
