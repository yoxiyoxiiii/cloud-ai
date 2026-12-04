# 实施计划：异步任务组件化（starter + cloud-system 接入 + 聚合总览 + cloud-task 退役）

- 日期：2026-12-03
- 关联：设计 `docs/superpowers/specs/2026-12-03-async-task-component-design.md`；契约 `docs/superpowers/contracts/2026-12-03-async-task-component-api.md`——两文档已定稿，本计划是唯一实施依据；冲突时以契约为准，仍歧义回报主控问架构
- 轨道判定：全栈 A 级；取代 `2026-11-10-task-center.md`
- 本仓 agent 不做任何 git 提交——工作树改动留给主控处置；工作区 `cloud-system/.../SystemApplication.java` 有用户未提交的 `@author jy-root` 一行，**改该文件时必须保留**
- 开工前置：`docs/handoff/ai.md` 的欠账与本轮无关，不阻塞；MySQL 当前不可用（3306 拒连）——涉及落库的验收按 SOP「验收挂起规则」登记 `docs/handoff/backend.md`，单测/守护/构建不得挂起

## 0. 任务总览与执行顺序

```
后端章（顺序执行，前序是后序的编译/测试前提）
B1 starter 骨架 ─▶ B2 domain+mapper+DDL ─▶ B3 引擎 ─▶ B4 service+controller ─▶ B5 system-api 镜像+客户端
   ─▶ B6 cloud-system 接入（含守护改） ─▶ B7 聚合总览 ─▶ B8 cloud-task 退役 ─▶ B9 冒烟 ─▶ B10 文档
前端章（与后端并行，契约即对齐物；全 route-mock）
F1 types+api ─▶ F2 总览页 ─▶ F3 e2e
```

B8 必须在 B6 之后：cloud-system 守护测试写死了 `../cloud-task` 路径，先删目录会让守护红。前端零后端依赖。

## 1. 后端章

约定：下文 `starter/` = `cloud-base/cloud-common/cloud-common-async-task-starter/`，包根 `com.cloudai.common.asynctask`；`system/` = `cloud-base/cloud-system/src/main/java/com/cloudai/system/`；`sysapi/` = `cloud-base/cloud-api/cloud-system-api/src/main/java/com/cloudai/system/api/`。MVN 用 `D:/software/apache-maven-3.8.4/bin/mvn`。

### B1 starter 骨架与守护测试

| 文件 | 内容 |
|---|---|
| `cloud-base/cloud-common/pom.xml`（改） | modules 加 `cloud-common-async-task-starter`（紧随 `cloud-common-inner-starter` 之后） |
| `cloud-base/pom.xml`（改） | `<dependencyManagement>` 加本 starter 的 GAV（紧随 `cloud-common-inner-starter` 条目，版本 `${project.version}`——子模块引依赖免版本号） |
| `starter/pom.xml`（新） | parent cloud-common；依赖**仅** `cloud-common-core-starter`、`cloud-common-mybatis-starter`、`cloud-common-security-starter`；test：`spring-boot-starter-test`、H2（test scope，自动装配测试用内存库——实现时验证 MP 分页插件与 H2 兼容，不兼容则改 ApplicationContextRunner 只验 bean 注册不执行 SQL） |
| `starter/src/main/java/com/cloudai/common/asynctask/config/AsyncTaskProperties.java`（新） | `@ConfigurationProperties("cloud.common.async-task")`，九键按契约 §13（`executorId` 可空、`sweepIntervalMs` 可 0） |
| `.../config/ExecutorIdentity.java`（新） | `hostname:server.port` 解析；`executor-id` 非空则覆盖；取不到主机名回退 `unknown-host:port`；注册为 bean |
| `.../config/AsyncTaskAutoConfiguration.java`（新） | `@AutoConfiguration` + `@ConditionalOnProperty(prefix="cloud.common.async-task", name="enabled", havingValue="true")` + `@EnableConfigurationProperties` + **`@MapperScan("com.cloudai.common.asynctask.mapper")`**；本任务只装配骨架（Properties、Identity、Clock），引擎/服务 bean 在 B3/B4 加入 |
| `starter/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`（新） | 注册上述自动装配类 |
| `starter/src/test/java/com/cloudai/common/asynctask/ArchitectureGuardTest.java`（新） | 规则：① 全模块禁 `@Scheduled`；② controller 两行式 / `@PathVariable` 显式命名 / 返回 VO / 方法 javadoc / 禁 Map；③ mapper XML 禁 `${}`、`<if>` 体换行；④ pom 必须依赖三个 starter、禁止 redis/inner/xxljob/rocketmq 与任何 `cloud-api` 工件；⑤ 反向：`../../cloud-sso`、`../../cloud-gateway`、`../../cloud-aggregate`、`../../cloud-api/*/pom.xml` 均不得含 `cloud-common-async-task-starter`；⑥ VO 字段名集合冻结（`AsyncTaskVo` 14 / `AsyncTaskDetailVo` +5 / `AsyncTaskSummaryVo` 7 / `AsyncTaskCountVo` 6，清单见契约 §2 §3 §6 §8） |
| `.../config/AsyncTaskAutoConfigurationTest.java`（新） | ApplicationContextRunner：未开 enabled → 零 bean；开后 → Properties/Identity/mapper bean 存在（B3/B4 逐步补引擎与控制器断言） |

