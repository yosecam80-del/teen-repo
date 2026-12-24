# Local FM — Architecture Anchor

## 1. Bản chất sản phẩm

Local FM là ứng dụng Android quản lý và khai thác dữ liệu lưu trữ trên thiết bị. Ứng dụng hợp nhất nhiều cơ chế lưu trữ thành một không gian duyệt, tìm kiếm, phân loại, thao tác và phân tích thống nhất.

Các chức năng quản lý tệp cốt lõi hoạt động độc lập với AI. AI là lớp năng lực mở rộng cho nhận diện, trích xuất, tìm kiếm ngữ nghĩa và phân tích nội dung.

Các năng lực sản phẩm được tổ chức quanh năm thuộc tính chất lượng: tốc độ, độ chính xác, khả năng thông minh, độ mượt và mức độ hoàn thiện.


<!-- BOSZ-PRODUCT-OUTCOME:START -->
### 1.1. Hợp đồng đầu ra sản phẩm đã chốt

Local FM là **một ứng dụng thống nhất quản lý ba vùng dữ liệu LOCAL, TERMUX và DEEP**. Tính thống nhất nằm ở trải nghiệm và khả năng phối hợp chức năng; không đồng nghĩa ba vùng dùng chung một cơ chế truy cập hoặc quản lý dữ liệu.

**Mỗi vùng giữ cơ chế quản lý riêng:**
- LOCAL được quản lý bằng cơ chế truy cập lưu trữ Android phù hợp với quyền được cấp.
- TERMUX được quản lý qua SAF và DocumentsProvider.
- DEEP được quản lý qua cầu nối tiến trình Termux.
- Mỗi vùng có không gian Media và luồng quản lý Media riêng, phù hợp với cơ chế truy cập của vùng đó.

**Chuyển dữ liệu liên vùng:**
- Ứng dụng phải hỗ trợ luồng chuyển dữ liệu giữa các vùng theo các cặp nguồn–đích được hỗ trợ.
- Luồng chuyển phải nhanh, mượt và chính xác; phải bảo toàn đúng dữ liệu, vị trí và ngữ nghĩa thao tác của nguồn/đích.
- Không đánh đồng sao chép, di chuyển, xóa tài liệu và gỡ occurrence; mỗi thao tác phải giữ đúng ngữ nghĩa của vùng lưu trữ tương ứng.

**Chuẩn chất lượng bắt buộc cho từng tính năng/chức năng:**

Mỗi tính năng phải đồng thời đáp ứng đầy đủ cả năm tiêu chí, không chia nhỏ để tính năng này đạt tiêu chí này còn tính năng khác đạt tiêu chí khác:
1. **Nhanh:** phản hồi và xử lý nhanh.
2. **Chính xác:** kết quả và thao tác đúng dữ liệu, đúng ngữ nghĩa.
3. **Mượt:** luồng thao tác liền mạch, không gây gián đoạn bất hợp lý.
4. **Thông minh:** hiểu đúng ngữ cảnh và xử lý phù hợp.
5. **Chất lượng cao:** hoàn thiện, ổn định và đáng tin cậy.

Năm tiêu chí là điều kiện đồng thời áp dụng cho từng tính năng, không phải điểm cộng bù trừ giữa các tính năng.

**Nguyên tắc nghiệm thu:** sự tồn tại của màn hình, class, engine hoặc call-site chỉ chứng minh có thành phần source; không tự chứng minh tính năng đạt chuẩn. Mỗi kết luận PASS phải có bằng chứng phù hợp ở cấp source, kiểm thử hoặc runtime. Khi chưa có bằng chứng, trạng thái phải là UNKNOWN hoặc chưa nghiệm thu.

<!-- BOSZ-PRODUCT-OUTCOME:END -->
## 2. Mô hình ba vùng dữ liệu

### 2.1. LOCAL

LOCAL đại diện cho vùng lưu trữ dùng chung của Android. Các thao tác tệp sử dụng mô hình `java.io.File` và các API hệ thống phù hợp với quyền truy cập được cấp.

`FileOps` cung cấp các thao tác nền tảng như liệt kê, phân loại, sắp xếp, đọc metadata, kiểm tra liên kết tượng trưng và quản lý cache liên quan đến hệ thống tệp.

### 2.2. TERMUX

TERMUX đại diện cho dữ liệu trong không gian Termux được ứng dụng tiếp cận thông qua Storage Access Framework (SAF).

Danh tính và quyền truy cập của dữ liệu TERMUX gắn với DocumentsProvider, document URI và tree URI. Việc duyệt, đọc, ghi và thao tác tài liệu đi qua `ContentResolver`, `DocumentsContract` và lớp tích hợp `TermuxSafOps`.

SAF là một giao diện truy cập tài liệu do provider quản lý; document ID không mang ngữ nghĩa đường dẫn tệp thông thường.

### 2.3. DEEP

DEEP đại diện cho các vùng Android/data và Android/obb được tiếp cận qua cầu nối tiến trình Termux.

`DeepBridge.kt` chứa giao thức và phía ứng dụng của cầu nối. `DeepBridgeDaemon` là tiến trình phụ trợ được khởi chạy qua `app_process64`; giao tiếp giữa ứng dụng và daemon sử dụng Binder. `DeepBridgeProvider` là điểm tích hợp được khai báo trong Android Manifest.

