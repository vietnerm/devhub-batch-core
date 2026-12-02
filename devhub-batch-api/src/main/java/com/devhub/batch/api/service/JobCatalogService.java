package com.devhub.batch.api.service;

import com.devhub.batch.api.config.ApiProperties;
import com.devhub.batch.api.dao.TaskQueryDao;
import com.devhub.batch.api.dto.JobCatalogDtos.CatalogResponse;
import com.devhub.batch.api.dto.JobCatalogDtos.JobDescriptorDto;
import com.devhub.batch.api.dto.JobCatalogDtos.OrphanTaskDto;
import com.devhub.batch.api.dto.JobCatalogDtos.TaskUsageDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import vn.io.devhub.flowsql.Rows;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Job registry service behind GET /api/jobs/catalog.
 *
 * <p>The class scan (static per JVM) is cached; task usage and orphan
 * detection are computed fresh on every call from one cheap read-only query,
 * so scheduling changes show up without a rescan. POST /api/jobs/catalog/refresh
 * (ADMIN) rescans after deploying a version with new/renamed job classes.
 */
@Service
public class JobCatalogService {

    private static final Logger log = LoggerFactory.getLogger(JobCatalogService.class);

    private final JobClassScanner scanner;
    private final TaskQueryDao taskQueryDao;
    private final ApiProperties properties;

    private volatile List<JobDescriptorDto> scannedClasses;
    private volatile LocalDateTime scannedAt;

    public JobCatalogService(JobClassScanner scanner, TaskQueryDao taskQueryDao, ApiProperties properties) {
        this.scanner = scanner;
        this.taskQueryDao = taskQueryDao;
        this.properties = properties;
    }

    public CatalogResponse catalog() {
        List<JobDescriptorDto> jobs = ensureScanned();

        // Fresh usage map + orphan detection from one read-only query.
        Map<String, List<TaskUsageDto>> usageByClass = new LinkedHashMap<>();
        for (Map<String, Object> row : taskQueryDao.allWithBeanClass()) {
            String beanClass = Rows.str(row, "BEAN_CLASS");
            usageByClass.computeIfAbsent(beanClass == null ? "" : beanClass, k -> new ArrayList<>())
                    .add(new TaskUsageDto(
                            Rows.getLong(row, "ID", 0),
                            Rows.str(row, "TASK_NAME"),
                            Rows.str(row, "STATUS")));
        }

        List<OrphanTaskDto> orphans = new ArrayList<>();
        for (Map.Entry<String, List<TaskUsageDto>> entry : usageByClass.entrySet()) {
            if (!knownClass(jobs, entry.getKey())) {
                for (TaskUsageDto usage : entry.getValue()) {
                    orphans.add(new OrphanTaskDto(usage.taskId(), usage.taskName(), entry.getKey()));
                }
            }
        }

        List<JobDescriptorDto> items = jobs.stream()
                .map(job -> new JobDescriptorDto(
                        job.className(), job.simpleName(), job.name(), job.description(),
                        job.branch(), job.params(), job.paramsDeclared(),
                        usageByClass.getOrDefault(job.className(), List.of())))
                .toList();

        return new CatalogResponse(
                LocalDateTime.now(),
                List.copyOf(properties.getJobScanBasePackages()),
                items,
                orphans,
                items.size(),
                orphans.size());
    }

    /** ADMIN action: rescan after a deploy that added/renamed job classes. */
    public CatalogResponse refresh() {
        log.info("event=job_catalog.refresh basePackages={}", properties.getJobScanBasePackages());
        rescan();
        return catalog();
    }

    private boolean knownClass(List<JobDescriptorDto> jobs, String beanClass) {
        for (JobDescriptorDto job : jobs) {
            if (job.className().equals(beanClass)) return true;
        }
        return false;
    }

    private List<JobDescriptorDto> ensureScanned() {
        List<JobDescriptorDto> cached = scannedClasses;
        if (cached == null) {
            synchronized (this) {
                if (scannedClasses == null) rescan();
                cached = scannedClasses;
            }
        }
        return cached;
    }

    private void rescan() {
        scannedClasses = scanner.scan(properties.getJobScanBasePackages());
        scannedAt = LocalDateTime.now();
        log.info("event=job_catalog.scanned jobs={} basePackages={}", scannedClasses.size(), properties.getJobScanBasePackages());
    }
}
