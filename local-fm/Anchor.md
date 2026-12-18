# ANCHOR — LOCAL FM

## 1. Mục đích

Local FM là ứng dụng quản lý tệp trên Android, cung cấp một không gian thống nhất để người dùng quản lý, duyệt, tìm kiếm và phân tích dữ liệu lưu trữ trên thiết bị.

Ứng dụng hướng đến trải nghiệm quản lý dữ liệu toàn diện, thông minh, trực quan và thuận tiện ngay trên điện thoại.

## 2. Ba vùng dữ liệu

Local FM quản lý ba vùng lưu trữ:

- **LOCAL — Vùng máy:** Bộ nhớ dùng chung trên thiết bị Android.
- **TERMUX — Vùng Termux:** Dữ liệu trong không gian lưu trữ Termux được kết nối với ứng dụng.
- **DEEP — Vùng sâu:** Dữ liệu trong Android/data và Android/obb, được tiếp cận thông qua cầu nối Termux.

Ba vùng được quản lý trong cùng một ứng dụng và được xem như **một kho dữ liệu thống nhất khi tìm kiếm**.

## 3. Quản lý dữ liệu

Local FM cung cấp các chức năng quản lý dữ liệu:

- Duyệt thư mục và tệp.
- Tìm kiếm dữ liệu trên cả ba vùng.
- Phân loại và quản lý ảnh, video, âm thanh, tài liệu, ứng dụng và các loại tệp khác.
- Xem trước và truy cập nội dung tệp phù hợp.
- Phân tích dung lượng và tình trạng lưu trữ.
- Phát hiện tệp trùng lặp và hỗ trợ quản lý dữ liệu.
- Cung cấp các công cụ hỗ trợ người dùng kiểm soát kho dữ liệu của mình.

## 4. AI

AI là thành phần mở rộng giúp Local FM nâng cao khả năng hiểu và khai thác dữ liệu.

Các năng lực bao gồm:

- OCR: nhận diện và trích xuất chữ trong hình ảnh.
- ASR: nhận diện và chuyển giọng nói thành văn bản.
- Tìm kiếm ngữ nghĩa: tìm dữ liệu theo ý nghĩa thay vì chỉ dựa trên tên tệp.
- Phân tích nội dung và hỗ trợ phân loại dữ liệu.
- Các chức năng AI hỗ trợ khám phá và khai thác kho dữ liệu.

AI là thành phần tùy chọn. Những chức năng quản lý tệp cốt lõi không phụ thuộc vào AI để hoạt động.

## 5. Tiêu chí chất lượng

Local FM phải hướng đến năm tiêu chí:

| Tiêu chí | Ý nghĩa |
|---|---|
| **Nhanh** | Thao tác, quét, nạp và tìm kiếm có tốc độ cao |
| **Chính xác** | Dữ liệu và kết quả phản ánh đúng thực tế |
| **Smart** | Tự động hóa hợp lý, hiểu ngữ cảnh và giảm thao tác thừa |
| **Mượt** | Giao diện phản hồi tốt, thao tác liên tục, không gây cảm giác khựng |
| **Xịn** | Hoàn thiện về giao diện, trải nghiệm, tính năng và chất lượng tổng thể |

## 6. Khả năng tùy biến trong tương lai

Định hướng, chức năng và trải nghiệm của Local FM có thể được tùy biến, mở rộng theo yêu cầu của người dùng trong tương lai.

## Cách build & Hướng dẫn vận hành (`android-build v1.4.2` / `max-latest`)

### 1. Kiến trúc & Stack đã kiểm chứng thực chiến

- **Hệ build:** Trỏ hoàn toàn sang `~/android-build/bin/ab-build.sh` (mốc `v1.4.2` @ `15a8d7c`, hồ sơ `profiles/max-latest.env`) với SDK chính thức đã vá Hybrid ARM64 tại `~/android-sdk`.
- **Stack chuẩn:** **Gradle `9.9.3`** | **OpenJDK `21`** | **AGP `9.5.3`** (Built-in Kotlin **`2.5.0`**) | **Compose BOM `2026.12.00`** (`Material3 1.5.0`) | `compileSdk 37.2` | `targetSdk 37` | `minSdk 26` | `buildTools 37.0.0` | ABI `arm64-v8a`.
- **Ranh giới sạch nguồn:**
  - Script build nằm trong source tại `~/teen-repo/local-fm/artifacts/build.sh` (SHA256 `b57b2de73149073b54b584cfd0faeb8f6c63823de89131488397542e83a161cc`).
  - Log build: khi thành công chỉ in tóm tắt, số cảnh báo và số dòng AAPT2 liên quan; khi thất bại in 100 dòng cuối Gradle log và 35 dòng cuối wrapper log. Log đầy đủ vẫn được giữ riêng.
  - Thư mục `~/teen-repo/local-fm/scripts/` chỉ giữ script vận hành/điều khiển app (`download-model.sh`, `media-studio.sh`, `start-deep-bridge.sh`).
  - Cấu hình Gradle nằm trong `gradle/libs.versions.toml`, `settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`, `gradle.properties` và `app/proguard-rules.pro`.

