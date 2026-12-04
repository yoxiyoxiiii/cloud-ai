# 技术方案：异步任务组件化（cloud-common-async-task-starter + 总览聚合 + cloud-task 退役）

- 日期：2026-12-03
- 状态：定稿（拍板输入 = 2026-12-03 用户四项决定：Python 各语言自管 / 清扫引擎自管 / 统一界面=汇总+按服务下钻 / cloud-task 整体退役）
- 关联契约：`docs/superpowers/contracts/2026-12-03-async-task-component-api.md`；实施计划 `docs/superpowers/plans/2026-12-03-async-task-component.md`
- 取代：`2026-11-10-task-center-design.md`（独立服务方案）——本文 §2 记录为什么推翻、保留了什么
- 轨道判定：全栈 A 级（新组件、新表落位、删服务、聚合新端点、前端页面改造）
- 阅读前提：写给第一次接触本项目的人。「宿主」= 引入任务组件的业务服务（本轮只有 cloud-system）；「starter」= `cloud-common/` 下引依赖即生效的公共组件；「段」= 聚合响应里一个下游服务的分区。

## 1. 结论与范围

异步任务的处理与调度收进一个 Spring Boot starter（`cloud-common-async-task-starter`），任务表落在**宿主服务自己的库**，handler 跑在**宿主进程内**，提交是**进程内调用**且受调用方事务包住——任务域不再有任何跨服务调用。原独立服务 cloud-task 整体退役。前端「异步任务」页改为总览：顶部各服务 × 状态计数汇总，选服务下钻看明细，取消/重试走任务所属服务自己的接口。聚合服务 cloud-aggregate 只读汇总，不做跨服务明细归并。

本轮做：starter 全套 + cloud-system 接入（演示 handler 迁入作样板）+ 聚合总览端点 + 前端总览页 + cloud-task 退役。
本轮不做：cloud-bpmn 接入（文档给指引，§10）；Python 服务接入（各语言自管，§10）；跨服务明细归并与跨服务操作；租约/心跳；自动重试退避、SSE 推送等旧演进项。

## 2. 为什么推翻 2026-11-10 的「宿主 = 独立服务」

**当时的决定**：三个候选（system 新域 / 独立服务 / 纯 starter）里选独立服务 cloud-task:9204，理由是任务域独立伸缩、独立库，以及为「kb 大文件跨语言派发（Java 任务中心派发给 Python 执行）」预留入口（旧设计 §1 末段、§9 第 1 条）。

**变了什么**（2026-12-03 复核）：
1. 跨服务链路有两条：提交（业务服务 → Feign + 共享密钥 → cloud-task）与失败告警（cloud-task → Feign → cloud-system）。两个本可进程内闭环的动作都被切成远程调用，cloud-task 为此依赖 inner-starter 与 cloud-system-api。
2. 多节点不安全：启动恢复 `requeueRunning` 是全表口径（`WHERE status = 1`，不按执行器过滤）——任一节点启动都会把别的节点正在跑的任务重置回队列，导致同一任务两节点并发执行；本地看门狗只看本机 Future 表；超时判定用 JVM 时钟对比库里 `NOW()` 写入的时间。旧设计 §9 第 6 条自记「多实例前必须完成」。
3. 复杂度与收益不匹配：1 个部署单元、1 个独立库、2 条网关路由 + 2 条白名单、1 个 xxl-job 执行器组、1 个契约 jar，全部服务于一个演示 handler（全仓唯一 handler、唯一提交方都是演示代码）。
4. 用户决定 Python 侧各语言自管——独立服务方案的核心价值（跨语言派发）不复存在。

**结论**：宿主改为 starter；跨语言派发演进项废弃；总览接口按语言无关形态设计（Python 服务将来实现同形态摘要端点即可被聚合纳入）。

