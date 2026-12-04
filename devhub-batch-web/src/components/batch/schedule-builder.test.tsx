import { describe, expect, it, vi, beforeEach, afterEach } from "vitest";
import { useState } from "react";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { ScheduleBuilder } from "./schedule-builder";
import type { CronCheckResponse } from "@/lib/batch-types";

/**
 * Schedule Builder: 2 chế độ nhập (trực quan / cron), preset 1 click,
 * mô tả ngôn ngữ tự nhiên, preview từ /api/cron/check (planner thật).
 * api() được mock — logic sinh cron đã test riêng ở lib/cron-utils.test.ts.
 * (Project dùng fireEvent — không có @testing-library/user-event.)
 */

vi.mock("@/lib/batch-api", () => ({
  api: vi.fn(),
}));

import { api } from "@/lib/batch-api";
const apiMock = vi.mocked(api);

function validCheck(): CronCheckResponse {
  return {
    valid: true,
    message: "",
    scheduleType: "RECURRING",
    nextRuns: [
      "2026-12-04T03:00:00",
      "2026-12-05T03:00:00",
      "2026-12-06T03:00:00",
      "2026-12-07T03:00:00",
      "2026-12-08T03:00:00",
    ],
  };
}

type BuilderProps = Omit<
  Parameters<typeof ScheduleBuilder>[0],
  "onCronChange" | "cronExpression" | "onScheduledTimeChange"
>;

/** Wrapper có state thật — onCronChange cập nhật cronExpression như form cha. */
function StatefulBuilder({
  initialCron,
  onScheduledTimeChange = () => undefined,
  ...rest
}: BuilderProps & { initialCron: string; onScheduledTimeChange?: (value: string) => void }) {
  const [expr, setExpr] = useState(initialCron);
  return <ScheduleBuilder cronExpression={expr} onCronChange={setExpr} onScheduledTimeChange={onScheduledTimeChange} {...rest} />;
}

function renderBuilder(props: Partial<BuilderProps> & { initialCron?: string } = {}) {
  const {
    initialCron = "0 0 3 * * *",
    scheduleType = "RECURRING",
    scheduledTime = "",
    timezone = "Asia/Ho_Chi_Minh",
    ...rest
  } = props;
  render(
    <StatefulBuilder
      initialCron={initialCron}
      scheduleType={scheduleType}
      timezone={timezone}
      scheduledTime={scheduledTime}
      {...rest}
    />,
  );
}

beforeEach(() => {
  apiMock.mockReset();
  apiMock.mockResolvedValue(validCheck());
});

afterEach(() => {
  cleanup();
});

