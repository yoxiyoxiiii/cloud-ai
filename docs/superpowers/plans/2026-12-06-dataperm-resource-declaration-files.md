# 数据权限资源声明文件化实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把数据权限资源的列清单从 Java 常量搬到各服务 `src/main/resources/dataperm/<资源标识>.yaml`，由 starter 在启动期与构建期校验「声明与代码一致」；注册表公共方法与接口契约零变化。

**Architecture:** 方案见 `docs/superpowers/specs/2026-12-06-dataperm-resource-declaration-files-design.md`（下称「方案」）。数据权限 starter 新增 `declaration` 包，放四样东西：加载器（解析与结构校验）、校验器（归属、类与字段、读路径标注）、构建期交叉核对、启动校验 bean。cloud-system 注册表的静态块改为读文件注册；cloud-bpmn 手抄清单的启动断言类退役；两个服务各加一组守护规则。

**Tech Stack:** Java 17、Spring Boot 3.5 自动装配、SnakeYAML、JUnit 5 + AssertJ。

---

## 任务总览

| 任务 | 模块 | 依赖 | 验证方式 |
|---|---|---|---|
| 1 声明模型与加载器 | cloud-common-dataperm-starter | 无 | 单测 |
| 2 校验器与汇总 | cloud-common-dataperm-starter | 任务 1 | 单测 |
| 3 构建期交叉核对 | cloud-common-dataperm-starter | 任务 1 | 单测 |
| 4 自动装配与启动校验 | cloud-common-dataperm-starter | 任务 1、2 | 单测 |
| 5 三份声明文件与注册表改造 | cloud-system | 任务 1 | 既有单测零改动仍绿 |
| 6 消费方声明文件与断言类退役 | cloud-bpmn | 任务 1 | 单测 |
| 7 守护规则 | cloud-system、cloud-bpmn | 任务 2 至 6 | 守护测试 |
| 8 整体验收 | 聚合根 | 任务 1 至 7 | 全量构建；运行时验收 |

## 通用约定

- 路径以仓库根为基准。mvn 不在 Git Bash PATH，用 CLAUDE.md「Commands」给的绝对路径。
- 四份声明文件的逐键取值以方案 §4.3、§4.4 为准，本计划不重复其内容。
- 新类统一 `ResourceDeclaration` 前缀，枚举名 `DeclarationKindEnum`。既有的 `DataPermColumns`、`FilterColumns` 是字段断言，本计划复用它们而不改它们的断言逻辑。
- 注释只写「做什么与为什么」，不写决策代号。
- starter 测试类与测试夹具放测试包根 `com.cloudai.common.dataperm`（沿既有惯例），夹具类为 public。
- 声明文件 UTF-8。字符串值若恰好是 YAML 的布尔字面量（如 `no`、`on`）必须加引号；加载器遇到字符串键取到非字符串标量一律报错。
- git 提交与推送按主控口径执行，本计划不规定提交步骤。

## 后端任务

### 任务 1：starter 声明模型与加载器

**文件清单**

- 修改：`cloud-base/cloud-common/cloud-common-dataperm-starter/pom.xml`（加依赖 `org.yaml:snakeyaml`，免版本号，版本由聚合根导入的 Spring Boot BOM 管理）
- 新建：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/main/java/com/cloudai/common/dataperm/declaration/DeclarationKindEnum.java`
- 新建：同目录 `ResourceDeclaration.java`
- 新建：同目录 `ResourceDeclarationException.java`
- 新建：同目录 `ResourceDeclarationLoader.java`
- 测试：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/test/java/com/cloudai/common/dataperm/ResourceDeclarationLoaderTest.java`
- 测试资源：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/test/resources/dataperm-sample/leave.yaml`（内容即方案 §4.3 的样例；目录名不要叫 `dataperm`）

**接口约定**

```java
package com.cloudai.common.dataperm.declaration;

