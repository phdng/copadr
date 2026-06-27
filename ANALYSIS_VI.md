# Phân tích cơ chế giả mạo thông tin hệ thống của COPG và các giải pháp cho Telephony

Tài liệu này phân tích cách module COPG (một Zygisk module) can thiệp vào tầng Java để giả mạo thông tin thiết bị mà không cần sử dụng Xposed Framework. Đồng thời, tài liệu giải thích lý do tại sao phương pháp này không áp dụng được cho lớp `Telephony` và đề xuất các giải pháp thay thế.

## 1. Cơ chế can thiệp Java (JNI Reflection) của COPG

Thay vì sử dụng kỹ thuật Method Hooking (móc nối hàm) can thiệp vào máy ảo ART như Xposed, COPG sử dụng **JNI (Java Native Interface)** kết hợp với cơ chế tiêm mã của **Zygisk** để sửa đổi trực tiếp dữ liệu trong bộ nhớ.

### Cơ chế hoạt động:
1. **Tiêm mã qua Zygisk:** Zygisk cho phép chạy mã C/C++ (Native) vào mọi ứng dụng Android tại thời điểm ứng dụng vừa được fork (tách) ra từ tiến trình Zygote. COPG sử dụng hàm `preAppSpecialize` trong lớp `COPGModule` (kế thừa `zygisk::ModuleBase`) để thực thi mã trước khi ứng dụng bắt đầu khởi tạo môi trường Java.
2. **Tìm lớp và trường tĩnh qua JNI:**
   Trong hàm `ensureBuildClass()`, module lấy môi trường `JNIEnv` để tìm các lớp chứa thông tin thiết bị:
   ```cpp
   jclass localBuild = env->FindClass("android/os/Build");
   modelField = env->GetStaticFieldID(buildClass, "MODEL", "Ljava/lang/String;");
   brandField = env->GetStaticFieldID(buildClass, "BRAND", "Ljava/lang/String;");
   ```
3. **Ghi đè giá trị tĩnh (Static Fields):**
   Tiếp theo, trong hàm `spoofDevice()`, module sử dụng hàm `SetStaticObjectField` của JNI để thay thế trực tiếp các giá trị chuỗi (String) của các trường này bằng thông tin giả mạo:
   ```cpp
   jstring js = env->NewStringUTF(value.c_str());
   env->SetStaticObjectField(buildClass, field, js);
   ```
**Kết luận:** Phương pháp này hiệu quả với `android.os.Build` vì các thông tin thiết bị (Model, Brand, Device) đều được lưu trữ dưới dạng **biến tĩnh (static fields)** và được khởi tạo một lần duy nhất. Việc ghi đè giá trị này sẽ thay đổi những gì ứng dụng nhìn thấy khi truy xuất các thuộc tính tĩnh.

## 2. Cơ chế can thiệp Native (GOT Hook) của COPG

Một số ứng dụng không dùng Java API mà gọi trực tiếp các hàm C/C++ để đọc thuộc tính hệ thống. Do đó, việc ghi đè biến tĩnh trong Java là không đủ. COPG giải quyết vấn đề này bằng kỹ thuật **GOT Hook (Global Offset Table Hooking)**.

### Cơ chế hoạt động:
1. **Quét thư viện động (.so):** Khi module xác định một ứng dụng cần GOT hook, tiến trình Companion (chạy bằng quyền root) sẽ quét các thư viện `.so` của ứng dụng đó (`got_scan:`).
2. **Tìm địa chỉ GOT (ELF Parsing):**
   Hàm `findGotOffset` thực hiện phân tích tệp nhị phân ELF (bằng cách đọc các headers như `Elf64_Ehdr`, `Elf64_Shdr`, `Elf64_Phdr`). Nó tìm kiếm bảng GOT (`.got` / `.got.plt`) hoặc các relocation tables (`.rela.plt`, `.rela.dyn`) để lấy vị trí con trỏ của các hàm mục tiêu.
   Các hàm bị nhắm mục tiêu là các hàm cung cấp thông tin hệ thống của Android libc (`bionic`):
   - `__system_property_get`
   - `__system_property_read_callback`
   - `__system_property_find`
   - `__system_property_read`
