# API core M3 và bàn giao Antigravity

Đây là API đã có thật trên feat/core-network sau M3. Không tạo interface P2pEngine có các phương thức chưa chạy. Tất cả public signature chỉ dùng kiểu core và JDK; desktop không cần import crypto/protocol hoặc đổi dependency.

Đã đọc CoreApiAdapter và đề xuất P2pEngine trong docs/UI_SPEC.md trên branch feat/desktop-ui (chỉ đọc, không sửa/merge). Đề xuất đó là hướng tích hợp, không phải API backend đã tồn tại. M3 dùng façade nhỏ để hoàn tất một file/connection và giữ thread/lifetime rõ ràng.

| Public API thực tế | Hành vi / quyền sở hữu |
| --- | --- |
| PeerNode.loadIdentity(Path, char[], String alias) | Blocking PKCS12 load; caller xóa password char[] trong finally |
| PeerNode.localFingerprint() | Full SHA-256 local, có thể hiển thị trước khi kết nối |
| PeerNode.connect(InetSocketAddress, int connectTimeoutMs, int ioTimeoutMs) | TCP connect, trả TransferSession PENDING_VERIFICATION; caller sở hữu |
| PeerNode.listen(InetSocketAddress, int acceptTimeoutMs, int ioTimeoutMs) | Trả PeerListener; port 0 cho phép OS cấp port |
| PeerListener.port(), accept(), close() | accept blocking, trả session server pending; đóng listener không đóng session đã accept |
| TransferSession.info() | SessionInfo snapshot: UUID, state, local/remote fingerprints, protocol, cipher |
| TransferSession.verify(UUID, String trustedFingerprint) | Blocking mutual TLS; pin đã đối chiếu độc lập trước handshake, trả snapshot VERIFIED hoặc đóng khi lỗi |
| TransferSession.send(Path, Consumer<TransferProgress>) | Hash nguồn, offer, chờ accept, stream chunk, chờ xác nhận receiver; trả TransferResult sau cùng |
| TransferSession.receiveOffer() | Blocking nhận/validate offer, trả FileOffer; chưa ghi file/chưa gửi ACCEPT |
| TransferSession.accept(UUID transferId, Path destinationFile, Consumer<TransferProgress>) | Một quyết định, nhận vào temp, verify/publish, ACK, trả kết quả |
| TransferSession.reject(UUID transferId) | Gửi REJECT, đóng; sender nhận TransferRejectedException |
| TransferSession.close() | Đóng TLS/transport; có thể gọi từ luồng khác để ngắt network I/O |
| FileOffer | transferId, fileName hiển thị, size, sha256; không chứa đường dẫn lưu tin cậy |
| TransferProgress | transferId, direction SEND/RECEIVE, state, bytesTransferred/totalBytes |
| TransferResult | Chỉ có kết quả thành công: ID, bytes, SHA-256, savedTo Optional (rỗng ở sender) |

Đường verify chỉ truyền tệp không có dispatcher riêng. Các thao tác blocking chạy trên worker của CLI/adapter; hai peer phải chạy accept/connect và verify đồng thời trên hai worker/process để handshake tiến triển. Dùng một worker operation/connection, một file duy nhất. send/accept/reject kết thúc connection; không tái dùng để gửi file thứ hai. Accept/reject tiêu thụ quyết định một lần; gọi trùng không tạo hai receiver. Caller luôn dùng try-with-resources và close khi bỏ offer/đóng UI.

## Mapping với hợp đồng UI đề xuất

