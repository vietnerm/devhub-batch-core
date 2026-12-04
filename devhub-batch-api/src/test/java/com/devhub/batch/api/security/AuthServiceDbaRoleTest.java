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

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Vai trò DBA (menu DBA của console): nạp từ cấu hình, token mang đúng role,
 * KHÔNG được tính là usable admin (DBA không thay thế admin trong First-run
 * Setup), vai trò lạ rơi về VIEWER (fail-closed).
 */
class AuthServiceDbaRoleTest {

    @TempDir
    Path tempDir;

    private ApiProperties props;
    private HmacTokenService tokens;
    private AuthService auth;

    @BeforeEach
    void setUp() {
        props = new ApiProperties();
        ApiProperties.User dba = new ApiProperties.User();
        dba.setUsername("dba");
        dba.setPassword("dba-real-secret");
        dba.setRole("DBA");
        props.getUsers().add(dba);
        ApiProperties.User weird = new ApiProperties.User();
        weird.setUsername("ops");
        weird.setPassword("ops-real-secret");
        weird.setRole("SUPERUSER");
        props.getUsers().add(weird);

        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        tokens = new HmacTokenService(jwtProps(), new ObjectMapper());
        auth = new AuthService(props, encoder, tokens,
                new SetupStateStore(tempDir.toString(), new ObjectMapper()), 480L);
        auth.loadUsers();
    }

    private static ApiProperties jwtProps() {
        ApiProperties p = new ApiProperties();
        p.setJwtSecretHex(HexCodec.encode("fedcba9876543210fedcba9876543210".getBytes()));
        return p;
    }

    @Test
    void dbaLogin_returnsDbaRole_andTokenCarriesIt() {
        LoginResponse login = auth.login("dba", "dba-real-secret");
        assertEquals("DBA", login.role());
        AuthUser principal = tokens.verify(login.token());
        assertEquals("DBA", principal.role());
        assertEquals("dba", principal.username());
    }

    @Test
    void dba_isNotUsableAdmin_setupStillRequired() {
        assertTrue(auth.exists("dba"));
        assertFalse(auth.hasUsableAdmin(), "DBA không thay thế admin cho điều kiện tắt setupRequired");
    }

    @Test
    void unknownRole_fallsBackToViewer_failClosed() {
        LoginResponse login = auth.login("ops", "ops-real-secret");
        assertEquals("VIEWER", login.role(), "vai trò lạ phải rơi về VIEWER");
    }

    @Test
    void dbaHelpers_classifyRoles() {
        LoginResponse login = auth.login("dba", "dba-real-secret");
        AuthUser dbaPrincipal = tokens.verify(login.token());
        assertTrue(dbaPrincipal.isDba());
        assertTrue(dbaPrincipal.canSeeDiagnostics());
        assertFalse(dbaPrincipal.isAdmin());

        LoginResponse viewerLogin = auth.login("ops", "ops-real-secret");
        AuthUser viewerPrincipal = tokens.verify(viewerLogin.token());
        assertFalse(viewerPrincipal.isDba());
        assertFalse(viewerPrincipal.canSeeDiagnostics());
    }
}
