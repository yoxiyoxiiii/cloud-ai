package com.cloudai.system;

import com.cloudai.common.dataperm.annotation.DataPermVo;
import com.cloudai.common.dataperm.declaration.DeclarationKindEnum;
import com.cloudai.common.dataperm.declaration.ResourceDeclaration;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationCrossChecks;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationException;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationLoader;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationVerifier;
import com.cloudai.system.service.dataperm.DataPermResources;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 编码规范守护（自 cloud-system 沉淀，规则清单见 CLAUDE.md"编码规范"）。
 * 源码文本级断言：违反即构建失败并列出文件与行号。零外部依赖。
 */
class ArchitectureGuardTest {

    private static final Path MAIN_JAVA = Paths.get("src", "main", "java");
    private static final Path MAIN_MAPPER_XML = Paths.get("src", "main", "resources", "mapper");

    /** 本模块的数据权限资源声明目录（模块构建 cwd = 模块目录） */
    private static final Path DATAPERM_DECLARATIONS = Paths.get("src", "main", "resources", "dataperm");

    /** 本服务的应用名：声明文件里 service 等于它的，就是本服务持有的资源 */
    private static final String APPLICATION_NAME = "cloud-system";

    /** Controller 两行式：禁止 R.ok( 内联 service 调用/工具构建 */
    private static final Pattern INLINE_R_OK = Pattern.compile("R\\.ok\\([^;)]*(Service\\.|MenuTreeBuilder\\()");

    /** @PathVariable 必须显式命名：禁止裸类型形式 */
    private static final Pattern BARE_PATH_VARIABLE = Pattern.compile("@PathVariable\\s+(Long|String|Integer)");

    /** mapper XML 单行 <if>：开标签后同行还有内容即违规（[^<\\r\\n] 兼容 CRLF 工作副本） */
    private static final Pattern SINGLE_LINE_IF = Pattern.compile("<if\\s+test=\"[^\"]*\">[^<\\r\\n]");

    /** DDL 列定义行：缩进 + 列名 + 类型（PRIMARY/UNIQUE/KEY 等约束行不以类型关键字结尾开头，不匹配）；
     *  DATE 在 DATETIME 之后（交替顺序 + \b 回溯，sys_leave 的 start_date/end_date 日期列） */
    private static final Pattern DDL_COLUMN_LINE =
            Pattern.compile("^\\s+\\w+\\s+(BIGINT|VARCHAR|TINYINT|INT|CHAR|DATETIME|DATE)\\b");

    /** 方法签名行：行首可见性修饰符且含 "("（赋值/控制流/注解行不以可见性修饰符开头） */
    private static final Pattern METHOD_SIGNATURE = Pattern.compile("^\\s*(public|private|protected)\\s+[^=;]*\\(");

    /** 建库脚本位于聚合根 scripts/（模块构建 cwd = cloud-system） */
    private static final Path DDL_SQL = Paths.get("..", "scripts", "sql", "cloud_system.sql");

