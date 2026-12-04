package com.devhub.batch.api.security;

/** Authenticated principal carried in the security context. */
public record AuthUser(String username, String role) {

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }

    /** DBA: chỉ truy cập diagnostics/DB (đọc) — không có quyền ghi task. */
    public boolean isDba() {
        return "DBA".equals(role);
    }

    /** ADMIN hoặc DBA — nhóm được phép xem diagnostics. */
    public boolean canSeeDiagnostics() {
        return isAdmin() || isDba();
    }
}
