# FlashCommerce --- Runbook

Hướng dẫn khởi động, kiểm thử, demo nghiệp vụ, performance testing, JVM profiling và Chaos Engineering trên Windows với IntelliJ IDEA và PowerShell.

> Giả định: vừa mở máy tính và project FlashCommerce, chưa chạy Spring Boot hoặc Payment Gateway. Tất cả lệnh chạy tại root project (thư mục chứa `pom.xml`). Chỉ thực hiện các bài kiểm thử ghi dữ liệu và gây lỗi trên môi trường local.

## Tổng quan

  Giai đoạn   Steps    Nội dung
  ----------- -------- ---------------------
  1           1--3     Infrastructure
  2           4--9     Acceptance Testing
  3           10--14   Business Demo
  4           15--18   Performance Testing
  5           19--21   JVM Profiling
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

Nếu chạy trên máy hoàn toàn mới, cấu hình `.env` đúng theo `compose.yml`, sau đó sử dụng:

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

Không cần chạy cả ba cách vì sẽ bị trùng tests.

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
.\performance\start-app.ps1 -Mode baseline
```

Đợi application sẵn sàng trước khi chạy load test.

### Step 16 --- Load Test thử với 20 VUs (Terminal 3)

``` powershell
.\acceptance\07-performance.ps1 -Mode flash -Vus 20 -Quota 5 -ConfirmLocalWrite
```

Kết quả nghiệp vụ mong đợi: 5 đơn thành công, 15 đơn bị từ chối do hết quota, không có lỗi hệ thống và không overselling (giả sử mỗi VU đặt đúng một đơn, mỗi đơn sử dụng một suất quota).

### Step 17 --- Load Test 1000 và 5000 VUs (Terminal 3)

``` powershell
.\acceptance\07-performance.ps1 -ConfirmLocalWrite
```

Script dự kiến thực hiện các kịch bản Flash Sale và xuất throughput, latency, p95, p99 và số lượng đơn hàng thành công. Theo dõi tài nguyên máy khi chạy tải lớn.

### Step 18 --- Product Read Performance (Terminal 3)

``` powershell
.\acceptance\07-performance.ps1 -Mode read -Vus 100 -Duration 60s -ConfirmLocalWrite
```

Không cần thêm `-RawCsv` để tránh tạo lại các file dữ liệu hàng trăm MB.

## Giai đoạn 5 --- JVM Profiling

### Step 19 --- Baseline Profiling (Terminal 3)

Giữ application đang chạy ở chế độ baseline.

``` powershell
.\acceptance\09-profiling.ps1 -Mode baseline -Vus 100 -Seconds 60 -ConfirmLocalWrite
```

Ghi lại UUID sản phẩm đã sử dụng để so sánh với tuned.

### Step 20 --- Khởi động JVM Tuned (Terminal 2)

Dừng application baseline bằng `Ctrl+C`, sau đó chạy:

``` powershell
.\performance\start-app.ps1 -Mode tuned
```

### Step 21 --- Tuned Profiling (Terminal 3)

``` powershell
.\acceptance\09-profiling.ps1 -Mode tuned -Vus 100 -Seconds 60 -ConfirmLocalWrite
```

Để so sánh chính xác hơn, truyền thêm `-ProductId` với UUID sản phẩm đã sử dụng ở baseline. Giữ cùng workload, thời lượng, điều kiện warm-up và tài nguyên máy.

Script dự kiến thu thập CPU, Allocation, GC metrics và tạo Flame Graphs để so sánh trước và sau tuning.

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

Kiểm tra lại PostgreSQL, Redis, Kafka, Payment Gateway, Toxiproxy và application sau Chaos Engineering.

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

**Lưu ý xác minh:** Runbook được biên soạn từ quy trình cung cấp, chưa đối chiếu với mã nguồn các script PowerShell hoặc chạy nghiệm thu thực tế. Các port, profile, tham số và kết quả mong đợi cần được xác nhận trên project local. Không coi kết quả mong đợi là kết quả đã đo được.