Cầu nối tách quyền truy cập vùng sâu khỏi tiến trình giao diện chính. Các thao tác được biểu diễn qua giao thức riêng, bao gồm liệt kê, tạo thư mục, đổi tên, xóa, sao chép/di chuyển và đọc nội dung.

## 3. Mô hình kiến trúc tổng thể

Kiến trúc ứng dụng được chia thành các lớp chức năng có quan hệ phụ thuộc:

### 3.1. Lớp giao diện

`MainActivity.kt` là điểm vào ứng dụng và nơi khởi tạo các thành phần cấp ứng dụng.

Các màn hình Compose được chia theo miền chức năng:

- `FileBrowserUi.kt`: duyệt và quản lý tệp.
- `MediaGridUi.kt`, `MediaViewerUi.kt`: hiển thị và xem nội dung đa phương tiện.
- `SearchUi.kt`: tìm kiếm và trình bày kết quả.
- `StorageAnalyzerUi.kt`: giao diện phân tích lưu trữ.
- `WhitelistUi.kt`: quản lý phạm vi loại trừ và danh sách được phép.
- `DocumentStudioUi.kt`, `DocumentEditorActivity.kt`: mở và chỉnh sửa tài liệu.
- `DeepBridgeUi.kt`: trạng thái và thao tác vùng DEEP.
- `MediaStudioUi.kt`, `ArchiveUi.kt`, `WebRunnerUi.kt`: các công cụ chuyên biệt.

Lớp giao diện biểu diễn trạng thái và chuyển yêu cầu xuống các engine hoặc lớp truy cập dữ liệu tương ứng.

### 3.2. Lớp miền và xử lý

Các thành phần xử lý chính gồm:

- `FileOps.kt`: thao tác hệ thống tệp LOCAL, mô hình `FileItem`, phân loại và cache liên quan.
- `TermuxSafOps.kt`: truy cập và thao tác tài liệu SAF trong TERMUX.
- `DeepBridge.kt`: giao thức và tích hợp truy cập DEEP.
- `FileTransferEngine.kt`: điều phối sao chép, di chuyển, cắt/dán và các luồng chuyển dữ liệu giữa vùng.
- `SearchEngine.kt`: phân tích truy vấn, hợp nhất nguồn và tạo kết quả tìm kiếm.
- `StorageAnalyzerEngine.kt`: đồng bộ dữ liệu chỉ mục và tổng hợp metadata phục vụ phân tích.
- `ArchiveEngine.kt`: xử lý lưu trữ nén và mã hóa.
- `QrDropServer.kt`: luồng trao đổi dữ liệu qua QR và kết nối mạng cục bộ.

Các engine là lớp trung gian giữa giao diện, mô hình dữ liệu và cơ chế truy cập từng vùng.

### 3.3. Lớp chỉ mục và lưu trữ

Kiến trúc tìm kiếm kết hợp dữ liệu tệp, metadata và nội dung được trích xuất.

Các thành phần lưu trữ và chỉ mục được phân chia theo loại dữ liệu:

- `SearchIndexStore.kt`: dữ liệu phục vụ tìm kiếm văn bản và chỉ mục.
- `MediaOcrStore.kt`: dữ liệu nhận diện chữ trong ảnh.
- `AudioAsrStore.kt`: dữ liệu nhận diện giọng nói.
- `SemanticAiStore.kt`: vector ngữ nghĩa và dữ liệu phục vụ tìm kiếm tương đồng.
- `WhitelistStore.kt`: dữ liệu cấu hình phạm vi được phép hoặc loại trừ.
- `AiModelHub.kt`: cấu hình, định danh và tổ chức các mô hình AI.

`UnifiedIndexSync` là lớp phối hợp snapshot dữ liệu LOCAL, SAF và DEEP cho các chức năng khám phá, tìm kiếm và phân tích.

### 3.4. Lớp dịch vụ nền

`AiIndexService.kt` thực hiện tác vụ học và xây dựng chỉ mục AI trong nền. `MediaKeepAliveService.kt` là thành phần dịch vụ liên quan đến hoạt động đa phương tiện.

Vòng đời dịch vụ, tiến trình nền và vòng đời giao diện là các miền trạng thái riêng, có tương tác thông qua dữ liệu và cơ chế điều phối của ứng dụng.

## 4. Mô hình định danh SAF

SAF có ba khái niệm độc lập: định danh tài liệu, phạm vi truy cập và lần xuất hiện của tài liệu trong cây thư mục.

### 4.1. Document identity

`SafDocumentId(providerAuthority, documentId)` biểu diễn danh tính của một tài liệu trong một DocumentsProvider.

Khóa định danh tài liệu là cặp:

`(providerAuthority, documentId)`

`documentId` là chuỗi opaque do provider cấp. Chuỗi có thể chứa dấu `/`, `:`, `%`, Unicode hoặc các ký tự phân cách. Nội dung chuỗi không biểu diễn cấu trúc cây thư mục và không mang ngữ nghĩa đường dẫn.

### 4.2. Access scope

`SafAccessScope(treeUri)` biểu diễn capability truy cập được cấp thông qua một tree URI.