**原样保留进组件的部分**（已验证正确，不连带推翻）：表模型与三索引（`uk_type_biz` / `idx_status_create` / `idx_create_time`）；两步 CAS 认领 + 按 `executor_id` 回查；状态推进全部单语句条件写、零 `@Transactional`；协作式取消（库标志 + 检查点）；进度节流；`@Task` 注解 + 注册表重复类型 fail-fast；「首次终态失败只告警一次」判定；前端列表/详情/取消/重试交互与 e2e 场景；错误码 6xxx；权限标识与菜单种子。

## 3. 架构总览（文字版）

```
【宿主服务 cloud-system（本轮唯一接入方）】
  业务 Service ─进程内调用（调用方事务包住）─▶ spi/AsyncTaskSubmitter.submit ──▶ async_task(status=0，库=cloud_system)
  engine/PollingLoop(1s)：本机看门狗 → 容量内 listQueuedIds → claimTasks(CAS 0→1，executor_id=本机) → listClaimed → 执行池 → handler/（宿主自己的 handler）
  engine/SweepLoop(60s)：僵尸判死（库时钟 + 宽限，任意节点的行）+ 终态行保留期清理 —— 引擎自管线程，不依赖 xxl-job
  spi/TaskFailureListener ◀─ 首次终态失败 ── 宿主实现：进程内直调站内信门面 NotifySendService
  controller/AsyncTaskController（starter 内置）◀── 网关 /system/async-task/**（perms task:asyncTask:*）

【聚合服务 cloud-aggregate（只读）】
  GET /aggregate/async-task/summary：段准入预判 → 并行 N 段（静态服务表）→ 各服务 GET /async-task/summary（外部用户面 + X-User-* 透传）
  出参 { services: [ {service, gatewayPath, status, msg, data} ], total: 200 段求和 }

【前端】/task/async：顶部汇总表（点行选服务）→ 下钻该服务明细 → 取消/重试走所属服务
【退役】cloud-task 服务、cloud-task-api、库 cloud_task、xxl-job 组 5/任务 13、网关 2 路由 + 2 白名单、脚本与本地配置条目
```

## 4. 组件设计

### 4.1 模块与分包（按对象职责）

模块 `cloud-common/cloud-common-async-task-starter`，包 `com.cloudai.common.asynctask`，子包一览：

| 子包 | 放什么 | 宿主会碰吗 |
|---|---|---|
| `annotation/` | `@Task("type")` 注册注解（含 @Component 元注解） | 会（标在 handler 类上） |
| `spi/` | 宿主接入面：`TaskHandler`、`TaskContext`、`TaskCanceledException`、`TaskFailureListener`、`AsyncTaskSubmitter` | 会（实现/调用） |
| `engine/` | 内部机器：`AsyncTaskEngine`（认领/执行/看门狗/终态）、`PollingLoop`、`SweepLoop`、`AsyncTaskSweeper`（判死 + 保留期清理）、`TaskHandlerRegistry` | 不碰 |
| `service/` | `AsyncTaskSubmitService`（提交，即 `AsyncTaskSubmitter` 的实现类）、`AsyncTaskQueryService`（分页/详情/摘要）、`AsyncTaskManageService`（取消/重试） | 不碰（控制器用；宿主只通过 `spi/AsyncTaskSubmitter` 接口拿提交能力） |
| `controller/` | `AsyncTaskController`（内置管理面五端点） | 不碰 |
| `domain/` | 实体 `AsyncTask`（含 `StatusEnum`）、入参 `AsyncTaskSubmitRequest` / `AsyncTaskPageQuery`、出参 `AsyncTaskVo` / `AsyncTaskDetailVo` / `AsyncTaskSummaryVo`（继承计数基类 `AsyncTaskCountVo`）、`AsyncTaskSubmitResult`（仅 taskId，演示提交出参） | 不碰 |
| `mapper/` | `AsyncTaskMapper` 接口 + `resources/mapper/AsyncTaskMapper.xml` | 不碰 |
| `convert/` | `AsyncTaskConvert`（原生 setter 逐字段） | 不碰 |
| `config/` | `AsyncTaskAutoConfiguration`、`AsyncTaskProperties`、`ExecutorIdentity` | 配置键会碰 |

