package com.cloudai.common.asynctask;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 编码规范守护（异步任务组件域规则，自 cloud-system 版裁剪适配）。
 * 源码文本级断言：违反即构建失败并列出文件与行号。零外部依赖。
 * 域特有规则：禁 Spring 计划任务注解（周期动作由引擎自管线程承担）、pom 依赖面冻结（只许三个基础 starter）、
 * 无库服务与 api 模块不得反向依赖本组件、出参 VO 字段清单冻结（契约 2026-12-03-async-task-component-api §2/§3/§6/§8）。
 */
class ArchitectureGuardTest {

    private static final Path MAIN_JAVA = Paths.get("src", "main", "java");
    private static final Path MAIN_MAPPER_XML = Paths.get("src", "main", "resources", "mapper");

    private static final String PKG = "com/cloudai/common/asynctask";

    /** Controller 两行式：禁止 R.ok( 内联 service 调用 */
    private static final Pattern INLINE_R_OK = Pattern.compile("R\\.ok\\([^;)]*Service\\.");

    /** @PathVariable 必须显式命名：禁止裸类型形式 */
    private static final Pattern BARE_PATH_VARIABLE = Pattern.compile("@PathVariable\\s+(Long|String|Integer)");

    /** mapper XML 单行 <if>：开标签后同行还有内容即违规（[^<\r\n] 兼容 CRLF 工作副本） */
    private static final Pattern SINGLE_LINE_IF = Pattern.compile("<if\\s+test=\"[^\"]*\">[^<\\r\\n]");

    /** Controller 映射注解（javadoc 检查的锚点行） */
    private static final Pattern MAPPING_ANNOTATION =
            Pattern.compile("@(Get|Post|Put|Delete|Patch)Mapping");

    /** VO 字段声明行：private 类型 字段名; */
    private static final Pattern FIELD_DECLARATION = Pattern.compile("^\\s*private\\s+[\\w.]+\\s+(\\w+)\\s*;");

    /** DDL 列定义行：缩进 + 列名 + 类型（PRIMARY/UNIQUE/KEY 等约束行不匹配） */
    private static final Pattern DDL_COLUMN_LINE =
            Pattern.compile("^\\s+\\w+\\s+(BIGINT|VARCHAR|TINYINT|INT|CHAR|DATETIME|DATE|JSON)\\b");

    /** 方法签名行：行首可见性修饰符且含 "("（赋值/控制流/注解行不以可见性修饰符开头） */
    private static final Pattern METHOD_SIGNATURE = Pattern.compile("^\\s*(public|private|protected)\\s+[^=;]*\\(");

    /** 建表脚本位于聚合工程 scripts/sql/（模块构建 cwd = cloud-common/cloud-common-async-task-starter） */
    private static final Path DDL_SQL =
            Paths.get("..", "..", "scripts", "sql", "2026-12-03-async-task-component.sql");

    // ---- 组件域规则 ----

    /** 周期动作（认领轮询 / 清扫）全部是 SmartLifecycle 自管线程：Spring 计划任务注解全禁 */
    @Test
    void scheduled_annotation_is_forbidden() throws IOException {
        List<String> violations = scan(MAIN_JAVA, "*.java",
                Pattern.compile("@Scheduled|@EnableScheduling"));
        assertThat(violations).as("组件禁 @Scheduled/@EnableScheduling——轮询与清扫为 SmartLifecycle 自管线程（仓规：定时任务不走 Spring 计划注解）")
                .isEmpty();
    }

    /** 组件类一律经自动装配 @Bean 注册：宿主 @ComponentScan 扫不到本包，类上带 stereotype 注解只会制造宽扫描宿主下的重复注册。
     *  唯一例外是 @Task 注解声明本身——它以 @Component 作元注解，宿主的 handler 类靠它成为 bean。 */
    @Test
    void stereotype_annotation_only_allowed_on_task_annotation_declaration() throws IOException {
        Pattern stereotype = Pattern.compile("@(Component|Service|Repository|Controller|Configuration)\\b");
        List<String> violations = new ArrayList<>();
        for (Path java : listFiles(MAIN_JAVA, "*.java")) {
            if (java.getFileName().toString().equals("Task.java")) {
                continue;
            }
            Matcher m = stereotype.matcher(Files.readString(java, StandardCharsets.UTF_8));
            if (m.find()) {
                violations.add(java.getFileName() + " → " + m.group());
            }
        }
        assertThat(violations).as("组件类禁 Spring stereotype 注解——统一由 AsyncTaskAutoConfiguration 的 @Bean 注册").isEmpty();
    }

