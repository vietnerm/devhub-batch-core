package com.devhub.batch.api.controller;

import com.devhub.batch.api.dto.WatchlistDtos.AddWatchRequest;
import com.devhub.batch.api.dto.WatchlistDtos.WatchlistDetail;
import com.devhub.batch.api.dto.WatchlistDtos.WatchlistItem;
import com.devhub.batch.api.security.AuthUser;
import com.devhub.batch.api.service.WatchlistService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Per-user watchlist ("Dashboard của riêng tôi"):
 *
 *  - GET    /api/watchlist            — pinned rows (compact list)
 *  - GET    /api/watchlist/detail     — enriched snapshot cho widget dashboard
 *                                       (task health + worker heartbeat) và
 *                                       nguồn derive alert in-app phía client
 *  - POST   /api/watchlist            — pin (idempotent khi trùng)
 *  - DELETE /api/watchlist?entityType=&entityId= — bỏ pin
 *
 * Cả ADMIN và VIEWER đều dùng được; mọi thao tác chỉ đụng watchlist của
 * username trong token — client không được truyền username hộ người khác.
 */
@RestController
@RequestMapping("/api/watchlist")
public class WatchlistController {

    private final WatchlistService service;

    public WatchlistController(WatchlistService service) {
        this.service = service;
    }

    @GetMapping
    public List<WatchlistItem> list(@AuthenticationPrincipal AuthUser user) {
        return service.list(user.username());
    }

    @GetMapping("/detail")
    public WatchlistDetail detail(@AuthenticationPrincipal AuthUser user) {
        return service.detail(user.username());
    }

    @PostMapping
    public WatchlistItem add(@AuthenticationPrincipal AuthUser user,
                             @RequestBody AddWatchRequest request) {
        return service.add(user.username(), request);
    }

    @DeleteMapping
    public Map<String, Object> remove(@AuthenticationPrincipal AuthUser user,
                                      @RequestParam String entityType,
                                      @RequestParam String entityId) {
        int removed = service.remove(user.username(), entityType, entityId);
        return Map.of("removed", removed);
    }
}
