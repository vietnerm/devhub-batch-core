import { act, cleanup, renderHook, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useJobPrefill } from "./use-job-prefill";
import type { JobCatalogResponse, JobDescriptor } from "@/lib/batch-types";

/* --- Controllable next/navigation mock -----------------------------------
 * Mô phỏng router state của Next.js App Router: mỗi lần điều hướng (CTA
 * Link từ /jobs, router.replace dọn query...) useSearchParams trả về một
 * instance MỚI của URLSearchParams — test gán nav.params rồi rerender()
 * để tái hiện đúng chuỗi render đó.
 *
 * useRouter trả về MỘT instance ổn định (như Next thật), và replace() MÔ
 * PHỎNG ĐÚNG HỘI QUẢ: xóa params — nếu không, jobParam tồn tại mãi sẽ
 * khiến mọi rerender tiêu thụ lại (Next thật không bao giờ rơi vào trạng
 * thái đó vì replace luôn cập nhật router state).
 */
const nav = vi.hoisted(() => {
  const state = {
    params: new URLSearchParams(),
    pathname: "/",
  };
  const replace = vi.fn(() => {
    state.params = new URLSearchParams();
  });
  return Object.assign(state, { replace, router: { replace } });
});
vi.mock("next/navigation", () => ({
  useSearchParams: () => nav.params,
  usePathname: () => nav.pathname,
  useRouter: () => nav.router,
}));

const toastMock = vi.hoisted(() => ({
  info: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
}));
vi.mock("sonner", () => ({ toast: toastMock }));

const apiMock = vi.hoisted(() => vi.fn());
vi.mock("@/lib/batch-api", () => ({ api: apiMock }));

/* --- Fixtures -------------------------------------------------------------- */
const FQN = "com.devhub.batch.api.demo.DemoFlakeJob";

function jobDescriptor(overrides: Partial<JobDescriptor> & { className: string }): JobDescriptor {
  const simpleName = overrides.className.split(".").pop() ?? overrides.className;
  return {
    simpleName,
    name: simpleName,
    description: "",
    branch: { site: "ZZ", system: "A0", function: simpleName },
    params: [],
    paramsDeclared: false,
    usage: [],
    ...overrides,
  };
}

function catalogResponse(items: JobDescriptor[]): JobCatalogResponse {
  return {
    generatedAt: "2026-12-02T00:00:00Z",
    basePackages: ["com.devhub.batch.api"],
    items,
    orphans: [],
    jobCount: items.length,
    orphanCount: 0,
  };
}

function setQuery(fqn: string | null) {
  nav.params = new URLSearchParams(fqn ? { job: fqn } : {});
}

/** Navigate = CTA click từ /jobs hay router.replace dọn query: instance mới + rerender. */
function navigate(render: { rerender: () => void }, fqn: string | null) {
  setQuery(fqn);
  render.rerender();
}

beforeEach(() => {
  vi.clearAllMocks();
  nav.pathname = "/";
  setQuery(null);
});

// RTL không tự cleanup khi vitest chạy không dùng globals — hook tồn đọng
// qua các test sẽ nhân bản toast/api call (đã gặp: vòng lặp consume).
afterEach(() => cleanup());

