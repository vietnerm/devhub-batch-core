# {{PROJECT_TITLE}}

Dự án batch được **export từ devhub-batch-core** — mã nguồn job được lưu trong
DB của scheduler và đóng gói lại thành dự án Maven chuẩn. Giải nén là build và
chạy được ngay, không cần quyền truy cập DB của scheduler.

## Cấu trúc

```
.
├── pom.xml                       # shade-plugin, main = com.devhub.batch.core.cli.App
├── config.properties             # kết nối DB + timezone cho scheduler
├── Dockerfile                    # image JRE 21 chạy fat-jar
├── sql/                          # script migration gốc của lõi (V*.sql)
└── src/main/java/                # mã nguồn job lấy từ DB (không chỉnh sửa)
    └── …
```

## Yêu cầu trước khi build

- JDK 21+ và Maven 3.9+
- `devhub-batch-core` phiên bản `{{CORE_VERSION}}` phải có trong local Maven
  repo: clone source devhub-batch-core cùng phiên bản rồi chạy `mvn install -DskipTests`
  (hoặc dùng repository nội bộ của tổ chức nếu đã publish).

## Build & chạy

```bash
mvn clean package
java -jar target/{{ARTIFACT_ID}}-1.0.0.jar --help   # xem CLI của lõi
```

Cấu hình kết nối DB trong `config.properties` rồi:

```bash
java -jar target/{{ARTIFACT_ID}}-1.0.0.jar migrate   # tạo/upgrade schema
java -jar target/{{ARTIFACT_ID}}-1.0.0.jar add ...   # đăng ký task với job class
java -jar target/{{ARTIFACT_ID}}-1.0.0.jar daemon    # chạy scheduler
```

## Job class chính

`{{ENTRY_CLASS_DOTS}}` (class extends `com.devhub.batch.core.Runner` — đúng
như đã biên dịch thành công trên console trước khi export).

> Mã nguồn trong `src/main/java` được lấy nguyên văn từ DB — mọi thay đổi cần
> làm trên console của scheduler rồi export lại để giữ hash/compile status
> nhất quán.
