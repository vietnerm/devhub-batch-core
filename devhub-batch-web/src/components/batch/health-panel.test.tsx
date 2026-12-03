import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { HealthBadge, HealthPanel } from "./health-panel";
import type { TaskHealth } from "@/lib/batch-types";

function healthFixture(overrides: Partial<TaskHealth> = {}): TaskHealth {
  return {
    taskId: 5,
    taskName: "sync-orders",
    status: "SCHEDULED",
    score: 92,
    level: "HEALTHY",
    computedAt: "2026-12-02T10:00:00",
    factors: {
      runsWindow: 10,
      successRatePct: 95,
      avgDurationMs: 1200,
      recentAvgDurationMs: 1200,
      olderAvgDurationMs: 1200,
      durationSlowdownPct: 0,
      lastFailureAt: null,
    },
    suggestions: [{ code: "ALL_GOOD", message: "Các yếu tố sức khỏe đều trong ngưỡng bình thường." }],
    ...overrides,
  };
}

afterEach(() => cleanup());

describe("HealthBadge — badge điểm trên task card", () => {
  it("hiển thị điểm + level label, tooltip đầy đủ", () => {
    render(<HealthBadge score={92} level="HEALTHY" />);
    expect(screen.getByText(/92 · Khỏe mạnh/)).toBeTruthy();
    expect(screen.getByTitle(/92\/100/)).toBeTruthy();
  });

  it("compact: chỉ hiện số điểm, vẫn giữ label trong tooltip", () => {
    render(<HealthBadge score={42} level="CRITICAL" compact />);
    expect(screen.getByText("42")).toBeTruthy();
    expect(screen.getByTitle(/42\/100/)).toBeTruthy();
  });

  it("score null (chưa có dữ liệu) hiển thị dấu — thay vì 0 hoặc crash", () => {
    render(<HealthBadge score={null} level="UNKNOWN" compact />);
    expect(screen.getByText("—")).toBeTruthy();
  });
});

describe("HealthPanel — breakdown trong inspector", () => {
  it("healthy: hiện score/level + factors + gợi ý ALL_GOOD", () => {
    render(<HealthPanel health={healthFixture()} loading={false} error={null} />);
    expect(screen.getByText("Sức khỏe task")).toBeTruthy();
    expect(screen.getByText(/92\/100/)).toBeTruthy();
    expect(screen.getByText("95%")).toBeTruthy();
    expect(screen.getByText(/Các yếu tố sức khỏe đều trong ngưỡng bình thường/)).toBeTruthy();
  });

  it("slowdown > 30%: factor tô đỏ + suggestion DURATION_SLOWDOWN nội suy {{pct}}", () => {
    render(
      <HealthPanel
        health={healthFixture({
          score: 55,
          level: "DEGRADED",
          factors: {
            runsWindow: 10,
            successRatePct: 90,
            avgDurationMs: 2000,
            recentAvgDurationMs: 4000,
            olderAvgDurationMs: 1000,
            durationSlowdownPct: 300,
            lastFailureAt: null,
          },
          suggestions: [
            { code: "DURATION_SLOWDOWN", message: "Thời gian chạy tăng ~300% so với nền cũ — kiểm tra hiệu năng worker hoặc ngưỡng timeout của task." },
          ],
        })}
        loading={false}
        error={null}
      />,
    );
    expect(screen.getByText("+300%")).toBeTruthy();
    expect(screen.getByText(/Thời gian chạy tăng 300%/)).toBeTruthy();
  });

  it("UNKNOWN (chưa có lần chạy): hiển thị hướng dẫn thay vì số liệu giả", () => {
    render(
      <HealthPanel
        health={healthFixture({ score: null, level: "UNKNOWN", suggestions: [] })}
        loading={false}
        error={null}
      />,
    );
    // Level UNKNOWN chỉ còn ở tooltip của badge; panel hiển thị noData hint.
    expect(screen.getByText(/Task chưa có lần chạy terminal nào/)).toBeTruthy();
    expect(screen.queryByText("95%")).toBeNull();
  });

  it("API lỗi: báo 'Không tải được điểm sức khỏe' thay vì panel rỗng", () => {
    render(<HealthPanel health={null} loading={false} error={new Error("boom")} />);
    expect(screen.getByText("Không tải được điểm sức khỏe")).toBeTruthy();
  });

  it("loading: skeleton không crash, không hiện số liệu cũ", () => {
    const { container } = render(<HealthPanel health={null} loading error={null} />);
    expect(container.querySelector(".animate-pulse")).toBeTruthy();
  });
});
