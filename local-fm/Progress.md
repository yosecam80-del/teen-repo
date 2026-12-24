# Local FM — Architecture Evolution

Tài liệu này lưu lịch sử hình thành và thay đổi của mô hình kiến trúc Local FM. Nội dung tập trung vào quyết định thiết kế, ngữ nghĩa dữ liệu, ranh giới thành phần và quan hệ giữa mô hình kiến trúc với source.

## 1. Hình thành mô hình lưu trữ hợp nhất

Kiến trúc dữ liệu của Local FM được tổ chức thành ba vùng:

- `LOCAL`: lưu trữ dùng chung của Android.
- `TERMUX`: dữ liệu Termux tiếp cận qua Storage Access Framework.
- `DEEP`: Android/data và Android/obb tiếp cận qua cầu nối tiến trình.

Ba vùng có cơ chế truy cập khác nhau nhưng cùng tham gia vào trải nghiệm duyệt, tìm kiếm và quản lý dữ liệu của ứng dụng.

Mô hình hợp nhất không đồng nghĩa ba vùng có chung một kiểu đường dẫn hoặc chung một cơ chế quyền. Mỗi vùng giữ adapter và ngữ nghĩa truy cập riêng; lớp miền hợp nhất biểu diễn kết quả ở mức chức năng.

## 2. Tách cơ chế truy cập theo vùng

LOCAL sử dụng API hệ thống tệp Android và mô hình `File`.

TERMUX sử dụng SAF. Việc cấp quyền được biểu diễn bằng tree URI và các thao tác tài liệu đi qua DocumentsProvider.

DEEP sử dụng tiến trình phụ trợ `DeepBridgeDaemon`, khởi chạy bằng `app_process64` và giao tiếp Binder với ứng dụng. Cấu trúc này hình thành một ranh giới tiến trình riêng cho những thao tác lưu trữ không nằm trong luồng truy cập thông thường của ứng dụng.

Sự phân tách này tạo ra ba adapter truy cập riêng, trong khi các chức năng cấp cao như duyệt, tìm kiếm, phân tích và chuyển dữ liệu làm việc trên mô hình kết quả chung.

## 3. Hình thành lớp miền quản lý tệp

`FileItem` là mô hình biểu diễn mục dữ liệu trong các luồng giao diện và xử lý tệp. Mô hình mang thông tin hiển thị, metadata và tham chiếu truy cập phù hợp với vùng dữ liệu.

`FileOps`, `TermuxSafOps` và `DeepBridge` đại diện cho các cơ chế truy cập khác nhau.

`FileTransferEngine` được tổ chức thành lớp điều phối các luồng sao chép, di chuyển và thao tác hàng loạt. Việc chuyển dữ liệu liên vùng là một bài toán phối hợp giữa adapter nguồn, adapter đích và trạng thái thao tác.

`FolderMetaCache` và các cache liên quan hình thành lớp tăng tốc cho metadata và danh sách thư mục. Ngữ nghĩa của khóa cache phụ thuộc loại dữ liệu mà cache lưu giữ.

## 4. Hợp nhất tìm kiếm và phân tích

Kiến trúc tìm kiếm mở rộng từ dữ liệu tên và metadata sang nội dung được trích xuất.

`SearchEngine` hợp nhất kết quả từ các vùng dữ liệu và các nguồn chỉ mục. Các miền nội dung gồm văn bản, OCR, ASR và vector ngữ nghĩa.

`StorageAnalyzerEngine` và `UnifiedIndexSync` tạo lớp dữ liệu hợp nhất cho thống kê, phân tích và các chức năng khám phá.

Snapshot dữ liệu hỗ trợ tái sử dụng kết quả quét và phối hợp các thành phần tìm kiếm. Cache RAM và dữ liệu chỉ mục lưu trữ có vai trò khác nhau: RAM hỗ trợ truy cập nhanh trong phiên, còn dữ liệu lưu trữ duy trì kết quả giữa các phiên.

## 5. AI trở thành lớp mở rộng độc lập

Kiến trúc AI được tách thành các miền quản lý mô hình, xử lý nội dung và lưu kết quả.

`AiModelHub` tổ chức định danh và cấu hình mô hình. OCR, ASR và vector ngữ nghĩa có các thành phần dữ liệu chuyên biệt. `AiIndexService` điều phối tác vụ học và lập chỉ mục nền.

Quyết định kiến trúc quan trọng là AI bổ sung năng lực hiểu nội dung nhưng không sở hữu danh tính tài liệu hoặc quyền truy cập nguồn. Dữ liệu AI luôn cần ánh xạ về nguồn dữ liệu gốc.

Sự tách lớp này cho phép chức năng quản lý tệp cơ bản tồn tại độc lập với vòng đời mô hình và dịch vụ AI.

## 6. Tiến hóa hợp đồng định danh SAF

### 6.1. Vấn đề mô hình ban đầu

Mô hình SAF ban đầu sử dụng `documentId` trong nhiều luồng như một khóa nhận diện mục dữ liệu.

Cách biểu diễn này không mô tả đầy đủ ba yếu tố độc lập:

- Provider cấp document ID.
- Tree URI xác định phạm vi capability được cấp.
- Parent document ID xác định vị trí xuất hiện trong cây tài liệu.

Một document ID đơn lẻ không thể đại diện đầy đủ cho quyền truy cập hoặc vị trí xuất hiện.

### 6.2. Mô hình định danh được thiết kế

Hợp đồng SAF phân tách:

- Document identity: `(providerAuthority, documentId)`.
- Access scope: `treeUri`.
- Occurrence: `(treeUri, parentDocumentId, documentId)` kết hợp authority của provider.

Document ID được xem là opaque. Quan hệ cha-con thuộc đồ thị do provider quản lý, không phải cấu trúc có thể suy ra từ chuỗi ID.

Một tài liệu có thể có nhiều occurrence và một document identity có thể được tiếp cận qua nhiều access scope.

### 6.3. Hệ quả lên các miền kiến trúc

Sự phân tách identity, scope và occurrence ảnh hưởng đến:

- Khóa cache và dữ liệu in-flight.
- Snapshot và traversal.
- Clipboard và transfer.
- Search hit và ánh xạ nội dung.
- Whitelist và dữ liệu loại trừ.
- Mở tài liệu và các luồng UI cần tham chiếu parent.

Cache nội dung có thể dựa trên document identity; cache vị trí và quyền truy cập cần scope hoặc occurrence. Kết quả tìm kiếm có thể dùng chung bản ghi nội dung nhưng phải giữ được các occurrence có thể truy cập.

### 6.4. Sự truyền parent context trong source

Source đã đưa `parentDocumentId` vào `FileItem` và các mô hình SAF liên quan. Context này được truyền qua các luồng duyệt, tìm kiếm, mở tài liệu, Web và Whitelist.

`DocSource.Saf` giữ parent context để luồng tài liệu có thể gắn thao tác với thư mục cha tương ứng.

`WhitelistStore` lưu parent context trong dữ liệu SAF. Các luồng Search, Media và Document nhận parent ID từ nguồn thay vì tự suy ra từ chuỗi document ID.

### 6.5. Khoảng cách giữa hợp đồng và hiện thực

Tại snapshot source `main` được đối chiếu ở commit `675dc9348226149e1c2bd0d515405f11f7d1a155`, một số thành phần đã mang parent context, trong khi một số luồng vẫn biểu diễn dữ liệu SAF bằng `docId` đơn lẻ.

Các vị trí kiến trúc có liên quan gồm:

- `FolderMetaCache` và các call-site metadata SAF.
- `UnifiedIndexSync.rebuildFromSafEntries`.
- Traversal và visited-set trong snapshot SAF.
- Ngữ nghĩa CUT, remove occurrence và delete document.
- Kiểm tra ancestry giữa các thư mục SAF.
- Kết quả transfer và việc ánh xạ clipboard về occurrence.
- Khóa nội dung và ánh xạ search hit tới occurrence.

Đây là khoảng cách giữa hợp đồng định danh đã thiết kế và mức độ áp dụng trong source tại snapshot nói trên. Sự tồn tại của các khoảng cách này không chứng minh đã xảy ra lỗi dữ liệu hoặc hành vi runtime cụ thể.

## 7. Tiến hóa ngữ nghĩa thao tác SAF

Các thao tác SAF có hai đối tượng miền khác nhau:

- Document: tài liệu do provider quản lý.
- Occurrence: quan hệ xuất hiện của tài liệu dưới một parent trong một access scope.

`deleteDocument` biểu diễn yêu cầu xóa tài liệu theo API provider. `remove occurrence` biểu diễn việc gỡ một quan hệ xuất hiện cụ thể.

Sự khác biệt này có ý nghĩa khi một tài liệu có nhiều parent hoặc nhiều scope. Mô hình thao tác cần giữ source parent và destination parent để biểu diễn đúng vị trí nguồn, vị trí đích và ngữ nghĩa của thao tác.

## 8. Tiến hóa mô hình cache và snapshot