public enum DeclarationKindEnum { LOCAL, REMOTE, COLUMN_ONLY }

public record ResourceDeclaration(String fileName, int order, String resource, String label, String service,
        DeclarationKindEnum kind, String voClass, String entityClass, List<String> columns,
        List<FilterColumn> filterColumns, String mapperXml, List<String> pageRoutes, List<String> readPaths) { }

public class ResourceDeclarationException extends IllegalStateException { /* (String)、(String, Throwable) 两个构造 */ }

public final class ResourceDeclarationLoader {
    public static final String LOCATION_PATTERN = "classpath*:dataperm/*.yaml";
    public static List<ResourceDeclaration> loadFromClasspath();      // 无文件返回空清单；按 order 升序
    public static ResourceDeclaration loadFile(Path file);            // 文件不存在即异常
    public static List<ResourceDeclaration> loadDirectory(Path dir);  // 目录不存在即异常
}
```

**验收标准**

- [ ] `mvn -f cloud-base/pom.xml test -pl cloud-common/cloud-common-dataperm-starter` 全绿。
- [ ] 绿态：样例文件解析后 13 个字段逐一等于预期值；两份不同 `order` 的文件经 `loadDirectory` 返回按 `order` 升序；`loadFromClasspath()` 在测试 classpath 没有 `dataperm/` 目录时返回空列表。
- [ ] 红态，每条一个用例（用 `@TempDir` 现写文件），断言异常类型是 `ResourceDeclarationException` 且消息含文件名与出错的键名：
  - 文件缺失（`loadFile` 指向不存在的路径）
  - YAML 语法坏（消息含行号）
  - 顶层不是映射；文件含两个 YAML 文档
  - 未知键；同一键重复出现
  - 缺必填键（`order`、`resource`、`label`、`service`、`kind`、`columns`、`page-routes`、`read-paths` 逐个各一条）
  - 文件名与 `resource` 不一致
  - `order` 为零、负数、非整数；两份文件 `order` 相同
  - 两份文件 `resource` 相同
  - `kind` 取值不在 `local`、`remote`、`column_only` 之内
  - `column_only` 带 `filter-columns` 或 `entity-class`
  - `local` 缺 `entity-class`；`local` 缺 `vo-class`；`column_only` 缺 `vo-class`
  - 有 `filter-columns` 却缺 `mapper-xml`
  - `columns` 为空列表、含重复项、含非字符串
  - `filter-columns` 项缺 `field`、`column`、`type`、`label` 任一；`type` 不在枚举内；项含未知键
  - `read-paths` 为空；格式不符（缺 `#`、含空格）
  - 同一读路径登记到两个资源
  - `page-routes` 为空；不以 `/` 开头
  - `mapper-xml` 不以 `.xml` 结尾，或含路径分隔符
  - 字符串键取到非字符串标量（如 `label: no`）
- [ ] 三个入口走同一个解析体，红态用例只针对 `loadFile` 写一遍。

**关键约束**

- 用 `new Yaml().loadAll(...)` 读取，文档数不等于 1 即失败。重复键靠 SnakeYAML 默认行为拒绝（实现时验证：若默认未拒绝，显式设 `LoaderOptions.setAllowDuplicateKeys(false)`）。
- 三个入口都按 UTF-8 读文本，解码异常按「文件不可读」失败。
- `columns`、`filterColumns`、`pageRoutes`、`readPaths` 永不为 null（未写的可选项是空列表）；`voClass`、`entityClass`、`mapperXml` 未写为 null。
- `kind` 的文件取值 `local`、`remote`、`column_only` 映射到 `LOCAL`、`REMOTE`、`COLUMN_ONLY`。
- 错误消息格式统一：`数据权限资源声明文件 <文件名>：<键或检查名> <问题>`。
- 跨文件校验（`resource`、`order`、读路径不重复）只在多文件入口做，`loadFile` 不做。
- 类注释写清：加载器不依赖 Spring 容器，供注册表类加载期与启动校验两处共用。
- `loadFromClasspath()` 用 Spring 的 `PathMatchingResourcePatternResolver` 解析模式串。

