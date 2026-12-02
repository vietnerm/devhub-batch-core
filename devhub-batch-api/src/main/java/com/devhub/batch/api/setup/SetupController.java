package com.devhub.batch.api.setup;

import com.devhub.batch.api.dto.AuthDtos.LoginResponse;
import com.devhub.batch.api.security.AuthService;
import com.devhub.batch.api.service.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * First-run Setup — quy trình cài đặt ban đầu cho người dùng mới:
 *
 *  1. {@code GET  /api/setup/status}  — console hỏi xem app đã cần setup chưa.
 *  2. {@code POST /api/setup/db-test} — bước "chọn DB, nhập host/port/database/
 *     user/password; kiểm tra kết nối, quyền và schema trước khi lưu" (chỉ đọc).
 *  3. {@code POST /api/setup/bootstrap} — tạo tài khoản quản trị ĐẦU TIÊN với
 *     mật khẩu mới (BCrypt) và KHÓA setup vĩnh viễn ngay sau đó.
 *
 * Bootstrap chỉ mở bằng mã một lần {@code BATCH_SETUP_TOKEN} đặt qua biến môi
 * trường (so sánh constant-time); thiếu biến → SETUP_DISABLED, sai mã → 403,
 * đã hoàn tất → 409 SETUP_LOCKED. Không có cơ chế tự mở lại — phải xóa file
 * setup-state.json bằng tay (yêu cầu truy cập máy chủ).
 */
@RestController
@RequestMapping("/api/setup")
public class SetupController {

    private static final Logger log = LoggerFactory.getLogger(SetupController.class);
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]{3,32}$");
    /** Mật khẩu tối thiểu cho tài khoản tạo qua setup / đổi mật khẩu. */
    public static final int MIN_PASSWORD_LENGTH = 10;

    private final AuthService authService;
    private final SetupStateStore setupState;
    private final Environment env;

    public SetupController(AuthService authService, SetupStateStore setupState, Environment env) {
        this.authService = authService;
        this.setupState = setupState;
        this.env = env;
    }

    @GetMapping("/status")
    public SetupDtos.StatusResponse status() {
        List<String> active = List.of(env.getActiveProfiles());
        String profile = active.isEmpty() ? "default" : String.join(",", active);
        return new SetupDtos.StatusResponse(
                !authService.hasUsableAdmin(),
                !isBlank(setupToken()),
                setupState.isLocked(),
                profile);
    }

    @PostMapping("/db-test")
    public DbProbe.Result dbTest(@RequestHeader(value = "X-Setup-Token", required = false) String headerToken,
                                 @RequestBody SetupDtos.DbTestRequest request) {
        if (setupState.isLocked()) {
            // Sau khi setup xong không còn lý do probe DB qua endpoint công khai.
            throw ApiException.conflict("Setup đã hoàn tất và bị khóa — dùng /api/diagnostics/schema với tài khoản ADMIN.",
                    "SETUP_LOCKED");
        }
        requireSetupAccess(headerToken);
        return DbProbe.probe(request.jdbcUrl(), request.username(), request.password());
    }

    @PostMapping("/bootstrap")
    public LoginResponse bootstrap(@RequestHeader(value = "X-Setup-Token", required = false) String headerToken,
                                   @RequestBody SetupDtos.BootstrapRequest request) {
        if (setupState.isLocked()) {
            throw ApiException.conflict("Setup đã hoàn tất và bị khóa (bootstrapLocked) — không thể tạo thêm admin "
                    + "qua cổng công khai.", "SETUP_LOCKED");
        }
        requireSetupAccess(headerToken);
        validateUsername(request.username());
        validateNewPassword(request.password());
        if (request.confirm() != null && !request.confirm().equals(request.password())) {
            throw ApiException.badRequest("Mật khẩu xác nhận không khớp.");
        }
        if (authService.exists(request.username().trim())) {
            throw ApiException.conflict("Tài khoản \"" + request.username().trim()
                    + "\" đã tồn tại — chọn tên khác hoặc đăng nhập rồi đổi mật khẩu.", "VALIDATION");
        }

        authService.registerUser(request.username().trim(), request.password(), "ADMIN");
        setupState.lockBootstrap();
        log.info("event=setup.bootstrap_completed username={} profile={}", request.username().trim(),
                List.of(env.getActiveProfiles()));
        return authService.login(request.username().trim(), request.password());
    }

    /** Token gate chung cho các endpoint công khai của setup (đã kiểm khóa trước đó). */
    private void requireSetupAccess(String headerToken) {
        String configured = setupToken();
        if (isBlank(configured)) {
            throw new ApiException(403,
                    "Luồng setup chưa được mở: đặt biến môi trường BATCH_SETUP_TOKEN (mã một lần) trên máy chủ API, "
                            + "khởi động lại rồi dùng đúng mã trong header X-Setup-Token.",
                    "SETUP_DISABLED");
        }
        boolean match = headerToken != null && MessageDigest.isEqual(
                configured.trim().getBytes(StandardCharsets.UTF_8),
                headerToken.trim().getBytes(StandardCharsets.UTF_8));
        if (!match) {
            log.warn("event=setup.token_rejected remote_hint=header_mismatch");
            throw new ApiException(403, "Mã setup không đúng (X-Setup-Token).", "SETUP_TOKEN_INVALID");
        }
    }

    private String setupToken() {
        return env.getProperty("batch.setup.token");
    }

    static void validateUsername(String username) {
        if (username == null || !USERNAME_PATTERN.matcher(username.trim()).matches()) {
            throw ApiException.badRequest("Tên tài khoản chỉ gồm chữ/số/._- và dài 3–32 ký tự.");
        }
    }

    static void validateNewPassword(String password) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw ApiException.badRequest("Mật khẩu mới phải có tối thiểu " + MIN_PASSWORD_LENGTH + " ký tự.");
        }
        if (password.toLowerCase(Locale.ROOT).contains("password") || password.equals("admin123456")) {
            throw ApiException.badRequest("Mật khẩu quá phổ biến — chọn mật khẩu khác.");
        }
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }
}
