# 数据权限资源声明文件化技术方案（纯后端重构轮）

- 日期：2026-12-06
- 状态：**待主控审查**——架构-agent 出品，配合用户拍板结论四项（2026-12-06）
- 计划：`docs/superpowers/plans/2026-12-06-dataperm-resource-declaration-files.md`
- 契约：**本轮零契约变更**。`docs/superpowers/contracts/2026-10-10-dataperm-component-api.md` 及其四份增补（`2026-10-11-dataperm-predicate-api.md`、`2026-10-11-dataperm-operators-api.md`、`2026-10-12-dataperm-column-advisor-api.md`、`2026-10-22-dataperm-column-visibility-api.md`）全文不动；前端零改动
- 翻案留痕：本方案把 `2026-10-10-dataperm-registry-refactor-design.md` 定下的「Java 静态注册」再演进为「resources 声明文件」，原因与保留项见 §2；该旧设计文末已追加带日期的修订记录

## 1. 结论与范围

**结论**：每个数据权限资源的列清单与关联信息，从 Java 常量搬到服务模块的 `src/main/resources/dataperm/<资源标识>.yaml`，一资源一文件。加载与校验逻辑放数据权限 starter 新增的 `declaration` 包。提供方注册表的公共方法一行不改，消费点零改动。校验分两层：启动期失败即服务启动失败，构建期失败即构建失败；通过后打一行汇总日志。

用户说的「按接口或界面列表的粒度配置」在这里的落法：文件按资源划分（现状一个资源对应一个列表页），受控接口逐条登记在文件内的「受控读路径」清单里，不另拆接口级文件——同一资源的列表与详情共用同一套列规则，按接口拆会出现多份必须一致的清单。

### 1.1 本轮做什么

| 项 | 内容 |
|---|---|
| 声明文件 | 四份 YAML：cloud-system 三份（leave、user、bpmn_approval 提供方副本），cloud-bpmn 一份（bpmn_approval 消费方副本） |
| 加载器 | starter `ResourceDeclarationLoader`：解析加结构校验，不依赖 Spring 容器 |
| 校验器 | starter `ResourceDeclarationVerifier`（归属规则、类与字段、读路径标注）与 `ResourceDeclarationCrossChecks`（SQL 分支、两份文件比对、页面路由） |
| 启动校验 | starter 自动装配 `ResourceDeclarationStartupCheck`；没有声明文件的服务里是空操作 |
| 注册表改造 | cloud-system `DataPermResources` 静态块改为读文件注册，公共方法不动 |
| 退役 | cloud-bpmn `DataPermColumnDeclarationRunner`，其两段清单与两行断言由声明文件取代 |
| 守护测试 | cloud-system、cloud-bpmn 各加一组「声明与代码一致」核对规则 |

### 1.2 本轮不做

规则数据与表结构不动；求值、行级过滤 SQL、列裁剪、留痕、explain 全部不动；规则配置台与列表页不改（资源中文名暂不出接口）；不支持热更新，不进 Nacos；前端列表页的列标识常量与本声明文件不做自动比对。

## 2. 为什么把「Java 静态注册」再演进（翻案留痕）

直接原因是用户需求（2026-12-06）：这类列清单配置应从 Java 抽到 resources 目录下的独立文件，一资源一份，并登记所属页面与受控读路径，启动时校验登记与代码一致。

2026-10-10 注册表重构落选的三个方向里没有「resources 声明文件」这一项（该设计 §3.4），但其中两条否决理由对文件方案同样成立，本方案逐条应对：