### 任务 2：starter 校验器与汇总

**文件清单**

- 新建：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/main/java/com/cloudai/common/dataperm/declaration/VerificationSummary.java`
- 新建：同目录 `ResourceDeclarationVerifier.java`
- 测试：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/test/java/com/cloudai/common/dataperm/ResourceDeclarationVerifierTest.java`
- 测试夹具（测试包根，public）：`DeclarationSampleVo.java`（带 `@DataPermVo`，含 String 字段 `title` 与一个非 String 字段）、`DeclarationSampleBase.java`（父类，含 `Long id`）、`DeclarationSampleEntity.java`（继承父类，含 `String title`、`LocalDate startDate`、`LocalDateTime createTime`）、`DeclarationSampleService.java`（`pageList`、`findById` 两个方法带 `@DataPermEvaluate`，`listAll` 不带）

**接口约定**

```java
package com.cloudai.common.dataperm.declaration;

public record VerificationSummary(int resourceCount, int localCount, int remoteCount, int columnOnlyCount,
        int configurableColumnCount, int filterColumnCount, int readPathCount) {
    public String logLine();   // 汇总日志行文本，格式见方案 §6
}

public final class ResourceDeclarationVerifier {
    /** 启动期全套核对：归属、类与字段、读路径标注；返回汇总；任一失败抛 ResourceDeclarationException */
    public static VerificationSummary verifyStartup(List<ResourceDeclaration> declarations, String applicationName);
    public static void verifyClassMembers(ResourceDeclaration declaration);   // 类存在 + 既有两类字段断言
    public static void verifyReadPath(String readPath, String resource);      // 类与方法存在 + 求值标注资源一致
}
```

**验收标准**

- [ ] 模块单测全绿。
- [ ] 绿态：持有方的三种 `kind` 各通过一次，汇总七项计数正确；规则库所在服务名下的提供方副本（跨服务、无类名）通过；`logLine()` 文本符合方案 §6 的汇总行格式。
- [ ] 红态，每条一个用例：
  - 归属：非持有方却带 `vo-class`、`entity-class`、`mapper-xml`（三个键各一条）；非持有方且 `kind` 不是 `remote`；持有方缺 `vo-class`；应用名为空而清单非空。
  - 类与字段：类不存在；可配列不是 VO 字段；可配列不是 String；VO 未标注 `@DataPermVo`；可过滤列不是实体字段；可过滤列类型不匹配。父类字段作为绿态单独一条。
  - 读路径：类不存在；方法不存在；方法不带求值标注；标注的资源标识与文件不一致。重载方法至少一个带标注且资源一致作为绿态单独一条。

**关键约束**

- 类与字段核对复用 `DataPermColumns.assertDeclared` 与 `FilterColumns.assertDeclared`，不复制其逻辑；捕获它们抛出的异常后包成 `ResourceDeclarationException`，消息前缀带文件名，原异常保留为 cause。
- 逐份核对时只有持有方做类与读路径核对，提供方副本只做归属核对。
- 读路径核对用 `getMethods()`（含父类公有方法）。
- 校验器是纯静态工具类，不持有状态，不依赖 Spring 容器。

### 任务 3：starter 构建期交叉核对

**文件清单**

- 新建：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/main/java/com/cloudai/common/dataperm/declaration/ResourceDeclarationCrossChecks.java`
- 测试：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/test/java/com/cloudai/common/dataperm/ResourceDeclarationCrossChecksTest.java`

**接口约定**