Scope xác định phạm vi quyền truy cập của ứng dụng đối với cây tài liệu. Cùng một document identity có thể được tiếp cận qua nhiều tree URI khác nhau.

### 4.3. Occurrence

`SafOccurrence(documentIdentity, accessScope, parentDocumentId)` biểu diễn một lần xuất hiện của tài liệu dưới một thư mục cha trong một scope cụ thể.

Một tài liệu có thể có nhiều occurrence, kể cả nhiều parent trong cùng provider. Vì vậy document identity không thay thế được occurrence identity.

Khóa occurrence phải biểu diễn đầy đủ scope, parent và document identity. Các thao tác phụ thuộc vị trí cha-con sử dụng tham chiếu occurrence thay vì chỉ sử dụng document ID.

### 4.4. Quan hệ cha-con

Quan hệ cha-con thuộc đồ thị tài liệu do provider quản lý. `parentDocumentId` là dữ liệu quan hệ được truyền từ ngữ cảnh duyệt hoặc nguồn dữ liệu.

Quan hệ này không được suy ra bằng cách phân tích chuỗi document ID. Các thao tác ancestry dựa trên quan hệ tài liệu mà provider cung cấp hoặc đồ thị parent-child truy vấn thực tế.

## 5. Cache và snapshot

Cache trong Local FM phục vụ nhiều miền dữ liệu khác nhau:

- Cache danh sách thư mục.
- Cache metadata thư mục.
- Cache thời gian sửa đổi.
- Cache snapshot dữ liệu SAF.
- Cache dữ liệu DEEP.
- Cache chỉ mục trong RAM và dữ liệu lưu trên đĩa.

Khóa cache phản ánh danh tính của dữ liệu mà cache đại diện.

Đối với SAF, cache listing và tác vụ đang thực hiện gắn với access scope và parent occurrence. Metadata nội tại của tài liệu có thể gắn với document identity; metadata về vị trí, đường dẫn và quyền truy cập gắn với occurrence hoặc access scope.

Snapshot là ảnh chụp dữ liệu tại một thời điểm. Snapshot có thể được dùng để đồng bộ chỉ mục, dựng danh sách và tính metadata. Tính đầy đủ của snapshot ảnh hưởng trực tiếp đến độ tin cậy của các phép đối chiếu và đồng bộ dữ liệu.

## 6. Kiến trúc chuyển dữ liệu

`FileTransferEngine` điều phối luồng chuyển dữ liệu giữa các nguồn LOCAL, TERMUX và DEEP.

Mỗi mục nguồn có thông tin định danh và ngữ cảnh truy cập phù hợp với vùng lưu trữ. Đích chuyển có ngữ cảnh riêng, bao gồm thư mục cha và cơ chế tạo mục đích.

Đối với SAF, ngữ cảnh nguồn bao gồm tree URI và parent document ID; ngữ cảnh đích bao gồm tree URI và parent document ID của thư mục đích.

Sao chép tạo một bản thể hiện dữ liệu ở đích. Di chuyển là một luồng phối hợp giữa việc tạo dữ liệu ở đích và xử lý nguồn. Xóa tài liệu và gỡ một occurrence là hai ngữ nghĩa khác nhau: xóa tác động đến document theo API provider, còn gỡ occurrence tác động đến quan hệ xuất hiện trong một parent cụ thể.

Clipboard là trạng thái trung gian của luồng chuyển dữ liệu. Thông tin nguồn được giữ cùng ngữ cảnh cần thiết để xác định đúng occurrence khi thao tác tiếp tục.

## 7. Kiến trúc tìm kiếm và phân tích

Local FM cung cấp một lớp tìm kiếm thống nhất trên ba vùng dữ liệu.

`SearchEngine` tiếp nhận truy vấn, phân tích điều kiện tìm kiếm và hợp nhất kết quả từ các nguồn. Kết quả có thể bao gồm metadata tệp, nội dung văn bản, OCR, ASR và dữ liệu vector ngữ nghĩa.

Các nhánh tìm kiếm có vai trò riêng:

- Tìm theo tên, loại tệp và metadata.
- Tìm kiếm văn bản qua chỉ mục FTS.
- Tìm nội dung trích xuất từ ảnh qua OCR.
- Tìm nội dung trích xuất từ âm thanh qua ASR.
- Tìm kiếm tương đồng ngữ nghĩa qua vector.

`StorageAnalyzerEngine` đồng bộ các tập dữ liệu LOCAL, SAF và DEEP thành mô hình thống nhất phục vụ thống kê và phân tích.

Đối với SAF, bản ghi nội dung và vị trí xuất hiện là hai lớp dữ liệu khác nhau. Một bản ghi nội dung có thể ánh xạ đến nhiều occurrence có quyền truy cập hợp lệ.

## 8. Kiến trúc AI

AI là lớp mở rộng nằm trên nền quản lý dữ liệu và chỉ mục.

`AiModelHub` quản lý định danh, cấu hình và các nhóm mô hình. Các engine chuyên biệt xử lý từng loại dữ liệu:

- `MediaOcrStore.kt` và các thành phần liên quan: OCR.
- `AudioAsrStore.kt`: ASR.
- `SemanticAiStore.kt`: vector ngữ nghĩa.
- `AiIndexService.kt`: điều phối tác vụ học và lập chỉ mục nền.

