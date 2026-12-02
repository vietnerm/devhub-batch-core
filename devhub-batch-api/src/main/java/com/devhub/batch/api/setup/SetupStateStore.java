package com.devhub.batch.api.setup;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Trạng thái First-run Setup, lưu file JSON (mặc định {@code ./data/setup-state.json},
 * đổi bằng {@code BATCH_SETUP_STATE_DIR}):
 *
 * <pre>{@code
 * {
 *   "bootstrapLocked": true,
 *   "lockedAt": "2026-12-02T03:14:15Z",
 *   "userOverrides": { "admin": { "passwordHash": "$2a$10$...", "role": "ADMIN" } }
 * }
 * }</pre>
 *
 * File này là NƠI DUY NHẤT lưu mật khẩu dạng BCrypt cho tài khoản tạo qua setup
 * và các lần đổi mật khẩu (AuthService nạp lại lúc khởi động). Thư mục data/
 * đã git-ignored; production nên mount volume riêng và CHMOD 600 cho file.
 *
 * Khi {@code bootstrapLocked = true}, endpoint bootstrap bị khóa vĩnh viễn
 * ("hoàn tất thì khóa setup") — chỉ xóa file bằng tay mới mở lại được.
 */
@Component
public class SetupStateStore {

    private static final Logger log = LoggerFactory.getLogger(SetupStateStore.class);

    private final Path file;
    private final ObjectMapper mapper;

    private State state = new State(false, null, new LinkedHashMap<>());

    public SetupStateStore(@Value("${batch.setup.state-dir:./data}") String stateDir, ObjectMapper mapper) {
        this.file = Path.of(stateDir, "setup-state.json").toAbsolutePath().normalize();
        this.mapper = mapper;
        // Nạp ngay trong constructor (thay vì @PostConstruct) để trạng thái an
        // toàn có sẵn ngay khi bean được tạo — kể cả khi dựng thủ công trong test.
        load();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StoredUser(String passwordHash, String role) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record State(boolean bootstrapLocked, String lockedAt, Map<String, StoredUser> userOverrides) {}

    void load() {
        if (!Files.exists(file)) {
            log.info("event=setup.state fresh file={}", file);
            return;
        }
        try {
            state = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8), State.class);
            if (state.userOverrides() == null) {
                state = new State(state.bootstrapLocked(), state.lockedAt(), new LinkedHashMap<>());
            }
            log.info("event=setup.state loaded file={} locked={} overrides={}",
                    file, state.bootstrapLocked(), state.userOverrides().size());
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Không đọc được file trạng thái setup " + file
                            + " — sửa hoặc xóa file rồi khởi động lại (file chứa BCrypt hash, KHÔNG chứa mật khẩu gốc).", e);
        }
    }

    public boolean isLocked() {
        return state.bootstrapLocked();
    }

    public Map<String, StoredUser> userOverrides() {
        return Map.copyOf(state.userOverrides());
    }

    /** Ghi đè/hash mới cho một user và persist ngay (atomic write, quyền 600). */
    public synchronized void saveUserOverride(String username, String passwordHash, String role) {
        Map<String, StoredUser> overrides = new LinkedHashMap<>(state.userOverrides());
        overrides.put(username, new StoredUser(passwordHash, role));
        state = new State(state.bootstrapLocked(), state.lockedAt(), overrides);
        persist();
    }

    /** Khóa bootstrap vĩnh viễn sau khi tài khoản admin đầu tiên đã tạo. */
    public synchronized void lockBootstrap() {
        if (state.bootstrapLocked()) return;
        state = new State(true, Instant.now().toString(), state.userOverrides());
        persist();
        log.info("event=setup.bootstrap_locked file={}", file);
    }

    private void persist() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(state),
                    StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException | IOException ignore) {
                // Non-POSIX filesystem (Windows...) — bỏ qua, chỉ là hardening.
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("Không ghi được file trạng thái setup " + file
                    + " — kiểm tra quyền ghi của thư mục data/ (hoặc đặt BATCH_SETUP_STATE_DIR).", e);
        }
    }
}
