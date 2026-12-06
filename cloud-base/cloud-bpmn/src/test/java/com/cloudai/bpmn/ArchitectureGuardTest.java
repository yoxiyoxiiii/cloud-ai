package com.cloudai.bpmn;

import com.cloudai.common.dataperm.declaration.DeclarationKindEnum;
import com.cloudai.common.dataperm.declaration.ResourceDeclaration;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationCrossChecks;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationException;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationLoader;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationVerifier;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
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
 * 编码规范守护（自 cloud-system 复制适配——扫描根 com/cloudai/bpmn，主表清单/DDL 脚本/实体泛型换 bpmn 域对象；
 * 规则清单见 CLAUDE.md"编码规范"）。源码文本级断言：违反即构建失败并列出文件与行号。零外部依赖。
 */
class ArchitectureGuardTest {

    private static final Path MAIN_JAVA = Paths.get("src", "main", "java");
    private static final Path MAIN_MAPPER_XML = Paths.get("src", "main", "resources", "mapper");

    /** 本模块的数据权限资源声明目录（模块构建 cwd = 模块目录） */
    private static final Path DATAPERM_DECLARATIONS = Paths.get("src", "main", "resources", "dataperm");

    /** 本服务的应用名：声明文件里 service 等于它的，就是本服务持有的资源 */
    private static final String APPLICATION_NAME = "cloud-bpmn";

    /** Controller 两行式：禁止 R.ok( 内联 service 调用/工具构建 */
    private static final Pattern INLINE_R_OK = Pattern.compile("R\\.ok\\([^;)]*(Service\\.|TreeBuilder\\()");

    /** @PathVariable 必须显式命名：禁止裸类型形式 */
    private static final Pattern BARE_PATH_VARIABLE = Pattern.compile("@PathVariable\\s+(Long|String|Integer)");

    /** mapper XML 单行 <if>：开标签后同行还有内容即违规（[^<\\r\\n] 兼容 CRLF 工作副本） */
    private static final Pattern SINGLE_LINE_IF = Pattern.compile("<if\\s+test=\"[^\"]*\">[^<\\r\\n]");

    /** DDL 列定义行：缩进 + 列名 + 类型（PRIMARY/UNIQUE/KEY 等约束行不以类型关键字结尾开头，不匹配）；
     *  较 system 版增补 DATE（bpmn_leave 起止日期列型） */
    private static final Pattern DDL_COLUMN_LINE =
            Pattern.compile("^\\s+\\w+\\s+(BIGINT|VARCHAR|TINYINT|INT|CHAR|DATETIME|DATE)\\b");

    /** 方法签名行：行首可见性修饰符且含 "("（赋值/控制流/注解行不以可见性修饰符开头） */
    private static final Pattern METHOD_SIGNATURE = Pattern.compile("^\\s*(public|private|protected)\\s+[^=;]*\\(");

    /** 建库脚本位于聚合根 scripts/（模块构建 cwd = cloud-bpmn） */
    private static final Path DDL_SQL = Paths.get("..", "scripts", "sql", "cloud_bpmn.sql");

