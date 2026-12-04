# API 契约：异步任务组件（内置管理面 + 聚合总览）

- 日期：2026-12-03（定稿）
- 设计：`docs/superpowers/specs/2026-12-03-async-task-component-design.md`
- 取代：`2026-11-10-task-center-api.md`（其 §1-§6/§11 的 cloud-task 端点随服务退役作废；§8 状态机、§9 错误码、§10 权限与菜单、§12 e2e 约定由本文承接）
- 结构约定：HTTP 恒 200，业务状态看 body `code`（`R<T>`：`{code, msg, data}`，code=200 成功）；Long 字段以 **string** 返回；日期串 `yyyy-MM-dd HH:mm:ss`；**计数（count 类）是 JSON number**
- 术语：「组件」= `cloud-common-async-task-starter`；「宿主」= 引入组件的服务（本轮只有 cloud-system）；`{svc}` = 宿主服务的网关前缀（cloud-system 为 `/system`）。「任务」一律指异步任务，与 bpmn 待办无关。
- **本轮零菜单/权限种子变化**：菜单 40/401-404、perms 四枚、通知模板 id 5、错误码段全部沿用。

## 1. 路径与鉴权总表

| 面 | 路径（网关视角） | 提供方 | 鉴权 |
|---|---|---|---|
| 任务分页 | `GET {svc}/async-task/page` | 组件内置控制器（宿主进程） | JWT + perms `task:asyncTask:list` |
| 任务详情 | `GET {svc}/async-task/{id}` | 同上 | JWT + `task:asyncTask:list` |
| 取消任务 | `POST {svc}/async-task/{id}/cancel` | 同上 | JWT + `task:asyncTask:cancel` |
| 重试任务 | `POST {svc}/async-task/{id}/retry` | 同上 | JWT + `task:asyncTask:retry` |
| 服务摘要（聚合用） | `GET {svc}/async-task/summary` | 同上 | JWT + `task:asyncTask:list`（聚合透传用户头） |
| 演示提交 | `POST /system/task-demo/submit` | cloud-system（宿主自己的端点） | JWT + `task:demo:submit` |
| 总览聚合 | `GET /aggregate/async-task/summary` | cloud-aggregate | JWT 登录即可；内部按 `task:asyncTask:list` 做段准入预判 |
| 进程内提交 | 非 HTTP：`spi/AsyncTaskSubmitter.submit(...)` | 组件 | 无（调用方事务范围，§9） |

`/inner/task/submit` 与网关 `/task/**` 路由随 cloud-task 退役**删除**；`/system/inner/notify/send-by-code` 保留不动（契约 2026-11-08 §6）。

## 2. 任务分页

`GET {svc}/async-task/page`（perms `task:asyncTask:list`），query：

| 参数 | 类型 | 必填 | 说明 |
|---|---|---|---|
| pageNum / pageSize | int | 是 / 否 | 分页（pageSize 默认 10，上限 200） |
| status | int | 否 | 0排队 1执行中 2成功 3失败 4已取消 |
| taskType | string | 否 | 类型筛选 |
| submitBy | string | 否 | 提交人筛选 |

出参 `R<PageResult<AsyncTaskVo>>`（rows 按 create_time 倒序、同秒按 id 倒序；total 沿分页口径 string）：

```json
{ "code": 200, "msg": "ok", "data": { "total": "42", "rows": [ {
  "taskId": "1042", "taskType": "demo-batch", "bizKey": null, "status": 1, "progress": 60,
  "phase": "批处理中 60/100", "retryCount": 0, "maxRetries": 3, "errorMsg": null,
  "submitBy": "admin", "submitSource": "cloud-system",
  "createTime": "2026-12-03 10:02:00", "startTime": "2026-12-03 10:02:01", "finishTime": null } ] } }
```

`AsyncTaskVo` 14 字段（冻结，前端类型名 `AsyncTaskVo`——不再叫 `TaskVo`，避免与 bpmn 待办 VO 在 TS 侧声明合并）：taskId(string)/taskType(string)/bizKey(string 可空)/status(int)/progress(int 0-100)/phase(string 可空)/retryCount(int)/maxRetries(int)/errorMsg(string 可空)/submitBy(string)/submitSource(string)/createTime(string 可空)/startTime(string 可空)/finishTime(string 可空)。

