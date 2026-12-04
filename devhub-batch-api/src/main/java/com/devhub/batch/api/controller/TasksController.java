package com.devhub.batch.api.controller;

import com.devhub.batch.api.dao.LogQueryDao;
import com.devhub.batch.api.dao.TaskQueryDao;
import com.devhub.batch.api.dto.HealthDtos.TaskHealth;
import com.devhub.batch.api.dto.MonitorDtos.LogPage;
import com.devhub.batch.api.dto.TaskDtos.CreateTaskRequest;
import com.devhub.batch.api.dto.TaskDtos.TaskDetail;
import com.devhub.batch.api.dto.TaskDtos.TaskDto;
import com.devhub.batch.api.dto.TaskDtos.TaskPage;
import com.devhub.batch.api.dto.TaskDtos.TriggerResponse;
import com.devhub.batch.api.dto.TaskDtos.TriggerTaskRequest;
import com.devhub.batch.api.dto.TaskDtos.UpdateTaskRequest;
import com.devhub.batch.api.security.AuthUser;
import com.devhub.batch.api.service.HealthScoreService;
import com.devhub.batch.api.service.TaskService;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.Map;

@RestController
@RequestMapping("/api/tasks")
public class TasksController {

    private final TaskService taskService;
    private final TaskQueryDao queryDao;
    private final LogQueryDao logQueryDao;
    private final HealthScoreService healthScoreService;

    public TasksController(TaskService taskService, TaskQueryDao queryDao, LogQueryDao logQueryDao,
                           HealthScoreService healthScoreService) {
        this.taskService = taskService;
        this.queryDao = queryDao;
        this.logQueryDao = logQueryDao;
        this.healthScoreService = healthScoreService;
    }

    @GetMapping
    public TaskPage list(@RequestParam(defaultValue = "1") int page,
                         @RequestParam(defaultValue = "20") int size,
                         @RequestParam(required = false) String status,
                         @RequestParam(required = false) String q,
                         @RequestParam(required = false) String sort,
                         @RequestParam(required = false) String dir) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, size));
        return queryDao.page(status, q, safePage, safeSize, sort, dir);
    }

    @GetMapping("/{id}")
    public TaskDetail detail(@PathVariable Long id) {
        return taskService.detail(id);
    }

    /**
     * Health breakdown ("Chẩn đoán trước khi hỏng"): score 0..100 (null khi
     * chưa có lần chạy), level, factors (success rate, duration trend) và
     * suggestions hành động. Điểm rút gọn đã nằm trên TaskDto (list rows).
     */
    @GetMapping("/{id}/health")
    public TaskHealth health(@PathVariable Long id) {
        return healthScoreService.healthFor(id);
    }

    /** Paged execution history: status filter (SUCCESS/FAILED/TIMEOUT), time window, runId. */
    @GetMapping("/{id}/logs")
    public LogPage logs(@PathVariable Long id,
                        @RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "10") int size,
                        @RequestParam(required = false) String status,
                        @RequestParam(required = false) LocalDateTime from,
                        @RequestParam(required = false) LocalDateTime to,
                        @RequestParam(required = false) String runId) {
        return logQueryDao.page(id, status, from, to, runId, Math.max(1, page), size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public TaskDto create(@RequestBody CreateTaskRequest request) {
        return TaskDto.fromModel(taskService.create(request));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public TaskDto update(@PathVariable Long id,
                          @AuthenticationPrincipal AuthUser user,
                          @RequestBody UpdateTaskRequest request) {
        boolean resumeAfterSave = request.resumeAfterSave() != null && request.resumeAfterSave();
        return TaskDto.fromModel(taskService.update(id, request, resumeAfterSave));
    }

    @PostMapping("/{id}/pause")
    @PreAuthorize("hasRole('ADMIN')")
    public TaskDto pause(@PathVariable Long id) {
        return TaskDto.fromModel(taskService.pause(id));
    }

    @PostMapping("/{id}/resume")
    @PreAuthorize("hasRole('ADMIN')")
    public TaskDto resume(@PathVariable Long id) {
        return TaskDto.fromModel(taskService.resume(id));
    }

    /**
     * Explicit ERROR/TIMEOUT/DEAD → SCHEDULED transition: the operator has
     * inspected/fixed the task and wants its recurring schedule back. Separate
     * from the one-shot test run on purpose — never automatic.
     */
    @PostMapping("/{id}/reactivate")
    @PreAuthorize("hasRole('ADMIN')")
    public TaskDto reactivate(@PathVariable Long id) {
        return TaskDto.fromModel(taskService.reactivate(id));
    }

    /**
     * Run-now request. Returns REQUESTED + runId (the scheduler claims and a
     * worker executes afterwards); the optional body carries a per-run
     * parameter override. The effective parameters are secret-masked before
     * they reach the row or the log.
     */
    @PostMapping("/{id}/trigger")
    @PreAuthorize("hasRole('ADMIN')")
    public TriggerResponse triggerNow(@PathVariable Long id,
                                      @AuthenticationPrincipal AuthUser user,
                                      @RequestBody(required = false) TriggerTaskRequest request) {
        String override = request == null ? null : request.parameters();
        String requestedBy = user != null ? user.username() : null;
        return taskService.triggerNow(id, override, requestedBy);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> delete(@PathVariable Long id) {
        taskService.delete(id);
        return Map.of("deleted", id);
    }
}