**验收**：`mvn -f cloud-base/pom.xml clean install -pl cloud-common/cloud-common-async-task-starter -am` 绿；自动装配测试两条绿；手动往任一 Java 文件加 `@Scheduled` 守护变红后撤回。

### B2 domain + mapper + DDL

| 文件 | 内容 |
|---|---|
| `starter/.../domain/AsyncTask.java`（新） | 20 列映射（旧 cloud-task 实体原样迁）；不继承 BaseEntity（无 deleted）；嵌套 `StatusEnum{QUEUED(0)/RUNNING(1)/SUCCESS(2)/FAILED(3)/CANCELED(4)}` |
| `.../domain/AsyncTaskCountVo.java`、`AsyncTaskSummaryVo.java`（extends Count + `service`）、`AsyncTaskVo.java`、`AsyncTaskDetailVo.java`、`AsyncTaskSubmitRequest.java`、`AsyncTaskSubmitResult.java`（`taskId`）、`AsyncTaskPageQuery.java`（extends PageQuery）（新） | 字段按契约 §2/§3/§6/§9 逐字 |
| `.../mapper/AsyncTaskMapper.java` + `starter/src/main/resources/mapper/AsyncTaskMapper.xml`（新） | 自 cloud-task 原样迁入后**改五处**：① `requeueRunning` → `requeueOwnRunning(executorId)`：`SET status=0, executor_id=NULL, start_time=NULL, update_time=NOW() WHERE status=1 AND executor_id=#{executorId}`；② `updateProgress`/`updateTerminal`/`requeueFailed` 的 WHERE 加 `<if test="executorId != null">AND executor_id = #{executorId}</if>`（看门狗/执行线程/自动重试传本机 id；僵尸判死传行自带 id，NULL 时不加条件）；③ 新增 `listOwnTimedOutIds(executorId)`：`WHERE status=1 AND executor_id=#{executorId} AND TIMESTAMPADD(SECOND, timeout_seconds, start_time) < NOW()`；④ 新增 `countGroupByStatus()`：`SELECT status, COUNT(*) cnt FROM async_task GROUP BY status`（resultType Map → 服务层转 VO；或专用 `StatusCount` 投影）；⑤ 删 `requeueRunning`。XML 头注保留「无 deleted 列」与「认领 LIMIT 是取数语义」两条记档 |
| `.../convert/AsyncTaskConvert.java`（新） | 原生 setter 逐字段：toVo / toDetailVo / toSummary(service, counts) |
| `cloud-base/scripts/sql/2026-12-03-async-task-component.sql`（新） | 头部前置断言 `SHOW TABLES IN cloud_system LIKE 'async_task'` 应 0 行；`CREATE TABLE cloud_system.async_task`（DDL = 旧设计 §4 逐列 COMMENT + 三索引 + 头注索引取舍）；不可重放声明 |
| `cloud-base/scripts/sql/cloud_system.sql`（基线，改） | 追加该表 DDL 段 |
| `cloud-base/scripts/sql/cloud_task.sql`（删） | 整文件删除 |
| `cloud-base/scripts/sql/2026-10-09-xxl-job-init.sql`（基线，改） | 删组 5 与任务 13 种子段 |
| `starter/src/test/.../mapper/MapperXmlBindingTest.java`、`.../service/AsyncTaskConvertTest.java`（新） | XML 语句 id 与接口方法绑定全量清单（含新增两条、去掉 requeueRunning）；convert 字段逐一断言 |

**验收**：构建绿；MySQL 在线则经 pymysql 跑增量脚本并 `SHOW CREATE TABLE cloud_system.async_task` 三索引在——不在线则登记 handoff（§3）。

### B3 引擎（SPI + 注册表 + 执行 + 轮询 + 清扫）

