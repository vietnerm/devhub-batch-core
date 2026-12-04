import type { Lang } from "./i18n";

/**
 * Cron helpers cho Schedule Builder (form tạo/sửa task):
 *
 *  - buildCron/parseCron: đổi qua lại giữa biểu thức cron 6 trường (Spring
 *    5.3, giống CronCalculator phía core: sec min hour dom mon dow, dow
 *    0/7 = Chủ Nhật) và spec trực quan {tần suất, giờ, ngày chọn}.
 *  - describeCron: mô tả biểu thức bằng tiếng Việt/Anh (ngôn ngữ tự nhiên)
 *    cho phần preview realtime. Chỉ mô tả được cú pháp phổ biến — khi không
 *    mô tả được trả về "" và UI hiển thị biểu thức gốc.
 *  - validateCronLocal: kiểm tra nhanh phía client để phản hồi ngay khi gõ;
 *    vẫn luôn gửi /api/cron/check vì validator phía server (cron-utils
 *    SPRING53) mới là chuẩn.
 *
 * Pure module — không phụ thuộc React/network, test được độc lập.
 */

export type VisualFreq = "DAILY" | "WEEKLY" | "MONTHLY";

/** Spec của chế độ nhập trực quan. daysOfWeek dùng quy ước cron: 0=CN, 1=T2 … 6=T7. */
export type VisualSpec = {
  freq: VisualFreq;
  hour: number;
  minute: number;
  daysOfWeek: number[];
  daysOfMonth: string;
};

export const DEFAULT_VISUAL_SPEC: VisualSpec = {
  freq: "DAILY",
  hour: 3,
  minute: 0,
  daysOfWeek: [1, 2, 3, 4, 5],
  daysOfMonth: "1",
};

/** Thứ tự hiển thị nút ngày: T2 → CN. */
export const DOW_ORDER: number[] = [1, 2, 3, 4, 5, 6, 0];

const DOW_LABELS: Record<Lang, string[]> = {
  vi: ["Chủ Nhật", "Thứ Hai", "Thứ Ba", "Thứ Tư", "Thứ Năm", "Thứ Sáu", "Thứ Bảy"],
  en: ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"],
};

const DOW_SHORT: Record<Lang, string[]> = {
  vi: ["CN", "T2", "T3", "T4", "T5", "T6", "T7"],
  en: ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"],
};

/** Nhãn ngắn T2…CN cho nút chọn ngày trong Schedule Builder (theo ngôn ngữ). */
export const DOW_TOGGLE_LABELS = DOW_SHORT;

const MONTH_LABELS: Record<Lang, string[]> = {
  vi: Array.from({ length: 12 }, (_, i) => `tháng ${i + 1}`),
  en: [
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
  ],
};

/** Múi giờ đề xuất cho dropdown (batch job thường chạy theo giờ VN). */
export const TIMEZONES = [
  "Asia/Ho_Chi_Minh",
  "UTC",
  "Asia/Bangkok",
  "Asia/Singapore",
  "Asia/Shanghai",
  "Asia/Tokyo",
  "Asia/Seoul",
  "Asia/Kolkata",
  "Asia/Dubai",
  "Europe/London",
  "Europe/Berlin",
  "Europe/Paris",
  "Europe/Moscow",
  "America/New_York",
  "America/Chicago",
  "America/Los_Angeles",
  "Australia/Sydney",
  "Pacific/Auckland",
];

const pad2 = (n: number): string => String(n).padStart(2, "0");

function singleInt(field: string, max: number): number | null {
  if (!/^\d{1,2}$/.test(field)) return null;
  const n = Number(field);
  return n >= 0 && n <= max ? n : null;
}

/** "1,15,30" | "1-5" → danh sách số, sai cú pháp/ngoài phạm vi → null. */
function expandList(field: string, max: number): number[] | null {
  if (field.startsWith("*/")) return null; // bước nhảy không biểu diễn trực quan được
  const out: number[] = [];
  for (const token of field.split(",")) {
    const range = token.match(/^(\d{1,2})-(\d{1,2})$/);
    if (range) {
      const a = Number(range[1]);
      const b = Number(range[2]);
      if (a < 0 || b > max || a > b) return null;
      for (let i = a; i <= b; i++) out.push(i);
      continue;
    }
    const n = singleInt(token, max);
    if (n === null) return null;
    out.push(n);
  }
  return out.length > 0 ? out : null;
}