### 2. Luật cứng khi build (`MUST / MUST NOT`)

1. **KHÔNG tạo `local.properties`** trong `~/teen-repo/local-fm/` (AGP ưu tiên `sdk.dir` trong file này và sẽ đè `ANDROID_SDK_ROOT` của `ab-build.sh`; `artifacts/build.sh` sẽ chặn ngay nếu phát hiện).
2. **KHÔNG apply `org.jetbrains.kotlin.android`** trong `build.gradle.kts` / `app/build.gradle.kts` (AGP 9.5.3 dùng Built-in Kotlin).
3. **KHÔNG hardcode mật khẩu keystore hay IP ADB:** Ký Release đọc động qua 4 biến `AB_KEYSTORE_PATH`, `AB_KEYSTORE_PASS`, `AB_KEY_ALIAS`, `AB_KEY_PASS` (PKCS12, `v1=false`, `v2=true`, `v3=true`, R8 full minify + `shrinkResources`); ADB luôn quét `adb devices` để lấy IP động **chỉ khớp cứng cổng `:5555`** (không hardcode IP, không fallback sang cổng khác; công thức chuẩn: `adb devices | awk 'NR>1 && $2=="device" && $1 ~ /:5555$/ {print $1; exit}'`).
4. **Chốt hậu kiểm bắt buộc:** Mọi lệnh qua `artifacts/build.sh` tự động chạy hậu kiểm APK (`zipalign`, `apksigner --verbose --print-certs`, `aapt dump badging`, `sha256sum`), hậu kiểm AAB (`unzip -tqq`, cấu trúc `BundleConfig/manifest/resources/dex`, `jarsigner -verify` đọc qua tệp tạm chống `SIGPIPE`) và chốt riêng **`0 ACCESS_NETWORK_STATE`**.
5. **Luật UI Automation qua ADB (IP động `:5555` + kéo Termux lên tiền cảnh):** Mọi kịch bản kiểm thử/điều khiển UI tự động qua ADB bắt buộc lấy thiết bị theo IP động **chỉ khớp cứng cổng `:5555`** từ `adb devices` (tự gọi `adbb` nếu chưa thấy `:5555`, không hardcode IP, không fallback cổng khác) và gắn `trap` ở điểm thoát `EXIT` để **dù PASS hay FAIL đều tự kéo Termux lên tiền cảnh** (`am start -n com.termux/.app.TermuxActivity`) ngay khi chạy xong.

### 3. Chuẩn bị Keystore PKCS12 cho Release thật (làm 1 lần, đặt ngoài repo)

```bash
mkdir -p ~/.android && chmod 700 ~/.android
/data/data/com.termux/files/usr/lib/jvm/java-21-openjdk/bin/keytool -genkeypair \
  -keystore ~/.android/localfm-release.p12 -storetype PKCS12 \
  -alias localfm-release -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Local FM, OU=Release, O=Bosz, C=VN"
chmod 600 ~/.android/localfm-release.p12
```

### 4. Bảng lệnh build Debug & Release hằng ngày

| Mục đích | Lệnh chạy trong Termux | Đầu ra & Tiêu chí PASS |
| :--- | :--- | :--- |
| Kiểm tra toolchain & môi trường sạch | `~/teen-repo/local-fm/artifacts/build.sh --check` | `AB_BUILD_CHECK=PASS` & `LOCALFM_CHECK=PASS` |
| Build **Debug APK** | `~/teen-repo/local-fm/artifacts/build.sh debug` | `app/build/outputs/apk/debug/app-debug.apk`, `ZIPALIGN/SIGNATURE/METADATA=PASS`, `0 ACCESS_NETWORK_STATE` |
| Build **Debug APK** + cài chạy thật Android 17 | `~/teen-repo/local-fm/artifacts/build.sh debug --install` | Tự bắt ADB cổng `:5555`, `install -r`, mở `MainActivity`, xác minh `pidof` + `versionName` + `0 crash` |
| Build **Release APK** (R8 + ký v2/v3) | `AB_KEYSTORE_PATH=~/.android/localfm-release.p12 AB_KEYSTORE_PASS='MK' AB_KEY_ALIAS='localfm-release' AB_KEY_PASS='MK' ~/teen-repo/local-fm/artifacts/build.sh release` | `app/build/outputs/apk/release/app-release.apk` (v2+v3, `v1=false`, `0 ACCESS_NETWORK_STATE`) |
| Build **Release AAB** (R8 + ký JAR) | `AB_KEYSTORE_PATH=~/.android/localfm-release.p12 AB_KEYSTORE_PASS='MK' AB_KEY_ALIAS='localfm-release' AB_KEY_PASS='MK' ~/teen-repo/local-fm/artifacts/build.sh bundle` | `app/build/outputs/bundle/release/app-release.aab` (`ZIP/AAB_STRUCTURE=PASS`, `jar verified.`) |
| Build trọn bộ **Release APK + AAB** | `AB_KEYSTORE_PATH=~/.android/localfm-release.p12 AB_KEYSTORE_PASS='MK' AB_KEY_ALIAS='localfm-release' AB_KEY_PASS='MK' ~/teen-repo/local-fm/artifacts/build.sh all` | `ARTIFACT_VERIFY=PASS (count=2)` & `LOCALFM_BUILD=PASS mode=all` |