| 当年的否决理由 | 文件方案是否受影响 | 本轮的应对 |
|---|---|---|
| 字段改名后没有编译期拦截，存量规则悄悄变成孤儿（否决「注解驱动」的理由之一） | 受影响：类名写成字符串后，类改名不再编译报错 | 类名、字段名在类加载期与启动期两处反射核对，失败即启动失败；构建期守护测试再核对一遍 |
| 目录里登记了资源，却可能没有任何执行代码，校验能过但规则永不生效（否决「DB 表驱动」的理由） | 受影响：文件里也能写一个没人消费的资源 | 每个资源必须登记受控读路径，读路径方法必须真实存在且带求值标注；可过滤列必须在列表 SQL 里有对应分支 |
| 跨服务的类扫不到，必然双轨（否决「注解驱动」的理由之一） | 不受影响：文件不需要扫描类 | 跨服务资源仍是两份文件，但由构建期逐键比对取代「靠注释约定一致」 |

**保留不动的部分**：

- 注册表的公共访问面（`isRegistered`、`listRegisteredResources`、`getConfigurableColumns`、`getFilterColumns`、`isColumnOnly`、`findFilterColumn`、`assertResource`、`assertColumn`）与「静态而非 bean」的理由：单测免容器可用，类加载期失败暴露最早。
- 两类反射断言的语义与单一实现：可配列是带 `@DataPermVo` 的 VO 的 String 字段；可过滤列是实体（含父类）字段且类型匹配。
- 断言失败即启动失败；库内一致性检查器只告警不阻断。
- mapper XML 显式谓词分支与兜底 `AND 1 = 0`。
- 资源标识是规则表存量规则的键，改名会让存量规则变孤儿，本轮三个标识一律不改。

## 3. 架构

### 3.1 文字版架构图

```
构建期（守护测试，两个服务各一组规则）              运行期（启动）
┌ cloud-system ──────────────────────────────┐   ┌ cloud-system ──────────────────────────────────────┐
│ src/main/resources/dataperm/               │   │ DataPermResources 类加载期                          │
│   leave.yaml（本地）                        │   │   读取 classpath*:dataperm/*.yaml                   │
│   user.yaml（仅列级）                       │   │     → 解析 + 结构校验（starter 加载器）              │
│   bpmn_approval.yaml（提供方副本，无类名）   │   │     → 逐份调用既有三个注册方法                      │
│     ▲ 两份文件逐键比对（除三个类名键）        │   │     → 类与字段断言（既有两类断言）                  │
┌───┼───────────────────────────────────────┐   │   任一步失败 = 静态初始化失败 = 启动失败             │
│ cloud-bpmn                                 │   │                                                   │
│   dataperm/bpmn_approval.yaml              │   │ ResourceDeclarationStartupCheck（starter 自动装配）  │
│     （消费方副本，带类名）                   │   │   归属规则 → 类与字段 → 读路径标注                  │
│   守护测试：读路径标注 / SQL 分支 /          │   │   通过 → 一行 INFO 汇总；失败 = 启动失败             │
│             页面路由 / 两份文件比对          │   └───────────────────────────────────────────────────┘
└───────────────────────────────────────────┘   cloud-bpmn：同一个自动装配 bean 核对消费方副本
                                                 cloud-sso、cloud-aggregate：无声明文件，空操作
```

### 3.2 数据流

声明文件只在两个时点被读取：提供方注册表类加载时（转成内存注册表）和启动校验 bean 初始化时（核对并打汇总）。之后的一切与改造前相同：规则保存与求值经注册表公共方法校验，资源列表接口按注册顺序出参，列裁剪与行级过滤读注册表里的清单。业务请求路径上不读文件。

## 4. 声明文件

### 4.1 位置与命名

- 位置：服务模块自己的 `src/main/resources/dataperm/`，随 jar 发版。
- 命名：`<资源标识>.yaml`，文件名必须与文件内 `resource` 一致。
- 跨服务资源两份：规则库所在服务 cloud-system 持有提供方副本，不含类名（对方的类在这里看不到）；拥有读路径与类的服务持有消费方副本，含类名。两份除 `vo-class`、`entity-class`、`mapper-xml` 三个键外逐键相同。
- 编码 UTF-8；一文件一资源、恰一个 YAML 文档；键固定，出现未知键即报错。

### 4.2 键的定义