AI tạo metadata hoặc biểu diễn ngữ nghĩa bổ sung cho dữ liệu gốc. Các dữ liệu này không thay thế danh tính tài liệu, quyền truy cập hoặc occurrence của nguồn.

Chức năng quản lý tệp cơ bản không phụ thuộc vào tính khả dụng của mô hình AI.

## 9. Ranh giới bảo mật và quyền truy cập

Ba vùng dữ liệu có cơ chế truy cập khác nhau:

- LOCAL dựa trên quyền và API lưu trữ Android.
- TERMUX dựa trên quyền SAF và capability được cấp theo tree URI.
- DEEP dựa trên cầu nối tiến trình và giao thức Binder.

Android Manifest khai báo các permission, activity, service và provider tạo nên bề mặt tích hợp của ứng dụng.

`DeepBridgeProvider`, `DeepBridgeDaemon` và giao thức Binder tạo ranh giới giữa ứng dụng giao diện và tiến trình phụ trợ vùng sâu.

Dữ liệu AI, chỉ mục tìm kiếm, cache và clipboard là các lớp dữ liệu phụ trợ. Chúng không thay thế cơ chế cấp quyền của nguồn lưu trữ.

## 10. Cấu trúc mã nguồn

Package chính: `dev.bosz.localfm`.

Các tệp Kotlin trong `app/src/main/java/dev/bosz/localfm/` được tổ chức theo miền chức năng thay vì một lớp xử lý đơn khối.

Các nhóm thành phần chính:

- Khởi tạo và giao diện: `MainActivity.kt`, các tệp `*Ui.kt`.
- Hệ thống tệp và chuyển dữ liệu: `FileOps.kt`, `FileTransferEngine.kt`, `TermuxSafOps.kt`.
- Vùng sâu: `DeepBridge.kt`, `DeepBridgeUi.kt`.
- Tìm kiếm và phân tích: `SearchEngine.kt`, `SearchIndexStore.kt`, `StorageAnalyzerEngine.kt`.
- AI và dữ liệu đa phương tiện: `AiModelHub.kt`, `AiIndexService.kt`, `MediaOcrStore.kt`, `AudioAsrStore.kt`, `SemanticAiStore.kt`.
- Tài liệu và nội dung: `DocumentStudioUi.kt`, `DocumentEditorActivity.kt`, `WebRunnerUi.kt`.
- Công cụ dữ liệu: `ArchiveEngine.kt`, `QrDropServer.kt`, `LocalDataBackup.kt`.

Các quan hệ phụ thuộc chi tiết được xác định bởi import, call-site và luồng dữ liệu thực tế trong source; tên tệp chỉ thể hiện ranh giới tổ chức, không tự chứng minh toàn bộ quan hệ gọi.

## 11. Nền tảng kỹ thuật

Ứng dụng sử dụng Kotlin và Android Gradle Plugin, giao diện dựa trên Jetpack Compose.

Các thư viện và nền tảng được khai báo trong Version Catalog gồm AndroidX, Compose Material 3, Coil, Media3, PDFBox Android, ML Kit Text Recognition, ONNX Runtime, Zip4j, Commons Compress và XZ.

Các thư viện được sử dụng theo miền chức năng: giao diện, vòng đời Android, hiển thị media, trích xuất nội dung, suy luận AI và xử lý archive.

Phiên bản thư viện cụ thể được quản lý tại `gradle/libs.versions.toml`; cấu hình ứng dụng và Android nằm trong các tệp Gradle và Android Manifest.

### 11.1. Build orchestration

`local-fm/artifacts/build.sh` là điểm vào điều phối build độc lập của Local FM. Script tự chứa logic kiểm tra môi trường, gọi Gradle và hậu kiểm artifact; không phụ thuộc các script hoặc profile runtime cũ trong `~/android-build/`.

Script sử dụng toolchain đã được cài sẵn trên Termux, gồm Bash, Java, Gradle, Android SDK và Android Build-tools. Mặc định Java là Java 21 tại `$PREFIX/lib/jvm/java-21-openjdk`, Gradle tại `$PREFIX/bin/gradle` và SDK tại `$HOME/android-sdk`. Các đường dẫn có thể được ghi đè bằng `LOCALFM_JAVA_HOME`, `LOCALFM_GRADLE_BIN` và `LOCALFM_SDK_ROOT`. Build-tools và Android platform được tự chọn phiên bản mới nhất khi không chỉ định `LOCALFM_BUILD_TOOLS_VERSION` hoặc `LOCALFM_PLATFORM_API`.

Trước khi build, script kiểm tra toolchain, Android platform, `android.jar` và các executable Build-tools cần thiết; các binary `aapt`, `aapt2`, `aidl` và `zipalign` phải là ELF ARM64. Script thiết lập Java/Android SDK environment và truyền đường dẫn AAPT2 tường minh cho Gradle.

Các chế độ build được hỗ trợ:

- `debug`: chạy `:app:assembleDebug`, sau đó hậu kiểm APK.
- `release`: chạy `:app:assembleRelease`, sau đó hậu kiểm APK.
- `bundle`: chạy `:app:bundleRelease`, sau đó hậu kiểm AAB.
- `all`: tạo cả release APK và release AAB.