```java
package com.cloudai.common.dataperm.declaration;

public final class ResourceDeclarationCrossChecks {
    /** 返回声明了却没有 SQL 分支的字段名；全部覆盖返回空列表。只做文本处理，文件由调用方读 */
    public static List<String> listMissingFilterBranches(ResourceDeclaration declaration, String mapperXmlContent);
    /** 两份声明除 vo-class、entity-class、mapper-xml 外逐键相等，否则抛 ResourceDeclarationException 并列出差异键 */
    public static void assertSharedSectionEquals(ResourceDeclaration a, ResourceDeclaration b);
    /** 返回没有出现在前端路由注册表源码里的页面路由；全部命中返回空列表 */
    public static List<String> listUnregisteredPageRoutes(List<ResourceDeclaration> declarations, String routeRegistrySource);
}
```

**验收标准**

- [ ] 模块单测全绿。
- [ ] `listMissingFilterBranches`：XML 含全部分支返回空列表；缺一个返回该字段名；声明没有可过滤列返回空列表。
- [ ] `assertSharedSectionEquals`：仅三个类名键不同、其余相同则通过；任一共有键不同则抛异常且消息列出全部差异键。
- [ ] `listUnregisteredPageRoutes`：全部登记返回空列表；有未登记的返回该路由。

**关键约束**

- SQL 分支判定：对每个可过滤列的字段名，检查文本里是否出现 `p.field` 空白 `==` 空白 单引号 字段名 单引号。写法是 `p\.\s*…` 形式的正则加 `Pattern.quote(字段名)`。现网分支写法为 `<when test="p.field == 'id'">`。
- 路由注册表判定：逐行匹配「行首空白、单引号、以 `/` 开头的路由、单引号、冒号」，收集为已登记集合。
- 这三个方法只被守护测试调用，类注释写明用途，避免被误当成启动期检查。

### 任务 4：starter 自动装配与启动校验

**文件清单**

- 新建：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/main/java/com/cloudai/common/dataperm/declaration/ResourceDeclarationStartupCheck.java`
- 新建：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/main/java/com/cloudai/common/dataperm/config/DataPermDeclarationAutoConfiguration.java`
- 修改：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`（追加一行 `com.cloudai.common.dataperm.config.DataPermDeclarationAutoConfiguration`）
- 测试：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/test/java/com/cloudai/common/dataperm/ResourceDeclarationStartupCheckTest.java`

**接口约定**

```java
package com.cloudai.common.dataperm.declaration;

public final class ResourceDeclarationStartupCheck implements InitializingBean {
    public ResourceDeclarationStartupCheck(String applicationName)                                     // 生产路径：classpath 加载
    public ResourceDeclarationStartupCheck(String applicationName, Supplier<List<ResourceDeclaration>> source) // 测试注入
    @Override public void afterPropertiesSet();   // 空清单直接返回；否则 verifyStartup，通过打一行 INFO
}

@AutoConfiguration
public class DataPermDeclarationAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    ResourceDeclarationStartupCheck resourceDeclarationStartupCheck(Environment env) {
        return new ResourceDeclarationStartupCheck(env.getProperty("spring.application.name", ""));
    }
}
```

**验收标准**

- [ ] 模块单测与守护测试全绿。
- [ ] 空清单：`afterPropertiesSet()` 正常返回，不抛异常。
- [ ] 有清单：核对通过时返回；核对失败时抛 `ResourceDeclarationException`。
- [ ] 用 `ApplicationContextRunner` 加载自动配置类：bean 存在，上下文正常启动（等价于 cloud-sso、cloud-aggregate 这类没有声明文件的服务）。
- [ ] 汇总行文本：对一份样例声明断言 `logLine()` 的完整字符串等于方案 §6 的格式。

**关键约束**

- 用 `InitializingBean`，保证早于 Web 端口开放；不加功能开关，不加 Web 应用条件。
- 应用名经 `Environment` 取，不用 `@Value`。
- 没有声明文件时不输出 INFO 日志。
- 两个构造共用同一个 `afterPropertiesSet`：单参构造把 `ResourceDeclarationLoader::loadFromClasspath` 当取数来源传给双参构造。

