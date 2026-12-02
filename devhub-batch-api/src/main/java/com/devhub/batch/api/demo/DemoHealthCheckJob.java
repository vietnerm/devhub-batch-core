package com.devhub.batch.api.demo;

import com.devhub.batch.core.BatchJob;
import com.devhub.batch.core.BatchParam;
import com.devhub.batch.core.Runner;

/** Demo batch: infrastructure health check. */
@BatchJob(
        name = "Kiểm tra hạ tầng (demo)",
        description = "PING các thành phần hạ tầng demo: mysql-primary, redis-cache, s3-archive.")
@BatchParam(name = "targets", type = "json", description = "Danh sách target ping riêng, ví dụ [\"mysql-primary\", \"redis-cache\"]")
public class DemoHealthCheckJob extends Runner {

    @Override
    public void run() {
        log("PING mysql-primary ... 12ms OK");
        log("PING redis-cache ... 2ms OK");
        log("PING s3-archive ... 210ms OK");
    }
}
