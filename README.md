# P2P File Transfer

**Ứng dụng truyền tải tệp tin ngang hàng đa nền tảng bảo mật mã hóa đầu cuối**

Đồ án Cơ sở 4 — Trường Đại học Công nghệ Thông tin và Truyền thông Việt – Hàn (VKU)

![Java](https://img.shields.io/badge/Java-21-orange)
![Gradle](https://img.shields.io/badge/Gradle-9.2.1-02303A)
![Platform](https://img.shields.io/badge/Platform-Windows%20%7C%20Ubuntu%20Linux-blue)
![Security](https://img.shields.io/badge/Security-Mutual%20TLS%201.3%20%2B%20SHA--256-green)

---

## Trò chuyện bảo mật trên Desktop

Hai máy dùng bản hỗ trợ chat có thể nhắn tin hai chiều qua Direct LAN hoặc Relay, kể cả khi đang truyền tệp. Sau khi đối chiếu vân tay và xác minh TLS 1.3, mở **Trò chuyện**. Enter gửi, Shift + Enter xuống dòng. “Đã nhận” nghĩa là ứng dụng bên kia đã xác nhận, chưa cho biết người dùng đã đọc hay chưa.

Mỗi tin tối đa 16 KiB UTF-8. Lịch sử chỉ trong RAM, tối đa 500 tin và 1 MiB nội dung mỗi phiên. Kết thúc tệp sẽ đóng phiên. Phiên bản cũ và CLI tiếp tục truyền tệp mà không cần chat.

Xem [hướng dẫn demo](docs/DEMO.md), [giao thức](docs/SPEC.md), [API](docs/CORE_API.md) và [giới hạn bảo mật](docs/SECURITY.md).

## Thông tin đồ án

- **Trường:** Trường Đại học Công nghệ Thông tin và Truyền thông Việt – Hàn (VKU) — Đại học Đà Nẵng
- **Khoa:** Khoa Khoa học máy tính
- **Tên đề tài:** Xây dựng ứng dụng truyền tải tệp tin ngang hàng đa nền tảng bảo mật mã hóa đầu cuối
- **Sinh viên thực hiện:**
  - Đoàn Thanh Huy — Lớp `24SE1`
  - Nguyễn Thành Nhân — Lớp `24SE2`
- **Giảng viên hướng dẫn:** ThS. Đỗ Công Đức

---

## Tài liệu nộp đồ án

Báo cáo cập nhật gồm thiết kế Secure P2P Chat, sơ đồ triển khai trên VMware và kết quả thử truyền tệp đồng thời với nhắn tin.

| Tài liệu | Định dạng | Đường dẫn |
| --- | --- | --- |
| **Báo cáo Đồ án Cơ sở 4** | DOCX | [Xem trên GitHub](submission/Bao_cao_Do_an_Co_so_4_P2P_File_Transfer.docx) · [Tải báo cáo](https://raw.githubusercontent.com/Hermess1309/doan4/main/submission/Bao_cao_Do_an_Co_so_4_P2P_File_Transfer.docx) |
| **Slide bảo vệ đồ án** | PPTX | [Xem trên GitHub](submission/Bao_ve_Do_an_Co_so_4_P2P_File_Transfer.pptx) · [Tải PowerPoint](https://raw.githubusercontent.com/Hermess1309/doan4/main/submission/Bao_ve_Do_an_Co_so_4_P2P_File_Transfer.pptx) |
| **Mã nguồn** | Java 21 (6 module Gradle) | [Xem repository](https://github.com/Hermess1309/doan4) |
| **Hướng dẫn cài đặt & chạy** | Markdown | [Xem hướng dẫn](#hướng-dẫn-cài-đặt-và-chạy) · [Demo Direct LAN](docs/DEMO.md) · [Demo Relay](docs/RELAY.md) |
| **Bản phát hành** | Build / Distribution | Chưa phát hành trên GitHub Releases *(hỗ trợ build từ mã nguồn bằng Gradle Wrapper và đóng gói `installDist` / `jpackage`)* |

---

## Giới thiệu đề tài

**P2P File Transfer** là ứng dụng desktop đa nền tảng (Java 21, Java Swing + FlatLaf) hỗ trợ truyền tệp và trò chuyện bảo mật giữa **Windows** và **Ubuntu Linux** qua kết nối **Direct LAN** hoặc **Relay Server**. Hệ thống sử dụng **Mutual TLS 1.3** để bảo mật đầu cuối đường truyền, **SHA-256 Fingerprint Pinning** đối chiếu qua kênh độc lập để xác minh danh tính hai thiết bị, và kiểm tra mã băm **SHA-256** để đảm bảo toàn vẹn tệp tin tại đích.

---

## Chức năng chính

- **Trò chuyện bảo mật:** Gửi văn bản hai chiều trên cùng phiên TLS 1.3 khi truyền tệp. Mã ghép nối Relay chỉ giúp tìm phiên. Hai bên vẫn phải đối chiếu vân tay chứng chỉ.

- **Kết nối Direct LAN:** Thiết lập kết nối TCP trực tiếp giữa hai thiết bị trong cùng mạng nội bộ theo địa chỉ IP và cổng.
- **Kết nối Relay Server (P2R1):** Ghép nối hai peer qua kết nối outbound tới Relay Server khi không thể kết nối trực tiếp.
- **Tạo và nhập mã ghép nối (Pairing Code):** Sinh mã ngắn hạn 12 ký tự dùng một lần, có thời hạn sống (TTL), giới hạn phiên và rate-limit.
- **Xác minh danh tính bằng Fingerprint:** Hiển thị và sao chép nhanh chuỗi SHA-256 DER fingerprint cục bộ để đối chiếu qua kênh độc lập trước khi bắt tay TLS.
- **Mã hóa đầu cuối Mutual TLS 1.3:** Xác thực chứng chỉ X.509 tự ký hai chiều với `PinnedTrustManager`; từ chối hoàn toàn kết nối khi lệch fingerprint (không trust-all, không mật mã tự chế).
- **Gửi và nhận tệp tin (Streaming):** Truyền tệp đơn theo khối (chunk ≤ 64 KiB) với bộ nhớ giới hạn.
- **Phê duyệt nhận tệp (Accept / Reject):** Bên nhận xem trước tên, dung lượng, mã SHA-256 của tệp đề nghị và chủ động chấp nhận hoặc từ chối.
- **Theo dõi tiến độ:** Hiển thị trạng thái phiên, tiến độ phần trăm, dung lượng đã truyền và kết quả theo thời gian thực trên giao diện Desktop.
- **Kiểm tra toàn vẹn SHA-256:** Băm tệp nguồn trước khi gửi, băm lại tệp tạm trên đĩa ở đầu nhận trước khi công bố và gửi bản tin xác nhận hoàn tất.
- **Chống ghi đè (No-Overwrite):** Công bố tệp đích không ghi đè tệp đã tồn tại và tự dọn dẹp tệp tạm nếu xảy ra lỗi hoặc hủy giữa chừng.
- **Hủy kết nối & thu hồi tài nguyên:** Hủy phiên chờ, hủy truyền đang chạy, ngắt kết nối an toàn theo cơ chế kiểm soát thế hệ phiên (`generation`) tránh callback cũ.
- **Xử lý lỗi và kết nối lại:** Phân tách rõ trạng thái lỗi xác thực, lỗi mạng, từ chối tệp và cho phép thiết lập phiên mới sạch sẽ.
- **Hỗ trợ đa nền tảng:** Đã kiểm thử trên Windows 11 và Ubuntu 24.04.5 LTS; bảo vệ kho danh tính PKCS#12 theo cơ chế fail-closed (POSIX `0700`/`0600` trên Linux và kiểm tra ACL trên Windows).

---

## Công nghệ sử dụng

- **Ngôn ngữ & Runtime:** Java 21 (Virtual Threads, `CompletableFuture`, `FileChannel`, JSSE)
- **Giao diện Desktop:** Java Swing + FlatLaf 3.5.4 (giao diện sáng/tối)
- **Mạng & Giao thức:** TCP Socket (`Socket` / `ServerSocket`), giao thức đóng khung nhị phân nội bộ và định tuyến Relay `P2R1`
- **Bảo mật & Toàn vẹn:** Mutual TLS 1.3, X.509 / PKCS#12 (`keytool`), SHA-256 Fingerprint Pinning, SHA-256 File Integrity
- **Build & Đóng gói:** Gradle 9.2.1 Multi-module (Gradle Wrapper), Spotless, `installDist`, `jpackage`
- **Kiểm thử & CI/CD:** JUnit 5, GitHub Actions (`windows-latest`, `ubuntu-latest`), VMware Workstation (mạng ảo VMnet8)

---

## Kiến trúc hệ thống

Hệ thống hỗ trợ hai mô hình kết nối cùng dùng chung tầng xử lý truyền tệp và chính sách bảo mật ở `core`:

- **Direct LAN:** `Peer A ↔ Peer B`
- **Relay Server:** `Peer A ↔ Relay Server ↔ Peer B`

```mermaid
flowchart LR
    subgraph Direct["Chế độ 1: Direct LAN"]
        DA["Peer A (Windows / Ubuntu)"] <-->|"TCP + Mutual TLS 1.3 (E2E)"| DB["Peer B (Windows / Ubuntu)"]
    end

    subgraph Relay["Chế độ 2: Relay Server"]
        RA["Peer A"] <-->|"TCP Outbound"| RS["Relay Server (P2R1 — Chuyển tiếp byte mù)"]
        RS <-->|"TCP Outbound"| RB["Peer B"]
        RA -.->|"Đường hầm Mutual TLS 1.3 đầu cuối"| RB
    end
```

Trong cả hai chế độ, phiên **Mutual TLS 1.3** được thiết lập trực tiếp đầu cuối giữa hai peer sau khi đối chiếu fingerprint qua kênh độc lập. Ở chế độ Relay, máy chủ trung gian chỉ xử lý bản tin định tuyến `P2R1` để ghép nối hai socket, sau đó chuyển tiếp byte mù và **không** sở hữu khóa để giải mã dữ liệu ứng dụng được bảo vệ bằng TLS 1.3.

### Cấu trúc 6 module Gradle

| Module | Trách nhiệm | Phụ thuộc nội bộ |
| --- | --- | --- |
| `protocol` | Định nghĩa khung bản tin (frame), thông điệp truyền tệp, tin nhắn và ACK, giao thức định tuyến `P2R1`, encoder/decoder có giới hạn kích thước | Không |
| `crypto` | Quản lý danh tính PKCS#12, kiểm tra chính sách chứng chỉ X.509, JSSE Mutual TLS 1.3 và SHA-256 fingerprint pinning | Không |
| `core` | Điều phối phiên kết nối (`PeerNode`, `PeerListener`, `TransferSession`), điều phối tin nhắn và truyền tệp theo luồng, kiểm tra SHA-256 và công bố chống ghi đè | `protocol`, `crypto` |
| `relay` | Máy chủ chuyển tiếp (`RelayServer`), máy khách định tuyến (`RelayClient`), quản lý mã ghép nối có TTL, quota và rate-limit | `protocol` |
| `cli` | Giao diện dòng lệnh (`fingerprint`, `send`, `receive`, `relay-server`, `relay-send`, `relay-receive`) phục vụ kiểm thử và vận hành Relay | `core`, `relay` |
| `desktop` | Ứng dụng đồ họa Java Swing + FlatLaf tích hợp `core` và `relay` qua `RealCoreApiAdapter` (tách biệt hoàn toàn khỏi EDT) | `core`, `relay` |

Các phụ thuộc giữa module nội bộ là một chiều; `core` không import Swing/AWT và `protocol` không phụ thuộc tầng giao diện.

---

## Hình ảnh ứng dụng

> Các ảnh chụp dưới đây được ghi nhận trực tiếp từ bản ứng dụng Windows Desktop đóng gói bằng `jpackage` trong đợt thử truyền tệp.

| Màn hình Tổng quan | Quản lý Thiết bị & Kết nối (Direct LAN / Relay) |
| :---: | :---: |
| ![Màn hình Tổng quan](docs/images/desktop-dashboard.png) | ![Màn hình Thiết bị và Mạng](docs/images/desktop-devices-network.png) |

**Màn hình Bảo mật & Xác thực Vân tay SHA-256:**

![Màn hình Bảo mật vân tay](docs/images/desktop-security-fingerprint.png)

---

## Hướng dẫn cài đặt và chạy

### 1. Yêu cầu môi trường

- Cài đặt **JDK 21** đầy đủ (bao gồm công cụ `keytool`, ví dụ Eclipse Temurin 21 trên Windows hoặc `openjdk-21-jdk` trên Ubuntu Linux).
- Thiết lập biến môi trường `JAVA_HOME` trỏ tới thư mục JDK 21 và thêm `JAVA_HOME/bin` vào `PATH`.
- Không cần cài đặt Gradle thủ công; dự án sử dụng sẵn **Gradle Wrapper (`9.2.1`)**.

### 2. Clone repository

```bash
git clone https://github.com/Hermess1309/doan4.git
cd doan4
```

### 3. Build và chạy trên Windows (PowerShell)

```powershell
java -version
.\gradlew.bat --version
.\gradlew.bat --no-daemon --console=plain clean spotlessCheck build
.\gradlew.bat --no-daemon :desktop:installDist :cli:installDist
```

Khởi chạy ứng dụng sau khi đóng gói `installDist`:

```powershell
# Khởi chạy ứng dụng Desktop GUI (Swing + FlatLaf)
.\desktop\build\install\desktop\bin\desktop.bat

# Smoke test khởi tạo & giải phóng cửa sổ chính
.\desktop\build\install\desktop\bin\desktop.bat --smoke-test

# Xem danh sách lệnh CLI (Direct & Relay)
.\cli\build\install\cli\bin\cli.bat --help

# Khởi chạy Relay Server trên cổng 52000
.\cli\build\install\cli\bin\cli.bat relay-server --host 0.0.0.0 --port 52000
```

### 4. Build và chạy trên Ubuntu Linux

```sh
java -version
chmod +x gradlew
./gradlew --version
./gradlew --no-daemon --console=plain clean spotlessCheck build
./gradlew --no-daemon :desktop:installDist :cli:installDist
```

Khởi chạy ứng dụng sau khi đóng gói `installDist`:

```sh
# Khởi chạy ứng dụng Desktop GUI (Swing + FlatLaf)
./desktop/build/install/desktop/bin/desktop

# Smoke test khởi tạo & giải phóng cửa sổ chính
./desktop/build/install/desktop/bin/desktop --smoke-test

# Xem danh sách lệnh CLI (Direct & Relay)
./cli/build/install/cli/bin/cli --help

# Khởi chạy Relay Server trên cổng 52000
./cli/build/install/cli/bin/cli relay-server --host 0.0.0.0 --port 52000
```

> **Lưu ý:** Sử dụng bản launcher từ `:cli:installDist` / `:desktop:installDist` thay vì `gradlew :cli:run` khi cần tương tác bàn phím/nhập mật khẩu. Báo cáo kiểm thử JUnit sau khi build nằm tại `<module>/build/reports/tests/test/index.html`.

---

## Hướng dẫn sử dụng

1. Mở ứng dụng **P2P File Transfer** trên hai thiết bị (Windows và/hoặc Ubuntu Linux).
2. Vào mục **Thiết bị & Mạng**, chọn chế độ **Kết nối trực tiếp LAN** hoặc **Kết nối qua Relay Server**.
3. Thiết lập kết nối:
   - **Direct LAN:** Nhập địa chỉ IP và cổng lắng nghe của máy nhận rồi nhấn **Kết nối LAN**.
   - **Relay:** Nhập địa chỉ/cổng Relay Server; bên nhận bấm **Tạo mã ghép nối** (12 ký tự) và gửi cho bên gửi nhập để **Kết nối bằng mã**.
4. Vào mục **Bảo mật vân tay**, dùng nút **Sao chép mã vân tay** và đối chiếu chuỗi SHA-256 qua kênh độc lập (trao đổi trực tiếp, gọi thoại...), sau đó nhập vân tay đối tác để bắt tay **Mutual TLS 1.3** tới trạng thái `SECURE_READY`.
5. Tại mục **Tổng quan**, bên gửi chọn tệp tin cục bộ và nhấn **Bắt đầu gửi tệp tin**.
6. Bên nhận kiểm tra tên tệp, dung lượng, mã SHA-256 trong hộp thoại đề nghị, chọn chấp nhận và vị trí lưu mới (hoặc từ chối).
7. Theo dõi ở **Tiến trình truyền**. Trong lúc truyền, mở **Trò chuyện** để gửi tin nhắn. Khi phiên kết thúc, lịch sử hội thoại được xóa.
8. Khi hoàn tất, hệ thống xác nhận khớp mã **SHA-256** trên đĩa và công bố tệp đích không ghi đè.

---

## Kết quả kiểm thử

Kết quả dưới đây ghi nhận bản tích hợp Secure P2P Chat (mã nguồn `1e10ef4`, PR #12). Xem chương 3 của [báo cáo](submission/Bao_cao_Do_an_Co_so_4_P2P_File_Transfer.docx) để đối chiếu từng phép thử.

Windows 11 và Ubuntu 24.04.5 LTS chạy trên cùng một máy vật lý qua VMware NAT (VMnet8). Trong đợt thử chat, Relay CLI chạy trên Ubuntu trong JVM thứ ba. Nhóm chưa triển khai VPS hoặc thử giữa hai mạng Internet độc lập.

| Hạng mục kiểm thử | Môi trường / Phạm vi | Kết quả |
| --- | --- | --- |
| **Automated Unit & Integration Tests (Windows)** | Windows 11 Local (`clean spotlessCheck build`, 6 module) | **243 PASS / 0 FAIL / 3 SKIP** *(tổng 246 ca)* |
| **Automated Unit & Integration Tests (Ubuntu)** | Ubuntu 24.04.5 LTS VM (`clean spotlessCheck build`, 6 module) | **242 PASS / 0 FAIL / 4 SKIP** *(tổng 246 ca)* |
| Direct LAN | Windows → Ubuntu và Ubuntu → Windows, mỗi lượt 128 MiB | **PASS** · SHA-256 hai đầu khớp |
| Relay nội bộ | Hai chiều qua Relay trên Ubuntu, mỗi lượt 128 MiB | **PASS** · SHA-256 hai đầu khớp |
| Chat trong lúc truyền tệp | Cả hai ứng dụng nhận ACK trước khi truyền xong ở cả 4 lượt Direct và Relay | **PASS** |
| Xác thực và ngắt kết nối | Sai vân tay khóa gửi. Ngắt giữa chừng không công bố tệp dở | **PASS** |
| **Public Internet Relay (VPS công cộng)** | Hai mạng Internet độc lập qua VPS có IPv4 công cộng | **NOT TESTED** *(chưa có hạ tầng VPS công cộng)* |

> Các ca `SKIP` trên từng hệ điều hành là các ca kiểm thử đặc thù nền tảng (ví dụ kiểm tra quyền POSIX chỉ chạy trên Linux, kiểm tra symlink/ACL đặc thù Windows, và ca streaming 1 GiB tùy chọn) nên không tính vào số ca `PASS`.

---

## Hạn chế và hướng phát triển

### Hạn chế hiện tại

- **Public Internet Relay:** Chưa nghiệm thu trên hạ tầng VPS có IPv4 công cộng với hai mạng NAT độc lập ngoài Internet.
- **Resume / Pause:** Chưa triển khai cơ chế tiếp tục truyền tệp bị gián đoạn (checkpoint/offset).
- **LAN Auto-Discovery:** Chưa tự động phát hiện thiết bị trong mạng LAN; người dùng cần nhập IP/cổng thủ công.
- **Phạm vi truyền tải:** Mỗi phiên hiện truyền một tệp đơn; chưa hỗ trợ hàng đợi nhiều tệp hoặc truyền thư mục.
- **Nền tảng & Tải lớn:** Chưa kiểm thử trên macOS và chưa thực hiện kiểm thử hiệu năng/tải lớn với nhiều phiên đồng thời.
- **Phạm vi bảo mật:** Cơ chế pinning bảo vệ kênh truyền trước tấn công trung gian (MITM) khi đối chiếu fingerprint đúng kênh độc lập, nhưng không bảo vệ máy đầu cuối đã bị xâm nhập hoặc dữ liệu trước/sau khi lưu trên đĩa.

### Hướng phát triển

- Nghiệm thu triển khai Relay Server trên VPS công cộng có giám sát và giới hạn tài nguyên thực tế.
- Bổ sung cơ chế Resume có xác thực offset/checkpoint và kiểm tra toàn vẹn từng đoạn.
- Bổ sung LAN discovery an toàn (vẫn giữ bước xác minh fingerprint bắt buộc) và hỗ trợ truyền nhiều tệp/thư mục.
- Mở rộng đo đạc hiệu năng băng thông, tải nhiều phiên đồng thời và cải thiện quản lý khóa bằng cơ chế bảo vệ hệ điều hành.

---

## Tài liệu kỹ thuật trong dự án

- [Đặc tả hệ thống & bảo mật (`docs/SPEC.md`)](docs/SPEC.md)
- [Public API tầng `core` (`docs/CORE_API.md`)](docs/CORE_API.md)
- [Thiết kế bảo mật & danh tính (`docs/SECURITY.md`)](docs/SECURITY.md)
- [Hướng dẫn demo Direct LAN (`docs/DEMO.md`)](docs/DEMO.md)
- [Kiến trúc, demo & giới hạn Relay (`docs/RELAY.md`)](docs/RELAY.md)
- [Đặc tả giao diện Desktop (`docs/UI_SPEC.md`)](docs/UI_SPEC.md)
- [Quyết định kiến trúc (`docs/DECISIONS.md`)](docs/DECISIONS.md)
- [Nhật ký công việc & bằng chứng (`docs/TASKS.md`)](docs/TASKS.md)
