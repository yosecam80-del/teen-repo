LOCAL FM — ĐẶC TẢ SẢN PHẨM

Định nghĩa sản phẩm · Mô hình dữ liệu · Kiến trúc chức năng · UI/UX · Nhận diện thị giác

1. Định nghĩa sản phẩm

Local FM là ứng dụng Android quản lý dữ liệu đa vùng, tích hợp duyệt tệp, quản lý nội dung đa phương tiện, tìm kiếm thông minh, phân tích lưu trữ, điều phối chuyển dữ liệu và các công cụ xử lý chuyên sâu.

Ứng dụng hợp nhất ba vùng dữ liệu LOCAL, TERMUX và DEEP trong một trải nghiệm quản lý thống nhất, đồng thời bảo toàn cơ chế truy cập, quyền hạn và ngữ nghĩa dữ liệu riêng của từng vùng.

Local FM hướng tới vai trò trung tâm điều hành dữ liệu trên thiết bị Android, giúp người dùng kiểm soát, khai thác, tổ chức, bảo vệ và trao đổi dữ liệu nhanh chóng, chính xác và hiệu quả.

Các chức năng quản lý dữ liệu cốt lõi phải hoạt động độc lập với AI. AI là lớp năng lực mở rộng phục vụ nhận diện, trích xuất, tìm kiếm ngữ nghĩa và phân tích nội dung.

2. Mục tiêu sản phẩm

Local FM hướng tới các mục tiêu:

1. Quản lý tập trung dữ liệu thuộc nhiều vùng lưu trữ.
2. Duyệt, tìm kiếm, phân loại và thao tác dữ liệu thuận tiện.
3. Quản lý ảnh, video và âm thanh riêng theo từng vùng.
4. Phân tích dung lượng, phát hiện dữ liệu bất thường và hỗ trợ tái tổ chức.
5. Chuyển dữ liệu giữa các vùng chính xác và an toàn.
6. Tích hợp AI để hiểu và khai thác nội dung dữ liệu.
7. Cung cấp công cụ xử lý đa phương tiện, tài liệu, tệp nén và nội dung web.
8. Bảo vệ dữ liệu quan trọng và kiểm soát quyền truy cập.
9. Tối ưu trải nghiệm trên điện thoại: trực quan, gọn, dễ thao tác và nhất quán.

3. Mô hình dữ liệu ba vùng

Local FM quản lý ba vùng dữ liệu độc lập về cơ chế truy cập, nhưng thống nhất trong trải nghiệm sử dụng.

3.1. LOCAL

Vùng lưu trữ Android thông thường.

Cho phép duyệt, đọc, ghi, quản lý và xử lý dữ liệu trong phạm vi quyền hệ thống Android cấp cho ứng dụng.

3.2. TERMUX

Vùng dữ liệu thuộc Termux và các tài liệu được cấp quyền thông qua Storage Access Framework (SAF).

Việc duyệt và thao tác phải tuân thủ quyền truy cập, phạm vi tài liệu và khả năng thực tế của nhà cung cấp tài liệu.

3.3. DEEP

Vùng dữ liệu chuyên sâu, tập trung vào các khu vực Android hạn chế truy cập thông thường, đặc biệt là "Android/data" và "Android/obb".

Việc truy cập phụ thuộc cầu nối chuyên biệt và trạng thái kết nối của cầu nối.

3.4. Nguyên tắc quản lý ba vùng

- Mỗi vùng có cơ chế truy cập và quản lý riêng.
- Mỗi vùng có không gian Explorer và Media riêng.
- Giao diện phải phân biệt rõ vùng dữ liệu hiện tại.
- Người dùng luôn nhận biết được mình đang thao tác ở vùng nào.
- Trạng thái quyền truy cập và kết nối phải được phản ánh chính xác.
- Không đánh đồng ba vùng thành một hệ thống tệp duy nhất.
- Các chức năng phối hợp liên vùng phải bảo toàn ngữ nghĩa dữ liệu của nguồn và đích.

4. Cấu trúc ứng dụng — 18 trang chức năng

