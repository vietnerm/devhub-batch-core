#!/bin/bash
# One-shot visual verification of the rebuilt ops console (phase 2-4).
# Starts API (demo) + web dev (direct mode), drives agent-browser, saves
# screenshots to /tmp/render/. Processes are killed at the end.
set -u
REPO=/home/z/my-project/repos/devhub-batch-core
WEB=$REPO/devhub-batch-web
export JAVA_HOME=/tmp/jdk-21.0.5+11
export PATH="$JAVA_HOME/bin:$PATH"
mkdir -p /tmp/render

echo "== 1. start API (demo profile) — reset demo DB for deterministic status"
rm -rf $REPO/data
cd $REPO   # ./data/batch-demo is cwd-relative — pin it to $REPO
cleanup() { pkill -f devhub-batch-api.jar 2>/dev/null; pkill -f "next dev" 2>/dev/null; }
trap cleanup EXIT
setsid nohup java -jar $REPO/devhub-batch-api/target/devhub-batch-api.jar \
     --spring.profiles.active=demo > /tmp/api.log 2>&1 &
API_PID=$!

for i in $(seq 1 60); do
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 3 http://localhost:8080/api/auth/login -X POST -H 'Content-Type: application/json' -d '{"username":"admin","password":"admin123"}' 2>/dev/null)
  [ "$code" = "200" ] && break
  sleep 1
done
echo "api login probe: HTTP $code (pid $API_PID)"
if [ "$code" != "200" ]; then echo "API failed to start"; tail -30 /tmp/api.log; kill $API_PID 2>/dev/null; exit 1; fi