### 4.2 依赖面与激活条件

- **pom 依赖**：`cloud-common-core-starter`、`cloud-common-mybatis-starter`（表访问 + 分页插件）、`cloud-common-security-starter`（`@PreAuthorize` 生效：`@EnableMethodSecurity` 在该 starter 的 `CommonSecurityAutoConfiguration` 上，宿主的 `X-User-*` 认证链照常）。**不依赖** redis / inner / xxljob / rocketmq / 任何 `cloud-api` 模块。
- **开关**：`cloud.common.async-task.enabled`，**默认关**（`@ConditionalOnProperty` 门控整份自动装配）——不配即零装配，无库服务（aggregate / sso / gateway）即使被传递携带也不受影响。先例：`cloud-common-xxljob-starter` 的 enabled 默认关；反例：`cloud-common-rocketmq-starter` 默认开且 DAO 强依赖 JdbcTemplate，cloud-aggregate 曾因此启动即炸。
- **反向守护**：starter 自己的守护测试扫 `../../cloud-sso`、`../../cloud-gateway`、`../../cloud-aggregate` 与 `../../cloud-api/*/pom.xml`，断言都不含本 starter——无库服务不得直接依赖；api 模块不得依赖（cloud-sso 与 cloud-aggregate 都依赖 cloud-system-api，api 模块引 starter 会把它们一起带上）。
- **mapper 加载**：仓内各服务均未配 `mybatis-plus.mapper-locations`，走 MyBatis-Plus 3.5.17 默认 `classpath*:/mapper/**/*.xml`（带星号，能读 jar 内 XML）——starter 把 XML 放 `src/main/resources/mapper/AsyncTaskMapper.xml` 即被发现；接口注册靠自动装配类上的 `@MapperScan("com.cloudai.common.asynctask.mapper")`（宿主 `@MapperScan` 只扫自己的包，不能指望）。实现时验证：ApplicationContextRunner + 测试数据源，断言 mapper bean 存在且 XML 语句绑定。
- **驼峰映射**：宿主 application.yml 已显式 `map-underscore-to-camel-case: true`，组件依赖它。

### 4.3 数据模型

每接入服务自己的库一张 `async_task`，DDL 与旧设计 §4 完全相同（列、COMMENT、三索引），落位由种子脚本给（契约 §13）。`executor_id` 语义扩展为「归属标识」：认领时写入，恢复/交接/进度/终态/自动重试的条件写都按它限定（§4.5）。索引与查询路径的对应关系不变：`uk_type_biz` 提交查重 + TOCTOU 兜底；`idx_status_create` 认领扫描（status=0 等值 + create_time 升序）与状态筛选分页、看门狗与僵尸扫描（status=1 等值后行级过滤）；`idx_create_time` 无筛选默认倒序分页。摘要计数 `GROUP BY status` 走 `idx_status_create` 覆盖索引，不另建。

### 4.4 提交与事务

`spi/AsyncTaskSubmitter.submit(AsyncTaskSubmitRequest) -> Long`：校验链（类型注册 6001 → params 为 JSON 对象与范围 6002 → `biz_key` 查重 6003 + `DuplicateKeyException` 兜底 6003）→ 排队态落库。**submitter 自身不带 `@Transactional`**：MyBatis-Spring 的 SqlSession 会加入线程上活跃的 Spring 事务，没有则自动提交——所以「加入调用方事务」是自动成立的，事务边界由**调用方的业务方法**决定（业务方法 `@Transactional(rollbackFor = Exception.class)` 内调 submit，业务回滚则任务行同回滚）。不让 submitter 自带事务的原因：若它自己是 `@Transactional(REQUIRED)`，6003 异常穿过内层代理边界会把外层事务标成 rollback-only，调用方 catch 后继续走会在提交时炸 `UnexpectedRollbackException`——这是 Spring 嵌套事务的经典坑。状态推进（认领/进度/终态/重试）仍全部单语句条件写、零事务（不变）。