Ứng dụng có đúng 18 trang chức năng, chia thành bốn nhóm.

Nhóm A — Quản lý dữ liệu

1. Trang chủ — Home Dashboard

Trang tổng quan và điều hướng chính của ứng dụng.

Yêu cầu chức năng:

- Hiển thị tổng quan dung lượng lưu trữ.
- Truy cập nhanh chức năng cửa sổ kép.
- Truy cập nhanh Rổ trắng.
- Hiển thị bốn điểm điều hướng LOCAL, TERMUX, DEEP và AI HUB theo bố cục 2×2.
- Truy cập lịch sử tác vụ thông qua menu chức năng.
- Không hiển thị lưới danh mục Media.
- Không hiển thị danh sách Media gần đây.
- Ưu tiên thông tin tổng quan và các lối vào chức năng chính.

2. LOCAL Explorer

Trang duyệt và quản lý dữ liệu LOCAL.

Yêu cầu chức năng:

- Hiển thị đường dẫn và điều hướng thư mục.
- Tìm kiếm, lọc và sắp xếp.
- Chuyển đổi chế độ danh sách và lưới.
- Chọn một hoặc nhiều mục.
- Hiển thị thanh hành động theo ngữ cảnh.
- Xem thông tin chi tiết.
- Hỗ trợ thao tác hàng loạt.

3. TERMUX Explorer

Trang duyệt và quản lý dữ liệu TERMUX.

Yêu cầu chức năng:

- Quản lý các vùng truy cập SAF được cấp.
- Điều hướng theo cấu trúc tài liệu do nhà cung cấp quản lý.
- Hiển thị trạng thái quyền và kết nối.
- Tìm kiếm, lọc và sắp xếp.
- Chọn nhiều mục và thực hiện các thao tác được nhà cung cấp hỗ trợ.
- Phản hồi rõ ràng khi dữ liệu không thể truy cập.
- Bảo toàn ngữ cảnh tài liệu và vị trí xuất hiện khi thao tác.

4. DEEP Explorer

Trang duyệt và quản lý dữ liệu DEEP.

Yêu cầu chức năng:

- Quản lý vùng "Android/data" và "Android/obb".
- Điều hướng và xem nội dung thư mục.
- Hiển thị trạng thái cầu nối.
- Chọn nhiều mục và thao tác hàng loạt.
- Phản hồi rõ ràng khi cầu nối mất kết nối hoặc gặp lỗi.
- Không hiển thị thao tác thành công khi cầu nối chưa thực hiện được yêu cầu.

Nhóm B — Quản lý Media theo vùng

5. LOCAL Media

Trang quản lý nội dung đa phương tiện trong vùng LOCAL.

Yêu cầu chức năng:

- Quản lý ảnh, video và âm thanh.
- Phân loại theo album, thư mục và thời gian.
- Hiển thị dạng lưới.
- Chọn nhiều mục.
- Mở trình xem nội dung.
- Kết nối với Media Studio.

6. TERMUX Media

Trang quản lý nội dung đa phương tiện trong vùng TERMUX.

Yêu cầu chức năng:

- Quản lý Media trong phạm vi SAF được cấp.
- Phân loại nội dung theo loại và album khi dữ liệu nguồn hỗ trợ.
- Quản lý tài liệu và vị trí xuất hiện.
- Hiển thị trạng thái quyền, lỗi truy cập và tình trạng dữ liệu.
- Hỗ trợ xem và chuyển dữ liệu theo quyền hiện có.
- Không suy diễn khả năng thao tác vượt quá năng lực của nhà cung cấp tài liệu.

7. DEEP Media

Trang quản lý nội dung đa phương tiện trong vùng DEEP.

Yêu cầu chức năng:

- Quét ảnh, video và âm thanh trong vùng DEEP.
- Phân nhóm nội dung.
- Hiển thị hình thu nhỏ và thông tin nội dung.
- Xem nội dung.
- Chọn nhiều mục và chuyển dữ liệu.
- Phản ánh chính xác trạng thái quét và kết nối.