- *Lưu ý cài đè:* Bản Debug và bản Release khác khóa ký — không `install -r` chéo khóa lên nhau khi chưa sao lưu dữ liệu app.

### 5. Bằng chứng build đã kiểm chứng PASS (`2026-12-10`)

| Thành phẩm | Kích thước | SHA256 | Kết quả hậu kiểm |
| :--- | :--- | :--- | :--- |
| **Debug APK** (`app-debug.apk`) | `62,560,366` bytes | `054b3927edee9860ffa602d634f9dee211e4ad34497f24880b35a525ffb25502` | **PASS** — `36/36` tasks, `targetSdk=37`, `0 ACCESS_NETWORK_STATE`; cài chạy thật Android 17 (`192.168.1.68:5555`, cold start `616ms`, `pid=20757`, `0 crash`). |
| **Release APK** (`app-release.apk`, R8) | `40,611,977` bytes (`-35.1%`) | `ac4d46a307030faea18d0eb08bf0cb3a2d27f9c4382b1ace08ef5627ad458727` | **PASS** — `58/58` tasks, R8 minify+shrink, PKCS12 smoke `v1=false/v2=true/v3=true`, `0 ACCESS_NETWORK_STATE`. |
| **Release AAB** (`app-release.aab`, R8) | `27,608,510` bytes | `a4f84e3edbe59e2008bbe5d28c6a4e2d833339a813b97bb78dfc2cfbe7ba3ec1` | **PASS** — `BundleConfig.pb + manifest + resources.pb + 1 dex`, `jar verified.` (`SHA384withRSA`) trên `ab-build.sh v1.4.2`. |

- **Ghi nhận kỹ thuật ELF (.so từ AAR bên thứ 3):** 3 thư viện (`libandroidx.graphics.path.so`, `libmlkit_google_ocr_pipeline.so`, `libonnxruntime4j_jni.so`) PASS chuẩn 16 KB (`0x4000`, `runpath=NONE`); riêng `libonnxruntime.so` (`onnxruntime-android:1.22.0`) có cảnh báo `RPATH/RUNPATH` từ `ab-verify-elf.sh` nhưng **đã kiểm chứng thực chiến PASS trên Android 17 (`klimt`, SDK 37, 2026-12-13 12:38 +0700)**: `ai_test` chạy mượt (`text_ok=true`, `vision_ok=true`, `768d`, `0 crash`), tự xả Native RAM khi ẩn UI (`512.5 MB → 36.4 MB`, `-92.9%`) và tự nạp lại sạch.

## 7. Bản đồ neo (cập nhật 20261218T153735Z)

- Git root: `/data/data/com.termux/files/home/teen-repo` (`~/teen-repo`).
- Source root và hồ sơ sống: `/data/data/com.termux/files/home/teen-repo/local-fm` (`~/teen-repo/local-fm`).
- Hai sổ hiện hành: `local-fm/Anchor.md` và `local-fm/Progress.md` trong source root.
- Thư mục artifacts: `~/teen-repo/local-fm/artifacts/`; script build chính: `~/teen-repo/local-fm/artifacts/build.sh`.
- Script vận hành Termux: `~/teen-repo/local-fm/scripts/` (`start-deep-bridge.sh`, `download-model.sh`, `media-studio.sh`).
- Package: `dev.bosz.localfm`. Manifest: `app/src/main/AndroidManifest.xml`.
- Công cụ build ngoài Git: `~/android-build/bin/ab-build.sh`; SDK: `~/android-sdk`.
- Backup: `~/None/backup/local-fm/<session>/`; log và tmp: `~/None/tmp/local-fm/<session>/`.
- Legacy source `~/local-fm` được giữ nguyên, không còn là source/runtime root hiện hành. Bản sổ trùng `~/None/active/local-fm` được giữ nguyên, không còn là hồ sơ sống chính thức.
- Git branch, HEAD và upstream được đo tại thời điểm thao tác; trạng thái chi tiết ghi trong `Progress.md`.

### SHA256 file cấu hình lõi (đo lúc cập nhật)