### 4.5 执行引擎与多节点语义

**执行器身份** `ExecutorIdentity`：默认 `hostname:server.port`（与旧实现一致），可用 `cloud.common.async-task.executor-id` 覆盖（容器化每次部署换主机名时可钉稳定值）。唯一性：同主机同端口不能绑两次，活实例间天然唯一；稳定性：同机重启身份不变，这正是「只恢复本节点任务」的前提。

**启动恢复（只动本节点）**：`requeueOwnRunning(executorId)`——`SET status=0, executor_id=NULL, start_time=NULL WHERE status=1 AND executor_id=#{本机}`。启动瞬间本机没有在途任务，凡是带本机身份的执行中行必来自上一次生命周期，全部重置是安全的。不消耗 retry_count（恢复不算重试）。别的节点的行不碰。

**优雅停机（交接优先）**：`stop()` = 停轮询 → `executor.shutdown()` → 最多等 `shutdown-wait-seconds`（默认 30）让在途 handler 跑完 → 对仍执行中的本机行执行同一条 `requeueOwnRunning` → `shutdownNow()`。被中断的旧副本后续所有写都是条件写（`status=1 AND executor_id=本机`）落空，`checkCanceled()` 读到状态非执行中即停——不会污染新认领者的数据。缩容下线因此不留孤儿；崩溃则靠启动恢复（同机）与僵尸判死（换机）。

**检查点归属比对**：`TaskContext` 持有本机 executorId，`checkCanceled()` 在原两条件（`cancel_requested=1` / 行不再执行中）之外加「`executor_id` 非空且不等于本机」——行被别的节点认领时本机副本立刻停。

**两条超时路径并存**：

| 路径 | 节奏 | 看谁的行 | 时钟 | 动作 |
|---|---|---|---|---|
| 本机看门狗（PollingLoop 每轮） | 1s | 本机 executor_id 的执行中行 | **数据库** `TIMESTAMPADD(SECOND, timeout_seconds, start_time) < NOW()` | `Future.cancel(true)` 中断线程 + 终态失败 |
| 僵尸判死（SweepLoop） | `sweep-interval-ms` 默认 60s | **任意节点**的执行中行，加 `zombie-grace-seconds`（默认 300）宽限 | 数据库 | 只能改状态（跨进程无法中断） |

旧实现看门狗用 JVM 时钟对比库时间，本轮统一改库时钟（时区/漂移不再影响判定）。本机看门狗负责「活着且是我的」快速响应与线程回收；判死负责「死了的/别人的」兜底，是唯一的跨实例兜底，不可删。

**「首次终态失败只告警一次」在三条路径都成立**（异常耗尽 / 看门狗超时 / 僵尸判死）：统一走引擎单一方法 `failTerminal(task, reason)`——`updateTerminal` 带 `status=1` 条件，affected>0 的那一方继续判定 `retry_count <= max_retries` 才回调监听器。状态 1→3 只发生一次，affected>0 也只发生一次。

**自动重试与手动重试**：语义不变（异常且未耗尽重置回队尾、retry_count+1；手动重试仅 3/4 可重试）。`requeueFailed` 条件加 `executor_id=本机`。

### 4.6 清扫自管线程——仓规例外的边界

仓规：`@Scheduled` 全量清零，新定时任务一律 xxl-job（治理权归 admin 控制台）。**本轮记档例外**：组件的周期性内部动作（僵尸判死 + 保留期清理）由组件自管线程执行，组件不依赖 xxl-job。理由：判死是正确性机制——多节点下它是唯一不依赖本机 Future 表的超时兜底，若依赖 admin 控制台在线，控制台一挂任务就永远卡在执行中；它与本就跑在引擎线程里的秒级认领、本机看门狗是同一类「服务内建运行机制」（旧设计 §5.2 对轮询的辨析同理）。