Ba trang Media phải có trải nghiệm riêng theo từng vùng, không đánh đồng cơ chế truy cập.

Nhóm C — Tìm kiếm và điều phối

8. Unified Search — Tìm kiếm thống nhất

Trung tâm tìm kiếm trên toàn bộ vùng dữ liệu.

Yêu cầu chức năng:

- Tìm kiếm trên LOCAL, TERMUX và DEEP.
- Tìm theo tên, loại dữ liệu, thông tin thuộc tính và nội dung.
- Hỗ trợ OCR, ASR và tìm kiếm ngữ nghĩa.
- Lọc theo vùng, loại dữ liệu và điều kiện tìm kiếm.
- Nhóm kết quả theo nguồn.
- Hiển thị nguồn gốc của từng kết quả.
- Mở đúng tài liệu và vị trí tương ứng.
- Chọn nhiều kết quả và chuyển dữ liệu.

9. Storage Analyzer — Phân tích lưu trữ

Trung tâm phân tích và tối ưu dung lượng.

Yêu cầu chức năng:

- Tổng quan dung lượng của ba vùng.
- Phân tích phân bố loại tệp.
- Tìm kiếm tệp có dung lượng lớn.
- Phát hiện dữ liệu rác và dữ liệu trùng lặp.
- Xem trước các thao tác dự kiến.
- Hỗ trợ tái tổ chức dữ liệu.
- Hỗ trợ hoàn tác đối với những thao tác có khả năng hoàn tác.
- Thao tác xóa phải có xem trước và xác nhận đúng phạm vi.
- Phân biệt dữ liệu chưa quét, quét chưa hoàn chỉnh và dữ liệu đã được phân tích đầy đủ.

10. Transfer Center — Trung tâm chuyển dữ liệu

Trung tâm điều phối hoạt động chuyển dữ liệu.

Yêu cầu chức năng:

- Chọn nguồn và đích.
- Hỗ trợ sao chép, cắt và di chuyển.
- Hỗ trợ nhiều mục trong một đợt chuyển.
- Hiển thị tiến độ từng mục và tổng tiến độ.
- Phân loại kết quả thành công, bỏ qua và lỗi.
- Hỗ trợ hủy tác vụ.
- Hỗ trợ thử lại có kiểm soát.
- Xem lịch sử và kết quả tác vụ.
- Bảo toàn ngữ nghĩa thao tác của từng vùng dữ liệu.
- Phản ánh chính xác kết quả từng mục, không che giấu lỗi riêng lẻ.

Nhóm D — Công cụ chuyên sâu

11. AI Hub

Trung tâm quản lý và khai thác năng lực AI.

Yêu cầu chức năng:

- Vision: hiểu nội dung hình ảnh.
- Audio: xử lý và nhận dạng âm thanh.
- Vector: quản lý dữ liệu biểu diễn và tìm kiếm ngữ nghĩa.
- Quản lý mô hình và mô hình đang hoạt động.
- Tải và quản lý mô hình.
- Quản lý thư mục mô hình.
- Cấu hình xử lý video.
- Cấu hình ngôn ngữ nhận dạng âm thanh.
- Theo dõi mức sử dụng RAM.
- Theo dõi tiến trình lập chỉ mục và xử lý nền.

12. Whitelist — Rổ trắng

Trung tâm bảo vệ và quản lý dữ liệu quan trọng.

Yêu cầu chức năng:

- Nhóm dữ liệu theo vùng.
- Đánh dấu dữ liệu quan trọng.
- Chọn nhiều mục.
- Loại trừ và khôi phục.
- Tìm kiếm và mở nguồn gốc dữ liệu.
- Hỗ trợ thao tác phù hợp với từng loại dữ liệu.

13. Archive — Quản lý tệp nén

Trung tâm quản lý dữ liệu lưu trữ nén.

Yêu cầu chức năng:

- Nén và giải nén.
- Duyệt nội dung tệp nén.
- Lựa chọn định dạng và mức nén.
- Hỗ trợ bảo vệ bằng mật khẩu AES-256.
- Xử lý xung đột tên và dữ liệu.
- Giải nén từng mục.
- Hiển thị tiến độ xử lý.
- Hỗ trợ hủy tác vụ.