| 文件 | 内容 |
|---|---|
| `.../annotation/Task.java`（新） | 自 cloud-task 原样迁（`@Component` 元注解、`value` 类型码） |
| `.../spi/TaskHandler.java`、`TaskCanceledException.java`、`TaskFailureListener.java`、`AsyncTaskSubmitter.java`（新） | 接口签名按契约 §9；javadoc 写明 handler 必须幂等、listener 必须自吞异常 |
| `.../spi/TaskContext.java`（新） | 自 cloud-task 迁入，构造加 `executorId`；`checkCanceled()` 第三个条件「`executor_id` 非空且 ≠ 本机」→ 抛 TaskCanceledException；`reportProgress` 调带 executorId 的 `updateProgress` |
| `.../service/AsyncTaskSubmitService.java`（新，implements AsyncTaskSubmitter） | 自 cloud-task TaskSubmitService 迁入；**类上不加 `@Transactional`**（原因见设计 §4.4）；`submitSource` 空则取 `spring.application.name`；校验链 6001→6002→6003 + DuplicateKeyException 兜底（catch 先 log.error） |
| `.../engine/TaskHandlerRegistry.java`（新） | 原样迁（SmartInitializingSingleton 收集、重复 type fail-fast、`containsType`/`get`） |
| `.../engine/AsyncTaskEngine.java`（新） | 迁入后改：① 注入 `ExecutorIdentity`、`ObjectProvider<TaskFailureListener>`；② 终态写全部带本机 executorId；③ **三路径统一走 `failTerminal(task, reason)`**：`affected = updateTerminal(..., FAILED, reason, null)` → `affected>0 && retryCount<=maxRetries` 才遍历 listener（try/catch log.error 兜底）——异常耗尽 / 看门狗超时 / 僵尸判死都只调它；④ `checkTimeouts()` 改为 `mapper.listOwnTimedOutIds(executorId)` 交 DB 判超时，与本机 `runningTasks` 取交集后 `Future.cancel(true)` + `failTerminal`——**不再用 JVM 时钟**；⑤ `dispatch` 记录 Future 到 `runningTasks`，`run` 的 finally 收拢 |
| `.../engine/AsyncTaskSweeper.java`（新） | 从 cloud-task TaskSweepJobHandler 抽出 `int[] sweep()`：返回 {zombies, deleted}；僵尸 `listZombieRunning`（宽限秒数取 `zombie-grace-seconds`，取数上限 200）→ `updateTerminal(row.executorId, FAILED, "执行超时（僵尸兜底）")` → affected>0 走 listener 频控判定；保留期 `deleteTerminalBefore(now - retentionDays, 200)`。异常 log.error 后上抛 |
| `.../engine/PollingLoop.java`（新） | SmartLifecycle；`start()`：先 `requeueOwnRunning(myId)`（log 恢复行数）→ 单线程守护调度器 `scheduleWithFixedDelay(pollOnce, pollIntervalMs)`；`pollOnce`：`engine.checkTimeouts()` → 容量 → `listQueuedIds` → `claimTasks(ids, myId)` → `listClaimed` → `dispatch`，整体 try/catch log.error；`stop()`：停调度 → `engine.shutdownGracefully()`（见下行） |
| `.../engine/SweepLoop.java`（新） | SmartLifecycle；`sweepIntervalMs==0` 不起线程（log 一行）；否则守护单线程 `scheduleWithFixedDelay(sweeper::sweep, interval, interval)`；异常吞（上抛会终止后续调度） |
| `AsyncTaskEngine.shutdownGracefully()` | `executor.shutdown()` → `awaitTermination(shutdownWaitSeconds)` → `mapper.requeueOwnRunning(myId)` → `shutdownNow()`；顺序不可换（先交接再中断，被中断副本的后续写因条件写落空） |
| `.../config/AsyncTaskAutoConfiguration.java`（改） | 加装 Registry / Engine / Sweeper / PollingLoop / SweepLoop / AsyncTaskSubmitService / Clock bean |
| 单测（新） | `engine/TaskHandlerRegistryTest`（迁入）；`engine/AsyncTaskEngineTest`（迁入 + 新增：三路径告警各只一次、看门狗只处理 listOwnTimedOutIds 返回的 id、检查点归属）；`engine/PollingLoopTest`（start 只 requeue 本机 id；认领 affected<候选只派发实际认领行；stop 顺序：shutdown→await→requeue→shutdownNow 用 mock 验调用序）；`engine/AsyncTaskSweeperTest`（僵尸含 300s 宽限——由 SQL 保证，mock 层断言调用参数；只删终态）；`spi/TaskContextTest`（归属比对三分支）；`service/AsyncTaskSubmitServiceTest`（迁入 + submitSource 默认 application name） |

**易错点**（`updateTerminal` 的归属条件——看门狗与执行线程必传本机 id，判死传行自带 id）：

```xml
UPDATE async_task <set>...</set>
 WHERE id = #{id} AND status = 1
 <if test="executorId != null">
     AND executor_id = #{executorId}
 </if>
```

**验收**：构建绿，上述单测全绿；自动装配测试补断言：开后引擎/轮询/清扫/submitter bean 齐全。

### B4 service + 内置 controller