Tùy chọn `--check` chỉ kiểm tra toolchain mà không chạy build. Tùy chọn `--install` yêu cầu ADB device khả dụng, cài APK, mở ứng dụng và kiểm tra PID cùng crash log. Các đối số sau `--` được chuyển tiếp cho Gradle.

Với build release, khi `AB_KEYSTORE_PATH` chưa được thiết lập, script có thể nạp cấu hình signing từ `~/.android/localfm-release.env`. Giá trị bí mật không được in ra log.

Hậu kiểm APK gồm ZIP alignment, chữ ký, permission và metadata badging. Hậu kiểm AAB gồm tính toàn vẹn ZIP, các entry cấu trúc bắt buộc, DEX và chữ ký. Các bước cài đặt/chạy ứng dụng chỉ thực hiện khi có `--install`.

Log và dữ liệu chẩn đoán của mỗi lần build được lưu theo session tại `~/None/tmp/local-fm/<session>/`. Script không tự cài hoặc nâng cấp toolchain; môi trường Java, Gradle, Android SDK và Build-tools phải tồn tại trước khi chạy.

## 12. Phân biệt thiết kế và hiện thực

Các mô hình miền trong tài liệu này mô tả kiến trúc đích và ngữ nghĩa dữ liệu.

Source code là hiện thực cụ thể tại từng snapshot. Một kiểu dữ liệu đã xuất hiện trong source không đồng nghĩa mọi call-site đã tuân theo đầy đủ hợp đồng kiến trúc tương ứng.

Các khác biệt giữa mô hình thiết kế và source được ghi nhận trong `Progress.md` dưới dạng lịch sử tiến hóa và khoảng cách kiến trúc. Những khác biệt đó không được diễn giải thành trạng thái runtime đã kiểm chứng.

<!-- BOSZ-UIUX-18PAGES:START -->
## 13. Kiến trúc UI/UX mục tiêu — 18 trang đã được Bosz duyệt

### 13.1. Mục tiêu

Tổ chức Local FM thành một ứng dụng quản lý thống nhất ba vùng dữ liệu LOCAL, TERMUX và DEEP, với 18 trang chức năng có trách nhiệm rõ ràng. Trải nghiệm điều hướng thống nhất nhưng mỗi vùng vẫn giữ cơ chế truy cập, quyền và ngữ nghĩa dữ liệu riêng.

Đây là kiến trúc UI/UX mục tiêu đã được Bosz duyệt ngày 2026-12-23. Nội dung này mô tả đích thiết kế, không xác nhận rằng source hoặc runtime đã triển khai xong.

### 13.2. Điều hướng toàn cục

Thanh điều hướng chính có đúng 5 tab:

1. **Home** — trang tổng quan.
2. **Explorer** — duyệt và quản lý dữ liệu.
3. **Media** — quản lý nội dung đa phương tiện.
4. **Transfer** — điều phối chuyển dữ liệu.
5. **Tools** — tập hợp công cụ chuyên sâu.

Không đưa cả 18 trang lên thanh điều hướng dưới. Các trang con được mở từ tab tương ứng.

Search luôn hiện diện ở header để truy cập nhanh. Explorer và Media có bộ chọn vùng LOCAL / TERMUX / DEEP. Chuyển trang phải giữ đúng ngữ cảnh cần thiết, không làm mất trạng thái thao tác đang diễn ra.

### 13.3. Nhóm A — Data Management (4 trang)

**1. Home Dashboard**
- Bento tổng quan: vòng dung lượng, cửa sổ kép và Rổ trắng.
- Bento điều hướng 2×2 gồm đúng LOCAL, TERMUX, DEEP và AI HUB; mỗi vùng chỉ xuất hiện một lần.
- Lịch sử tác vụ được mở từ menu ba chấm góc phải; không hiển thị trong nội dung Home.
- Không đặt lưới danh mục Media hoặc danh sách media gần đây trên Home.
- Media được truy cập từ tab Media: chọn vùng LOCAL / TERMUX / DEEP, sau đó chọn danh mục tương ứng.

**2. LOCAL Explorer**
- Breadcrumb, tìm kiếm, lọc, sắp xếp và đổi kiểu hiển thị.
- Danh sách/grid, chọn nhiều và thanh hành động theo ngữ cảnh.
- Details sheet và thao tác hàng loạt.
- Sử dụng FileOps và quyền lưu trữ Android phù hợp.

**3. TERMUX Explorer**
- Trạng thái kết nối và SAF tree.
- Breadcrumb theo quan hệ tài liệu do provider cung cấp.
- Danh sách tài liệu, thao tác provider-aware và trạng thái quyền/lỗi.
- Không suy diễn filesystem path từ documentId opaque.

**4. DEEP Explorer**
- Trạng thái Deep Bridge.
- Các vùng Android/data và Android/obb.
- Danh sách, chọn nhiều và thao tác hàng loạt.
- Hiển thị rõ trạng thái bridge khả dụng, mất kết nối hoặc lỗi.

### 13.4. Nhóm B — Per-zone Media (3 trang)

**5. LOCAL Media**
- Ảnh, video, audio theo tab.
- Album, thư mục, timeline và grid.
- Chọn nhiều, mở Media Studio và Media Viewer.
- Truy cập dữ liệu theo cơ chế LOCAL.