/** Biểu thức → spec trực quan. Trả null khi không biểu diễn được (giữ chế độ cron). */
export function parseCron(expr: string): VisualSpec | null {
  const fields = expr.trim().split(/\s+/);
  if (fields.length !== 6) return null;
  const [sec, min, hour, dom, month, dow] = fields;
  if (sec !== "0" || month !== "*") return null;
  const minute = singleInt(min, 59);
  const h = singleInt(hour, 23);
  if (minute === null || h === null) return null;

  const domWildcard = dom === "*" || dom === "?";
  const dowWildcard = dow === "*" || dow === "?";
  if (!domWildcard && !dowWildcard) return null; // cả hai bị giới hạn — không biểu diễn được

  if (domWildcard && dowWildcard) {
    return { freq: "DAILY", hour: h, minute, daysOfWeek: [], daysOfMonth: "*" };
  }
  if (domWildcard) {
    const days = expandList(dow, 7);
    if (!days) return null;
    return { freq: "WEEKLY", hour: h, minute, daysOfWeek: days, daysOfMonth: "*" };
  }
  // MONTHLY: dom giới hạn, dow wildcard — giữ nguyên chuỗi dom (1,15 | 1-5 | L).
  if (!/^[\d,\-L]+$/.test(dom)) return null;
  return { freq: "MONTHLY", hour: h, minute, daysOfWeek: [], daysOfMonth: dom };
}

function normalizeDom(raw: string): string {
  const dom = raw.trim();
  if (dom === "L") return "L";
  const days = expandList(dom, 31);
  if (!days) return "1";
  const uniq = [...new Set(days)].sort((a, b) => a - b);
  // Bít khoảng liền nhau thành range cho gọn: 1,2,3 → 1-3.
  const parts: string[] = [];
  let start = uniq[0];
  let prev = uniq[0];
  for (const n of uniq.slice(1)) {
    if (n === prev + 1) {
      prev = n;
      continue;
    }
    parts.push(start === prev ? `${start}` : `${start}-${prev}`);
    start = n;
    prev = n;
  }
  parts.push(start === prev ? `${start}` : `${start}-${prev}`);
  return parts.join(",");
}

/** Spec trực quan → biểu thức cron 6 trường (giây luôn = 0). */
export function buildCron(spec: VisualSpec): string {
  const min = pad2(spec.minute);
  const hour = pad2(spec.hour);
  if (spec.freq === "DAILY") {
    return `0 ${min} ${hour} * * *`;
  }
  if (spec.freq === "WEEKLY") {
    const days = [...new Set(spec.daysOfWeek)].sort((a, b) => a - b);
    const dowExpr = days.length > 0 ? days.join(",") : "*";
    return `0 ${min} ${hour} * * ${dowExpr}`;
  }
  return `0 ${min} ${hour} ${normalizeDom(spec.daysOfMonth)} * *`;
}

/* --- Mô tả ngôn ngữ tự nhiên (vi/en) ------------------------------------- */

function dowLabel(n: number, lang: Lang): string {
  const idx = n % 7; // 7 → 0 (Chủ Nhật, Spring cho phép cả hai)
  return DOW_LABELS[lang][idx];
}

function dowShort(n: number, lang: Lang): string {
  return DOW_SHORT[lang][n % 7];
}

/** Danh sách số → chuỗi gọn: "08:00, 12:00, 16:00 và 4 giá trị khác". */
function compactList(values: string[], lang: Lang, cap = 4): string {
  if (values.length <= cap) return values.join(", ");
  return `${values.slice(0, cap).join(", ")} ${
    lang === "vi" ? `và ${values.length - cap} giá trị khác` : `and ${values.length - cap} more`
  }`;
}

function expandTimes(hourField: string, minute: number): string[] {
  const hours = expandList(hourField, 23);
  if (!hours) return [];
  return hours.map((h) => `${pad2(h)}:${pad2(minute)}`);
}

