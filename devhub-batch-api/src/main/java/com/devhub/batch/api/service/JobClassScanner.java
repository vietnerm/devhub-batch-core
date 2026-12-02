package com.devhub.batch.api.service;

import com.devhub.batch.api.config.ApiProperties;
import com.devhub.batch.api.dto.JobCatalogDtos.JobBranchDto;
import com.devhub.batch.api.dto.JobCatalogDtos.JobDescriptorDto;
import com.devhub.batch.api.dto.JobCatalogDtos.JobParamDto;
import com.devhub.batch.core.BatchJob;
import com.devhub.batch.core.BatchParam;
import com.devhub.batch.core.Runner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.stereotype.Component;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Classpath scanner for the job catalog. Jobs are plain {@link Runner}
 * subclasses instantiated by reflection (never Spring beans), so discovery
 * uses ClassPathScanningCandidateComponentProvider + AssignableTypeFilter —
 * no new dependency, and the scan is bounded by the configured base packages.
 *
 * <p>Metadata ({@code @BatchJob}/{@code @BatchParam}) is read reflectively,
 * walking the class hierarchy so subclasses inherit the base job's specs.
 */
@Component
public class JobClassScanner {

    private static final Logger log = LoggerFactory.getLogger(JobClassScanner.class);

    /** Scans every base package and returns one descriptor per concrete job class (usage filled in by the service). */
    public List<JobDescriptorDto> scan(List<String> basePackages) {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(Runner.class));

        Map<String, JobDescriptorDto> found = new LinkedHashMap<>();
        for (String base : basePackages) {
            if (base == null || base.isBlank()) continue;
            try {
                for (BeanDefinition bd : scanner.findCandidateComponents(base.trim())) {
                    String className = bd.getBeanClassName();
                    try {
                        Class<?> clazz = Class.forName(className);
                        if (Modifier.isAbstract(clazz.getModifiers())) continue;
                        found.put(className, describe(clazz));
                    } catch (Throwable t) {
                        // LinkageError included: a broken job class must not kill the catalog.
                        log.warn("event=job_catalog.class_load_failed class={} error={}", className, t.toString());
                    }
                }
            } catch (Exception e) {
                log.error("event=job_catalog.scan_failed basePackage={} error={}", base.trim(), e.toString());
            }
        }
        List<JobDescriptorDto> items = new ArrayList<>(found.values());
        items.sort(Comparator.comparing(JobDescriptorDto::className));
        return items;
    }

    private JobDescriptorDto describe(Class<?> clazz) {
        JobTaxonomy.JobBranch branch = JobTaxonomy.parse(clazz.getName());

        BatchJob meta = null;
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            BatchJob candidate = c.getAnnotation(BatchJob.class);
            if (candidate != null) { meta = candidate; break; }
        }
        String simpleName = clazz.getSimpleName();
        String name = meta != null && !meta.name().isBlank() ? meta.name() : simpleName;
        String description = meta != null ? meta.description() : "";

        // Subclass params win over inherited ones (same name → closest declaration).
        Map<String, BatchParam> params = new LinkedHashMap<>();
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            for (BatchParam param : c.getAnnotationsByType(BatchParam.class)) {
                params.putIfAbsent(param.name(), param);
            }
        }
        List<JobParamDto> paramSpecs = params.values().stream()
                .map(p -> new JobParamDto(p.name(), p.type(), p.required(), p.defaultValue(), p.masked(), p.description()))
                .toList();

        return new JobDescriptorDto(
                clazz.getName(),
                simpleName,
                name,
                description,
                new JobBranchDto(branch.site(), branch.system(), branch.function()),
                List.copyOf(paramSpecs),
                !paramSpecs.isEmpty(),
                List.of());
    }
}