| 键 | 必填 | 取值 | 说明 |
|---|---|---|---|
| `order` | 是 | 正整数，全局唯一 | 展示序。资源列表接口按它升序出参；顺序决定配置台「新建规则」的默认资源（`RuleConfigDialog.vue:573` 取列表首项），所以必须保持现状 leave、bpmn_approval、user |
| `resource` | 是 | 小写标识 | 规则表存量规则的键，不得改名 |
| `label` | 是 | 中文名 | 本轮只存于文件，不出接口 |
| `service` | 是 | 拥有方的应用名 | 决定这份文件是持有方还是对方资源的副本，见 §5.4 |
| `kind` | 是 | `local`、`remote`、`column_only` | 本地、跨服务、仅列级，对应既有三个注册方法 |
| `vo-class` | 条件 | 类全名 | 可配列所在 VO；`local` 与 `column_only` 必填；`remote` 只有消费方副本填写 |
| `entity-class` | 条件 | 类全名 | 可过滤列所在实体；`local` 必填；`column_only` 不得出现 |
| `mapper-xml` | 条件 | 文件名 | 列表 SQL 所在的 mapper 文件；有可过滤列的持有方副本必填 |
| `columns` | 是 | 非空字符串列表 | 可配列，VO 的 String 字段名 |
| `filter-columns` | 条件 | 列表，每项 `field`、`column`、`type`、`label`，可选 `dict-key` | 可过滤列；`column_only` 不得出现；`type` 取 `NUMBER`、`STRING`、`DATE`、`DATETIME` |
| `page-routes` | 是 | 非空列表，以 `/` 开头 | 受控页面的前端路由键 |
| `read-paths` | 是 | 非空列表，`类全名#方法名` | 受控读路径，带 `@DataPermEvaluate` 的 Service 方法 |

### 4.3 示例：`cloud-system/src/main/resources/dataperm/leave.yaml`

```yaml
# 数据权限资源声明：请假申请。一个资源一份文件，文件名 = 资源标识。
# 键的含义与取值规则：docs/superpowers/specs/2026-12-06-dataperm-resource-declaration-files-design.md 第 4 节
# resource 是规则表存量规则的键，改名会让存量规则失效；类名、字段名写错会导致本服务启动失败。
order: 10
resource: leave
label: 请假申请
service: cloud-system
kind: local
vo-class: com.cloudai.system.vo.SysLeaveVo
entity-class: com.cloudai.system.entity.SysLeave
mapper-xml: SysLeaveMapper.xml
page-routes:
  - /system/leave
read-paths:
  - com.cloudai.system.service.LeaveManageService#pageList
  - com.cloudai.system.service.LeaveManageService#findById
columns:
  - title
  - reason
filter-columns:
  - field: id
    column: id
    type: NUMBER
    label: 单号
  - field: leaveType
    column: leave_type
    type: NUMBER
    label: 请假类型
    dict-key: system_leave_type
  - field: startDate
    column: start_date
    type: DATE
    label: 开始日期
  - field: endDate
    column: end_date
    type: DATE
    label: 结束日期
  - field: title
    column: title
    type: STRING
    label: 标题
```

### 4.4 迁移对照（四份文件）

| 键 | leave | bpmn_approval（两份相同） | user |
|---|---|---|---|
| 文件名 | `leave.yaml` | `bpmn_approval.yaml` | `user.yaml` |
| `order` | 10 | 20 | 30 |
| `label` | 请假申请 | 审批单 | 用户 |
| `service` | cloud-system | cloud-bpmn | cloud-system |
| `kind` | local | remote | column_only |
| `vo-class` | `com.cloudai.system.vo.SysLeaveVo` | 提供方副本不写；消费方副本写 `com.cloudai.bpmn.vo.ApprovalVo` | `com.cloudai.system.vo.SysUserVo` |
| `entity-class` | `com.cloudai.system.entity.SysLeave` | 提供方副本不写；消费方副本写 `com.cloudai.bpmn.entity.BpmnApproval` | 不写 |
| `mapper-xml` | `SysLeaveMapper.xml` | 提供方副本不写；消费方副本写 `BpmnApprovalMapper.xml` | 不写 |
| `page-routes` | `/system/leave` | `/bpmn/approval` | `/system/user` |
| `read-paths` | `LeaveManageService#pageList`、`#findById` | `ApprovalQueryService#pageListMy`、`#findById`、`#findDiagram` | `SysUserManageService#pageList`、`#findById` |