| 文件 | 内容 |
|---|---|
| `.../service/AsyncTaskQueryService.java`（新） | `pageList(AsyncTaskPageQuery)`、`findById(id)`（6006）、`summary()`（`countGroupByStatus` → 五状态计数，缺省 0 → `AsyncTaskConvert.toSummary(applicationName, counts)`） |
| `.../service/AsyncTaskManageService.java`（新） | 自 cloud-task TaskManageService 迁入（cancel 两态 6004 / retry 6005 / 6006；条件写 affected=0 转码；只读不加事务） |
| `.../controller/AsyncTaskController.java`（新） | `@RequestMapping("/async-task")`；五端点两行式 + javadoc + `@PreAuthorize`：`GET /page`、`GET /{id}`（`@PathVariable("id") Long id`）、`POST /{id}/cancel`（`task:asyncTask:cancel`）、`POST /{id}/retry`（`task:asyncTask:retry`）、`GET /summary`（list 权限） |
| `.../config/AsyncTaskAutoConfiguration.java`（改） | 加装两个 service + controller（controller 用 `@Bean` 显式注册——它在 `com.cloudai.common` 包，宿主 `@ComponentScan` 扫不到） |
| 单测（新） | `service/AsyncTaskQueryServiceTest`（summary 五状态映射、缺状态计 0、service 名来源）、`service/AsyncTaskManageServiceTest`（迁入） |

**验收**：构建绿；`mvn -f cloud-base/pom.xml clean install -pl cloud-common/cloud-common-async-task-starter -am` 全绿；守护测试 controller 五规则对内置控制器通过。

### B5 cloud-system-api 镜像与客户端

| 文件 | 内容 |
|---|---|
| `sysapi/domain/AsyncTaskCountVo.java`、`sysapi/domain/AsyncTaskSummaryVo.java`（新） | 镜像：6 字段 / 7 字段（契约 §6 §8），纯字段无注解，注释写明镜像来源 = 组件内置 `GET /async-task/summary` |
| `sysapi/client/AsyncTaskSummaryClient.java`（新） | `@FeignClient(name="cloud-system", contextId="asyncTaskSummaryClient", path="/async-task", fallbackFactory=AsyncTaskSummaryClientFallbackFactory.class)`；`@GetMapping("/summary") R<AsyncTaskSummaryVo> summary()` |
| `sysapi/fallback/AsyncTaskSummaryClientFallbackFactory.java`（新） | 沿 `NotifyUserClientFallbackFactory` 形态：log.error 记 cause 后 `R.fail("cloud-system 服务不可用")`（中性降级码 1002，聚合转译为段 7002） |
| `sysapi/SystemApiAutoConfiguration.java`（改） | `@Bean` 注册新 fallbackFactory |
| `cloud-base/cloud-api/cloud-system-api/src/test/.../client/AsyncTaskSummaryClientFallbackFactoryTest.java`（新） | 沿既有 fallback 测试形态 |

**约束**：cloud-system-api **不得**依赖 starter（cloud-sso 与 cloud-aggregate 都引本模块——B1 守护规则⑤强制）。
**验收**：`mvn -f cloud-base/pom.xml clean install -pl cloud-api/cloud-system-api -am` 绿。

### B6 cloud-system 接入

| 文件 | 内容 |
|---|---|
| `cloud-base/cloud-system/pom.xml`（改） | 加 `cloud-common-async-task-starter`；删 `cloud-task-api` |
| `cloud-base/cloud-system/src/main/resources/application.yml`（改） | 加 `cloud.common.async-task.enabled: true`（非密钥入仓；local 模式同样生效） |
| `system/handler/DemoBatchHandler.java`（新，自 cloud-task 迁） | 包名改 `com.cloudai.system.handler`，import 改指 `com.cloudai.common.asynctask.spi.*` 与 `annotation.Task`；逻辑零变化 |
| `system/service/TaskAlertListener.java`（新，implements TaskFailureListener） | `@Service`；`onTerminalFailure`：组装 `SendByCodeRequest`（templateCode `task_fail_alert`、receiverType 2、roleIds [1]、linkUrl `/task/async`、variables {taskType, taskId, reason 截 200}）→ `notifySendService.sendByCode(req, "async-task")`；整体 try/catch log.error（软失败）；「首次」判定不在此处（引擎已做） |
| `system/service/TaskDemoService.java`（改） | 去 `TaskSubmitClient`；注入 `AsyncTaskSubmitter`；`submit()`：本地范围校验 6002 → `AsyncTaskSubmitRequest{taskType=demo-batch, params, submitBy=SecurityUtils.currentAccount(), submitSource=cloud-system}` → `submitter.submit()` → 返回 `AsyncTaskSubmitResult`；不再有 Feign 降级分支 |
| `system/controller/manage/TaskDemoController.java`（改） | 返回类型改 `R<AsyncTaskSubmitResult>`；javadoc 去「经 Feign」措辞 |
| `system/SystemApplication.java`（改） | `@EnableFeignClients(clients = {BpmnApprovalClient.class})`（去 `TaskSubmitClient.class`，删其 import）；类 javadoc 任务中心一行改「任务组件进程内提交」；**保留用户未提交的 `@author jy-root` 行** |
| `cloud-base/cloud-system/src/test/java/com/cloudai/system/ArchitectureGuardTest.java`（改） | ① 服务列表去 `"../cloud-task"`（原第 305、347 行）；② api 列表去 `"../cloud-api/cloud-task-api"`（原第 324 行）；③ 新增规则「`@Task` 注解类必须落 `handler/` 包且注解值非空」（自 cloud-task 守护第 251 行规则原样迁入） |
| 单测 | `system/service/TaskAlertListenerTest`（新：请求字段组装 / 抛异常自吞）；`TaskDemoServiceTest`（改：mock submitter，6002 本地拦截）；`system/handler/DemoBatchHandlerTest`（迁入，import 改） |

