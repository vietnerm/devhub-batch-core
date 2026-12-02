package com.devhub.batch.api.service;

import com.devhub.batch.api.dto.JobCatalogDtos.JobDescriptorDto;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the real classpath scan against the api module sources: the demo
 * jobs (base package com.devhub.batch.api) must be discoverable with their
 * branch, inherited {@code @BatchJob}/{@code @BatchParam} metadata and the
 * correct concrete/abstract filtering.
 */
class JobClassScannerTest {

    private final JobClassScanner scanner = new JobClassScanner();

    @Test
    void findsConcreteDemoJobsUnderBasePackage() {
        List<JobDescriptorDto> jobs = scanner.scan(List.of("com.devhub.batch.api"));
        List<String> classNames = jobs.stream().map(JobDescriptorDto::className).toList();

        assertTrue(classNames.contains("com.devhub.batch.api.demo.DemoHelloJob"));
        assertTrue(classNames.contains("com.devhub.batch.api.demo.DemoSyncOrdersJob"));
        // Package-convention subclasses from the seeder are discovered too.
        assertTrue(classNames.contains("com.devhub.batch.api.ZZ.A0.ZZA0_1302.DemoOrderSyncJob"));
        assertTrue(classNames.contains("com.devhub.batch.api.GO.A4.GOA4_0200.DemoDocReminderJob"));
        // The abstract base itself and non-job classes are never listed.
        assertFalse(classNames.contains("com.devhub.batch.core.Runner"));
        assertFalse(classNames.contains("com.devhub.batch.api.demo.DemoSeeder"));
    }

    @Test
    void descriptorsCarryBranchAndMetadata() {
        List<JobDescriptorDto> jobs = scanner.scan(List.of("com.devhub.batch.api"));

        JobDescriptorDto hello = job(jobs, "com.devhub.batch.api.demo.DemoHelloJob");
        assertEquals("DEMO", hello.branch().site());
        assertEquals("GEN", hello.branch().system());
        assertEquals("DemoHelloJob", hello.branch().function());
        assertEquals("Hello demo", hello.name());
        assertNotNull(hello.description());
        assertFalse(hello.paramsDeclared());

        JobDescriptorDto sync = job(jobs, "com.devhub.batch.api.demo.DemoSyncOrdersJob");
        assertEquals("Đồng bộ đơn hàng (demo)", sync.name());
        assertTrue(sync.paramsDeclared());
        assertTrue(sync.params().stream().anyMatch(p -> "batchSize".equals(p.name()) && "number".equals(p.type())));
        assertTrue(sync.params().stream().anyMatch(p -> "endpoint".equals(p.name()) && p.required()));
        assertTrue(sync.params().stream().anyMatch(p -> "apiTokenRef".equals(p.name()) && p.masked()));
    }

    @Test
    void subclassesInheritBaseJobMetadata() {
        List<JobDescriptorDto> jobs = scanner.scan(List.of("com.devhub.batch.api"));
        JobDescriptorDto orderSync = job(jobs, "com.devhub.batch.api.ZZ.A0.ZZA0_1302.DemoOrderSyncJob");

        assertEquals("ZZ", orderSync.branch().site());
        assertEquals("A0", orderSync.branch().system());
        assertEquals("ZZA0_1302", orderSync.branch().function());
        // @BatchJob + @BatchParam inherited from DemoSyncOrdersJob.
        assertEquals("Đồng bộ đơn hàng (demo)", orderSync.name());
        assertTrue(orderSync.paramsDeclared());
    }

    @Test
    void scanIsSortedByClassName() {
        List<JobDescriptorDto> jobs = scanner.scan(List.of("com.devhub.batch.api"));
        for (int i = 1; i < jobs.size(); i++) {
            assertTrue(jobs.get(i - 1).className().compareTo(jobs.get(i).className()) <= 0);
        }
    }

    private JobDescriptorDto job(List<JobDescriptorDto> jobs, String className) {
        return jobs.stream()
                .filter(j -> j.className().equals(className))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing job descriptor: " + className));
    }
}