```
8c6d61dbb0dfebfe808db985e711f5a3cb9230ca8965057c173a3bb4b7f3e774  .gitignore
213cfb5f1fab98072d628255d66fe52039ff20410073e208a3a200e72a56c5f1  gradle/libs.versions.toml
f21468782ae2dab7bafb3ce7f8ea3217cb3c6d81c33b4eda416275283e55b63e  settings.gradle.kts
e5531f277ccc9d892e70e9a6ff7c49b951d8e0d0789b0d47e01412d61df6575e  build.gradle.kts
36d2783652632b02eec1e85ae73f508477e1378766c7edbf44c8f7d52a213f50  gradle.properties
0fe4f687f1aae76e43b39d94318450d358abd626eac6c08639a8efd5a9d51f3c  app/build.gradle.kts
9ad89efa6117a8f209be522e46fa64d6555a8942c8e1b5b808398f332071ed54  app/proguard-rules.pro
e1f3452db7ae30b58a6c3c0712b651c791ed65f099aa41e20e263beead44b84c  app/src/main/AndroidManifest.xml
```

### Bản đồ file nguồn được Git quản lý (`git ls-files`)

```
.gitignore
app/build.gradle.kts
app/proguard-rules.pro
app/src/main/AndroidManifest.xml
app/src/main/java/dev/bosz/localfm/AiIndexService.kt
app/src/main/java/dev/bosz/localfm/AiModelHub.kt
app/src/main/java/dev/bosz/localfm/ArchiveEngine.kt
app/src/main/java/dev/bosz/localfm/ArchiveUi.kt
app/src/main/java/dev/bosz/localfm/AudioAsrStore.kt
app/src/main/java/dev/bosz/localfm/DeepBridge.kt
app/src/main/java/dev/bosz/localfm/DeepBridgeUi.kt
app/src/main/java/dev/bosz/localfm/DetailCopyDialog.kt
app/src/main/java/dev/bosz/localfm/DocumentEditorActivity.kt
app/src/main/java/dev/bosz/localfm/DocumentStudioUi.kt
app/src/main/java/dev/bosz/localfm/FileBrowserUi.kt
app/src/main/java/dev/bosz/localfm/FileOps.kt
app/src/main/java/dev/bosz/localfm/FileTransferEngine.kt
app/src/main/java/dev/bosz/localfm/MainActivity.kt
app/src/main/java/dev/bosz/localfm/MediaGridUi.kt
app/src/main/java/dev/bosz/localfm/MediaKeepAliveService.kt
app/src/main/java/dev/bosz/localfm/MediaOcrStore.kt
app/src/main/java/dev/bosz/localfm/MediaStudioUi.kt
app/src/main/java/dev/bosz/localfm/MediaViewerUi.kt
app/src/main/java/dev/bosz/localfm/ObsidianTheme.kt
app/src/main/java/dev/bosz/localfm/QrCodeEncoder.kt
app/src/main/java/dev/bosz/localfm/QrDropServer.kt
app/src/main/java/dev/bosz/localfm/SearchEngine.kt
app/src/main/java/dev/bosz/localfm/SearchIndexStore.kt
app/src/main/java/dev/bosz/localfm/SearchUi.kt
app/src/main/java/dev/bosz/localfm/SemanticAiStore.kt
app/src/main/java/dev/bosz/localfm/StorageAnalyzerEngine.kt
app/src/main/java/dev/bosz/localfm/StorageAnalyzerUi.kt
app/src/main/java/dev/bosz/localfm/TermuxSafOps.kt
app/src/main/java/dev/bosz/localfm/VideoScrubPreview.kt
app/src/main/java/dev/bosz/localfm/WebRunnerUi.kt
app/src/main/java/dev/bosz/localfm/WhitelistUi.kt
app/src/main/res/drawable/ic_launcher.xml
app/src/main/res/drawable/ic_launcher_background.xml
app/src/main/res/drawable/ic_launcher_foreground.xml
app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml
app/src/main/res/values/strings.xml
app/src/main/res/xml/file_paths.xml
build.gradle.kts
gradle.properties
gradle/libs.versions.toml
scripts/download-model.sh
scripts/media-studio.sh
scripts/start-deep-bridge.sh
settings.gradle.kts
```

Tổng: 49 file được theo dõi trong Git.

### Mốc nghiệm thu 6 Trụ cột & Thành phẩm chốt cuối (`e8e6bf1`, 2026-12-13 21:25 +0700)