function describeTime(sec: string, min: string, hour: string, lang: Lang): string {
  const at = (h: number, m: number): string => `${pad2(h)}:${pad2(m)}`;
  const minute = singleInt(min, 59);
  const hourSingle = singleInt(hour, 23);
  const secSingle = singleInt(sec, 59);

  // Giờ cụ thể + phút cụ thể → "08:00" (kèm giây nếu khác 0).
  if (minute !== null && hourSingle !== null) {
    const base = at(hourSingle, minute);
    return secSingle !== null && secSingle !== 0 ? `${base}:${pad2(secSingle)}` : base;
  }
  // Bước nhảy "*/n" hoặc "0/n" (base 0) — base khác 0 không mô tả được.
  const stepPart = (field: string): [number, number] | null => {
    const m = field.match(/^(\*|\d{1,2})\/(\d{1,2})$/);
    if (!m) return null;
    const base = m[1] === "*" ? 0 : Number(m[1]);
    return [base, Number(m[2])];
  };
  const minStep = stepPart(min);
  if (hour === "*" && minStep && minStep[0] === 0 && minStep[1] >= 1 && minStep[1] <= 59) {
    return lang === "vi" ? `mỗi ${minStep[1]} phút` : `every ${minStep[1]} minutes`;
  }
  if (hour === "*" && min === "*") {
    return lang === "vi" ? "mỗi phút" : "every minute";
  }
  // Mỗi giờ tại phút cụ thể ("0 0 * * * *").
  if (hour === "*" && minute !== null) {
    return lang === "vi" ? `mỗi giờ tại phút ${pad2(minute)}` : `hourly at minute ${pad2(minute)}`;
  }
  // Mỗi n giờ, phút cụ thể.
  const hourStep = stepPart(hour);
  if (minute !== null && hourStep && hourStep[0] === 0 && hourStep[1] >= 1 && hourStep[1] <= 23) {
    return lang === "vi"
      ? `mỗi ${hourStep[1]} giờ tại phút ${pad2(minute)}`
      : `every ${hourStep[1]} hours at minute ${pad2(minute)}`;
  }
  // Giờ dạng danh sách/khoảng + phút cụ thể.
  if (minute !== null) {
    const times = expandTimes(hour, minute);
    if (times.length > 0) return compactList(times, lang, 5);
  }
  return "";
}

function describeDom(dom: string, lang: Lang): string {
  if (dom === "*" || dom === "?") return "";
  if (dom === "L") {
    return lang === "vi" ? "ngày cuối cùng của tháng" : "on the last day of the month";
  }
  const days = expandList(dom, 31);
  if (!days) return "";
  const uniq = [...new Set(days)].sort((a, b) => a - b);
  if (lang === "vi") {
    return `ngày ${compactList(uniq.map(String), lang, 6)}`;
  }
  if (uniq.length === 1) return `on day ${uniq[0]}`;
  return `on days ${compactList(uniq.map(String), lang, 6)}`;
}

function describeMonth(month: string, lang: Lang): string {
  if (month === "*" || month === "?") return "";
  const nums = expandList(month, 12);
  const labels = nums
    ? [...new Set(nums)].sort((a, b) => a - b).map((n) => MONTH_LABELS[lang][n - 1])
    : [];
  if (labels.length === 0) return "";
  if (lang === "vi") return compactList(labels, lang, 4);
  return `in ${compactList(labels, lang, 4)}`;
}

function describeDow(dow: string, lang: Lang): string {
  if (dow === "*" || dow === "?") return "";
  const range = dow.match(/^(\d)-(\d)$/);
  if (range) {
    const a = Number(range[1]);
    const b = Number(range[2]);
    if (a <= 7 && b <= 7 && a < b) {
      return lang === "vi"
        ? `từ ${dowLabel(a, lang)} đến ${dowLabel(b, lang)}`
        : `from ${dowLabel(a, lang)} to ${dowLabel(b, lang)}`;
    }
  }
  const days = expandList(dow, 7);
  if (!days) return "";
  const uniq = [...new Set(days)].sort((a, b) => (a % 7) - (b % 7));
  if (lang === "vi") {
    return uniq.length === 1 ? dowLabel(uniq[0], lang) : compactList(uniq.map((d) => dowShort(d, lang)), lang, 7);
  }
  return `on ${compactList(uniq.map((d) => dowLabel(d, lang)), lang, 7)}`;
}

/**
 * Mô tả biểu thức cron bằng ngôn ngữ tự nhiên. Trả "" khi không mô tả được —
 * UI hiển thị biểu thức gốc thay vì mô tả sai.
 */
export function describeCron(expr: string, lang: Lang): string {
  const fields = expr.trim().split(/\s+/);
  if (fields.length !== 6) return "";
  const [sec, min, hour, dom, month, dow] = fields;
  const time = describeTime(sec, min, hour, lang);
  if (!time) return "";
  const parts: string[] = [];
  const domPart = describeDom(dom, lang);
  const monthPart = describeMonth(month, lang);
  const dowPart = describeDow(dow, lang);
  if (domPart) parts.push(domPart);
  if (monthPart) parts.push(monthPart);
  if (dowPart) parts.push(dowPart);
  const dailySuffix = lang === "vi" ? "hàng ngày" : "every day";
  if (parts.length === 0) parts.push(dailySuffix);
  const isVi = lang === "vi";
  const body = parts.join(", ");
  // Giờ cụ thể → "vào lúc 08:00"; bước nhảy/mỗi giờ → "mỗi 15 phút", "hourly at …" (không "vào lúc").
  const clockTime = !(time.startsWith("mỗi ") || time.startsWith("every ") || time.startsWith("hourly"));
  const sentence = isVi
    ? `${clockTime ? "vào lúc " : ""}${time}, ${body}`
    : `${clockTime ? `at ${time}` : time}, ${body}`;
  return `${isVi ? "Chạy" : "Runs"} ${sentence}`;
}