`columns` 与 `filter-columns` 的内容逐字平移 `cloud-base/cloud-system/src/main/java/com/cloudai/system/service/dataperm/DataPermResources.java:52-68` 现有三行注册的对应段（字段名、库列名、类型、中文名、字典键都不变）。`read-paths` 里的类全名前缀：leave 与 user 为 `com.cloudai.system.service`，bpmn_approval 为 `com.cloudai.bpmn.service`。

### 4.5 受控读路径为什么用「类全名#方法名」

- 构建期与启动期可以用同一种核对方式：类编译后都能反射，不需要两套机制。
- 求值标注落在 Service 读方法上，它才是被治理的单元；URL 是 Controller 的事，列表与详情共用一套列规则，且外部路径带网关前缀（`/system/leave/page`）与服务内路径不同，容易写错。
- 以后若有非 HTTP 入口（MCP 工具方法）接入求值标注，同一表达方式仍然适用。

## 5. 装载与校验

### 5.1 装载时点：单测免容器与失败最早暴露同时满足

- **提供方注册表**：`DataPermResources` 静态块在类加载期调用加载器读取 `classpath*:dataperm/*.yaml`，空清单直接失败（防止打包缺文件导致空注册表静默上线），再按 `kind` 逐份调用既有的三个注册方法。不经过 Spring 容器，所以既有单测（直接调静态方法、用字面量）零改动仍可用，失败时点与改造前相同。可执行 jar 内的模式扫描属实现时验证项：先例是 MyBatis-Plus 默认的 `classpath*:/mapper/**/*.xml` 走同一机制且在 `java -jar` 下可用；由运行时验收的汇总日志行证实。
- **启动校验 bean**：`ResourceDeclarationStartupCheck` 在 bean 初始化期执行（实现 `InitializingBean`），早于 Web 端口开放。它再读一次文件做全套启动期核对，通过后打一行汇总。原消费方断言是 `ApplicationRunner`，晚于端口开放，本轮顺带提前。
- 两处共用同一个加载器，结论必然一致；重复解析四份小文件的开销可以忽略。

### 5.2 启动期检查项（失败即启动失败）

| 检查 | 负责 | 失败消息要点 |
|---|---|---|
| 文件可读、UTF-8、恰一个文档、顶层是映射、无未知键 | 加载器 | 文件名，语法错误带行号 |
| 必填键齐全、条件键随 `kind` 正确出现、取值格式 | 加载器 | 文件名加键名 |
| 文件名等于 `resource.yaml` | 加载器 | 两个名字 |
| 跨文件：`resource` 不重复、`order` 不重复、同一读路径只属于一个资源 | 加载器 | 冲突的两份文件 |
| 归属规则（§5.4） | 校验器 | 文件名 |
| 类存在；可配列与可过滤列通过既有两类断言 | 校验器（复用，不复制） | 文件名加原断言消息 |
| 每条读路径：类与方法存在、方法带 `@DataPermEvaluate`、标注的资源标识与文件一致 | 校验器 | `类全名#方法名` 与原因 |

### 5.3 构建期检查项（失败即构建失败）