- **Trạng thái 6 Trụ cột:** **6/6 PASS** (Nhanh · Chính xác · Thông minh · Mượt mà · Sang · Xịn) — giữ trọn 100% quyền can thiệp mạnh dùng cá nhân (`LOCAL` / `TERMUX` / `DEEP` UID 2000, AI Hub, Media Studio, Archive AES-256, QR Drop, Document Studio, Web Runner) và `0 ACCESS_NETWORK_STATE`.
- **Debug APK (`app-debug.apk`, đang cài chạy thật trên Android 17 bảo toàn `249 MB` DB):** `64802664` bytes · SHA256 `0470b91db87b1e2901381ec4f33e3c6e5c368144b650e4a8b3aa88114192063f`.
- **Release R8 APK (`app-release.apk`, `-37.3%`, 1 `classes.dex`, giữ nguyên `DeepBridgeDaemon` & `OrtSession`, `0` missing rules):** `40611961` bytes · SHA256 `2060252b35f122480d73d7fc3175b36dc84b78709c5356df51bbbf0350ea9440`.
- **Release R8 AAB (`app-release.aab`, `jar verified.`):** `27634913` bytes · SHA256 `af9a25ea779145f72a0039a678a5138c3c141cf4c8cd3c39b1e21f6cae2bac48`.

### Mốc Chặng C + B1 — Dọn Backup & Chuyển Release R8 Chính Chủ (`5143476`, 2026-12-14 00:07 +0700)

- **Chặng C (Dọn `~/None/backup/local-fm`):** Xóa đúng 23 thư mục snapshot ngày `2026-12-04` (`0` khóa/DB), giảm `5.7G → 21M` (thu hồi `~5,804 MB`, bộ nhớ trống tăng `76G → 82G`).
- **Keystore cá nhân cố định (ngoài Git, `mode=600`):** `~/.android/localfm-release.p12` (`CN=Local FM Personal`, V3.0 SHA-256 `65b6b8da...`) + `~/.android/localfm-release.env`; dự phòng tại `~/None/backup/local-fm/keystore_personal/`; `artifacts/build.sh` tự nạp env cho `release`/`bundle`/`all`.
- **Tính năng mới (`LocalDataBackup.kt`, SHA256 `3eab6c93218ddaa9f94e6362eb6dea0fb8fc608734e7478ce80151c769a8ff4a`):** Sao lưu / Khôi phục 5 DB + `search_index_v1.bin` + prefs ra `/storage/emulated/0/Download/LocalFM-Backup/` kiểm `manifest.sha256` trước khi ghi atomic; bản dự phòng pre-release lưu tại `~/None/backup/local-fm/app_data_pre_release_20261213_220541` (`8/8 OK`, `269.1 MiB`).
- **Bản cài thực tế trên Android 17 (Release R8 non-debuggable):** `app-release.apk` (`40628345` bytes, SHA256 `f45846e383a06cc3562ac94cb30e6f3d05d652964bd7ce0171e58228faf0755d`, `0 ACCESS_NETWORK_STATE`, `dex_count=1` giữ `DeepBridgeDaemon` & `OrtSession`, `0` missing rules) — đã khôi phục `269.1 MiB` DB (`SigLIP2 4260`), khóa test hook (`SecurityException`), `DEEP` UID 2000 chạy sống (`142 TM`), `0` nút `<48dp`, **cuộn 120 Hz đạt `99.95%` mượt (`Janky 1/1968 = 0.05%`, `Slow UI = 0`, `P50/90/95/99 = 5/6/6/8ms`, GPU `P99 = 4ms`)**, `Native Heap = 28.1 MB` sau `HOME 5s`, `0 crash`.
### Mốc Chặng D — Cụm D1 PASS (`85060a2`, 2026-12-14 02:21 +0700)

- **Phạm vi vá (3 file, `+572/-207`):** `FileOps.kt` (`aaf7248d8da184aeb0c18ee78b01cebf8db36251e6beaa35a59101f0039ef634`), `FileTransferEngine.kt` (`d595b43a2c4eb1054455e8f67f07ec6ed5bab3b07abe2417cf648c2c67bc646c`), `FileBrowserUi.kt` (`eab77549d9ff87a1314d138274d2d4f1852b714ea5044f01d9a9de6e1c6c2455`).
- **8 lỗi logic cốt lõi đã xử lý:** (1) triệt deadlock đệ quy `workerPool` 8 luồng khi `CUT >= 8` thư mục Local, (2) triệt race trùng tên đích cùng đợt dán (không phân biệt hoa-thường trên FUSE), (3) an toàn symlink & broken symlink ở Delete/Copy/Scan (`NOFOLLOW_LINKS`), (4) chặn xóa nhầm nguồn khi `listFiles()==null` hoặc `mkdirs()` lỗi, (5) dọn tệp SAF 0-byte khi hủy/lỗi, (6) đếm đúng theo mục gốc trong `runDeleteDeep`, (7) đổi tên 2 bước hỗ trợ đổi hoa-thường trên FUSE + siết `validateName` + giữ `lastModified` + gọi `MediaScannerConnection.scanFile`, (8) lọc `isDir` & `showHidden` cho `TERMUX`/`DEEP` và `SIZE > 0`/`isFile`/`isBlackholeDirName` trong Danh mục.
- **Release R8 cài đè (`artifacts/build.sh release --install`, không gỡ app):** `app-release.apk` (`40628345` bytes, SHA256 `fb04cd08753d4d63490922f511601f8a0194786038dbc1a058fd219a319c4c72`, `CN=Local FM Personal`, `0 ACCESS_NETWORK_STATE`, `1` DEX giữ `DeepBridgeDaemon` & `OrtSession`, `0` missing rules) — bảo toàn `100%` `269.1 MiB` DB (`SigLIP2 4260`), `DEEP` UID 2000 sống, đổi tên hoa-thường FUSE `d1_case_test.txt -> D1_Case_Test.txt` PASS, `0` crash.