    /** 依赖面冻结：只许 core / mybatis / security 三个基础 starter；redis / inner / xxljob / rocketmq 与任何 api 模块工件禁止出现 */
    @Test
    void pom_dependency_face_is_frozen() throws IOException {
        String pom = Files.readString(Paths.get("pom.xml"), StandardCharsets.UTF_8);
        for (String required : List.of("cloud-common-core-starter", "cloud-common-mybatis-starter",
                "cloud-common-security-starter")) {
            assertThat(pom).as("starter pom 必须依赖 " + required).contains("<artifactId>" + required + "</artifactId>");
        }
        Pattern forbidden = Pattern.compile(
                "cloud-common-(redis|inner|xxljob|rocketmq|mcp|translate|dataperm)[\\w-]*|cloud-[\\w-]+-api");
        Matcher m = forbidden.matcher(pom);
        List<String> hits = new ArrayList<>();
        while (m.find()) {
            hits.add(m.group());
        }
        assertThat(hits).as("starter 依赖面冻结：禁 redis/inner/xxljob/rocketmq/mcp 等其它 starter 与任何 cloud-*-api 工件").isEmpty();
    }

    /** 反向守护：无库服务（sso / gateway / aggregate）与全部 api 模块不得依赖本组件——
     *  组件带 mybatis 与数据源，无库服务引入即启动失败；api 模块引入会把它带给所有消费方 */
    @Test
    void no_db_less_service_or_api_module_may_depend_on_starter() throws IOException {
        String starterArtifact = "cloud-common-async-task-starter";
        List<String> violations = new ArrayList<>();
        for (Path service : List.of(Paths.get("..", "..", "cloud-sso"),
                Paths.get("..", "..", "cloud-gateway"),
                Paths.get("..", "..", "cloud-aggregate"))) {
            Path pom = service.resolve("pom.xml");
            if (Files.exists(pom) && Files.readString(pom, StandardCharsets.UTF_8).contains(starterArtifact)) {
                violations.add(pom.toString());
            }
            for (Path file : listFiles(service.resolve("src"), "*.xml", "*.java", "*.yml", "*.yaml", "*.properties")) {
                if (Files.readString(file, StandardCharsets.UTF_8).contains(starterArtifact)) {
                    violations.add(file.toString());
                }
            }
        }
        Path apiRoot = Paths.get("..", "..", "cloud-api");
        if (Files.isDirectory(apiRoot)) {
            try (Stream<Path> modules = Files.list(apiRoot)) {
                for (Path module : modules.filter(Files::isDirectory).toList()) {
                    Path pom = module.resolve("pom.xml");
                    if (Files.exists(pom) && Files.readString(pom, StandardCharsets.UTF_8).contains(starterArtifact)) {
                        violations.add(pom.toString());
                    }
                }
            }
        }
        assertThat(violations).as("无库服务与 api 模块禁止依赖 " + starterArtifact).isEmpty();
    }

    // ---- Controller 规则 ----