边界：① 例外只覆盖任务引擎对**自己这张表**的周期动作；业务周期任务、对账、密钥轮换等治理域任务仍一律 xxl-job。② **不得使用 Spring 计划任务注解**（starter 守护测试禁 `@Scheduled`，与仓规一致）——形态是 `SmartLifecycle` 自管单线程调度。③ 逃生口：`sweep-interval-ms=0` 关闭自管清扫，宿主若想交回 xxl-job 治理，可在 job/ 包写 `@XxlJob` 薄壳调 `AsyncTaskSweeper.sweep()`（方法公开，本轮不建薄壳）。

### 4.7 失败告警 SPI

`spi/TaskFailureListener { void onTerminalFailure(AsyncTask task, String reason); }`。引擎通过 `ObjectProvider<TaskFailureListener>` 取宿主实现，无实现则只 log.error（组件不强加告警通道）。实现方必须自吞异常（软失败，不阻断终态推进、不重试）——javadoc 写明，引擎侧再 catch 一层兜底。cloud-system 实现 `TaskAlertListener`：进程内直调 `NotifySendService.sendByCode(SendByCodeRequest, "async-task")`，模板 `task_fail_alert`（id 5 保留）、admin 角色、linkUrl `/task/async`，`reason` 截断 200。`/inner/notify/send-by-code` 端点与 `NotifyClient` 保留不动（契约 2026-11-08 §6 已转正，别的消费方可能用）。

### 4.8 内置管理面与权限

starter 内置 `AsyncTaskController`，路径 `/async-task/**`（不带 `/task`，与 bpmn 待办 `/bpmn/task/**` 严格区分；经网关 = `/system/async-task/**`）：`GET /page`、`GET /{id}`、`POST /{id}/cancel`、`POST /{id}/retry`、`GET /summary`。perms 统一 `task:asyncTask:list/cancel/retry`，**不按服务拆**（否则每接一个服务加一批菜单）。组件代码同样遵守仓规：两行式返回、`@PathVariable("id")` 显式命名、VO 出参、controller 不依赖 mapper、javadoc。

## 5. 统一总览（聚合服务）

- **落位** cloud-aggregate（只读）。复用：并行段编排 `sectionExecutor`、段准入预判（`task:asyncTask:list` 与下游 `@PreAuthorize` 同源同判）、用户头 ThreadLocal 透传、熔断同线程执行修正、段式失败状态（7001 无权限 / 7002 下游失败，复用不新增）。
- **数据通路**：聚合服务静态配置 `cloud.aggregate.async-task.services[]`（`service` = Nacos 服务名，`gateway-path` = 网关前缀；默认值入仓 cloud-aggregate `application.yml`，非密钥，Nacos 可选覆盖——local 离线模式不依赖编辑 Nacos 容器）；每提供方一个 Feign 客户端落**该提供方的 api 模块**（本轮 `cloud-system-api` 的 `AsyncTaskSummaryClient`，`GET /async-task/summary`），聚合按服务名取客户端并行调；配置里有服务名但无对应客户端 → 该段 7002（配置错误可见）。
- **镜像落位**：出参镜像 `AsyncTaskSummaryVo`（纯字段）落 `cloud-system-api domain/`——「镜像类落提供方 api 模块」里的提供方是端点所属服务 cloud-system（控制器类物理上在 starter，但服务面归 cloud-system）。聚合禁依赖 starter（会把 mybatis 依赖带进无库服务）。防漂移双保险：聚合守护测试冻结镜像字段；starter 守护测试冻结自家 VO 字段，两份清单都指向契约 §8。
- **语言无关**：摘要端点形态（契约 §6）是跨语言对齐物——Python 服务将来实现同形态 `GET /async-task/summary` 即可被纳入；Java 侧客户端声明按「Feign 归位提供方 api 模块」逐提供方新增（Python 服务接入时需为其建一个仅含镜像 + 客户端的 api 模块，沿聚合设计移交备忘第 1 条，本轮不做）。
- **口径**：各状态计数 = 该服务库 `async_task` 按状态分组计数，终态行受保留期物理清理约束（默认 30 天内）；`total` 行只对 status=200 的段求和，有段失败时总计为部分值（前端据段状态提示）。