### Chuẩn UI Automation v2 (`~/ui-auto/` @ `cd02e08`, 2026-12-14 02:57 +0700 — dùng chung mọi dự án)

- **Vị trí & thực thi toàn cục:** Repo độc lập `/data/data/com.termux/files/home/ui-auto` (`main @ cd02e08`, 10 tệp), symlink `/data/data/com.termux/files/usr/bin/ui-auto -> /data/data/com.termux/files/home/ui-auto/bin/ui-auto` (không chạm `~/.bashrc` hay repo dự án).
- **Nền công cụ đã xác minh trên Termux / Android 17 (SDK 37, `1280x2772`, `520dpi`):** `Python 3.14.10`, `OpenCV 5.1.0` (`cv2.setNumThreads(2)`), `NumPy 2.5.5`, `lxml 6.2.0`, `Tesseract 5.5.5` (`eng+vie`, `OMP_THREAD_LIMIT=2`), `/data/local/tmp/yadb` (`SHA256 5274791fd4d915f3...`).
- **Kiến trúc 4 giai đoạn đạt 6 tiêu chí (Nhanh · Chính xác · Thông minh · Mượt mà · Sang · Xịn / 0 rác):**
  1. **Tiền điều kiện (`core/device.py`):** Bắt ADB động cứng cổng `:5555` (fallback `adbb`), ép màn hình mở khóa (`Awake` & `keyguard=false`), đọc `wm size`/`wm density`, hỗ trợ `--front` kéo Termux về tiền cảnh.
  2. **Thu thập SONG SONG (`core/parallel_capture.py`):** Chạy đồng thời 2 luồng (`ThreadPoolExecutor`): Luồng A dump cây UI (`yadb -layout` → fallback `uiautomator dump`, parse `lxml`) + Luồng B chụp ảnh thẳng RAM (`exec-out screencap -p` → fallback `yadb -screenshot`) → OpenCV tự nhận Dark Mode (`mean < 128` đảo màu + CLAHE + scale `720px`) → `tesseract stdin stdout -l vie+eng --oem 1 --psm 11 tsv` (+ hỗ trợ `cv2.matchTemplate` đa tỷ lệ). Đo thực chiến trên Local FM Release R8: tiết kiệm **`540–573ms/lần`** (~98% thời gian Tree chạy song song).
  3. **Hợp nhất lọc trùng & Auto-Scroll (`core/fusion_dedup.py`, `core/scroller.py`):** So khớp chéo Tree ↔ Vision bằng IoU/containment + text chuẩn hóa bỏ dấu (`unicodedata` + `difflib`) → gộp node trùng thành `fused` giữ tọa độ chính xác của Tree + nhãn OCR (đo thực tế gộp `23` mục trùng thành `17 fused`). Khi chưa thấy đích: tự tìm container `scrollable="true"` (ưu tiên popup/sheet `scrollables[-1]`), cuộn êm không quán tính (`yadb -swipe`), dừng sớm bằng vân tay kép (`label_fp` + OpenCV `frame_diff`).
  4. **Chống nhiễu toast & Dọn rác 2 đầu bắt buộc (`core/yadb_driver.py`, `core/gc_cleanup.py`):** Mặc định `--toast-wait 4.2` giây sau mọi lệnh chạm clipboard / `yadb -keyboard` (đã xác minh `0` dấu vết toast clipboard lọt vào OCR). Khối `finally` + `atexit` + `SIGINT`/`SIGTERM` luôn xóa sạch 100% `/data/local/tmp/uiauto_<sid>*` & `~/None/tmp/ui-auto/<sid>/` (tuyệt đối không chạm `/data/local/tmp/yadb` hay tệp dự án khác; đo thực tế `0` rác cả 2 đầu).