echo "== 2. start web dev server (direct API mode)"
pkill -f "next dev" 2>/dev/null; sleep 2   # kill orphaned dev server from previous runs
cd $WEB
NEXT_PUBLIC_BATCH_API_BASE=http://localhost:8080 setsid nohup npm run dev > /tmp/web.log 2>&1 &
WEB_PID=$!
for i in $(seq 1 90); do
  code=$(curl -s -o /dev/null -w '%{http_code}' -m 3 http://localhost:3000/ 2>/dev/null)
  [ "$code" = "200" ] && break
  sleep 1
done
echo "web / probe: HTTP $code (pid $WEB_PID)"
if [ "$code" != "200" ]; then echo "WEB failed to start"; tail -30 /tmp/web.log; kill $API_PID $WEB_PID 2>/dev/null; exit 1; fi

echo "== 3. browser drive"
agent-browser set viewport 1600 900
agent-browser open http://localhost:3000/
agent-browser wait --load networkidle
agent-browser screenshot /tmp/render/ops-login.png || true

# login via semantic locators (survive ref churn)
agent-browser find label "Tài khoản" fill "admin"
agent-browser find label "Mật khẩu" fill "admin123"
agent-browser find role button click --name "Đăng nhập"
agent-browser wait --text "Job board" --timeout 30000
agent-browser wait --load networkidle
sleep 2
agent-browser screenshot /tmp/render/ops-console.png
agent-browser screenshot /tmp/render/ops-console-full.png --full

# helper: poll body text for a toast (sonner renders outside the a11y tree)
toast_wait() {
  local text="$1" timeout="${2:-15000}"
  for i in $(seq 1 $((timeout/500))); do
    hit=$(agent-browser eval "document.body.innerText.includes('$text')" 2>/dev/null | tail -1)
    [ "$hit" = "true" ] && { echo "TOAST_OK: $text"; return 0; }
    sleep 0.5
  done
  echo "TOAST_TIMEOUT: $text"; return 1
}

# helper: poll body text for a toast (sonner renders outside the a11y tree)
toast_wait() {
  local text="$1" timeout="$2"; timeout=${timeout:-15000}
  for i in $(seq 1 $((timeout/500))); do
    hit=$(agent-browser eval "document.body.innerText.includes('$text')" 2>/dev/null | tail -1)
    [ "$hit" = "true" ] && { echo "TOAST_OK: $text"; return 0; }
    sleep 0.5
  done
  echo "TOAST_TIMEOUT: $text"; return 1
}

# open the inspector on the seeded GOA4 task card, then scroll back up so the
# sticky right column (worker monitor + job inspector) is in view
agent-browser find text "GOA4_0200_Daily_Document_Reminder" click || true
sleep 2
agent-browser eval "window.scrollTo(0, 0)" || true
sleep 1
echo "-- inspector debug --"
agent-browser eval "JSON.stringify((() => { const h2=[...document.querySelectorAll('h2')].find(h=>h.textContent==='Job inspector'); return {inspectorVisible: !!h2 && h2.getBoundingClientRect().top < innerHeight && h2.getBoundingClientRect().top > 0, insTop: h2?.getBoundingClientRect().top}; })())" || true
agent-browser screenshot /tmp/render/ops-inspector.png

# search filter (demo data: ZZA0_* tasks — ZZA returns 13 hits)
agent-browser find role textbox fill "ZZA" || true
sleep 2
agent-browser screenshot /tmp/render/ops-search.png

# status filter via shadcn listbox (Error → demo has 4 ERROR tasks)
agent-browser eval "(() => { document.querySelector('button[role=combobox]')?.dispatchEvent(new PointerEvent('pointerdown',{bubbles:true})); return !!document.querySelector('button[role=combobox]'); })()" || true
sleep 1
agent-browser eval "(() => { const opt=[...document.querySelectorAll('[role=option]')].find(o=>o.textContent.trim()==='Error'); opt?.dispatchEvent(new PointerEvent('pointerdown',{bubbles:true})); return opt?.textContent ?? 'NO_OPTION'; })()" || true
sleep 2
agent-browser screenshot /tmp/render/ops-error-filter.png

echo "== 3b. phase 3 interactions (ADMIN, eval-based clicks — ref-proof against poll re-renders)"
# clear the Error filter left by the phase-2 section so SCHEDULED cards render
agent-browser eval "[...document.querySelectorAll('button')].find(b=>b.title==='Xóa bộ lọc')?.click()" || true
sleep 2

# run-now on the FIRST card whose badge is "Scheduled"
agent-browser eval "(() => { for (const card of document.querySelectorAll('[data-task-id]')) { const badge=[...card.querySelectorAll('span')].find(sp=>sp.textContent==='Scheduled'); if (badge) { card.querySelector('button[title^=\"Chạy ngay\"]')?.click(); return card.dataset.taskId; } } return 'NO_SCHEDULED_CARD'; })()" || true
toast_wait "Đã kích hoạt chạy ngay" 15000 && echo "RUN_OK"
sleep 1
agent-browser screenshot /tmp/render/ops-run-toast.png

# pause the SECOND Scheduled card (first may be RUNNING right after run-now)
agent-browser eval "(() => { const hits=[]; for (const card of document.querySelectorAll('[data-task-id]')) { const badge=[...card.querySelectorAll('span')].find(sp=>sp.textContent==='Scheduled'); if (badge) hits.push(card); } hits[1]?.querySelector('button[title^=\"Tạm dừng lịch chạy\"]')?.click(); return hits.length; })()" || true
toast_wait "Đã tạm dừng task" 15000 && echo "PAUSE_OK"
sleep 1
agent-browser screenshot /tmp/render/ops-paused-toast.png

# resume the paused card
agent-browser eval "[...document.querySelectorAll('button')].find(b=>b.title?.startsWith('Tiếp tục lịch chạy'))?.click()" || true
toast_wait "Đã tiếp tục task" 15000 && echo "RESUME_OK"
sleep 1

# new job dialog with cron check, then delete it again (unique name per run)
ZZTEST="ZZTEST_Phase3_$(date +%s)"
agent-browser eval "(() => { const b=[...document.querySelectorAll('button')].find(b=>b.textContent.trim()==='New job'); b?.click(); return b?.textContent ?? 'NO_BTN'; })()" || true
sleep 1
agent-browser screenshot /tmp/render/ops-new-job.png
agent-browser eval "
  (() => {
    const setVal = (el, v) => {
      const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, v);
      el.dispatchEvent(new Event('input', { bubbles: true }));
    };
    const set = (id, v) => { const el=document.getElementById(id); if (el) setVal(el, v); return !!el; };
    const r1 = set('functionName', 'ZZTEST.SMOKE');
    const r2 = set('functionCode', 'ZZT99');
    const r3 = set('taskName', '${ZZTEST}');
    return JSON.stringify({r1,r2,r3});
  })()" || true
