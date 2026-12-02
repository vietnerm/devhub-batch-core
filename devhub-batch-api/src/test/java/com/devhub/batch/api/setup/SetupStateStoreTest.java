package com.devhub.batch.api.setup;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Trạng thái setup phải sống qua restart, khóa bootstrap là bất đối xứng một-lần. */
class SetupStateStoreTest {

    @TempDir
    Path tempDir;

    private SetupStateStore newStore() {
        return new SetupStateStore(tempDir.toString(), new ObjectMapper());
    }

    @Test
    void freshStore_notLocked_noOverrides() {
        SetupStateStore store = newStore();
        assertFalse(store.isLocked());
        assertTrue(store.userOverrides().isEmpty());
        assertFalse(Files.exists(tempDir.resolve("setup-state.json")), "chưa persist thì chưa có file");
    }

    @Test
    void overrideAndLock_persistAcrossReload() throws Exception {
        SetupStateStore store = newStore();
        store.saveUserOverride("nguyenvan-a", "$2a$10$hash", "ADMIN");
        assertFalse(store.isLocked());

        // Giả lập restart: store mới đọc lại cùng file.
        SetupStateStore reloaded = newStore();
        Map<String, SetupStateStore.StoredUser> overrides = reloaded.userOverrides();
        assertEquals(1, overrides.size());
        assertEquals("ADMIN", overrides.get("nguyenvan-a").role());
        assertEquals("$2a$10$hash", overrides.get("nguyenvan-a").passwordHash());
        assertFalse(reloaded.isLocked());

        reloaded.lockBootstrap();
        assertTrue(newStore().isLocked(), "bootstrap phải bị khóa vĩnh viễn sau khi hoàn tất");
    }

    @Test
    void stateFile_isWritableByOwnerOnlyOnPosix() throws Exception {
        SetupStateStore store = newStore();
        store.saveUserOverride("a", "hash", "VIEWER");
        try {
            var perms = Files.getPosixFilePermissions(tempDir.resolve("setup-state.json"));
            assertFalse(perms.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_READ),
                    "file chứa BCrypt hash phải chmod 600");
            assertFalse(perms.contains(java.nio.file.attribute.PosixFilePermission.GROUP_READ));
        } catch (UnsupportedOperationException ignore) {
            // non-POSIX filesystem — bỏ qua
        }
    }

    @Test
    void corruptStateFile_failsStartupWithClearMessage() throws Exception {
        Files.writeString(tempDir.resolve("setup-state.json"), "{not-json");
        IllegalStateException e = assertThrows(IllegalStateException.class, this::newStore);
        assertTrue(e.getMessage().contains("setup-state.json"));
    }

    @Test
    void laterOverride_winsAndLockNeverUnlocked() {
        SetupStateStore store = newStore();
        store.saveUserOverride("admin", "$2a$10$old", "ADMIN");
        store.lockBootstrap();
        store.saveUserOverride("admin", "$2a$10$new", "ADMIN"); // đổi mật khẩu sau khi khóa
        SetupStateStore reloaded = newStore();
        assertTrue(reloaded.isLocked());
        assertEquals("$2a$10$new", reloaded.userOverrides().get("admin").passwordHash());
    }
}