- **Lệnh CLI chuẩn:** `ui-auto doctor`, `ui-auto scan`, `ui-auto find --text "..." --scroll 4`, `ui-auto tap --text "..." --scroll 4`, `ui-auto type "..." --clear`, `ui-auto swipe ...`, `ui-auto pinch ...`, `ui-auto assert-a11y --min-dp 48`, `ui-auto run <flow.json>`, `ui-auto gc`.
- **SHA256 9 tệp cốt lõi `~/ui-auto/` (`cd02e08`):**
  - `5d0ec1036b6d29e72b964d880e6e21cba7fb47883ee014a6588940177db0f415  bin/ui-auto`
  - `5c1fb41d0cb6292696a85316f486a3aa5ea1114e931beb466f836c61dc37ddf2  README.md`
  - `74d2695db064bf3b58f0504f7a5d323e6f193bd05696585ba30d455bfe88051e  core/__init__.py`
  - `9f0b1e7d34e3e92b830dd7b0d186e86325c20e22ebf6cc7e0fba5a45d5e0cd81  core/device.py`
  - `c705763fa72a3dbcb2779adc31888e46fcc774b28f226033624cd7d9ac2e8506  core/fusion_dedup.py`
  - `b7f6b2a7878078a8347bfd064d598a3f42f5517b403670bc5ea26bdc76105dcf  core/gc_cleanup.py`
  - `1f20f3b095d9e08ed31e05e77a9247989a3edfa4565e33bf3a46762bdf6ba109  core/parallel_capture.py`
  - `5dd580fb735c7ae45d05e2e8d69a27ffb3bbf81ca286eb25ea64f9342a5e51b6  core/scroller.py`
  - `9b044b73ae6fe3ab00ccdcc95417943d794aad27a4dfbb3f949ff818ef38929a  core/yadb_driver.py`

## D2-1 — Hợp đồng định danh SAF

- Trạng thái: thiết kế được Bosz duyệt; ghi nhận tại phiên 20261218T181657Z-27357.
- Phạm vi: chuẩn hóa định danh SAF xuyên suốt Local FM; không mở rộng sang D2-2 đến D2-5.
- Nguyên tắc: tách định danh tài liệu, quyền truy cập và vị trí xuất hiện. Không coi `documentId` là đường dẫn; không phân tích cấu trúc nội bộ của ID.
- Mô hình miền dự kiến:
  - `SafDocumentId(providerAuthority, documentId)`: định danh tài liệu trong phạm vi một DocumentsProvider.
  - `SafAccessScope(treeUri)`: capability truy cập được cấp; giữ nguyên URI gốc, không tự chuẩn hóa hoặc thay thế bằng URI của scope khác.
  - `SafOccurrence(documentId, accessScope, parentDocumentId)`: một lần xuất hiện của tài liệu dưới một thư mục cha trong một scope cụ thể.
  - `SafNodeRef` hoặc kiểu tương đương: tham chiếu thao tác phải mang đủ scope và parent khi thao tác phụ thuộc quan hệ cha-con.
- Quy tắc identity:
  - Khóa định danh tài liệu là cặp `(providerAuthority, documentId)`.
  - Authority được lấy từ `treeUri.authority`; từ chối dữ liệu thiếu authority hoặc documentId rỗng.
  - `documentId` là opaque, có thể chứa `/`, `:`, `%`, Unicode hoặc ký tự phân cách; tuyệt đối không dùng `substringBeforeLast`, `startsWith` hoặc `trimEnd('/')` để suy ra quan hệ.
  - Một tài liệu có thể có nhiều parent; cùng một tài liệu có thể được truy cập qua nhiều tree URI.
- Quy tắc occurrence:
  - Khóa occurrence phải phân biệt `treeUri`, `parentDocumentId` và document identity.
  - Duyệt/quét không được gộp các occurrence chỉ vì trùng `documentId`.
  - Traversal phải có giới hạn thời gian/số node và bảo vệ chu trình theo quan hệ thực tế; không thay bằng giả định đường dẫn.
- Quy tắc khóa lưu trữ:
  - Khóa nội dung phiên bản mới dùng namespace `saf:v2`.
  - Thành phần authority và documentId phải được mã hóa riêng bằng Base64URL không padding; không ghép ID thô bằng dấu phân cách.
  - Khóa occurrence dùng schema có phiên bản và biểu diễn lossless cho scope, parent và document identity.
  - Không dùng chuỗi hiển thị hoặc `relPath` làm định danh tài liệu.
- Quy tắc cache:
  - Cache listing/in-flight giữ `treeUri + parentDocumentId + bộ lọc/sắp xếp`.
  - Cache mốc sửa đổi và metadata thư mục giữ scope cùng document identity/occurrence tương ứng.
  - Metadata nội tại có thể dùng document identity; metadata về vị trí, đường dẫn và quyền phải giữ occurrence/access scope.
  - Thu hồi grant phải vô hiệu hóa cache phụ thuộc scope đó.
- Quy tắc quan hệ cha-con:
  - Ưu tiên API quan hệ tài liệu của `DocumentsContract` khi hệ điều hành hỗ trợ.
  - API thấp hơn phải kiểm tra bằng đồ thị parent-child truy vấn thật, có giới hạn và chống chu trình.
  - Clipboard và transfer phải lưu source tree URI cùng source parent; không suy parent từ documentId.
  - Move/remove phải dùng đúng source parent và destination parent; phân biệt xóa tài liệu với gỡ một quan hệ parent cụ thể.
