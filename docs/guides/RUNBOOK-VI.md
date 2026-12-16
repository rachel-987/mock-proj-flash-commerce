# FlashCommerce --- Runbook

Hướng dẫn khởi động, kiểm thử, demo nghiệp vụ, performance testing, JVM profiling và Chaos Engineering trên Windows với IntelliJ IDEA và PowerShell.

> Giả định: vừa mở máy tính và project FlashCommerce, chưa chạy Spring Boot hoặc Payment Gateway. Tất cả lệnh chạy tại root project (thư mục chứa `pom.xml`). Chỉ thực hiện các bài kiểm thử ghi dữ liệu và gây lỗi trên môi trường local.

## Step 0 — Chuẩn bị và setup lần đầu

### 1.1. Công cụ cần có

| Công cụ | Yêu cầu |
|---|---|
| JDK | 21 trở lên; JDK 24 là môi trường đã dùng để kiểm thử. Có `java`, `javac` và `JAVA_HOME` phù hợp. |
| Docker Desktop | Đang chạy, chế độ Linux containers, có Docker Compose. |
| Git | Clone repository được chủ project cung cấp. |
| Python 3 | Chạy mock Payment Gateway và Pact. Lệnh `python` có trong PATH. |
| PowerShell | Windows PowerShell 5.1. |
| Maven | Không cần cài riêng, sử dụng `mvnw.cmd`. |
| k6 | Cần cho Performance và Profiling. |
| jcmd, jfr | Có trong JDK, dùng cho JVM Profiling. |

Lần đầu cần Internet để Maven tải dependencies và Docker tải images. Clone repository và mở PowerShell tại thư mục chứa `pom.xml`. Mọi lệnh trong hướng dẫn chạy từ thư mục này. Không dùng database production hay database đang được người khác sử dụng.

```powershell
java -version
javac -version
python --version
docker info
docker compose version
.\mvnw.cmd -v
# Công cụ tùy chọn cho benchmark / profiling:
k6 version
jcmd -l
jfr --help
```

Nếu bị Execution Policy chặn, kiểm tra nội dung script trước. Nếu chính sách máy cho phép, dùng `Set-ExecutionPolicy -Scope Process -ExecutionPolicy RemoteSigned` trong terminal hiện tại. Không cần thay đổi chính sách toàn máy.

### 1.2. Tạo database riêng, không cần DB của tác giả

Docker Compose tạo PostgreSQL, Redis, Kafka và volumes độc lập trên máy mentor. PostgreSQL tự tạo database/user khi khởi tạo volume trống; Hibernate với `ddl-auto: update` trong source đã gửi sẽ tạo/cập nhật bảng khi app hoặc integration tests kết nối. Các tests và smoke test tự tạo fixtures. Không cần dump SQL, copy volumes hay khôi phục raw report.

```powershell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
Get-Content .env.example
Get-Content src/main/resources/application.yaml
# Chỉ xem trên máy local; kết quả có thể chứa mật khẩu.
docker compose config
```

Đối chiếu **cấu hình Compose đã resolve** với bảng sau:

| Thành phần | Cấu hình cần khớp |
|---|---|
| PostgreSQL | Container `product-postgres`; port host `5433` → container `5432`; database `flashcommerce`; user `app`; password khớp Spring Boot. |
| Redis | Container `flashcommerce-redis`; port `6379` → `6379`; DB index 0; source hiện tại không cấu hình Redis authentication. |
| Kafka | Container `flash-commerce-kafka`; broker và advertised listener truy cập được từ host tại `localhost:9092`; CLI `/opt/kafka/bin/kafka-topics.sh`; single broker, replication factor 1. |
| Toxiproxy (tùy chọn) | Container `flashcommerce-toxiproxy`; port host 8474 và 15433; PostgreSQL upstream `host.docker.internal:5433`. |
| Payment Gateway | Port host 8089, chạy bằng Python. |
| Spring Boot | Port host 8080. |

