#!/bin/bash
# Smoke test the devhub-batch-api surface (demo profile, port 8080)
set -u
B=http://localhost:8080
T=$(curl -s -X POST $B/api/auth/login -H 'Content-Type: application/json' -d '{"username":"admin","password":"admin123"}' | python3 -c "import sys,json;print(json.load(sys.stdin)['token'])")
A="Authorization: Bearer $T"
echo "== stats/summary"
curl -s -H "$A" $B/api/stats/summary | python3 -m json.tool | head -14
echo "== tasks page (size=100, first 8 names)"
curl -s -H "$A" "$B/api/tasks?size=100" | python3 -c "
import sys,json
d=json.load(sys.stdin)
print('total:',d['total'])
for t in d['items'][:8]: print(' ',t['id'],t['taskName'],'|',t['status'],'|',t['cronExpression'])
"
echo "== search q=ZZA"
curl -s -H "$A" "$B/api/tasks?q=ZZA&size=100" | python3 -c "import sys,json;d=json.load(sys.stdin);print('total:',d['total'])"
echo "== detail id=7 (logs count)"
curl -s -H "$A" $B/api/tasks/7 | python3 -c "import sys,json;d=json.load(sys.stdin);print(d['task']['taskName'],'| logs:',len(d['recentLogs']))"
echo "== workers"
curl -s -H "$A" $B/api/workers | python3 -c "import sys,json;w=json.load(sys.stdin);print(len(w),'workers;',w[0]['workerId'],w[0]['status'],w[0]['privateIp'] if 'privateIp' in w[0] else '')"
echo "== cron check"
curl -s -H "$A" -X POST $B/api/cron/check -H 'Content-Type: application/json' -d '{"expression":"0 30 3 * * *"}' | python3 -c "import sys,json;d=json.load(sys.stdin);print('valid:',d['valid'],'| next:',d['nextRuns'][:2])"
echo "== write ops: trigger 8, pause 8, resume 8"
for op in trigger pause resume; do
  s=$(curl -s -o /dev/null -w '%{http_code}' -H "$A" -X POST $B/api/tasks/8/$op); echo "$op -> $s"
done
echo "== create + delete"
NEW=$(curl -s -H "$A" -X POST $B/api/tasks -H 'Content-Type: application/json' -d '{"taskName":"ZZTEST_Smoke_01","functionCode":"ZZTEST_01","functionName":"Smoke test","beanClass":"com.devhub.batch.api.demo.DemoHelloJob","scheduleType":"RECURRING","cronExpression":"0 */5 * * * *","timezone":"Asia/Ho_Chi_Minh","misfirePolicy":"FIRE_ONCE","priority":5}')
NID=$(echo "$NEW" | python3 -c "import sys,json;print(json.load(sys.stdin).get('id',''))")
echo "created id=$NID"
curl -s -o /dev/null -w 'delete -> %{http_code}\n' -H "$A" -X DELETE $B/api/tasks/$NID
echo "== viewer cannot write"
TV=$(curl -s -X POST $B/api/auth/login -H 'Content-Type: application/json' -d '{"username":"viewer","password":"viewer123"}' | python3 -c "import sys,json;print(json.load(sys.stdin)['token'])")
s=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $TV" -X POST $B/api/tasks/8/pause); echo "viewer pause -> $s (expect 403)"
echo "== WS handshake"
code=$(curl -s -o /dev/null -w '%{http_code}' -m 3 -H "Connection: Upgrade" -H "Upgrade: websocket" -H "Sec-WebSocket-Version: 13" -H "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==" "http://localhost:8080/ws/events?token=$T")
echo "ws upgrade -> $code (101 expected; 400/401 = auth/path issue)"
echo DONE
