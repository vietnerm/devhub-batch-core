package com.devhub.batch.api.demo;

import com.devhub.batch.core.BatchJob;
import com.devhub.batch.core.Runner;

import java.util.List;

/** Demo batch: deterministic happy-path job. */
@BatchJob(
        name = "Hello demo",
        description = "Job ví dụ chạy happy-path xác định (42 bản ghi hello) — đồng thời là mẫu cho nhánh site DEMO suy từ package com.devhub.batch.api.demo.")
public class DemoHelloJob extends Runner {

    @Override
    public void run() {
        log("Loading demo configuration ... ok");
        log("Processing 42 hello records ... ok");
        log("Result summary: 42 processed, 0 skipped, 0 failed");
    }
}