describe("ScheduleBuilder — chế độ nhập", () => {
  it("cron mặc định parse được → mở chế độ Trực quan, hiện tần suất + giờ 03:00", () => {
    renderBuilder();
    expect(screen.getByText("Trực quan")).toBeTruthy();
    expect(screen.getByText("Tần suất")).toBeTruthy();
    const timeInput = document.querySelector<HTMLInputElement>("#visual-time");
    expect(timeInput?.value).toBe("03:00");
    // Biểu thức hiện tại hiển thị cạnh bộ chuyển chế độ
    expect(screen.getByText("0 0 3 * * *")).toBeTruthy();
  });

  it("cron không biểu diễn trực quan được (bước nhảy) → mở thẳng chế độ Cron + mô tả NL", () => {
    renderBuilder({ initialCron: "0 0/15 * * * *" });
    const cronInput = document.querySelector<HTMLInputElement>("#advanced-cron");
    expect(cronInput).not.toBeNull();
    expect(cronInput?.value).toBe("0 0/15 * * * *");
    expect(screen.getByText("Chạy mỗi 15 phút, hàng ngày")).toBeTruthy();
  });

  it("chế độ Cron: giờ ngoài phạm vi → lỗi local realtime khi gõ", () => {
    renderBuilder({ initialCron: "0 0 3 * *" });
    const cronInput = document.querySelector<HTMLInputElement>("#advanced-cron")!;
    expect(cronInput).not.toBeNull();
    fireEvent.change(cronInput, { target: { value: "0 0 25 * * *" } });
    expect(screen.getByText(/giờ ngoài phạm vi/)).toBeTruthy();
    fireEvent.change(cronInput, { target: { value: "0 0 3 * * *" } });
    expect(screen.getByText(/Cú pháp hợp lệ/)).toBeTruthy();
  });

  it("preset 1 click: 'Mỗi giờ' → cron '0 0 * * * *'", () => {
    renderBuilder();
    fireEvent.click(screen.getByRole("button", { name: "Mỗi giờ" }));
    const exprChip = screen.getByText("0 0 * * * *");
    expect(exprChip).toBeTruthy();
    // Preset parse được → chuyển sang trực quan và mô tả được
    expect(screen.getByText("Chạy mỗi giờ tại phút 00, hàng ngày")).toBeTruthy();
  });

  it("preset 'Giờ làm việc T2–T6 08:00' → cron '0 0 8 * * 1-5'", () => {
    renderBuilder();
    fireEvent.click(screen.getByRole("button", { name: "Giờ làm việc T2–T6 08:00" }));
    expect(screen.getByText("0 0 8 * * 1-5")).toBeTruthy();
  });

  it("chế độ trực quan WEEKLY: bấm nút ngày thứ cập nhật biểu thức", () => {
    renderBuilder({ initialCron: "0 0 8 * * 1-5" });
    // Cron 1-5 parse được → trực quan WEEKLY, nút T6 (cron=5) đang bật
    const t6 = screen.getByRole("button", { name: "T6" });
    expect(t6.getAttribute("data-state")).toBe("on");
    fireEvent.click(t6); // tắt T6
    expect(screen.getByText("0 00 08 * * 1,2,3,4")).toBeTruthy();
  });
});

describe("ScheduleBuilder — preview", () => {
  it("gọi /api/cron/check với scheduleType + cron + timezone", async () => {
    renderBuilder();
    await waitFor(() => {
      expect(apiMock).toHaveBeenCalled();
    });
    const body = JSON.parse(String(apiMock.mock.calls[0][1]?.body ?? "{}"));
    expect(body.scheduleType).toBe("RECURRING");
    expect(body.cronExpression).toBe("0 0 3 * * *");
    expect(body.timezone).toBe("Asia/Ho_Chi_Minh");
  });

  it("check hợp lệ → hiện 5 lần chạy tới + ghi chú múi giờ", async () => {
    renderBuilder();
    await waitFor(() => {
      expect(screen.getByText("Lịch chạy hợp lệ (RECURRING)")).toBeTruthy();
    });
    expect(screen.getAllByText(/03:00:00/).length).toBe(5);
    expect(screen.getByText("Giờ hiển thị theo múi giờ của task: Asia/Ho_Chi_Minh")).toBeTruthy();
  });

  it("check trả invalid → hiện message lỗi từ server", async () => {
    apiMock.mockResolvedValue({
      valid: false,
      message: "Invalid cron expression: bad field",
      scheduleType: "RECURRING",
      nextRuns: [],
    });
    renderBuilder();
    await waitFor(() => {
      expect(screen.getByText("Invalid cron expression: bad field")).toBeTruthy();
    });
  });

  it("ONCE: không có cron — hiện datetime-local và gửi scheduledTime kèm :00", async () => {
    renderBuilder({ scheduleType: "ONCE", initialCron: "", scheduledTime: "2026-12-31T09:00" });
    const onceInput = document.querySelector<HTMLInputElement>("#scheduledTime");
    expect(onceInput).not.toBeNull();
    expect(onceInput?.value).toBe("2026-12-31T09:00");
    expect(screen.queryByText("Trực quan")).toBeNull();
    await waitFor(() => {
      expect(apiMock).toHaveBeenCalled();
    });
    const body = JSON.parse(String(apiMock.mock.calls[0][1]?.body ?? "{}"));
    expect(body.scheduleType).toBe("ONCE");
    expect(body.cronExpression).toBeNull();
    expect(body.scheduledTime).toBe("2026-12-31T09:00:00");
  });
});
