#!/usr/bin/env bash
# 异步任务组件冒烟（契约 2026-12-03-async-task-component-api.md；取代已退役任务中心的 smoke_task_center.sh）
# 经网关全链：登录取 token → 摘要端点（含 /summary 与 /{id} 字面量匹配优先级）→ 提交 → 进度递增至成功
#   → 注入失败任务自动重试耗尽后终态失败 + admin 站内信告警 → 排队洪泛取消两态（排队直接取消 / 执行中协作取消）
#   → 聚合总览段 200 与合计 → 优雅停机交接（执行中长任务回队，重启后重新认领）。
# 断言全部走数字与 ASCII（请求体全 ASCII，规避 GBK 终端坑）；脚本只读改自己提交的任务行。
#
# 前置：MySQL 3306 / Redis 6379 在线；网关 18080、cloud-system 9202、cloud-aggregate 9205 已起（local 或 Nacos 模式均可）；
#   cloud_system.async_task 已建表（scripts/sql/2026-12-03-async-task-apply.py create）；admin 可登录（admin/admin123）。
#
# 第 8 段（停机交接）前置——Windows 下 Git Bash 无法向原生 java 进程投递 SIGTERM（kill -15 只对 MSYS 进程有效，
#   taskkill //F 是硬杀不跑关闭钩子、观察不到交接），改走 Spring Boot actuator 的 shutdown 端点做优雅停机，
#   因此 cloud-system 须带以下启动参数（脚本会按需重启一次 cloud-system，重启后恢复为不带该参数的常规形态）：
#     --management.endpoint.shutdown.enabled=true
#     --management.endpoints.web.exposure.include=health,info,shutdown
#     --cloud.common.async-task.shutdown-wait-seconds=3
#   未带参数时第 8 段 SKIP（不算失败）；该端点仅在 cloud-system 自身端口可达、不经网关——网关白名单不含 /system/actuator。
#   可选：本机有 uv + pymysql（cloud-ai-common 环境）时，在第 8 段服务下线期间直读库断言「行已回队」；没有则退化为重启后断言。
#
# 用法：bash cloud-base/scripts/smoke/smoke_async_task.sh   （退出码 0 = 全过）
set -u

ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
GW=${GW:-http://127.0.0.1:18080}
SYSTEM_PORT=9202
PASS=0
FAIL=0
TMP=/tmp/at_smoke
mkdir -p "$TMP" "$ROOT/logs"

assert() { # name expected actual
    if [ "$2" = "$3" ]; then
        echo "[PASS] $1"
        PASS=$((PASS + 1))
    else
        echo "[FAIL] $1 (expected=$2 actual=$3)"
        FAIL=$((FAIL + 1))
    fi
}

assert_contains() { # name file pattern(ERE)
    if grep -qE "$2" "$3"; then
        echo "[PASS] $1"
        PASS=$((PASS + 1))
    else
        echo "[FAIL] $1 (body missing: $2)"
        FAIL=$((FAIL + 1))
    fi
}

skip() { # name reason
    echo "[SKIP] $1 ($2)"
}

# JSON 数值字段（首次出现）："name":123 → 123；缺失输出空串
jnum() { # file name
    grep -o "\"$2\":[0-9]*" "$1" | head -1 | cut -d: -f2
}

# JSON 数值字段第 N 次出现（1=首现，2=第二次…）——聚合总览里段 data 与合计 total 同名字段并存时取位
jnum_nth() { # file name n
    grep -o "\"$2\":[0-9]*" "$1" | sed -n "${3}p" | cut -d: -f2
}

# JSON 字符串字段（首次出现）："name":"value" → value
jstr() { # file name
    grep -o "\"$2\":\"[^\"]*\"" "$1" | head -1 | cut -d'"' -f4
}

# JSON 字符串字段第 N 次出现
jstr_nth() { # file name n
    grep -o "\"$2\":\"[^\"]*\"" "$1" | sed -n "${3}p" | cut -d'"' -f4
}

# 带凭证 GET；响应体落文件，HTTP 码回显
get() { # token path file
    curl -s --max-time 15 -o "$3" -w "%{http_code}" -H "Authorization: Bearer $1" "$GW$2"
}

# 带凭证 POST（无 body）
post() { # token path file
    curl -s --max-time 15 -o "$3" -w "%{http_code}" -X POST -H "Authorization: Bearer $1" "$GW$2"
}

# 提交演示任务（请求体全 ASCII）；回显 taskId
submit_demo() { # token total failPercent
    local body
    body="{\"total\":$2,\"failPercent\":$3}"
    local code
    code=$(curl -s --max-time 15 -o "$TMP/submit.json" -w "%{http_code}" -X POST \
        -H "Authorization: Bearer $1" -H "Content-Type: application/json" -d "$body" "$GW/system/task-demo/submit")
    if [ "$code" = "200" ] && [ "$(jnum "$TMP/submit.json" code)" = "200" ]; then
        jstr "$TMP/submit.json" taskId
    else
        echo ""
    fi
}

# 按状态列出的本人演示任务 id 列表（服务端按 status 筛选，不依赖字段顺序）
ids_by_status() { # token status
    get "$1" "/system/async-task/page?pageNum=1&pageSize=50&taskType=demo-batch&submitBy=admin&status=$2" "$TMP/page_s$2.json" >/dev/null
    grep -o '"taskId":"[0-9]*"' "$TMP/page_s$2.json" | cut -d'"' -f4
}

wait_status() { # token id targetStatus maxSeconds → 0 到达 / 1 超时（最后响应体留在 $TMP/detail.json）
    local waited=0
    while [ "$waited" -lt "$4" ]; do
        get "$1" "/system/async-task/$2" "$TMP/detail.json" >/dev/null
        if [ "$(jnum "$TMP/detail.json" status)" = "$3" ]; then
            return 0
        fi
        sleep 1
        waited=$((waited + 1))
    done
    return 1
}

# 监听端口的真实 PID（Git Bash 的 $! 是 MSYS 壳进程，不可用）
port_pid() { # port
    netstat -ano | grep LISTENING | grep ":$1 " | awk '{print $NF}' | head -1
}

pid_alive() { # pid
    [ -n "$1" ] && tasklist //NH //FI "PID eq $1" 2>/dev/null | awk '{print $2}' | grep -qx "$1"
}

# 直读库（可选）：uv + pymysql 走 cloud-ai-common 环境；不可用回显空串
find_uv() {
    local candidate
    for candidate in \
        "$HOME/.conda/envs/cloud-ai/Scripts/uv.exe" \
        "$HOME/.local/bin/uv.exe" \
        "$(command -v uv 2>/dev/null || true)"; do
        if [ -n "$candidate" ] && [ -x "$candidate" ]; then
            echo "$candidate"
            return 0
        fi
    done
    return 1
}

UV_BIN="$(find_uv)" || true
db_scalar() { # sql id → 首列首行；失败回显空串
    [ -n "$UV_BIN" ] || { echo ""; return 0; }
    (cd "$ROOT" && "$UV_BIN" run --no-sync --project cloud-ai-common --quiet python -c \
        "import pymysql,sys
c=pymysql.connect(host='127.0.0.1',port=3306,user='root',password='',charset='utf8mb4')
cur=c.cursor()
cur.execute(sys.argv[1],(int(sys.argv[2]),))
row=cur.fetchone()
print('' if row is None else row[0])
c.close()" "$1" "$2" 2>/dev/null | tail -1)
}

echo "== 0. 登录 admin =="
code=$(curl -s --max-time 15 -o "$TMP/login.json" -w "%{http_code}" -X POST -H "Content-Type: application/json" \
    -d '{"account":"admin","password":"admin123"}' "$GW/sso/auth/login")
assert "0 admin login -> 200" "200" "$code"
TOKEN=$(jstr "$TMP/login.json" accessToken)
if [ -n "$TOKEN" ]; then echo "[PASS] 0 accessToken"; PASS=$((PASS + 1)); else echo "[FAIL] 0 accessToken"; FAIL=$((FAIL + 1)); fi

echo "== 1. 网关连通 + 旧任务中心路由已退役 =="
code=$(curl -s --max-time 15 -o "$TMP/ping.json" -w "%{http_code}" "$GW/system/demo/ping")
assert "1 /system/demo/ping no-token -> 200" "200" "$code"
assert_contains "1 ping body" "cloud-system running" "$TMP/ping.json"
code=$(curl -s --max-time 15 -o /dev/null -w "%{http_code}" "$GW/task/demo/ping")
assert "1 /task/demo/ping -> 404 (cloud-task route removed)" "404" "$code"
code=$(curl -s --max-time 15 -o /dev/null -w "%{http_code}" "$GW/task/async-task/page")
assert "1 /task/async-task/page -> 404 (cloud-task route removed)" "404" "$code"

echo "== 2. 服务摘要（字面量 /summary 与 /{id} 的匹配优先级）=="
code=$(get "$TOKEN" "/system/async-task/summary" "$TMP/summary.json")
assert "2 /system/async-task/summary -> 200" "200" "$code"
assert "2 body code 200 (not 6006 from /{id})" "200" "$(jnum "$TMP/summary.json" code)"
assert "2 service=cloud-system" "cloud-system" "$(jstr "$TMP/summary.json" service)"
assert_contains "2 counts are JSON numbers" '"queued":[0-9]+,"running":[0-9]+,"success":[0-9]+,"failed":[0-9]+,"canceled":[0-9]+,"total":[0-9]+' "$TMP/summary.json"

echo "== 3. 提交演示任务 total=100 =="
ID_OK=$(submit_demo "$TOKEN" 100 0)
if [ -n "$ID_OK" ]; then echo "[PASS] 3 submit -> taskId=$ID_OK"; PASS=$((PASS + 1)); else echo "[FAIL] 3 submit"; FAIL=$((FAIL + 1)); fi

echo "== 4. 轮询详情：进度单调不减直至 status=2 =="
PROGRESS_SEQ=""
if [ -n "$ID_OK" ]; then
    waited=0
    while [ "$waited" -lt 30 ]; do
        get "$TOKEN" "/system/async-task/$ID_OK" "$TMP/detail.json" >/dev/null
        p=$(jnum "$TMP/detail.json" progress)
        PROGRESS_SEQ="$PROGRESS_SEQ $p"
        if [ "$(jnum "$TMP/detail.json" status)" = "2" ]; then
            break
        fi
        sleep 1
        waited=$((waited + 1))
    done
    assert "4 final status 2 (success)" "2" "$(jnum "$TMP/detail.json" status)"
    assert "4 final progress 100" "100" "$(jnum "$TMP/detail.json" progress)"
    assert "4 retryCount 0" "0" "$(jnum "$TMP/detail.json" retryCount)"
    assert_contains "4 result json present" '"result":"\{\\"processed\\"' "$TMP/detail.json"
    # 进度序列单调不减（逐对比较）
    mono=yes
    prev=-1
    for p in $PROGRESS_SEQ; do
        if [ "$p" -lt "$prev" ]; then mono=no; fi
        prev=$p
    done
    assert "4 progress monotonic non-decreasing [$PROGRESS_SEQ ]" "yes" "$mono"
    assert "4 taskType demo-batch" "demo-batch" "$(jstr "$TMP/detail.json" taskType)"
    assert "4 submitSource cloud-system" "cloud-system" "$(jstr "$TMP/detail.json" submitSource)"
else
    skip "4 progress polling" "no taskId from step 3"
fi

echo "== 5. 注入失败 failPercent=50：自动重试耗尽 → status=3，admin 未读 +1（模板 task_fail_alert）=="
UNREAD_BEFORE=$(get "$TOKEN" "/system/notify/summary" "$TMP/notify0.json" >/dev/null; jstr "$TMP/notify0.json" unreadCount)
ID_FAIL=$(submit_demo "$TOKEN" 100 50)
if [ -n "$ID_FAIL" ]; then
    if wait_status "$TOKEN" "$ID_FAIL" 3 40; then
        assert "5 failed task reaches status 3" "3" "$(jnum "$TMP/detail.json" status)"
        RC=$(jnum "$TMP/detail.json" retryCount)
        if [ -n "$RC" ] && [ "$RC" -ge 1 ]; then
            assert "5 retryCount incremented (auto retries) $RC" "yes" "yes"
        else
            assert "5 retryCount incremented (auto retries) $RC" "yes" "no"
        fi
        assert_contains "5 errorMsg mentions failPercent=50" 'failPercent=50' "$TMP/detail.json"
    else
        assert "5 failed task reaches status 3" "3" "timeout($(jnum "$TMP/detail.json" status))"
    fi
    # 告警发送是终态推进后的软失败异步动作，给 1-2 轮余量再取未读数
    UNREAD_AFTER=""
    waited=0
    while [ "$waited" -lt 5 ]; do
        get "$TOKEN" "/system/notify/summary" "$TMP/notify1.json" >/dev/null
        UNREAD_AFTER=$(jstr "$TMP/notify1.json" unreadCount)
        if [ -n "$UNREAD_BEFORE" ] && [ -n "$UNREAD_AFTER" ] && [ "$UNREAD_AFTER" -ge $((UNREAD_BEFORE + 1)) ]; then
            break
        fi
        sleep 1
        waited=$((waited + 1))
    done
    if [ -n "$UNREAD_BEFORE" ] && [ -n "$UNREAD_AFTER" ] && [ "$UNREAD_AFTER" -ge $((UNREAD_BEFORE + 1)) ]; then
        assert "5 admin unread +1 ($UNREAD_BEFORE -> $UNREAD_AFTER)" "yes" "yes"
    else
        assert "5 admin unread +1 ($UNREAD_BEFORE -> $UNREAD_AFTER)" "yes" "no"
    fi
else
    skip "5 failure path" "submit failed"
fi

echo "== 6. 排队洪泛取消两态（并发 8：提交 10 个 100s 长任务）=="
FLOOD_IDS=""
i=0
while [ "$i" -lt 10 ]; do
    id=$(submit_demo "$TOKEN" 10000 0)
    [ -n "$id" ] && FLOOD_IDS="$FLOOD_IDS $id"
    i=$((i + 1))
done
assert "6 submitted 10 flood tasks" "10" "$(echo $FLOOD_IDS | wc -w)"
QUEUED=""
RUNNING=""
waited=0
while [ "$waited" -lt 15 ]; do
    QUEUED=$(ids_by_status "$TOKEN" 0)
    RUNNING=$(ids_by_status "$TOKEN" 1)
    if [ -n "$QUEUED" ] && [ -n "$RUNNING" ]; then
        break
    fi
    sleep 1
    waited=$((waited + 1))
done
Q1=$(echo "$QUEUED" | head -1)
R1=$(echo "$RUNNING" | head -1)
if [ -n "$Q1" ] && [ -n "$R1" ]; then
    echo "[INFO] 6 queued=$(echo $QUEUED | wc -w) running=$(echo $RUNNING | wc -w) (after ${waited}s)"
    # 排队态取消：直接置已取消
    code=$(post "$TOKEN" "/system/async-task/$Q1/cancel" "$TMP/cancel_q.json")
    assert "6 cancel queued -> 200" "200" "$code"
    assert "6 cancel queued body code 200" "200" "$(jnum "$TMP/cancel_q.json" code)"
    get "$TOKEN" "/system/async-task/$Q1" "$TMP/detail.json" >/dev/null
    assert "6 queued task status 4 immediately" "4" "$(jnum "$TMP/detail.json" status)"
    # 执行中取消：协作式——置 cancel_requested=1，handler 下一检查点（≤ 一个批次 200ms）后转已取消
    code=$(post "$TOKEN" "/system/async-task/$R1/cancel" "$TMP/cancel_r.json")
    assert "6 cancel running -> 200" "200" "$code"
    assert "6 cancel running body code 200" "200" "$(jnum "$TMP/cancel_r.json" code)"
    get "$TOKEN" "/system/async-task/$R1" "$TMP/detail.json" >/dev/null
    S=$(jnum "$TMP/detail.json" status)
    CR=$(jnum "$TMP/detail.json" cancelRequested)
    if [ "$S" = "1" ] && [ "$CR" = "1" ]; then
        assert "6 running task flagged cancel_requested=1 while still running" "1" "1"
    elif [ "$S" = "4" ]; then
        echo "[PASS] 6 running task already reached canceled before observation (checkpoint < poll interval)"
        PASS=$((PASS + 1))
    else
        assert "6 running task flagged cancel_requested=1 while still running" "1" "$S/$CR"
    fi
    if wait_status "$TOKEN" "$R1" 4 10; then
        assert "6 running task reaches status 4 (cooperative cancel)" "4" "$(jnum "$TMP/detail.json" status)"
    else
        assert "6 running task reaches status 4 (cooperative cancel)" "4" "timeout($(jnum "$TMP/detail.json" status))"
    fi
    # 终态再取消 → 6004
    code=$(post "$TOKEN" "/system/async-task/$Q1/cancel" "$TMP/cancel_again.json")
    assert "6 cancel terminal -> 6004" "6004" "$(jnum "$TMP/cancel_again.json" code)"
else
    assert "6 flood reached both queued and running states" "yes" "no (queued='$QUEUED' running='$RUNNING')"
fi
# 清理：取消全部仍在排队/执行中的洪泛任务，等引擎消化
for id in $FLOOD_IDS; do
    post "$TOKEN" "/system/async-task/$id/cancel" /dev/null >/dev/null
done
waited=0
while [ "$waited" -lt 20 ]; do
    [ -z "$(ids_by_status "$TOKEN" 0)" ] && [ -z "$(ids_by_status "$TOKEN" 1)" ] && break
    sleep 1
    waited=$((waited + 1))
done
assert "6 no active demo tasks left after cleanup" "" "$(ids_by_status "$TOKEN" 0) $(ids_by_status "$TOKEN" 1)"

echo "== 7. 聚合总览：段 200 + 段 data.service + 合计等于段计数 =="
code=$(get "$TOKEN" "/aggregate/async-task/summary" "$TMP/overview.json")
assert "7 /aggregate/async-task/summary -> 200" "200" "$code"
assert "7 body code 200" "200" "$(jnum "$TMP/overview.json" code)"
assert_contains "7 services[0] cloud-system status 200" \
    '"services":\[\{"service":"cloud-system","gatewayPath":"/system","status":200,' "$TMP/overview.json"
# 段 data 内 service 字段（第 2 次 "service" 出现 = 段 data 的；镜像类继承计数字段，字段序不依赖）
assert "7 section data.service cloud-system" "cloud-system" "$(jstr_nth "$TMP/overview.json" service 2)"
assert_contains "7 section data counts present" '"data":\{"(queued":[0-9]+|service":"cloud-system")' "$TMP/overview.json"
OVERVIEW_MATCH=yes
for f in queued running success failed canceled total; do
    if [ "$(jnum_nth "$TMP/overview.json" "$f" 1)" != "$(jnum_nth "$TMP/overview.json" "$f" 2)" ]; then
        OVERVIEW_MATCH=no
    fi
done
assert "7 total equals section counts (single service)" "yes" "$OVERVIEW_MATCH"

echo "== 8. 优雅停机交接：执行中长任务回队 → 重启后重新认领 =="
PID0=$(port_pid "$SYSTEM_PORT")
ID_LONG=$(submit_demo "$TOKEN" 10000 0)
if [ -n "$ID_LONG" ] && wait_status "$TOKEN" "$ID_LONG" 1 20; then
    get "$TOKEN" "/system/async-task/$ID_LONG" "$TMP/detail.json" >/dev/null
    START0=$(jstr "$TMP/detail.json" startTime)
    assert "8 long task running before shutdown" "1" "1"
    # 探测 shutdown 端点：GET → 405 表示端点已启用（仅接受 POST）；404 表示未启用 → SKIP
    probe=$(curl -s --max-time 5 -o /dev/null -w "%{http_code}" "http://127.0.0.1:$SYSTEM_PORT/actuator/shutdown")
    if [ "$probe" = "405" ] && [ -n "$PID0" ]; then
        code=$(curl -s --max-time 10 -o "$TMP/shutdown.json" -w "%{http_code}" -X POST "http://127.0.0.1:$SYSTEM_PORT/actuator/shutdown")
        assert "8 actuator shutdown -> 200" "200" "$code"
        # 等旧进程完全退出（端口先关、JVM 在停机等待结束后才退出——两进程同身份并存会互相重置对方的执行中行，必须等死）
        waited=0
        while [ "$waited" -lt 90 ] && pid_alive "$PID0"; do
            sleep 1
            waited=$((waited + 1))
        done
        assert "8 old process exited (${waited}s)" "no" "$(pid_alive "$PID0" && echo yes || echo no)"
        # 服务下线期间直读库：行应已回队（status 0、无执行器）
        DB_STATUS=$(db_scalar "SELECT status FROM cloud_system.async_task WHERE id = %s" "$ID_LONG")
        if [ -n "$DB_STATUS" ]; then
            assert "8 row requeued to status 0 while service down (db)" "0" "$DB_STATUS"
        else
            skip "8 row requeued while down (db peek unavailable: no uv/pymysql)" "inferred by re-claim below"
        fi
        # 重启（常规形态：不带 shutdown 端点参数）
        (cd "$ROOT/cloud-base/cloud-system/src/main/resources" && nohup java -jar ../../../target/cloud-system-1.0.0-SNAPSHOT.jar \
            --spring.profiles.active=local >> "$ROOT/logs/dev-services-cloud-system.log" 2>&1 &)
        waited=0
        while [ "$waited" -lt 120 ] && [ -z "$(port_pid "$SYSTEM_PORT")" ]; do
            sleep 1
            waited=$((waited + 1))
        done
        assert "8 cloud-system restarted and listening (${waited}s)" "yes" "$([ -n "$(port_pid "$SYSTEM_PORT")" ] && echo yes || echo no)"
        # 重新认领：status=1 且 startTime 不等于停机前的（新一次执行的开始时间）；最多等 40s（启动恢复 + 首轮认领）
        reclaimed=no
        waited=0
        while [ "$waited" -lt 40 ]; do
            get "$TOKEN" "/system/async-task/$ID_LONG" "$TMP/detail.json" >/dev/null
            if [ "$(jnum "$TMP/detail.json" status)" = "1" ] && [ "$(jstr "$TMP/detail.json" startTime)" != "$START0" ]; then
                reclaimed=yes
                break
            fi
            sleep 1
            waited=$((waited + 1))
        done
        assert "8 task re-claimed after restart (status 1, new startTime)" "yes" "$reclaimed"
        # 清理：取消长任务
        post "$TOKEN" "/system/async-task/$ID_LONG/cancel" /dev/null >/dev/null
        wait_status "$TOKEN" "$ID_LONG" 4 15 && echo "[PASS] 8 cleanup cancel long task" && PASS=$((PASS + 1)) \
            || { echo "[FAIL] 8 cleanup cancel long task"; FAIL=$((FAIL + 1)); }
        echo "[INFO] 8 cloud-system was restarted by this smoke in its regular form (local profile, no shutdown endpoint)"
    elif [ "$probe" != "405" ]; then
        skip "8 graceful shutdown handover" "actuator shutdown endpoint not enabled on cloud-system (GET probe -> $probe); start it with the flags listed in the script header"
        post "$TOKEN" "/system/async-task/$ID_LONG/cancel" /dev/null >/dev/null
        wait_status "$TOKEN" "$ID_LONG" 4 15 >/dev/null || true
    else
        skip "8 graceful shutdown handover" "cannot resolve cloud-system pid from port $SYSTEM_PORT"
    fi
else
    skip "8 graceful shutdown handover" "long task did not reach running state"
fi

echo "-----"
echo "smoke_async_task: PASS=$PASS FAIL=$FAIL"
rm -f "$TMP"/*.json
[ "$FAIL" -eq 0 ]
