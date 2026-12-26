# Progress — Local FM

## LOCAL Explorer: nghiệm thu UI/UX

- Phạm vi: duyệt LOCAL, điều hướng thư mục, lọc tên và làm mới danh sách.
- Kết quả: người dùng trực tiếp kiểm tra và xác nhận đạt toàn bộ 14 tiêu chí dưới đây.

### Checklist nghiệm thu

- A1 — Mở LOCAL Explorer: hiển thị đúng vùng LOCAL, không nhầm TERMUX hoặc DEEP.
- A2 — Breadcrumb: hiển thị đầy đủ các cấp đường dẫn, không mất tên hoặc tràn giao diện.
- A3 — Điều hướng breadcrumb: chạm cấp thư mục cha để trở về đúng thư mục.
- A4 — Điều hướng thư mục con: mở thư mục con và cập nhật breadcrumb tương ứng.
- A5 — Điều hướng và làm mới: nút lên thư mục cha và nút làm mới hoạt động đúng.
- A6 — Phạm vi lọc: lọc tên trong thư mục hiện tại, không tìm đệ quy.
- A7 — Không phân biệt hoa thường: kết quả lọc không phụ thuộc kiểu chữ.
- A8 — Xóa bộ lọc: xóa từ khóa và khôi phục toàn bộ danh sách.
- A9 — Trạng thái rỗng: phân biệt thư mục thực sự trống với trường hợp lọc không có kết quả.
- A10 — Kiểu hiển thị: chuyển danh sách/lưới mà vẫn bảo toàn bộ lọc, nội dung và trạng thái hiển thị.
- A11 — Thao tác mục: mở tệp/thư mục, chọn mục, menu ngữ cảnh và các thao tác hiện có hoạt động.
- A12 — Điều khiển bổ trợ: +TM và ⇄ hoạt động, không chồng lấn hoặc làm mất nội dung.
- A13 — Quyền truy cập: lỗi quyền hoặc không thể truy cập được phản ánh đúng, không giả thành thư mục trống.
- A14 — Chất lượng thao tác: cuộn, lọc, điều hướng và làm mới mượt; không cắt chữ hoặc chồng lấn.

- Ghi chú nghiệm thu: không có lỗi hoặc ghi chú tồn đọng theo xác nhận của người dùng.
- Bảo toàn: thao tác tệp, quyền LOCAL, cache, sắp xếp, chọn mục, menu ngữ cảnh và mở Media.
- Giới hạn chức năng: không tìm đệ quy; không thay Unified Search.
- Trạng thái: hoàn thành nghiệm thu LOCAL Explorer.

## Home Dashboard: nghiệm thu UI/UX

- Phạm vi: nghiệm thu thực tế Trang chủ theo checklist gốc 15 tiêu chí.
- Kết quả: người dùng xác nhận đạt toàn bộ 15 tiêu chí.
- Giới hạn hồ sơ: bản checklist nguyên văn 15 mục không có trong sổ hoặc thư mục artifacts hiện hành. Các tiêu chí dưới đây là những nội dung có thể truy nguyên từ đặc tả và ghi nhận nghiệm thu; không đại diện cho bản chép nguyên văn checklist gốc.

### Các tiêu chí có căn cứ trong hồ sơ

- H1 — Bento 1: bố cục tổng quan dung lượng, cửa sổ kép và Rổ trắng đúng đặc tả.
- H2 — Bento 2: bốn lối vào LOCAL, TERMUX, DEEP và AI HUB theo bố cục 2×2.
- H3 — Điều hướng chính: thanh điều hướng có đúng năm tab và nhãn tiếng Việt.
- H4 — Dung lượng: thông tin tổng quan dung lượng được hiển thị trên Trang chủ.
- H5 — Truy cập nhanh: có lối vào cửa sổ kép và Rổ trắng.
- H6 — Lịch sử tác vụ: truy cập thông qua menu chức năng.
- H7 — Giới hạn Media: không hiển thị lưới danh mục Media hoặc danh sách Media gần đây trên Trang chủ.
- H8 — Bảo toàn ngữ cảnh: điều hướng không làm mất ngữ cảnh cần thiết.
- H9 — Hiển thị trên điện thoại: không tràn chữ, chồng lấn hoặc có nút khó thao tác.