**6. TERMUX Media**
- Media trong SAF scope được cấp.
- Album và occurrence theo provider.
- Trạng thái quyền đọc, lỗi truy cập và thao tác phù hợp với SAF.
- Không đánh đồng document identity với occurrence.

**7. DEEP Media**
- Quét Media trong vùng DEEP.
- Nhóm nội dung, thumbnail và metadata.
- Viewer, chọn nhiều và chuyển dữ liệu.
- Phụ thuộc trạng thái Deep Bridge.

Ba trang Media là ba trải nghiệm theo vùng, không phải ba nhãn hiển thị trên cùng một luồng truy cập không phân biệt.

### 13.5. Nhóm C — Search & Coordination (3 trang)

**8. Unified Search**
- Search bar, chọn vùng, bộ lọc và nhóm kết quả.
- Hợp nhất metadata, FTS, OCR, ASR và semantic search.
- Thể hiện nguồn/provenance của kết quả.
- Hỗ trợ chọn nhiều và chuyển tới đúng vị trí dữ liệu.

**9. Storage Analyzer**
- Toàn cảnh dung lượng ba vùng.
- Phân bố loại tệp, tệp lớn, rác và dữ liệu trùng.
- Dry-run, xem trước thao tác, tái tổ chức và undo.
- Xóa dữ liệu phải có preview và xác nhận đúng phạm vi.

**10. Transfer Center**
- Chọn nguồn, đích và kiểu copy/cut/move.
- Queue nhiều mục, tiến độ từng mục và tổng tiến độ.
- Phân loại thành công, bỏ qua và lỗi.
- Retry có kiểm soát, hủy và xem kết quả.
- Bảo toàn ngữ nghĩa transfer của từng vùng; không đồng nhất delete document với remove occurrence.

### 13.6. Nhóm D — Advanced Tools (8 trang)

**11. AI Hub**
- Các tab Vision, Audio và Vector.
- Trạng thái model, model đang hoạt động và tải model.
- Thư mục model, cấu hình video frame depth và ngôn ngữ ASR.
- Vector stores, RAM và điều khiển tiến trình index.

**12. Whitelist**
- Dữ liệu quan trọng được nhóm theo vùng.
- Chọn nhiều, loại trừ và khôi phục.
- Tìm kiếm, mở nguồn gốc và thao tác theo loại dữ liệu.
- Tách QR Drop thành trang riêng.

**13. Archive**
- Compress, extract và browse archive.
- Định dạng, mức nén, AES-256 và password.
- Xử lý conflict, extract từng mục.
- Tiến độ và hủy tác vụ.

**14. Media Studio**
- Các tab Image, Audio và Video.
- Đầu vào hàng loạt, điều khiển chỉnh sửa.
- Chất lượng và cấu hình đầu ra.
- Preview, tiến độ và kết quả xử lý.

**15. Document Studio**
- Viewer/editor theo loại tài liệu.
- Trạng thái lưu, find/replace.
- Điều hướng trang PDF.
- Hỗ trợ các định dạng Office và nội dung văn bản theo năng lực hiện có.

**16. Web Runner**
- Địa chỉ web cục bộ hoặc ZIP.
- WebView, reload và trạng thái trang.
- Console log, lọc lỗi và thử nghiệm JavaScript.

**17. QR Drop**
- Trạng thái server, QR, địa chỉ và PIN.
- Quản lý receiver, chọn network.
- Queue upload/download.
- Lifecycle server được quản lý độc lập với Whitelist.

**18. Permissions & Connections**
- LOCAL All Files Access.
- TERMUX SAF, RUN_COMMAND và allow-external-apps.
- DEEP Bridge state.
- Refresh, kiểm tra và hướng dẫn xử lý sự cố.

### 13.7. Hợp đồng trải nghiệm xuyên suốt

Mỗi tính năng phải đồng thời đạt đủ năm tiêu chí đã chốt tại mục 1.1:
- Nhanh.
- Chính xác.
- Mượt.
- Thông minh.
- Chất lượng cao.

Không dùng kết quả tốt của một tính năng để bù cho tiêu chí chưa đạt ở tính năng khác.

Các nguyên tắc bắt buộc:
- Điều hướng thống nhất, trạng thái có chủ đích và phản hồi thao tác rõ ràng.
- Trạng thái loading, empty, error, permission-denied và disconnected phải được biểu diễn đúng.
- Hành động hàng loạt phải có phạm vi, kết quả và lỗi theo từng mục.
- Tính năng cốt lõi không phụ thuộc model AI.
- AI chỉ bổ sung hiểu nội dung, không thay thế identity, occurrence hoặc quyền truy cập nguồn.
- Mọi thao tác phải tôn trọng adapter và ngữ nghĩa riêng của LOCAL, TERMUX và DEEP.
- Không dùng placeholder để giả lập tính năng đã hoàn thành.

### 13.8. Nguyên tắc chuyển đổi kiến trúc

Ưu tiên tái cấu trúc UI/navigation trước, bảo toàn engine và semantics hiện có. Không viết lại engine nếu không có bằng chứng cần thiết.

Lộ trình triển khai đã được duyệt:
1. Navigation foundation.
2. Data pages.
3. Media pages.
4. Search & Coordination.
5. Advanced Tools.
6. UI/UX polish.
7. Release build và nghiệm thu.