### 任务 5：cloud-system 三份声明文件与注册表改造

**文件清单**

- 新建：`cloud-base/cloud-system/src/main/resources/dataperm/leave.yaml`
- 新建：`cloud-base/cloud-system/src/main/resources/dataperm/user.yaml`
- 新建：`cloud-base/cloud-system/src/main/resources/dataperm/bpmn_approval.yaml`（提供方副本，不含 `vo-class`、`entity-class`、`mapper-xml`）
- 修改：`cloud-base/cloud-system/src/main/java/com/cloudai/system/service/dataperm/DataPermResources.java`
- 不改：同目录 `DataPermRegistryConsistencyChecker.java`（仍只告警）、全部 mapper XML、Controller、Service
- 不改（迁移等价的证明）：`cloud-base/cloud-system/src/test/java/com/cloudai/system/service/dataperm/DataPermResourcesTest.java`、`service/dataperm/DataPermEvaluatorTest.java`、`convert/DataPermConvertTest.java`、`service/SysUserManageServiceTest.java`

**静态块与分派形态**：静态块做三件事——调用 `ResourceDeclarationLoader.loadFromClasspath()`；清单为空就抛 `IllegalStateException`（消息含模式串常量）；逐份调用下面的分派方法。

```java
private static void registerDeclaration(ResourceDeclaration d) {
    switch (d.kind()) {
        case LOCAL -> register(d.resource(), loadClass(d, d.voClass()), d.columns(),
                loadClass(d, d.entityClass()), d.filterColumns());
        case REMOTE -> registerRemote(d.resource(), d.columns(), d.filterColumns());
        case COLUMN_ONLY -> registerColumnOnly(d.resource(), loadClass(d, d.voClass()), d.columns());
    }
}
```

**验收标准**

- [ ] `mvn -f cloud-base/pom.xml test -pl cloud-system` 全绿，且上面四个测试文件内容一字未改。
- [ ] `DataPermResources.listRegisteredResources()` 的键顺序是 leave、bpmn_approval、user；三个资源的可配列、可过滤列、仅列级标记与改造前逐项相同。
- [ ] 八个公共方法签名与改造前逐字相同。
- [ ] `DataPermResources.java` 里不再出现 `new FilterColumn(`；import 只保留 `FilterColumn`、`FilterColumns` 两个（前者出现在公共方法的返回类型里，后者被一行不改的私有注册方法调用），不再 import `FilterColumnTypeEnum`、`SysLeave`、`SysLeaveVo`、`SysUserVo`。
- [ ] 红态自证：把 `leave.yaml` 的 `vo-class` 临时改成不存在的类名，重跑单测，第一个触碰 `DataPermResources` 的用例即失败且消息含 `leave.yaml`；验证后还原。

**关键约束**

- 声明文件内容照方案 §4.3、§4.4 逐字平移；`columns` 与 `filter-columns` 对照改造前 `DataPermResources.java` 第 52 至 68 行的三行注册。
- 静态块只做三件事：加载、空清单即失败、逐份注册。分派到既有的三个私有注册方法，这三个方法与 `validateRegistration` 一行不改。
- `loadClass` 用 `Class.forName(name, false, loader)`（第二个参数 false 避免触发目标类的静态初始化），失败转 `ResourceDeclarationException`，消息带文件名与键名。
- 三个资源标识常量保留，求值标注引用它们。
- 类注释重写成通俗表述：注册表在类加载期读声明文件填充；为什么静态而不是 bean；公共方法不随声明形态变化。

### 任务 6：cloud-bpmn 消费方声明文件与断言类退役

**文件清单**