## 3. 任务详情

`GET {svc}/async-task/{id}`（perms `task:asyncTask:list`；`@PathVariable("id") Long id`）。出参 `R<AsyncTaskDetailVo>` = `AsyncTaskVo` 全字段 + 5 字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| params | string | 提交参数 JSON 原文（可空） |
| result | string | 成功结果 JSON（可空） |
| timeoutSeconds | int | 超时配置 |
| cancelRequested | int | 0/1 |
| executorId | string | 归属执行器标识（可空） |

错误码：6006。

## 4. 取消任务

`POST {svc}/async-task/{id}/cancel`（perms `task:asyncTask:cancel`），无 body，`R<Void>`。

| 当前状态 | 行为 |
|---|---|
| 0 排队 | 直接置已取消（4） |
| 1 执行中 | 置 cancel_requested=1，协作式——handler 下一检查点生效；期间状态仍执行中 |
| 2/3/4 | 6004 |

错误码：6004 / 6006。

## 5. 重试任务

`POST {svc}/async-task/{id}/retry`（perms `task:asyncTask:retry`），无 body，`R<Void>`。仅 3/4 可重试：状态回 0、retry_count+1、进度/错误/结果/取消标志/执行轨迹清空。2/0/1 → 6005；不存在 → 6006。

## 6. 服务摘要（每宿主一个，供聚合消费；语言无关形态）

`GET {svc}/async-task/summary`（perms `task:asyncTask:list`），无入参。出参 `R<AsyncTaskSummaryVo>`：

```json
{ "code": 200, "msg": "ok", "data": {
  "service": "cloud-system", "queued": 2, "running": 1, "success": 138, "failed": 12, "canceled": 3, "total": 156 } }
```

| 字段 | 类型 | 说明 |
|---|---|---|
| service | string | 提供方服务名（`spring.application.name`） |
| queued / running / success / failed / canceled | int | 各状态行数（该服务库 `async_task` 按 status 分组计数；终态行受保留期清理约束） |
| total | int | 五者之和 |

语义：**这是跨语言对齐物**——任何服务实现同形态端点即可被聚合纳入。Java 侧 Feign 客户端按提供方落其 api 模块（本轮 `cloud-system-api` 的 `AsyncTaskSummaryClient`：`@FeignClient(name="cloud-system", contextId="asyncTaskSummaryClient", path="/async-task")` + `@GetMapping("/summary")` + fallbackFactory，降级 `R.fail("cloud-system 服务不可用")`；镜像 `AsyncTaskSummaryVo` 同模块 `domain/`，7 字段纯类型无注解）。

## 7. 演示任务提交（cloud-system，前端入口，沿用）

`POST /system/task-demo/submit`（perms `task:demo:submit`），入参 `DemoTaskSubmitRequest { total?: int(1-10000，默认 100), failPercent?: int(0-100，默认 0) }`，出参 `R<{ taskId: string }>`（Java 侧 `AsyncTaskSubmitResult`，组件 `domain/`）。实现改为进程内调 `AsyncTaskSubmitter.submit`（taskType=`demo-batch`，submitBy=当前登录账号，submitSource=`cloud-system`，bizKey 不传）。错误码：6002（范围越界，本地拦截）；6001/6003 透出。

## 8. 总览聚合（cloud-aggregate）

`GET /aggregate/async-task/summary`，无入参，登录即可（无 perms 注解）；内部段准入预判 `task:asyncTask:list`。出参 `R<AsyncTaskOverviewVo>`：

```json
{ "code": 200, "msg": "ok", "data": {
  "services": [
    { "service": "cloud-system", "gatewayPath": "/system", "status": 200, "msg": "操作成功",
      "data": { "service": "cloud-system", "queued": 2, "running": 1, "success": 138, "failed": 12, "canceled": 3, "total": 156 } }
  ],
  "total": { "queued": 2, "running": 1, "success": 138, "failed": 12, "canceled": 3, "total": 156 } } }
```

