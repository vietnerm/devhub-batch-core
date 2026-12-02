package com.devhub.batch.api.demo;

import com.devhub.batch.core.BatchJob;
import com.devhub.batch.core.BatchParam;
import com.devhub.batch.core.Runner;

import java.util.concurrent.ThreadLocalRandom;

/** Demo batch: simulates an order sync with a varying record count. */
@BatchJob(
        name = "Đồng bộ đơn hàng (demo)",
        description = "Đồng bộ đơn từ API nguồn vào warehouse staging — số lượng ngẫu nhiên để board có dữ liệu thật.")
@BatchParam(name = "batchSize", type = "number", defaultValue = "500", description = "Số đơn mỗi lô ghi vào staging")
@BatchParam(name = "endpoint", type = "string", required = true, description = "URL API nguồn, ví dụ https://orders.example/api/v2")
@BatchParam(name = "dryRun", type = "boolean", defaultValue = "false", description = "Chỉ tính toán, không ghi dữ liệu")
@BatchParam(name = "apiTokenRef", type = "string", masked = true, description = "Tham chiếu secret vault (vault:orders/token) — không ghi giá trị thật")
public class DemoSyncOrdersJob extends Runner {

    @Override
    public void run() {
        int synced = 100 + ThreadLocalRandom.current().nextInt(400);
        log("Connecting to orders API (sandbox) ... ok");
        log("Synced " + synced + " orders into warehouse staging");
        if (synced > 400) {
            log("Warning: large batch size " + synced + " — monitor warehouse lag");
        }
    }
}