| 检查 | 放哪 |
|---|---|
| §5.2 全套，对源码目录下的声明文件再跑一遍 | 两个服务 |
| 可过滤列在 `mapper-xml` 里有 `p.field == '字段名'` 分支 | 两个服务 |
| 每个带 `@DataPermEvaluate` 的方法都登记在某个资源的 `read-paths` 里 | 两个服务 |
| 跨服务两份文件都存在，且共有部分逐键相等 | 两个服务各查一个方向，任一端单独构建都会报错 |
| `page-routes` 都出现在前端路由注册表 `cloud-web/src/router/viewRegistry.ts` | 两个服务 |
| 服务 main 源码里不得再出现 `new FilterColumn(`（列清单只允许写在声明文件） | 仅 cloud-system，规则扫三个服务 |

用户拍板「资源没有被任何读路径引用 → 构建失败」在本方案里更严：`read-paths` 为空在结构校验就启动失败；构建期再补反向核对（有标注方法未登记）。

### 5.4 归属规则（两份文件各取所需的依据）

- `service` 等于本服务应用名：这份文件是持有方。`vo-class` 必填；`kind` 不是 `column_only` 时 `entity-class` 必填。类与字段、读路径标注都在这里核对。
- `service` 不等于本服务应用名：这份文件是对方资源的副本（只有规则库所在服务会持有）。`kind` 必须是 `remote`，且不得带 `vo-class`、`entity-class`、`mapper-xml`——带了也无法核对，等于伪校验。
- 应用名为空却有声明文件：失败，因为无法判定归属。

### 5.5 没有声明文件的服务

cloud-sso、cloud-aggregate 经 cloud-system-api 传递带着 starter。自动装配的启动校验 bean 找不到文件就返回，不输出日志，不要求任何配置。例外是 cloud-system：它的注册表类加载时找不到任何文件直接失败（见 §5.1）。

### 5.6 页面路由核对深度（取舍）

- 启动期只校验非空与格式：后端启动不应依赖前端工程的文件。
- 构建期只读核对前端路由注册表（相对路径 `../../cloud-web/src/router/viewRegistry.ts`，文件不存在时跳过该检查）。
- 好处：路由拼写错误、路由改名当次构建就暴露。代价：单向耦合，前端以后改路由键必须同步改后端声明文件，否则后端构建失败。接受这个代价，因为「登记关联」的价值就在于登记是真的；本轮前端零改动，这条约束只影响以后的路由改名。

## 6. 失败形态与错误消息

- 统一异常 `ResourceDeclarationException`（`IllegalStateException` 的子类）。消息格式：`数据权限资源声明文件 <文件名>：<键或检查名> <问题>`；YAML 语法错误带行号；反射失败保留原因。
- 提供方静态块失败表现为 `ExceptionInInitializerError`，原因即上述异常，与改造前 `IllegalStateException` 的表现一致。
- 不设功能开关，不降级为告警：声明错误是代码缺陷，不是运行时数据。
- 汇总行（INFO，仅在有声明文件的服务打印）：`数据权限资源声明校验通过：资源 3 个（本地 1 / 跨服务 1 / 仅列级 1），可配列 5 个，可过滤列 10 个，受控读路径 7 条；检查项：文件结构、归属、类与字段、读路径标注`。

## 7. 契约影响核对

- 资源列表接口 `GET /system/data-perm/resources` 出参形状（`resource`、`columns`、`columnOnly`、`filterColumns`）与顺序不变，顺序由 `order` 保证。
- 其余端点、错误码 3034 至 3037、`my-scope`、服务间求值契约全部不变。
- 本轮不新增接口；`label`、页面路由、读路径不出接口。
- 实现中若发现任何接口出参需要变化：停下回报主控，不自行出契约变更。

## 8. 测试策略