Mỗi giai đoạn phải có phạm vi thay đổi, bằng chứng source/build/runtime và điểm dừng rõ ràng. Không tuyên bố hoàn thành 18 trang chỉ vì đã tạo route, enum, màn hình placeholder hoặc đổi tên menu.

### 13.9. Các ranh giới kiến trúc phải bảo toàn

- LOCAL tiếp tục dùng cơ chế truy cập Android và FileOps.
- TERMUX tiếp tục dùng SAF, DocumentsProvider, ContentResolver và DocumentsContract.
- DEEP tiếp tục đi qua DeepBridge/daemon/Binder.
- SAF document identity là `(providerAuthority, documentId)`, access scope là `treeUri`, occurrence giữ parent context.
- Không phân tích documentId để suy ra đường dẫn hoặc quan hệ cha-con.
- Transfer tiếp tục qua FileTransferEngine và giữ phân biệt copy, move, delete document, remove occurrence.
- Unified search và Storage Analyzer tiếp tục dựa trên các engine/index hiện có.
- QR Drop phải giữ đúng lifecycle, trạng thái server và cơ chế QrDropServer khi tách khỏi Whitelist.
- Build script, signing và toolchain hiện có được bảo toàn; build nghiệm thu dùng Release và AAPT2 override tường minh.

### 13.10. Phân biệt kiến trúc đích và hiện trạng

Kiến trúc 18 trang là mục tiêu đã duyệt, không phải bằng chứng implementation.

Các bằng chứng source đã đối chiếu tại snapshot Cloud `main` trong phiên 2026-12-23:
- `FileBrowserUi.kt` có `LocalFmApp()` điều phối tập trung và ViewMode hiện tại chưa tương ứng 18 trang.
- Navigation đang phân tán qua menu, callback và state.
- `MediaGridUi.kt` có luồng category dùng chung, có zone-aware loading nhưng chưa chứng minh ba Media page độc lập.
- `WhitelistScreen()` đang quản lý cả vòng đời `QrDropServer`.
- Transfer đang được điều phối trong `LocalFmApp()` và hiển thị qua `TransferProgressOverlay`; chưa có Transfer Center đầy đủ theo kiến trúc đích.
- Archive, Media Studio, Document Studio và Web Runner hiện có các luồng dialog/overlay.
- `MainActivity.kt` chủ yếu đảm nhiệm lifecycle, permission và khởi tạo `LocalFmApp()`; chưa có căn cứ để viết lại chỉ nhằm đổi navigation.

Mọi kết luận implementation hoặc runtime phải được cập nhật bằng source snapshot và output thực tế. Khi chưa có bằng chứng, ghi UNKNOWN/chưa nghiệm thu.

### 13.11. Quy chuẩn thị giác và ngôn ngữ UI/UX — Cosmic Black

#### Mục tiêu trải nghiệm
- Giao diện tinh gọn, dễ dùng, dễ hiểu và dễ dump để UI automatic có thể phân tích, dựng và duy trì giao diện nhất quán.
- Mỗi trang tập trung vào nhiệm vụ chính; loại bỏ thành phần dư thừa, nội dung lặp và trang trí không phục vụ thao tác.
- Cấu trúc thông tin, nhóm chức năng, trạng thái và hành động phải rõ ràng, có thứ bậc thị giác nhất quán.
- Câu chữ ngắn, dễ hình dung; hướng dẫn xuất hiện ngay tại nơi người dùng cần thao tác.
- Không buộc người dùng phải hiểu thuật ngữ kỹ thuật mới sử dụng được chức năng.

#### Ngôn ngữ thị giác — Cosmic Black
Phong cách tổng thể là giao diện công cụ kỹ thuật cao cấp, lấy cảm hứng từ không gian vũ trụ.

Tỷ lệ thị giác định hướng:
- 85%: đen sâu, đen không gian và xám than làm nền, bề mặt và phân tầng.
- 15%: ánh xanh lá và vàng ánh kim làm màu nhấn có kiểm soát.
- Không dùng màu nhấn tràn lan hoặc chỉ để trang trí.
- Màu sắc phải có ý nghĩa thống nhất giữa các trang và phản ánh đúng vai trò của thành phần hoặc trạng thái.
- Màu không được là tín hiệu duy nhất: trạng thái quan trọng phải đi kèm chữ, biểu tượng hoặc hình thức nhận biết bổ sung.
- Ưu tiên tương phản, khả năng đọc, phân cấp nội dung và nhận diện thao tác hơn hiệu ứng thị giác.

#### Ngôn ngữ hiển thị — tiếng Việt bắt buộc
Toàn bộ nội dung người dùng nhìn thấy phải thuần tiếng Việt, bao gồm:
- Tên trang, chức năng, tiêu đề, nút, nhãn và mô tả.
- Hướng dẫn, thông báo, trạng thái, lỗi và hộp xác nhận.
- Nội dung rỗng, tiến trình, kết quả và phản hồi sau thao tác.

Quy tắc diễn đạt:
- Ngắn gọn, dễ hiểu, đúng ngữ cảnh và thống nhất thuật ngữ giữa các trang.
- Ưu tiên cách gọi quen thuộc, mô tả trực tiếp hành động hoặc kết quả.
- Hướng dẫn đặt ngay cạnh hoặc tại vị trí cần thao tác.
- Không để chuỗi kỹ thuật, mã lỗi nội bộ hoặc tên API xuất hiện trực tiếp nếu có thể chuyển thành thông báo tiếng Việt rõ nghĩa.

