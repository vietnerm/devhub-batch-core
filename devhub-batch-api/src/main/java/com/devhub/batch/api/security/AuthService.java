package com.devhub.batch.api.security;

import com.devhub.batch.api.config.ApiProperties;
import com.devhub.batch.api.dto.AuthDtos.LoginResponse;
import com.devhub.batch.api.setup.SetupController;
import com.devhub.batch.api.setup.SetupStateStore;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Credential store: cấu hình (batch.api.users) + override bền vững từ
 * {@link SetupStateStore} (tài khoản tạo qua First-run Setup và các lần đổi
 * mật khẩu, lưu dạng BCrypt trong ./data/setup-state.json).
 *
 * User khai báo trong cấu hình mà KHÔNG có mật khẩu (password/hash rỗng) sẽ bị
 * bỏ qua — vậy default production (không đặt BATCH_API_ADMIN_PASSWORD) không có
 * tài khoản nào dùng được, và GET /api/setup/status sẽ báo setupRequired=true.
 * Demo profile vẫn nạp admin/viewer như cũ qua application-demo.yml.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final ApiProperties props;
    private final PasswordEncoder encoder;
    private final HmacTokenService tokens;
    private final long ttlMinutes;
    private final SetupStateStore setupState;

    private final Map<String, StoredUser> store = new ConcurrentHashMap<>();

    private record StoredUser(String username, String passwordHash, String role) {}

    public AuthService(ApiProperties props,
                       PasswordEncoder encoder,
                       HmacTokenService tokens,
                       SetupStateStore setupState,
                       @Value("${batch.api.token-ttl-minutes:480}") long ttlMinutes) {
        this.props = props;
        this.encoder = encoder;
        this.tokens = tokens;
        this.setupState = setupState;
        this.ttlMinutes = ttlMinutes;
    }

    @PostConstruct
    void loadUsers() {
        for (ApiProperties.User u : props.getUsers()) {
            if (u.getUsername() == null || u.getUsername().isBlank()) continue;
            boolean hasHash = u.getPasswordHash() != null && !u.getPasswordHash().isBlank();
            boolean hasPassword = u.getPassword() != null && !u.getPassword().isBlank();
            if (!hasHash && !hasPassword) {
                // Cấu hình giữ chỗ không có credential — không đăng ký (không ai
                // đăng nhập được bằng nó), First-run Setup sẽ tạo admin thật.
                log.info("event=auth.user_skipped_blank_credentials username={}", u.getUsername());
                continue;
            }
            String hash = hasHash ? u.getPasswordHash() : encoder.encode(u.getPassword());
            store.put(u.getUsername(), new StoredUser(u.getUsername(), hash, normalizeRole(u.getRole())));
        }
        // Override bền vững từ setup/đổi mật khẩu — đè lên cấu hình cùng tên.
        for (Map.Entry<String, SetupStateStore.StoredUser> e : setupState.userOverrides().entrySet()) {
            SetupStateStore.StoredUser o = e.getValue();
            if (o == null || o.passwordHash() == null || o.passwordHash().isBlank()) continue;
            store.put(e.getKey(), new StoredUser(e.getKey(), o.passwordHash(), normalizeRole(o.role())));
        }
        log.info("event=auth.users_loaded count={} roles={} persisted_overrides={}",
                store.size(), store.values().stream().map(StoredUser::role).distinct().toList(),
                setupState.userOverrides().size());
    }

    public LoginResponse login(String username, String rawPassword) {
        StoredUser user = username == null ? null : store.get(username);
        if (user == null || !encoder.matches(rawPassword == null ? "" : rawPassword, user.passwordHash())) {
            throw new BadCredentialsException("Sai tên đăng nhập hoặc mật khẩu (invalid credentials)");
        }
        String token = tokens.issue(user.username(), user.role(), Instant.now());
        Instant expiresAt = Instant.now().plusSeconds(ttlMinutes * 60);
        return new LoginResponse(token, user.username(), user.role(), expiresAt.toString());
    }

    /** Có ít nhất một tài khoản ADMIN dùng được (khác rỗng) — điều kiện tắt setupRequired. */
    public boolean hasUsableAdmin() {
        return store.values().stream().anyMatch(u -> "ADMIN".equals(u.role()));
    }

    public boolean exists(String username) {
        return username != null && store.containsKey(username);
    }

    /**
     * Đăng ký tài khoản mới (First-run Setup tạo admin đầu tiên): BCrypt ngay,
     * cập nhật store runtime và persist override để sống qua restart.
     */
    public void registerUser(String username, String rawPassword, String role) {
        String normalizedRole = normalizeRole(role);
        String hash = encoder.encode(rawPassword);
        store.put(username, new StoredUser(username, hash, normalizedRole));
        setupState.saveUserOverride(username, hash, normalizedRole);
        log.info("event=auth.user_registered username={} role={} source=setup", username, normalizedRole);
    }

    /**
     * Đổi mật khẩu cho chính mình: kiểm tra mật khẩu hiện tại, BCrypt mật khẩu
     * mới, persist override. Token cũ vẫn hợp tới hạn (stateless HMAC) —
     * thay đổi nhận diện ngay lần đăng nhập sau.
     */
    public void changePassword(String username, String currentPassword, String newPassword) {
        StoredUser user = username == null ? null : store.get(username);
        if (user == null) {
            throw new BadCredentialsException("Không tìm thấy tài khoản đang đăng nhập");
        }
        if (!encoder.matches(currentPassword == null ? "" : currentPassword, user.passwordHash())) {
            throw new BadCredentialsException("Mật khẩu hiện tại không đúng");
        }
        if (newPassword == null || newPassword.length() < SetupController.MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "Mật khẩu mới phải có tối thiểu " + SetupController.MIN_PASSWORD_LENGTH + " ký tự.");
        }
        if (encoder.matches(newPassword, user.passwordHash())) {
            throw new IllegalArgumentException("Mật khẩu mới phải khác mật khẩu hiện tại.");
        }
        String hash = encoder.encode(newPassword);
        store.put(username, new StoredUser(username, hash, user.role()));
        setupState.saveUserOverride(username, hash, user.role());
        log.info("event=auth.password_changed username={}", username);
    }

    /**
     * Hệ vai trò 3 bậc: ADMIN (toàn quyền thao tác + diagnostics), DBA
     * (chỉ diagnostics/DB — không có quyền ghi task), VIEWER (chỉ xem).
     * Vai trò lạ mặc định rơi về VIEWER (fail-closed).
     */
    private static String normalizeRole(String role) {
        if ("ADMIN".equalsIgnoreCase(role)) return "ADMIN";
        if ("DBA".equalsIgnoreCase(role)) return "DBA";
        return "VIEWER";
    }

    public static class BadCredentialsException extends RuntimeException {
        public BadCredentialsException(String message) { super(message); }
    }
}