| UI / đề xuất P2pEngine | Mapping M3 / thay đổi cần làm trong adapter |
| --- | --- |
| connectDirect(host, port) | Worker gọi node.connect; future trả session pending, giữ object theo session UUID |
| getSecurityInfo(sessionId) | Map session.info sang ViewModel; remoteFingerprint đang pending là Optional.empty |
| confirmFingerprintVerification boolean | Phải đổi thành thao tác async: worker gọi verify(UUID, fullPin), sau thành công mới map VERIFIED -> READY; không block EDT |
| Hộp thoại chỉ bật xác minh sau TLS/remote cert có sẵn | Không tương thích D004/M2: cần nhập full fingerprint lấy qua kênh độc lập trước handshake. Không điền một fingerprint “preview” giả để mở nút |
| offerFile trả transferId | Worker gọi send; callback HASHING/OFFERED cung cấp transferId sớm; send chỉ trả khi receiver ACK hoàn tất, không coi future gửi offer là future hoàn tất |
| onIncomingOffer | Worker phía nhận gọi receiveOffer, post DTO lên EDT, khi người dùng quyết định thì schedule accept/reject lên worker với UUID đúng session; không block EDT |
| acceptTransfer(id, directory) | M3 nhận destinationFile đầy đủ do người nhận chọn. Có thể gợi ý basename đã validate trong thư mục cục bộ nhưng phải xác nhận đường dẫn cuối, không truyền raw path từ peer |
| rejectTransfer(id, reason) | reject(id); reason chỉ hiển thị cục bộ, wire REJECT không gửi nội dung tùy ý |
| disconnect(sessionId) | close session và listener tương ứng, bỏ reference/map; không áp dụng trạng thái VERIFIED cũ cho session mới |
| cancelTransfer / resumeTransfer | M4 chưa có. close chỉ ngắt connection, không có resume/ack cancel hay hủy tức thời disk hashing; không bật nút như tính năng đã hoàn tất |
| connectRelay | M6 có RelayClient ở adapter CLI và PeerNode.attach; desktop adapter vẫn do Antigravity triển khai, không có stub báo thành công |
| Progress / completion | Callback trên worker, adapter SwingUtilities.invokeLater; chỉ state COMPLETED là thành công, không suy ra từ bytes == total |
| Error handling | IOException biểu thị network/protocol/storage/integrity failure; TransferRejectedException là user từ chối. Adapter chuyển sang FAILED/REJECTED, không cần import protocol/crypto |

Callback progress TRANSFERRING giới hạn khoảng 100 ms (vẫn phát 0 và mốc cuối); state khác phát ngay. bytes tăng đơn điệu trong một lần truyền. HASHING nguồn là bước đọc trước, bytesTransferred vẫn 0; VERIFYING và bytes == total chưa phải hoàn tất. File 0 byte có total=0, UI không chia cho 0. RuntimeException từ observer được cô lập, không làm sai kết quả truyền; callback không được thực hiện tác vụ blocking dài. Thông tin tốc độ/ETA do adapter tính từ byte delta và thời gian, không giả lập.

## Giới hạn thành công và lỗi mạng

Sender chỉ nhận TransferResult sau COMPLETE phản hồi có đúng ID/size/hash; receiver chỉ ACK sau file tạm đã hash lại và công bố thành tên đích. Nếu ACK mất sau publication, receiver có thể đã có file hợp lệ trong khi sender báo lỗi: không có exactly-once/distributed commit ở M3. Không tự retry/ghi đè/resume để che trạng thái không chắc chắn; người dùng kiểm tra file/SHA-256 rồi quyết định.

Phân công không đổi: Antigravity sửa desktop/UI_SPEC và adapter, Codex sửa core/backend. Tài liệu này thông báo API mới; chưa có RealCoreApiAdapter được nối trong branch Codex.

## M6 — handoff transport vào Core

PeerNode.TlsRole.CLIENT/SERVER và attach(Socket, TlsRole, int ioTimeoutMillis) nhận quyền sở hữu socket đã kết nối, kể cả khi tham số/prepare thất bại. Không giữ reference để đọc/ghi socket sau attach. Trả TransferSession PENDING_VERIFICATION; các phương thức info/verify/send/receiveOffer/accept/reject không đổi. Role TLS không dựa vào TCP initiator: receiver CREATE dùng SERVER, sender JOIN dùng CLIENT dù cả hai TCP outbound. Pin độc lập phải có trước handshake.