- Bằng chứng: người dùng trực tiếp kiểm tra và xác nhận checklist gốc đạt; đây không phải kết quả kiểm thử tự động.
- Trạng thái: hoàn thành nghiệm thu Home Dashboard.

## Home Dashboard: chuẩn hóa ngôn ngữ hiển thị

- Phạm vi: nhãn năm tab điều hướng và nội dung hiển thị trên Home Dashboard.
- Điều chỉnh: nhãn điều hướng, cửa sổ kép, quyền truy cập LOCAL, trạng thái TERMUX, mô tả cầu nối DEEP và tiêu đề ô Trung tâm AI.
- Trạng thái TERMUX: thông báo tiếng Việt ổn định; không đưa ngoại lệ thô của nhà cung cấp lên giao diện.
- Bảo toàn: bố cục Bento, chức năng, luồng điều hướng, xử lý dữ liệu và định danh kỹ thuật.
- Ngoài phạm vi: giữ nguyên ModeChip AI HUB ở khu vực khác; không sửa MainActivity, dependency hoặc cấu hình build.
- Build và cài đặt ở lần chuẩn hóa: PASS.


## Xác nhận nghiệm thu bổ sung — 2026-12-25

- LOCAL Explorer: người dùng gửi lại checklist và xác nhận đạt 14/14 tiêu chí A1–A14.
- Home Dashboard: người dùng xác nhận đạt 9/9 tiêu chí H1–H9 có thể truy nguyên trong hồ sơ.
- Ghi chú từng tiêu chí: không có.
- Tiêu chí Home bổ sung ngoài H1–H9: không có.
- Ghi chú chung: không có.
- Phạm vi xác nhận lần này: 14 tiêu chí LOCAL và 9 tiêu chí Home được liệt kê trong checklist phản hồi.
- Giới hạn bằng chứng Home: checklist nguyên văn 15 tiêu chí gốc vẫn chưa có trong hồ sơ; xác nhận 9/9 lần này không thay thế hoặc suy diễn nội dung 6 tiêu chí chưa truy nguyên.
- Nguồn bằng chứng: checklist nghiệm thu do người dùng trực tiếp gửi trong phiên làm việc ngày 2026-12-25.

## TERMUX Explorer: nghiệm thu UI/UX

- Phạm vi: duyệt dữ liệu TERMUX qua SAF, điều hướng breadcrumb, lọc tên, làm mới danh sách và nhập dữ liệu từ bộ nhớ máy.
- Kết quả: người dùng trực tiếp kiểm tra và xác nhận đạt toàn bộ 10/10 tiêu chí nghiệm thu.
- Trạng thái quyền và kết nối: được kiểm tra trong quá trình nghiệm thu.
- Ghi chú tồn đọng: không có theo xác nhận của người dùng.
- Trạng thái: hoàn thành nghiệm thu TERMUX Explorer.

## Media Viewer: chuyển trực tiếp từ bảng thông tin

- Bảng thông tin ảnh, video và âm thanh có node Chép/Dời cho tệp đang xem; thao tác đưa định danh nguồn vào khay chuyển hiện có.
- Sau khi đưa tệp vào khay, trình xem đóng và tab Chuyển mở; chọn thư mục đích trong Duyệt rồi thực hiện Dán theo luồng hiện hành.
- Media TERMUX giữ vùng dữ liệu, SAF URI và document ID; Media DEEP giữ vùng dữ liệu, URI truy cập và đường dẫn nguồn.
- Unified Search giữ đúng định danh TERMUX/DEEP khi mở Media.
- Build/cài đặt: PASS theo artifacts/build.sh release --install.
- Kiểm thử giao diện và luồng chuyển thực tế: chờ người dùng nghiệm thu.
- File nguồn chạm: DetailCopyDialog.kt, MediaViewerUi.kt, FileBrowserUi.kt, TermuxSafOps.kt, DeepBridgeUi.kt, SearchUi.kt.
- Backup phiên làm việc: ~/None/backup/local-fm/20261226T014043Z-21562/.

## Media: chuyển danh mục trực tiếp trong cùng vùng

