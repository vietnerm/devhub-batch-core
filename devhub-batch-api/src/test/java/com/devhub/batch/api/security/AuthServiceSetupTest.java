package com.devhub.batch.api.security;

import com.devhub.batch.api.config.ApiProperties;
import com.devhub.batch.api.dto.AuthDtos.LoginResponse;
import com.devhub.batch.api.setup.SetupStateStore;
import com.devhub.batch.core.crypto.HexCodec;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * First-run Setup trên AuthService: user cấu hình thiếu mật khẩu bị bỏ qua;
 * bootstrap tạo admin BCrypt sống qua restart; đổi mật khẩu kiểm mật khẩu cũ.
 */
class AuthServiceSetupTest {

    @TempDir
    Path tempDir;

    private ApiProperties props;
    private BCryptPasswordEncoder encoder;
    private HmacTokenService tokens;
    private AuthService auth;

    @BeforeEach
    void setUp() {
        props = new ApiProperties();
        // Giống application.yml production: entry giữ chỗ KHÔNG có mật khẩu.
        ApiProperties.User admin = new ApiProperties.User();
        admin.setUsername("admin");
        admin.setPassword("");
        admin.setRole("ADMIN");
        props.getUsers().add(admin);
        ApiProperties.User viewer = new ApiProperties.User();
        viewer.setUsername("viewer");
        viewer.setPassword("viewer-real-secret");
        viewer.setRole("VIEWER");
        props.getUsers().add(viewer);

        encoder = new BCryptPasswordEncoder();
        tokens = new HmacTokenService(jwtProps(), new ObjectMapper());
        auth = new AuthService(props, encoder, tokens,
                new SetupStateStore(tempDir.toString(), new ObjectMapper()), 480L);
        auth.loadUsers();
    }

    private static ApiProperties jwtProps() {
        ApiProperties p = new ApiProperties();
        p.setJwtSecretHex(HexCodec.encode("0123456789abcdef0123456789abcdef".getBytes()));
        return p;
    }

    @Test
    void blankCredentialUser_skipped_soSetupRequired() {
        assertFalse(auth.hasUsableAdmin(), "admin rỗng mật khẩu không được tính là usable");
        assertTrue(auth.exists("viewer"));
        assertFalse(auth.exists("admin"));
    }

    @Test
    void bootstrapAdmin_createsUsableAdminAndSurvivesRestart() {
        auth.registerUser("nguyenvan-a", "mat-khau-moi-2026", "ADMIN");
        assertTrue(auth.hasUsableAdmin());

        LoginResponse login = auth.login("nguyenvan-a", "mat-khau-moi-2026");
        assertEquals("ADMIN", login.role());
        assertTrue(login.token().startsWith("v1."));

        // Restart: AuthService mới nạp lại override từ setup-state.json.
        AuthService afterRestart = new AuthService(props, encoder, tokens,
                new SetupStateStore(tempDir.toString(), new ObjectMapper()), 480L);
        afterRestart.loadUsers();
        assertTrue(afterRestart.hasUsableAdmin());
        assertDoesNotThrow(() -> afterRestart.login("nguyenvan-a", "mat-khau-moi-2026"));
    }

    @Test
    void registerUser_persistsBcryptHash_notPlaintext() throws Exception {
        auth.registerUser("op1", "super-secret-password", "ADMIN");
        String stored = Files.readString(Path.of(tempDir.toString(), "setup-state.json"), StandardCharsets.UTF_8);
        assertFalse(stored.contains("super-secret-password"), "mật khẩu gốc không được ghi ra file");
        assertTrue(stored.contains("$2a$") || stored.contains("$2b$"));
    }

    @Test
    void changePassword_verifiesCurrentAndUpdates() {
        auth.registerUser("op1", "old-password-01", "ADMIN");
        assertThrows(AuthService.BadCredentialsException.class,
                () -> auth.changePassword("op1", "sai-mat-khau", "new-password-02"));
        auth.changePassword("op1", "old-password-01", "new-password-02");
        assertDoesNotThrow(() -> auth.login("op1", "new-password-02"));
        assertThrows(AuthService.BadCredentialsException.class, () -> auth.login("op1", "old-password-01"));
    }

    @Test
    void changePassword_tooShort_rejected() {
        auth.registerUser("op1", "old-password-01", "ADMIN");
        assertThrows(IllegalArgumentException.class,
                () -> auth.changePassword("op1", "old-password-01", "short"));
    }

    @Test
    void changePassword_samePassword_rejected() {
        auth.registerUser("op1", "old-password-01", "ADMIN");
        assertThrows(IllegalArgumentException.class,
                () -> auth.changePassword("op1", "old-password-01", "old-password-01"));
    }

    @Test
    void login_wrongPassword_stillRejected() {
        auth.registerUser("op1", "right-password-01", "ADMIN");
        assertThrows(AuthService.BadCredentialsException.class, () -> auth.login("op1", "wrong-password"));
    }
}