Core không phụ thuộc relay; CLI dùng RelayClient.create/awaitPair hoặc join rồi attach. Public socket API là boundary cho adapter tương lai, không thêm relay stub hoặc desktop dependency trong task này. Tất cả blocking I/O chạy worker, đóng pending ticket/session để từ chối/hủy, UUID verification chỉ đúng phiên. Xem RELAY.md về ownership, thời hạn, rate-limit, lệnh và giới hạn bảo mật. Không thay API M3 hiện có hoặc triển khai P2pEngine/Resume.

## Chat theo phiên

| API | Hợp đồng |
|---|---|
| `TransferSession.verifyWithChat(UUID, String)` | Thay cho verify ở cả hai đầu nếu muốn chat. Chạy trên worker. Giữ nguyên kiểm tra UUID, chứng chỉ, TLS 1.3 và pin trước khi tạo stream. |
| `TransferSession.chatSnapshot()` | Không đọc socket. Trả ChatSnapshot bất biến gồm available, received (tổng số đã nhận trong phiên) và entries. Khi không đàm phán chat, available luôn false. |
| `TransferSession.sendChat(String)` | Kiểm tra dữ liệu và xếp hàng cục bộ, trả UUID. Ném IOException nếu sai, đầy hoặc chưa sẵn sàng. Không chờ I/O mạng hoặc ACK. |
| `ChatSnapshot.Entry` | id, text, time cục bộ và status. Không log nội dung. Lưu snapshot ở phía gọi cũng giữ chuỗi trong RAM, nên giải phóng khi đổi phiên. |

PENDING là đã xếp hàng. SENT chỉ xuất hiện sau flush. DELIVERED cần ACK của đúng UUID do ứng dụng bên kia gửi. FAILED biểu thị mất kết nối trước xác nhận hoặc quá hạn ACK 15 giây. Không suy ra đối tác chưa nhận và không tự gửi lại. RECEIVED là tin đến. Khi đóng, Core đánh dấu tin chờ thất bại và ngừng nhận tin mới. UI bỏ lịch sử cùng phiên, không lưu xuống đĩa.

SessionDispatcher sở hữu luồng đọc TLS duy nhất, phân các frame chat, ACK và tệp. Worker tệp chờ tối đa 8 frame trong inbox. Worker chat dùng FIFO 64 frame gồm cả ACK, tối đa 32 tin cục bộ chưa xác nhận. Khóa công bằng bao quanh một lần ghi frame và flush, không bao quanh thao tác đọc, băm hoặc toàn bộ tệp. Nếu EOF theo sát COMPLETE hoặc REJECT, worker vẫn lấy được phản hồi đã đệm.

Lịch sử giữ tối đa 500 tin và 1 MiB nội dung UTF-8, ưu tiên giữ tin đang chờ. Tối đa 65.536 UUID tin mỗi phiên, tính cả tin đã bị loại khỏi lịch sử. Giới hạn bộ nhớ này không bao gồm chi phí đối tượng JVM. Không có hàng đợi riêng cho từng callback Swing.

## Tiếp tục truyền tệp

Adapter giữ một ResumeStore cho vòng đời ứng dụng và đóng nó khi thoát. Cả hai đầu dùng TransferSession.verifyWithResume để đàm phán p2p-chat/3 sau khi người dùng đối chiếu vân tay. Các API cũ vẫn dùng được với phiên không hỗ trợ Resume.

Bên gửi gọi send với ResumeStore để có thể nối lại sau khi mất phiên. Khi kết nối lại cùng peer, interruptedUploadSource cho biết tệp có thể thử nối lại. resume chạy trên worker và có thể bị từ chối nếu bên nhận không còn phần tệp tương ứng. Khi receiveOffer trả về resumeRequested, adapter dùng resumeDestination để tìm đúng đích người dùng đã chấp thuận và gọi accept với cùng ResumeStore. Nếu không khớp, từ chối offer. Xem SPEC.md về kiểm tra offset và SHA-256.
