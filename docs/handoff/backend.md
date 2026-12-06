# 后端（cloud-base Java 服务）当前欠账

只记**仍未兑现**的事项，兑现后删除条目。规则见 `docs/multi-agent-dev-sop.md`「验收挂起规则」。

## cloud_system.async_task 建表未落库

- **待办**：异步任务组件化（2026-12-03）的建表增量脚本因本机 MySQL 未运行而未执行；cloud-system 起服后任务引擎会因表缺失报错。
- **命令**：`uv run --project cloud-ai-common python cloud-base/scripts/sql/2026-12-03-async-task-apply.py create`（内置前置断言：表不存在；后置断言：表与三索引齐）
- **预期**：stdout 打印 `async_task indexes: ['PRIMARY', 'idx_create_time', 'idx_status_create', 'uk_type_biz']` 与 `APPLY OK: create`；`SHOW CREATE TABLE cloud_system.async_task` 与 `scripts/sql/2026-12-03-async-task-component.sql` 一致。
- **登记日期**：2026-12-03

## 旧任务库 cloud_task 与 xxl-job 任务 13 / 执行器组 5 未清理

- **待办**：cloud-task 服务已退役删除（代码、网关路由、脚本均已去引用），但其库与调度行仍在；执行器已不存在，xxl-job-admin 每分钟回调会持续报错。
- **命令**：`uv run --project cloud-ai-common python cloud-base/scripts/sql/2026-12-03-async-task-apply.py retire`（内置前置断言：端口 9204 无监听、库内只含 demo-batch 且无执行中行、xxl 两行身份核对；断言不过即停下上报不盲删）
- **预期**：stdout 打印 `cloud_task dropped; xxl_job task 13 / group 5 removed` 与 `APPLY OK: retire`；xxl-job-admin 执行器管理无「cloud-task执行器」、任务管理无「task-center-sweep」。
- **登记日期**：2026-12-03

## 五份 Java application-local.yml 静态实例表仍含 cloud-task 条目

- **待办**：备份脚本常量已去 cloud-task 条目，但已生成的 local 面未再生（再生依赖 MySQL 在线）；残留条目无害（网关已无 /task 路由解析它）。
- **命令**：`./scripts/dev-services.sh start`（起服前自动跑备份脚本再生）或单跑 `uv run --project cloud-ai-common python cloud-base/scripts/nacos/backup_nacos_config.py`
- **预期**：`grep -c "cloud-task" cloud-base/*/src/main/resources/application-local.yml` 五个 Java 服务全为 0；静态实例表 6 条（sso/system/bpmn/aggregate/rag/agent）。
- **登记日期**：2026-12-03

## cloud-system 接入与聚合总览端点未起服验收

- **待办**：组件接入（B6）、聚合总览（B7）、路由退役（B8）的运行时 curl 验收因基础设施全停未执行；代码与单测/守护测试全绿。
- **命令**：`./scripts/dev-services.sh start` 后按序：① 取 token `curl -s -X POST -H "Content-Type: application/json" -d '{"account":"admin","password":"admin123"}' http://localhost:18080/sso/auth/login`；② `curl -s -H "Authorization: Bearer $TOKEN" http://localhost:18080/system/async-task/summary`；③ `curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"total":100,"failPercent":0}' http://localhost:18080/system/task-demo/submit`；④ `curl -s -H "Authorization: Bearer $TOKEN" http://localhost:18080/system/async-task/<taskId>` 轮询；⑤ `curl -s -o /dev/null -w '%{http_code}' http://localhost:18080/task/demo/ping`；⑥ `curl -s -H "Authorization: Bearer $TOKEN" http://localhost:18080/aggregate/async-task/summary`；⑦ 停 cloud-system 再调 ⑥；⑧ 事务加入验证：临时加一个 `@Transactional` 测试端点（submit 后抛 RuntimeException），调用后查 `SELECT COUNT(*) FROM cloud_system.async_task` 不变，验完删端点（单元级已有 starter 内 H2 集成测试 `AsyncTaskSubmitTransactionTest` 固化，本步为运行时复核）。
- **预期**：cloud-system 日志含「任务处理器注册完成: [demo-batch]」与「任务轮询循环已启动」；② code 200 且 data.service=cloud-system；③ code 200 返回 taskId；④ progress 递增至 status=2；⑤ 404；⑥ services[0].status=200、data.service=cloud-system、total 等于段计数；⑦ 该段 status 7002、整体仍 code 200；⑧ 行数不变。
- **登记日期**：2026-12-03

