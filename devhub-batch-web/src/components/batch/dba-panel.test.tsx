import { describe, expect, it, vi, beforeEach, afterEach } from "vitest";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { DBAPanel } from "./dba-panel";
import type { DiagnosticsDbInfo, DiagnosticsSchema } from "@/lib/batch-types";

/**
 * Trang "DBA": gate VIEWER chặn trước khi gọi API; ADMIN/DBA thấy thông tin
 * DB + pool Hikari và kết quả kiểm tra schema (khớp / thiếu cột).
 * api() được mock theo path — /api/diagnostics/schema và /api/diagnostics/dbinfo.
 */

vi.mock("@/lib/batch-api", () => ({
  api: vi.fn(),
}));

import { api } from "@/lib/batch-api";
const apiMock = vi.mocked(api);

const schemaOk: DiagnosticsSchema = {
  dbType: "MYSQL",
  schemaOk: true,
  missingColumns: [],
  guidance: "Schema khớp với mã nguồn.",
};

const schemaMissing: DiagnosticsSchema = {
  dbType: "MYSQL",
  schemaOk: false,
  missingColumns: ["SYS_SCHEDULED_TASKS.CLAIM_TOKEN", "SYS_TASK_EXECUTION_LOGS.RUN_ID"],
  guidance: "Database thiếu cột liệt kê ở missingColumns — chạy migration (MySQL).",
};

const dbInfo: DiagnosticsDbInfo = {
  dbType: "MYSQL",
  productName: "MySQL",
  productVersion: "8.0.28",
  driverName: "MySQL Connector/J",
  driverVersion: "mysql-connector-j-8.0.33",
  connectionUser: "batch@10.0.0.5",
  jdbcUrl: "jdbc:mysql://db-host:3306/devhub_batch?password=***",
  pool: {
    poolName: "flowsql-main",
    activeConnections: 2,
    idleConnections: 5,
    totalConnections: 7,
    threadsAwaiting: 0,
    maxPoolSize: 10,
    minIdle: 2,
  },
};

beforeEach(() => {
  apiMock.mockReset();
  apiMock.mockImplementation((path: string) => {
    if (path.includes("/schema")) return Promise.resolve(schemaOk);
    return Promise.resolve(dbInfo);
  });
});

afterEach(() => {
  cleanup();
});

describe("DBAPanel — gate theo vai trò", () => {
  it("VIEWER: thông báo không đủ quyền, KHÔNG gọi diagnostics API", () => {
    render(<DBAPanel role="VIEWER" />);
    expect(screen.getByText(/Trang DBA cần vai trò ADMIN hoặc DBA/)).toBeTruthy();
    expect(apiMock).not.toHaveBeenCalled();
  });

  it("DBA: được phép truy cập và tải cả 2 endpoint", async () => {
    render(<DBAPanel role="DBA" />);
    await waitFor(() => {
      expect(apiMock).toHaveBeenCalledTimes(2);
    });
    expect(screen.getByText("Quản trị cơ sở dữ liệu")).toBeTruthy();
  });
});

describe("DBAPanel — dữ liệu diagnostics", () => {
  it("hiện metadata DB + thống kê pool Hikari", async () => {
    render(<DBAPanel role="ADMIN" />);
    await waitFor(() => {
      expect(screen.getByText("MySQL")).toBeTruthy();
    });
    expect(screen.getByText("8.0.28")).toBeTruthy();
    expect(screen.getByText(/MySQL Connector\/J/)).toBeTruthy();
    expect(screen.getByText("jdbc:mysql://db-host:3306/devhub_batch?password=***")).toBeTruthy();
    // Pool: tên pool + các ô số liệu
    expect(screen.getByText(/flowsql-main/)).toBeTruthy();
    expect(screen.getByText("Đang dùng")).toBeTruthy();
    expect(screen.getByText("Tối đa")).toBeTruthy();
  });

  it("schema khớp → badge xanh + guidance", async () => {
    render(<DBAPanel role="ADMIN" />);
    await waitFor(() => {
      expect(screen.getByText("Schema khớp mã nguồn")).toBeTruthy();
    });
    expect(screen.getByText("Schema khớp với mã nguồn.")).toBeTruthy();
  });

  it("schema thiếu cột → badge đỏ + liệt kê đúng từng cột thiếu", async () => {
    apiMock.mockImplementation((path: string) => {
      if (path.includes("/schema")) return Promise.resolve(schemaMissing);
      return Promise.resolve(dbInfo);
    });
    render(<DBAPanel role="DBA" />);
    await waitFor(() => {
      expect(screen.getByText("Schema thiếu cột")).toBeTruthy();
    });
    expect(screen.getByText("SYS_SCHEDULED_TASKS.CLAIM_TOKEN")).toBeTruthy();
    expect(screen.getByText("SYS_TASK_EXECUTION_LOGS.RUN_ID")).toBeTruthy();
    expect(screen.getByText("Database thiếu cột liệt kê ở missingColumns — chạy migration (MySQL).")).toBeTruthy();
  });

  it("API lỗi → banner lỗi hiển thị cho người dùng", async () => {
    apiMock.mockRejectedValue(new Error("401 Unauthorized: token hết hạn"));
    render(<DBAPanel role="ADMIN" />);
    await waitFor(() => {
      expect(screen.getByText(/401 Unauthorized/)).toBeTruthy();
    });
  });
});