describe("useJobPrefill — CTA 'Lên lịch cho job này' (?job=<FQN>)", () => {
  it("mở link trực tiếp /?job=<FQN>: prefill đầy đủ beanClass + functionCode + tham số mặc định, dọn query", async () => {
    setQuery(FQN);
    apiMock.mockResolvedValue(
      catalogResponse([
        jobDescriptor({
          className: FQN,
          name: "Demo Flake Job (mô tả dài)",
          branch: { site: "ZZ", system: "A0", function: "ZZA0_1301" },
          params: [
            {
              name: "rows",
              type: "number",
              required: false,
              defaultValue: "50",
              masked: false,
              description: "Số dòng sinh ra",
            },
          ],
          paramsDeclared: true,
        }),
      ]),
    );

    const { result } = renderHook(() => useJobPrefill(true));

    await waitFor(() => expect(result.current.prefill).not.toBeNull());
    expect(result.current.prefill).toEqual({
      beanClass: FQN,
      functionCode: "ZZA0_1301",
      functionName: "Demo Flake Job (mô tả dài)",
      parameters: JSON.stringify({ rows: 50 }, null, 2),
    });
    // Query bị tiêu thụ: dọn SAU khi xử lý xong — router.replace cùng
    // pathname, không tạo entry lịch sử mới.
    expect(nav.replace).toHaveBeenCalledWith("/", { scroll: false });
    expect(toastMock.info).toHaveBeenCalled();
    expect(toastMock.error).not.toHaveBeenCalled();
    expect(nav.params.has("job")).toBe(false);
  });

  it("bấm CTA từ /jobs (điều hướng client-side): query xuất hiện SAU mount vẫn được tiêu thụ", async () => {
    apiMock.mockResolvedValue(catalogResponse([jobDescriptor({ className: FQN })]));

    const view = renderHook(() => useJobPrefill(true));
    expect(view.result.current.prefill).toBeNull();
    expect(apiMock).not.toHaveBeenCalled();

    // Người dùng đang ở /jobs — chưa có query nào. Bấm CTA → URL thành /?job=<FQN>.
    navigate(view, FQN);

    await waitFor(() => expect(view.result.current.prefill).not.toBeNull());
    expect(view.result.current.prefill?.beanClass).toBe(FQN);
    expect(nav.replace).toHaveBeenCalledWith("/", { scroll: false });
    expect(toastMock.info).toHaveBeenCalled();
  });

  it("nhiều job theo package mới: lần lượt từng FQN đều prefill đúng job tương ứng", async () => {
    const FQN_A = "com.devhub.batch.api.demo.DemoFlakeJob";
    const FQN_B = "com.devhub.batch.api.demo.DemoHelloJob";
    apiMock.mockResolvedValue(
      catalogResponse([jobDescriptor({ className: FQN_A }), jobDescriptor({ className: FQN_B })]),
    );

    const view = renderHook(() => useJobPrefill(true));

    navigate(view, FQN_A);
    await waitFor(() => expect(view.result.current.prefill?.beanClass).toBe(FQN_A));

    // Form đóng (dismiss) rồi bấm CTA cho job khác.
    act(() => view.result.current.dismissPrefill());
    navigate(view, FQN_B);
    await waitFor(() => expect(view.result.current.prefill?.beanClass).toBe(FQN_B));
  });

  it("bấm lại CTA cho CÙNG job sau khi query đã dọn: vẫn mở lại form (không bị chặn consume-once)", async () => {
    apiMock.mockResolvedValue(catalogResponse([jobDescriptor({ className: FQN })]));

    const view = renderHook(() => useJobPrefill(true));
    navigate(view, FQN);
    await waitFor(() => expect(view.result.current.prefill?.beanClass).toBe(FQN));

    // router.replace đã dọn query → useSearchParams null.
    navigate(view, null);
    act(() => view.result.current.dismissPrefill());
    expect(view.result.current.prefill).toBeNull();

    // Bấm lại CTA cùng job → query set lần nữa → vẫn tiêu thụ.
    navigate(view, FQN);
    await waitFor(() => expect(view.result.current.prefill?.beanClass).toBe(FQN));
    expect(apiMock).toHaveBeenCalledTimes(2);
  });

  it("đăng nhập SAU khi mở link (isAdmin false → true): yêu cầu chờ trong URL vẫn được xử lý", async () => {
    setQuery(FQN);
    apiMock.mockResolvedValue(catalogResponse([jobDescriptor({ className: FQN })]));

    const view = renderHook((admin: boolean) => useJobPrefill(admin), { initialProps: false });

    // Chưa đăng nhập (auth chưa khôi phục / role chưa sẵn sàng) — không tiêu thụ.
    await waitFor(() => expect(apiMock).not.toHaveBeenCalled());
    expect(view.result.current.prefill).toBeNull();
    expect(nav.replace).not.toHaveBeenCalled();

    // Đăng nhập xong với quyền ADMIN → tiêu thụ query đang chờ.
    view.rerender(true);
    await waitFor(() => expect(view.result.current.prefill?.beanClass).toBe(FQN));
    expect(nav.replace).toHaveBeenCalledWith("/", { scroll: false });
  });

  it("FQN không tồn tại trong danh mục: toast lỗi rõ ràng kèm FQN, KHÔNG mở form", async () => {
    setQuery("com.devhub.batch.api.demo.GhostJob");
    apiMock.mockResolvedValue(catalogResponse([jobDescriptor({ className: FQN })]));

    const { result } = renderHook(() => useJobPrefill(true));

    await waitFor(() => expect(toastMock.error).toHaveBeenCalled());
    expect(result.current.prefill).toBeNull();
    expect(toastMock.error.mock.calls[0][0]).toContain("com.devhub.batch.api.demo.GhostJob");
    expect(toastMock.info).not.toHaveBeenCalled();
    // Vẫn dọn query dù lỗi — F5 không mở lại form rỗng.
    expect(nav.replace).toHaveBeenCalledWith("/", { scroll: false });
  });

  it("API danh mục lỗi: toast lỗi thay vì nuốt im lặng, không mở form", async () => {
    setQuery(FQN);
    apiMock.mockRejectedValue(new Error("network down"));

    const { result } = renderHook(() => useJobPrefill(true));

    await waitFor(() => expect(toastMock.error).toHaveBeenCalled());
    expect(result.current.prefill).toBeNull();
    expect(toastMock.error.mock.calls[0][0]).toContain("danh mục job");
  });

  it("không phải ADMIN: bỏ qua query hoàn toàn (không fetch, không dọn URL, không mở form)", () => {
    setQuery(FQN);
    apiMock.mockResolvedValue(catalogResponse([jobDescriptor({ className: FQN })]));

    renderHook(() => useJobPrefill(false));

    expect(apiMock).not.toHaveBeenCalled();
    expect(nav.replace).not.toHaveBeenCalled();
    expect(toastMock.info).not.toHaveBeenCalled();
  });
});