Trong môi trường container PostgreSQL, đảm bảo `POSTGRES_DB=flashcommerce`, `POSTGRES_USER=app` và `POSTGRES_PASSWORD` trùng mật khẩu cấu hình trong Spring Boot. Snapshot source đã gửi dùng mật khẩu local development `app123`. Có thể dùng giá trị này cho demo cô lập hoặc chủ động đổi đồng bộ cả hai phía; không dùng làm mật khẩu production. Không commit `.env`.

**Chú ý:** `.env` của Docker Compose dùng để nội suy Compose, không tự động truyền biến vào Java/Maven chạy trên Windows. Nếu đổi mật khẩu, đặt `$env:SPRING_DATASOURCE_PASSWORD` bằng mật khẩu mới trong từng terminal chạy Maven hoặc Java (kể cả performance), hoặc cập nhật cấu hình Spring local tương ứng. Không đổi database name, username, tên containers hay ports nếu chưa sửa các script đang phụ thuộc vào chúng.

JDBC URL hiện tại: `jdbc:postgresql://127.0.0.1:5433/flashcommerce`. Profile `test` kế thừa datasource này. Script chạy app thường đặt URL tường minh; `-PostgresProxy` chuyển cổng sang 15433. Đổi biến POSTGRES trong `.env` không tự đổi password hay tạo lại database trên volume đã khởi tạo. Không xóa volume cũ để sửa lỗi credentials.

### 1.3. Khởi động infrastructure

Máy mới chưa có các container theo tên ở trên:

```powershell
docker compose config --quiet
if ($LASTEXITCODE -ne 0) { throw 'Invalid Compose configuration' }
.\scripts\start-infrastructure.ps1 -FreshCompose
```

Máy đã có infrastructure đang sử dụng (như máy tác giả):

```powershell
.\scripts\start-infrastructure.ps1
```

Không chạy `-FreshCompose` trên stack cũ. Không chạy `docker compose down -v`. Nếu Compose không tạo đúng các tên/ports ở bảng trên, sửa cấu hình local trước khi tiếp tục. Bản `compose.yml` và `.env.example` mới nhất chưa được cung cấp để xác minh, vì vậy chưa thể cam kết fresh setup đã được kiểm thử. Bản Compose cũ không được dùng làm căn cứ cho cấu hình unified hiện tại.

### 1.4. Kiểm tra DB và các services thực tế

```powershell
docker ps
docker exec product-postgres pg_isready -U app -d flashcommerce
docker exec -it product-postgres psql -h 127.0.0.1 -U app -d flashcommerce -W -c "SELECT current_database(), current_user;"
docker exec flashcommerce-redis redis-cli ping
docker exec flash-commerce-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
.\acceptance\00-check-environment.ps1
```

Nhập mật khẩu local khi psql yêu cầu. Kỳ vọng database `flashcommerce`, user `app`, Redis `PONG`, Kafka CLI chạy thành công (broker mới có thể chưa có topic). `pg_isready` chỉ kiểm tra readiness, không chứng minh xác thực thành công; lệnh SQL và integration tests mới xác nhận login. TCP PASS cũng chưa đủ chứng minh app kết nối được.

Với broker mới, tạo trước Saga topics để không phụ thuộc auto-create (source hiện tại tắt Kafka admin auto-create):

```powershell
foreach ($topic in @('flashcommerce.payment.saga.events.v1','flashcommerce.payment.saga.events.v1.DLT')) {
    docker exec flash-commerce-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --create --if-not-exists --topic $topic --partitions 3 --replication-factor 1
    if ($LASTEXITCODE -ne 0) { throw "Topic creation failed: $topic" }
}
```

CE-04 cũng tạo hai topics này. Embedded Kafka tests tự quản lý topics test. Nếu dùng profile khác, kiểm tra tên topic tương ứng trong YAML.


Nếu đã có infrastructure, dùng Step 2 bên dưới. Không chạy lại FreshCompose.

