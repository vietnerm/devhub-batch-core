package com.devhub.batch.api.setup;

public final class SetupDtos {

    private SetupDtos() {}

    /** GET /api/setup/status — công khai ở mức tối thiểu, không lộ secret. */
    public record StatusResponse(
            boolean setupRequired,
            boolean bootstrapTokenConfigured,
            boolean setupLocked,
            String profile) {}

    public record BootstrapRequest(String username, String password, String confirm) {}

    public record DbTestRequest(String jdbcUrl, String username, String password) {}

    public record ChangePasswordRequest(String currentPassword, String newPassword) {}
}
