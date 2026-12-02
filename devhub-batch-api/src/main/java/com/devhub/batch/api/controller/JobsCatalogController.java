package com.devhub.batch.api.controller;

import com.devhub.batch.api.dto.JobCatalogDtos.CatalogResponse;
import com.devhub.batch.api.service.JobCatalogService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Job registry endpoints ("Danh mục Job" page).
 *
 *  - GET /api/jobs/catalog — every authenticated role (VIEWER included):
 *    all discoverable batch jobs with declared parameters + the tasks using them;
 *  - POST /api/jobs/catalog/refresh — ADMIN only: rescan the classpath after
 *    a deploy added/renamed job classes.
 */
@RestController
@RequestMapping("/api/jobs")
public class JobsCatalogController {

    private final JobCatalogService catalogService;

    public JobsCatalogController(JobCatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping("/catalog")
    public CatalogResponse catalog() {
        return catalogService.catalog();
    }

    @PostMapping("/catalog/refresh")
    @PreAuthorize("hasRole('ADMIN')")
    public CatalogResponse refresh() {
        return catalogService.refresh();
    }
}
