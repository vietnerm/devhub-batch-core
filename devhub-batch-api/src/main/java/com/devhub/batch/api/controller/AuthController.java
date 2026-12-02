package com.devhub.batch.api.controller;

import com.devhub.batch.api.dto.AuthDtos.LoginRequest;
import com.devhub.batch.api.dto.AuthDtos.LoginResponse;
import com.devhub.batch.api.security.AuthService;
import com.devhub.batch.api.security.AuthUser;
import com.devhub.batch.api.setup.SetupDtos.ChangePasswordRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public LoginResponse login(@RequestBody LoginRequest request) {
        return authService.login(request.username(), request.password());
    }

    /** Đổi mật khẩu cho chính mình — BCrypt + persist override (setup-state.json). */
    @PostMapping("/change-password")
    public Map<String, Object> changePassword(@AuthenticationPrincipal AuthUser user,
                                              @RequestBody ChangePasswordRequest request) {
        authService.changePassword(user.username(), request.currentPassword(), request.newPassword());
        return Map.of(
                "changed", true,
                "username", user.username(),
                "message", "Đã đổi mật khẩu. Token hiện tại còn hiệu lực tới hạn; lần đăng nhập sau dùng mật khẩu mới.");
    }
}