## Tổng quan

  Giai đoạn   Steps    Nội dung
  ----------- -------- ---------------------
  1           1--3     Infrastructure
  2           4--9     Acceptance Testing
  3           10--14   Business Demo
  4           15--17   Baseline Performance & Profiling
  5           18--21   Tuned JVM & Flash Sale
  6           22--26   Chaos Engineering
  7           27       Shutdown

## Giai đoạn 1 --- Khởi động hệ thống

### Step 1 --- Khởi động Docker Desktop

Mở Docker Desktop, đợi Docker Engine chạy rồi kiểm tra:

``` powershell
docker ps
```

### Step 2 --- Khởi động Infrastructure

``` powershell
.\scripts\start-infrastructure.ps1
```

Script sẽ sử dụng lại các containers hiện tại theo quy trình đã cung cấp.

  Service        Port
  ------------ ------
  PostgreSQL     5433
  Redis          6379
  Kafka          9092

Nếu chạy trên máy hoàn toàn mới và chưa thực hiện setup ở Step 0, cấu hình `.env` như Step 0, sau đó sử dụng:

``` powershell
.\scripts\start-infrastructure.ps1 -FreshCompose
```

### Step 3 --- Kiểm tra môi trường

``` powershell
.\acceptance\00-check-environment.ps1
```

Nếu PASS thì chuyển sang giai đoạn tiếp theo. Nếu FAIL, xử lý lỗi trước khi tiếp tục.

## Giai đoạn 2 --- Kiểm thử các công nghệ đã học

Chưa cần chạy Spring Boot application. Các tests sẽ tự khởi tạo Spring Context khi cần.

### Step 4 --- Clean Architecture

``` powershell
.\acceptance\01-architecture.ps1
```

### Step 5 --- Advanced Locking

``` powershell
.\acceptance\02-locking.ps1
```

### Step 6 --- Redis & Caching

``` powershell
.\acceptance\03-caching.ps1
```

### Step 7 --- Saga & Kafka

``` powershell
.\acceptance\04-saga.ps1
```

### Step 8 --- Resilience Patterns

``` powershell
.\acceptance\05-resilience.ps1
```

### Step 9 --- Pact Contract Testing

``` powershell
.\acceptance\06-contract.ps1
```

### Cách chạy thay thế

Thay vì chạy từng step, có thể chạy nhanh cả nhóm:

``` powershell
.\acceptance\run-all.ps1 -Mode Quick
```

Hoặc nghiệm thu toàn bộ Maven tests và Pact:

``` powershell
.\acceptance\run-all.ps1 -Mode Full
```

Không cần chạy cả ba cách vì sẽ bị trùng tests. Quick có 7 stage; Full có environment, full-regression và contract. Cả hai không chạy runtime smoke, performance, chaos hoặc profiling. Kiểm tra `$LASTEXITCODE` ngay sau runner.

## Giai đoạn 3 --- Chạy ứng dụng và demo nghiệp vụ

Mở ba terminal PowerShell riêng biệt tại root project.

  Terminal   Vai trò
  ---------- -----------------------------
  1          Payment Gateway
  2          Spring Boot application
  3          Test scripts và experiments

### Step 10 --- Payment Gateway (Terminal 1)

``` powershell
.\scripts\start-gateway.ps1
```

Port 8089. Giữ terminal này chạy.

### Step 11 --- Spring Boot (Terminal 2)

``` powershell
.\scripts\start-app.ps1 -Build
```

Port 8080. Profile `saga,resilience`. Giữ terminal này chạy và đợi ứng dụng sẵn sàng.

### Step 12 --- Smoke Test (Terminal 3)

``` powershell
.\scripts\smoke-test.ps1 -ConfirmLocalWrite
```

Tự động tạo dữ liệu và kiểm tra luồng nghiệp vụ:

``` text
Create Product
    ↓
Initialize Inventory
    ↓
Create & Publish Flash Sale
    ↓
Create Order
    ↓
Reserve Stock
    ↓
Process Payment
    ↓
Transactional Outbox → Kafka
    ↓
Saga Consumer
    ↓
Order PAID
    ↓
Verify Inventory & Flash Sale
```