Cache ban đầu được tổ chức theo từng loại dữ liệu và từng adapter truy cập.

Khi mô hình SAF được mở rộng thành identity, scope và occurrence, khóa cache cũng cần phản ánh đúng lớp dữ liệu mà cache đại diện.

Snapshot SAF là tập hợp kết quả quét từ một scope. Traversal có thể gặp nhiều occurrence của cùng document identity; vì vậy visited-set của traversal và khóa bản ghi nội dung không có cùng ngữ nghĩa.

Cache metadata nội tại, cache vị trí thư mục và cache quyền truy cập là các miền khác nhau. Việc phân tách chúng giúp tránh việc một kết quả cache ở scope này được diễn giải như dữ liệu của scope khác.

## 9. Quan hệ giữa các quyết định kiến trúc

Các quyết định kiến trúc tạo thành chuỗi phụ thuộc:

1. Ba vùng dữ liệu tạo ra ba cơ chế truy cập riêng.
2. Các adapter vùng dữ liệu cung cấp dữ liệu cho mô hình miền dùng chung.
3. Transfer điều phối dữ liệu giữa các adapter.
4. Unified index hợp nhất metadata và nội dung để phục vụ tìm kiếm, phân tích.
5. AI bổ sung biểu diễn nội dung nhưng vẫn tham chiếu nguồn dữ liệu gốc.
6. SAF identity/scope/occurrence bảo toàn sự khác biệt giữa nội dung tài liệu, quyền truy cập và vị trí xuất hiện.
7. Cache, snapshot, clipboard, search và whitelist sử dụng các lớp định danh tương ứng với ngữ nghĩa dữ liệu của chúng.

## 10. Neo source cho mô hình kiến trúc

Các thành phần source thể hiện các miền kiến trúc chính:

| Miền | Thành phần |
|---|---|
| Khởi tạo và giao diện | `MainActivity.kt`, các tệp `*Ui.kt` |
| LOCAL | `FileOps.kt` |
| TERMUX / SAF | `TermuxSafOps.kt`, `FileOps.kt` |
| DEEP | `DeepBridge.kt`, `DeepBridgeUi.kt`, `scripts/start-deep-bridge.sh` |
| Transfer và cache metadata | `FileTransferEngine.kt` |
| Search | `SearchEngine.kt`, `SearchUi.kt` |
| Snapshot và phân tích | `StorageAnalyzerEngine.kt` |
| Chỉ mục văn bản | `SearchIndexStore.kt` |
| OCR / ASR / Vector | `MediaOcrStore.kt`, `AudioAsrStore.kt`, `SemanticAiStore.kt` |
| AI orchestration | `AiModelHub.kt`, `AiIndexService.kt` |
| Whitelist | `WhitelistStore.kt`, `WhitelistUi.kt` |
| Tài liệu và Web | `DocumentStudioUi.kt`, `DocumentEditorActivity.kt`, `WebRunnerUi.kt` |

Neo source được ghi theo snapshot `main @ 675dc9348226149e1c2bd0d515405f11f7d1a155`. Bản đồ này mô tả ranh giới module và miền chức năng; quan hệ gọi chi tiết được quyết định bởi implementation tại từng phiên bản source.

## 11. Phạm vi của tài liệu kiến trúc

Hai sổ kiến trúc tập trung vào:

- Mô hình miền và ngữ nghĩa dữ liệu.
- Cấu trúc lớp, module và ranh giới trách nhiệm.
- Luồng dữ liệu và quan hệ phụ thuộc.
- Ranh giới quyền truy cập và bảo mật.
- Quyết định kiến trúc cùng lý do.
- Sự tiến hóa của mô hình và khoảng cách giữa thiết kế với source.

Nhật ký build, lệnh Termux, quy trình kiểm thử, kết quả runtime, checklist, quy tắc thao tác và nội dung hướng dẫn AI không thuộc mô hình kiến trúc của tài liệu này.


## 12. Checkpoint triển khai — 2026-12-23

### 12.1. Release runtime

- Source baseline trước build: `main @ 234ac5d51eb4b7a31c534ea7b26ef5a1920ff9a8`.
- Build Release qua `artifacts/build.sh release --install`: PASS.
- APK hậu kiểm: PASS; chữ ký, ZIP alignment và permission check đều qua.
- Cài đặt và mở ứng dụng qua ADB: PASS.
- Runtime PID được báo cáo: `16454`.
- Version: `0.8.7-icon-media-studio`.
- Release APK SHA-256: `d45d242c82747115f803db4551183816aa397b629fe1f30df15b92f429a1c9d7`.
- Source Git sau build: clean; không có source mutation.

### 12.2. SAF transfer runtime

- Bosz báo cáo luồng CUT từ TERMUX sang Download đã PASS.
- Đây là kết quả do người vận hành xác nhận; chưa có log chi tiết hoặc hash artifact đi kèm trong checkpoint này.
- Không suy rộng kết quả này thành PASS cho mọi provider, mọi occurrence hoặc mọi kiểu transfer.


### 12.3. Permission dashboard — hoàn tất kiểm thử

- Source `MainActivity.refreshState()` đã cập nhật trạng thái RUN_COMMAND khi ứng dụng resume.
- Khi RUN_COMMAND không còn được cấp, `termuxProbeStatus` được reset về `UNKNOWN`, không giữ kết quả probe PASS cũ.
- Probe `allow-external-apps` chạy lệnh `printf LOCALFM_RUN_COMMAND_OK` qua Termux; kết quả PASS chỉ được ghi nhận khi Termux trả exit code 0.
- Bosz xác nhận kiểm thử dashboard đạt đủ bốn trạng thái: All Files Access, SAF tree, RUN_COMMAND và `allow-external-apps`.
- Kết quả kiểm thử quyền là xác nhận của người vận hành; không suy rộng thành kiểm thử mọi phiên bản Termux hoặc mọi thiết bị.

### 12.4. Release và source checkpoint — 2026-12-23

- Source baseline trước patch: `9cc6de324b104af15f501fc6025d0693924925e8`.
- File source thay đổi: `app/src/main/java/dev/bosz/localfm/MainActivity.kt`.
- Patch giới hạn trong `refreshState()`: đồng bộ quyền RUN_COMMAND và reset probe về `UNKNOWN` khi quyền bị thu hồi.
- Release build qua `artifacts/build.sh release --install`: PASS.
- Gradle build: PASS.
- APK signature và ZIP alignment: PASS.
- Permission hậu kiểm: PASS; không có `ACCESS_NETWORK_STATE`.
- Release APK SHA-256: `7d36abd11801f6c7b3142cc9b1c8a460fdd363add86298296f31a21123e315bc`.
- Cài đặt và mở ứng dụng: PASS.
- Runtime PID được báo cáo: `22750`.
- Version: `0.8.7-icon-media-studio`.
- Source sau patch đã được người vận hành đẩy lên Cloud.
- Cloud commit được báo cáo: `11614d8d998035e404d6793d5b174c249ce1fe90`.
- Cloud `MainActivity.kt` đã đối chiếu trùng nội dung source patch.
- Cập nhật này chỉ ghi nhận bằng chứng build, runtime và kiểm thử quyền; không thay đổi quyết định kiến trúc.

<!-- BOSZ-PRODUCT-OUTCOME:START -->
## 13. Chốt yêu cầu đầu ra sản phẩm — 2026-12-23

Bosz đã chốt hợp đồng đầu ra sản phẩm gồm các điểm:

- Một ứng dụng thống nhất quản lý ba vùng LOCAL, TERMUX và DEEP; mỗi vùng giữ cơ chế quản lý riêng.
- Mỗi vùng có không gian Media và luồng quản lý Media riêng.
- Chuyển dữ liệu giữa các vùng phải nhanh, mượt và chính xác.
- Mỗi tính năng/chức năng phải đồng thời đạt đủ năm tiêu chí: nhanh, chính xác, mượt, thông minh và chất lượng cao.
- Không dùng kết quả tốt của tính năng này để bù cho tiêu chí chưa đạt ở tính năng khác.

Đây là yêu cầu sản phẩm đã được người vận hành chốt, không phải bằng chứng rằng toàn bộ source hoặc runtime đã đáp ứng.

**Trạng thái nghiệm thu:** UNKNOWN. Chưa có ma trận kiểm thử đầy đủ chứng minh từng tính năng đạt đồng thời cả năm tiêu chí. Các checkpoint build, permission và transfer đã ghi ở trên chỉ có phạm vi bằng chứng riêng của chúng; không được suy rộng thành nghiệm thu toàn sản phẩm.

Bước tiếp theo là lập bản đồ tính năng theo vùng, cơ chế quản lý, Media và luồng chuyển dữ liệu; sau đó xác định bằng chứng nghiệm thu cho từng tiêu chí.
<!-- BOSZ-PRODUCT-OUTCOME:END -->

<!-- BOSZ-UIUX-18PAGES-PROGRESS:START -->
## 14. Checkpoint kiến trúc UI/UX 18 trang — 2026-12-23