## 冒烟脚本 smoke_async_task.sh 未真跑

- **待办**：`cloud-base/scripts/smoke/smoke_async_task.sh` 已编写（bash -n 通过）但未在真实环境执行过。
- **命令**：cloud-system 按脚本头部列出的三项参数启动（启用 actuator shutdown 端点 + 停机等待 3s，供第 8 段停机交接使用），其余服务常规 local 起服后：`bash cloud-base/scripts/smoke/smoke_async_task.sh`
- **预期**：末行 `smoke_async_task: PASS=<n> FAIL=0`，第 8 段不 SKIP；脚本会把 cloud-system 以常规形态（local、不带 shutdown 端点）重启一次。
- **登记日期**：2026-12-03

## Nacos 配置 cloud-task.yaml（双租户）未删除

- **待办**：退役面的唯一遗留：nacos_config 库 '' 与 'public' 两租户的 data_id=cloud-task.yaml 仍在（无害但备份快照会持续导出它）。删除需停起 nacos 容器，等用户点头后执行。
- **命令**：`docker stop nacos` → 直改 nacos_config.config_info 删两租户的 cloud-task.yaml 行（或经 `cloud-base/scripts/nacos/restore_nacos_config.py` 恢复一份去掉该 data_id 的快照）→ `docker start nacos`
- **预期**：备份脚本 manifest 中 data_id 列表无 cloud-task.yaml（6 → 5 个）；CLAUDE.md 备份段「当前 6 个 data_id」同步改 5。
- **登记日期**：2026-12-03

## 数据权限资源声明文件化：起服与页面验收未做

- **待办**：资源列清单从 Java 常量迁到各服务 `dataperm/<资源标识>.yaml`（2026-12-06）的运行时验收，因本机 MySQL 3306、Redis 6379 无监听且 Docker 守护进程未运行而挂起；构建期部分已全绿（单测、守护测试、全量构建、fat jar 内声明文件扫描），不在此列。
- **命令**：`./scripts/dev-services.sh start` 后按序：① 看 cloud-system 与 cloud-bpmn 启动日志（logger `com.cloudai.common.dataperm.declaration.ResourceDeclarationStartupCheck`，INFO）的汇总行；② 以带 `system:dataPerm:list` 权限的账号登录取 token，`curl -s -H "Authorization: Bearer $TOKEN" http://localhost:18080/system/data-perm/resources`；③ 启动失败形态：把 `cloud-base/cloud-bpmn/src/main/resources/dataperm/bpmn_approval.yaml` 的 `entity-class` 改成不存在的类名，`mvn -f cloud-base/pom.xml package -pl cloud-bpmn -am -DskipTests` 重新打包后单独起 cloud-bpmn（启动命令见 CLAUDE.md「Commands」），验完改回并重新打包；④ `cd cloud-e2e` 后依次跑 `npm run e2e:dataperm`、`e2e:dataperm-component`、`e2e:dataperm-predicate`、`e2e:dataperm-operators`、`e2e:dataperm-usercolumn`。
- **预期**：① cloud-system 日志有 `数据权限资源声明校验通过：资源 3 个（本地 1 / 跨服务 1 / 仅列级 1），可配列 5 个，可过滤列 10 个，受控读路径 7 条`，cloud-bpmn 为 `数据权限资源声明校验通过：资源 1 个（本地 0 / 跨服务 1 / 仅列级 0），可配列 1 个，可过滤列 5 个，受控读路径 3 条`（两行末尾均带「；检查项：文件结构、归属、类与字段、读路径标注」），cloud-sso 与 cloud-aggregate 没有这一行；② code 200，data 依次为 leave、bpmn_approval、user，与改造前一致；③ cloud-bpmn 启动即失败，日志含 `数据权限资源声明文件 bpmn_approval.yaml：entity-class 类 … 不存在或无法加载`（省略号处是改错的类名）；④ 五套用例输出里 `[FAIL]` 计数均为 0（管道会吞退出码，以 `[FAIL]` 行计数为准）。
- **登记日期**：2026-12-06