| 对象 | 字段 | 类型 | 说明 |
|---|---|---|---|
| `AsyncTaskOverviewVo` | services | `AsyncTaskSectionVo[]` | 每个配置的服务一段，顺序 = 聚合配置顺序 |
| | total | `AsyncTaskCountVo` | 只对 status=200 的段求和 |
| `AsyncTaskSectionVo` | service | string | Nacos 服务名（来自聚合静态配置） |
| | gatewayPath | string | 该服务的网关前缀（来自聚合静态配置；前端据此拼明细接口 `{gatewayPath}/async-task/...`） |
| | status | int | 段状态：200 / 7001 / 7002 |
| | msg | string | 段文案 |
| | data | `AsyncTaskSummaryVo` 或 null | 仅 200 段非 null |
| `AsyncTaskCountVo` | queued/running/success/failed/canceled/total | int | 计数 |
| `AsyncTaskSummaryVo` | 继承 `AsyncTaskCountVo` + service | | 与 §6 出参同形（镜像） |

**分段失败语义**（沿工作台契约 §2 转译表，整体恒 200 + code 200）：

| 下游表现 | 段 status | 段 msg | 说明 |
|---|---|---|---|
| code=200 | 200 | 操作成功 | 正常段，计入 total |
| code=403 | 7001 | 无操作权限 | 下游 @PreAuthorize 拒绝 |
| 段准入预判不通过（未发下游） | 7001 | 无操作权限 | 无 `task:asyncTask:list` 时全部段 7001、零下游调用 |
| code=1002（fallbackFactory 降级） | 7002 | 取下游 msg（如「cloud-system 服务不可用」） | 服务没起/熔断打开期；不计入 total |
| 其它非 200 / FeignException | 7002 | 下游 msg 或「下游调用异常」 | 不计入 total |
| 配置里有服务名但无对应 Feign 客户端 | 7002 | 未配置该服务的摘要客户端 | 配置错误可见，log.error |

聚合静态配置（默认值在 cloud-aggregate 入仓的 `application.yml`——非密钥；Nacos `cloud-aggregate.yaml` 可选覆盖，覆盖时双租户同内容）：

```yaml
cloud:
  aggregate:
    async-task:
      services:
        - service: cloud-system
          gateway-path: /system
```

## 9. 进程内提交（Java 接入面，非 HTTP）

```java
public interface AsyncTaskSubmitter {
    /** 提交任务：校验链 6001 → 6002 → 6003 → 排队态落库；事务范围由调用方决定（本方法不带事务） */
    Long submit(AsyncTaskSubmitRequest request);
}
```

`AsyncTaskSubmitRequest`（组件 `domain/`）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| taskType | String | 是 | 类型码（本服务 `@Task` 注册键，≤50）；未注册 6001 |
| params | String | 否 | JSON 对象文本；非对象 6002 |
| bizKey | String | 否 | 幂等键 ≤100；非空时与 taskType 库级唯一，任意状态已存在即 6003（msg 含既有 taskId）；终态后同 key 不可再提交新行 |
| maxRetries | Integer | 否 | 默认 3（0-10） |
| timeoutSeconds | Integer | 否 | 默认 600（10-86400） |
| submitBy | String | 是 | 提交人账号（调用方从登录态显式传；无登录态上下文由调用方自定标识） |
| submitSource | String | 否 | 来源服务名；空则取 `spring.application.name` |

handler 契约（组件 `spi/`）：`@Task("type")` 标在实现 `TaskHandler` 的 public 类上（Spring bean），**必须落宿主 `handler/` 包**（守护规则）；`String taskType()`；`String execute(TaskContext ctx) throws Exception`（返回结果 JSON 文本，可空）——**实现必须幂等**（at-least-once）；取消响应 = 调 `ctx.checkCanceled()` 命中即抛 `TaskCanceledException`；进度 = `ctx.reportProgress(pct, phase)`（节流）。告警回调：`TaskFailureListener.onTerminalFailure(AsyncTask task, String reason)`，实现必须自吞异常。

## 10. 状态机与多节点语义（前端可见部分）