### 14.1. Quyết định đã duyệt

Bosz đã duyệt kiến trúc UI/UX mục tiêu gồm 18 trang, chia thành bốn nhóm:
- Data Management: 4 trang.
- Per-zone Media: 3 trang.
- Search & Coordination: 3 trang.
- Advanced Tools: 8 trang.

Điều hướng toàn cục gồm 5 tab Home, Explorer, Media, Transfer, Tools; Search luôn hiện diện ở header; Explorer và Media có bộ chọn vùng LOCAL / TERMUX / DEEP.

Định nghĩa đầy đủ từng trang, trách nhiệm, ranh giới kỹ thuật và nguyên tắc chuyển đổi được neo tại mục 13 của `Anchor.md`.

### 14.2. Hiện trạng source đã đối chiếu

Snapshot Cloud `main` được đọc trong phiên 2026-12-23:
- `MainActivity.kt`: `5aa03655363927821ed466dab9f8e1908a71e82e`.
- `FileBrowserUi.kt`: `7517391537823d40a0759e14afdc2f9f14526d26`.
- `MediaGridUi.kt`: `5fe02c44b22acd2e2adb588e2dd0db1026ca53fe`.
- `MediaViewerUi.kt`: `86da0a8e119af09edcf784abfdda3e40005862ec`.
- `MediaStudioUi.kt`: đã đọc source; SHA không được ghi nhận trong checkpoint này.
- `SearchUi.kt`: `2f983992f3632afafa2b67d2d164212aaeadd161`.
- `StorageAnalyzerUi.kt`: `73ca91d6e3995f194a89378dd14ced94f6e31f7d`.
- `WhitelistUi.kt`: `47f72ae3ca10ceea138ec73f3ff6ce42358b7c47`.
- `DeepBridgeUi.kt`: `c3222ca45be7216cdfb340e02f553c6f1b0fd1eb`.
- `ArchiveUi.kt`, `DocumentStudioUi.kt`, `WebRunnerUi.kt`, `FileTransferEngine.kt`, `QrDropServer.kt`, `TermuxSafOps.kt`, `DeepBridge.kt`: đã đọc các phần liên quan; không ghi nhận SHA trong checkpoint này.
- Build script `artifacts/build.sh`: `381070c7f407b321140d9e5dc6adb5f6e534c132`.
- `app/build.gradle.kts`: `169538065d0704521de235d3d4e95bf206b9c2b0`.

Các phát hiện chính:
1. `LocalFmApp()` trong `FileBrowserUi.kt` là bộ điều phối tập trung cho navigation, pane, clipboard, selection, transfer, session, callback và overlay.
2. ViewMode hiện tại chưa biểu diễn 18 trang đích.
3. Media có zone-aware loading nhưng ba trải nghiệm Media độc lập chưa được chứng minh.
4. QR Drop và lifecycle server đang nằm trong `WhitelistScreen()`.
5. Transfer Center chưa tồn tại như một trang queue/history/retry độc lập; transfer hiện được điều phối ở `LocalFmApp()` và hiển thị bằng overlay.
6. Archive, Media Studio, Document Studio và Web Runner hiện có luồng dialog/overlay cần được chuyển đổi có kiểm soát.
7. `MainActivity.kt` chủ yếu xử lý lifecycle, permission và khởi tạo UI; không có lý do mặc định để viết lại.

### 14.3. Build contract phải giữ

- Giữ nguyên `artifacts/build.sh`, Gradle configuration, signing và toolchain hiện có.
- Không tự cài hoặc mở rộng toolchain.
- Gradle Release phải dùng AAPT2 override tường minh `-Pandroid.aapt2FromMavenOverride`.
- Nghiệm thu cài đặt dùng Release, không thay bằng Debug.
- Build script đã có kiểm tra toolchain, APK/AAB hậu kiểm và tùy chọn install/runtime; không thay đổi logic build chỉ để phục vụ tái cấu trúc UI.

### 14.4. Lộ trình đã duyệt

1. Navigation foundation.
2. Data pages.
3. Media pages.
4. Search & Coordination.
5. Advanced Tools.
6. UI/UX polish.
7. Release build và nghiệm thu.

Ưu tiên refactor UI/navigation, bảo toàn engine và ngữ nghĩa dữ liệu. Mỗi giai đoạn phải giới hạn phạm vi, giữ tương thích các callback/lifecycle đang có và có bằng chứng nghiệm thu riêng.

### 14.5. Trạng thái và điểm dừng

- Kiến trúc UI/UX 18 trang: APPROVED.
- Navigation foundation: SOURCE MUTATION PASS theo output Termux ngày 2026-12-23.
- Phạm vi source đã sửa: chỉ `app/src/main/java/dev/bosz/localfm/FileBrowserUi.kt`.
- Local source SHA-256 sau mutation: `e8358d6f0658e81cbed8524ad067b7b5aff82f858b3b57594b34c710d41d0e5d`.
- Local Git diff được báo cáo: 282 dòng thêm, 6 dòng xóa; `git diff --check` không báo lỗi.
- Cloud sync source: `main @ 84cc562f484a6ea5649aec2f39dfe23b8ddffec8`.
- Cloud `FileBrowserUi.kt` blob SHA: `7517391537823d40a0759e14afdc2f9f14526d26`.
- Source implementation giai đoạn 1 có điều hướng 5 tab, bộ chọn vùng Explorer/Media, Tools sub-navigation và Transfer Center hiển thị trạng thái transfer hiện hành.
- Transfer Center chưa có queue/history/retry độc lập; không giả lập năng lực engine chưa cung cấp.

**Release build sau Navigation foundation — 2026-12-23**
- Local baseline: `main @ b7e9cb962f884ff66dc9a341f33d05f2c80db677`.
- Build command: `bash artifacts/build.sh release`.
- Gradle `:app:compileReleaseKotlin`: PASS.
- Gradle `:app:assembleRelease`: PASS; `BUILD SUCCESSFUL`.
- Build script `LOCALFM_BUILD=PASS mode=release`.
- APK hậu kiểm: PASS theo build script; signature, ZIP alignment và permission check đều qua.
- `ACCESS_NETWORK_STATE`: không xuất hiện.
- AAPT2 resource lookup errors: 0.
- Gradle warning lines: 3; warning Kotlin được xác định tại `FileBrowserUi.kt:385`: unnecessary safe call trên receiver `Uri` non-null. Warning không làm build thất bại; chưa sửa vì ngoài phạm vi.
- Release APK SHA-256: `d576ecc1a480f2e391b9d9b1a1b83759a22a861aaa55c0909581cf8bfc4a4e99`.
- APK path: `app/build/outputs/apk/release/app-release.apk`.
- Git working tree sau build: clean; `git diff HEAD --stat` không có thay đổi.
- APK cũ được giữ tại backup session do người vận hành báo cáo; không ghi đè hoặc xóa backup.

**Trạng thái nghiệm thu**
- Source mutation: PASS.
- Kotlin/Compose Release compilation: PASS.
- Release APK packaging và hậu kiểm: PASS.
- Runtime UI/navigation trên thiết bị sau thay đổi: UNKNOWN; build vừa rồi không dùng `--install`.
- Navigation foundation acceptance: CHƯA PASS cho đến khi kiểm tra cài đặt, mở ứng dụng và các luồng điều hướng thực tế.

**Bước tiếp theo:** dùng Release build contract hiện có với tùy chọn `--install` để kiểm tra cài đặt, mở ứng dụng, PID và crash log. Giữ nguyên build script, Gradle, signing và toolchain. Chỉ chuyển sang giai đoạn 2 sau khi có kết quả runtime và xử lý các lỗi phát sinh.
<!-- BOSZ-UIUX-18PAGES-PROGRESS:END -->


## 15. Nghiệm thu Navigation foundation và khảo sát Data pages — 2026-12-23

### 15.1. Nghiệm thu giai đoạn 1

- Cloud baseline: `main @ 86a56a86e9dc52f61de351bd25075ec61e9dceda`.
- Anchor blob SHA trước checkpoint: `9ebe4b048f9e1c1ce0266575d34c114cba12145d`.
- Progress blob SHA trước checkpoint: `fd985b2bf20781e432c770059c51086b8d320201`.
- Source Navigation foundation chỉ thay đổi `app/src/main/java/dev/bosz/localfm/FileBrowserUi.kt`.
- Local source SHA-256 được báo cáo: `e8358d6f0658e81cbed8524ad067b7b5aff82f858b3b57594b34c710d41d0e5d`.
- Cloud sync source commit: `84cc562f484a6ea5649aec2f39dfe23b8ddffec8`.
- Release install session: `20261223T112915Z-23376`.
- Build session: `20261223T112916Z-23396`.
- Gradle Release build, APK verification, permission check và cài đặt: PASS.
- Runtime process launch: PASS; PID được báo cáo `12396`.
- Version: `0.8.7-icon-media-studio`.
- Release APK SHA-256: `d576ecc1a480f2e391b9d9b1a1b83759a22a861aaa55c0909581cf8bfc4a4e99`.
- Bosz xác nhận đã mở ứng dụng và giao diện hiển thị đúng thiết kế.
- Navigation foundation: PASS theo bằng chứng source, build, install, process launch và xác nhận trực quan của người vận hành.
- Chưa có log kiểm thử riêng từng thao tác điều hướng; không suy rộng nghiệm thu này thành PASS cho toàn bộ chức năng sản phẩm.
- Source Git sau lần build/install được báo cáo clean.