| 测试 | 位置 | 覆盖 |
|---|---|---|
| `ResourceDeclarationLoaderTest` | starter | 解析绿态，结构校验红态逐条 |
| `ResourceDeclarationVerifierTest` | starter | 归属、类与字段、读路径反射的绿态与红态 |
| `ResourceDeclarationCrossChecksTest` | starter | SQL 分支、两份文件比对、页面路由 |
| `ResourceDeclarationStartupCheckTest` | starter | 无文件空操作；有文件通过与失败；自动装配后上下文可启动 |
| 守护测试新增规则 | cloud-system、cloud-bpmn 的 `ArchitectureGuardTest` | §5.3 全部检查项 |
| 既有单测零改动 | cloud-system 四个测试类 | `DataPermResourcesTest`、`DataPermEvaluatorTest`、`DataPermConvertTest`、`SysUserManageServiceTest` 一行不改仍绿，即迁移等价的证明 |
| 全量构建 | 聚合根 | `mvn -f cloud-base/pom.xml clean install` 全绿 |
| 运行时验收 | 起服、curl、e2e | 依赖 MySQL 与 Redis，见计划任务 8 |

红态用例清单（用户拍板要求）：文件缺失、YAML 语法坏、类找不到、字段缺失、资源重复、同一读路径登记到两个资源。

## 9. 索引审查

本轮零 DDL、零新增查询。声明文件不是库表，规则表与列规则表的访问路径不变。

## 10. 取舍记档

| 问题 | 候选 | 结论与理由 |
|---|---|---|
| 注册表装载时点 | 类加载期静态块；或改为 Spring bean 初始化时装载 | 静态块。bean 化后既有单测免容器直调静态方法会拿到空注册表 |
| 文件发现方式 | classpath 模式扫描；或维护一份文件清单 | 扫描。清单是第二处要同步维护的地方 |
| YAML 解析 | Spring Boot 属性绑定；Jackson YAML；SnakeYAML 加手写取值 | SnakeYAML。它已随 Spring Boot 进 classpath；属性绑定要求顶层前缀，错误定位不如手写取值直观 |
| 顺序表达 | `order` 键；或文件名加序号前缀（`10-leave.yaml`） | `order` 键。文件名保持等于资源标识，便于查找 |
| 受控读路径表达 | URL 路径；或 `类全名#方法名` | 见 §4.5 |
| 消费方断言的触发时点 | 保留 `ApplicationRunner`；或并入启动校验 bean | 并入 bean，早于端口开放，且少一处手抄清单 |
| 跨服务比对放哪 | 只放一端；或两端各放 | 两端各放，任一端单独构建都能报错 |
| SQL 分支核对放哪 | 启动期；或构建期 | 构建期（用户拍板）。启动期只看本进程自身知识 |
| 页面路由核对 | 只校验非空；或构建期对照前端路由注册表 | 见 §5.6 |
| 热更新、Nacos、外置目录 | 支持；或不支持 | 不支持（用户拍板）。可过滤列与手写 SQL 分支绑定，配置先于代码生效会让列表与详情行为分叉 |

## 11. 红线核对清单

1. 契约零变更：资源列表接口出参形状与顺序、错误码、`my-scope`、服务间求值契约不变。
2. `DataPermResources` 八个公共方法签名不变；规则表、规则数据、三个资源标识不变。
3. 两类反射断言复用单一实现，不复制。
4. 库内一致性检查器不变，仍只告警。
5. mapper XML 谓词分支与兜底 `1 = 0` 不变。
6. 前端、网关、SQL 脚本、Nacos 配置零改动。
7. 既有单测零回归；全量构建全绿。

## 12. 已知取舍与移交备忘

1. **资源中文名未出接口**：`label` 已在文件里，配置台显示中文名需要资源列表接口增量出参，属契约变更，需求出现另轮。
2. **前端列标识无自动比对**：列表页的资源与列标识仍是前端常量（`cloud-web/src/types/api.ts:914,919` 与各页模板字面量），靠 e2e 兜底。
3. **页面路由核对是单向耦合**：前端改路由键须同步改后端声明文件（§5.6）。
4. **登记范围只含带求值标注的读方法**：MCP 工具 `system_query_users`、工作台聚合复用的审批分页等出口不在「受控读路径」内，与现状一致。
5. **旧文档中的类名成为历史**：`DataPermColumnDeclarationRunner` 在既往设计与计划文档里的表述不改。