- 新建：`cloud-base/cloud-bpmn/src/main/resources/dataperm/bpmn_approval.yaml`（消费方副本，含 `vo-class`、`entity-class`、`mapper-xml`）
- 删除：`cloud-base/cloud-bpmn/src/main/java/com/cloudai/bpmn/config/DataPermColumnDeclarationRunner.java`
- 修改：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/main/java/com/cloudai/common/dataperm/column/DataPermColumns.java`（仅类注释第 30 行）
- 修改：`cloud-base/cloud-common/cloud-common-dataperm-starter/src/main/java/com/cloudai/common/dataperm/domain/FilterColumns.java`（仅类注释第 11 行）
- 不改：`cloud-base/cloud-bpmn/src/main/java/com/cloudai/bpmn/service/ApprovalQueryService.java`

**验收标准**

- [ ] `mvn -f cloud-base/pom.xml test -pl cloud-bpmn` 全绿。
- [ ] cloud-bpmn 全模块 `grep -r "DataPermColumnDeclarationRunner"` 零命中；starter 两处类注释改为指向 `ResourceDeclarationStartupCheck`。
- [ ] 消费方副本比提供方副本多三个类名键，其余键逐键相同（任务 7 的比对规则会验证）。
- [ ] `ApprovalQueryService` 的求值标注一字未改。

**关键约束**

- 两处类注释在 starter 里，改动只限注释行；改完复跑 starter 单测仍绿。
- 删除启动断言类后 cloud-bpmn 不需要替代代码：启动校验由 starter 自动装配的 bean 提供。

### 任务 7：两个服务的守护规则

**文件清单**

- 修改：`cloud-base/cloud-system/src/test/java/com/cloudai/system/ArchitectureGuardTest.java`
- 修改：`cloud-base/cloud-bpmn/src/test/java/com/cloudai/bpmn/ArchitectureGuardTest.java`

**新增规则**（两侧同名的规则做同一件事）

| 规则（测试方法名） | system | bpmn | 断言 |
|---|---|---|---|
| `datapermDeclarations_passStartupVerification` | 有 | 有 | `loadDirectory` 读本模块 `src/main/resources/dataperm`，清单非空，`verifyStartup(清单, 本服务应用名)` 不抛 |
| `datapermDeclarations_registryOrderMatchesDeclarations` | 有 | 无 | `DataPermResources.listRegisteredResources()` 的键顺序等于本模块声明按 `order` 升序的资源列表 |
| `datapermDeclarations_filterColumnsHaveSqlBranch` | 有 | 有 | 每份持有方声明，读 `MAIN_MAPPER_XML.resolve(mapperXml)`，`listMissingFilterBranches` 为空 |
| `datapermDeclarations_everyEvaluatedMethodRegistered` | 有 | 有 | 本模块 main 源码里每个带 `@DataPermEvaluate(` 的方法，其 `类全名#方法名` 在本模块声明的 `read-paths` 并集里 |
| `datapermDeclarations_remoteCounterpartMatches` | 有 | 有 | 每份跨服务声明，对方目录 `../<service>/src/main/resources/dataperm/<resource>.yaml` 存在，`assertSharedSectionEquals` 通过 |
| `datapermDeclarations_pageRoutesRegisteredInWeb` | 有 | 有 | 读 `../../cloud-web/src/router/viewRegistry.ts`，`listUnregisteredPageRoutes` 为空；文件不存在时用 `Assumptions.assumeTrue` 跳过 |
| `mainJava_mustNotConstructFilterColumn` | 有 | 无 | `../cloud-sso`、`../cloud-system`、`../cloud-bpmn` 三模块 `src/main/java` 里 `new FilterColumn(` 零命中 |

**验收标准**

- [ ] `mvn -f cloud-base/pom.xml test -pl cloud-system,cloud-bpmn` 全绿。
- [ ] 红态自证，逐条改坏、看对应规则变红、还原：
  - 删掉 `SysLeaveMapper.xml` 里 `p.field == 'title'` 分支 → SQL 分支规则红。
  - 在 `ApprovalQueryService` 加一个带求值标注的方法但不登记 → 读路径规则红。
  - 改 cloud-bpmn 侧 `bpmn_approval.yaml` 的 `label` → 两个模块的比对规则都红。
  - 改 `leave.yaml` 的 `page-routes` 为 `/system/leaveX` → 页面路由规则红。
  - 在 `DataPermResources.java` 临时加一行 `new FilterColumn(` → 禁令规则红。

**关键约束**

- 模块构建时工作目录是模块目录，兄弟模块用相对路径（既有先例：system 守护测试扫 `../cloud-sso`）。
- 反向扫描的写法：逐行找 `@DataPermEvaluate(`；从该行起向后最多看 5 行，用既有的 `extractMethodName` 取第一个方法名；类全名等于该文件 `package` 行加点号加文件名去掉 `.java`。复用既有私有方法，不新写解析。
- cloud-bpmn 的声明 `kind` 是 `remote` 但 `service` 等于本服务应用名，属于持有方，要做类与读路径核对；cloud-system 的 bpmn_approval 副本不是持有方，不做。
- 守护测试类内新增的私有辅助方法不带 `test` 前缀；测试方法保持无参、`throws IOException` 的既有风格。

### 任务 8：整体验收

**文件清单**

- 无代码改动。仅当 B 组无法执行时，在 `docs/handoff/backend.md` 追加一条挂起条目。

**A 组：不依赖基础设施（必须全绿，不得挂起）**

- [ ] 全量构建：`mvn -f cloud-base/pom.xml clean install` 全绿。基础设施停机时按既有口径加 `-Dtest='!RedisUtilKeysTest'` 排除需真实 Redis 的用例，恢复后去掉该参数复跑一次。
- [ ] 打包产物含声明文件：`jar tf cloud-base/cloud-system/target/cloud-system-1.0.0-SNAPSHOT.jar | grep 'BOOT-INF/classes/dataperm/'` 列出 3 个文件；cloud-bpmn 的 jar 列出 1 个。
- [ ] 任务 5、任务 7 的红态自证全部做过并还原。
- [ ] `grep -rn "DataPermColumnDeclarationRunner" cloud-base --include=*.java` 零命中。
- [ ] `git status` 里前端目录、`docs/superpowers/contracts/`、`scripts/sql/` 无改动。

**B 组：依赖 MySQL 与 Redis 在线（起服、curl、e2e）**

- [ ] 起服：仓库根执行 `./scripts/dev-services.sh start`，Java 服务全部起来。
- [ ] 汇总日志：cloud-system 日志含 `数据权限资源声明校验通过：资源 3 个（本地 1 / 跨服务 1 / 仅列级 1），可配列 5 个，可过滤列 10 个，受控读路径 7 条`；cloud-bpmn 含 `资源 1 个（本地 0 / 跨服务 1 / 仅列级 0），可配列 1 个，可过滤列 5 个，受控读路径 3 条`；cloud-sso 与 cloud-aggregate 正常启动且日志不含该行。
- [ ] 接口等价：以种子管理员账号登录取 token，`curl -s -H "Authorization: Bearer $TOKEN" http://localhost:18080/system/data-perm/resources` 返回 `code` 200，`data` 三项顺序为 leave、bpmn_approval、user，每项 `columns`、`columnOnly`、`filterColumns` 与契约 `2026-10-10-dataperm-component-api.md` 及列相关增补一致。
- [ ] 启动失败形态：把 cloud-bpmn 的 `bpmn_approval.yaml` 的 `entity-class` 改成错误类名，`mvn -f cloud-base/pom.xml package -pl cloud-bpmn -am -DskipTests` 后重启 cloud-bpmn，启动失败且日志含 `bpmn_approval.yaml` 与 `entity-class`；还原后能正常启动。
- [ ] 回归：`cd cloud-e2e` 后依次跑 `npm run e2e:dataperm`、`npm run e2e:dataperm-component`、`npm run e2e:dataperm-predicate`、`npm run e2e:dataperm-operators`、`npm run e2e:dataperm-usercolumn`，输出里 `[FAIL]` 计数为 0（退出码不可信，只认 `[FAIL]` 计数）。

**挂起规则**

B 组任一项因基础设施不可用而无法执行时：A 组仍须全绿；在 `docs/handoff/backend.md` 追加一条，写明缺什么基础设施、待执行命令、预期结果、登记日期。

## 验证标准（整体）

1. 全量构建全绿，surefire 汇总 0 failures、0 errors。
2. 契约零变更：`docs/superpowers/contracts/` 下五份 dataperm 契约文件无 diff；前端目录无 diff。
3. 四个既有测试类零改动。
4. 四份声明文件齐备，内容与方案 §4.4 一致。

## 给 backend-agent 的任务清单（完整任务书）

### 背景

数据权限资源的列清单目前写死在两处 Java 常量里：cloud-system 的 `DataPermResources` 静态块，和 cloud-bpmn 的 `DataPermColumnDeclarationRunner`。本轮把它们搬到各服务的 resources 目录，一个资源一份 YAML，并加上「声明与代码一致」的启动期与构建期校验。接口契约、前端、规则数据全部不变。

### 输入

- 方案：`docs/superpowers/specs/2026-12-06-dataperm-resource-declaration-files-design.md`
- 计划：本文件
- 既有代码位置：`DataPermResources.java` 第 50 至 69 行（现静态块）、第 82 至 126 行（注册方法与校验，不改）；`DataPermColumnDeclarationRunner.java`（整文件删除）；两个 `ArchitectureGuardTest.java`（在类尾「扫描基础设施」之前追加规则）
- 规范：CLAUDE.md「编码规范」与 `/backend-spec` 技能

### 执行顺序

任务 1 → 2 → 3 → 4（都在 starter 内，可连做）→ 5 → 6 → 7 → 8。

### 红线

1. 只动各任务文件清单里的文件。
2. `DataPermResources` 八个公共方法签名不改。
3. 四个既有测试类不改。
4. 契约、前端、SQL 脚本、Nacos 配置、网关不动。
5. 求值标注与 mapper XML 谓词分支不动。
6. 库内一致性检查器不动。
7. 发现任何接口出参需要变化：停下回报主控，不自行出契约变更。
8. 不新增功能开关，不把校验失败降级为告警。
9. 注释与文档不写决策代号；文档不含密钥真值与本地配置取值。
10. 范围外需求：回报主控，不自行纳入。

### 验证命令

- 单模块：`mvn -f cloud-base/pom.xml test -pl <模块路径>`
- 全量：`mvn -f cloud-base/pom.xml clean install`
- 运行时：见任务 8 的 B 组

### 挂起规则

只有任务 8 的 B 组可以挂起，挂起时在 `docs/handoff/backend.md` 登记。单测、守护测试、全量构建不得挂起。

### 回报格式

改动点、验证、欠账三段；逐任务列验收结果；与计划有出入之处单列。

## 移交备忘

1. **资源中文名未出接口**：`label` 已在声明文件里，配置台显示中文名需要资源列表接口增量出参，属契约变更，需求出现另轮。
2. **前端列标识无自动比对**：列表页的资源与列标识仍是前端常量，靠 e2e 兜底。
3. **页面路由核对是单向耦合**：前端以后改路由键必须同步改后端声明文件，否则后端构建失败。
4. **CLAUDE.md 待主控同步**：starter 模块树注释与「数据权限组件」约定段需要补声明文件的约定。
5. **运行时验收挂起**：任务 8 的 B 组若挂起，`docs/handoff/backend.md` 的条目兑现后删除。
6. **后续接入新资源的步骤**（供以后参考）：写一份声明文件，Service 读方法加求值标注，mapper XML 补谓词分支；守护规则自动覆盖，无需新增守护代码。