    @Test
    void controller_returns_twoLineStyle_noInlineServiceCall() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/system/controller"), "*.java",
                INLINE_R_OK);
        assertThat(violations).as("禁止内联 R.ok(service.xxx(...))/R.ok(Builder.build(...))，先落局部变量").isEmpty();
    }

    @Test
    void pathVariable_must_have_explicit_name() throws IOException {
        List<String> violations = scan(MAIN_JAVA, "*.java", BARE_PATH_VARIABLE);
        assertThat(violations).as("@PathVariable 必须显式命名（Spring 6.1 隐式命名在 -parameters 缺失时 500）").isEmpty();
    }

    @Test
    void service_layer_must_not_use_mybatisPlus_wrapper() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/system/service"), "*.java",
                Pattern.compile("com\\.baomidou\\.mybatisplus\\.core\\.conditions"));
        assertThat(violations).as("Service 层禁止 Wrapper——SQL 一律下沉 mapper XML").isEmpty();
    }

    @Test
    void mapper_interface_must_not_extend_baseMapper() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/system/mapper"), "*.java",
                Pattern.compile("extends\\s+BaseMapper"));
        assertThat(violations).as("Mapper 接口禁止 extends BaseMapper（手写 XML，语句与接口一一同绑定）").isEmpty();
    }

    @Test
    void controller_must_not_depend_on_mapper_layer() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/system/controller"), "*.java",
                Pattern.compile("import\\s+com\\.cloudai\\.system\\.mapper\\."));
        assertThat(violations).as("Controller 禁止 import mapper——分层依赖 Controller → Service → Mapper").isEmpty();
    }

    @Test
    void mapper_xml_must_not_use_dollar_placeholder() throws IOException {
        List<String> violations = scan(MAIN_MAPPER_XML, "*.xml",
                Pattern.compile(Pattern.quote("${")));
        assertThat(violations).as("mapper XML 禁止 ${}（SQL 注入面），一律 #{}").isEmpty();
    }

    @Test
    void master_table_sql_must_handle_deleted() throws IOException {
        // 主表（带逻辑删除列）的每条 select/update 语句必须出现 deleted。
        // 词边界匹配：sys_role_menu 不算 sys_role/sys_menu（关系表无逻辑删除）；
        // sys_dept 随数据权限轮（2026-10-10）纳入主表集；sys_data_perm_* 物理删表无 deleted 列不在此列（设计 D9）
        Pattern masterTable = Pattern.compile(
                "\\bsys_user\\b|\\bsys_role\\b|\\bsys_menu\\b|\\bsys_leave\\b|\\bsys_dept\\b");
        List<String> violations = new ArrayList<>();
        for (Path xml : listFiles(MAIN_MAPPER_XML, "*.xml")) {
            String content = Files.readString(xml, StandardCharsets.UTF_8);
            Matcher block = Pattern.compile("<(select|update)\\b[^>]*id=\"([^\"]+)\"(.*?)</\\1>", Pattern.DOTALL)
                    .matcher(content);
            while (block.find()) {
                String id = block.group(2);
                String body = block.group(3);
                if (masterTable.matcher(body).find() && !body.contains("deleted")) {
                    violations.add(xml.getFileName() + "#" + id + " (master table without deleted)");
                }
            }
        }
        assertThat(violations).as("master table (sys_user/sys_role/sys_menu/sys_leave/sys_dept) SQL must have explicit deleted").isEmpty();
    }

    @Test
    void relation_table_xml_must_be_physical_delete() throws IOException {
        // 纯关系表 SQL 不得出现 deleted（无逻辑删除列）；剥离 XML 注释后判定
        List<String> violations = new ArrayList<>();
        for (Path xml : listFiles(MAIN_MAPPER_XML, "SysUserRoleMapper.xml", "SysRoleMenuMapper.xml")) {
            String sql = Files.readString(xml, StandardCharsets.UTF_8)
                    .replaceAll("<!--.*?-->", "");
            if (sql.contains("deleted")) {
                violations.add(xml.getFileName() + " (relation table has no deleted column)");
            }
        }
        assertThat(violations).isEmpty();
    }

    // ---- 2026-10-05 通用约束（CLAUDE.md"通用约束"6 条之机械可判部分） ----

    @Test
    void mapper_xml_if_tag_body_must_be_multiline() throws IOException {
        List<String> violations = scan(MAIN_MAPPER_XML, "*.xml", SINGLE_LINE_IF);
        assertThat(violations).as("mapper XML 禁单行 <if test=\"...\">content</if>：标签体必须换行（git diff/评审可见性）")
                .isEmpty();
    }

    @Test
    void controller_must_not_use_map_type() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/system/controller"), "*.java",
                Pattern.compile("Map\\s*<"));
        assertThat(violations).as("Controller 入参/返回禁止 Map——一律 DTO（字段可校验、可演进、可文档化）").isEmpty();
    }

    @Test
    void method_body_max_100_lines() throws IOException {
        // 简单可靠版：签名行（行首可见性修饰符 + "("）起做大括号深度配对，跨行到闭合算方法体行数。
        // 局限：大括号按字符计，不剔除字符串字面量/注释中的大括号（本模块现状无此写法）；接口/抽象方法（";" 先于 "{"）跳过。
        List<String> violations = new ArrayList<>();
        for (Path file : listFiles(MAIN_JAVA, "*.java")) {
            String[] lines = Files.readString(file, StandardCharsets.UTF_8).split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (!METHOD_SIGNATURE.matcher(lines[i]).find()) {
                    continue;
                }
                Integer end = blockEndLine(lines, i);
                if (end != null && end - i + 1 > 100) {
                    violations.add(file + ":" + (i + 1) + " " + lines[i].trim() + " (" + (end - i + 1) + " 行)");
                }
            }
        }
        assertThat(violations).as("方法体 >100 行（硬上限；目标 50 行）——单一职责，超限必须拆分").isEmpty();
    }

    @Test
    void sql_ddl_every_column_commented() throws IOException {
        List<String> violations = new ArrayList<>();
        if (Files.exists(DDL_SQL)) {
            boolean inCreateTable = false;
            String table = "";
            int lineNo = 0;
            for (String line : Files.readAllLines(DDL_SQL, StandardCharsets.UTF_8)) {
                lineNo++;
                if (line.startsWith("CREATE TABLE")) {
                    inCreateTable = true;
                    table = line.replaceFirst("CREATE TABLE\\s+(\\w+).*", "$1");
                } else if (inCreateTable && line.startsWith(")")) {
                    inCreateTable = false;
                } else if (inCreateTable && DDL_COLUMN_LINE.matcher(line).find() && !line.contains("COMMENT")) {
                    violations.add("cloud_system.sql:" + lineNo + " " + table + " → " + line.trim());
                }
            }
        }
        assertThat(violations).as("DDL 每列必须有 COMMENT（含关联表与审计列）——自查 information_schema 与建表脚本一致")
                .isEmpty();
    }

    @Test
    void no_multiple_field_value_injection() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : listFiles(MAIN_JAVA, "*.java")) {
            long count = Files.readString(file, StandardCharsets.UTF_8).lines()
                    .filter(line -> line.contains("@Value(")).count();
            if (count >= 2) {
                violations.add(file + " → " + count + " 处 @Value");
            }
        }
        assertThat(violations).as("同文件 >=2 个 @Value：同前缀多值须封装 @ConfigurationProperties 对象（如 JwtProperties）")
                .isEmpty();
    }

    // ---- 规范 v3：方法命名动词集 / Controller VO 隔离 / 禁三方拷贝 ----

    /**
     * 方法声明行：public 可选（接口方法隐式 public），捕获组=方法名；类型部分必须以字字符开头
     * （防止缩进被当作"类型"，把 validateParent(...) 这类调用行误判成声明）；private/protected 行前置过滤。
     */
    private static final Pattern DECLARED_METHOD =
            Pattern.compile("^\\s*(?:public\\s+)?(?:\\w[\\w<>,\\s\\[\\]]*?)\\s+(\\w+)\\s*\\(");

    /**
     * 方法命名白名单前缀：CRUD 动词集 find/save/update/pageList/list/delete/count；
     * 另放行 reset/assign（重置密码/分配角色菜单——领域动作动词，非通用读写，保留原名）、
     * cancel（请假/审批撤销，2026-10-08 审批平台化）与 getter/setter（get/set/is）。
     * 数据权限轮（2026-10-10）追加：领域动词 evaluate/explain（求值/模拟解释）、logDeny（deny 留痕）、
     * myScope（自查摘要）——求值器与配置服务核心入口；值对象惯用语 all/of（DataScope 工厂）、
     * allows（范围判定）、mask（脱敏应用）、assert（注册表断言 assertResource/assertColumn）——
     * service/dataperm 下值对象非 CRUD 语境，语义化命名优先。
     * 2026-10-10 注册表抽象轮增量：DataPermColumnApplier.apply（反射列应用 D16）/
     * DataPermRegistryConsistencyChecker.collectViolations（一致性检查收集 D17）。
     * 2026-11-09 密钥轮换轮追加：rotate/revoke/publish/sweep/alert——密钥生命周期域动词
     * （轮换/作废/活跃集发布/清扫/告警），InnerSecretService 单一代码路径核心入口。
     * 2026-11-10 任务中心轮追加：submit——演示任务提交入口（TaskDemoService，经 Feign 转任务中心）；
     * send——通知按码发送门面（NotifySendService.sendByCode，inner 面复用发送全链）。
     */
    private static final Pattern NAMING_PREFIX_OK =
            Pattern.compile("^(find|save|update|pageList|list|delete|count|reset|assign|cancel|get|set|is"
                    + "|evaluate|explain|logDeny|myScope|all|of|allows|mask|assert"
                    + "|apply|collect|rotate|revoke|publish|sweep|alert|submit|send)\\w*");

    /** 语句起始关键字（throw new Xxx( / return foo( 会被误判为声明，前置排除） */
    private static final List<String> STATEMENT_KEYWORDS = List.of(
            "throw", "return", "new", "if", "else", "for", "while", "switch", "catch", "do", "try");

    /** Controller 实体泛型返回：R<SysUser> / R<PageResult<SysRole>> / R<List<SysLeave>>（Vo 后缀不匹配） */
    private static final Pattern R_OF_ENTITY =
            Pattern.compile("R<\\s*((?:PageResult|List)\\s*<\\s*)?Sys(?:User|Role|Menu|Leave)\\s*>");

    /** 三方 Bean 拷贝工具 import（实体→VO 转换一律 convert 包原生 setter） */
    private static final Pattern THIRD_PARTY_BEAN_COPY =
            Pattern.compile("import\\s+[^;]*(?i:beanutils|mapstruct|modelmapper|dozer)");

    @Test
    void method_naming_prefix_whitelist() throws IOException {
        // service+mapper 目录 public 方法名须命中动词集前缀；private 不扫；@Override（toString 等）豁免
        List<String> violations = new ArrayList<>();
        for (Path dir : List.of(MAIN_JAVA.resolve("com/cloudai/system/service"),
                MAIN_JAVA.resolve("com/cloudai/system/mapper"))) {
            for (Path file : listFiles(dir, "*.java")) {
                // CRLF 工作副本：剥行尾 \r，否则 private 豁免的整行 matches() 因 .* 不吃 \r 而失效
                String[] lines = Files.readString(file, StandardCharsets.UTF_8).split("\\r?\\n");
                for (int i = 0; i < lines.length; i++) {
                    String name = extractMethodName(lines, i);
                    if (name == null || NAMING_PREFIX_OK.matcher(name).matches() || isOverride(lines, i)) {
                        continue;
                    }
                    violations.add(file + ":" + (i + 1) + " " + name + "（前缀不在动词集白名单）");
                }
            }
        }
        assertThat(violations).as("Service/Mapper 方法命名须为 find/save/update/pageList/list/delete/count 前缀")
                .isEmpty();
    }

    @Test
    void controller_returns_vo_only() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/system/controller"), "*.java",
                R_OF_ENTITY);
        assertThat(violations).as("Controller 禁 DB 实体直出（R<SysUser> 等），一律 XxxVo；"
                        + "跨服务契约 LoginUserDTO 与树节点 MenuTreeNode 不受此限")
                .isEmpty();
    }

    @Test
    void no_third_party_bean_copy() throws IOException {
        List<String> violations = scan(MAIN_JAVA, "*.java", THIRD_PARTY_BEAN_COPY);
        assertThat(violations).as("禁 BeanUtils/mapstruct/ModelMapper/dozer 拷贝——convert 包原生 setter 逐字段").isEmpty();
    }

    // ---- 规范 v4（2026-10-06）：实体内嵌枚举 Enum 后缀 ----

    /** 实体内嵌枚举声明：enum 关键字 + 枚举名 */
    private static final Pattern NESTED_ENUM_DECL = Pattern.compile("\\benum\\s+(\\w+)");

    @Test
    void entity_nested_enum_must_have_enum_suffix() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : listFiles(MAIN_JAVA.resolve("com/cloudai/system/entity"), "*.java")) {
            Matcher m = NESTED_ENUM_DECL.matcher(Files.readString(file, StandardCharsets.UTF_8));
            while (m.find()) {
                String name = m.group(1);
                if (!name.endsWith("Enum")) {
                    violations.add(file.getFileName() + " → enum " + name);
                }
            }
        }
        assertThat(violations).as("实体内嵌枚举必须以 Enum 为后缀（如 StatusEnum/DeletedEnum）").isEmpty();
    }

    // ---- 规则 v5（2026-10-09）：服务间 Feign 声明归位与降级强制 ----

    /** Feign 声明归位：服务模块内不得出现 @FeignClient（合法地 = cloud-*-api 模块；common 程序式特例豁免） */
    @Test
    void feignClients_mustNotBeDeclaredInServiceModules() throws IOException {
        List<String> violations = new ArrayList<>();
        for (String svc : List.of("../cloud-sso", "../cloud-system", "../cloud-bpmn")) {
            Path root = Paths.get(svc, "src", "main", "java");
            for (Path file : listFiles(root, "*.java")) {
                if (Files.readString(file, StandardCharsets.UTF_8).contains("@FeignClient")) {
                    violations.add(svc + "/" + root.relativize(file));
                }
            }
        }
        assertThat(violations)
                .as("服务模块不得声明 @FeignClient——统一放提供方 cloud-<svc>-api 模块（CLAUDE.md 服务间 Feign 规范）")
                .isEmpty();
    }

    /** api 模块内 @FeignClient 必须声明 fallbackFactory（等价降级语义的前提） */
    @Test
    void feignClients_inApiModules_mustDeclareFallbackFactory() throws IOException {
        Pattern annotation = Pattern.compile("@FeignClient\\([^)]*\\)", Pattern.DOTALL);
        List<String> violations = new ArrayList<>();
        for (String api : List.of("../cloud-api/cloud-bpmn-api", "../cloud-api/cloud-system-api")) {
            Path root = Paths.get(api, "src", "main", "java");
            for (Path file : listFiles(root, "*.java")) {
                Matcher m = annotation.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (m.find()) {
                    if (!m.group().contains("fallbackFactory")) {
                        violations.add(api + "/" + root.relativize(file));
                    }
                }
            }
        }
        assertThat(violations).as("api 模块 @FeignClient 必须声明 fallbackFactory").isEmpty();
    }

    // ---- 规则 v6（2026-10-09 RocketMQ 事务消息化）：MQ 消费幂等双层强制 ----

    /**
     * 服务模块 @RocketMQMessageListener 消费者必须走幂等双层之一（注解与类声明同文件，内容判定可靠）：
     * L1 继承 DedupRocketMQListener（通用去重表）或 L2 标注 @UkIdempotentListener（业务 uk 豁免）。
     */
    @Test
    void rocketmqConsumers_mustUseIdempotentListener() throws IOException {
        List<String> violations = new ArrayList<>();
        for (String svc : List.of("../cloud-sso", "../cloud-system", "../cloud-bpmn")) {
            Path root = Paths.get(svc, "src", "main", "java");
            for (Path file : listFiles(root, "*.java")) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                if (source.contains("@RocketMQMessageListener")
                        && !source.contains("extends DedupRocketMQListener")
                        && !source.contains("@UkIdempotentListener")) {
                    violations.add(svc + "/" + root.relativize(file));
                }
            }
        }
        assertThat(violations)
                .as("MQ 消费者必须走幂等双层：继承 DedupRocketMQListener（L1 去重表）或标注 @UkIdempotentListener（L2 业务 uk）")
                .isEmpty();
    }

    // ---- 规则 v7（2026-10-09 投影轮）：审批事件唯一监听对象 + 投影表写权归框架 ----

    /**
     * 业务服务模块禁止自建审批事件消费者（契约 2026-10-09-approval-projection-api §2.2 / 设计 D9）：
     * 审批事件（topic APPROVAL_EVENT_NOTIFY）唯一监听对象 = cloud-bpmn-api 投影组件
     * ApprovalProjectionListener（自动装配，消费方显式开）——业务模块零业务 Consumer。
     * 扫描面仅本模块（cloud-system）main 源码：TOPIC_APPROVAL_EVENT_NOTIFY 常量引用或
     * "APPROVAL_EVENT_NOTIFY" 字面量（ApprovalMqTopics import 本身与 TOPIC_TX_APPROVAL_CREATE
     * 生产 topic 不在扫描面——LeaveWorkflowService 事务半消息生产合法引用）。
     */
    @Test
    void service_module_must_not_consume_approval_event() throws IOException {
        List<String> violations = scan(MAIN_JAVA, "*.java",
                Pattern.compile("TOPIC_APPROVAL_EVENT_NOTIFY|\"APPROVAL_EVENT_NOTIFY\""));
        assertThat(violations)
                .as("业务模块禁止自建 APPROVAL_EVENT_NOTIFY 消费者——唯一监听对象=cloud-bpmn-api 投影组件"
                        + "（引 jar + cloud.bpmn.projection.enabled=true 即得，业务零代码）")
                .isEmpty();
    }

    /**
     * 投影表对业务 SQL 只读（设计 D6/D9）：业务 mapper XML 的 insert/update/delete 语句块
     * 不得触碰 approval_projection——写权归框架组件（ApprovalProjectionDao），
     * 业务读走 LEFT JOIN（select 不受限）。块解析沿 master_table_sql_must_handle_deleted 先例。
     */
    @Test
    void projection_table_readonly_for_business_sql() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path xml : listFiles(MAIN_MAPPER_XML, "*.xml")) {
            String content = Files.readString(xml, StandardCharsets.UTF_8);
            Matcher block = Pattern.compile("<(insert|update|delete)\\b[^>]*id=\"([^\"]+)\"(.*?)</\\1>",
                            Pattern.DOTALL)
                    .matcher(content);
            while (block.find()) {
                if (block.group(3).contains("approval_projection")) {
                    violations.add(xml.getFileName() + "#" + block.group(2) + " (write to projection table)");
                }
            }
        }
        assertThat(violations)
                .as("业务 SQL 禁止写 approval_projection（写权归 cloud-bpmn-api 框架组件，业务侧只读 JOIN）")
                .isEmpty();
    }

    // ---- 规则 v8（2026-10-10 对账迁移轮）：xxl-job 装配与任务类落位 ----

    /** 服务模块禁自建 executor：XxlJobSpringExecutor 只能来自 cloud-common-xxljob-starter 装配（xxl-job 整合设计 D1） */
    private static final Pattern NEW_XXL_EXECUTOR = Pattern.compile("new\\s+XxlJobSpringExecutor");

    @Test
    void service_module_must_not_new_xxl_executor() throws IOException {
        List<String> violations = scan(MAIN_JAVA, "*.java", NEW_XXL_EXECUTOR);
        assertThat(violations).as("服务模块禁止 new XxlJobSpringExecutor——executor 装配归 cloud-common-xxljob-starter").isEmpty();
    }

    @Test
    void xxljob_handler_class_must_live_in_job_package() throws IOException {
        // 服务模块本地 @XxlJob 任务类落位约定 job/ 包；api jar 框架组件（projection 对账薄壳）不在服务模块源码，天然豁免
        List<String> violations = new ArrayList<>();
        for (Path java : listFiles(MAIN_JAVA, "*.java")) {
            String content = Files.readString(java, StandardCharsets.UTF_8);
            if (content.contains("@XxlJob(") && !java.toString().replace('\\', '/').contains("/job/")) {
                violations.add(java.getFileName() + " (@XxlJob outside job/ package)");
            }
        }
        assertThat(violations).as("@XxlJob 任务类必须落 job/ 包（本地任务模板约定；api jar 框架组件豁免）").isEmpty();
    }

    // ---- 规则 v9（异步任务组件化）：@Task handler 落位与类型码非空 ----

    /** @Task 注解使用处（带括号；注解声明本身是 @interface 无括号）：必须落 handler/ 包且值非空——
     *  组件注册表启动期按注解值建类型码索引，落错包或空值在运行期才炸，构建期拦截 */
    @Test
    void taskHandler_classes_must_live_in_handler_package_with_type() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path java : listFiles(MAIN_JAVA, "*.java")) {
            String content = Files.readString(java, StandardCharsets.UTF_8);
            if (!content.contains("@Task(")) {
                continue;
            }
            if (!java.toString().replace('\\', '/').contains("/handler/")) {
                violations.add(java.getFileName() + " (@Task outside handler/ package)");
            }
            // 空值注解（@Task() 或 @Task）= 类型码缺失，注册表运行期才炸——构建期拦截
            if (Pattern.compile("@Task\\(\\s*\\)").matcher(content).find()) {
                violations.add(java.getFileName() + " (@Task value empty)");
            }
        }
        assertThat(violations).as("@Task 任务类必须落 handler/ 包且类型码非空").isEmpty();
    }

    /** 提取第 idx 行的方法声明名；注释/注解/private/protected/语句关键字行返回 null */
    private String extractMethodName(String[] lines, int idx) {
        String line = lines[idx];
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("*") || trimmed.startsWith("//")
                || trimmed.startsWith("/*") || trimmed.startsWith("@")) {
            return null;
        }
        if (line.matches("\\s*(private|protected)\\s.*")) {
            return null;
        }
        String first = trimmed.split("[^A-Za-z]+", 2)[0];
        if (STATEMENT_KEYWORDS.contains(first)) {
            return null;
        }
        Matcher m = DECLARED_METHOD.matcher(line);
        return m.find() ? m.group(1) : null;
    }

    /** 签名行上方紧邻注解是否为 @Override（toString/equals 等 Object 方法豁免） */
    private boolean isOverride(String[] lines, int idx) {
        for (int j = idx - 1; j >= 0 && j >= idx - 3; j--) {
            String t = lines[j].trim();
            if (t.isEmpty()) {
                continue;
            }
            return t.equals("@Override");
        }
        return false;
    }

    /** 从签名行起做大括号深度配对，返回闭合 "}" 所在行号；先遇 ";"（无方法体）或到文件尾返回 null */
    private Integer blockEndLine(String[] lines, int signatureIdx) {
        int depth = 0;
        boolean opened = false;
        for (int i = signatureIdx; i < lines.length; i++) {
            for (int c = 0; c < lines[i].length(); c++) {
                char ch = lines[i].charAt(c);
                if (ch == '{') {
                    depth++;
                    opened = true;
                } else if (ch == '}') {
                    depth--;
                    if (opened && depth == 0) {
                        return i;
                    }
                } else if (ch == ';' && !opened) {
                    return null;
                }
            }
        }
        return null;
    }

    // ---- 数据权限资源声明文件（src/main/resources/dataperm）：声明与代码一致 ----

    /** 声明文件必须通过启动期的同一套核对（与启动校验 bean 调用同一个方法）。启动校验只在容器启动时运行，
     *  而单测不起容器，所以由本规则在构建期先跑一遍：声明与代码不一致在这里就是构建失败，不必等起服务。 */
    @Test
    void datapermDeclarations_passStartupVerification() throws IOException {
        List<ResourceDeclaration> declarations = ResourceDeclarationLoader.loadDirectory(DATAPERM_DECLARATIONS);

        assertThat(declarations).as("本模块必须有数据权限资源声明文件").isNotEmpty();
        assertThatCode(() -> ResourceDeclarationVerifier.verifyStartup(declarations, APPLICATION_NAME))
                .as("声明文件必须通过启动期核对：文件结构、归属、类与字段、读路径标注")
                .doesNotThrowAnyException();
    }

    /** 持有方声明的每个可过滤列，在它声明的 mapper XML 里必须有对应的谓词分支（p.field == '字段名'）：
     *  声明了列而 SQL 没有分支，按这个列配的行级条件会被静默忽略。 */
    @Test
    void datapermDeclarations_filterColumnsHaveSqlBranch() throws IOException {
        List<String> violations = new ArrayList<>();
        for (ResourceDeclaration d : ResourceDeclarationLoader.loadDirectory(DATAPERM_DECLARATIONS)) {
            if (!isHeldHere(d) || d.mapperXml() == null) {
                continue;
            }
            Path mapperXml = MAIN_MAPPER_XML.resolve(d.mapperXml());
            if (!Files.isRegularFile(mapperXml)) {
                violations.add(d.fileName() + "：mapper-xml 指向的文件不存在 " + mapperXml);
                continue;
            }
            String content = Files.readString(mapperXml, StandardCharsets.UTF_8);
            for (String field : ResourceDeclarationCrossChecks.listMissingFilterBranches(d, content)) {
                violations.add(d.fileName() + "：可过滤列 " + field + " 在 " + d.mapperXml() + " 里没有谓词分支");
            }
        }
        assertThat(violations).as("声明文件里的可过滤列必须在 mapper XML 里有 p.field == '字段名' 分支").isEmpty();
    }

    /** 这份声明是不是本服务持有的资源（service 等于本服务应用名）：只有持有方才有类与 mapper XML 可核对 */
    private boolean isHeldHere(ResourceDeclaration d) {
        return APPLICATION_NAME.equals(d.service());
    }

    /** 求值标注与其所在方法声明之间允许隔的最多行数（标注可折行、方法上可带其他注解） */
    private static final int EVALUATE_ANNOTATION_LOOKAHEAD = 5;

    /** 文件首部 package 行（类全名 = 包名 + 文件名去掉 .java） */
    private static final Pattern PACKAGE_LINE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;");

    /** 本模块 main 源码里每个带 @DataPermEvaluate 的方法，都必须登记在某份声明文件的 read-paths 里：
     *  没登记的受控读路径不受「声明与代码一致」核对约束，列清单改了也没人发现。 */
    @Test
    void datapermDeclarations_everyEvaluatedMethodRegistered() throws IOException {
        List<String> registered = new ArrayList<>();
        for (ResourceDeclaration d : ResourceDeclarationLoader.loadDirectory(DATAPERM_DECLARATIONS)) {
            registered.addAll(d.readPaths());
        }
        List<String> violations = new ArrayList<>();
        for (Path file : listFiles(MAIN_JAVA, "*.java")) {
            String[] lines = Files.readString(file, StandardCharsets.UTF_8).split("\\r?\\n");
            for (String method : evaluatedMethods(lines)) {
                String readPath = classNameOf(lines, file) + "#" + method;
                if (!registered.contains(readPath)) {
                    violations.add(file + "：" + readPath + " 带求值标注但没有登记在声明文件的 read-paths");
                }
            }
        }
        assertThat(violations).as("带 @DataPermEvaluate 的读方法必须写进声明文件的 read-paths").isEmpty();
    }

    /** 逐行找求值标注，返回标注所在方法的方法名；向后几行内找不到方法声明的用 "?" 占位，让它被报成未登记 */
    private List<String> evaluatedMethods(String[] lines) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].contains("@DataPermEvaluate(")) {
                continue;
            }
            String name = null;
            for (int j = i; j < lines.length && j <= i + EVALUATE_ANNOTATION_LOOKAHEAD; j++) {
                name = extractMethodName(lines, j);
                if (name != null) {
                    break;
                }
            }
            names.add(name == null ? "?" : name);
        }
        return names;
    }

    /** 源文件的类全名：package 行 + 文件名去掉 .java（与声明文件 read-paths 的写法一致） */
    private String classNameOf(String[] lines, Path file) {
        String simpleName = file.getFileName().toString().replace(".java", "");
        for (String line : lines) {
            Matcher m = PACKAGE_LINE.matcher(line);
            if (m.find()) {
                return m.group(1) + "." + simpleName;
            }
        }
        return simpleName;
    }

    /** 规则库所在的服务：跨服务资源的规则存在那里，所以每个跨服务资源在那里必有一份声明文件 */
    private static final String RULE_LIBRARY_SERVICE = "cloud-system";

    /** 跨服务资源在两个服务里各有一份声明文件：对方目录里必须有同名文件，且两份的共有部分逐键相同。
     *  规则库所在服务的副本不写类名，读路径所在服务的副本写类名，除此之外不允许有任何差异。 */
    @Test
    void datapermDeclarations_remoteCounterpartMatches() throws IOException {
        List<String> problems = new ArrayList<>();
        for (ResourceDeclaration d : ResourceDeclarationLoader.loadDirectory(DATAPERM_DECLARATIONS)) {
            if (d.kind() != DeclarationKindEnum.REMOTE) {
                continue;
            }
            Path counterpart = counterpartDeclaration(d);
            if (!Files.isRegularFile(counterpart)) {
                problems.add(d.fileName() + "：对方服务里没有同名声明文件 " + counterpart);
                continue;
            }
            try {
                ResourceDeclarationCrossChecks.assertSharedSectionEquals(d,
                        ResourceDeclarationLoader.loadFile(counterpart));
            } catch (ResourceDeclarationException e) {
                problems.add(e.getMessage());
            }
        }
        assertThat(problems).as("跨服务资源的两份声明文件必须都存在，且除三个类名键外逐键相同").isEmpty();
    }

    /** 同一资源在对方服务里的声明文件：本服务是持有方时另一份在规则库所在服务；否则另一份在持有方服务 */
    private Path counterpartDeclaration(ResourceDeclaration d) {
        String owner = APPLICATION_NAME.equals(d.service()) ? RULE_LIBRARY_SERVICE : d.service();
        return Paths.get("..", owner).resolve(DATAPERM_DECLARATIONS).resolve(d.fileName());
    }

    /** 声明里的每个页面路由必须在前端路由注册表里登记：路由写错，按页面做的数据权限配置就落不到任何页面上。
     *  前端工程不是本模块的构建依赖，注册表文件不存在时跳过（只检出后端时）。 */
    @Test
    void datapermDeclarations_pageRoutesRegisteredInWeb() throws IOException {
        Path registry = Paths.get("..", "..", "cloud-web", "src", "router", "viewRegistry.ts");
        Assumptions.assumeTrue(Files.isRegularFile(registry), "前端路由注册表不存在，跳过");

        List<String> missing = ResourceDeclarationCrossChecks.listUnregisteredPageRoutes(
                ResourceDeclarationLoader.loadDirectory(DATAPERM_DECLARATIONS),
                Files.readString(registry, StandardCharsets.UTF_8));

        assertThat(missing).as("声明文件的 page-routes 必须在前端路由注册表 viewRegistry.ts 里登记").isEmpty();
    }

    /** 注册表的注册顺序必须等于声明文件按 order 升序的资源列表：资源列表接口按注册顺序出参，
     *  配置台「新建规则」取列表首项当默认资源，顺序一变默认资源就变。 */
    @Test
    void datapermDeclarations_registryOrderMatchesDeclarations() throws IOException {
        List<String> declared = new ArrayList<>();
        for (ResourceDeclaration d : ResourceDeclarationLoader.loadDirectory(DATAPERM_DECLARATIONS)) {
            declared.add(d.resource());
        }

        assertThat(DataPermResources.listRegisteredResources())
                .as("注册表的注册顺序必须与声明文件 order 升序一致")
                .containsExactlyElementsOf(declared);
    }

    /** 业务服务的 main 源码禁止直接 new FilterColumn(...)：可过滤列清单只允许写在声明文件里，
     *  Java 里再写一份就有了第二个真源，两边漂移没人发现。 */
    @Test
    void mainJava_mustNotConstructFilterColumn() throws IOException {
        List<String> violations = new ArrayList<>();
        for (String module : List.of("cloud-sso", "cloud-system", "cloud-bpmn")) {
            violations.addAll(scan(Paths.get("..", module, "src", "main", "java"), "*.java",
                    Pattern.compile("new\\s+FilterColumn\\s*\\(")));
        }
        assertThat(violations).as("可过滤列只在声明文件里声明：业务服务 main 源码禁止 new FilterColumn(").isEmpty();
    }

    // ---- 扫描基础设施 ----

    private List<String> scan(Path root, String glob, Pattern forbidden) throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : listFiles(root, glob)) {
            String[] lines = Files.readString(file, StandardCharsets.UTF_8).split("\n");
            for (int i = 0; i < lines.length; i++) {
                if (forbidden.matcher(lines[i]).find()) {
                    violations.add(file + ":" + (i + 1) + " → " + lines[i].trim());
                }
            }
        }
        return violations;
    }

    private List<Path> listFiles(Path root, String... globs) throws IOException {
        List<Path> files = new ArrayList<>();
        if (!Files.exists(root)) {
            return files;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> all = walk.filter(Files::isRegularFile).toList();
            for (Path p : all) {
                for (String glob : globs) {
                    if (glob.startsWith("*")) {
                        if (p.getFileName().toString().endsWith(glob.substring(1))) {
                            files.add(p);
                            break;
                        }
                    } else if (p.getFileName().toString().equals(glob)) {
                        files.add(p);
                        break;
                    }
                }
            }
        }
        return files;
    }

    /** mcp 包内每个 @Tool 方法必须携带权限档位注解（漏标注=权限机制旁路，构建期拦截）。
     * 计数为文本级：该目录源码（含 javadoc/注释）禁止出现档位注解名的裸字面串，否则计数虚高误红。 */
    @Test
    void mcpToolMethods_mustDeclareMcpRequirePerm() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN_JAVA.resolve("com/cloudai/system/mcp"))) {
            files.filter(p -> p.toString().endsWith(".java")).forEach(file -> {
                try {
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    int toolCount = text.split("@Tool\\(", -1).length - 1;
                    int permCount = text.split("@McpRequirePerm", -1).length - 1;
                    assertThat(permCount).as("%s：@Tool 方法必须逐个携带 @McpRequirePerm（空值=登录即可，也须显式标注）",
                            file).isEqualTo(toolCount);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }

    /** mcp 包内出参含数据权限白名单 VO 的 @Tool 方法必须在方法体调用列应用（约定名
     * applyColumnActions——工具体直调 applier 的既有形态）。MCP 端点走 RouterFunction，
     * REST 面的列 advice（ResponseBodyAdvice）不经过——漏应用即明文泄露，构建期拦截。
     * 白名单 = 类级标注 @DataPermVo 的类（文本级发现）；返回类型解析泛型一层
     * （PageResult&lt;X&gt;/List&lt;X&gt;/单对象 X 三形态，嵌套泛型不命中）。 */
    @Test
    void mcpToolMethods_returningDataPermVo_mustApplyColumnActions() throws IOException {
        java.util.Set<String> whitelist = dataPermVoClassNames();
        try (Stream<Path> files = Files.walk(MAIN_JAVA.resolve("com/cloudai/system/mcp"))) {
            files.filter(p -> p.toString().endsWith(".java")).forEach(file -> {
                try {
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    List<String> violations = toolMethodsWithoutColumnApply(text, whitelist);
                    assertThat(violations).as("%s：出参含 @DataPermVo 白名单树的 @Tool 方法"
                            + "必须在方法体调用 applyColumnActions（MCP 面无 advice 兜底）", file).isEmpty();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }

    /** 本服务是 /inner 面提供方（/inner/user、/inner/dict、/inner/data-perm）：必须依赖
     * cloud-common-inner-starter 才有准入过滤器——提供方漏依赖 = /inner 静默裸奔（无运行时报错），
     * 必须构建期红（契约 2026-11-09-inner-access-secret-api §2；消费方漏依赖表现为调用立即 401，
     * 登录/e2e 必红无需守护，设计 §10 已记档取舍）。 */
    @Test
    void pom_must_depend_on_inner_starter() throws IOException {
        String pom = Files.readString(Paths.get("pom.xml"), StandardCharsets.UTF_8);
        assertThat(Pattern.compile(
                        "<dependency>\\s*<groupId>com\\.cloudai</groupId>\\s*"
                                + "<artifactId>cloud-common-inner-starter</artifactId>\\s*</dependency>",
                        Pattern.DOTALL).matcher(pom).find())
                .as("cloud-system pom 必须依赖 cloud-common-inner-starter（/inner 面准入：提供方漏依赖 = /inner 静默裸奔）")
                .isTrue();
    }

    /** @DataPermVo 类级标注类的短名集合（import 行不含 @ 前缀，无干扰） */
    private java.util.Set<String> dataPermVoClassNames() throws IOException {
        java.util.Set<String> names = new java.util.HashSet<>();
        try (Stream<Path> files = Files.walk(MAIN_JAVA)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains("@DataPermVo")) {
                    Matcher m = Pattern.compile("public\\s+(?:final\\s+)?class\\s+(\\w+)").matcher(text);
                    if (m.find()) {
                        names.add(m.group(1));
                    }
                }
            }
        }
        return names;
    }

    /** 返回类型（泛型一层）命中白名单而方法体未调用列应用的 @Tool 方法描述清单 */
    private List<String> toolMethodsWithoutColumnApply(String text, java.util.Set<String> whitelist) {
        List<String> violations = new ArrayList<>();
        int idx = 0;
        while ((idx = text.indexOf("@Tool(", idx)) >= 0) {
            int braceStart = text.indexOf('{', idx);
            int pubIdx = text.indexOf("public ", idx);
            if (braceStart < 0 || pubIdx < 0 || pubIdx > braceStart) {
                break;
            }
            int end = matchingBraceEnd(text, braceStart);
            int parenIdx = text.indexOf('(', pubIdx);
            if (end < 0 || parenIdx < 0 || parenIdx > braceStart) {
                break;
            }
            String[] parts = text.substring(pubIdx + "public ".length(), parenIdx).trim().split("\\s+");
            if (parts.length >= 2) {
                String typeName = unwrapGenericOneLevel(parts[parts.length - 2]);
                String body = text.substring(braceStart, end);
                if (typeName != null && whitelist.contains(typeName) && !body.contains("applyColumnActions")) {
                    violations.add(parts[parts.length - 1] + " → " + parts[parts.length - 2]);
                }
            }
            idx = end;
        }
        return violations;
    }

    /** 泛型一层解包：PageResult&lt;X&gt;/List&lt;X&gt; → X；嵌套泛型返回 null（一层约定）；裸类型原样 */
    private String unwrapGenericOneLevel(String raw) {
        if (!raw.contains("<")) {
            return raw;
        }
        String inner = raw.substring(raw.indexOf('<') + 1, raw.lastIndexOf('>'));
        return inner.contains("<") ? null : inner;
    }

    /** 花括号配平（文本级、无字符串字面量感知——当前 mcp 包源码无字面量含裸花括号形态） */
    private int matchingBraceEnd(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }
}