### 15.2. Khảo sát Cloud cho giai đoạn 2 — Data pages

Cloud source baseline: `main @ 86a56a86e9dc52f61de351bd25075ec61e9dceda`.

Các source đã đối chiếu:

- `FileBrowserUi.kt`: `7517391537823d40a0759e14afdc2f9f14526d26`.
- `MainActivity.kt`: `5aa03655363927821ed466dab9f8e1908a71e82e`.
- `FileOps.kt`: `ee45ab22c1abba3823d9fb8e3cad82b26cc46dab`.
- `TermuxSafOps.kt`: `2e674c0c28d374e5e94849a678fd0725d8e3e325`.
- `DeepBridgeUi.kt`: `c3222ca45be7216cdfb340e02f553c6f1b0fd1eb`.
- `DeepBridge.kt`: `17ef047e969db866ddecb64d12e0c5d202cf5cd8`.
- `StorageAnalyzerUi.kt`: `73ca91d6e3995f194a89378dd14ced94f6e31f7d`.
- `StorageAnalyzerEngine.kt`: `ed92d443883b8e18f9f6ceed62cec0f412339899`.
- `WhitelistUi.kt`: `47f72ae3ca10ceea138ec73f3ff6ce42358b7c47`.

Phát hiện source:

1. `HomeDashboard()` hiện có vòng dung lượng LOCAL, shortcut hai cửa sổ, Whitelist, nhóm danh mục và các điểm vào Termux, AI Hub, DEEP. Component chưa có khu vực Recent files/tasks.
2. `MainActivity.readStorageInfo()` dùng `StatFs(Environment.getExternalStorageDirectory())`, chỉ cung cấp số liệu dung lượng LOCAL.
3. Trạng thái Termux trên Home hiện được suy ra từ `treeUri != null`; đây là trạng thái tree đã được cấu hình, chưa phải bằng chứng provider truy cập thành công.
4. Deep Bridge có `refreshStatus()` và ping Binder, trả trạng thái kết nối, UID, PID và protocol version; model trạng thái hiện không chứa tổng dung lượng.
5. LOCAL Explorer hiện dùng `SinglePaneView` và `FileOps`.
6. TERMUX Explorer hiện dùng `TermuxSafBrowser`, `TermuxSafOps`, tree URI và DocumentsProvider.
7. DEEP Explorer hiện dùng `DeepStorageBrowser`, `DeepBridgeClient` và Binder.
8. `ViewMode` hiện gồm HOME, SINGLE, CATEGORY, DUAL, TERMUX, DEEP, WHITELIST, SEARCH, ANALYZER và AI_HUB.

### 15.3. Phạm vi dự kiến và ràng buộc giai đoạn 2

Bốn trang thuộc Data Management:

1. Home Dashboard.
2. LOCAL Explorer.
3. TERMUX Explorer.
4. DEEP Explorer.

Hướng triển khai dự kiến là tái sử dụng ba cơ chế truy cập và các browser hiện có; tập trung vào cấu trúc UI, trạng thái, điều hướng và trải nghiệm riêng từng vùng.

Ràng buộc:

- Không viết lại `FileOps`, `TermuxSafOps`, `DeepBridge` hoặc engine hiện có nếu chưa có bằng chứng cần thiết.
- Không suy ra dung lượng TERMUX/DEEP khi nguồn dữ liệu không cung cấp.
- Phân biệt tree URI đã cấp với khả năng truy cập provider thực tế.
- Không giả lập Recent files/tasks nếu chưa tìm được nguồn dữ liệu thật.
- Bảo toàn SAF document identity, access scope, occurrence và parent context.
- Bảo toàn callback, clipboard, selection, BackHandler, transfer và lifecycle.
- Ưu tiên `FileBrowserUi.kt`; chỉ thêm file UI khi thực sự cần.

**Trạng thái:** Navigation foundation PASS. Data pages đã khảo sát Cloud source; chưa có source mutation. Kế tiếp là chốt thiết kế triển khai chi tiết giai đoạn 2 trước khi thay đổi source.


## 16. Data pages — mutation checkpoint — 2026-12-23

### 16.1. Baseline và source

- Cloud baseline: `main @ d0bd0ff31614f834e8a448d5cc02f73507517c1d`.
- Anchor blob SHA: `9ebe4b048f9e1c1ce0266575d34c114cba12145d`.
- Progress blob SHA trước mutation: `737e5e345d4226db5a26acd9eb91855bb81fbeee`.
- Build script blob SHA: `381070c7f407b321140d9e5dc6adb5f6e534c132`.
- Local HEAD tại thời điểm mutation: `d0bd0ff31614f834e8a448d5cc02f73507517c1d`.
- Source thay đổi: `app/src/main/java/dev/bosz/localfm/FileBrowserUi.kt`.
- Source SHA-256 sau mutation: `7dbe7694ea9e127ebfa1b1188d776395b7041e5d60543eccc87a5662e8bff048`.
- Build script, Gradle, signing và toolchain không thay đổi.

### 16.2. Nội dung mutation

- Home Dashboard kiểm tra DocumentsProvider bằng truy vấn SAF tại root document ID; phân biệt chưa cấu hình, đang kiểm tra, provider đọc được và lỗi truy cập.
- Home Dashboard hiển thị trạng thái quyền LOCAL, SAF TERMUX và Deep Bridge.
- LOCAL Explorer biểu diễn trạng thái loading, lỗi truy cập và dữ liệu đã đọc.
- TERMUX Explorer biểu diễn trạng thái SAF theo tree URI, loading và lỗi truy cập; không suy diễn document ID thành filesystem path.
- DEEP Explorer giữ nguyên cơ chế DeepBridge/Binder và trạng thái hiện có.
- Không thay đổi `FileOps`, `TermuxSafOps`, `DeepBridge`, transfer engine hoặc semantics clipboard/occurrence.
- Chưa triển khai Recent files/tasks toàn ứng dụng: chưa tìm thấy nguồn lịch sử hoạt động bền vững phù hợp; không tạo dữ liệu giả.

### 16.3. Build và runtime

- Session: `20261223T120030Z-2221`.
- Build command: `bash artifacts/build.sh release --install`.
- Kết quả build/install: **PASS** (exit `0`).
- Release APK SHA-256: `b3673aa4f3bc229a92261c78a26c5412288ae7396a2d7f59ad427908037777e6`.
- Build log: `/data/data/com.termux/files/home/None/tmp/local-fm/20261223T120030Z-2221/release-install.log`.
- APK backup: `/data/data/com.termux/files/home/None/backup/local-fm/20261223T120030Z-2221/app-release.apk` nếu artifact cũ tồn tại.
- APK backup SHA-256: `d576ecc1a480f2e391b9d9b1a1b83759a22a861aaa55c0909581cf8bfc4a4e99`.

**Trạng thái:** mutation source đã thực hiện. Giai đoạn Data pages chưa được nghiệm thu đầy đủ; cần kiểm tra UI thực tế, đặc biệt trạng thái SAF khi provider bị thu hồi quyền hoặc không phản hồi. Recent files/tasks vẫn là phần chưa triển khai.

## 17. Per-zone Media — mutation checkpoint — 2026-12-23

### 17.1. Baseline và phạm vi

- Cloud baseline: `main @ c29100ee9c61b60a33491226b1599adcfe524672`.
- Anchor blob SHA: `9ebe4b048f9e1c1ce0266575d34c114cba12145d`.
- Progress blob SHA trước checkpoint: `8a492bc79172c05491c008bf14df71d3d90a7b32`.
- Bosz đã xác nhận trực quan Data pages đạt; checkpoint này ghi nhận xác nhận vận hành đó, không suy rộng sang mọi thao tác.
- Stage 3 được Bosz duyệt: ba trang Media độc lập theo LOCAL, TERMUX và DEEP.
- Source mutation status: `PASS`.

### 17.2. Source mutation

- `app/src/main/java/dev/bosz/localfm/FileBrowserUi.kt`: route riêng cho ba Media zone; loader dùng snapshot quét trực tiếp, kiểm tra completeness; Viewer nội bộ nhận URI map cho TERMUX/DEEP.
- `app/src/main/java/dev/bosz/localfm/MediaGridUi.kt`: album metadata theo zone; không dùng FolderMetaCache LOCAL cho TERMUX/DEEP; không biến album folder ngoài LOCAL thành lựa chọn LOCAL giả.
- `app/src/main/java/dev/bosz/localfm/StorageAnalyzerEngine.kt`: SAF traversal giữ occurrence theo parent và chống cycle theo ancestry; snapshot không hoàn chỉnh khi có lỗi nhánh, timeout hoặc vượt giới hạn.
- Không sửa `FileOps.kt`, `TermuxSafOps.kt`, `DeepBridge.kt`, `MediaViewerUi.kt`, `artifacts/build.sh`, Gradle, Manifest, signing hoặc toolchain.
- Không commit/push Cloud.