- Nhãn danh mục hiện tại trên Header Media là nút mở bộ chọn danh mục.
- Có thể chuyển trực tiếp giữa Ảnh, Video, Âm thanh, Tài liệu và APK trong cùng vùng LOCAL, TERMUX hoặc DEEP.
- Chuyển danh mục đặt lại thư mục/album đang chọn và gọi lại luồng loadCategory hiện hữu; giữ nguyên scanner, engine, cơ chế quyền và định danh nguồn của từng vùng.
- Bộ chọn sử dụng nhãn tiếng Việt; không thay đổi luồng điều hướng năm tab.
- Build và cài đặt: PASS bằng artifacts/build.sh release --install.
- File nguồn giao diện chạm: FileBrowserUi.kt.

## Chuẩn hóa ngôn ngữ điều hướng và tiêu đề

- Phạm vi: nhãn điều hướng nhóm Công cụ, chế độ hai ngăn, danh mục Media mặc định và tiêu đề Trung tâm chuyển dữ liệu.
- Hiển thị các nhãn chức năng bằng tiếng Việt; giữ nguyên định danh kỹ thuật, trạng thái, luồng điều hướng và hành vi hiện có.
- Không thay đổi cơ chế truy cập LOCAL, TERMUX, DEEP, dữ liệu, quyền hoặc cấu hình build.
- Build Release, kiểm tra APK và cài đặt: PASS theo `artifacts/build.sh release --install`.
- Kiểm thử giao diện thực tế sau cài đặt: chờ người dùng nghiệm thu.
- File nguồn giao diện chạm: `FileBrowserUi.kt`.

## DEEP Explorer: đồng bộ kết quả tải thư mục

- Kết quả tải thư mục chỉ cập nhật giao diện khi yêu cầu vẫn mới nhất và ngữ cảnh đường dẫn, bộ lọc, sắp xếp, kết nối còn hợp lệ.
- Khi mất kết nối hoặc giao diện bị hủy, các yêu cầu đang chạy được vô hiệu hóa; kết quả cũ không ghi đè danh sách hiện hành.
- Chuẩn hóa nhãn trạng thái và thao tác DEEP Explorer bằng tiếng Việt dễ hiểu; giữ nguyên cầu nối, quyền truy cập và thao tác dữ liệu.
- Build Release và cài đặt: PASS bằng `artifacts/build.sh release --install`.
- Kiểm thử giao diện thực tế: chờ người dùng nghiệm thu.
- File nguồn giao diện: `DeepBridgeUi.kt`.

## LOCAL Media — độ tin cậy quét dữ liệu

- Scanner LOCAL trả về danh sách cùng trạng thái quét: hoàn tất, chưa đầy đủ hoặc đã hủy.
- Nhánh MediaStore báo lỗi khi không lấy được cursor hoặc thiếu cột đường dẫn; khi đó chuyển sang quét dự phòng thay vì coi dữ liệu rỗng là kết quả hợp lệ.
- Nhánh quét dự phòng báo rõ khi chạm giới hạn 30.000 mục hoặc gặp thư mục không đọc được.
- Nhánh hiển thị tệp ẩn chỉ lưu cache khi MediaStore và quét bổ sung hoàn tất; kết quả hết thời hạn hoặc bị hủy không được lưu thành cache hoàn chỉnh.
- Khi đổi danh mục, scanner LOCAL nhận tín hiệu dừng từ mã yêu cầu hiện hành; kết quả cũ không cập nhật giao diện.
- Giao diện giữ các mục đã tìm được và hiển thị thông báo chưa đầy đủ khi scanner bị giới hạn, gặp lỗi hoặc bị hủy.
- Bảo toàn MediaStore, quyền Android, nhóm album/thư mục/thời gian, trình xem, chọn nhiều, Chép/Dời và Media Studio.
- TERMUX và DEEP giữ nguyên scanner, cơ chế quyền và định danh nguồn.
- Build Release, kiểm tra APK, quyền và cài đặt: PASS theo `artifacts/build.sh release --install`.
- Kiểm thử giao diện và thao tác thực tế: chờ người dùng nghiệm thu.
- File nguồn chạm: `FileOps.kt`, `FileBrowserUi.kt`.
- Nghiệm thu UI/UX: người dùng trực tiếp xác nhận LOCAL Media đạt; hoàn thành nghiệm thu trang.

## TERMUX Media — phân loại lỗi quyền SAF và lỗi nhà cung cấp