14. Media Studio — Xưởng xử lý Media

Trung tâm xử lý nội dung đa phương tiện.

Yêu cầu chức năng:

- Image: xử lý hình ảnh.
- Audio: xử lý âm thanh.
- Video: xử lý video.
- Hỗ trợ đầu vào hàng loạt.
- Điều khiển cấu hình xử lý.
- Thiết lập chất lượng và định dạng đầu ra.
- Xem trước kết quả.
- Theo dõi tiến độ và kết quả xử lý.

15. Document Studio — Xưởng tài liệu

Trung tâm xem và xử lý tài liệu.

Yêu cầu chức năng:

- Xem và chỉnh sửa tài liệu theo định dạng được hỗ trợ.
- Theo dõi trạng thái lưu.
- Tìm kiếm và thay thế nội dung.
- Điều hướng trang PDF.
- Hỗ trợ tài liệu Office và văn bản theo năng lực xử lý tương ứng.
- Phản ánh rõ trạng thái lưu thành công hoặc thất bại.

16. Web Runner — Trình chạy nội dung web

Môi trường mở và thử nghiệm nội dung web.

Yêu cầu chức năng:

- Mở địa chỉ web hoặc tệp ZIP cục bộ.
- Hiển thị nội dung bằng WebView.
- Tải lại trang.
- Theo dõi trạng thái tải.
- Hiển thị nhật ký Console.
- Lọc lỗi.
- Hỗ trợ thử nghiệm JavaScript.

17. QR Drop — Trao đổi dữ liệu bằng QR

Trung tâm trao đổi dữ liệu qua mã QR và mạng cục bộ.

Yêu cầu chức năng:

- Quản lý trạng thái máy chủ.
- Tạo và hiển thị mã QR.
- Hiển thị địa chỉ kết nối và mã PIN.
- Quản lý thiết bị nhận.
- Chọn mạng kết nối.
- Quản lý hàng đợi tải lên và tải xuống.
- Theo dõi tiến độ và trạng thái trao đổi.

18. Permissions & Connections — Quyền và kết nối

Trung tâm kiểm soát quyền truy cập và kết nối.

Yêu cầu chức năng:

- Quản lý quyền truy cập lưu trữ Android.
- Quản lý quyền SAF của TERMUX.
- Quản lý quyền RUN_COMMAND và cấu hình allow-external-apps.
- Hiển thị trạng thái Deep Bridge.
- Kiểm tra và làm mới trạng thái.
- Hướng dẫn xử lý lỗi quyền và kết nối.

5. Kiến trúc điều hướng

Thanh điều hướng chính gồm đúng năm tab:

1. Trang chủ
2. Duyệt
3. Media
4. Chuyển
5. Công cụ

Quy tắc điều hướng

- Chỉ năm tab trên xuất hiện ở thanh điều hướng cấp cao nhất.
- Không đưa toàn bộ 18 trang lên thanh điều hướng dưới.
- Các trang con được truy cập từ tab chức năng tương ứng.
- Thanh tìm kiếm luôn hiện diện trong Header.
- Explorer và Media phải cho phép chọn vùng LOCAL, TERMUX hoặc DEEP.
- Trong mỗi trang Media, nhãn danh mục hiện tại là nút mở bộ chọn danh mục; cho phép chuyển trực tiếp giữa Ảnh, Video, Âm thanh, Tài liệu và APK trong cùng vùng dữ liệu.
- Điều hướng phải bảo toàn ngữ cảnh cần thiết.
- Trạng thái thao tác đang diễn ra không bị mất ngoài ý muốn.
- Người dùng phải nhận biết rõ vị trí hiện tại và đường quay lại.

6. Đặc tả UI/UX xuyên suốt

6.1. Nguyên tắc bố cục

