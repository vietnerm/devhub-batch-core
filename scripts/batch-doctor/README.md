# batch-doctor — console health-check cho DevHub Batch Platform

Công cụ console (Python 3, chỉ cần `pymysql`) giám sát chủ động cơ sở dữ liệu MySQL 8 của
DevHub Batch Platform: nhận biết sớm các vấn đề nêu trong báo cáo phân tích kiến trúc CSDL
(F-01..F-14, G1..G5) **trước khi** chúng phát sinh thành sự cố — index thiếu, purge tụt
hậu, zombie claim, misfire backlog, worker mất heartbeat, connection pressure, replication
lag, posture bảo mật.

## Cài đặt

```bash
pip install pymysql          # yêu cầu duy nhất
python3 batch_doctor.py --help
```

## Chạy

```bash
export BATCH_DOCTOR_HOST=10.0.0.5 BATCH_DOCTOR_DB=devhub_rbac \
       BATCH_DOCTOR_USER=batch_app BATCH_DOCTOR_PASSWORD='***'

python3 batch_doctor.py                       # một lượt kiểm tra
python3 batch_doctor.py --json                # xuất JSON (cho cron/Grafana)
python3 batch_doctor.py --watch 60            # giám sát liên tục mỗi 60 giây
python3 batch_doctor.py --fix --yes           # thu hồi zombie claim REQUEUE_ON_FAILURE=0 (theo TaskRecovery)
python3 batch_doctor.py --ssl-ca /path/ca.pem # TLS cho phiên kết nối (F-11)
python3 batch_doctor.py --selftest            # chạy bằng dữ liệu giả, không cần DB
```

## Tích hợp Ollama (LLM nhận biết xử lý sớm)

```bash
python3 batch_doctor.py --ollama http://127.0.0.1:11434 --model llama3.1
```

Findings (JSON) được gửi tới `POST /api/chat` (stream=false) cùng prompt Principal DBA;
Ollama trả về khuyến nghị tiếng Việt in cuối báo cáo. Ollama không phản hồi → công cụ vẫn
chạy đầy đủ phần kiểm tra, không ảnh hưởng exit code.

## Các kiểm tra (C01–C11) ↔ mục báo cáo

| Check | Nội dung | Báo cáo |
|---|---|---|
| C01 | Composite index hot-path, index chết | F-01, F-02, F-03 |
| C02 | EXPLAIN FORMAT=TREE findDueTasks (filesort/index merge) | F-01 |
| C03 | Dung lượng bảng log + dự phóng 12 tháng + partition | F-04/G3 |
| C04 | Purge/retention có theo kịp không | F-04 |
| C05 | Zombie RUNNING claim quá TIMEOUT_SECONDS (`--fix` để thu hồi) | F-07 |
| C06 | Backlog misfire (SLO schedule adherence) | SLO bảng 2 |
| C07 | Worker ONLINE nhưng mất heartbeat | F-08 |
| C08 | Connection pressure + giao dịch dài >60s | F-11/§5.4 |
| C09 | Counter deadlock | F-04 |
| C10 | Replication lag (G2) | F-12/G2 |
| C11 | root user, TLS, slow log, CLAIM_SEQ/TENANT_ID, sổ migration | F-11, F-10, F-13 |

## Exit code (cho cron/systemd alerting)

- `0` — chỉ OK/INFO
- `1` — có WARN
- `2` — có CRITICAL (hoặc thiếu `--yes` khi `--fix`)

Gợi ý vận hành: chạy cron mỗi 5–10 phút (không `--fix`), cảnh báo theo exit code;
`--fix --yes` chỉ chạy khi đã duyệt runbook mục 6.3 của báo cáo.