### 17.3. Build và runtime

- Command: `bash artifacts/build.sh release --install`.
- Release build/install: **PASS** (exit `0`).
- Release APK SHA-256: `ea028c928d4ddaa772006503b7b5d05bb9730222c9c65aa3d4230c7e4e2de556`.
- Build log: `/data/data/com.termux/files/home/None/tmp/local-fm/20261223T132110Z-5842/release-install.out`.
- APK cũ backup: `/data/data/com.termux/files/home/None/backup/local-fm/20261223T132110Z-5842/app-release.apk`.
- APK backup SHA-256: `b3673aa4f3bc229a92261c78a26c5412288ae7396a2d7f59ad427908037777e6`.
- Build script hiện hữu giữ nguyên AAPT2 override tường minh, APK verification, permission check và ADB runtime smoke.

### 17.4. Điểm dừng

- Source mutation được ghi nhận theo kết quả command.
- Build/install được ghi nhận theo exit code thực tế.
- Visual acceptance của ba trang Media: CHỜ Bosz kiểm tra giao diện và luồng mở media trên thiết bị.
- Chưa tuyên bố Stage 3 PASS chỉ dựa trên compile hoặc app launch.

## 18. Per-zone Media scanner correction — 20261223T141215Z-22113

- Cloud baseline: `main @ 613b5f49e00b266f4afb7d825b7ca301d0d1e283`.
- Anchor baseline blob: `9ebe4b048f9e1c1ce0266575d34c114cba12145d`.
- Progress baseline blob: `eb21d85c3b0a46cb520d8af01ef18a0e637b17d6`.
- Phạm vi source: `StorageAnalyzerEngine.kt`, `FileBrowserUi.kt`, `MediaGridUi.kt`.
- Quyết định kiến trúc đã neo tại mục 14 của Anchor.
- Source mutation: PASS theo kết quả patcher.
- Release build/install: **FAIL**, exit `1`.
- Release APK SHA-256: `ea028c928d4ddaa772006503b7b5d05bb9730222c9c65aa3d4230c7e4e2de556`.
- Build log: `/data/data/com.termux/files/home/None/tmp/local-fm/20261223T141215Z-22113/release-install.log`.
- APK backup trước build: `xem output Setup`.
- `artifacts/build.sh` được giữ nguyên; Cloud blob baseline: `381070c7f407b321140d9e5dc6adb5f6e534c132`.
- Visual/runtime acceptance của ảnh TERMUX và DEEP: UNKNOWN, chờ kiểm tra trực tiếp trên thiết bị.


## 19. Sửa lỗi suy luận generic MediaScanResult — 20261223T141911Z-24647

- Cloud source baseline trước sửa: `StorageAnalyzerEngine.kt` blob `aae8719e4786e512b26ad9f8b723c32a87f6cdfe`.
- Nguyên nhân build FAIL trước đó: Kotlin không suy luận được generic `T` tại hai nhánh trả kết quả lỗi sớm của SAF và DEEP.
- Sửa đúng hai khai báo: `MediaScanResult<SafCachedEntry>` và `MediaScanResult<DeepCachedEntry>`.
- Phạm vi: chỉ `StorageAnalyzerEngine.kt`; không đổi thuật toán scan, UI, adapter, Gradle hoặc `artifacts/build.sh`.
- Release build/install: **PASS**, exit `0`.
- Release APK SHA-256 sau lần chạy này: `be970d7515aafe63a7a5b8266efb0e32cf3bc13fdc666244bf8bdb09ab64ac8a`.
- Build log: `/data/data/com.termux/files/home/None/tmp/local-fm/20261223T141911Z-24647/release-install.log`.
- Backup APK trước build: `/data/data/com.termux/files/home/None/backup/local-fm/20261223T141911Z-24647/app-release.before-fix.apk` nếu APK cũ tồn tại.
- Visual acceptance TERMUX/DEEP: UNKNOWN; chưa suy rộng từ build/install.


## 20. Per-zone Media — visual acceptance TERMUX và DEEP — 2026-12-23

- Bosz xác nhận trực quan: UI Media xem được ảnh từ vùng TERMUX và DEEP.
- Visual acceptance đối với khả năng hiển thị ảnh từ hai vùng: **PASS theo xác nhận của người vận hành**.
- Release build/install liên quan: **PASS**, session `20261223T141911Z-24647`.
- Release APK SHA-256: `be970d7515aafe63a7a5b8266efb0e32cf3bc13fdc666244bf8bdb09ab64ac8a`.
- Phạm vi xác nhận trực quan: ảnh từ TERMUX và DEEP hiển thị được trong UI Media.
- Không suy rộng kết quả này thành PASS cho mọi trường hợp scan, tính đầy đủ snapshot, mọi định dạng media hoặc toàn bộ tiêu chí chất lượng sản phẩm.
- Source correction generic `MediaScanResult` đã được ghi tại mục 19; checkpoint này chỉ bổ sung bằng chứng nghiệm thu trực quan, không thay đổi source.

**Trạng thái hiện tại:** Per-zone Media đã có bằng chứng build/install PASS và xác nhận trực quan hiển thị ảnh TERMUX/DEEP PASS trong phạm vi nêu trên. Các trường hợp scan chưa được kiểm thử riêng vẫn giữ trạng thái UNKNOWN.


## Unified Search Stage 4A — execution checkpoint — 20261223T171328Z-7037

- Patcher execution: **FAIL:1**.
- Release build/install: **SKIPPED**.
- Patcher baseline: `20261223T170638Z-3967`.
- Scope: SearchEngine SAF occurrence identity, parent ancestry, content-index fan-out and all surveyed SearchTarget SAF call-sites.
- Source/runtime acceptance: chỉ xác nhận theo kết quả patcher và build/install của session này; không suy rộng ngoài bằng chứng.


## Unified Search Stage 4A — correction attempt — 20261223T171741Z-8485

- Patcher baseline: `20261223T171328Z-7037/mutate.py`; executed in memory, không lưu script sửa mới.
- TERMUX candidate-count replacement: chỉ thay occurrence đầu trong nhánh TERMUX; occurrence DEEP giữ nguyên.
- FileBrowser duplicate replacement: bỏ qua nếu call-site tương ứng đã được patch trước đó.
- Patcher execution: **FAIL:1**.
- Release build/install: **SKIPPED**.
- Source/runtime acceptance: chỉ xác nhận theo output patcher và build/install của session; chưa suy rộng sang kiểm thử hành vi.

## Unified Search Stage 4A — direct source mutation — 20261223T172602Z-13106

- Mutation method: Python heredoc trực tiếp; không gọi hoặc tạo patcher script.
- Source mutation: **FAIL:1**.
- Release build/install: **SKIPPED**.
- Scope dự kiến: SearchEngine SAF occurrence identity, parent-graph ancestry, document-index fan-out và truyền parent context qua Search UI / FileBrowser / Termux SAF.
- Backup session: `/data/data/com.termux/files/home/None/backup/local-fm/20261223T172602Z-13106`.
- Build log: `/data/data/com.termux/files/home/None/tmp/local-fm/20261223T172602Z-13106/release-install.log`.
- Chỉ kết luận nghiệm thu runtime theo output và kiểm tra trực tiếp của người vận hành; build/install không thay thế kiểm thử hành vi Search.

## Unified Search Stage 4A — occurrence-aware mutation — 20261223T173833Z-18479

- Direct inline mutation; no patcher script saved.
- Source mutation: **FAIL:1**.
- Release build/install: **SKIPPED**.
- Scope: SAF occurrence identity, parent-graph target ancestry, content-index fan-out, one indexing pass per document identity and parent-context propagation.
- Build script, Gradle configuration, signing and toolchain were not intentionally modified.
- Runtime Search behavior remains unaccepted until tested on-device.

## Unified Search Stage 4A — occurrence-aware mutation — 20261223T175732Z-25878

- Cloud baseline: `main @ 662f6f00b9886436c5ec0207d91b75fc9a72caaf`.
- Mutation: SAF occurrence identity `(treeUri, parentDocumentId, docId)`; SAF target ancestry via snapshot `relPath`; FTS/OCR/ASR/vector result fan-out; one content extraction pass per document ID; parent context propagated through Search UI, Explorer, whitelist and paste destination.
- Source mutation: **FAIL:1**.
- Release build/install: **SKIPPED** (exit `125`).
- `artifacts/build.sh`, Gradle configuration, Manifest, signing and toolchain: unchanged by this mutation.
- Runtime behavior acceptance: **UNKNOWN** until on-device tests verify duplicate document occurrences, exact folder targets, descendant matching, content-engine fan-out and paste destination context.
- Session artifacts and backups: `~/None/tmp/local-fm/20261223T175732Z-25878/` and `~/None/backup/local-fm/20261223T175732Z-25878/`.