    @Test
    void controller_returns_twoLineStyle_noInlineServiceCall() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve(PKG).resolve("controller"), "*.java", INLINE_R_OK);
        assertThat(violations).as("禁止内联 R.ok(service.xxx(...))，先落局部变量").isEmpty();
    }

    @Test
    void pathVariable_must_have_explicit_name() throws IOException {
        List<String> violations = scan(MAIN_JAVA, "*.java", BARE_PATH_VARIABLE);
        assertThat(violations).as("@PathVariable 必须显式命名（Spring 6.1 隐式命名在 -parameters 缺失时 500）").isEmpty();
    }

    /** 每个映射注解行上方（跳过其它注解行与空白）必须先遇到 javadoc 结尾 */
    @Test
    void controller_method_must_have_javadoc() throws IOException {
        List<String> violations = new ArrayList<>();
        Path dir = MAIN_JAVA.resolve(PKG).resolve("controller");
        for (Path file : listFiles(dir, "*.java")) {
            String[] lines = Files.readString(file, StandardCharsets.UTF_8).split("\\r?\\n");
            for (int i = 0; i < lines.length; i++) {
                if (!MAPPING_ANNOTATION.matcher(lines[i]).find()) {
                    continue;
                }
                if (!hasJavadocAbove(lines, i)) {
                    violations.add(file.getFileName() + ":" + (i + 1) + " 映射方法缺 javadoc");
                }
            }
        }
        assertThat(violations).as("Controller 方法必须有 javadoc 注释").isEmpty();
    }

    @Test
    void controller_must_not_use_map_type() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve(PKG).resolve("controller"), "*.java",
                Pattern.compile("Map\\s*<"));
        assertThat(violations).as("Controller 入参/返回禁止 Map——一律 DTO（字段可校验、可演进、可文档化）").isEmpty();
    }

    @Test
    void controller_must_not_depend_on_mapper_layer() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve(PKG).resolve("controller"), "*.java",
                Pattern.compile("import\\s+com\\.cloudai\\.common\\.asynctask\\.mapper\\."));
        assertThat(violations).as("Controller 禁止 import mapper——分层依赖 Controller → Service → Mapper").isEmpty();
    }

    @Test
    void controller_returns_vo_only() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve(PKG).resolve("controller"), "*.java",
                Pattern.compile("R<\\s*((?:PageResult|List)\\s*<\\s*)?AsyncTask\\s*>"));
        assertThat(violations).as("Controller 禁 DB 实体直出（R<AsyncTask> 等），一律 XxxVo").isEmpty();
    }

    // ---- Service / Mapper / XML 规则 ----

    @Test
    void service_layer_must_not_use_mybatisPlus_wrapper() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve(PKG).resolve("service"), "*.java",
                Pattern.compile("com\\.baomidou\\.mybatisplus\\.core\\.conditions"));
        assertThat(violations).as("Service 层禁止 Wrapper——SQL 一律下沉 mapper XML").isEmpty();
    }

    @Test
    void mapper_interface_must_not_extend_baseMapper() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve(PKG).resolve("mapper"), "*.java",
                Pattern.compile("extends\\s+BaseMapper"));
        assertThat(violations).as("Mapper 接口禁止 extends BaseMapper（手写 XML，语句与接口一一同绑定）").isEmpty();
    }

    @Test
    void mapper_xml_must_not_use_dollar_placeholder() throws IOException {
        List<String> violations = scan(MAIN_MAPPER_XML, "*.xml",
                Pattern.compile(Pattern.quote("${")));
        assertThat(violations).as("mapper XML 禁止 ${}（SQL 注入面），一律 #{}").isEmpty();
    }

    @Test
    void mapper_xml_if_tag_body_must_be_multiline() throws IOException {
        List<String> violations = scan(MAIN_MAPPER_XML, "*.xml", SINGLE_LINE_IF);
        assertThat(violations).as("mapper XML 禁单行 <if test=\"...\">content</if>：标签体必须换行（git diff/评审可见性）")
                .isEmpty();
    }

    /** 流水表口径：async_task 无 deleted 列（任务行无软删语义，终态行到期物理清理）。
     *  任何语句出现 deleted 都是对流水表口径的破坏（手滑套主表模板），构建期拦截；
     *  XML 注释剥离后判定（头注记档文字本身含该词属合法）。 */
    @Test
    void flow_table_sql_must_not_reference_deleted() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path xml : listFiles(MAIN_MAPPER_XML, "*.xml")) {
            String sql = Files.readString(xml, StandardCharsets.UTF_8)
                    .replaceAll("(?s)<!--.*?-->", "");
            if (sql.contains("deleted")) {
                violations.add(xml.getFileName() + " (flow table async_task has no deleted column)");
            }
        }
        assertThat(violations).as("async_task 为流水表无 deleted 列——语句出现 deleted 即口径破坏").isEmpty();
    }

    /** 状态推进必须保持条件写形态：每条 UPDATE 语句的 WHERE 必含 status 条件（认领/进度/终态/回队/取消标记全部如此），
     *  只有保留期物理清理的 DELETE 与按主键的查询例外。无条件写会让多节点下的旧副本污染新认领者的数据。 */
    @Test
    void mapper_xml_update_statements_must_be_conditional_on_status() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path xml : listFiles(MAIN_MAPPER_XML, "*.xml")) {
            String sql = Files.readString(xml, StandardCharsets.UTF_8).replaceAll("(?s)<!--.*?-->", "");
            Matcher m = Pattern.compile("<update\\s+id=\"(\\w+)\"[^>]*>(.*?)</update>", Pattern.DOTALL).matcher(sql);
            while (m.find()) {
                if (!m.group(2).contains("status")) {
                    violations.add(xml.getFileName() + " → update " + m.group(1) + " 缺 status 条件");
                }
            }
        }
        assertThat(violations).as("状态推进 UPDATE 必须带 status 条件写（CAS 语义）").isEmpty();
    }

    @Test
    void method_body_max_100_lines() throws IOException {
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
    void no_multiple_field_value_injection() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : listFiles(MAIN_JAVA, "*.java")) {
            long count = Files.readString(file, StandardCharsets.UTF_8).lines()
                    .filter(line -> line.contains("@Value(")).count();
            if (count >= 2) {
                violations.add(file + " → " + count + " 处 @Value");
            }
        }
        assertThat(violations).as("同文件 >=2 个 @Value：同前缀多值须封装 @ConfigurationProperties 对象").isEmpty();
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
                    table = line.replaceFirst("CREATE TABLE\\s+(?:\\w+\\.)?(\\w+).*", "$1");
                } else if (inCreateTable && line.startsWith(")")) {
                    inCreateTable = false;
                } else if (inCreateTable && DDL_COLUMN_LINE.matcher(line).find() && !line.contains("COMMENT")) {
                    violations.add(DDL_SQL.getFileName() + ":" + lineNo + " " + table + " → " + line.trim());
                }
            }
        }
        assertThat(violations).as("DDL 每列必须有 COMMENT（含审计列）").isEmpty();
    }

    // ---- 方法命名动词集 / VO 隔离 / 禁三方拷贝 ----

    /** 方法声明行：public 可选（接口方法隐式 public），捕获组=方法名 */
    private static final Pattern DECLARED_METHOD =
            Pattern.compile("^\\s*(?:public\\s+)?(?:\\w[\\w<>,\\s\\[\\]]*?)\\s+(\\w+)\\s*\\(");

    /** 命名白名单前缀：CRUD 动词集 + 任务域动词 submit/retry/requeue/claim/flag（提交/手动重试/回队重跑/CAS 认领/协作取消标记）
     *  与告警域动词 alert；getter/setter（get/set/is）照例放行。 */
    private static final Pattern NAMING_PREFIX_OK =
            Pattern.compile("^(find|save|update|pageList|list|delete|count|cancel|retry|submit"
                    + "|requeue|claim|flag|alert|get|set|is)\\w*");

    /** 语句起始关键字（throw new Xxx( / return foo( 会被误判为声明，前置排除） */
    private static final List<String> STATEMENT_KEYWORDS = List.of(
            "throw", "return", "new", "if", "else", "for", "while", "switch", "catch", "do", "try");

    /** 三方 Bean 拷贝工具 import（实体→VO 转换一律 convert 包原生 setter） */
    private static final Pattern THIRD_PARTY_BEAN_COPY =
            Pattern.compile("import\\s+[^;]*(?i:beanutils|mapstruct|modelmapper|dozer)");

    @Test
    void method_naming_prefix_whitelist() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path dir : List.of(MAIN_JAVA.resolve(PKG).resolve("service"),
                MAIN_JAVA.resolve(PKG).resolve("mapper"))) {
            for (Path file : listFiles(dir, "*.java")) {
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
        assertThat(violations).as("Service/Mapper 方法命名须命中任务域动词集前缀").isEmpty();
    }

    @Test
    void no_third_party_bean_copy() throws IOException {
        List<String> violations = scan(MAIN_JAVA, "*.java", THIRD_PARTY_BEAN_COPY);
        assertThat(violations).as("禁 BeanUtils/mapstruct/ModelMapper/dozer 拷贝——convert 包原生 setter 逐字段").isEmpty();
    }

    @Test
    void entity_nested_enum_must_have_enum_suffix() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : listFiles(MAIN_JAVA.resolve(PKG).resolve("domain"), "*.java")) {
            Matcher m = Pattern.compile("\\benum\\s+(\\w+)")
                    .matcher(Files.readString(file, StandardCharsets.UTF_8));
            while (m.find()) {
                if (!m.group(1).endsWith("Enum")) {
                    violations.add(file.getFileName() + " → enum " + m.group(1));
                }
            }
        }
        assertThat(violations).as("实体内嵌枚举必须以 Enum 为后缀（如 StatusEnum）").isEmpty();
    }

    // ---- 出参 VO 字段清单冻结（契约 2026-12-03-async-task-component-api §2/§3/§6/§8；改动须先改契约） ----

    private static final Path DOMAIN = MAIN_JAVA.resolve(PKG).resolve("domain");

    private static final Set<String> TASK_VO_FIELDS = Set.of(
            "taskId", "taskType", "bizKey", "status", "progress", "phase", "retryCount", "maxRetries",
            "errorMsg", "submitBy", "submitSource", "createTime", "startTime", "finishTime");

    private static final Set<String> TASK_DETAIL_VO_EXTRA_FIELDS = Set.of(
            "params", "result", "timeoutSeconds", "cancelRequested", "executorId");

    private static final Set<String> COUNT_VO_FIELDS = Set.of(
            "queued", "running", "success", "failed", "canceled", "total");

    @Test
    void vo_asyncTaskVo_fields_frozen() throws IOException {
        assertThat(extractFieldNames(DOMAIN.resolve("AsyncTaskVo.java")))
                .as("AsyncTaskVo 字段须与契约 §2 逐字一致（14 字段）")
                .containsExactlyInAnyOrderElementsOf(TASK_VO_FIELDS);
    }

    @Test
    void vo_asyncTaskDetailVo_fields_frozen() throws IOException {
        Path detail = DOMAIN.resolve("AsyncTaskDetailVo.java");
        assertThat(extractFieldNames(detail))
                .as("AsyncTaskDetailVo 自有字段须与契约 §3 逐字一致（在 AsyncTaskVo 之上加 5 字段）")
                .containsExactlyInAnyOrderElementsOf(TASK_DETAIL_VO_EXTRA_FIELDS);
        assertThat(Files.readString(detail, StandardCharsets.UTF_8))
                .as("AsyncTaskDetailVo 必须继承 AsyncTaskVo（详情 = 列表全字段 + 5 字段）")
                .contains("extends AsyncTaskVo");
    }

    @Test
    void vo_asyncTaskCountVo_fields_frozen() throws IOException {
        assertThat(extractFieldNames(DOMAIN.resolve("AsyncTaskCountVo.java")))
                .as("AsyncTaskCountVo 字段须与契约 §8 逐字一致（6 字段）")
                .containsExactlyInAnyOrderElementsOf(COUNT_VO_FIELDS);
    }

    @Test
    void vo_asyncTaskSummaryVo_fields_frozen() throws IOException {
        Path summary = DOMAIN.resolve("AsyncTaskSummaryVo.java");
        assertThat(extractFieldNames(summary))
                .as("AsyncTaskSummaryVo 自有字段只有 service（其余 6 个计数字段继承自 AsyncTaskCountVo，合计 7 字段）")
                .containsExactlyInAnyOrderElementsOf(Set.of("service"));
        assertThat(Files.readString(summary, StandardCharsets.UTF_8))
                .as("AsyncTaskSummaryVo 必须继承 AsyncTaskCountVo")
                .contains("extends AsyncTaskCountVo");
    }

    // ---- 扫描基础设施 ----

    /** 映射注解行上方：跳过注解行与空白，5 行内遇 javadoc 结尾即合规 */
    private boolean hasJavadocAbove(String[] lines, int idx) {
        for (int j = idx - 1; j >= 0 && j >= idx - 5; j--) {
            String t = lines[j].trim();
            if (t.isEmpty() || t.startsWith("@")) {
                continue;
            }
            return t.endsWith("*/");
        }
        return false;
    }

    /** 提取 VO 字段名集合（按文件出现顺序去重；非字段行不匹配） */
    private Set<String> extractFieldNames(Path vo) throws IOException {
        Set<String> names = new LinkedHashSet<>();
        for (String line : Files.readAllLines(vo, StandardCharsets.UTF_8)) {
            Matcher m = FIELD_DECLARATION.matcher(line);
            if (m.find()) {
                names.add(m.group(1));
            }
        }
        return names;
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

    /** 签名行上方紧邻注解是否为 @Override（Object 方法豁免） */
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
}