    @Test
    void controller_returns_twoLineStyle_noInlineServiceCall() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/bpmn/controller"), "*.java",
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
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/bpmn/service"), "*.java",
                Pattern.compile("com\\.baomidou\\.mybatisplus\\.core\\.conditions"));
        assertThat(violations).as("Service 层禁止 Wrapper——SQL 一律下沉 mapper XML").isEmpty();
    }

    @Test
    void mapper_interface_must_not_extend_baseMapper() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/bpmn/mapper"), "*.java",
                Pattern.compile("extends\\s+BaseMapper"));
        assertThat(violations).as("Mapper 接口禁止 extends BaseMapper（手写 XML，语句与接口一一同绑定）").isEmpty();
    }

    @Test
    void controller_must_not_depend_on_mapper_layer() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/bpmn/controller"), "*.java",
                Pattern.compile("import\\s+com\\.cloudai\\.bpmn\\.mapper\\."));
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
        // 审批平台化 2026-10-08：主表清单 bpmn_leave → bpmn_approval/bpmn_business_type
        Pattern masterTable = Pattern.compile("\\bbpmn_approval\\b|\\bbpmn_business_type\\b");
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
        assertThat(violations).as("master table (bpmn_approval/bpmn_business_type) SQL must have explicit deleted").isEmpty();
    }

    /** bpmn 纯关系表清单（当前为空——引入时在此登记文件名；规则：物理 DELETE，不得出现 deleted） */
    private static final String[] RELATION_TABLE_XMLS = {};

    @Test
    void relation_table_xml_must_be_physical_delete() throws IOException {
        // 纯关系表 SQL 不得出现 deleted（无逻辑删除列）；剥离 XML 注释后判定
        List<String> violations = new ArrayList<>();
        for (Path xml : listFiles(MAIN_MAPPER_XML, RELATION_TABLE_XMLS)) {
            String sql = Files.readString(xml, StandardCharsets.UTF_8)
                    .replaceAll("<!--.*?-->", "");
            if (sql.contains("deleted")) {
                violations.add(xml.getFileName() + " (relation table has no deleted column)");
            }
        }
        assertThat(violations).isEmpty();
    }

    // ---- 2026-10-05 通用约束（CLAUDE.md"通用约束"机械可判部分） ----

    @Test
    void mapper_xml_if_tag_body_must_be_multiline() throws IOException {
        List<String> violations = scan(MAIN_MAPPER_XML, "*.xml", SINGLE_LINE_IF);
        assertThat(violations).as("mapper XML 禁单行 <if test=\"...\">content</if>：标签体必须换行（git diff/评审可见性）")
                .isEmpty();
    }

    @Test
    void controller_must_not_use_map_type() throws IOException {
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/bpmn/controller"), "*.java",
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
                    violations.add("cloud_bpmn.sql:" + lineNo + " " + table + " → " + line.trim());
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
     * 放行 getter/setter（get/set/is）与领域动作动词——system 版先例 reset/assign（重置密码/分配角色菜单），
     * bpmn 域接续登记 cancel（撤销请假→撤销审批）/complete（办理任务）/
     * create（发起审批，审批平台化 2026-10-08）/render（配置路由渲染）——非通用读写，保留领域原名。
     */
    private static final Pattern NAMING_PREFIX_OK =
            Pattern.compile("^(find|save|update|pageList|list|delete|count|reset|assign|cancel|complete|create|render|get|set|is)\\w*");

    /** 语句起始关键字（throw new Xxx( / return foo( 会被误判为声明，前置排除） */
    private static final List<String> STATEMENT_KEYWORDS = List.of(
            "throw", "return", "new", "if", "else", "for", "while", "switch", "catch", "do", "try");

    /** Controller 实体泛型返回：R<BpmnApproval> / R<PageResult<BpmnApproval>> / R<List<BpmnBusinessType>>（Vo 后缀不匹配） */
    private static final Pattern R_OF_ENTITY =
            Pattern.compile("R<\\s*((?:PageResult|List)\\s*<\\s*)?(BpmnApproval|BpmnBusinessType)\\s*>");

    /** 三方 Bean 拷贝工具 import（实体→VO 转换一律 convert 包原生 setter） */
    private static final Pattern THIRD_PARTY_BEAN_COPY =
            Pattern.compile("import\\s+[^;]*(?i:beanutils|mapstruct|modelmapper|dozer)");

    @Test
    void method_naming_prefix_whitelist() throws IOException {
        // service+mapper 目录 public 方法名须命中动词集前缀；private 不扫；@Override（toString 等）豁免
        List<String> violations = new ArrayList<>();
        for (Path dir : List.of(MAIN_JAVA.resolve("com/cloudai/bpmn/service"),
                MAIN_JAVA.resolve("com/cloudai/bpmn/mapper"))) {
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
        List<String> violations = scan(MAIN_JAVA.resolve("com/cloudai/bpmn/controller"), "*.java",
                R_OF_ENTITY);
        assertThat(violations).as("Controller 禁 DB 实体直出（R<BpmnApproval> 等），一律 XxxVo").isEmpty();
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
        for (Path file : listFiles(MAIN_JAVA.resolve("com/cloudai/bpmn/entity"), "*.java")) {
            Matcher m = NESTED_ENUM_DECL.matcher(Files.readString(file, StandardCharsets.UTF_8));
            while (m.find()) {
                String name = m.group(1);
                if (!name.endsWith("Enum")) {
                    violations.add(file.getFileName() + " → enum " + name);
                }
            }
        }
        assertThat(violations).as("实体内嵌枚举必须以 Enum 为后缀（如 StatusEnum/TypeEnum）").isEmpty();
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

    /** 本服务是 /inner 面提供方（/inner/approval）：必须依赖 cloud-common-inner-starter 才有准入
     * 过滤器——提供方漏依赖 = /inner 静默裸奔（无运行时报错），必须构建期红（契约
     * 2026-11-09-inner-access-secret-api §2；消费方漏依赖表现为调用立即 401，登录/e2e 必红无需守护）。 */
    @Test
    void pom_must_depend_on_inner_starter() throws IOException {
        String pom = Files.readString(Paths.get("pom.xml"), StandardCharsets.UTF_8);
        assertThat(Pattern.compile(
                        "<dependency>\\s*<groupId>com\\.cloudai</groupId>\\s*"
                                + "<artifactId>cloud-common-inner-starter</artifactId>\\s*</dependency>",
                        Pattern.DOTALL).matcher(pom).find())
                .as("cloud-bpmn pom 必须依赖 cloud-common-inner-starter（/inner 面准入：提供方漏依赖 = /inner 静默裸奔）")
                .isTrue();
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
}