- Scanner phân biệt `SecurityException` khi truy cập SAF với lỗi đọc nhánh từ nhà cung cấp tài liệu.
- Nếu SAF từ chối quyền ở thư mục gốc hoặc nhánh con, thông báo nêu rõ quyền truy cập có thể không còn hiệu lực.
- Nếu lỗi đọc không phải `SecurityException`, thông báo nêu lỗi nhà cung cấp SAF và số nhánh không đọc được.
- Giữ nguyên kết quả một phần, giới hạn quét, hủy theo danh mục, cache chỉ lưu lượt hoàn chỉnh và định danh SAF.
- Build Release, kiểm tra APK, quyền, cài đặt và runtime: PASS theo `artifacts/build.sh release --install`.
- Kiểm thử giao diện và thao tác thực tế: chờ người dùng nghiệm thu.
- File nguồn chạm: `StorageAnalyzerEngine.kt`, `Progress.md`.
- Backup phiên làm việc: `/data/data/com.termux/files/home/None/backup/local-fm/20261226T090330Z-21987/`.

## DEEP Media — đồng bộ kết nối và phục hồi thumbnail

- Scanner kiểm tra trạng thái Deep Bridge trước khi sử dụng cache và trong quá trình quét.
- Khi Binder mất kết nối, scanner dừng, giữ kết quả đã tìm được, báo rõ trạng thái mất kết nối và không lưu kết quả chưa hoàn chỉnh vào cache.
- Giao diện DEEP Media loại bỏ danh sách đang hiển thị khi mất kết nối; khi kết nối lại, vô hiệu hóa cache lượt quét và tải dữ liệu mới.
- Thumbnail ảnh và video hỗ trợ thử lại sau khi kết nối DEEP phục hồi; cơ chế retry không thay đổi hành vi thumbnail LOCAL và TERMUX.
- Bảo toàn Binder protocol, quyền DEEP, URI, Media Viewer, định danh ClipboardItem.Deep và scanner LOCAL/TERMUX.
- Build Release và cài đặt: PASS theo `artifacts/build.sh release --install`.
- Kiểm thử giao diện và thao tác thực tế: chờ người dùng nghiệm thu.
- File nguồn chạm: `StorageAnalyzerEngine.kt`, `FileBrowserUi.kt`, `MediaGridUi.kt`.

## Unified Search — nhóm kết quả theo nguồn

- Kết quả tìm kiếm được nhóm theo nguồn dữ liệu bằng một mô hình trình bày dùng chung cho chế độ lưới và danh sách.
- Mỗi nhóm hiển thị tên vùng và số kết quả; định danh từng kết quả, chọn nhiều, mở mục và sắp xếp được giữ nguyên.
- Phạm vi thay đổi: `SearchUi.kt`; không thay đổi scanner, thuật toán tìm kiếm, OCR, ASR, Semantic Search, quyền hoặc cơ chế truy cập ba vùng.
- Build Release và cài đặt: PASS theo `artifacts/build.sh release --install`.
- Kiểm thử giao diện và điều hướng thực tế: chờ người dùng nghiệm thu.
- Phiên thực thi: `20261226T132358Z-11477`.

## Unified Search — điều hướng thư mục TERMUX/DEEP

- Chạm thư mục TERMUX từ kết quả tìm kiếm chuyển sang TERMUX Explorer bằng tree URI và document ID; breadcrumb được dựng bằng cách lần ngược parentDocumentId đến SAF root.
- Nếu snapshot SAF hiện tại thiếu mắt xích tổ tiên, Explorer quét SAF bổ sung để dựng chuỗi điều hướng; không diễn giải document ID thành đường dẫn Unix.
- Chạm thư mục DEEP chuyển sang DEEP Explorer, xác định Android/data hoặc Android/obb từ đường dẫn thực và mở đúng thư mục đích.
- Parent giữ yêu cầu điều hướng đến khi Explorer tiếp nhận; trạng thái đích không bị xóa chỉ vì chuyển màn hình.
- Bảo toàn LOCAL open, SAF identity, Deep Bridge Binder, quyền truy cập, scanner tìm kiếm và cơ chế thao tác hiện có.
- Build Release, kiểm tra APK, quyền và cài đặt/runtime: PASS theo `artifacts/build.sh release --install`.
- Kiểm thử giao diện và điều hướng thực tế: chờ người dùng nghiệm thu.
- File nguồn chạm: `SearchUi.kt`, `FileBrowserUi.kt`, `TermuxSafOps.kt`, `DeepBridgeUi.kt`.