### Step 13 --- Mở Swagger

Truy cập [Swagger UI](http://localhost:8080/swagger-ui/index.html) để kiểm tra API hoặc demo thủ công.

### Step 14 --- Export OpenAPI (Terminal 3)

``` powershell
.\scripts\export-openapi.ps1
```

Đến đây hoàn thành quy trình chạy và kiểm thử nghiệp vụ thông thường.

## Giai đoạn 4 --- Performance Testing

### Step 15 --- Chuyển sang chế độ Performance (Terminal 2)

Dừng Spring Boot bằng `Ctrl+C`. Giữ nguyên Docker và Payment Gateway.

``` powershell
$env:SERVER_TOMCAT_ACCEPT_COUNT = '2000'
.\performance\start-app.ps1 -Mode baseline
```

Đợi application sẵn sàng trước khi chạy load test.

### Step 16 — Baseline read (Terminal 3)

```powershell
.\acceptance\07-performance.ps1 -Mode read -Vus 100 -Duration 60s -ConfirmLocalWrite
```

Ghi lại UUID sản phẩm từ output. Không dùng `-RawCsv`.

### Step 17 — Baseline profiling (Terminal 3)

```powershell
$ProductId = [guid](Read-Host "Enter baseline product UUID")
.\acceptance\09-profiling.ps1 -Mode baseline -Vus 100 -Seconds 60 -ProductId $ProductId -ConfirmLocalWrite
```

## Giai đoạn 5 — Tuned JVM và Flash Sale

### Step 18 — Restart JVM (Terminal 2)

Dừng baseline bằng Ctrl+C. Chạy:

```powershell
$env:SERVER_TOMCAT_ACCEPT_COUNT = '2000'
.\performance\start-app.ps1 -Mode tuned
```

Để so sánh read/profiling chỉ theo heap, đặt cùng accept-count ở baseline (Step 15) và tuned. Giữ cùng máy, workload và warm-up.

### Step 19 — Tuned read (Terminal 3)

```powershell
.\acceptance\07-performance.ps1 -Mode read -Vus 100 -Duration 60s -ProductId $ProductId -ConfirmLocalWrite
```

### Step 20 — Tuned profiling (Terminal 3)

```powershell
.\acceptance\09-profiling.ps1 -Mode tuned -Vus 100 -Seconds 60 -ProductId $ProductId -ConfirmLocalWrite
```

`-Mode` của profiling chỉ là label; JVM phải chạy đúng mode. CPU/allocation flame graphs không chứng minh memory leak. Dùng `-KeepRecording` nếu cần giữ JFR.

### Step 21 — Flash Sale load test (Terminal 3)

```powershell
.\acceptance\07-performance.ps1 -Mode flash -Vus 20 -Quota 5 -ConfirmLocalWrite
```

Chỉ khi smoke load PASS mới chạy tải lớn:

```powershell
.\acceptance\07-performance.ps1 -Mode flash -Vus 1000,5000 -Quota 50 -ConfirmLocalWrite
```

Kỳ vọng quota 5 hoặc 50 được reserve đúng, không overselling, không system error. HTTP 409 hết quota là business rejection. PASS không chứng minh SLA production; 5000 VUs không phải 5000 RPS. Không dùng raw CSV.

## Giai đoạn 6 --- Chaos Engineering

> Chỉ chạy trên môi trường local. Mỗi lần chuyển cấu hình application, dừng application cũ bằng `Ctrl+C` trước, đợi application mới sẵn sàng rồi chạy experiment. Không cần dừng toàn bộ Docker containers. Kiểm tra dependency đã phục hồi sau mỗi experiment.

### Step 22 --- Redis Outage

**Terminal 2 --- Application**

``` powershell
.\scripts\start-app.ps1 -Profiles saga,resilience
```

**Terminal 3 --- Experiment**

``` powershell
.\acceptance\08-chaos.ps1 -Scenario Redis -ConfirmLocalFault
```

Kiểm tra cache fail-open và khả năng phục hồi Redis.

### Step 23 --- Payment Gateway Outage

**Terminal 2 --- Restart application**

``` powershell
.\scripts\start-app.ps1 -Profiles resilience
```

**Terminal 3 --- Experiment**

``` powershell
.\acceptance\08-chaos.ps1 -Scenario Gateway -ConfirmLocalFault
```

Kiểm tra Circuit Breaker, fallback và recovery.

### Step 24 --- Database Latency

**Terminal 3 --- Setup Toxiproxy**

Nếu Compose hiện tại có profile `chaos` cấu hình proxy đúng, trên stack mới có thể dùng `docker compose --profile chaos up -d` sau khi kiểm tra cấu hình. Máy đã có proxy thì dùng lại. Nếu chưa có container và hai cổng 8474/15433 còn trống, tạo riêng proxy:

```powershell
docker run -d --name flashcommerce-toxiproxy -p 127.0.0.1:8474:8474 -p 127.0.0.1:15433:15433 ghcr.io/shopify/toxiproxy:2.13.0 -host=0.0.0.0
.\chaos\setup-toxiproxy.ps1
```

Nếu container đã tồn tại nhưng dừng, dùng `docker start flashcommerce-toxiproxy` thay lệnh `docker run`. Script setup chỉ tạo cấu hình proxy, không tự tạo container proxy PostgreSQL. Kiểm tra mapping trước khi inject lỗi. Không cần Toxiproxy cho Maven tests thông thường.

Nếu proxy đã sẵn sàng, chỉ cần:

``` powershell
.\chaos\setup-toxiproxy.ps1
```

**Terminal 2 --- Restart application**

``` powershell
.\scripts\start-app.ps1 -PostgresProxy
```

**Terminal 3 --- Experiment**

``` powershell
.\acceptance\08-chaos.ps1 -Scenario Database -ConfirmLocalFault
```

Kiểm tra network latency, database disconnection và recovery.

### Step 25 --- Kafka Outage

**Terminal 2 --- Restart application**

``` powershell
.\scripts\start-app.ps1 -Profiles saga,resilience
```

**Terminal 3 --- Experiment**

``` powershell
.\acceptance\08-chaos.ps1 -Scenario Kafka -ConfirmLocalFault
```

Kiểm tra Transactional Outbox, event delivery và Saga eventual consistency.

### Step 26 --- System Recovery (Terminal 3)

``` powershell
.\acceptance\08-chaos.ps1 -Scenario Recovery
```

Kiểm tra lại PostgreSQL, Redis, Kafka, Payment Gateway, Toxiproxy và application sau Chaos Engineering. Sau khi Recovery PASS, kiểm tra giao dịch mới:

```powershell
.\scripts\smoke-test.ps1 -ConfirmLocalWrite
```

## Giai đoạn 7 --- Kết thúc

### Step 27 --- Dừng application và Gateway

Nhấn `Ctrl+C` tại Terminal 2 và Terminal 1.

Docker containers có thể giữ nguyên để lần sau mở project không cần khởi tạo lại database. Không xóa volumes nếu muốn giữ dữ liệu.

## Quick Start --- Chạy ứng dụng hằng ngày

Không cần thực hiện cả 27 steps. Mở Docker Desktop rồi chạy ba lệnh sau tại các terminal tương ứng:

**Infrastructure (chạy trước, đợi hoàn thành):**

``` powershell
.\scripts\start-infrastructure.ps1
```

**Terminal 1 --- Payment Gateway:**

``` powershell
.\scripts\start-gateway.ps1
```

**Terminal 2 --- Spring Boot:**

``` powershell
.\scripts\start-app.ps1 -Build
```

Mở [Swagger UI](http://localhost:8080/swagger-ui/index.html) sau khi application sẵn sàng.

------------------------------------------------------------------------

## Step 28 — Quản lý evidence (tùy chọn)

Dừng app, gateway, tests và recordings trước. Xem trước, sau đó chọn archive hoặc xóa:

```powershell
.\scripts\clean-evidence.ps1
.\scripts\clean-evidence.ps1 -Apply -Archive
```

Nếu không cần giữ kết quả, thay lệnh thứ hai bằng ` .\scripts\clean-evidence.ps1 -Apply`. Không chạy cả hai. Có thể chạy cleanup trước Step 1 nếu không cần evidence cũ. `-IncludeBuild` xóa cả target, cần build lại. Cleanup không xóa DB, Docker hay Git history.

## 7. Kết quả và file cần giữ

Mỗi invocation sinh thư mục riêng `acceptance/results/<timestamp-id>/<stage>/`. Runner tạo `acceptance-summary.md`, `.json`; Maven tạo `maven.txt`/`pact.txt`, `test-counts.json`; runtime stages tạo JSON, SVG và `stage-result.json` tương ứng. Không đọc số liệu cũ để tự báo PASS.

Bổ sung các ignore rules dưới đây nếu chưa có (không ghi đè toàn bộ `.gitignore`):

```gitignore
/acceptance/results/
/diagnostics/
/target/
/docs/evidence/
*.jfr
*.hprof
/.env
```

Giữ source, tests, scripts, `.env.example`, Compose, README, hai hướng dẫn, Architecture Blueprint, Technical Report bắt buộc và evidence tổng hợp nhỏ nếu mentor yêu cầu. Nếu cần đưa biểu đồ chọn lọc lên Git, lưu ngoài thư mục evidence bị ignore hoặc thêm rule ngoại lệ phù hợp. Script không thay thế tài liệu giải thích kiến trúc/trade-offs. Không cần đưa raw CSV/JFR/logs lên Git. File lớn đã commit trước đó vẫn cần xử lý Git History riêng.

## 8. Xử lý lỗi thường gặp

| Hiện tượng | Cách xử lý |
|---|---|
| Thiếu container trên máy mới | Kiểm tra Compose rồi `-FreshCompose` nếu chưa có stack. |
| Database does not exist | Kiểm tra database `flashcommerce`, volume có được khởi tạo với cấu hình khác không. Không xóa volume tùy tiện. |
| Password authentication failed | Đối chiếu POSTGRES_PASSWORD và Spring datasource, kiểm tra bằng psql và integration tests. |
| Kafka không kết nối | Kiểm tra advertised listeners, port 9092 và CLI; provision đúng topics. |
| Port 8080 hoặc 8089 bị chiếm | Kiểm tra process, dừng app/gateway đúng terminal hoặc dùng lại gateway healthy. |
| Thiếu JAR | Build bằng `start-app.ps1 -Build` hoặc `mvnw.cmd '-DskipTests' package`. |
| PowerShell NativeCommandError / Netty / Mockito warning | Đọc stage result, Maven exit code và Surefire; warning không tự động là FAIL. |
| Tests skipped/missing | Kiểm tra log; không tính PASS. |
| Gateway còn lỗi sau Chaos | Đưa mock Gateway về SUCCESS trước khi smoke test. |
| Proxy còn toxic hoặc bị disable | Dọn demo toxic hoặc kiểm tra, khôi phục chính xác proxy bị ảnh hưởng trước khi chạy tiếp. |
| Thiếu k6/jcmd/jfr | Cài hoặc sửa PATH, chạy lại stage tương ứng. |

## Phạm vi xác minh

Runbook đối chiếu với các gói script Acceptance Complete, Bai18 Automation và Clean Evidence đã cung cấp. Chưa chạy lại trên Windows hoặc xác minh compose.yml/.env.example phiên bản cuối trên máy mới. Kiểm tra cấu hình thực tế trước khi nghiệm thu. Kết quả Quick đã cung cấp: 7/7 stage PASS; không suy diễn thành toàn bộ runtime tests PASS.