- Mỗi trang tập trung vào một nhiệm vụ chính.
- Chức năng được phân nhóm rõ ràng.
- Thứ bậc thị giác nhất quán.
- Loại bỏ nội dung trùng lặp và thành phần không phục vụ thao tác.
- Ưu tiên bố cục gọn, dễ đọc và dễ thao tác trên màn hình điện thoại.
- Hướng dẫn xuất hiện đúng vị trí người dùng cần.
- Thành phần dùng chung có hành vi và cách trình bày thống nhất.
- Không để yếu tố trang trí lấn át nội dung và hành động chính.

6.2. Trạng thái giao diện

Mọi trang có liên quan phải biểu diễn chính xác các trạng thái:

- Đang tải.
- Đang kiểm tra.
- Đang xử lý.
- Có dữ liệu.
- Không có dữ liệu.
- Lỗi.
- Thiếu quyền.
- Mất kết nối.
- Hoàn thành.
- Hoàn thành một phần.
- Đã hủy.

Quy định:

- Không hiển thị thành công khi thao tác thực tế thất bại.
- Không dùng dữ liệu giả hoặc nội dung giữ chỗ để tạo cảm giác tính năng đã hoàn thành.
- Phân biệt rõ không có dữ liệu với chưa thể truy cập hoặc chưa quét hoàn chỉnh.
- Trạng thái phải phản ánh đúng kết quả thực tế của nguồn dữ liệu và tác vụ.

6.3. Hành động và phản hồi

- Nút và thành phần tương tác phải thể hiện đúng hành động.
- Hành động nguy hiểm phải có xác nhận phù hợp.
- Thao tác hàng loạt phải hiển thị rõ phạm vi.
- Kết quả phải được phân loại theo từng mục.
- Lỗi phải giải thích nguyên nhân bằng ngôn ngữ người dùng hiểu được.
- Hành động có thể hoàn tác phải thể hiện rõ khả năng và giới hạn hoàn tác.
- Phản hồi phải tương ứng với kết quả thực tế, không chỉ với việc yêu cầu đã được gửi đi.

6.4. Tiêu chuẩn chất lượng

Mỗi trang và mỗi tính năng phải đồng thời đáp ứng đầy đủ năm tiêu chí:

1. Nhanh: phản hồi và xử lý nhanh.
2. Chính xác: kết quả và thao tác đúng dữ liệu, đúng ngữ nghĩa.
3. Mượt: luồng thao tác liền mạch, không gây gián đoạn bất hợp lý.
4. Thông minh: hiểu đúng ngữ cảnh và xử lý phù hợp.
5. Chất lượng cao: hoàn thiện, ổn định và đáng tin cậy.

Năm tiêu chí là yêu cầu đồng thời đối với từng tính năng, không phải các điểm số có thể bù trừ giữa những tính năng khác nhau.

Không nghiệm thu tính năng chỉ dựa trên việc màn hình xuất hiện hoặc ứng dụng mở được.

7. Nhận diện thị giác — Cosmic Black

7.1. Định vị thẩm mỹ

Cosmic Black định vị Local FM là một công cụ kỹ thuật cao cấp, tối giản và hiện đại, lấy cảm hứng từ không gian vũ trụ.

7.2. Phân bổ màu định hướng

- 85% — Nền và bề mặt: đen sâu, đen không gian và xám than.
- 15% — Màu nhấn: xanh lá và vàng ánh kim.

Tỷ lệ trên là định hướng tổng thể cho hệ thống giao diện, không phải tỷ lệ bắt buộc của từng thành phần riêng lẻ.

7.3. Quy tắc sử dụng màu

- Màu nền chiếm ưu thế.
- Màu nhấn có ý nghĩa và không sử dụng tràn lan.
- Không sử dụng màu chỉ để trang trí.
- Vai trò màu sắc nhất quán trên toàn ứng dụng.
- Trạng thái quan trọng phải có chữ hoặc biểu tượng đi kèm, không phụ thuộc riêng vào màu.
- Ưu tiên độ tương phản, khả năng đọc và nhận diện thao tác.
- Không hy sinh tính dễ dùng để đổi lấy hiệu ứng thị giác.
- Các thành phần cùng chức năng phải giữ ngôn ngữ thị giác thống nhất.

