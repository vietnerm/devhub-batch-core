import { describe, expect, it } from "vitest";
import {
  buildCron,
  DEFAULT_VISUAL_SPEC,
  describeCron,
  parseCron,
  validateCronLocal,
  type VisualSpec,
} from "./cron-utils";

describe("lib/cron-utils — buildCron", () => {
  it("DAILY: 0 phút giờ * * *", () => {
    expect(buildCron({ ...DEFAULT_VISUAL_SPEC, freq: "DAILY", hour: 3, minute: 0 })).toBe("0 00 03 * * *");
    expect(buildCron({ freq: "DAILY", hour: 8, minute: 30, daysOfWeek: [], daysOfMonth: "*" })).toBe("0 30 08 * * *");
  });

  it("WEEKLY: danh sách ngày thứ được sắp + khử trùng lặp; rỗng → mọi ngày", () => {
    expect(buildCron({ freq: "WEEKLY", hour: 9, minute: 15, daysOfWeek: [5, 1, 1, 3], daysOfMonth: "*" }))
      .toBe("0 15 09 * * 1,3,5");
    expect(buildCron({ freq: "WEEKLY", hour: 0, minute: 0, daysOfWeek: [], daysOfMonth: "*" }))
      .toBe("0 00 00 * * *");
  });

  it("MONTHLY: daysOfMonth chuẩn hoá — gộp khoảng liền nhau, lọc trùng, sai → '1'", () => {
    expect(buildCron({ freq: "MONTHLY", hour: 0, minute: 0, daysOfWeek: [], daysOfMonth: "1,15" }))
      .toBe("0 00 00 1,15 * *");
    expect(buildCron({ freq: "MONTHLY", hour: 0, minute: 0, daysOfWeek: [], daysOfMonth: "5,1,2,3" }))
      .toBe("0 00 00 1-3,5 * *");
    expect(buildCron({ freq: "MONTHLY", hour: 0, minute: 0, daysOfWeek: [], daysOfMonth: "L" }))
      .toBe("0 00 00 L * *");
    expect(buildCron({ freq: "MONTHLY", hour: 0, minute: 0, daysOfWeek: [], daysOfMonth: "abc" }))
      .toBe("0 00 00 1 * *");
  });
});

describe("lib/cron-utils — parseCron (round-trip với buildCron)", () => {
  const roundTrip = (spec: VisualSpec): VisualSpec | null => parseCron(buildCron(spec));

  it("round-trip DAILY/WEEKLY/MONTHLY giữ nguyên spec", () => {
    expect(roundTrip({ freq: "DAILY", hour: 3, minute: 0, daysOfWeek: [], daysOfMonth: "*" }))
      .toEqual({ freq: "DAILY", hour: 3, minute: 0, daysOfWeek: [], daysOfMonth: "*" });
    expect(roundTrip({ freq: "WEEKLY", hour: 9, minute: 15, daysOfWeek: [1, 3, 5], daysOfMonth: "*" }))
      .toEqual({ freq: "WEEKLY", hour: 9, minute: 15, daysOfWeek: [1, 3, 5], daysOfMonth: "*" });
    expect(roundTrip({ freq: "MONTHLY", hour: 7, minute: 45, daysOfWeek: [], daysOfMonth: "1,15" }))
      .toEqual({ freq: "MONTHLY", hour: 7, minute: 45, daysOfWeek: [], daysOfMonth: "1,15" });
  });

  it("cron mặc định của form '0 0 3 * * *' parse được ở chế độ trực quan", () => {
    expect(parseCron("0 0 3 * * *")).toEqual({ freq: "DAILY", hour: 3, minute: 0, daysOfWeek: [], daysOfMonth: "*" });
  });

  it("không biểu diễn được → null (giữ chế độ cron): giây ≠ 0, giờ bước nhảy, dow+dom cùng giới hạn", () => {
    expect(parseCron("30 0 3 * * *")).toBeNull();
    expect(parseCron("0 0/30 * * * *")).toBeNull();
    expect(parseCron("0 0 3 1 * 1")).toBeNull();
    expect(parseCron("0 0 3 * 1 1")).toBeNull();
    expect(parseCron("0 0 3 * * 1-5")).toEqual({ freq: "WEEKLY", hour: 3, minute: 0, daysOfWeek: [1, 2, 3, 4, 5], daysOfMonth: "*" });
    expect(parseCron("0 0 3 L * *")).toEqual({ freq: "MONTHLY", hour: 3, minute: 0, daysOfWeek: [], daysOfMonth: "L" });
    expect(parseCron("0 0 3 * * *")).not.toBeNull();
    expect(parseCron("0 0 3 * *")).toBeNull(); // 5 trường
  });
});

