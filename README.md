# BKSearch

Hệ thống thu thập dữ liệu từ `hust.edu.vn`, lưu dữ liệu gốc vào SQLite, xử lý và
lập chỉ mục trên OpenSearch, sau đó cung cấp API tìm kiếm và giao diện React.

## Yêu cầu

- JDK 21 trở lên
- Docker Desktop có Docker Compose
- Node.js/npm để chạy giao diện React
- Maven không cần cài riêng; dự án có Maven Wrapper

Các lệnh bên dưới dùng **PowerShell trên Windows**. Thay đường dẫn JDK nếu máy bạn
cài JDK ở vị trí khác. Nếu `java` chưa có trong `PATH`, khai báo biến này trong
mỗi cửa sổ PowerShell sẽ chạy lệnh Java:

```powershell
$JAVA = "D:\Java\jdk26\bin\java.exe"
```

## 1. Thiết lập và chạy toàn bộ lần đầu tiên

### 1.1. Khởi động hạ tầng

Mở PowerShell tại thư mục repo:

```powershell
cd deploy
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
docker compose up -d opensearch postgres dashboards
docker compose ps
```

OpenSearch phục vụ tại `http://localhost:9200`; PostgreSQL được ánh xạ ra cổng
`5433`. Docker Compose giữ dữ liệu trong volumes, nên các lần khởi động sau không
cần tạo lại hạ tầng. Embedding Service là tùy chọn; chỉ bật nếu cần tạo vector hoặc
dùng tìm kiếm vector/hybrid/rerank:

```powershell
docker compose up -d embedding
```

### 1.2. Build backend và tạo database raw

```powershell
cd java-lucene
.\mvnw.cmd -q -DskipTests package
& $JAVA -jar target\hust-search.jar initdb
```

Database SQLite được tạo tại `java-lucene\data\hust.db`.

### 1.3. Nạp dữ liệu ban đầu và chạy pipeline

Mặc định, sau khi crawl hoặc import dữ liệu, ứng dụng tự chạy pipeline cho các
tài liệu mới/cập nhật. Nếu muốn nạp dữ liệu trước rồi chạy pipeline một lần, đặt
`AUTO_PROCESS=0` trước các lệnh nạp và xóa biến sau đó.

Chọn một hoặc cả hai nguồn dữ liệu:

**Nguồn JSON/ZIP:**

```powershell
$env:AUTO_PROCESS = "0"
& $JAVA -jar target\hust-search.jar import-news data\hust-news\hust-news-v1.zip
```

Đường dẫn có thể truyền vào `import-news` là file JSON hoặc ZIP corpus khác.

**Nguồn crawler và tài liệu đính kèm:**

```powershell
$env:AUTO_PROCESS = "0"
& $JAVA -jar target\hust-search.jar crawl-mt 2500 3
& $JAVA -jar target\hust-search.jar ingest-files 0
```

`crawl-mt` thu thập trang web; `ingest-files 0` dùng Tika trích xuất nội dung từ
tất cả file đã phát hiện.

Chạy pipeline cho toàn bộ dữ liệu mới/cập nhật đang chờ:

```powershell
& $JAVA -jar target\hust-search.jar process-data http://localhost:9200 500
Remove-Item Env:\AUTO_PROCESS
```

Pipeline chuẩn hóa `{title, body}`, ghi dữ liệu vào các index `documents`,
`documents_vsm`, `documents_lm`, rồi chạy PageRank, phát hiện near-duplicate và
phân loại. Các index được tạo tự động khi có dữ liệu chờ xử lý.

## 2. Chạy backend và frontend để truy vấn

Dùng phần này ở những lần chạy tiếp theo khi OpenSearch đã có dữ liệu. Bước này
chỉ khởi động dịch vụ tìm kiếm và giao diện, không crawl hay chạy lại pipeline.

**Terminal 1 — hạ tầng** (bỏ qua nếu các container đã chạy):

```powershell
Set-Location D:\Projects\BKSearch\deploy
docker compose up -d opensearch postgres
```

**Terminal 2 — Java Query Service:**

```powershell
$JAVA = "D:\Java\jdk26\bin\java.exe"
Set-Location D:\Projects\BKSearch\java-lucene
& $JAVA -jar target\hust-search.jar serve-api 7070
```

Nếu vừa thay đổi mã Java và cần build lại, chạy `.\mvnw.cmd -q -DskipTests package`
trước khi khởi động Query Service.

**Terminal 3 — React frontend:**

```powershell
Set-Location D:\Projects\BKSearch\frontend
npm install
npm run dev
```

Mở `http://localhost:5173`. Frontend gọi Query Service tại `http://localhost:7070`.
Nếu muốn dùng vector/hybrid/rerank, khởi động `embedding` ở mục 1.1 và đặt biến
trong terminal chạy backend trước khi mở dịch vụ:

```powershell
$env:EMBED_URL = "http://localhost:8000"
& $JAVA -jar target\hust-search.jar serve-api 7070
```

## 3. Chạy lại phần crawl dữ liệu

Chạy trong thư mục `java-lucene`; database hiện có sẽ được giữ nguyên và dữ liệu
mới/cập nhật được upsert vào SQLite:

```powershell
$JAVA = "D:\Java\jdk26\bin\java.exe"
Set-Location D:\Projects\BKSearch\java-lucene
& $JAVA -jar target\hust-search.jar crawl-mt 2500 3
& $JAVA -jar target\hust-search.jar ingest-files 0
```

Hai lệnh trên tự chạy pipeline cho dữ liệu mới/cập nhật sau khi mỗi lệnh nạp xong.
Nếu muốn gom dữ liệu từ cả hai lệnh rồi xử lý một lần, đặt `$env:AUTO_PROCESS = "0"`
trước khi chạy chúng, sau đó dùng lệnh `process-data` ở mục 4 và xóa biến môi
trường. Các tham số `2500 3` lần lượt là giới hạn số trang và độ sâu crawl.

## 4. Chạy lại pipeline tạo chỉ mục và xử lý dữ liệu

Chạy lại pipeline cho các tài liệu mới/cập nhật còn pending:

```powershell
$JAVA = "D:\Java\jdk26\bin\java.exe"
Set-Location D:\Projects\BKSearch\java-lucene
& $JAVA -jar target\hust-search.jar process-data http://localhost:9200 500
```

Muốn chạy lại pipeline cho **toàn bộ dữ liệu gốc đang lưu trong SQLite**:

```powershell
& $JAVA -jar target\hust-search.jar process-data --all http://localhost:9200 500
```

`--all` có thể mất thời gian khi database lớn. Nếu cần tạo embedding trong quá trình
pipeline, khởi động Embedding Service và đặt `EMBED_URL` trước khi chạy:

```powershell
$env:EMBED_URL = "http://localhost:8000"
& $JAVA -jar target\hust-search.jar process-data --all http://localhost:9200 500
```
