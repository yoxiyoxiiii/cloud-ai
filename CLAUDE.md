# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

> **多 Agent 协作开发**：本项目采用三角色流程（架构-agent 设计 → 后端-agent ∥ 前端-agent 并行实现 → 浏览器自动化集成测试）。需求按改动面分三轨道组装（全栈/纯后端/纯前端），架构介入分 A/B 级，分级与跨轨道规则见 `docs/multi-agent-dev-sop.md`。**日常开发用自定义命令**：`/dev-backend`、`/dev-frontend`、`/dev-fullstack`（后跟需求描述）、`/dev-regression`（全量 e2e 回归）——见 `.claude/commands/`。角色定义见 `.claude/agents/`，API 契约（前后端唯一对齐物）在 `docs/superpowers/contracts/`。前端工程 `cloud-web/`（Vue3+TS+Vite+Element Plus+Pinia，规范与 UI 测试规范见 `/frontend-page` 技能）。全栈黑盒 e2e 为仓库根级独立包 `cloud-e2e/`（与前端工程解耦，playwright 为其声明依赖；`cd cloud-e2e && npm run e2e` 有头跑全量回归，禁止 import 前端内部代码）。**前端组件一律按需引入**（unplugin-vue-components + ElementPlusResolver）：严禁 `app.use(ElementPlus)` 全量注册、严禁 `element-plus/dist/index.css` 全量样式 import——实测全量比按需 JS 大 95%/CSS 大 152%。

## Repository Purpose

企业应用基座平台（monorepo）。`cloud-base/` 是 Spring Cloud Alibaba 后端聚合工程（第一个落地的部分）；后续 AI 业务服务、前端将挂在仓库根下。开发流程遵循 superpowers 工作流：`docs/superpowers/specs/`（设计文档）→ `docs/superpowers/plans/`（实施计划，**其"移交后续阶段的备忘"章节是阶段间债务清单，规划下一阶段前必读**）。

## Commands

**mvn 不在 Git Bash PATH 中**（注册表 PATH 有未展开的 `%M2_HOME%`），必须用绝对路径：

```bash
MVN=D:/software/apache-maven-3.8.4/bin/mvn

# 全量构建 + 全部测试
$MVN -f cloud-base/pom.xml clean install

# 单模块测试
$MVN -f cloud-base/pom.xml test -pl cloud-common/cloud-common-core-starter
$MVN -f cloud-base/pom.xml test -pl cloud-common/cloud-common-security-starter

# 构建单个服务（含上游 common 模块）
$MVN -f cloud-base/pom.xml clean install -pl cloud-system -am

# 启动服务（用 java -jar，不用 spring-boot:run——见下方 Windows 陷阱）。默认即离线模式：
# 带 --spring.profiles.active=local，不 import Nacos 配置、不注册 Nacos 发现，lb:// 走
# application-local.yml 静态实例表（dev-services.sh start 起服前自动重生成）。local 启动
# 必须从各服务 src/main/resources 目录发起——Spring 默认搜索位 file:./ 命中该目录下的
# application-local.yml 且优先级高于 jar 内打包副本（免重打包即吃到最新快照；从别处启动
# 则读不到该文件，SCA import-check fail-fast 起不来）。不带 local = 传统路径（任意目录启动，
# import Nacos 配置 + 注册服务发现）。一键全栈：./scripts/dev-services.sh start
(cd cloud-base/cloud-sso/src/main/resources && java -jar ../../../target/cloud-sso-1.0.0-SNAPSHOT.jar --spring.profiles.active=local)   # 9201
(cd cloud-base/cloud-system/src/main/resources && java -jar ../../../target/cloud-system-1.0.0-SNAPSHOT.jar --spring.profiles.active=local)  # 9202
(cd cloud-base/cloud-bpmn/src/main/resources && java -jar ../../../target/cloud-bpmn-1.0.0-SNAPSHOT.jar --spring.profiles.active=local)  # 9203
(cd cloud-base/cloud-aggregate/src/main/resources && java -jar ../../../target/cloud-aggregate-1.0.0-SNAPSHOT.jar --spring.profiles.active=local)  # 9205
(cd cloud-base/cloud-gateway/src/main/resources && java -jar ../../../target/cloud-gateway-1.0.0-SNAPSHOT.jar --spring.profiles.active=local)  # 18080，最后启动

# AI 基座（Python/FastAPI 三工程：cloud-ai-common 共享底座 + cloud-base-rag / cloud-base-agent 双服务，2026-11-14 完全拆分——uv 不在 Git Bash PATH 用绝对路径）
C:/Users/jy-root/.local/bin/uv.exe run --project cloud-base-rag uvicorn cloud_base_rag.app:app --host 127.0.0.1 --port 8011
C:/Users/jy-root/.local/bin/uv.exe run --project cloud-base-agent uvicorn cloud_base_agent.app:app --host 127.0.0.1 --port 8012

# 阶段验收冒烟（经网关）
curl http://localhost:18080/system/demo/ping
```

### Windows / 本机环境陷阱（踩过并记录在案的）