## Unified Search Stage 4A — correction và runtime acceptance — 2026-12-24

### Source mutation và Release

- Mutation session: `20261223T181001Z-31476`.
- Phạm vi: hoàn thiện SAF occurrence-aware search, parent context, content-index fan-out và điều kiện kích hoạt ASR cho TERMUX/DEEP.
- Source thay đổi: `app/src/main/java/dev/bosz/localfm/SearchEngine.kt`.
- Source SHA-256 sau mutation: `cdeae17e14b232f4facc136f2a493beba6bf4a2230998038c35d0c2d0fe04fdc`.
- SearchEngine Cloud blob SHA: `4aa844ac297dbb49bbfd8bc3a433b43a2e929566`.
- Build script không thay đổi; local SHA-256 được báo cáo: `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e`.
- Source mutation: **PASS**.
- Release build/install: **PASS**, Gradle `BUILD SUCCESSFUL`.
- Runtime smoke: **PASS**, PID `30357`, version `0.8.7-icon-media-studio`.
- Release APK SHA-256: `7e7729447d03ed4824b16f9bc3c7ff1b43971deb2d67ee6a793e9b503f82fcdc`.
- Backup session: `~/None/backup/local-fm/20261223T181001Z-31476/`.
- Cloud push được người vận hành báo cáo thành công, commit `d52aec43345cccc8a7050658fb1934f3c6f1eeab`.

### Nghiệm thu giao diện và tìm kiếm

- Ngày 2026-12-24, Bosz xác nhận UI đạt và chức năng Search hoạt động đạt.
- Unified Search Stage 4A: **PASS theo xác nhận của người vận hành**, kết hợp bằng chứng source mutation, Release build/install và runtime smoke ở trên.
- Không suy rộng xác nhận này thành kiểm thử toàn bộ tình huống biên của mọi provider, mọi occurrence hoặc mọi loại nội dung.
- Kiểm thử chi tiết từng trường hợp SAF duplicate occurrence và từng engine nội dung chưa có log độc lập trong checkpoint này.

### Bước tiếp theo — Search & Coordination

1. Storage Analyzer: khảo sát và hoàn thiện trang hiện có, bảo toàn `StorageAnalyzerEngine`; tập trung tính đúng của snapshot, phân vùng dữ liệu, preview/dry-run, xác nhận thao tác phá hủy và undo.
2. Transfer Center: khảo sát trang hiện có và `FileTransferEngine`; source hiện chỉ thể hiện tác vụ đang chạy, chưa có queue/history/retry độc lập.
3. Không giả lập queue, lịch sử hoặc retry nếu engine chưa cung cấp dữ liệu và API tương ứng.
4. Chưa thay đổi source ở checkpoint này. Chờ duyệt phạm vi triển khai tiếp theo.



## Storage Analyzer — scan completeness correction — 20261223T183716Z-14073

- Cloud baseline: `main @ a5c10d31e2c6ecf96965c511ff12d82cb4a27e45`.
- `SearchIndexStore.kt`: bổ sung báo cáo completeness riêng, giữ nguyên callback cũ; lỗi liệt kê/worker không được publish chỉ mục quét dở.
- `UnifiedIndexSync`: nhận trạng thái LOCAL scan; chỉ prune dữ liệu LOCAL khi scan hoàn tất; busy trả callback trạng thái chưa hoàn tất.
- `StorageSnapshot`: có cờ `localComplete`; UI phân biệt vùng đã kết nối với vùng đã quét hoàn chỉnh.
- Duplicate UI: không tự chọn bản để xóa; phạm vi LOCAL được ghi rõ; nút xóa yêu cầu kết quả scan và không có tác vụ đang chạy.
- Search callback compatibility: giữ `onDone((Int, Long))`; callback completeness là tham số bổ sung.
- `SearchIndexStore.kt` SHA-256: `ab8d15f0d97d670a35da52c4d33be61fd66187a433d81c448be78d1c47c63b53`.
- `StorageAnalyzerEngine.kt` SHA-256: `d28e05479385b7d8a3d69deecb2c8747ded6ebe3c7ab8192461ffcb4f7172a3f`.
- `StorageAnalyzerUi.kt` SHA-256: `8918cb0d766182d57c198cd19e85612ca21c1ea23c9e44d4aefaff28b17965e8`.
- `artifacts/build.sh` SHA-256 trước/sau: `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e` / `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e`.
- Source mutation: **PASS**.
- Release build/install: **FAIL**, exit `1`.
- Runtime chức năng Analyzer sau mutation: **UNKNOWN**, chờ kiểm tra trực tiếp trên thiết bị.
- Reorg stale-preview/undo và duplicate scan failure classification chưa được sửa trong checkpoint này; không được coi là PASS.

## Storage Analyzer — callback và scan concurrency correction — 20261223T235304Z-30157

- Cloud baseline: `main @ 223c915877fbb05fe6915557ad6d01b7411180c0`.
- `rebuildAsync`: chuyển `onScanResult` lên trước `onDone`, giữ trailing lambda hai tham số của Search và AI.
- Scan LOCAL: `AtomicBoolean` cho completeness; `AtomicReference` cho lỗi đầu tiên.
- Worker error ghi bằng `compareAndSet`, không ghi đè lỗi đã ghi nhận.
- Source mutation: PASS.
- SearchIndexStore SHA-256: `c0345c24db63acdaca96b395faaa79f67a2158abb5ef056286b62ecba4c69590`.
- Progress duplicate checkpoint: `REMOVED_EXACT_DUPLICATE`.
- Release build/install: **PASS**, exit `0`.
- Runtime Analyzer: UNKNOWN cho đến khi Release build/install và kiểm tra thiết bị đạt.


## Storage Analyzer — duplicate/reorg safety — 20261224T003745Z-25775

### Kết quả thực thi và sửa lỗi checkpoint

- Mutation session: `20261224T003745Z-25775`.
- Cloud baseline và Local HEAD sau push: `3540492fb7dc753c8ba519e4cdaec6e42f774a9b`.
- Push: PASS theo xác nhận của người vận hành; origin/main đã xác nhận cùng SHA.
- Source mutation: PASS — `StorageAnalyzerEngine.kt`, `StorageAnalyzerUi.kt`.
- Engine SHA-256: `880ba94c6e62ab6aff22b7e6ccc9ca9c29ada2d6ec906f798fe61e682c720f8a`.
- UI SHA-256: `eec572debd3a4db5fbf718469bca679b1edcc6c49b31eda5bcfd0b2f56554c6d`.
- Release build/install: **PASS**.
- Build session: `20261224T003746Z-25827`.
- Gradle: `BUILD SUCCESSFUL`.
- APK verify: PASS.
- Permission check: PASS (`0 ACCESS_NETWORK_STATE`).
- Runtime smoke: PASS; PID `17867`, version `0.8.7-icon-media-studio`.
- APK SHA-256: `54e62a779bcc6e422d43bef7ff6ea0cf68bd2879ee2781c61639293e3fded909`.
- Build script SHA-256: `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e`; không thay đổi.
- Kotlin compiler warnings: 14 dòng, không làm build thất bại; chưa xử lý trong checkpoint này.
- Lỗi điều phối checkpoint ban đầu: shell dừng vì tham chiếu biến `RUN_ID` chưa khai báo dưới `set -u`; biến session đúng là `SESSION`.
- Lỗi nằm trong command orchestration, không phải source hoặc Gradle.
- Checkpoint được bổ sung bằng mutation riêng; không chạy lại build và không sửa source.
- Functional acceptance Storage Analyzer: **UNKNOWN**; vẫn cần kiểm tra thực tế scan lỗi, duplicate deletion, stale Reorg preview và Undo trên thiết bị.


## Storage Analyzer — Undo SHA-256 integrity — 20261224T005112Z-12089

- Cloud baseline và Local HEAD trước mutation: `0c6e370ce4e2c70f10ffad710fba2cd4016f38fc`.
- Phạm vi: tăng tính toàn vẹn của Reorg Undo; không thay đổi phân loại hoặc phạm vi gom.
- `StorageAnalyzerEngine.kt`: ghi SHA-256 vào từng `ReorgUndoEntry`; xác minh hash sau khi gom, trước khi hoàn tác và sau khi trả về vị trí cũ.
- Nếu file đã thay nội dung nhưng giữ nguyên kích thước/thời gian sửa đổi, Undo từ chối xử lý và giữ mục trong nhật ký.
- `StorageAnalyzerUi.kt`: mô tả rõ xác minh SHA-256 trong luồng Undo.
- Engine SHA-256: `0ac2675b05beb9fb1ddac2a4465ea3d422eb9274f1a1daad5cef7c198ed0ca4f`.
- UI SHA-256: `42ef371f8bb4afb82607e85339104cdaa5cd67d1f7f0f51e8226eebff153d6b4`.
- `artifacts/build.sh` SHA-256: `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e`; không sửa build script.
- Release build/install: **PASS**.
- Build session: `20261224T005113Z-12122`.
- Build log: `/data/data/com.termux/files/home/None/tmp/local-fm/20261224T005113Z-12122/gradle-full.log`.
- APK SHA-256: `250f5347e432bc8605a8b8f2ce1c7dd9c6ea08c99d8dd5669093b424113d7732`.
- Backup session: `~/None/backup/local-fm/20261224T005112Z-12089/`.
- Functional acceptance: **UNKNOWN** cho đến khi kiểm tra trực tiếp Reorg, Undo và tình huống file bị thay nội dung trên thiết bị.