status 取值与进入条件沿旧契约 §8 不变（0 排队 / 1 执行中 / 2 成功 / 3 失败含超时 / 4 已取消）。新增对前端无感的语义：启动恢复与优雅停机只重置**本执行器身份**的执行中行（同机重启立即重跑）；检查点比对归属（行被别的节点认领时旧副本停）；超时判定全部用数据库时钟。前端表现：重启后执行中行可能短暂回排队——轮询逻辑无需特殊处理。

## 11. 错误码（6xxx 沿用，无新增）

| 码 | 语义 | 抛出点 |
|---|---|---|
| 6001 | 任务类型未注册 | submitter |
| 6002 | 参数非法 | submitter / 演示提交 |
| 6003 | 幂等键冲突（msg `幂等键已存在，任务ID: N`） | submitter |
| 6004 | 当前状态不允许取消 | manage |
| 6005 | 当前状态不允许重试 | manage |
| 6006 | 任务不存在 | manage |

聚合段状态复用 7001 / 7002；7003 本轮未分配。

## 12. 权限标识与菜单种子（零变化）

perms 四枚不变：`task:asyncTask:list`（分页/详情/摘要）、`task:asyncTask:cancel`、`task:asyncTask:retry`、`task:demo:submit`。菜单 40（任务中心）/ 401（异步任务，`/task/async`）/ 402 / 403 / 404 与 admin 绑定 5 行**不动**；通知模板 id 5 `task_fail_alert` 不动。页面标题文案改「异步任务总览」属前端文案，不改菜单名。

## 13. 配置键与 SQL 种子

组件配置（开关 `enabled` 放宿主入仓的 `application.yml`——非密钥，local 离线模式同样生效；其余调参可放 Nacos per-service yaml 或 `cloud-common.yaml`；仓库默认值在 `AsyncTaskProperties`）：

| 键 | 默认 | 说明 |
|---|---|---|
| `cloud.common.async-task.enabled` | false | 显式 true 才装配 |
| `cloud.common.async-task.executor-id` | 空=hostname:server.port | 执行器身份覆盖 |
| `cloud.common.async-task.poll-interval-ms` | 1000 | 认领轮询间隔 |
| `cloud.common.async-task.sweep-interval-ms` | 60000 | 清扫间隔；0 = 关闭自管清扫 |
| `cloud.common.async-task.zombie-grace-seconds` | 300 | 僵尸判死宽限 |
| `cloud.common.async-task.retention-days` | 30 | 终态行保留 |
| `cloud.common.async-task.progress-throttle-ms` | 500 | 进度写节流 |
| `cloud.common.async-task.shutdown-wait-seconds` | 30 | 停机等待在途任务 |
| `cloud.common.async-task.executor.concurrency` | 8 | 执行池 core=max |

SQL（`cloud-base/scripts/sql/`，均经 pymysql 落库、不可重放）：
- `2026-12-03-async-task-component.sql`（新）：`CREATE TABLE cloud_system.async_task`——DDL 与旧设计 §4 逐列相同（20 列全 COMMENT、三索引），前置断言表不存在。基线同步：`cloud_system.sql` 追加该表；删 `cloud_task.sql`；`2026-10-09-xxl-job-init.sql` 去组 5 与任务 13 段。
- `2026-12-03-task-center-retire.sql`（新，可独立延后）：**前置断言** `SELECT task_type, status, COUNT(*) FROM cloud_task.async_task GROUP BY task_type, status` 仅含 `demo-batch` 且无 status=1 行，否则停并上报；满足则 `DROP DATABASE cloud_task` + `DELETE FROM xxl_job.xxl_job_info WHERE id=13` + `DELETE FROM xxl_job.xxl_job_group WHERE id=5`。MySQL 不可用时按 SOP 验收挂起登记 `docs/handoff/backend.md`。

## 14. e2e 约定（cloud-e2e）

`run-task-center-e2e.mjs`（route-mock，script `e2e:taskcenter` 不进聚合）改造：mock 路由改 `/aggregate/async-task/summary`、`/system/async-task/page|{id}|{id}/cancel|{id}/retry`；**新增 S0**：汇总表渲染（段 200 行 + 总计行）→ 点行切换服务 → 明细表请求该服务 → 段 7002 行显示「不可用」且不计入总计 → 无权限段 7001 文案；S1-S6 场景语义不变只换路由。侧边栏夹具零漂移（菜单不变）。
