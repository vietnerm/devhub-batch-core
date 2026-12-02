import { describe, expect, it } from "vitest";
import {
  healthLevel,
  HEALTH_LEVEL_CHIP,
  HEALTH_LEVEL_DOT,
  healthLevelKey,
  healthSuggestionKey,
} from "./health";

describe("lib/health — level tokens", () => {
  it("healthLevel: map đúng 4 level, giá trị lạ về UNKNOWN (an toàn hiển thị)", () => {
    expect(healthLevel("HEALTHY")).toBe("HEALTHY");
    expect(healthLevel("DEGRADED")).toBe("DEGRADED");
    expect(healthLevel("CRITICAL")).toBe("CRITICAL");
    expect(healthLevel("UNKNOWN")).toBe("UNKNOWN");
    expect(healthLevel(null)).toBe("UNKNOWN");
    expect(healthLevel(undefined)).toBe("UNKNOWN");
    expect(healthLevel("weird")).toBe("UNKNOWN");
    expect(healthLevel("healthy")).toBe("UNKNOWN"); // case-sensitive: server luôn gửi HOÀN TOÀN IN HOA
  });

  it("mỗi level phải có chip + dot riêng (không để trống class)", () => {
    for (const level of ["HEALTHY", "DEGRADED", "CRITICAL", "UNKNOWN"] as const) {
      expect(HEALTH_LEVEL_CHIP[level]).toContain("border-");
      expect(HEALTH_LEVEL_DOT[level]).toContain("bg-");
      expect(healthLevelKey(level)).toBe(`health.level.${level}`);
    }
  });

  it("healthSuggestionKey: code máy đọc được map đúng key i18n", () => {
    expect(healthSuggestionKey("STATUS_ERROR")).toBe("health.suggestion.STATUS_ERROR");
    expect(healthSuggestionKey("HIGH_FAILURE_RATE")).toBe("health.suggestion.HIGH_FAILURE_RATE");
    expect(healthSuggestionKey("DURATION_SLOWDOWN")).toBe("health.suggestion.DURATION_SLOWDOWN");
    expect(healthSuggestionKey("ALL_GOOD")).toBe("health.suggestion.ALL_GOOD");
  });
});