## 6. 退役面（cloud-task 整体退役）

| 类别 | 动作 |
|---|---|
| 代码 | 删 `cloud-base/cloud-task/`、`cloud-base/cloud-api/cloud-task-api/`；两处 pom modules 摘除；cloud-system 去 `TaskSubmitClient` 注册与 task-api 依赖；cloud-system 守护测试去 `../cloud-task`、`../cloud-api/cloud-task-api` 路径；工作区 `cloud-task/pom.xml` 未提交的 rocketmq-starter 依赖随模块删除作废 |
| 网关 | 删路由 `inner-block-task`、`cloud-task`；删白名单 `/task/demo`、`/task/inner/`（成对） |
| MySQL | 建表 `cloud_system.async_task`（增量脚本，前置断言不存在）；删库 `cloud_task`（**单独脚本**，前置断言：只有 `demo-batch` 类型且无执行中行，否则停并上报；MySQL 不可用则按 SOP 验收挂起登记 handoff 不盲删）；基线：删 `cloud_task.sql`、`cloud_system.sql` 加表、xxl-job 基线去组 5/任务 13 |
| xxl-job | 删组 5 与任务 13（随删库脚本，xxl_job 库） |
| 脚本 | `scripts/dev-services.sh` 去 cloud-task 行；`backup_nacos_config.py` 端口常量去 cloud-task 条目 |
| 本地配置 | 六份 `application-local.yml` 由备份脚本再生——**不手改**；改脚本常量后下次 `dev-services.sh start` 自动去条目（需 MySQL 在线；MySQL 不可用期间残留条目无害：代码与网关都已不再解析 cloud-task） |
| Nacos | `cloud-task.yaml` 双租户删除——**不在本轮自动范围**（需停起 nacos 容器），plan 单列「等用户点头」运维步骤 |
| 文档 | CLAUDE.md 同步（拓扑/端口/任务中心段/xxl-job 段/网关段/备份 data_id 数/多胞胎表述）；旧三文档头部加「已被取代」注记（不删，翻案留痕） |

## 7. 错误处理

- 任务域错误码 **6xxx 全部沿用**（6001 类型未注册 / 6002 参数非法 / 6003 幂等键冲突 / 6004 不可取消 / 6005 不可重试 / 6006 不存在），抛出点：submitter（6001-6003）、manage service（6004-6006）。无新增。
- 聚合段状态复用 7001 / 7002；**本轮不新增聚合域码**，7003 仍空闲。
- 服务端 catch 必 log.error 记根因后转业务异常（仓规第 4 条）——组件代码同受。

## 8. 测试策略