/* --- Kiểm tra nhanh phía client (server vẫn là chuẩn) -------------------- */

export type LocalCronCheck = { ok: boolean; error?: string };

const FIELD_NAMES: Record<Lang, string[]> = {
  vi: ["giây", "phút", "giờ", "ngày trong tháng", "tháng", "thứ trong tuần"],
  en: ["second", "minute", "hour", "day of month", "month", "day of week"],
};

/** [sec, min, hour, dom, month, dow] — Spring 5.3: dow 0-7, dom 1-31. */
const FIELD_BOUNDS: Array<[number, number]> = [
  [0, 59], [0, 59], [0, 23], [1, 31], [1, 12], [0, 7],
];

/** Spring cron cho phép tên ngày (MON…SUN) và tháng (JAN…DEC). */
const DOW_NAME_NUM: Record<string, number> = { SUN: 0, MON: 1, TUE: 2, WED: 3, THU: 4, FRI: 5, SAT: 6 };
const MONTH_NAME_NUM: Record<string, number> = {
  JAN: 1, FEB: 2, MAR: 3, APR: 4, MAY: 5, JUN: 6,
  JUL: 7, AUG: 8, SEP: 9, OCT: 10, NOV: 11, DEC: 12,
};

function fieldValue(token: string, index: number): number | null {
  if (/^\d{1,2}$/.test(token)) return Number(token);
  if (index === 5) return DOW_NAME_NUM[token.toUpperCase()] ?? null;
  if (index === 4) return MONTH_NAME_NUM[token.toUpperCase()] ?? null;
  return null;
}

function checkField(field: string, index: number, lang: Lang): string | null {
  const [lo, hi] = FIELD_BOUNDS[index];
  const name = FIELD_NAMES[lang][index];
  const wildcard = field === "*" || field === "?" || field === "L";
  if (wildcard) {
    if (field === "?" && index !== 3 && index !== 5) {
      return lang === "vi" ? `"?" chỉ dùng cho ngày trong tháng hoặc thứ` : `"?" is only allowed for day of month or day of week`;
    }
    if (field === "L" && index !== 3) {
      return lang === "vi" ? `"L" chỉ dùng cho ngày trong tháng` : `"L" is only allowed for day of month`;
    }
    return null;
  }
  const tokens = field.split(",");
  for (const token of tokens) {
    const step = token.match(/^(\*|\d{1,2})\/(\d{1,2})$/);
    if (step) {
      if (Number(step[2]) < 1) {
        return lang === "vi" ? `Bước nhảy phải >= 1 (${name})` : `Step must be >= 1 (${name})`;
      }
      continue;
    }
    const range = token.match(/^(.+)-(.+)$/);
    if (range) {
      const a = fieldValue(range[1], index);
      const b = fieldValue(range[2], index);
      if (a === null || b === null || a < lo || b > hi || a > b) {
        return lang === "vi"
          ? `${name} ngoài phạm vi ${lo}–${hi}`
          : `${name} out of range ${lo}–${hi}`;
      }
      continue;
    }
    const n = fieldValue(token, index);
    if (n === null) {
      return lang === "vi"
        ? `Ký tự không hợp lệ ở trường ${name}`
        : `Invalid characters in ${name}`;
    }
    if (n < lo || n > hi) {
      return lang === "vi"
        ? `${name} ngoài phạm vi ${lo}–${hi}`
        : `${name} out of range ${lo}–${hi}`;
    }
  }
  return null;
}

/** Kiểm tra cú pháp nhanh cho phản hồi realtime khi gõ. Không thay thế /api/cron/check. */
export function validateCronLocal(expr: string, lang: Lang): LocalCronCheck {
  const trimmed = expr.trim();
  if (!trimmed) {
    return {
      ok: false,
      error: lang === "vi"
        ? "Cron phải có 6 trường: giây phút giờ ngày tháng thứ"
        : "Cron must have six fields: second minute hour day month weekday",
    };
  }
  const fields = trimmed.split(/\s+/);
  if (fields.length !== 6) {
    return {
      ok: false,
      error: lang === "vi"
        ? `Cron cần đúng 6 trường (đang có ${fields.length}): giây phút giờ ngày tháng thứ`
        : `Cron needs exactly six fields (got ${fields.length}): second minute hour day month weekday`,
    };
  }
  for (let i = 0; i < 6; i++) {
    const error = checkField(fields[i], i, lang);
    if (error) return { ok: false, error };
  }
  return { ok: true };
}