- Quy tắc Search/AI:
  - FTS/OCR/ASR/Vector dùng document identity cho nội dung; ánh xạ kết quả về các occurrence còn truy cập được.
  - Một content record có thể ánh xạ tới nhiều occurrence; không để khóa nội dung làm mất vị trí xuất hiện.
  - Search hit, AI media source và thao tác mở file phải giữ được access scope chính xác.
- Quy tắc whitelist/QR:
  - Exclusion mới phải nhắm đúng occurrence theo hợp đồng đã phiên bản hóa.
  - Exclusion legacy `saf:<docId>` thiếu authority/tree/parent phải được giữ nguyên dưới dạng legacy không phân giải; xử lý bảo thủ để tránh vô tình đưa dữ liệu bị loại trừ vào ZIP.
  - Whitelist SAF mới phải lưu parentDocumentId cùng treeUri và documentId.
  - Whitelist cũ thiếu parent không được tự suy parent bằng cách cắt documentId; giữ trạng thái legacy bảo thủ cho đến khi có cách phân giải đáng tin cậy.
- Quy tắc migration:
  - Đọc được schema cũ và mới trong giai đoạn chuyển tiếp.
  - Không xóa khóa `saf:<docId>` chưa phân giải; không tự gán authority hoặc parent khi thiếu provenance.
  - Chỉ chuyển legacy khi có provenance đủ tin cậy và snapshot SAF hoàn tất chứng minh ánh xạ; nếu scan thiếu, timeout, lỗi quyền hoặc grant bị thu hồi thì giữ nguyên dữ liệu legacy.
  - Không prune dữ liệu SAF dựa trên snapshot không hoàn chỉnh.
  - Rebuild/reindex phải có checkpoint, xác minh số lượng và tính toàn vẹn trước khi chuyển trạng thái sử dụng; giữ dữ liệu cũ cho đến khi migration được xác nhận.
  - Mọi thay đổi schema phải có dual-read/compatibility và đường kiểm tra phục hồi; không xóa DB cũ trong cùng lượt chuyển đổi.
- Phạm vi source cần phối hợp khi triển khai: `TermuxSafOps.kt`, `FileTransferEngine.kt`, `StorageAnalyzerEngine.kt`, `SearchEngine.kt`, `FileOps.kt`, `AiIndexService.kt`, `SearchIndexStore.kt`, `MediaOcrStore.kt`, `AudioAsrStore.kt`, `SemanticAiStore.kt`, `WhitelistStore.kt`, `WhitelistUi.kt`, `FileBrowserUi.kt`, `QrDropServer.kt`, `WebRunnerUi.kt`, `SearchUi.kt` và mọi call-site được xác nhận khi re-fetch source.
- Ma trận kiểm thử bắt buộc:
  1. Cùng chuỗi documentId dưới hai authority khác nhau.
  2. Một document có nhiều parent trong cùng provider.
  3. Một document truy cập qua nhiều tree URI.
  4. ID chứa `/`, `:`, `%`, Unicode và ký tự phân cách.
  5. Grant bị thu hồi khi cache đang có dữ liệu.
  6. Copy/cut/move/remove dùng đúng source parent và destination parent.
  7. Search/FTS/OCR/ASR/Vector/AI mở đúng occurrence.
  8. Whitelist legacy được giữ; QR ZIP không rò dữ liệu bị loại trừ.
  9. Scan bị hủy/timeout/lỗi không prune index hợp lệ.
  10. Cache đồng thời không rò dữ liệu giữa các scope.
  11. Đo cold/warm performance và so sánh với baseline trước thay đổi.
- Chia chặng đã duyệt:
  - D2-1A: hợp đồng identity, occurrence, cache, parent relationship và migration — chặng hiện tại.
  - D2-1B: model SAF cốt lõi, `TermuxSafOps`, clipboard/transfer, cache, `FolderMetaCache`, `UnifiedIndexSync`.
  - D2-1C: Search, FTS/OCR/ASR/Vector, AI Index, Whitelist, FileBrowser, QR ZIP và các call-site liên quan.
  - D2-1D: migration tests, kiểm thử hồi quy, xác minh toàn vẹn, hiệu năng, Debug build và Git checks.
- Điều kiện dừng: bất kỳ migration ambiguity, scan không hoàn chỉnh, grant lỗi, test mất dữ liệu hoặc diff ngoài phạm vi đều phải dừng tại trạm lỗi; không tự rollback hoặc xóa dữ liệu cũ.
- Giới hạn bằng chứng: đây là hợp đồng thiết kế. Nó không chứng minh collision đã xảy ra trên thiết bị, không chứng minh runtime hiện tại và không xác nhận bất kỳ kiểm thử nào đã PASS.