describe("lib/cron-utils — describeCron (vi/en)", () => {
  it("daily đơn giản", () => {
    expect(describeCron("0 0 3 * * *", "vi")).toBe("Chạy vào lúc 03:00, hàng ngày");
    expect(describeCron("0 0 3 * * *", "en")).toBe("Runs at 03:00, every day");
  });

  it("T2–T6 dạng range và dạng danh sách", () => {
    expect(describeCron("0 30 8 * * 1-5", "vi")).toBe("Chạy vào lúc 08:30, từ Thứ Hai đến Thứ Sáu");
    expect(describeCron("0 30 8 * * 1-5", "en")).toBe("Runs at 08:30, from Monday to Friday");
    expect(describeCron("0 0 20 * * 2,4,6", "vi")).toBe("Chạy vào lúc 20:00, T3, T5, T7");
    expect(describeCron("0 0 20 * * 2,4,6", "en")).toBe("Runs at 20:00, on Tuesday, Thursday, Saturday");
  });

  it("monthly ngày cụ thể + cuối tháng", () => {
    expect(describeCron("0 30 9 1,15 * *", "vi")).toBe("Chạy vào lúc 09:30, ngày 1, 15");
    expect(describeCron("0 30 9 1,15 * *", "en")).toBe("Runs at 09:30, on days 1, 15");
    expect(describeCron("0 0 23 L * *", "vi")).toBe("Chạy vào lúc 23:00, ngày cuối cùng của tháng");
    expect(describeCron("0 0 23 L * *", "en")).toBe("Runs at 23:00, on the last day of the month");
  });

  it("bước nhảy phút/giờ và giờ danh sách", () => {
    expect(describeCron("0 0/15 * * * *", "vi")).toBe("Chạy mỗi 15 phút, hàng ngày");
    expect(describeCron("0 8 */2 * * *", "vi")).toBe("Chạy mỗi 2 giờ tại phút 08, hàng ngày");
    expect(describeCron("0 30 8,12,18 * * *", "vi")).toBe("Chạy vào lúc 08:30, 12:30, 18:30, hàng ngày");
    expect(describeCron("0 0 * * * *", "vi")).toBe("Chạy mỗi giờ tại phút 00, hàng ngày");
    expect(describeCron("0 0 * * * *", "en")).toBe("Runs hourly at minute 00, every day");
  });

  it("tháng cụ thể + không mô tả được → rỗng", () => {
    expect(describeCron("0 0 3 * 1,7 *", "vi")).toBe("Chạy vào lúc 03:00, tháng 1, tháng 7");
    expect(describeCron("0 0 3 * 1,7 *", "en")).toBe("Runs at 03:00, in January, July");
    expect(describeCron("30 0/5 3 * * *", "vi")).toBe(""); // giây ≠ 0 + phút bước nhảy không mô tả được
    expect(describeCron("0 0 3 * *", "vi")).toBe(""); // 5 trường
  });
});

describe("lib/cron-utils — validateCronLocal", () => {
  it("hợp lệ → ok", () => {
    expect(validateCronLocal("0 0 3 * * *", "vi").ok).toBe(true);
    expect(validateCronLocal("0 30 8 * * 1-5", "vi").ok).toBe(true);
    expect(validateCronLocal("0 0 3 L * ?", "vi").ok).toBe(true);
    expect(validateCronLocal("0 0/15 8-18 * * MON-FRI", "vi").ok).toBe(true);
  });

  it("5 trường / 7 trường → lỗi có số lượng", () => {
    const check = validateCronLocal("0 0 3 * *", "vi");
    expect(check.ok).toBe(false);
    expect(check.error).toContain("6");
    expect(validateCronLocal("0 0 3 * * * *", "vi").ok).toBe(false);
  });

  it("giá trị ngoài phạm vi từng trường (dow 0-7, dom 1-31, month 1-12)", () => {
    expect(validateCronLocal("0 0 24 * * *", "vi").error).toContain("giờ");
    expect(validateCronLocal("0 0 3 32 * *", "vi").error).toContain("ngày trong tháng");
    expect(validateCronLocal("0 0 3 * 13 *", "vi").error).toContain("tháng");
    expect(validateCronLocal("0 0 3 * * 8", "vi").error).toContain("thứ");
    expect(validateCronLocal("0 60 3 * * *", "vi").error).toContain("phút");
    expect(validateCronLocal("61 0 3 * * *", "vi").error).toContain("giây");
  });

  it("? và L sai vị trí bị chặn; en trả thông điệp tiếng Anh", () => {
    expect(validateCronLocal("0 ? 3 * * *", "vi").ok).toBe(false);
    expect(validateCronLocal("0 0 3 L * *", "vi").ok).toBe(true);
    expect(validateCronLocal("0 0 L * * *", "vi").ok).toBe(false);
    const en = validateCronLocal("0 0 24 * * *", "en");
    expect(en.error).toContain("hour");
  });

  it("rỗng → lỗi nhắc cú pháp 6 trường", () => {
    expect(validateCronLocal("", "vi").ok).toBe(false);
    expect(validateCronLocal("   ", "en").error).toContain("six fields");
  });
});
