package com.devhub.batch.api.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * "Danh mục Job" (job registry/catalog) contracts — served by
 * GET /api/jobs/catalog. The catalog is a classpath scan of Runner subclasses
 * under batch.api.job-scan.base-packages enriched with live task usage from
 * SYS_SCHEDULED_TASKS (read-only).
 */
public final class JobCatalogDtos {

    private JobCatalogDtos() {}

    /** site → system → function branch (parsed by JobTaxonomy). */
    public record JobBranchDto(String site, String system, String function) {}

    /** Declared parameter spec from {@code @BatchParam}. */
    public record JobParamDto(
            String name, String type, boolean required, String defaultValue,
            boolean masked, String description) {}

    /** A scheduled task that uses this job class. */
    public record TaskUsageDto(Long taskId, String taskName, String status) {}

    /** One discoverable job class. */
    public record JobDescriptorDto(
            String className,
            String simpleName,
            String name,
            String description,
            JobBranchDto branch,
            List<JobParamDto> params,
            boolean paramsDeclared,
            /** Tasks currently scheduled with this beanClass (empty → not scheduled yet). */
            List<TaskUsageDto> usage) {}

    /** Task pointing at a BEAN_CLASS that no longer exists on the classpath. */
    public record OrphanTaskDto(Long taskId, String taskName, String missingClass) {}

    public record CatalogResponse(
            LocalDateTime generatedAt,
            List<String> basePackages,
            List<JobDescriptorDto> items,
            List<OrphanTaskDto> orphans,
            int jobCount,
            int orphanCount) {}
}