**验收**：`mvn -f cloud-base/pom.xml clean install -pl cloud-system -am` 绿（守护含新规则）；起服日志出现「任务处理器注册完成: [demo-batch]」与「任务轮询循环已启动」；`curl` 经网关 `GET /system/async-task/summary` → code 200、`service=cloud-system`；`POST /system/task-demo/submit` → 拿 taskId，`GET /system/async-task/{id}` 进度递增至 status=2（同时验了 `/summary` 字面量与 `/{id}` 路径变量的匹配优先级）；事务加入验证（设计 §9 第 2 条）：临时加一个 `@Transactional` 测试端点，submit 后抛异常，断言 `async_task` 无该行——验完即删端点。

### B7 聚合总览端点

| 文件 | 内容 |
|---|---|
| `cloud-base/cloud-aggregate/src/main/java/com/cloudai/aggregate/config/AggregateProperties.java`（改） | 嵌套 `AsyncTask { List<ServiceItem> services }`，`ServiceItem { String service; String gatewayPath; }` |
| `cloud-base/cloud-aggregate/src/main/resources/application.yml`（改） | 默认 `cloud.aggregate.async-task.services: [{service: cloud-system, gateway-path: /system}]` |
| `.../config/AsyncTaskSummaryClientRegistry.java`（新） | `Map<String, Supplier<R<AsyncTaskSummaryVo>>>`：构造注入 `AsyncTaskSummaryClient`，`Map.of("cloud-system", client::summary)`；`find(service)` 返回 Optional |
| `.../vo/AsyncTaskOverviewVo.java`、`.../vo/AsyncTaskSectionVo.java`（新） | 字段按契约 §8（Section 的 data 类型直接用 system-api 镜像 `AsyncTaskSummaryVo`，零转换） |
| `.../service/AsyncTaskOverviewService.java`（新） | 镜像 `WorkbenchService` 结构：`requireUserHeaders()`（缺 X-User-Id → 401）→ `buildSections()`（`sectionExecutor` 并行 + `withUserContext`）→ 每段 `buildSection(item)`：预判 `task:asyncTask:list` 不通过 → 7001；无客户端 → 7002「未配置该服务的摘要客户端」；调客户端 → 转译 200/7001/7002。预判 `hasPerm` 与转译 `statusOf`/`msgOf`/`successData` 四个方法目前是 `WorkbenchService` 的 private 方法——**抽成包级 `SectionStatusMapper` 工具类供两处共用**（`WorkbenchService` 改为调用它，行为不变、既有测试零改动），不复制 → `assemble()`：total 只累加 status=200 段 |
| `.../controller/AsyncTaskOverviewController.java`（新） | `GET /async-task/summary`，两行式，javadoc，登录即可无 perms |
| `.../AggregateApplication.java`（改） | `@EnableFeignClients` 加 `AsyncTaskSummaryClient.class` |
| `cloud-base/cloud-aggregate/src/test/.../service/AsyncTaskOverviewServiceTest.java`（新） | 段转译四行（200/403→7001/1002→7002/无客户端→7002）、total 只求 200 段、预判不通过全部 7001 且零客户端调用 |
| `cloud-base/cloud-aggregate/src/test/.../AggregateArchitectureGuardTest.java`（改） | 加 `mirror_asyncTaskSummaryVo_fields_frozen`（7 字段，路径指 system-api domain）；`WorkbenchService` 重构后既有测试零改动 |

**验收**：`mvn -f cloud-base/pom.xml clean install -pl cloud-aggregate -am` 绿；起服 `curl /aggregate/async-task/summary` → services[0].status=200、data.service=cloud-system、total 等于段计数；停 cloud-system 再调 → 该段 7002、整体仍 code 200。

### B8 cloud-task 退役