8. Ngôn ngữ giao diện

Tiếng Việt thuần là ngôn ngữ hiển thị bắt buộc trên toàn bộ ứng dụng.

Phạm vi áp dụng:

- Tên trang và chức năng.
- Tiêu đề, nhãn và nút.
- Mô tả và hướng dẫn.
- Trạng thái và thông báo.
- Nội dung lỗi.
- Hộp thoại xác nhận.
- Tiến trình và kết quả.

Quy tắc diễn đạt

- Ngắn gọn, trực tiếp và dễ hiểu.
- Sử dụng từ quen thuộc, đúng ngữ cảnh.
- Thống nhất cách gọi trên toàn ứng dụng.
- Không hiển thị thuật ngữ kỹ thuật nội bộ nếu có thể diễn đạt rõ nghĩa bằng tiếng Việt.
- Hướng dẫn đặt gần vị trí thao tác.
- Không sử dụng cách diễn đạt pha trộn Việt–Anh tùy tiện.

Tên API, class, biến, schema, enum và định danh kỹ thuật có thể giữ tiếng Anh trong tầng kỹ thuật. Những định danh này không được trở thành ngôn ngữ hiển thị mặc định cho người dùng.

9. Nguyên tắc an toàn và độ tin cậy

- Mọi thao tác phải tôn trọng quyền truy cập của vùng dữ liệu.
- Không đánh đồng ba vùng thành một hệ thống tệp duy nhất.
- Không suy diễn vị trí dữ liệu từ định danh không mang ngữ nghĩa đường dẫn.
- Không xóa hoặc di chuyển dữ liệu khi chưa xác định đúng phạm vi và khả năng thực hiện.
- Phân biệt thao tác trên tài liệu với thao tác trên một vị trí xuất hiện của tài liệu.
- Thao tác nguy hiểm phải có xem trước và xác nhận phù hợp.
- Lỗi ở một mục không được che giấu kết quả của các mục khác.
- AI không được tự ý vượt quyền truy cập hoặc thay đổi dữ liệu gốc.
- Dữ liệu do AI tạo ra không thay thế dữ liệu gốc.
- Các tính năng cốt lõi phải hoạt động độc lập với AI.
- Trạng thái quyền, kết nối và kết quả thao tác phải phản ánh trung thực.
- Không đánh đổi tính toàn vẹn dữ liệu để lấy tốc độ hoặc sự thuận tiện.

10. Định nghĩa hoàn thành sản phẩm

Local FM chỉ được xem là hoàn thiện khi đáp ứng đầy đủ các điều kiện:

1. Có đủ 18 trang chức năng theo cấu trúc sản phẩm.
2. Năm tab điều hướng hoạt động thống nhất.
3. Ba vùng dữ liệu được phân biệt đúng về cơ chế truy cập và quyền hạn.
4. Mỗi trang có chức năng thực chất, không phải màn hình giữ chỗ.
5. Các luồng dữ liệu và thao tác hoạt động chính xác.
6. Trạng thái, lỗi và kết quả được phản ánh trung thực.
7. UI/UX thống nhất theo nhận diện Cosmic Black.
8. Nội dung hiển thị sử dụng tiếng Việt thuần.
9. Mỗi tính năng đáp ứng đồng thời năm tiêu chí chất lượng.
10. Có kiểm thử và bằng chứng nghiệm thu phù hợp cho từng phạm vi chức năng.

Việc hoàn thành giao diện, biên dịch thành công hoặc mở được ứng dụng không tự động chứng minh toàn bộ sản phẩm đã hoàn thiện.

11. Đích đến sản phẩm

Local FM phải trở thành một trung tâm quản lý dữ liệu Android thống nhất, mạnh về năng lực xử lý, rõ ràng về trải nghiệm, chính xác về dữ liệu và đáng tin cậy trong mọi thao tác.

Sự thống nhất phải thể hiện ở trải nghiệm và khả năng phối hợp chức năng; tính độc lập về cơ chế truy cập, quyền hạn và ngữ nghĩa của từng vùng dữ liệu luôn được bảo toàn.