3. **Tráo đổi con trỏ (Hooking):**
   Bên trong tiến trình ứng dụng (hàm `applyGotHook`), module tính toán địa chỉ thực tế của hàm mục tiêu trên bộ nhớ: `got = e.load_base + e.got_offset`.
   Nó cấp quyền ghi (thông qua `mprotect`) và ghi đè con trỏ gốc bằng địa chỉ của hàm giả mạo (`hooked_prop_get`, `hooked_read_cb`...).
4. **Xử lý giá trị trả về:**
   Trong hàm giả mạo (ví dụ `hooked_prop_get`), module kiểm tra xem tên thuộc tính (property name, ví dụ `ro.product.model`) có nằm trong danh sách cần fake hay không. Nếu có, nó trả về chuỗi giả mạo. Nếu không, nó gọi lại hàm gốc (original function).

## 3. Lý do thất bại đối với lớp Telephony

Mặc dù giải pháp ghi đè tĩnh (Static Field Overriding) của COPG hoạt động rất tốt với `android.os.Build`, nó hoàn toàn vô dụng đối với việc giả mạo thông tin phần cứng mạng như IMEI, IMSI, số điện thoại nằm trong `TelephonyManager`.

### Sự khác biệt cốt lõi: Biến tĩnh (Static Fields) vs Dịch vụ IPC (Binder Calls)
- **`android.os.Build`**: Các thông tin như `MODEL` và `BRAND` được nạp sẵn dưới dạng biến toàn cục ngay từ đầu trong cùng bộ nhớ với ứng dụng. Chỉ cần sửa con trỏ bộ nhớ (bằng JNI `SetStaticObjectField`), mọi truy xuất từ ứng dụng sẽ trả về giá trị đã sửa.
- **`TelephonyManager`**: Các thông tin như IMEI không được lưu trong biến tĩnh. Khi một ứng dụng gọi `telephonyManager.getDeviceId()` (hoặc `getImei()`), quá trình sau sẽ xảy ra:
  1. Ứng dụng gọi hàm `getDeviceId()` (Method Call).
  2. Lớp `TelephonyManager` chuyển yêu cầu này thành một gói tin Parcel.
  3. Gói tin này được gửi qua giao thức **Binder (IPC - Inter-Process Communication)** tới một tiến trình khác của hệ thống, đó là tiến trình `telephony_service` (chạy bởi tiến trình `system_server`).
  4. `telephony_service` kiểm tra quyền (Permission) của ứng dụng, nói chuyện với phần cứng (Modem/RIL) và gửi kết quả (IMEI thật) trả về cho ứng dụng.

**Nguyên nhân thất bại:**
Phương pháp của COPG không có cơ chế **Method Hooking**. Nó không thể chặn lời gọi hàm `getDeviceId()` hay chặn luồng dữ liệu Binder IPC. Việc sửa đổi một biến tĩnh không có tác dụng gì, vì quá trình lấy IMEI là một quy trình tương tác động (dynamic query) giữa tiến trình ứng dụng và tiến trình dịch vụ hệ thống.

## 4. Các giải pháp giả mạo Telephony mà không cần Xposed

Để vượt qua hạn chế này và giả mạo được các thông tin từ `TelephonyManager` trong một Zygisk module, chúng ta phải can thiệp vào một trong những bước truyền tải dữ liệu. Dưới đây là ba phương pháp khả thi không phụ thuộc vào Xposed Framework.

### Phương pháp 1: Java Service Proxy (Binder Hooking qua Reflection)
Khi ứng dụng lấy một dịch vụ hệ thống (như Telephony), nó sẽ tra cứu từ `ServiceManager`. Danh sách các dịch vụ này được lưu vào bộ nhớ đệm (cache) trong tiến trình Java của ứng dụng (trong mảng `sCache`).