| 文件 | 内容 |
|---|---|
| `cloud-base/cloud-task/`（删整目录，含 12 个测试类）、`cloud-base/cloud-api/cloud-task-api/`（删整目录） | 工作区 `cloud-task/pom.xml` 未提交的 rocketmq-starter 依赖随目录删除作废 |
| `cloud-base/pom.xml`、`cloud-base/cloud-api/pom.xml`（改） | modules 去 cloud-task / cloud-task-api |
| `cloud-base/cloud-gateway/src/main/resources/application.yml`（改） | 删路由 `inner-block-task` 与 `cloud-task`；白名单删 `/task/demo` 与 `/task/inner/`（**成对**，不留孤儿） |
| `scripts/dev-services.sh`（改） | 删端口矩阵注释行与 cloud-task 启动条目 |
| `cloud-base/scripts/nacos/backup_nacos_config.py`（改） | 端口常量去 `("cloud-task", ...)` 条目——六份 `application-local.yml` **不手改**，下次 `dev-services.sh start` 再生时自动去条目（需 MySQL 在线；期间残留条目无害） |
| `cloud-base/scripts/smoke/smoke_task_center.sh`（删） | 由 B9 新脚本取代 |
| `cloud-base/scripts/sql/2026-12-03-task-center-retire.sql`（新） | 头部前置断言：`SELECT task_type, status, COUNT(*) FROM cloud_task.async_task GROUP BY task_type, status` **仅含 `demo-batch` 且无 status=1 行**，否则停下上报不盲跑；正文：`DROP DATABASE cloud_task`、`DELETE FROM xxl_job.xxl_job_info WHERE id=13`、`DELETE FROM xxl_job.xxl_job_group WHERE id=5` |
| `cloud-base/scripts/sql/2026-11-10-task-center.sql`（改） | 文件保留作历史；头部加注记「任务中心已于 2026-12-03 退役，本脚本勿重放；建表见 2026-12-03-async-task-component.sql」 |
| Nacos `cloud-task.yaml`（双租户） | **不自动执行**：删需停起 nacos 容器，列入 §3「等用户点头」运维步骤 |

**验收**：`mvn -f cloud-base/pom.xml clean install` 全量绿（无 cloud-task 模块）；网关起服 `curl /task/demo/ping` → 404（无路由）；`grep -rn "cloud-task\|cloud_task" cloud-base scripts --include=*.java --include=*.xml --include=*.yml --include=*.sh --include=*.py` 除 `application-local.yml` 与本计划新增的 retire 脚本外零命中；MySQL 在线则跑 retire 脚本，否则登记 handoff。

### B9 冒烟脚本 + 集成回归

| 文件 | 内容 |
|---|---|
| `cloud-base/scripts/smoke/smoke_async_task.sh`（新，重写自 smoke_task_center.sh） | 登录取 token → `POST /system/task-demo/submit` → 轮询 `GET /system/async-task/{id}` 进度递增至 status=2 → failPercent=50 任务 retryCount 递增后 status=3 且 admin 未读 +1（模板 task_fail_alert）→ 排队洪泛取消两态 → `GET /aggregate/async-task/summary` 断言段 200 与 total → 优雅停机交接：提交 total=10000 长任务 → `kill -15` → 断言行 status 回 0 → 重启后被重新认领。去掉旧脚本的 inner 密钥段与 `/task/inner` 403 断言 |

**验收**：冒烟全过（MySQL/Redis 在线、Nacos 或 local 模式）；`cd cloud-e2e && npm run e2e` 全量 `[FAIL]`=0（只认 grep 计数）；`npm run e2e:taskcenter` 绿（前端 F3 落地后）；通过后 kill 本轮起的全部进程。

### B10 文档同步

| 文件 | 变更 |
|---|---|
| `CLAUDE.md` | ① 模块拓扑删 cloud-task / cloud-task-api 两行，cloud-common 段加 `cloud-common-async-task-starter` 条目；② 启动命令与端口段去 9204/19204，端口矩阵去 cloud-task；③ 「关键约定」整段「通用任务中心」重写为「异步任务组件」：starter 形态、表落宿主库、进程内提交加入调用方事务、引擎自管清扫与 xxl-job 例外边界、多节点语义、告警 SPI、聚合总览、契约与设计路径、bpmn 接入指引指向设计 §10；④ xxl-job 约定段去组 5 / 任务 13；⑤ 网关段去 `/task/**` 与 `/task/inner/`；⑥ 备份 data_id 数 6→5（与 Nacos `cloud-task.yaml` 删除同步——该运维步骤未执行前先不改此数，避免文档先于现实）；⑦ 「四个业务服务多胞胎」表述恢复；⑧ 编码规范错误码行「6xxx task」语义改「6xxx 异步任务组件」；⑨ 「@Scheduled 全量清零」段补一句组件自管清扫例外与边界 |
| `docs/superpowers/specs/2026-11-10-task-center-design.md`、`contracts/2026-11-10-task-center-api.md`、`plans/2026-11-10-task-center.md`（改） | 文件头部各加一行注记：「已被 2026-12-03 异步任务组件化方案取代（设计/契约/计划同日三文档），本文仅作翻案留痕」——不删不改其余内容 |
| `docs/handoff/backend.md`（按需新建） | 仅当有挂起项：MySQL 不可用时的建表、删库、xxl-job 删行、local 配置再生；Nacos cloud-task.yaml 删除（等用户点头） |