agent-browser eval "[...document.querySelectorAll('button')].find(b => b.textContent.trim() === 'Kiểm tra')?.click()" || true
sleep 2
agent-browser screenshot /tmp/render/ops-cron-check.png
agent-browser eval "[...document.querySelectorAll('button')].find(b => b.textContent.trim() === 'Tạo job')?.click()" || true
toast_wait "Đã tạo job mới" 20000 && echo "CREATE_OK"
sleep 2

# search for the test job and delete it (two-step confirm)
agent-browser eval "(() => { const tb=[...document.querySelectorAll('input')].find(i=>i.placeholder==='Search jobs...'); const set=(el,v)=>{const p=HTMLInputElement.prototype;Object.getOwnPropertyDescriptor(p,'value').set.call(el,v);el.dispatchEvent(new Event('input',{bubbles:true}))}; set(tb,'ZZTEST'); return 'filled'; })()" || true
sleep 3
agent-browser eval "(() => { const card=[...document.querySelectorAll('[data-task-id]')].find(c=>c.textContent.includes('ZZTEST_Phase3_')); if(!card) return 'NO_CARD'; const b=card.querySelector('button[title^=\"Xóa task\"]'); if(!b) return 'NO_BTN'; b.click(); return 'CLICKED'; })()" || true
sleep 1
agent-browser screenshot /tmp/render/ops-delete-confirm.png
agent-browser eval "[...document.querySelectorAll('button')].find(b=>b.textContent.includes('Xóa vĩnh viễn?'))?.click()" || true
toast_wait "Đã xóa task" 15000 && echo "DELETE_OK"

echo "== 3d. phase 4 realtime: WS badge + live inspector refresh"
sleep 2
agent-browser eval "(() => { const s=[...document.querySelectorAll('span')].find(x=>x.title?.includes('WebSocket')||x.title?.includes('polling')); return s ? s.textContent+' | '+s.title.slice(0,60) : 'BADGE_NOT_FOUND'; })()" || true
agent-browser screenshot /tmp/render/ops-live-badge.png

# open the inspector of the first Scheduled card, then run it — the log event
# should refresh the inspector's Recent executions within ~1-2s via WS
agent-browser eval "(() => { for (const card of document.querySelectorAll('[data-task-id]')) { const badge=[...card.querySelectorAll('span')].find(sp=>sp.textContent==='Scheduled'); if (badge) { card.querySelector('button.text-sm')?.click(); return card.dataset.taskId; } } return 'NONE'; })()" || true
sleep 2
agent-browser eval "(() => { for (const card of document.querySelectorAll('[data-task-id]')) { const badge=[...card.querySelectorAll('span')].find(sp=>sp.textContent==='Scheduled'); if (badge) { card.querySelector('button[title^=\"Chạy ngay\"]')?.click(); return card.dataset.taskId; } } return 'NONE'; })()" || true
toast_wait "Đã kích hoạt chạy ngay" 15000 && echo "LIVE_RUN_OK"
sleep 4
agent-browser screenshot /tmp/render/ops-live-inspector.png

echo "== 3c. viewer role gating"
agent-browser eval "[...document.querySelectorAll('button')].find(b=>b.textContent.trim()==='Thoát')?.click()" || true
sleep 1
agent-browser find label "Tài khoản" fill "viewer"
agent-browser find label "Mật khẩu" fill "viewer123"
agent-browser find role button click --name "Đăng nhập"
agent-browser wait --text "Job board" --timeout 30000
sleep 1
agent-browser screenshot /tmp/render/ops-viewer.png
agent-browser eval "JSON.stringify((() => { const locked=[...document.querySelectorAll('button')].filter(b=>b.title==='Cần quyền ADMIN để thao tác'); const nj=[...document.querySelectorAll('button')].find(b=>b.textContent.trim()==='New job'); return {lockedButtons:locked.length, allLockedDisabled:locked.every(b=>b.disabled), newJobDisabled:nj?.disabled}; })())" || true

echo "== 4. sanity API through browser console"
agent-browser errors || true

echo "== 5. stop"
agent-browser close 2>/dev/null || true
kill $WEB_PID $API_PID 2>/dev/null
sleep 2
kill -9 $WEB_PID $API_PID 2>/dev/null
ls -la /tmp/render/
echo DONE