## Storage Analyzer — Reorg/Gom + Undo UI acceptance — 2026-12-24

### Nghiệm thu trực quan

- Cloud baseline: `main @ 8c5d7a0ae978260a7c3214599b793c1a1e6b151d`.
- Bosz xác nhận trực tiếp: UI luồng Gom và Undo hoạt động đạt.
- Reorg UI acceptance: **PASS theo xác nhận của người vận hành** trong phạm vi luồng gom và hoàn tác thông thường.
- Không suy rộng PASS sang kiểm thử file bị thay nội dung, xung đột đường dẫn, phục hồi sau process death hoặc mọi tình huống biên.

### Source và cơ chế đã khảo sát

- `StorageAnalyzerUi.kt`: hiển thị Dry-Run, xác nhận Gom, trạng thái Undo và hộp thoại hoàn tác.
- `StorageAnalyzerEngine.kt`: inventory fingerprint dùng để phát hiện preview cũ; kiểm tra nguồn/đích trước khi di chuyển.
- Mỗi tệp được tính SHA-256 trước khi gom, xác minh sau khi gom, kiểm tra trước Undo và xác minh sau khi phục hồi.
- Undo xử lý theo thứ tự ngược; mục lỗi được giữ lại trong nhật ký để có thể xử lý tiếp.
- `lastUndoRef` hiện lưu trạng thái Undo trong RAM; chưa phải lịch sử bền vững sau khi tiến trình ứng dụng kết thúc.
- `artifacts/build.sh` không thay đổi. Build/install PASS đã được ghi tại checkpoint `20261224T005112Z-12089`; checkpoint UI này không chạy build lại.
- Không thay đổi source trong checkpoint nghiệm thu này.

### Trạng thái và giới hạn

- Reorg/Gom + Undo UI: **PASS** theo xác nhận trực tiếp của Bosz.
- Kiểm thử bảo vệ SHA-256 khi file bị sửa sau khi gom: **UNKNOWN**, chưa có bằng chứng runtime riêng.
- Khả năng giữ Undo sau khi app/process kết thúc: **CHƯA HỖ TRỢ** theo thiết kế hiện tại vì log chỉ nằm trong RAM.
- Duplicate scan/deletion và các nhánh Storage Analyzer khác không được nghiệm thu bởi kết quả UI này.

### Bước tiếp theo — Transfer Center

1. Khảo sát đầy đủ `TransferCenterPanel`, các call-site trong `FileBrowserUi.kt`, `FileTransferEngine.kt` và `TransferFailureReporter.kt`.
2. Lập bản đồ vòng đời tác vụ: tạo, quét, chạy, progress, cancel, hoàn tất, lỗi và báo cáo.
3. Xác định dữ liệu/API hiện có có thể tái sử dụng cho queue, history và retry; không dựng dữ liệu giả hoặc retry khi thiếu thông tin nguồn/đích an toàn.
4. Đề xuất kiến trúc và phạm vi triển khai trước khi mutation source.
5. Giữ nguyên semantics COPY/MOVE/DELETE, LOCAL/TERMUX/DEEP và SAF occurrence.

## Transfer Center Stage A — Task Registry + History — 20261224T012849Z-21664

- Cloud baseline: `main @ 64394f1c52e4c09ecfece499a2a9b25ac187a6ea`.
- Phạm vi: Task Registry + History; giữ một tác vụ đang chạy, không tạo queue hoặc retry.
- Source mutation: **PASS**, exit `0`.
- File dự kiến/đã chạm khi mutation PASS: `FileBrowserUi.kt`, `TransferHistoryStore.kt` (mới), `Anchor.md`.
- Registry: SharedPreferences + JSON, giới hạn 50 bản ghi; trạng thái RUNNING/CANCELLING/SUCCESS/PARTIAL/FAILED/CANCELLED.
- Metadata lịch sử không lưu source path, file name, document ID hoặc SAF URI.
- Tác vụ còn chạy khi app khởi động lại được đánh dấu gián đoạn; không tự replay.
- Release build/install: **PASS**, exit `0`.
- `artifacts/build.sh` SHA-256 trước/sau: `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e` / `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e`.
- Build script có thay đổi: **KHÔNG**.
- Build log: `GRADLE_FULL_LOG=/data/data/com.termux/files/home/None/tmp/local-fm/20261224T012849Z-21713/gradle-full.log`.
- APK SHA-256 output: `APK_SHA256=840addb134ab4884821926c040dbd1a45ccc090a540acd17cd58efae20587a1f  /data/data/com.termux/files/home/teen-repo/local-fm/app/build/outputs/apk/release/app-release.apk`.
- APK backup trước build: `/data/data/com.termux/files/home/None/backup/local-fm/20261224T012849Z-21664/app-release.apk.before`.
- Nghiệm thu UI/lịch sử trên thiết bị: **UNKNOWN**, chờ Bosz kiểm tra trực tiếp.
- Queue thật và Retry: **CHƯA TRIỂN KHAI**; cần scheduler và per-item outcomes riêng.


## Transfer Center — persistence failure handling — 20261224T014351Z-27735

- Cloud baseline: `main @ 59a33ec52cdb72949508f86952f0cf2d9baabdad`.
- Phạm vi: kiểm tra kết quả `SharedPreferences.commit()` và không giả lập trạng thái lịch sử đã lưu khi persistence thất bại.
- `TransferHistoryStore.kt`: `persist()` trả Boolean; exception và commit=false đều được xem là thất bại.
- `load/start/markCancelling/complete`: trả kết quả gồm records và cảnh báo persistence.
- `FileBrowserUi.kt`: chỉ cập nhật danh sách lịch sử sau commit thành công; Transfer Center hiển thị cảnh báo khi lưu thất bại.
- Source SHA-256: `TransferHistoryStore.kt` `4a0e4878cfb9697b58c4c1530f60a318a87076f20d94cd15014f56a60b7d5309`; `FileBrowserUi.kt` `c2e8d014c9d0a3dbbabc7d6b1e7acd91e16e5ff3d10d78099d30ba1011fb36e1`.
- Source mutation: **PASS** theo patcher.
- Release build/install: **PASS**.
- Build log: `/data/data/com.termux/files/home/None/tmp/local-fm/20261224T014351Z-27735/release-install.out`.
- APK SHA-256: `3012a32acc69c89072f572e9d699e8238157e74f1aefddd9d0d4b86b4646c02e`.
- `artifacts/build.sh` SHA-256 trước/sau: `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e` / `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e`.
- Build script có thay đổi: **KHÔNG**.
- Runtime persistence failure injection: **UNKNOWN**, chưa mô phỏng SharedPreferences commit=false hoặc exception trên thiết bị.
- UI/history acceptance: **UNKNOWN**, chờ Bosz kiểm tra trực tiếp.
- Không thay đổi FileTransferEngine, TransferFailureReporter, semantics COPY/MOVE/DELETE, queue hoặc retry.


## Transfer Center — UI/history acceptance — 2026-12-24

- Cloud baseline: `main @ 8c7ac437316e85d919e073c31aaeb49cac4c5197`.
- Bosz xác nhận trực tiếp: UI test Transfer Center đạt.
- UI/history acceptance: **PASS theo xác nhận của người vận hành** trong phạm vi kiểm tra trực tiếp; không suy rộng sang mọi tình huống biên.
- `TransferHistoryStore.kt`: kiểm tra kết quả `SharedPreferences.commit()`; exception và commit=false đều là persistence failure.
- `FileBrowserUi.kt`: thao tác start/cancel/complete chỉ cập nhật danh sách lịch sử khi persistence thành công; nếu thất bại giữ danh sách trước đó và hiển thị cảnh báo.
- Startup recovery: nếu trạng thái phục hồi không lưu được, dữ liệu đọc được vẫn có thể hiển thị kèm cảnh báo; chưa được coi là đã lưu bền vững.
- `TransferHistoryStore.kt` Cloud blob: `9eb63b2dd8788f9b647d8972e214005a80da4871`.
- `FileBrowserUi.kt` Cloud blob: `29615ec7affb7cf452bc651fbab00defcefe0c7c`.
- `TransferHistoryStore.kt` SHA-256 theo checkpoint source: `4a0e4878cfb9697b58c4c1530f60a318a87076f20d94cd15014f56a60b7d5309`.
- `FileBrowserUi.kt` SHA-256 theo checkpoint source: `c2e8d014c9d0a3dbbabc7d6b1e7acd91e16e5ff3d10d78099d30ba1011fb36e1`.
- Release build/install gần nhất: **PASS**; APK SHA-256 `3012a32acc69c89072f572e9d699e8238157e74f1aefddd9d0d4b86b4646c02e`.
- `artifacts/build.sh` Cloud blob: `381070c7f407b321140d9e5dc6adb5f6e534c132`.
- `artifacts/build.sh` SHA-256 đã ghi nhận: `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e`.
- Build script không thay đổi; checkpoint UI này không chạy build lại.
- Runtime injection cho `SharedPreferences.commit() == false` hoặc exception: **UNKNOWN**, chưa có bằng chứng kiểm thử riêng.
- Queue thực và Retry: **CHƯA TRIỂN KHAI**.
- Không thay đổi `FileTransferEngine`, `TransferFailureReporter`, semantics COPY/MOVE/DELETE hoặc dependency.