**验收**：CLAUDE.md 九处与设计一致、无裸决策代号；旧三文档注记在。

## 2. 前端章

### F1 types + api 封装

| 文件 | 内容 |
|---|---|
| `cloud-web/src/types/api.ts`（改） | ① 第 1871 行起任务中心三类型改名 `TaskVo`→`AsyncTaskVo`、`TaskDetailVo`→`AsyncTaskDetailVo`、`TaskPageQuery`→`AsyncTaskPageQuery`（**消除与第 328 行 bpmn `TaskVo` 的 TS 声明合并**）；② 新增 `AsyncTaskCountVo`、`AsyncTaskSummaryVo extends AsyncTaskCountVo`、`AsyncTaskSectionVo`、`AsyncTaskOverviewVo`（契约 §8 逐字段）；注释标契约节号 |
| `cloud-web/src/api/task.ts`（改） | 四函数加首参 `servicePath: string`：`pageTask(servicePath, query)`、`getTaskDetail(servicePath, id)`、`cancelTask(servicePath, id)`、`retryTask(servicePath, id)`——URL 一律 `` `${servicePath}/async-task/...` ``（`/page`、`/${id}`、`/${id}/cancel`、`/${id}/retry`）；`submitDemoTask` 与 `DemoSubmitPayload`/`TaskSubmitResult` 无重名、零改动；注释标 perms 与错误码 |
| `cloud-web/src/api/aggregate.ts`（改） | 加 `getAsyncTaskOverview(): Promise<AsyncTaskOverviewVo>` → `GET /aggregate/async-task/summary`；注释：只认 `section.status === 200`，`gatewayPath` 用于拼明细接口 |

**验收**：`cd cloud-web && npm run build` 连续两次绿；`grep -n "interface TaskVo" src/types/api.ts` 只剩 bpmn 一处。

### F2 总览页

| 文件 | 内容 |
|---|---|
| `cloud-web/src/views/task/async/index.vue`（改） | 结构改为上下两块（契约 §8、用户示意）。**上块汇总表** `el-table`：列 服务 / 排队 / 执行中 / 成功 / 失败 / 已取消 / 合计，数据 = `overview.services` 中 200 段的 data；段 7001/7002 行服务名照显示、计数列合并显示「无权限 / 不可用」（el-tag）；`show-summary` 或手写总计行取 `overview.total`；任一段非 200 时总计行旁加「（部分服务不可用）」提示；`highlight-current-row` + `@row-click` 选中服务；每 10s 刷新（有活动行即 queued+running>0 时），卸载必清。**下钻区**：`el-select` 服务（选项 = services 的 `service`，默认第一个 200 段）+ 状态筛选 + 查询；明细 `el-table` 列与现有页面一致（任务ID/类型/状态/进度/重试/提交人/来源/提交时间/操作），请求 `` `${section.gatewayPath}/async-task/page` ``；服务切换重置分页与筛选、重起 2s 轮询（仅存在 status∈{0,1} 行时）；「提交演示任务」按钮保留（属 cloud-system；选中非 cloud-system 时禁用并 title 提示）。页头文案「异步任务总览」；菜单名不改 |
| `cloud-web/src/views/task/async/components/TaskDetailDialog.vue`（改） | 加 prop `servicePath: string`，详情/取消/重试请求用它拼 URL；父页传入当前选中服务的 gatewayPath |
| `cloud-web/src/views/task/async/components/DemoSubmitDialog.vue` | 零改动 |

**验收**：build 连续两次绿；dev 起后 `/task/async` 可达：汇总表渲染、点行/选服务切换明细请求路径、段失败行提示、总计行；组件按需引入铁律；无 console error。

### F3 e2e（route-mock，零后端依赖）

| 文件 | 内容 |
|---|---|
| `cloud-e2e/run-task-center-e2e.mjs`（改） | mock 路由改 `/aggregate/async-task/summary`（返回两段：cloud-system 200 + 一个 7002 段用于失败态断言）与 `/system/async-task/page|{id}|{id}/cancel|{id}/retry`；**新增 S0**：汇总表渲染（200 段计数 + 总计行 = 各段求和 + 7002 段显示「不可用」）→ 点行切换服务 → 明细请求 URL 断言为所选服务前缀 → 无权限态（mock 全 7001）文案；S1-S6 语义不变只换路由与「提交演示任务」在非 system 服务下的禁用断言 |
| 侧边栏夹具 | **零改动**（菜单 40/401-404 不变） |