| 层 | 内容 |
|---|---|
| starter 单测 | submitter（6001/6002/6003/键空不查重/DuplicateKey 兜底）；manage（取消两态 affected=0 → 6004、重试 6005/6006）；registry 重复类型 fail-fast；引擎（认领 affected<候选只派发实际认领行 / 自动重试边界 / 手动重试后不再自动重试且不再告警 / 三路径告警只一次 / 看门狗按库时钟判超时 / 检查点归属比对：行被别人认领 → 抛 TaskCanceledException）；恢复与交接（requeueOwnRunning 只动本机身份的行）；清扫（僵尸含宽限、只删终态）；摘要 GROUP BY；自动装配（默认关零装配 / 开后 mapper+引擎+控制器齐全，ApplicationContextRunner） |
| starter 守护 | 禁 `@Scheduled`；controller 规则（两行式/@PathVariable 显式/VO/javadoc/禁 Map）；XML 禁 `${}`、`<if>` 换行；pom 依赖面冻结（必须三项、禁止 redis/inner/xxljob/rocketmq/cloud-api）；反向：无库服务与全部 api 模块不得依赖本 starter；VO 字段清单冻结 |
| cloud-system | 守护：`@Task` 类必须落 `handler/` 包（自 cloud-task 守护迁入）；去 `../cloud-task` 引用。单测：TaskAlertListener（组装 SendByCodeRequest 字段 / 异常自吞）；TaskDemoService 改直调 submitter |
| cloud-aggregate | 守护：镜像 `AsyncTaskSummaryVo` 7 字段冻结。单测：OverviewService 段转译（200/7001/7002/无客户端 → 7002）、总计只求 200 段、预判不通过全部 7001 且不发下游 |
| 真连接冒烟 | `scripts/smoke/smoke_async_task.sh`（重写自 smoke_task_center.sh）：登录 → `POST /system/task-demo/submit` → 轮询 `GET /system/async-task/{id}` 进度递增至终态 → failPercent 任务重试耗尽失败 + admin 站内信 → 取消两态 → `GET /aggregate/async-task/summary` 断言 cloud-system 段 200 与 total |
| e2e | `run-task-center-e2e.mjs` 改 mock 路由 + 新增汇总表场景；侧边栏夹具零漂移（菜单不变） |

## 9. 实现时验证清单（机制已核实、联调须实测）

1. starter 内 `@MapperScan` + jar 内 XML 被宿主加载（ApplicationContextRunner 与 cloud-system 起服各验一次）。
2. 「加入调用方事务」：cloud-system 起服后，在一个 `@Transactional` 演示方法内 submit 后抛异常，断言任务行不落库（可临时加测试端点，验收后删）。
3. 停机交接：起服提交长任务 → 优雅停机（kill -15）→ 断言行回排队 → 重启后被重新认领执行。
4. 熔断包装下用户头 ThreadLocal 透传（沿聚合既有同线程修正，本轮新客户端同受益）。
5. `GET /async-task/summary` 与 `GET /async-task/{id}` 的路径匹配（字面量优先于路径变量）。

## 10. 移交备忘（下一轮规划前必读）

1. **cloud-bpmn 接入指引**：pom 引 starter → 入仓 `application.yml` 加 `cloud.common.async-task.enabled=true`（沿 cloud-system 本轮接入方式，local 离线模式同样生效）→ 库 `cloud_bpmn` 建 `async_task`（同一份 DDL）→ handler 落 `com.cloudai.bpmn.handler` → 守护测试加 `@Task` handler 包规则 → 可选实现 `TaskFailureListener`（bpmn 告警需走 Feign NotifyClient，因其不拥有站内信）→ 聚合静态表加一行 + `cloud-bpmn-api` 加镜像与客户端。
2. **Python 服务纳入总览**：实现同形态摘要端点；Java 侧需为其建仅含镜像 + 客户端的 api 模块（跨语言 -api jar 机制缺失，聚合设计移交备忘第 1 条）。
3. 旧演进项仍悬置：父子任务/分片、SSE 推送、任务优先级、同类型并行度、告警重试与告警提交人、自动重试退避、MQ/Redis 唤醒。
4. 若将来要把清扫交回 xxl-job：`sweep-interval-ms=0` + 宿主 job/ 薄壳调 `AsyncTaskSweeper.sweep()`。
5. `application-local.yml` 六份被 git 跟踪（提交 877c788），与 CLAUDE.md「gitignored 勿提交」不一致——与本轮无关，已上报主控单独处置；本轮这六个文件只经脚本再生、不手改。
