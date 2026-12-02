"use client";

import { useState } from "react";
import { CheckCircle2, Database, KeyRound, Loader2, ShieldAlert, XCircle } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { completeSetup, setAuth, testDbConnection } from "@/lib/batch-api";
import type { DbTestResult, SetupStatus } from "@/lib/batch-types";

/**
 * First-run Setup — hiển thị khi API báo setupRequired (chưa có tài khoản
 * admin nào dùng được). Hai bước theo đúng luồng đã duyệt:
 *
 *  1. Kiểm tra kết nối DB (chỉ đọc, không lưu) — bước "chọn DB, nhập
 *     host/port/database/user/password; kiểm tra kết nối, quyền và schema".
 *  2. Tạo tài khoản quản trị đầu tiên bằng mã bootstrap một lần
 *     (BATCH_SETUP_TOKEN) — API lưu BCrypt và KHÓA setup vĩnh viễn ngay sau đó.
 */
export function SetupGate({ status }: { status: SetupStatus }) {
  const [setupToken, setSetupToken] = useState("");
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [confirm, setConfirm] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const [dbUrl, setDbUrl] = useState("jdbc:mysql://localhost:3306/devhub_rbac");
  const [dbUser, setDbUser] = useState("");
  const [dbPassword, setDbPassword] = useState("");
  const [dbResult, setDbResult] = useState<DbTestResult | null>(null);
  const [dbBusy, setDbBusy] = useState(false);
  const [dbError, setDbError] = useState<string | null>(null);

  async function handleDbTest(event: React.FormEvent) {
    event.preventDefault();
    setDbBusy(true);
    setDbError(null);
    setDbResult(null);
    try {
      setDbResult(await testDbConnection(setupToken, dbUrl.trim(), dbUser.trim(), dbPassword));
    } catch (e) {
      setDbError(e instanceof Error ? e.message : "Kiểm tra kết nối thất bại");
    } finally {
      setDbBusy(false);
    }
  }

  async function handleBootstrap(event: React.FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const auth = await completeSetup(setupToken, username.trim(), password, confirm);
      setAuth(auth);
    } catch (e) {
      setError(e instanceof Error ? e.message : "Khởi tạo tài khoản thất bại");
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="min-h-screen grid place-items-center bg-gradient-to-br from-sky-50/60 via-white to-stone-100 px-4 py-8">
      <Card className="w-full max-w-xl rounded-2xl shadow-sm">
        <CardHeader className="gap-2">
          <div className="mx-auto flex h-12 w-12 items-center justify-center rounded-2xl bg-sky-600 text-white">
            <ShieldAlert className="h-6 w-6" />
          </div>
          <CardTitle className="text-center text-xl">Cài đặt ban đầu — First-run Setup</CardTitle>
          <CardDescription className="text-center">
            Ứng dụng chưa có tài khoản quản trị nào dùng được (profile <b>{status.profile}</b>). Tạo admin đầu tiên
            trước khi vào Ops Console — hoàn tất xong, cổng setup này bị khóa vĩnh viễn.
          </CardDescription>
        </CardHeader>
        <CardContent className="space-y-6">
          <div className="space-y-2">
            <Label htmlFor="setup-token">Mã bootstrap một lần (BATCH_SETUP_TOKEN)</Label>
            <Input
              id="setup-token"
              value={setupToken}
              onChange={(e) => setSetupToken(e.target.value)}
              placeholder="Mã do người triển khai đặt qua biến môi trường"
              autoComplete="off"
              required
            />
            {!status.bootstrapTokenConfigured && (
              <p className="rounded-lg bg-amber-50 border border-amber-200 px-3 py-2 text-xs text-amber-800">
                Máy chủ API chưa đặt biến môi trường <b>BATCH_SETUP_TOKEN</b> — luồng setup đang bị tắt (SETUP_DISABLED).
                Đặt mã (ví dụ <code>openssl rand -hex 24</code>), khởi động lại API rồi quay lại đây.
              </p>
            )}
          </div>

          {/* Bước 1 — kiểm tra DB (chỉ đọc) */}
          <form onSubmit={handleDbTest} className="rounded-xl border border-stone-200 bg-stone-50/60 p-4 space-y-3">
            <div className="flex items-center gap-2 text-sm font-medium text-stone-700">
              <Database className="h-4 w-4 text-sky-600" />
              Bước 1 (tùy chọn) — Kiểm tra kết nối DB trước khi dùng thật
            </div>
            <p className="text-xs text-muted-foreground">
              Chỉ SELECT đếm bảng hệ thống, không ghi/xóa gì. JDBC URL ví dụ:{" "}
              <code>jdbc:mysql://host:3306/devhub_rbac</code>.
            </p>
            <div className="grid gap-3 sm:grid-cols-2">
              <div className="space-y-1.5 sm:col-span-2">
                <Label htmlFor="db-url">JDBC URL</Label>
                <Input id="db-url" value={dbUrl} onChange={(e) => setDbUrl(e.target.value)} required />
              </div>
              <div className="space-y-1.5">
                <Label htmlFor="db-user">DB user</Label>
                <Input id="db-user" value={dbUser} onChange={(e) => setDbUser(e.target.value)} autoComplete="off" />
              </div>
              <div className="space-y-1.5">
                <Label htmlFor="db-pass">DB password</Label>
                <Input
                  id="db-pass"
                  type="password"
                  value={dbPassword}
                  onChange={(e) => setDbPassword(e.target.value)}
                  autoComplete="off"
                />
              </div>
            </div>
            <Button
              type="submit"
              variant="outline"
              className="w-full"
              disabled={dbBusy || !setupToken || !status.bootstrapTokenConfigured}
            >
              {dbBusy && <Loader2 className="mr-2 h-4 w-4 animate-spin" />}
              Kiểm tra kết nối
            </Button>
            {dbError && (
              <p className="rounded-lg bg-red-50 px-3 py-2 text-xs text-red-700 border border-red-100">{dbError}</p>
            )}
            {dbResult && (
              <div className="rounded-lg border border-stone-200 bg-white px-3 py-2 text-xs space-y-1">
                <div className="flex items-center gap-2 font-medium">
                  {dbResult.connectable ? (
                    <CheckCircle2 className="h-4 w-4 text-emerald-600" />
                  ) : (
                    <XCircle className="h-4 w-4 text-red-600" />
                  )}
                  {dbResult.connectable ? "Kết nối OK" : "Kết nối thất bại"}
                  {dbResult.connectable && dbResult.productName && (
                    <Badge variant="outline" className="text-[10px]">
                      {dbResult.productName}
                      {dbResult.productVersion ? ` · ${dbResult.productVersion.slice(0, 40)}` : ""}
                    </Badge>
                  )}
                </div>
                {dbResult.connectable && (
                  <p className="text-muted-foreground">
                    Schema hệ thống: {dbResult.schemaPresent ? `có sẵn (${dbResult.taskCount ?? "?"} task)` : "chưa có — sẽ tự tạo khi app khởi động"}
                    {" · "}
                    Bảng migration: {dbResult.migrationTablePresent ? "có" : "chưa có"}
                  </p>
                )}
                {dbResult.guidance && <p className="text-amber-700">{dbResult.guidance}</p>}
                {dbResult.error && <p className="text-red-600">{dbResult.error}</p>}
              </div>
            )}
          </form>

          {/* Bước 2 — tạo admin đầu tiên */}
          <form onSubmit={handleBootstrap} className="space-y-4">
            <div className="flex items-center gap-2 text-sm font-medium text-stone-700">
              <KeyRound className="h-4 w-4 text-sky-600" />
              Bước 2 — Tạo tài khoản quản trị đầu tiên
            </div>
            <div className="space-y-2">
              <Label htmlFor="admin-user">Tên tài khoản</Label>
              <Input
                id="admin-user"
                value={username}
                onChange={(e) => setUsername(e.target.value)}
                placeholder="vd: nguyenvan-a"
                autoComplete="username"
                required
              />
            </div>
            <div className="grid gap-3 sm:grid-cols-2">
              <div className="space-y-2">
                <Label htmlFor="admin-pass">Mật khẩu mới</Label>
                <Input
                  id="admin-pass"
                  type="password"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  placeholder="Tối thiểu 10 ký tự"
                  autoComplete="new-password"
                  required
                />
              </div>
              <div className="space-y-2">
                <Label htmlFor="admin-confirm">Nhập lại mật khẩu</Label>
                <Input
                  id="admin-confirm"
                  type="password"
                  value={confirm}
                  onChange={(e) => setConfirm(e.target.value)}
                  autoComplete="new-password"
                  required
                />
              </div>
            </div>
            {error && (
              <p className="rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 border border-red-100">{error}</p>
            )}
            <Button type="submit" className="w-full bg-sky-600 hover:bg-sky-700" disabled={busy}>
              {busy && <Loader2 className="mr-2 h-4 w-4 animate-spin" />}
              Hoàn tất setup &amp; đăng nhập
            </Button>
            <p className="text-xs text-muted-foreground">
              Mật khẩu được lưu dạng BCrypt vào <code>data/setup-state.json</code> (chmod 600) và cổng setup bị khóa
              ngay sau bước này. Nếu cần mở lại, phải xóa file đó trực tiếp trên máy chủ.
            </p>
          </form>
        </CardContent>
      </Card>
    </div>
  );
}
