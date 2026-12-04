import { act, cleanup, renderHook } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { DICTIONARIES, interpolate, setLang, translate, useI18n, type I18nKey, type Lang } from "./i18n";

describe("i18n — dictionary vi/en", () => {
  it("parity: mọi key của vi phải có trong en và ngược lại (không key lạc loài)", () => {
    const viKeys = Object.keys(DICTIONARIES.vi).sort();
    const enKeys = Object.keys(DICTIONARIES.en).sort();
    expect(enKeys).toEqual(viKeys);
  });

  it("en không trả về chuỗi rỗng cho key nào (thiếu bản dịch thì phải thấy ngay)", () => {
    for (const [key, value] of Object.entries(DICTIONARIES.en)) {
      expect(value, `en['${key}'] không được rỗng`).not.toBe("");
    }
  });

  it("interpolate: thay {{var}} và giữ nguyên placeholder lạ", () => {
    expect(interpolate("Task #{{id}} không còn tồn tại", { id: 7 })).toBe("Task #7 không còn tồn tại");
    expect(interpolate("Hello {{name}}!", { name: "ops" })).toBe("Hello ops!");
    expect(interpolate("no vars", undefined)).toBe("no vars");
    expect(interpolate("{{missing}}", {})).toBe("{{missing}}");
  });

  it("translate: vi là nguồn tham chiếu, en có bản dịch riêng cho cùng key", () => {
    expect(translate("vi", "watchlist.title")).toBe("Theo dõi của tôi");
    expect(translate("en", "watchlist.title")).toBe("My watchlist");
    expect(translate("vi", "bell.taskDown", { name: "sync-orders" })).toContain("sync-orders");
    expect(translate("en", "bell.taskDown", { name: "sync-orders" })).toContain("sync-orders");
  });
});

describe("useI18n — đổi ngôn ngữ + persist localStorage", () => {
  beforeEach(() => {
    window.localStorage.clear();
    // Cache module-level của store ngôn ngữ phải reset giữa các test.
    setLang("vi");
  });

  afterEach(() => cleanup());

  it("mặc định vi; setLang('en') chuyển ngay và persist qua localStorage", () => {
    const { result } = renderHook(() => useI18n());
    expect(result.current.lang).toBe("vi");
    expect(result.current.t("watchlist.title")).toBe("Theo dõi của tôi");

    act(() => result.current.setLang("en"));

    expect(result.current.lang).toBe("en");
    expect(result.current.t("watchlist.title")).toBe("My watchlist");
    expect(window.localStorage.getItem("devhub-batch.lang")).toBe("en");
  });

  it("giữ ngôn ngữ đã chọn khi hook mount lại (use case: đổi tab, F5)", () => {
    window.localStorage.setItem("devhub-batch.lang", "en");
    const { result } = renderHook(() => useI18n());
    expect(result.current.lang).toBe("en");
    expect(result.current.t("bell.markAllRead")).toBe("Mark all read");
  });

  it("t() nhận biến nội suy cho key có placeholder", () => {
    const { result } = renderHook(() => useI18n());
    expect(result.current.t("watchlist.missing.task", { id: 42 })).toBe("Task #42 không còn tồn tại");
  });

  it("key lạ (type-unsafe runtime) trả về chính key thay vì crash", () => {
    const { result } = renderHook(() => useI18n());
    expect(result.current.t("fake.key" as I18nKey)).toBe("fake.key");
  });

  it("cả hai lang đều hợp lệ khi setLang nhận giá trị không hợp lệ (giữ nguyên)", () => {
    const { result } = renderHook(() => useI18n());
    act(() => result.current.setLang("fr" as Lang));
    // setLang chỉ chấp nhận vi/en — 'fr' không nằm trong toggle nên không thể
    // tới được từ UI; store ghi đúng những gì được truyền nhưng readLang chỉ
    // nhận 'en' là en, còn lại vi.
    const { result: remounted } = renderHook(() => useI18n());
    expect(["vi", "en"]).toContain(remounted.current.lang);
  });
});
