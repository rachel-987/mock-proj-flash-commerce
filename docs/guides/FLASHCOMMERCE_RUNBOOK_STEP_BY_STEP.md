# FlashCommerce — Step-by-Step Runbook

Chạy lần lượt các bước dưới đây bằng Windows PowerShell tại thư mục chứa `pom.xml`. Chỉ dùng môi trường local. Nếu một bước FAIL, dừng và xử lý trước khi tiếp tục. Các bước setup lần đầu không cần lặp lại nếu môi trường đã sẵn sàng.

## Giai đoạn 1 — Setup và Infrastructure

### Step 0 — Clone và kiểm tra công cụ (lần đầu)

Cài JDK 21 trở lên (môi trường đã dùng JDK 24), Docker Desktop, Git, Python 3, PowerShell 5.1 và k6 (cho performance). Maven Wrapper có sẵn. Mở Docker Desktop.

```powershell
 git clone https://github.com/rachel-987/mock-proj-flash-commerce.git
 cd mock-proj-flash-commerce
 java -version
 python --version
 docker version
 docker compose version
 .\mvnw.cmd -version
 k6 version
 jcmd -l
```

Nếu đã clone, chỉ mở root project, không clone lại. Nếu script bị chặn, sau khi kiểm tra nội dung và nếu chính sách máy cho phép: `Set-ExecutionPolicy -Scope Process RemoteSigned`.

### Step 1 — Cấu hình môi trường (lần đầu)

```powershell
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
docker compose config --quiet
Get-Content .env.example
Get-Content src/main/resources/application.yaml
```

Đối chiếu database `flashcommerce`, user `app`, mật khẩu PostgreSQL khớp Spring Boot, host port 5433; Redis 6379; Kafka 9092. Container phải có tên `product-postgres`, `flashcommerce-redis`, `flash-commerce-kafka`. Kafka advertised listener phải truy cập được từ Windows. `.env` không tự truyền vào Java/Maven; nếu đổi mật khẩu, đặt `SPRING_DATASOURCE_PASSWORD` tương ứng trong mỗi terminal chạy Java/Maven. Không commit `.env`. Hibernate tạo bảng khi app/tests khởi động; không cần DB dump. Không xóa volume cũ.

### Step 2 — Khởi động infrastructure

Máy đã có containers:

```powershell
.\scripts\start-infrastructure.ps1
```

Máy mới chưa có containers (chọn thay cho lệnh trên):

```powershell
.\scripts\start-infrastructure.ps1 -FreshCompose
```

### Step 3 — Kiểm tra DB, Redis, Kafka và môi trường

```powershell
docker ps
docker exec -it product-postgres psql -h 127.0.0.1 -U app -d flashcommerce -W -c "SELECT current_database(), current_user;"
docker exec flashcommerce-redis redis-cli ping
foreach ($topic in @('flashcommerce.payment.saga.events.v1','flashcommerce.payment.saga.events.v1.DLT')) {
    docker exec flash-commerce-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --create --if-not-exists --topic $topic --partitions 3 --replication-factor 1
    if ($LASTEXITCODE -ne 0) { throw "Topic creation failed: $topic" }
}
.\acceptance\00-check-environment.ps1
```

Kỳ vọng: SQL trả đúng database/user, Redis PONG, tạo topic thành công, environment PASS. Chưa cần chạy app/gateway.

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

### Step 21 — Flash Sale smoke load (Terminal 3)

```powershell
.\acceptance\07-performance.ps1 -Mode flash -Vus 20 -Quota 5 -ConfirmLocalWrite
```

### Step 22 — Flash Sale 1.000 và 5.000 VUs (Terminal 3)

Chỉ khi smoke load PASS mới chạy tải lớn:

```powershell
.\acceptance\07-performance.ps1 -Mode flash -Vus 1000,5000 -Quota 50 -ConfirmLocalWrite
```

Kỳ vọng quota 5 hoặc 50 được reserve đúng, không overselling, không system error. HTTP 409 hết quota là business rejection. PASS không chứng minh SLA production; 5000 VUs không phải 5000 RPS. Không dùng raw CSV.

## Giai đoạn 6 --- Chaos Engineering

> Chỉ chạy trên môi trường local. Mỗi lần chuyển cấu hình application, dừng application cũ bằng `Ctrl+C` trước, đợi application mới sẵn sàng rồi chạy experiment. Không cần dừng toàn bộ Docker containers. Kiểm tra dependency đã phục hồi sau mỗi experiment.

### Step 23 --- Redis Outage

**Terminal 2 --- Application**

``` powershell
.\scripts\start-app.ps1 -Profiles saga,resilience
```

**Terminal 3 --- Experiment**

``` powershell
.\acceptance\08-chaos.ps1 -Scenario Redis -ConfirmLocalFault
```

Kiểm tra cache fail-open và khả năng phục hồi Redis.

### Step 24 --- Payment Gateway Outage

**Terminal 2 --- Restart application**

``` powershell
.\scripts\start-app.ps1 -Profiles resilience
```

**Terminal 3 --- Experiment**

``` powershell
.\acceptance\08-chaos.ps1 -Scenario Gateway -ConfirmLocalFault
```

Kiểm tra Circuit Breaker, fallback và recovery.

### Step 25 --- Database Latency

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

### Step 26 --- Kafka Outage

**Terminal 2 --- Restart application**

``` powershell
.\scripts\start-app.ps1 -Profiles saga,resilience
```

**Terminal 3 --- Experiment**

``` powershell
.\acceptance\08-chaos.ps1 -Scenario Kafka -ConfirmLocalFault
```

Kiểm tra Transactional Outbox, event delivery và Saga eventual consistency.

### Step 27 --- System Recovery (Terminal 3)

``` powershell
.\acceptance\08-chaos.ps1 -Scenario Recovery
```

Kiểm tra lại PostgreSQL, Redis, Kafka, Payment Gateway, Toxiproxy và application sau Chaos Engineering. Sau khi Recovery PASS, kiểm tra giao dịch mới:

```powershell
.\scripts\smoke-test.ps1 -ConfirmLocalWrite
```

## Giai đoạn 7 --- Kết thúc

### Step 28 --- Dừng application và Gateway

Nhấn `Ctrl+C` tại Terminal 2 và Terminal 1.

Docker containers có thể giữ nguyên để lần sau mở project không cần khởi tạo lại database. Không xóa volumes nếu muốn giữ dữ liệu.

## Step 29 — Quản lý evidence (tùy chọn)

Dừng app, gateway, tests và recordings trước. Xem trước, sau đó chọn archive hoặc xóa:

```powershell
.\scripts\clean-evidence.ps1
.\scripts\clean-evidence.ps1 -Apply -Archive
```

Nếu không cần giữ kết quả, thay lệnh thứ hai bằng ` .\scripts\clean-evidence.ps1 -Apply`. Không chạy cả hai. Có thể chạy cleanup trước Step 1 nếu không cần evidence cũ. `-IncludeBuild` xóa cả target, cần build lại. Cleanup không xóa DB, Docker hay Git history.

## Quick Start — Chạy ứng dụng hằng ngày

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

Runbook đối chiếu với các gói script Acceptance Complete, Bai18 Automation và Clean Evidence đã cung cấp. Chưa chạy lại trên Windows hoặc xác minh compose.yml/.env.example phiên bản cuối trên máy mới. Kiểm tra cấu hình thực tế trước khi nghiệm thu. Kết quả acceptance đã cung cấp: 7/7 stage PASS; không suy diễn thành toàn bộ runtime tests PASS.