- **停服**：Git Bash 的 `$!` 是 MSYS 包装进程 PID，不是真实 java PID。用 `netstat -ano | grep LISTENING | grep :<port>` 找 PID 再 `taskkill //F //PID <pid>`。
- **Nacos 注册 IP**：多网卡机器上 Nacos 客户端可能注册到虚拟网卡 IP（本机是 192.168.152.1），本机可达不影响；若网关 503，用环境级配置 `spring.cloud.inetutils.preferred-networks` 修（不进仓库）。
- **端口**：网关 18080（8080 被本机 RocketMQ Dashboard 容器占用，勿改回）；服务端口 9201/9202/9203/9205（9204 原 cloud-task 独立任务中心已于 2026-12-03 退役、端口空出；9205=cloud-aggregate 纯读聚合服务，2026-11-14 起）；AI 基座 8011/8012（Python/FastAPI 三工程独立：cloud-ai-common 共享底座（uv path dep editable）+ cloud-base-rag :8011 / cloud-base-agent :8012，各工程独立 pyproject/lock/venv/.env 与库 cloud_ai_rag/cloud_ai_agent，2026-11-14 完全拆分——单工程双入口形态与 8010 全量入口均已退役；Nacos 注册+网关 /ai/** 路由 2026-10-12 接入）；xxl-job-admin 18081（容器，常驻）；xxl-job executor 19202（system）/19203（bpmn）；redis-cluster 容器 7000/17000（单节点集群，AI 基座消息存储；6379 单机容器归 Java 侧会话（2026-11-13 起 AI 基座 rag MCP 认证只读消费 sso:online:{jti} 会话键，非独占），两者并存）。**local 离线模式（2026-11-15 起默认启动路径）**：Java 服务带 `--spring.profiles.active=local` 即不 import Nacos 配置、不注册 Nacos 发现，网关/Feign 的 lb:// 走 application-local.yml 静态实例表（六服务端口矩阵单点维护在备份脚本常量）——停 nacos 容器全栈可用（MySQL/Redis/RocketMQ/xxl-job-admin 照旧硬依赖），nacos 控制台服务列表无实例属预期形态，不是故障。
- **Nacos 为 Docker 容器**（2026-10-16 由原生 Windows 进程迁移，2026-10-17 镜像升 v3.0.3——SCA 2025 起自带 nacos-client 3.x 需服务端 3.x 配套）：容器名 `nacos`，镜像 `nacos/nacos-server:v3.0.3`（Docker Hub 直连不通，经 `docker.m.daocloud.io` 镜像源拉取后回打 tag；v2.4.3 镜像本地留存可回退），`--restart unless-stopped` 常驻，`docker start/stop nacos` 管理；standalone + **外置宿主 MySQL**——库 `nacos_config`，容器经 `host.docker.internal:3306` 连库（xxl-job-admin 同款通路），配置数据持久在 MySQL、容器重建不丢；端口 8848 + **gRPC 9848/9849 必须一并 `-p` 映射**（客户端走 gRPC，漏映射即注册失败）。**3.x 两个已踩坑**：① 启动强校验 `NACOS_AUTH_TOKEN`（Base64）+ `NACOS_AUTH_IDENTITY_KEY/VALUE` 三个 env，即使 `NACOS_AUTH_ENABLE=false` 也必填（2.4.3 不需要；token 随机生成即可，auth 关闭下不生效）；② 2.4.3 的 12 表 schema 升 3.x 会死在启动迁移预检 `[migrate] config_gray namespace migrate pre check failed`（重启循环）——根因是缺 3.x 新表 `config_info_gray`，需先建该表（官方 3.x DDL）并给 `his_config_info` 补 `publish_type/gray_name/ext_info` 三列再启动。3.x 首启会把 `tenant_id=''` 的配置**双写复制**一份为 `tenant_id='public'`（namespace 兼容模式，两套并存：2.x client 读 ''、3.x client 读 'public'，删除/变更时框架双向同步）。**双写坑**：同一配置键在两租户副本写不同真值会被 3.x 同步合并成重复嵌套键（YAML 解析失败、服务起不来）——改此类配置（如 `cloud.mcp.client-secret`）须向 `''` 与 `public` 两租户发**完全相同的干净内容**。
- **Nacos 配置本地备份与 local 离线配置生成（2026-11-11 起备份；2026-11-15 起为默认启动路径的组成部分）**：`cloud-base/scripts/nacos/backup_nacos_config.py`（跑法：`C:/Users/jy-root/.local/bin/uv.exe run --project cloud-ai-common python <脚本>`）全量导出 `nacos_config` 库双租户配置（当前 6 个 data_id：cloud-common/sso/system/bpmn/task/aggregate 的 yaml——其中 cloud-task.yaml 属 2026-12-03 已退役的独立任务中心，待运维步骤删除后为 5 个；gateway 无服务专属 dataId 但 import 消费 cloud-common.yaml）到 `cloud-base/nacos-local/`——**gitignored，含密钥真值绝不入库**；产出 `snapshots/<时间戳>/` 快照 + `current/` 镜像 + manifest（stdout 只打键名/md5 不打内容），顺带做双租户一致性体检（双写错位即报键名）。**快照经 pymysql 直读 MySQL 不经 Nacos API——nacos 容器是编辑时依赖**（改配置才需要它运行），默认启动路径只依赖 MySQL（含 nacos_config 库）。恢复用同目录 `restore_nacos_config.py`（要求先 `docker stop nacos` 再跑——运行中直写库与内存缓存不一致；写后回读校验，然后 `docker start nacos` 冷加载）。**备份同时生成 5 份 `<svc>/src/main/resources/application-local.yml`（gitignored 勿手改勿提交，含密钥真值）**：四个有 dataId 的服务（sso/system/bpmn/aggregate）= common+服务 yaml 快照+离线段；gateway = common 快照+离线段（验签必需 cloud.jwt.secret——漏掉则带 token 请求以 HTTP 200+body code 500 形态挂，极易误诊为下游业务错误）。离线段 = 关 Nacos discovery/import-check + 六服务静态实例表（四 Java :9201/9202/9203/9205 + cloud-base-rag :8011 + cloud-base-agent :8012，端口矩阵单点维护在脚本常量，与本文端口段人工同步）。**默认启动即 local**：`./scripts/dev-services.sh start` 起服前自动跑备份重生成 local 面——改 Nacos → 下次重启即生效（Java 服务从各服务 src/main/resources 目录启动，Spring 的 file:./ 搜索位命中再生成的 local 面且优先级高于 jar 内打包副本，免重打包）；local = 显式离线模式：jar 内 application.yml 的 `on-profile: "!local"` 门控文档跳过 Nacos import + local 面关 discovery 注册，网关/Feign 的 lb:// 解析走静态实例表（声明即真相——条目实例未起时流量打到死端口，不自动摘除）。备份失败（如 MySQL 不可达）打 WARN 沿用既有 local 面继续起服不阻断；双重故障（MySQL+nacos 同挂且快照陈旧）可能以过期配置起服，WARN 是唯一线索。停 nacos 容器全栈照常可用（网关 lb/跨服务 Feign/前端全通，nacos 控制台服务列表无实例属预期形态）。AI 基座配置在各服务工程 `.env`（cloud-base-rag/.env、cloud-base-agent/.env，untracked），不依赖 Nacos 配置——Nacos 仅作注册，local 默认路径下注册静默失败、服务面不受影响（日志持续刷注册重试 ERROR 属已知噪音，勿当故障修）。原生发行包 `D:/software/nacos-server-2.4.3` 留存未删（derby 数据目录=迁移前备份；升级前 MySQL 全量备份 `%TEMP%/nacos_config_backup_20261017.sql`）。Redis 6379（Docker）；MySQL 127.0.0.1:3306 为**原生服务**（root/空密码，实测 5.7.24，无 mysql 客户端——查库优先 pymysql，见末条，jshell 后台运行会挂起）。

**宿主 MySQL 停机级联（2026-11-12 收口实测三连坑）**：① MySQL 是 WAMP 的 `wampmysqld64` 服务（DEMAND_START 手动启动、非提升 shell `Start-Service`/`net start` 报系统错误 5 无权限）——服务态起不来时兜底用 console 直启 `D:/wamp64/bin/mysql/mysql5.7.24/bin/mysqld.exe --console`（后台跑，数据目录/my.ini 自动命中，起后全栈恢复）；② **nacos 3.x 在宿主 MySQL 不可达时启动期死循环**（起来→连库失败→优雅退出 exit 0→restart 策略再拉，约 3 分钟一世，表象为服务注册失败），而运行期 MySQL 失联只报 JDBC 错不退进程（HikariCP 自动重连）——排障先查 3306 有没有人听；③ **xxl-job-admin 容器在 MySQL 停机期间连接池死亡后不自愈**（MySQL 恢复后 `/api/registry`、`/auth/doLogin` 仍 500，执行器每 30s 注册失败），`docker restart xxl-job-admin` 重建连接池即愈。
- 控制台中文乱码（GBK）不影响判断；Maven 输出 javac 报错为乱码时看行号即可。
- **Git Bash curl 发中文 JSON 是 GBK**：会 500（Invalid UTF-8）——中文入参用 ASCII 或转码。
- **对 MySQL 读写中文一律 pymysql 优先**（`C:/Users/jy-root/.local/bin/uv.exe run --project cloud-ai-common python <脚本>`，`charset="utf8mb4"` + 参数化 SQL，2026-10-13 种子 mojibake 修复实证）：java 单文件源码写中文是三重坑（javac 默认 GBK 编译 `-encoding UTF-8`、源文件本身被存成 GBK、JDBC 缺 `characterEncoding=UTF-8`——三坑叠加会「程序内判等通过 + 落库仍是乱码」双向伪一致，R13 实测翻车后弃用）；python 源码默认 UTF-8 无编码歧义。
- **host.docker.internal（本机容器→宿主原生服务通路，xxl-job-admin 首例 2026-10-09）**：Docker Desktop for Windows 容器内该别名解析宿主——xxl-job-admin 容器即经它连宿主原生 MySQL 3306（M2 实证通）；docker run 命令与参数记档于 `docs/superpowers/specs/2026-10-09-xxl-job-integration-design.md` D3（PARAMS 注入数据源，root 空密码尾等号传空）。
- **xxl-job executor 注册地址（B7 采纳口径）**：多网卡机器自动探测不可用（192.168.152.1 虚拟网卡同源坑），采纳**方案一钉 ip=物理网卡 WLAN 192.168.10.22**（Nacos per-service `xxl.job.executor.ip`）——admin 在容器内按注册值回调宿主，注册 127.0.0.1 不可达（那是容器自身回环）；宿主网卡/IP 变更时需同步改 Nacos（方案二 address=http://host.docker.internal:1920x 备选未启用）。

## Architecture

### 版本矩阵（全部收敛在 cloud-base/pom.xml，子模块一律免版本号）

JDK 17 / Spring Boot 3.5.16 / Spring Cloud 2025.0.3 / Spring Cloud Alibaba 2025.0.0.0（Nacos discovery+config，自带 nacos-client 3.0.3，需 Nacos server 3.x 配套——2026-10-17 版本矩阵升级）/ MyBatis-Plus 3.5.17（**PaginationInnerInterceptor 自 3.5.9 起拆包至 `mybatis-plus-jsqlparser`，分页插件依赖单独引该包**，版本归根 pom 管理）/ jjwt 0.12.6 / springdoc 2.8.9 / hutool 5.8.32 / rocketmq-spring-boot-starter 2.3.6 / Spring AI 1.1.8（spring-ai-bom import，`${spring-ai.version}` 占位；MCP server starter 版本来源，Phase 2 起消费）。**surefire 必须固定 3.2.5**（不用 spring-boot-starter-parent 时 Maven 默认 2.12.4 会让 JUnit 5 假绿）；jjwt-impl/jackson 为 runtime scope。

### 模块拓扑

```
cloud-base/
├── cloud-common/                  # 公共库，Spring Boot 3 自动装配（META-INF/spring/...AutoConfiguration.imports）
│   ├── cloud-common-core-starter      # R<T> 统一返回、ErrorCode（1xxx通用/2xxx认证/3xxx system/4xxx bpmn/6xxx 异步任务组件/7xxx aggregate）、
│   │                              #   BusinessException + GlobalExceptionHandler（@RestControllerAdvice）、
│   │                              #   Jackson 统一格式（GMT+8、yyyy-MM-dd HH:mm:ss、Long→String 防前端精度丢失）
│   ├── cloud-common-security-starter # JwtUtil（HS512 静态工具，密钥由调用方传入）
│   │                              #   （资源端 header 认证自动配置，仅 servlet；网关 WebFlux 自带 GatewaySecurityConfig permitAll）
│   ├── cloud-common-mybatis-starter  # BaseEntity（审计填充+@TableLogic）、分页插件（maxLimit 200）
│   ├── cloud-common-redis-starter    # RedisTemplate（String key + JSON value，@AutoConfigureBefore Boot 的 RedisAutoConfiguration）
│   ├── cloud-common-translate-starter # 字段翻译机器面（@Translation 注解+advice+缓存抽象 SPI）
│   ├── cloud-common-translate-remote-starter # 翻译远程回源（程序式 Feign → system /inner，引依赖即用——特例记档见「服务间 Feign 规范」）
│   ├── cloud-common-dataperm-starter # 数据权限机器面（@DataPermEvaluate 求值切面+@DataPermVo 列裁剪 advice+RowFilter/ColumnScope
│   │                              #   模型+DataPermEvaluationProvider SPI；包 com.cloudai.common.dataperm 按对象职责分
│   │                              #   annotation/evaluate/column/domain/util/config/declaration 七子包（2026-11-17 分包轮；2026-12-06 增 declaration 子包——资源声明文件的加载与校验）——2026-11-16
│   │                              #   组件抽取轮自 cloud-system-api dataperm/ 包迁出，见「数据权限组件」约定）
│   ├── cloud-common-dataperm-remote-starter # 数据权限远程求值后端（RemoteDataPermEvaluationProvider fail-closed 胶水 + 程序式
│   │                              #   FeignClientBuilder 构建 DataPermClient，引依赖即用零配置——2026-11-16，镜像 translate-remote）
│   ├── cloud-common-rocketmq-starter # 事务消息 TxMessageSender/TxLocalExecutor（mq_tx_log 回查审计）、
│                                  #   DedupRocketMQListener（mq_consume_dedup L1 消费幂等）、JsonPayloads 统一序列化口径
│   ├── cloud-common-xxljob-starter   # xxl-job 执行器（XxlJobSpringExecutor 装配，cloud.common.xxljob.enabled 默认关、
│                                  #   连接键 xxl.job.* 官方零转译走 Nacos——2026-10-09 整合）
│   ├── cloud-common-mcp-starter      # MCP server 安全组件（双主体认证过滤器+@McpRequirePerm 权限切面+出参序列化，
│                                  #   cloud.mcp.enabled 默认关——2026-10-17 组件抽取轮，见「MCP 工具面」约定）
│   ├── cloud-common-inner-starter    # inner 面共享密钥准入——入站过滤器+Feign 全局拦截器，配置即生效 fail-closed；
│                                  #   密钥生命周期来源抽象（Redis 活跃集+静态兜底）（2026-11-09，见「服务间 inner 准入」约定）
│   └── cloud-common-async-task-starter # 异步任务组件（DB 轮询认领执行引擎+内置管理面 {svc}/async-task/**+提交/失败告警 SPI；
│                                  #   cloud.common.async-task.enabled 默认关，表 async_task 落宿主自己的库——2026-12-03，
│                                  #   取代独立服务 cloud-task，见「异步任务组件」约定）
├── cloud-api/                     # 服务间契约 api 模块聚合（结构同 cloud-common 惯例，GAV 不变）
│   ├── cloud-bpmn-api                 # bpmn 服务间契约 jar（Feign 客户端+fallbackFactory+inner 契约模型，自动装配注册降级 bean）
│                                  #   + 审批投影框架组件 projection 包（事件监听/定时对账/JdbcTemplate DAO，默认关——2026-10-09 投影轮，api 模块承载框架组件特例记档）
│   └── cloud-system-api               # system 服务间契约 jar（同上；UserEntry/LoginUserDTO 归位；NotifyClient 通知契约——
│   │                              #   站内信按模板码发送 sendByCode，2026-11-10；AsyncTaskSummaryClient 异步任务摘要面，供聚合总览消费，2026-12-03）
├── cloud-gateway/  :18080         # WebFlux。lb:// 路由 + StripPrefix=1（/sso/x → sso 服务 /x）+ globalcors + maxAge
├── cloud-sso/      :9201          # 认证中心（JWT 双 token + Redis 在线状态；Feign→system /inner 取用户；
│                                 #   在线会话纯 JSON 存 Redis sso:online:{jti}，refresh 值含 tokenId 绑定；
│                                 #   Redis 无任何显式配置吃 Boot 默认 127.0.0.1:6379——隐式依赖记档，行为不变）
├── cloud-system/   :9202          # RBAC 系统管理（用户/角色/菜单权限，含 /inner/** 内部接口）；异步任务组件首个宿主（2026-12-03）
├── cloud-bpmn/     :9203          # Flowable 工作流（阶段4实现）
└── cloud-aggregate/ :9205         # 纯读聚合服务（无 DB：下游外部用户面并行编排+段式失败状态，工作台首场景，2026-11-14；
                                   #   pom 对 cloud-bpmn-api 做 rocketmq-starter exclusion——该 api 为投影框架传递携带它，
                                   #   其默认装配的 txLogDao 依赖 JdbcTemplate，无库服务启动即炸）
```

三个业务服务（sso/system/bpmn）是结构相同的三胞胎（启动类/DemoController/application.yml 仅名称端口不同）；改模板时三个都要同步（第四个 cloud-task 已于 2026-12-03 退役）。cloud-aggregate :9205 是裁剪自同模板的特例（去掉 mybatis/mysql/redis/xxljob/inner/MQ 依赖，2026-11-14）——模板级改动需单独评估其裁剪面。

### 关键约定（跨服务契约，改动前先读设计文档）

- **API 返回**：所有接口返回 `R<T>`，错误码在 body（HTTP 状态恒 200），前端按 `code` 分流；`R.fail(String)` 默认 1002 业务错误（与 BusinessException 语义对齐）。
- **请求路径**：外部一律走网关 `/sso|system|bpmn|aggregate/**`，StripPrefix 后到服务；`/inner/**` 是服务间 Feign 专用，网关屏蔽（**首个 /inner 端点必须与网关屏蔽规则同任务落地**——`/xxx/inner/**` 的 SetStatus 403 屏蔽路由，置于 lb 路由之前）。网关 AuthGlobalFilter 白名单是 startsWith 前缀匹配——屏蔽段条目必须带尾斜杠做段感知（`/system/inner/`），否则误吞同级前缀路径（`/system/inner-secret/**` 曾被跳过鉴权，2026-11-09 修复）；白名单 2026-11-16 起固化在 gateway 包内 application.yml（`cloud.gateway.auth.whitelist`，不进 Nacos，空配启动 fail-fast 防登录口自锁）；demo 连通性段四服务齐备（`/sso/demo`/`/system/demo`/`/bpmn/demo`/`/aggregate/demo`）。
- **认证链路**：网关验签 JWT（HTTP 401 真实状态码 + R JSON body）→ 查 Redis 在线 → 剥离伪造 X-User-* 注入真实值透传；服务层 @PreAuthorize 拒绝为 HTTP 200 + body code 403。
- **Redis 会话契约**：sso:online:{jti} = OnlineSession 纯 JSON（无 @class，网关以 OnlineSessionView 投影解析）；sso:refresh:{userId} = {"tokenId","token"} 纯 JSON（多会话精确失效）；反向索引 sso:refresh-token:{token} = userId 纯字符串（TTL 同主槽，2026-10-19 起签发双写，refresh 经它两次 GET 定位——替代 KEYS 全量扫，logout/换发成对清理）；inner:secret:active = inner 面活跃密钥集单键纯 JSON `{"version",secrets:[{value,expireAtMs}]}` 无 TTL（version=DB sys_shared_secret MAX(seq)，缺失即静态兜底，语义见「服务间 inner 准入」）。
- **鉴权数据流**：权限标识 sys_menu.perms → 登录时快照进 OnlineSession → 网关透传 X-User-Perms → HeaderAuthFilter 构建 authorities → @PreAuthorize。权限变更需重新登录或 refresh 生效；删除/停用不自动踢会话（手动 sso:online:kick）。
- **服务间 Feign 规范**：跨服务调用一律走提供方 `-api` 模块（cloud-<svc>-api，包 `com.cloudai.<svc>.api`：`client/` Feign 接口+fallbackFactory、`fallback/` 降级实现、`domain/` 契约模型——类名与 API 契约术语一致）；api 模块仅依赖 core-starter（可加 validation-api），fallbackFactory bean 经自动装配注册（引 jar 即生效）。消费方三件套：引 api jar + resilience4j starter、`@EnableFeignClients(clients = {...})` 显式列表、yml 开 `spring.cloud.openfeign.circuitbreaker.enabled` + 超时 connect 1s/read 5s（TimeLimiter 处置见 backend-spec）。`@FeignClient` 必带 `fallbackFactory`（守护测试检查）；调用方保留 `catch (FeignException)` 二层兜底，降级 R 走既有 `code!=SUCCESS` 分支转译域码（等价语义）；熔断打开期行为差异：半开恢复前降级持续，属预期。特例记档：translate-remote-starter 程序式 client（common 包不可扫描 + 缓存层降级自洽）。服务间调用由 cloud-common-inner-starter 全局拦截器自动携带 X-Inner-Secret 共享密钥头（2026-11-09，契约 2026-11-09-inner-access-secret-api.md）。
- **服务间 inner 准入（2026-11-09，v2 密钥轮换轮扩展）**：/inner/** 服务侧强制共享密钥——引 cloud-common-inner-starter 即生效无开关，未配置密钥恒 401 fail-closed 不阻断启动；拒绝=HTTP 401+R JSON 统一报文常量时间比对；登录链/MQ/xxl-job 无用户态线程天然覆盖。**密钥来源抽象 InnerSecretSource**：Redis 活跃集优先——单键 `inner:secret:active`（`{"version",secrets:[{value,expireAtMs}]}`，逐把常量时间比对、本地时钟剔过期、缓存 TTL `cloud.inner.cache-ttl-seconds` 默认 30s、Redis 访问报错粘性续用旧快照），键缺失回落静态键 `cloud.inner.shared-secret`（v1 行为；Nacos per-service 三服务配置，双租户同内容）。**密钥生命周期归 cloud-system**：管理端点 `/system/inner-secret/page|status|rotate|revoke`（出参仅掩码，perms `system:innerSecret:*`，前端页路由 `/system/inner-secret`）+ xxl-job 任务 id 12 每分钟清扫过期/自愈重发活跃集/到期前 24h 自动轮换（参数 `cloud.inner.rotation.{validity-hours,overlap-seconds,lead-hours}`，发布在 DB 事务外、失败软失败重试 3 次）；发布失败/活跃集空告警=log.error+站内信 admin 角色（Redis 去重 1h）；错误码 3050 不存在/3051 最后一把禁作废/3052 发布失败/3053 重叠窗频控。首切过渡：键不存在→存在的首次发布尾追静态过渡项（存活 overlap+2×缓存 TTL），收发双方零 401 缝隙。契约两份：`2026-11-09-inner-access-secret-api.md`（运行时 v2 分发语义）、`2026-11-09-inner-secret-admin-api.md`（管理端点）。
- **事务消息与消费幂等（cloud-common-rocketmq-starter，2026-10-09）**：跨服务最终一致写路径用 RocketMQ 事务消息（同步接口签名/返回语义保持，远端动作事务消息化+结果事件回写收敛）。**生产方法编排化去 @Transactional**——本地写全在 `TxLocalExecutor.executeInTx`，与 mq_tx_log insert 同在 starter listener 单事务（COMMIT 决策返回前本地事务必已提交，双事务边界即违规）；主键 snowflake 预生成显式写（半消息体先于落库需知 businessKey）；`TxMessageSendException`=半消息失败**本地零写**。两表口径：`mq_tx_log`（uk_tx_no 回查依据+business_type/key 审计）、`mq_consume_dedup`（uk(consumer_group,msg_key)）——两表清理走 xxl-job（clean-cron 键退役，保留天数仍走 cloud.common.rocketmq.*）。消费幂等**双层**：L1 继承 `DedupRocketMQListener`（先插 dedup→DuplicateKey=已消费 ACK 跳过→doConsume 异常删行放行重试）；L2 业务 uk 幂等（建单类）标注 `@UkIdempotentListener` 豁免+catch DuplicateKeyException 吸收——二者必有其一（守护测试检查）；回写 UPDATE 用条件写幂等三防（`WHERE approval_id IS NULL`/`WHERE status=0`，重投/乱序/双写同值无害）。消费失败三分类：幂等吸收→ACK；确定性业务失败白名单→转结果事件+ACK；未知/系统异常→重试 maxReconsumeTimes=3→%DLQ% 死信人工。命名：topic 大写蛇形、producer group `p_<svc>_tx`、consumer group `g_<svc>_<域>`；rocketmq.name-server/producer.group 配置走 Nacos 不进仓库。消息契约（topic/tag/KEYS/消息体/消费分支）随 API 契约文档维护（跨服务唯一对齐物），事件消息模型归提供方 api 模块 `mq/` 子包。**审批状态本地投影（2026-10-09 投影轮）**：跨服务状态回写不再落业务表条件 UPDATE——`approval_projection` 投影表落业务侧库（bpmn_approval 只读副本 read model，真相源唯一不变；`uk_business(business_type,business_key)` + `idx_approval_status`，行永不删无 deleted 列），对外 status 由读侧派生 `CASE WHEN create_result=2 THEN 4 ELSE IFNULL(approval_status,0) END`（投影列永不落 4）。**事件唯一监听对象落提供方 api 模块**（cloud-bpmn-api `projection/` 包：Listener 三分支 upsert 单调不变式——CREATE_RESULT 只写 create_result/approval_id/pid、TERMINAL 只写 approval_status、对账写 diff 列，任意乱序/重投收敛 + Reconciler 单轮对账（xxl-job CRON 每分钟 `0 * * * * ?` 调度：cloud-bpmn-api 薄壳 handler + admin 任务 id 7，2026-10-10 迁移；Nacos interval 键退役）+按需对账，Feign 失败本轮放弃不抛）；消费方（如 cloud-system）引 jar 即得业务零代码，`cloud.bpmn.projection.enabled=true` + `consumer-group`（组名沿用防 offset 重放）两行配置显式启用，**默认关**（防提供方 bpmn 引 jar 自我消费）。业务表零状态列（sys_leave 已物理删列），读路径 mapper XML `LEFT JOIN approval_projection` 派生（SQL 层 CAST CHAR 规避 TINYINT→String；业务对投影表**只读**，写权归框架——守护两规则强制：业务模块禁自建 APPROVAL_EVENT_NOTIFY 消费者 / 业务 SQL 禁写投影表）；api 模块职责自本轮起不止契约（client/domain/fallback），另承载框架组件——沿 translate-remote-starter 特例先例记档。
- **xxl-job 分布式调度（cloud-common-xxljob-starter，2026-10-09 整合）**：admin 容器 `xuxueli/xxl-job-admin:3.5.0` → http://127.0.0.1:18081（**3.5.0 无 /xxl-job-admin 前缀**；`admin 镜像 tag ≡ xxl-job-core 版本`，同批升级；UI 登录 admin/123456，登录 POST `/auth/doLogin`）。接入模板=服务引 starter 依赖 + Nacos 两层配置（共享 `cloud-common.yaml`：`xxl.job.admin.addresses/executor.logpath/executor.logretentiondays`；per-service：`cloud.common.xxljob.enabled=true` + `xxl.job.executor.{appname, port, ip, accessToken=default_token}`）。**enabled 默认关**——未配 starter 零装配，admin 容器未起不阻断服务启动；显式开启后 executor 绑端口 19202/19203，绑定失败会阻断服务启动（运维注意）。DB 为独立 `xxl_job` 库（官方 8 表+种子段，`scripts/sql/2026-10-09-xxl-job-init.sql` 不可重放——重放先 DROP DATABASE）。@XxlJob 任务模板=各服务 `job/CloudDemoJobHandler`（验收后保留）+ 审批投影对账薄壳 `approvalProjectionReconcileJobHandler`（cloud-bpmn-api projection 包 @XxlJob 薄壳、宿主 cloud-system，admin 任务 id 7 CRON 每分钟——**首个真实任务**，api jar 框架组件 job 形态记档：@Bean 注册的 @XxlJob 方法可被宿主 XxlJobSpringExecutor 收集，2026-10-10 对账迁移轮实证；服务本地任务类仍须落 `job/` 包，守护两规则强制：禁 new XxlJobSpringExecutor / @XxlJob 类落位 job/ 包）；@Scheduled 已**全量清零**（2026-10-10 MqTableCleanJob 迁移收官：两组各一任务 id 8/9 handler `mqTableCleanJobHandler`，@EnableScheduling 自 starter 摘除——新定时任务一律 xxl-job，守护/backend-spec 强制；唯一记档例外=异步任务组件的自管清扫：引擎线程周期做僵尸判死与保留期清理，不走计划注解、不依赖 admin 控制台在线，理由与逃生口见「异步任务组件」约定，2026-12-03）；inner 密钥轮换 `innerSecretRotateJobHandler`（cloud-system job/ 包，admin 任务 id 12 CRON 每分钟：过期清扫+活跃集自愈重发+到期前 24h 自动轮换——2026-11-09 轮换轮，语义见「服务间 inner 准入」）。
- **AI 基座业务端点（RAG 域，2026-10-13 首轮；2026-11-14 完全拆分为三工程）**：**三工程双服务**——`cloud-ai-common/`（共享底座：db/tx 事务、config 骨架+settings provider（服务 config 注册、库侧 get_settings 委派）、model_factory/redis_client 单例工厂、security 五头身份、Nacos 注册、schemas 共享模型，服务经 uv path dep editable 引用）+ `cloud-base-rag/`（`app.py` :8011，Nacos 服务名 cloud-base-rag，库 cloud_ai_rag）+ `cloud-base-agent/`（`app.py` :8012，cloud-base-agent，库 cloud_ai_agent），各工程独立 pyproject/lock/venv/.env；域归属 rag/ → rag 工程，agent/ + mcp_server/ + mcp/ → agent 工程，共享代码上移 cloud-ai-common；交叉引用由三份守护测试强制（旧包名与兄弟工程包名零残留）；网关按路径分段 `/ai/rag/**`→rag、`/ai/agent/**`+`/ai/mcp/**`→agent（单路由与全量入口 main.py 均已删除，8010 退役）。rag 服务另挂 MCP 服务端 `/mcp`（fastmcp streamable，2026-11-13 RAG 检索 MCP 化轮）：唯一工具 `rag_search_kb`（kb_id/query/top_k，登录即可，服务端强制知识库可见性——管理豁免/本人/授权三链同管理面口径）；双主体认证=X-MCP-Client-Secret（常量时间比对，`.env` `CLOUD_BASE_AI_MCP__CLIENT_SECRET`，agent 发送侧同源）+ Bearer JWT 不验签取 jti 查 6379 `sso:online:{jti}` 得五要素身份（网关已验签、会话键即身份源；拒绝=HTTP 401 + R JSON 与 Java MCP 面同文案）；网关屏蔽 `/ai/rag/mcp`（agent 直连 8011，路由 SetStatus 403 + 白名单成对）。agent 侧零代码：内置注册行 RAG(id=2, is_builtin=1，种子 `cloud-base/scripts/sql/2026-11-13-rag-mcp-server.sql`) 同步自动发现 rag_search_kb、审核发布后可绑定运行（调用头自动注入双主体）；检索失败 5030。契约 `2026-11-13-rag-mcp-tools-api.md`；冒烟 `cloud-base-rag/scripts/smoke/smoke_rag_mcp.py`。`/rag/chat`（非流式）+ `/rag/chat/stream`（SSE 流式，网关前缀 `/ai`）——SSE 帧协议 `data:{"content":…}` / `data:[DONE]` / `data:{"msg":…}`+`[DONE]`（**前端 `cloud-web/src/utils/sse.ts` 定死，后端对齐**；异常绝不裸断流，403/1001 走 R JSON 非 SSE 帧——契约 `2026-10-13-ai-rag-chat-api.md` §3）。鉴权消费网关注入的 `X-User-Perms`（`security.require_perms`，对齐 Java HeaderAuthFilter 403 语义；**本地直连调试须手工带 header**）。LLM=`ChatOpenAI` 直连 DeepSeek（`use_responses_api=False` 显式防误路由；lru_cache 单例工厂）。错误码 AI 段 5xxx（5001 LLM 调用失败 / 5002 未配置，接续 5003 起）。LLM 配置 `.env` 六键 `CLOUD_BASE_AI_LLM__*`（**key 真值仅本地 .env 不入库不入档**，空=运行时 5002 不阻断启动）；菜单种子 18/181（perms `ai:chat:list`）。e2e `npm run e2e:aichat`（route mock 分层，不进 `e2e` 聚合）；事务=service 层 @transactional 声明式（db/tx.py：正常返回提交/异常回滚/嵌套合并，dao 保持显式 session 参数，2026-10-14）。
- **MCP 工具面（2026-10-17 MCP server 轮 + 组件抽取轮）**：安全组件收敛在 `cloud-common-mcp-starter`（任意 Java 服务可引，Java 侧唯一宿主 cloud-system；spring-ai-starter-mcp-server-webmvc，协议显式 `streamable`，端点 `/mcp`；Python 侧第二内置 MCP 服务见「AI 基座业务端点」——cloud-base-rag :8011 /mcp，注册表内置行由 SYSTEM 单行扩为多行）——**网关屏蔽 `/system/mcp`**（route SetStatus 403 + AuthGlobalFilter 白名单成对落地，与 /inner 同款；服务间面不外露）。**双主体认证**（starter `McpAuthFilter`，HIGHEST_PRECEDENCE）：`X-MCP-Client-Secret`（常量时间比对，值在 Nacos `cloud.mcp.client-secret`，改值须两租户发相同干净内容——见上方 Nacos 双写坑）→ `Authorization: Bearer` JWT 验签 → Redis 在线检查；拒绝=HTTP 401 + R JSON `{"code":401,"msg":"MCP 认证失败","data":null}`。工具级权限：**`@McpRequirePerm` 注解 + starter 内置 @Around 切面**（空值=登录即可；`@Tool` 方法必须逐个标注，cloud-system 守护测试强制，漏标构建期红）；拒绝走框架 isError + 文本 `PERMISSION_DENIED: <perms>`（converter 对齐全局 Jackson 口径：Long→String、日期 pattern）。`cloud.mcp` 三键：`enabled` 默认关（不配零装配）、`client-secret` 在 Nacos、`endpoint-pattern` 须与 spring.ai 端点对齐（不对齐启动告警）；另有不依赖 enabled 的哨兵告警（配了 spring.ai server 名却没开组件时提醒）。工具类约束：必须以 Spring bean 注册、不实现接口（保 CGLIB 代理路径）且为 public 类；切面切点必须字面量形式（绑定式需 -parameters 编译参数，本工程未启用，会静默不命中）。两工具：`system_query_users`（perms `system:user:list`）/ `system_query_dict_items`（登录即可）。AI 侧（cloud-base-agent）客户端通道：fastmcp 4.1.0（headers 须显式构造 StreamableHttpTransport，无顶层参数；call_tool 固定 `raise_on_error=False`）、`mcp/perm.py` TOOL_PERMS=契约 §5 唯一实现处、直连 9202 不走网关（网关屏蔽是刻意设计）、错误码 5009 调用失败/5010 未配置（空 secret 不阻断启动）。契约 `2026-10-17-mcp-tools-api.md`；设计 `2026-10-17-mcp-server-integration-design.md`；通信原理与运行时实证 `2026-10-17-mcp-communication-internals.md`；真连接冒烟 `cloud-base-agent/scripts/smoke/smoke_mcp_system.py`。
- **数据权限组件（cloud-common-dataperm-starter + remote-starter，2026-11-16 组件抽取轮；此前机器面寄居 cloud-system-api dataperm/ 包）**：双模块镜像 translate 形态——机器面 starter（包 `com.cloudai.common.dataperm`，2026-11-17 起按对象职责分五子包+config：`annotation/` 标注面（@DataPermEvaluate/@DataPermVo）、`evaluate/` 求值链（切面（AOP 化见 `2026-11-16-dataperm-aop-evaluate-design.md`）、求值结果 holder、`DataPermEvaluationProvider` 后端 SPI）、`column/` 列裁剪链（advice/applier/ThreadLocal 上下文/请求级双清/VO 列声明断言）、`domain/` 规则模型（RowFilter/RowGroup/RowPredicate/ColumnScope/DataScope/谓词与类型枚举/可过滤列 FilterColumn(s)/操作常量）、`util/`（EntityFieldResolver 实体字段取值）；测试类留包根聚合）+ 远程求值 remote-starter（`RemoteDataPermEvaluationProvider` fail-closed 胶水 + `DataPermRemoteAutoConfiguration` 程序式 FeignClientBuilder 构建 DataPermClient——**引依赖即用零配置零代码**，bpmn 手写胶水与 @EnableFeignClients 条目已删；分包映射见 `docs/superpowers/plans/2026-11-17-dataperm-package-by-responsibility.md`）。**契约不搬家**：DataPermClient + wire 模型留 cloud-system-api（服务间契约归提供方 api 模块），system-api 反向依赖 dataperm-starter（toColumnScope/toRowFilter 产 starter 类型）。**本地优先双保险**：provider 与 client 均 @ConditionalOnMissingBean——cloud-system 本地 provider（`LocalDataPermEvaluationProvider`，主通道不引 remote 模块）优先；消费方已 @EnableFeignClients 注册 DataPermClient 则程序式构建让位。超时 connect 1s/read 2s；程序式 client 无 circuit breaker（求值失败统一 catch-all fail-closed，语义与熔断打开期一致）。**无功能开关**：关闭=求值后端缺失=调用即拒绝 fail-closed，开关只会制造全量报错面（与 translate-remote 的安全降级语义不同）。自动装配激活面与抽取前逐服务一致（system-api 传递依赖 starter）。跨库消费方接入 = 引两个 starter 依赖 + `@DataPermEvaluate` 标注 + 一份本服务的资源声明文件（见本段末）。设计 `2026-11-16-dataperm-starter-extraction-design.md`；契约 `2026-10-10-dataperm-component-api.md`（声明文件化轮零改动）。**资源声明文件（2026-12-06 声明文件化轮——把「Java 静态注册」再演进为文件登记）**：资源的列清单不再写在 Java 里，每资源一份 `src/main/resources/dataperm/<资源标识>.yaml`（键：order / resource / label / service / kind / vo-class / entity-class / mapper-xml / columns / filter-columns / page-routes / read-paths，键义见设计 §4）。提供方注册表 `DataPermResources` 在**类加载期**读 classpath 填充（公共访问面不变；消费方手抄清单的启动断言类已退役）。**校验分两层、失败即阻断**：启动期由 starter 自动装配的 `ResourceDeclarationStartupCheck` 核对文件结构、归属、类与字段、读路径标注，通过打一行汇总日志，没有声明文件的服务（sso / aggregate）里是空操作；构建期由 cloud-system 与 cloud-bpmn 的守护测试核对可过滤列在 mapper XML 里有 `p.field == '字段名'` 分支、带 `@DataPermEvaluate` 的方法都已登记、页面路由在前端路由注册表 `viewRegistry.ts` 里存在（单向耦合：前端改路由键须同步改后端声明文件）、业务服务 main 源码禁 `new FilterColumn(`。**跨服务资源两份文件**：规则库所在服务持提供方副本（不写 vo-class / entity-class / mapper-xml——对方的类在这里看不到），读路径所在服务持消费方副本（写类名），两份除这三个键外逐键相同（守护测试构建期比对，任一端单独构建都会红）。受控读路径登记为 `类全名#方法名`（带求值标注的 Service 读方法；列表与详情共用列规则，不按接口拆文件）。不热更新、不进 Nacos（可过滤列与手写 SQL 分支绑定，配置先于代码生效会让列表与详情行为分叉）。接入新资源 = 加一份声明文件 + Service 读方法加求值标注 + mapper XML 补谓词分支，守护规则自动覆盖。设计 `2026-12-06-dataperm-resource-declaration-files-design.md`；计划 `2026-12-06-dataperm-resource-declaration-files.md`。
- **异步任务组件（cloud-common-async-task-starter，2026-12-03 组件化轮；取代 2026-11-10 的独立服务 cloud-task:9204——翻案理由：提交与失败告警两跳跨服务、启动恢复按全表重置在多实例下会并发重跑、一个演示 handler 背着一整套部署面，见设计 §2）**：任务引擎内嵌到各业务服务，任务域零跨服务调用。`cloud.common.async-task.enabled=true` 才装配（**默认关**；开关放宿主入仓 application.yml，local 离线模式同样生效；无库服务 sso/gateway/aggregate 与全部 api 模块被 starter 守护规则禁止依赖——组件带 mybatis 与数据源）；表 `async_task` 建**宿主自己的库**（流水式**无 deleted 列**，starter 守护测试按反向规则强制；幂等键 `uk_type_biz(task_type,biz_key)`；DDL `cloud-base/scripts/sql/2026-12-03-async-task-component.sql`，落库走同目录 `2026-12-03-async-task-apply.py create`）。包 `com.cloudai.common.asynctask` 按对象职责分 `annotation/spi/engine/service/controller/domain/mapper/convert/config`。执行引擎沿旧设计：DB 轮询 1s（`PollingLoop`，SmartLifecycle 自管线程）+ 两步条件写认领（listQueuedIds → claimTasks `WHERE status=0` → listClaimed；认领 SQL 显式 LIMIT 是取数语义）+ 线程池并发 8 + 进度节流 500ms + 协作取消（cancel_requested 标记，handler 检查点生效）+ 自动重试；**状态推进全部单语句条件写、零事务**（条件写语义，at-least-once）。**多节点语义**（归属标识 `executor_id`=hostname:server.port，容器化可用 `executor-id` 钉稳定值；同主机同端口不得双活）：启动恢复与优雅停机交接都只重置**本机身份**的执行中行（旧的全表重置已删）；进度/终态/自动重试的条件写带归属条件；检查点 `ctx.checkCanceled()` 比对归属（行被别的节点认领即停）；超时判定一律用数据库时钟——本机看门狗每轮只看自己的行，`SweepLoop` 每 60s 对任意节点的行做僵尸判死（宽限 `zombie-grace-seconds` 默认 300s）并做终态行保留期清理（`retention-days` 默认 30 天）；三条失败终态路径统一走 `failTerminal`（条件写命中才回调告警，同任务只告警一次）。**清扫自管是「定时任务一律 xxl-job」的唯一记档例外**：判死是正确性机制，不能依赖 admin 控制台在线；`sweep-interval-ms=0` 可关自管清扫，由宿主在 job/ 包写 xxl-job 薄壳调 `AsyncTaskSweeper.sweep()`。业务侧接入：**提交=进程内调用** `AsyncTaskSubmitter.submit(AsyncTaskSubmitRequest)`——submitter 自身不带事务，SqlSession 加入调用方活跃事务（业务回滚则任务行同回滚；自带事务反而会把调用方外层事务标成 rollback-only）；handler=实现 `TaskHandler` 的 `@Task("type")` 类，落宿主 `handler/` 包（守护规则强制），**必须幂等**（at-least-once），TaskHandlerRegistry 启动 fail-fast（重复类型码即失败）。演示入口 cloud-system `/system/task-demo/submit`（perms `task:demo:submit`）。错误码 6xxx 沿用：6001 类型未注册/6002 参数非法/6003 幂等键冲突（msg 含既有 taskId）/6004 状态不可取消/6005 状态不可重试/6006 不存在。失败告警走 SPI `TaskFailureListener`（组件不强加告警通道，实现必须自吞异常）：cloud-system 进程内直调 `NotifySendService.sendByCode`（模板码 `task_fail_alert`，id 5，收 admin 角色，linkUrl /task/async）——软失败不阻断任务链。管理面由组件内置 `AsyncTaskController` 提供 `{svc}/async-task/page|{id}|{id}/cancel|{id}/retry|summary`（perms `task:asyncTask:list/cancel/retry` 跨服务统一、不按服务拆；菜单种子 40/401-404 与前端路由 `/task/async` 沿用）。**统一总览**：cloud-aggregate `GET /aggregate/async-task/summary`（登录即可；静态服务表 `cloud.aggregate.async-task.services[]`；每提供方一个 Feign 客户端落其 api 模块——本轮 `cloud-system-api` 的 `AsyncTaskSummaryClient` + 镜像 `AsyncTaskSummaryVo`；段状态复用 7001/7002，total 只对 200 段求和）；摘要端点形态语言无关，Python 服务实现同形态端点即可纳入（Python 侧异步各语言自管，旧「跨语言派发」演进项已废弃）；前端 `/task/async`=各服务 × 状态汇总表 + 按服务下钻明细。**接入新宿主**（如 cloud-bpmn）= pom 引 starter + 入仓 application.yml 开开关 + 自己的库建同一张表 + handler 落 handler/ 包 + 守护规则 + 聚合静态表与其 api 模块各加一行（设计 §10）。契约 `2026-12-03-async-task-component-api.md`；设计 `2026-12-03-async-task-component-design.md`；冒烟 `cloud-base/scripts/smoke/smoke_async_task.sh`；旧库与 xxl-job 行退役 `2026-12-03-async-task-apply.py retire`（带前置断言）。**运行时验收欠账**（2026-12-03 基础设施停机，清单见 `docs/handoff/backend.md`）：建表、旧库退役、local 配置再生、起服 curl、冒烟真跑、Nacos `cloud-task.yaml` 删除（等用户点头）。
- **纯读聚合服务（cloud-aggregate:9205，2026-11-14）**：多下游数据单请求汇总，工作台首场景 `GET /aggregate/workbench`（登录即可无 perms：我的待办 top5 + 我的审批 top5 + 未读通知摘要）；第二场景=异步任务总览 `GET /aggregate/async-task/summary`（各服务任务状态计数摘要，2026-12-03——语义见「异步任务组件」约定；段准入预判与段状态转译抽在 `SectionStatusMapper` 供两场景共用）。**复用下游外部用户面**（`/bpmn/task/todo`、`/bpmn/approval/page`、`/system/notify/summary`，提供方零改动）——X-User-* 五头经 ThreadLocal 上下文 + Feign 出站拦截器透传，下游 @PreAuthorize/数据权限/字段翻译照常生效；段式失败状态：整体恒 HTTP 200 + code 200，段自带 status/msg/data（200 正常 / 7001 无权限 / 7002 下游失败，段间完全隔离，前端只认 `section.status === 200`）；段准入预判查 X-User-Perms（与下游 authorities 同源同判，无权限段不发下游）。并行编排=固定线程池（`cloud.aggregate.pool-size` 默认 8，SynchronousQueue + CallerRuns 池满退化串行）；**熔断执行线程陷阱（2026-11-14 集成验收实测）**：resilience4j 熔断包装的 Feign 调用默认被 submit 到工厂独立线程池执行（timeLimiter/bulkhead 两路径皆然，`disable-time-limiter` 拦不住），任何依赖 ThreadLocal 的出站拦截器会拿空上下文——聚合服务以 `Customizer<Resilience4JCircuitBreakerFactory>` 注入同线程 executorService 根治（AggregateFeignConfig；三胞胎出站拦截器无 ThreadLocal 依赖故无症状，但同样在发生）；**不引 cloud-common-inner-starter**（只调外部面，服务间密钥不进非 inner 通道——cloud-aggregate 守护测试反向强制）。出参**镜像类**落提供方 api 模块（cloud-bpmn-api `domain/TaskVo|ApprovalVo`、cloud-system-api `domain/NotifySummaryVo|AsyncTaskSummaryVo`（后者控制器物理在异步任务组件里，但端点所属服务是 cloud-system，镜像仍归其 api 模块），纯字段无注解；字段清单冻结进契约 §3，聚合服务守护测试逐字段断言防漂移——提供方改端点出参必须同步镜像与契约）；BpmnWorkbenchClient / NotifyUserClient / AsyncTaskSummaryClient（contextId 与既有 inner client 区分）。错误码 7xxx；无 DB/无 Redis/无 xxl-job/无 MQ/无 /inner 面。契约 `2026-11-14-aggregate-workbench-api.md`；设计 `2026-11-14-aggregate-service-design.md`；冒烟 `cloud-base/scripts/smoke/smoke_aggregate.sh`。
- **Nacos 配置**：各服务 `spring.config.import: optional:nacos:${spring.application.name}.yaml` + `optional:nacos:cloud-common.yaml`（共享配置，system/bpmn 自 xxl-job 轮起接线；import 块自 2026-11-15 起写在 application.yml 尾部 `on-profile: "!local"` 门控文档内——local 激活即跳过 import，见「Nacos 配置本地备份」段）；JWT 密钥、Redis 连接等放 Nacos 不进仓库。
- **公共模块自动装配**：业务服务引依赖即生效；用户自定义同名 bean 会覆盖（@ConditionalOnMissingBean）。网关是 WebFlux——**不得引入 spring-boot-starter-web**；GlobalExceptionHandler 的 advice 只覆盖 WebMVC controller（网关鉴权拒绝由 AuthGlobalFilter 直接写 R JSON，见"认证链路"）。
- **DDL**（阶段2起）：逻辑删除列必须 `deleted TINYINT NOT NULL DEFAULT 0`（NULL 行会被 @TableLogic 过滤隐身）。
- **跨域只在网关做**（下游配 CORS 会产生双 ACAO 头）。
- 包名 `com.cloudai.<service>`，groupId `com.cloudai`。

### 编码规范（自 cloud-system 沉淀、适用全部后端服务；三层保障 = 本节 + `/backend-spec` 技能 + ArchitectureGuardTest）

**分层依赖**：Controller → Service → Mapper（XML）。Controller 禁止 import mapper；Feign 内部接口放 `controller/feign/` 子包。

**Controller 层**：
- 两行式返回——禁止内联 `return R.ok(service.xxx(...))`：
  ```java
  SysUser user = manageService.detail(id);
  return R.ok(user);
  ```
- `@PathVariable("id") Long id` 必须显式命名（Spring 6.1 隐式命名在无 -parameters 时 500）
- 管理端点必须 `@PreAuthorize("hasAuthority('module:entity:action')")`，权限标识需先入 sys_menu 种子

**Service 层**：
- 业务校验前置（空值/空白 → BusinessException）+ 唯一性查重 + `DuplicateKeyException` 兜底转业务码（防并发 TOCTOU 与墓碑占键）
- 多表写操作 `@Transactional(rollbackFor = Exception.class)`；只读不加
- 错误码分段：1xxx 通用 / 2xxx 认证 / 3xxx system（新增实体接续分配，如 3008+）/ 6xxx 异步任务组件（6001-6006）/ 7xxx aggregate（段状态 7001 段无权限 / 7002 段下游失败，新增聚合域码从 7003 接续）
- 写操作审计：操作人显式传参 `SecurityUtils.currentAccount()`；审计时间（create_time/update_time）一律 SQL `NOW()` 取数据库时钟（同语句 NOW() 恒定，保持插入 create=update 同值），Service 层不再传时间参数；MP 填充件同口径（SELECT NOW() 偏移缓存，探针失败回退 Java 时间）

**持久层（手写 SQL，mapper XML）**：
- 主表（带 deleted）所有查询/更新 WHERE 显式 `deleted = 0`；删除 = `UPDATE SET deleted=1` + update 审计两值；纯关系表（sys_user_role/sys_role_menu）物理 DELETE
- 只用 `#{}` 占位（禁 `${}`）；分页用 `IPage<T> method(Page<T> page)` + XML 不写 LIMIT；`LIMIT 1` 仅唯一键防御
- 动态列用 `<trim>/<set>` + `<if>`（等价 MP NOT_NULL 策略，避免 NULL 打穿 NOT NULL DEFAULT 列）
- 聚合查询优先 JOIN 一次成型（参考 selectPermsByAccount）
- 列名-实体映射依赖驼峰（application.yml 已显式 `map-underscore-to-camel-case: true`）
- **索引**：每表 DDL 按查询清单显式设计索引（`uk_` 兼查重、关联列/高频 WHERE/排序列补 `idx_`，取舍写明）；迭代新增查询路径时审查既有表索引（EXPLAIN 抽查，缺失出增量 ALTER）

**DTO/实体**：密码类敏感字段 `@ToString.Exclude` + `@JsonProperty(WRITE_ONLY)`；关联表实体不继承 BaseEntity（纯关系，无逻辑删除列）

**通用约束（2026-10-05 追加，全后端强制）**：
1. **DDL 每列必须有 COMMENT**（含关联表与审计列）
2. **mapper.xml `<if>` 标签体必须换行**（`<if test="...">` 与内容、`</if>` 不写同一行）
3. **Controller 方法必须有 javadoc 注释；入参与返回必须是对象（DTO），禁止 Map 接参/返回**
4. **Service 层 catch 异常必须 `log.error` 记录根因后再转业务异常**（@Slf4j）
5. **方法单一职责**：方法体以 ≤50 行为目标、100 行硬上限，超限必须拆分；**入参超过 3 个必须封装为对象**
6. **Spring 属性注入优先对象封装**：同前缀多值用 `@ConfigurationProperties` 对象（如 JwtProperties），不散装 @Value
7. **方法命名**（Service/Mapper 层）：`findXxx` 单查 / `saveXxx` 新增 / `updateXxx` 修改 / `pageListXxx` 分页 / `listXxx` 列表 / `deleteXxx` 删除 / `countXxx` 计数（Controller URL 路径不受影响）
8. **实体状态枚举**：状态类字段（status/deleted 等）在**实体类内部**建嵌套枚举，**枚举名以 Enum 为后缀**（如 `SysUser.StatusEnum{NORMAL(0),DISABLED(1)}`，含 code 与 of(code)），**字段类型保持 Integer 映射**；Java 代码引用枚举常量禁魔法数（SQL 字面量除外）
9. **VO 隔离**：Controller 返回一律 VO 对象（禁 DB 实体直出）；**Service 层统一转换**（多处时集中 `convert` 包静态方法），转换用原生 setter 逐字段设置，**禁三方拷贝工具**（BeanUtils/mapstruct 等）
10. **注释与文档可读性**（2026-10-14 追加，含 Python/前端工程）：注释只写「做什么 + 为什么」，决策过程与轮次历史不进代码；决策代号（D1/T5/方案B/spec §n 等）禁止裸引用——展开成一句话或补文档路径；一行注释一件事，术语首现给解释。文档/报告结构化、结论先行、一段一主题。完整标准与正反例：`docs/multi-agent-dev-sop.md`「文档与注释可读性标准」

**后端开发规范基准**：`/backend-spec` 技能（DDL 与索引设计→Controller 全套模板 + 事务口径 + 检查清单；**不止新增 CRUD**，迭代功能涉及 SQL 亦适用）；机械规则由 `cloud-system` 的 `ArchitectureGuardTest` 强制（内联 R.ok/隐式 @PathVariable/Wrapper/BaseMapper/controller 依赖 mapper/XML `${}`/单行 `<if>`/Map 接参/实体内嵌枚举无 Enum 后缀等，写错构建即红）。

**AI 基座（三工程：cloud-ai-common / cloud-base-rag / cloud-base-agent）开发规范基准**：`/ai-spec` 技能（Python 分层依赖→实体/DAO/Service/Router 模板 + `@transactional` 事务口径 + 错误码 + 外部系统接入清单）；机械规则由三份 `tests/test_architecture_guard.py` 强制（各工程一份同源同步演进——router 不碰 dao/dao 不提交事务/service 的 except 必须记日志/用 current_session 必带 @transactional/实体列必带 comment/旧包名与兄弟工程包名零残留，写错测试即红）。接入新外部系统须附真连接冒烟脚本（各服务工程 `scripts/smoke/`）。当前欠账清单：`docs/handoff/ai.md`。

### 开工前必读

项目已过了最初的 4 阶段骨架期，现在按「轮」迭代，没有阶段编号。开工前按顺序查三处：

1. **同域最近的 plan**：`docs/superpowers/plans/` 按日期倒序，末尾「移交」章节是上一轮留下的未兑现事项。
2. **契约**：`docs/superpowers/contracts/`，改动涉及接口时它是前后端唯一对齐物。
3. **设计取舍**：`docs/superpowers/specs/`，翻案前先读当时为什么这么定。

骨架期的两份历史计划仍有价值（DDL 陷阱、Redis 序列化契约、网关加固、refresh 键模型、权限快照失效等已知取舍）：
`docs/superpowers/plans/2026-10-04-cloud-base-phase1-skeleton.md`、`docs/superpowers/plans/2026-10-05-cloud-base-phase23-rbac-login.md`。

新功能一律按 superpowers 流程先写 spec/plan 再动代码。