- **Cơ chế:**
  Trong hàm `preAppSpecialize`, sử dụng JNI hoặc Java Reflection để tìm bộ nhớ đệm `sCache` của `android.os.ServiceManager`.
  Tạo ra một **Proxy Object** (sử dụng `java.lang.reflect.Proxy`). Proxy Object này giả mạo giao diện (Interface) của dịch vụ Telephony (`ITelephony`).
  Thay thế con trỏ dịch vụ Telephony thật trong `sCache` bằng Proxy Object của bạn.
- **Hoạt động:** Khi ứng dụng gọi `getImei()`, lời gọi sẽ đi vào Proxy Object. Ở đây, bạn có thể kiểm tra tên hàm được gọi (chẳng hạn `getImeiForSlot`), nếu đúng thì trả về chuỗi IMEI giả, ngược lại gọi hàm gốc.
- **Ưu điểm:** Thuần túy Java, rất ổn định vì đây là API chuẩn của Java (Dynamic Proxy).
- **Nhược điểm:** Mã Java/JNI cần viết khá phức tạp để wrap và proxy IBinder/ITelephony đúng chuẩn. Dễ bị các cơ chế phát hiện chống gian lận kiểm tra kiểu lớp (Class Type Check).

### Phương pháp 2: Native Binder Hook (Hook libbinder.so)
Thay vì chặn ở Java, chúng ta chặn ở tầng C/C++ nơi các gói tin IPC (Parcel) được đóng gói và gửi đi qua Binder driver (`/dev/binder`).

- **Cơ chế:**
  Sử dụng Inline Hook (như thư viện Dobby) hoặc PLT/GOT Hook để móc nối vào các hàm của `libbinder.so` (ví dụ `IPCThreadState::transact` hoặc hàm C thấp hơn là `ioctl`).
- **Hoạt động:**
  Mọi giao tiếp IPC giữa ứng dụng và hệ thống (bao gồm cả xin IMEI) đều phải đi qua `transact`. Tại hàm giả mạo, bạn chặn gói tin, giải mã cấu trúc Parcel, kiểm tra mã Transaction Code (để xem có phải yêu cầu lấy IMEI hay không). Nếu đúng, bạn sửa đổi trực tiếp nội dung Parcel trả về.
- **Ưu điểm:** Cực kỳ mạnh mẽ, khó bị phát hiện từ Java. Giả mạo được toàn bộ dịch vụ IPC trong ứng dụng.
- **Nhược điểm:** Rất khó triển khai do cấu trúc Parcel thay đổi trên từng phiên bản Android. Cần am hiểu sâu về Binder IPC.

### Phương pháp 3: Tích hợp thư viện ART Hooking độc lập vào Zygisk
Xposed bản chất là một framework hooking bao gồm một Engine Hooking (trước đây là thay đổi framework.jar, sau này là tiêm thư viện ART hook như SandHook, Pine...). Mặc dù không cần **Xposed Framework (EdXposed/LSPosed)**, bạn có thể trực tiếp mang cái lõi "engine" đó vào module Zygisk của mình.

- **Cơ chế:**
  Biên dịch các thư viện hooking như **Pine**, **SandHook**, hoặc **YAHFA** (các thư viện open-source) trực tiếp vào module C++ Zygisk của bạn.
  Trong hàm `postAppSpecialize` (sau khi môi trường Java của ứng dụng đã khởi tạo xong), nạp (load) các thư viện này và thực hiện Hooking bằng C++/JNI.
- **Hoạt động:**
  Sử dụng JNI gọi thư viện Pine/SandHook để hook trực tiếp vào Method `TelephonyManager.getImei()`. Phương thức gốc trên máy ảo ART sẽ bị sửa đổi lệnh đầu tiên (trampoline) để nhảy tới mã giả mạo của bạn.
- **Ưu điểm:** Khả năng hook mạnh tương đương Xposed, API dễ sử dụng sau khi thiết lập xong (để hook các hàm trả về thông tin điện thoại).
- **Nhược điểm:** Kích thước module sẽ lớn hơn. Việc bảo trì thư viện ART Hooking cho các phiên bản Android mới (Android 14/15) có thể tốn kém nếu các dự án mã nguồn mở bị bỏ hoang.