**验收**：`cd cloud-e2e && npm run e2e:taskcenter` 全绿（仅 dev 5173）；`npm run e2e` 聚合不因本脚本引入而破。

## 3. 移交备忘（下一轮规划前必读）

1. **挂起项（MySQL 当前不可用）**：`2026-12-03-async-task-component.sql` 建表、`2026-12-03-task-center-retire.sql` 删库与 xxl-job 删行、六份 local 配置再生——若实现期间仍不可用，登记 `docs/handoff/backend.md`，命令/预期/日期四项齐全。
2. **等用户点头**：Nacos `cloud-task.yaml` 双租户删除（需 `docker stop nacos` → 恢复脚本或手改 → `docker start nacos`）。
3. **cloud-bpmn 接入指引**与 **Python 纳入总览**见设计 §10 第 1、2 条。
4. 旧演进项（父子任务、SSE、优先级、退避等）仍悬置；清扫交回 xxl-job 的逃生口 = `sweep-interval-ms=0` + 宿主薄壳调 `AsyncTaskSweeper.sweep()`。
5. `application-local.yml` 六份被 git 跟踪与 CLAUDE.md 不一致——已上报主控，本轮不处置。

## 4. 给 backend-agent 的任务清单（完整任务书）

**任务**：实现异步任务组件化后端全部（B1-B10）。三份文档已定稿：设计 `docs/superpowers/specs/2026-12-03-async-task-component-design.md`（分包/依赖面/事务口径/多节点语义/清扫例外/聚合通路/退役面）、契约 `docs/superpowers/contracts/2026-12-03-async-task-component-api.md`（端点逐字段/配置键/SQL 种子/e2e）、本计划 §1。**开工前通读**。

**执行序**：B1 → B2 → B3 → B4 → B5 → B6 → B7 → B8 → B9 → B10。每个任务先写该任务的测试再写实现（守护测试先红后绿）。

**关键约束**：
- starter 依赖面只有 core / mybatis / security 三个 starter，`enabled` 默认关；禁 `@Scheduled`；mapper 靠自动装配类上的 `@MapperScan` + jar 内 `resources/mapper/AsyncTaskMapper.xml`。
- 引擎：`submit` 不带事务（事务归调用方）；启动恢复与停机交接都只动本机 `executor_id` 的行；三条终态失败路径统一走 `failTerminal`（affected>0 && retryCount<=max 才回调监听器，一处实现）；超时判定只用数据库时钟；`stop()` 顺序 shutdown → await → requeueOwnRunning → shutdownNow。
- cloud-system：`SystemApplication.java` 保留用户的 `@author jy-root` 行；演示 handler 落 `handler/` 包；`TaskAlertListener` 进程内直调 `NotifySendService.sendByCode`。
- cloud-system-api 不得依赖 starter；聚合层只读、段状态复用 7001/7002、total 只求 200 段。
- B8 删库前必跑前置断言（只允许 demo-batch 且无执行中行）；MySQL 不可用不盲删，登记 handoff；六份 `application-local.yml` 不手改。
- 密钥真值不进任何文件/日志/回报。

**红线**：不做 git 提交；契约文档不自改；不动 `NotifyInnerController`/`NotifyClient`；不动 cloud-bpmn/sso/aggregate 的既有端点行为。

## 5. 给 frontend-agent 的任务清单（完整任务书）

**任务**：实现异步任务总览前端（F1-F3）。对齐物：`docs/superpowers/contracts/2026-12-03-async-task-component-api.md`（§2-§6 明细接口、§8 总览聚合与段语义）；结构先例：`cloud-web/src/views/task/async/index.vue`（现有页）、`cloud-web/src/views/dashboard/index.vue`（段状态渲染先例）、`cloud-web/src/api/aggregate.ts`；e2e 先例：`cloud-e2e/run-aggregate-e2e.mjs`（段三态 mock）。

**执行序**：F1 types/api → F2 页面 → build 连续两次绿 → F3 e2e runner 改造，`npm run e2e:taskcenter` 全绿。

**关键约束**：组件按需引入铁律；taskId 一律 string、计数是 number；类型改名 `AsyncTaskVo` 系列消除与 bpmn `TaskVo` 的声明合并；汇总表与明细表两个定时器都要有条件启停与卸载清理；明细请求路径一律由 `section.gatewayPath` 拼，不硬编码 `/system`；段 `status !== 200` 只渲染提示不渲染计数；取消执行中任务确认文案仍含「将在任务下一检查点生效」；6004/6005/6006 toast 透出后端 msg。

**红线**：不做 git 提交；不 import 后端内部代码；不改侧边栏/菜单夹具；e2e 不进聚合 script。
