package com.devhub.batch.api.demo;

import com.devhub.batch.core.BatchJob;
import com.devhub.batch.core.BatchParam;
import com.devhub.batch.core.Runner;

import java.util.concurrent.ThreadLocalRandom;

/** Demo batch: ~35% simulated failures so the UI has real FAILED history. */
@BatchJob(
        name = "Đối soát payment (flake)",
        description = "Giả lập ~35% lần chạy lỗi để board có lịch sử FAILED/ERROR/DEAD trung thực.")
@BatchParam(name = "timeoutMs", type = "number", defaultValue = "2000", description = "Timeout giả lập gọi payment-gateway (ms)")
public class DemoFlakeJob extends Runner {

    @Override
    public void run() throws Exception {
        log("Calling payment-gateway with 2000ms timeout ...");
        if (ThreadLocalRandom.current().nextInt(100) < 35) {
            throw new Exception("Simulated upstream timeout: payment-gateway did not respond within 2000ms");
        }
        log("Payment reconciliation finished OK");
    }
}