## Home Dashboard — Bento consolidation + Media zone entry — 20261224T153947Z-12630

- Phạm vi: tái cấu trúc Home theo nghiệm thu UI Page 1.
- `FileBrowserUi.kt`: bỏ lưới danh mục khỏi Home; Bento điều hướng 2×2 gồm LOCAL, TERMUX, DEEP, AI HUB; giữ Bento tổng quan và Recent Tasks thu gọn.
- Media tab: thêm bước chọn vùng LOCAL / TERMUX / DEEP rồi tái sử dụng bộ chọn danh mục và `loadCategory()` hiện có.
- `Anchor.md`: cập nhật kiến trúc Home và luồng vào Media theo vùng.
- `FileBrowserUi.kt` SHA-256: `b146815fb95101d5feb5575b015e268e31931f53d9ef795bf1561a812b794777`.
- `Anchor.md` SHA-256: `1e92a660f8f99d96b0b201e3235263fd3996dfb50c4a57e5cc793bed3d585cdd`.
- Source mutation: **PASS**.
- Release build/install: **PASS**, exit `0`.
- `artifacts/build.sh` SHA-256 trước/sau: `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e` / `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e`.
- Build script không được chỉnh sửa trong phạm vi mutation.
- Engine, SAF, DeepBridge, MediaGrid, dependency và semantics dữ liệu không thuộc phạm vi thay đổi.
- Backup session: `~/None/backup/local-fm/20261224T153947Z-12630/`.
- Runtime/UI acceptance sau build: chờ người vận hành kiểm tra trực tiếp.


## Home Dashboard — Page 1 UI acceptance — 20261224T162118Z-24228

- Cloud baseline: `main`.
- Anchor.md blob SHA: `b9ad11f18b8107846da8b1aba86b8fc510c328c8`.
- Progress.md blob SHA trước checkpoint: `3143f42a98579c8e87f62541624fb8e817985165`.
- FileBrowserUi.kt blob SHA: `3d177312ec08431dd7adf647476e823b00ee903e`.
- Bosz xác nhận nghiệm thu trực tiếp: **29/29 mục PASS**.
- Bento 1 — Tổng quan: **6/6 PASS**.
- Bento 2 — Bốn điểm điều hướng: **6/6 PASS**.
- Lịch sử tác vụ: **5/5 PASS**.
- Điều hướng Media: **6/6 PASS**.
- Hoàn thiện giao diện và độ ổn định: **6/6 PASS**.
- Home Dashboard Page 1 UI acceptance: **PASS theo xác nhận trực tiếp của người vận hành**.
- Release build/install gần nhất: **PASS**, session `20261224T153947Z-12630`.
- Runtime smoke gần nhất: **PASS**, PID `11001`, version `0.8.7-icon-media-studio`.
- Hai cải tiến được ghi nhận, chưa triển khai:
  1. Chuyển Lịch sử tác vụ khỏi nội dung Home vào menu ba chấm góc phải; người dùng chủ động mở khi cần.
  2. Chuẩn hóa ngôn ngữ giao diện sang tiếng Việt thuần; giữ nguyên các định danh kỹ thuật cần thiết.
- Hai cải tiến trên là backlog chờ duyệt thiết kế và phạm vi; chưa được coi là lỗi làm Page 1 mất PASS.
- Không sửa source, Anchor, engine, dependency hoặc build script trong checkpoint nghiệm thu này.


## Home Dashboard + Vietnamese UI normalization — 20261224T170120Z-5201

- Cloud baseline: `main`.
- Anchor.md blob SHA trước mutation: `b9ad11f18b8107846da8b1aba86b8fc510c328c8`.
- Progress.md blob SHA trước mutation: `f08996dd253c7a9c8cb3e532f75bcb34baca4779`.
- Phạm vi Home: bỏ Lịch sử tác vụ khỏi nội dung Home; thêm mục Lịch sử tác vụ vào menu ba chấm góc phải.
- Lịch sử tiếp tục dùng `TransferCenterPanel` và `TransferHistoryStore` hiện hữu; không tạo persistence mới, không sửa `FileTransferEngine` hoặc semantics chuyển dữ liệu.
- Chuẩn hóa nhãn, thông báo, trạng thái và báo cáo pha tiếng Anh trong các giao diện đã khảo sát; giữ nguyên định danh API/giao thức, tên vùng dữ liệu và định dạng kỹ thuật cần thiết.
- Source mutation: **FAIL (exit 3)**.
- Release build/install: **SKIPPED**.
- Build session: `UNKNOWN`.
- Build output: `/data/data/com.termux/files/home/None/tmp/local-fm/20261224T170120Z-5201/release-install.log`.
- Runtime check: `UNKNOWN`.
- APK SHA-256: `UNKNOWN`.
- `artifacts/build.sh` SHA-256 trước/sau: `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e` / `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e`.
- Build script không được chỉnh sửa.
- Backup session: `/data/data/com.termux/files/home/None/backup/local-fm/20261224T170120Z-5201`.
- File kiến trúc cập nhật: `Anchor.md`; Progress ghi trạng thái và bằng chứng phiên này.
- File source trong phạm vi: `app/src/main/java/dev/bosz/localfm/FileBrowserUi.kt`, `app/src/main/java/dev/bosz/localfm/PermissionDashboardUi.kt`, `app/src/main/java/dev/bosz/localfm/SearchUi.kt`, `app/src/main/java/dev/bosz/localfm/SearchEngine.kt`, `app/src/main/java/dev/bosz/localfm/FileOps.kt`, `app/src/main/java/dev/bosz/localfm/MediaViewerUi.kt`, `app/src/main/java/dev/bosz/localfm/StorageAnalyzerUi.kt`, `app/src/main/java/dev/bosz/localfm/WebRunnerUi.kt`, `app/src/main/java/dev/bosz/localfm/DocumentStudioUi.kt`, `app/src/main/java/dev/bosz/localfm/MediaStudioUi.kt`, `app/src/main/java/dev/bosz/localfm/WhitelistUi.kt`, `app/src/main/java/dev/bosz/localfm/TransferFailureReporter.kt`, `app/src/main/java/dev/bosz/localfm/AiIndexService.kt`.
- UI acceptance sau cài đặt: **UNKNOWN**, chờ người vận hành kiểm tra trực tiếp Home, menu ba chấm, Trung tâm chuyển dữ liệu và các trang có chuỗi giao diện được chuẩn hóa.


## Home Dashboard + Vietnamese UI normalization — 20261224T174910Z-21364

- Cloud baseline commit: `5066dc234a1503a44d0c684926b3b8cea8195bff`.
- Local HEAD lúc bắt đầu: `5066dc234a1503a44d0c684926b3b8cea8195bff`.
- Source mutation: **PASS**, exit `0`.
- Release build/install: **PASS**, exit `0`.
- Build session: `20261224T174911Z-21382`.
- Build log: `/data/data/com.termux/files/home/None/tmp/local-fm/20261224T174910Z-21364/release-install.log`.
- APK SHA-256: `a99082bec1a846877e60509504c65cc8c45d58b9e828adc6edb2d093a13493c5`.
- `artifacts/build.sh` SHA-256 trước/sau: `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e` / `b131afda5181f5cacce6ddf18e93f69fc70b4fbf202634c931781bd5766a7d8e`.
- Build script có thay đổi: **KHÔNG**.
- Backup session: `/data/data/com.termux/files/home/None/backup/local-fm/20261224T174910Z-21364`.
- Phạm vi kiến trúc: gỡ Recent Tasks khỏi Home; mở lịch sử bằng menu ba chấm và tái sử dụng `TransferCenterPanel`/`TransferHistoryStore`.
- Không thay đổi `FileTransferEngine`, semantics COPY/MOVE/DELETE, SAF, DeepBridge hoặc dependency.
- Runtime/UI acceptance: **UNKNOWN**, chờ người vận hành kiểm tra trực tiếp.