Tiếng Anh được phép sử dụng trong source và backend: API, class, biến, schema, enum, tên package và các định danh kỹ thuật. Ngoại lệ này không áp dụng cho nội dung giao diện hiển thị với người dùng.

#### Hợp đồng áp dụng
- Quy chuẩn này áp dụng xuyên suốt cả 18 trang, điều hướng, dialog, sheet, thông báo và mọi trạng thái giao diện.
- Thành phần dùng chung phải tuân thủ cùng hệ màu, ngôn ngữ, phân cấp và cách biểu diễn trạng thái.
- Khi thiết kế hoặc tái cấu trúc một trang, phải kiểm tra đồng thời tính tinh gọn, khả năng hiểu, khả năng thao tác và tính nhất quán với Cosmic Black.
- Không hy sinh độ rõ ràng, khả năng tiếp cận hoặc tính chính xác để đổi lấy hiệu ứng thẩm mỹ.

<!-- BOSZ-UIUX-18PAGES:END -->


## 14. Quyết định sửa Per-zone Media scanner — 2026-12-23

Bosz đã duyệt điều chỉnh scanner TERMUX/DEEP sau khi Media chỉ hiện được LOCAL và hai vùng còn lại quét rồi báo lỗi.

Quyết định triển khai:
- Scanner Media chuyên biệt theo `MediaCategory`; chỉ giữ tệp phù hợp danh mục trong snapshot Media.
- Duyệt cây theo từng thư mục, phát kết quả từng đợt để UI có thể hiển thị trước khi toàn bộ cây hoàn tất.
- Lỗi một nhánh, timeout tổng hoặc giới hạn duyệt không được xóa kết quả đã tìm được.
- Cache hoàn chỉnh gắn với SAF tree URI + category; DEEP gắn với hai root + category. Refresh chủ động vô hiệu cache.
- Lời gọi SAF/Binder chạy qua pool hữu hạn, timeout từng lượt và giới hạn worker bị kẹt. Timeout phía gọi không được xem là bảo đảm hủy được một giao dịch Binder/provider đang chạy.
- Bảo toàn SAF document ID, parent occurrence, tree URI, DEEP path và URI map của Viewer nội bộ.
- Không thay `TermuxSafOps`, `DeepBridge` protocol, transfer semantics, Manifest, Gradle, signing, toolchain hoặc `artifacts/build.sh`.
- Nghiệm thu phải dựa trên Release build/install và kiểm tra thực tế ảnh ở TERMUX/DEEP; source mutation hoặc app launch không tự chứng minh mọi nhánh dữ liệu đã hoàn tất.

## 15. Transfer Center — Stage A: Task Registry + History

Transfer Center Stage A bổ sung định danh và lịch sử tác vụ trên nền `FileTransferEngine` hiện hữu.

- Mỗi lần gọi engine có một task ID riêng.
- Vòng đời tác vụ gồm `RUNNING`, `CANCELLING`, `SUCCESS`, `PARTIAL`, `FAILED` và `CANCELLED`.
- Registry lưu tối đa 50 bản ghi gần nhất bằng SharedPreferences + JSON, không cần DataStore, Room hoặc dependency mới.
- Bản ghi chỉ giữ nhãn thao tác/đích, thời gian và số liệu tổng hợp; không lưu đường dẫn nguồn, tên tệp, document ID, tree URI hoặc SAF URI.
- Tiến độ đang chạy tiếp tục lấy trực tiếp từ `TransferProgress`; không ghi đĩa theo từng nhịp progress.
- Tác vụ còn RUNNING/CANCELLING khi ứng dụng khởi động lại được đánh dấu gián đoạn. Không tự phát lại thao tác.
- Stage A giữ nguyên mô hình một tác vụ đang chạy của UI và toàn bộ semantics COPY/MOVE/DELETE của LOCAL, TERMUX, DEEP.
- Stage A chưa có scheduler/queue thực, chưa có retry. Retry chỉ được thiết kế khi engine cung cấp kết quả từng mục và đủ dữ liệu để xác minh nguồn/đích an toàn.

### Persistence failure behavior

- `TransferHistoryStore.persist()` trả về Boolean; exception hoặc `SharedPreferences.commit() == false` đều là lỗi persistence.
- `load()`, `start()`, `markCancelling()` và `complete()` trả về `TransferHistoryResult`, gồm records và thông tin lỗi nếu có.
- Với thao tác start/cancel/complete, UI chỉ thay danh sách lịch sử khi persistence thành công. Khi thất bại, UI giữ danh sách đã được chấp nhận trước đó và hiển thị cảnh báo.
- Khi khởi động, nếu việc ghi trạng thái phục hồi thất bại, UI vẫn có thể hiển thị dữ liệu đọc được kèm cảnh báo; trạng thái phục hồi đó chưa được xác nhận lưu bền vững.
- Cơ chế này không thay đổi semantics COPY/MOVE/DELETE, engine chuyển dữ liệu hoặc mô hình một tác vụ đang chạy.

