package com.cloudai.common.dataperm;

import com.cloudai.common.dataperm.declaration.DeclarationKindEnum;
import com.cloudai.common.dataperm.declaration.ResourceDeclaration;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationException;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationLoader;
import com.cloudai.common.dataperm.domain.FilterColumn;
import com.cloudai.common.dataperm.domain.FilterColumnTypeEnum;
import org.assertj.core.api.AbstractThrowableAssert;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 声明文件加载器单测：绿态——样例文件 13 个字段逐一解析、多文件按 order 升序、测试 classpath 无
 * dataperm/ 目录时空清单；红态——结构校验逐条，每个用例只改坏一处，断言异常类型且消息含文件名
 * 与出错的键名。红态经 loadFile 书写（三个入口共用同一解析体），跨文件冲突经 loadDirectory /
 * loadFromClasspath 书写。
 */
class ResourceDeclarationLoaderTest {

    private static final String FILE = "leave.yaml";

    private static final String LEAVE_PAGE_LIST = "com.cloudai.system.service.LeaveManageService#pageList";

    @TempDir
    private Path dir;

    // ---- 绿态 ----

    @Test
    void loadFile_parsesSampleFile_allThirteenComponents() throws IOException {
        ResourceDeclaration d = ResourceDeclarationLoader.loadFile(copySampleToTemp());

        assertThat(d.fileName()).isEqualTo("leave.yaml");
        assertThat(d.order()).isEqualTo(10);
        assertThat(d.resource()).isEqualTo("leave");
        assertThat(d.label()).isEqualTo("请假申请");
        assertThat(d.service()).isEqualTo("cloud-system");
        assertThat(d.kind()).isEqualTo(DeclarationKindEnum.LOCAL);
        assertThat(d.voClass()).isEqualTo("com.cloudai.system.vo.SysLeaveVo");
        assertThat(d.entityClass()).isEqualTo("com.cloudai.system.entity.SysLeave");
        assertThat(d.columns()).containsExactly("title", "reason");
        assertThat(d.filterColumns()).containsExactly(
                new FilterColumn("id", "id", FilterColumnTypeEnum.NUMBER, "单号", null),
                new FilterColumn("leaveType", "leave_type", FilterColumnTypeEnum.NUMBER, "请假类型",
                        "system_leave_type"),
                new FilterColumn("startDate", "start_date", FilterColumnTypeEnum.DATE, "开始日期", null),
                new FilterColumn("endDate", "end_date", FilterColumnTypeEnum.DATE, "结束日期", null),
                new FilterColumn("title", "title", FilterColumnTypeEnum.STRING, "标题", null));
        assertThat(d.mapperXml()).isEqualTo("SysLeaveMapper.xml");
        assertThat(d.pageRoutes()).containsExactly("/system/leave");
        assertThat(d.readPaths()).containsExactly(LEAVE_PAGE_LIST,
                "com.cloudai.system.service.LeaveManageService#findById");
    }

    @Test
    void loadDirectory_sortsByOrderAscending_andThreeShapesParse() {
        write("user.yaml", columnOnly(30));
        write("leave.yaml", local(10));
        write("bpmn_approval.yaml", remoteProviderCopy(20));

        List<ResourceDeclaration> declarations = ResourceDeclarationLoader.loadDirectory(dir);

        assertThat(declarations).extracting(ResourceDeclaration::resource)
                .containsExactly("leave", "bpmn_approval", "user");
        assertThat(declarations).extracting(ResourceDeclaration::kind).containsExactly(
                DeclarationKindEnum.LOCAL, DeclarationKindEnum.REMOTE, DeclarationKindEnum.COLUMN_ONLY);
    }

    @Test
    void loadDirectory_absentOptionalKeys_becomeNullAndEmptyLists() {
        write("user.yaml", columnOnly(30));

        ResourceDeclaration d = ResourceDeclarationLoader.loadDirectory(dir).get(0);

        assertThat(d.voClass()).isEqualTo("com.cloudai.system.vo.SysUserVo");
        assertThat(d.entityClass()).isNull();
        assertThat(d.mapperXml()).isNull();
        assertThat(d.filterColumns()).isEmpty();
        assertThat(d.pageRoutes()).containsExactly("/system/user");
        assertThat(d.readPaths()).hasSize(2);
    }

    @Test
    void loadDirectory_emptyDirectory_returnsEmptyList() {
        assertThat(ResourceDeclarationLoader.loadDirectory(dir)).isEmpty();
    }

    @Test
    void loadFromClasspath_withoutDatapermDirectory_returnsEmptyList() {
        assertThat(ResourceDeclarationLoader.loadFromClasspath()).isEmpty();
    }

    @Test
    void loadDirectory_missingDirectory_throwsDeclarationException() {
        assertThatThrownBy(() -> ResourceDeclarationLoader.loadDirectory(dir.resolve("absent")))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining("absent");
    }

    // ---- 红态：文件级 ----

    @Test
    void loadFile_rejectsMissingFile() {
        assertThatThrownBy(() -> ResourceDeclarationLoader.loadFile(dir.resolve(FILE)))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining(FILE);
    }

    @Test
    void loadFile_rejectsBrokenYaml_withLineNumber() {
        Path file = write(List.of("order: 10", "resource: leave", "label: [请假申请"));

        assertThatThrownBy(() -> ResourceDeclarationLoader.loadFile(file))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining(FILE)
                .hasMessageMatching("(?s).*第 \\d+ 行.*");
    }

    @Test
    void loadFile_rejectsTopLevelSequence() {
        assertRejected(List.of("- a", "- b"), "顶层");
    }

    @Test
    void loadFile_rejectsNullDocument() {
        assertRejected(List.of("---"), "顶层");
    }

    @Test
    void loadFile_rejectsEmptyFile() {
        assertRejected(List.of(""), "文档");
    }

    @Test
    void loadFile_rejectsTwoYamlDocuments() {
        assertRejected(List.of("order: 10", "---", "resource: leave"), "文档");
    }

    @Test
    void loadFile_rejectsUnknownTopLevelKey() {
        assertRejected(appended(local(10), "extra-key: x"), "extra-key");
    }

    @Test
    void loadFile_rejectsDuplicateTopLevelKey() {
        Path file = write(List.of("order: 10", "label: 甲", "label: 乙"));

        assertThatThrownBy(() -> ResourceDeclarationLoader.loadFile(file))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining(FILE)
                .hasMessageContaining("label")
                .hasMessageContaining("重复")
                .hasMessageMatching("(?s).*第 \\d+ 行.*");
    }

    @Test
    void loadFile_rejectsFileNameDifferentFromResource() {
        Path file = write("other.yaml", local(10));

        assertThatThrownBy(() -> ResourceDeclarationLoader.loadFile(file))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining("other.yaml")
                .hasMessageContaining("leave");
    }

    // ---- 红态：必填键逐个缺失 ----

    @Test
    void loadFile_rejectsMissingOrder() {
        assertRejected(without(local(10), "order: 10"), "order");
    }

    @Test
    void loadFile_rejectsMissingResource() {
        assertRejected(without(local(10), "resource: leave"), "resource");
    }

    @Test
    void loadFile_rejectsMissingLabel() {
        assertRejected(without(local(10), "label: 请假申请"), "label");
    }

    @Test
    void loadFile_rejectsMissingService() {
        assertRejected(without(local(10), "service: cloud-system"), "service");
    }

    @Test
    void loadFile_rejectsMissingKind() {
        assertRejected(without(local(10), "kind: local"), "kind");
    }

    @Test
    void loadFile_rejectsMissingColumns() {
        assertRejected(without(local(10), "columns:"), "columns");
    }

    @Test
    void loadFile_rejectsMissingPageRoutes() {
        assertRejected(without(local(10), "page-routes:"), "page-routes");
    }

    @Test
    void loadFile_rejectsMissingReadPaths() {
        assertRejected(without(local(10), "read-paths:"), "read-paths");
    }

    // ---- 红态：取值格式 ----

    @Test
    void loadFile_rejectsZeroOrder() {
        assertRejected(local(0), "order");
    }

    @Test
    void loadFile_rejectsNegativeOrder() {
        assertRejected(local(-1), "order");
    }

    @Test
    void loadFile_rejectsNonIntegerOrder() {
        assertRejected(local("abc"), "order");
    }

    @Test
    void loadFile_rejectsUnknownKind() {
        assertRejected(set(local(10), "kind: local", "kind: whatever"), "kind");
    }

    @Test
    void loadFile_rejectsBlankLabel() {
        assertRejected(set(local(10), "label: 请假申请", "label: \" \""), "label");
    }

    @Test
    void loadFile_rejectsNonStringScalarForStringKey() {
        // YAML 1.1 把 no 解析成布尔值：字符串键取到非字符串即报错，提示加引号
        assertRejected(set(local(10), "label: 请假申请", "label: no"), "label");
    }

    @Test
    void loadFile_rejectsNonStringReadPathElement() {
        assertRejected(set(local(10), "  - " + LEAVE_PAGE_LIST, "  - 123"), "read-paths");
    }

    // ---- 红态：kind 条件键 ----

    @Test
    void loadFile_rejectsColumnOnlyWithFilterColumns() {
        List<String> lines = set(local(10), "kind: local", "kind: column_only");
        lines = without(without(lines, "entity-class: com.cloudai.system.entity.SysLeave"),
                "mapper-xml: SysLeaveMapper.xml");

        assertRejected(lines, "filter-columns");
    }

    @Test
    void loadFile_rejectsColumnOnlyWithEntityClass() {
        List<String> lines = set(local(10), "kind: local", "kind: column_only");
        lines = without(lines, "mapper-xml: SysLeaveMapper.xml");
        lines = withBlock(lines, "filter-columns", List.of());

        assertRejected(lines, "entity-class");
    }

    @Test
    void loadFile_rejectsLocalWithoutEntityClass() {
        assertRejected(without(local(10), "entity-class: com.cloudai.system.entity.SysLeave"), "entity-class");
    }

    @Test
    void loadFile_rejectsLocalWithoutVoClass() {
        assertRejected(without(local(10), "vo-class: com.cloudai.system.vo.SysLeaveVo"), "vo-class");
    }

    @Test
    void loadFile_rejectsColumnOnlyWithoutVoClass() {
        assertRejected(without(columnOnly(30), "vo-class: com.cloudai.system.vo.SysUserVo"), "vo-class");
    }

    @Test
    void loadFile_rejectsFilterColumnsWithoutMapperXml() {
        assertRejected(without(local(10), "mapper-xml: SysLeaveMapper.xml"), "mapper-xml");
    }

    // ---- 红态：清单内容 ----

    @Test
    void loadFile_rejectsEmptyColumns() {
        assertRejected(withBlock(local(10), "columns", List.of("columns: []")), "columns");
    }

    @Test
    void loadFile_rejectsDuplicateColumns() {
        assertRejected(withBlock(local(10), "columns", List.of("columns:", "  - title", "  - title")), "columns");
    }

    @Test
    void loadFile_rejectsNonStringColumn() {
        assertRejected(withBlock(local(10), "columns", List.of("columns:", "  - 123")), "columns");
    }

    @Test
    void loadFile_rejectsFilterColumnMissingField() {
        assertRejected(withBlock(local(10), "filter-columns",
                List.of("filter-columns:", "  - column: id", "    type: NUMBER", "    label: 单号")),
                "filter-columns", "field");
    }

    @Test
    void loadFile_rejectsFilterColumnMissingColumn() {
        assertRejected(withBlock(local(10), "filter-columns",
                List.of("filter-columns:", "  - field: id", "    type: NUMBER", "    label: 单号")),
                "filter-columns", "column");
    }

    @Test
    void loadFile_rejectsFilterColumnMissingType() {
        assertRejected(withBlock(local(10), "filter-columns",
                List.of("filter-columns:", "  - field: id", "    column: id", "    label: 单号")),
                "filter-columns", "type");
    }

    @Test
    void loadFile_rejectsFilterColumnMissingLabel() {
        assertRejected(withBlock(local(10), "filter-columns",
                List.of("filter-columns:", "  - field: id", "    column: id", "    type: NUMBER")),
                "filter-columns", "label");
    }

    @Test
    void loadFile_rejectsFilterColumnUnknownType() {
        assertRejected(set(local(10), "    type: NUMBER", "    type: BOOLEAN"), "filter-columns", "type");
    }

    @Test
    void loadFile_rejectsFilterColumnUnknownKey() {
        assertRejected(appended(local(10), "    extra: x"), "filter-columns", "extra");
    }

    @Test
    void loadFile_rejectsEmptyReadPaths() {
        assertRejected(withBlock(local(10), "read-paths", List.of("read-paths: []")), "read-paths");
    }

    @Test
    void loadFile_rejectsReadPathWithoutHash() {
        assertRejected(withBlock(local(10), "read-paths",
                List.of("read-paths:", "  - com.cloudai.system.service.LeaveManageService")), "read-paths");
    }

    @Test
    void loadFile_rejectsReadPathContainingSpace() {
        assertRejected(withBlock(local(10), "read-paths", List.of("read-paths:",
                "  - \"com.cloudai.system.service.LeaveManageService# pageList\"")), "read-paths");
    }

    @Test
    void loadFile_rejectsEmptyPageRoutes() {
        assertRejected(withBlock(local(10), "page-routes", List.of("page-routes: []")), "page-routes");
    }

    @Test
    void loadFile_rejectsPageRouteNotStartingWithSlash() {
        assertRejected(set(local(10), "  - /system/leave", "  - system/leave"), "page-routes");
    }

    @Test
    void loadFile_rejectsMapperXmlWithoutXmlSuffix() {
        assertRejected(set(local(10), "mapper-xml: SysLeaveMapper.xml", "mapper-xml: SysLeaveMapper"),
                "mapper-xml");
    }

    @Test
    void loadFile_rejectsMapperXmlWithPathSeparator() {
        assertRejected(set(local(10), "mapper-xml: SysLeaveMapper.xml",
                "mapper-xml: mapper/SysLeaveMapper.xml"), "mapper-xml");
    }

    // ---- 红态：跨文件冲突 ----

    @Test
    void loadDirectory_rejectsSameOrderInTwoFiles() {
        write("leave.yaml", local(10));
        write("user.yaml", columnOnly(10));

        assertThatThrownBy(() -> ResourceDeclarationLoader.loadDirectory(dir))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining("leave.yaml")
                .hasMessageContaining("user.yaml")
                .hasMessageContaining("order");
    }

    @Test
    void loadFromClasspath_rejectsSameResourceInTwoClasspathRoots() throws IOException {
        // 文件名必须等于资源标识，同一目录放不下两份同名文件——重复资源只可能来自 classpath 上的多个根
        Path rootA = dir.resolve("root-a");
        Path rootB = dir.resolve("root-b");
        writeUnder(rootA.resolve("dataperm"), "leave.yaml", local(10));
        writeUnder(rootB.resolve("dataperm"), "leave.yaml", local(20));

        try (URLClassLoader loader = new URLClassLoader(
                new URL[]{rootA.toUri().toURL(), rootB.toUri().toURL()}, null)) {
            Thread current = Thread.currentThread();
            ClassLoader original = current.getContextClassLoader();
            current.setContextClassLoader(loader);
            try {
                assertThatThrownBy(ResourceDeclarationLoader::loadFromClasspath)
                        .isInstanceOf(ResourceDeclarationException.class)
                        .hasMessageContaining("leave.yaml")
                        .hasMessageContaining("resource");
            } finally {
                current.setContextClassLoader(original);
            }
        }
    }

    @Test
    void loadDirectory_rejectsReadPathRegisteredToTwoResources() {
        write("leave.yaml", local(10));
        write("user.yaml", columnOnly(30, LEAVE_PAGE_LIST));

        assertThatThrownBy(() -> ResourceDeclarationLoader.loadDirectory(dir))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining("leave.yaml")
                .hasMessageContaining("user.yaml")
                .hasMessageContaining(LEAVE_PAGE_LIST);
    }

    // ---- 测试夹具与辅助 ----

    private void assertRejected(List<String> lines, String... expectedFragments) {
        Path file = write(lines);
        AbstractThrowableAssert<?, ?> assertion = assertThatThrownBy(() -> ResourceDeclarationLoader.loadFile(file))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining(FILE);
        for (String fragment : expectedFragments) {
            assertion = assertion.hasMessageContaining(fragment);
        }
    }

    /** 把测试资源 dataperm-sample/leave.yaml 复制成临时目录下的 leave.yaml（文件名须等于资源标识） */
    private Path copySampleToTemp() throws IOException {
        Path target = dir.resolve(FILE);
        try (InputStream in = getClass().getResourceAsStream("/dataperm-sample/leave.yaml")) {
            assertThat(in).as("测试资源 dataperm-sample/leave.yaml 必须存在").isNotNull();
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    private Path write(List<String> lines) {
        return writeUnder(dir, FILE, lines);
    }

    private Path write(String fileName, List<String> lines) {
        return writeUnder(dir, fileName, lines);
    }

    private Path writeUnder(Path root, String fileName, List<String> lines) {
        try {
            Files.createDirectories(root);
            Path file = root.resolve(fileName);
            Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 合法的本地资源声明（与测试资源同内容，按行组织便于逐键改坏） */
    private static List<String> local(Object order) {
        List<String> lines = new ArrayList<>(List.of(
                "resource: leave",
                "label: 请假申请",
                "service: cloud-system",
                "kind: local",
                "vo-class: com.cloudai.system.vo.SysLeaveVo",
                "entity-class: com.cloudai.system.entity.SysLeave",
                "mapper-xml: SysLeaveMapper.xml",
                "page-routes:",
                "  - /system/leave",
                "read-paths:",
                "  - " + LEAVE_PAGE_LIST,
                "  - com.cloudai.system.service.LeaveManageService#findById",
                "columns:",
                "  - title",
                "  - reason",
                "filter-columns:",
                "  - field: id",
                "    column: id",
                "    type: NUMBER",
                "    label: 单号"));
        lines.add(0, "order: " + order);
        return lines;
    }

    /** 合法的仅列级资源声明（user），可在受控读路径清单里追加一条 */
    private static List<String> columnOnly(int order, String... extraReadPaths) {
        List<String> lines = new ArrayList<>(List.of(
                "order: " + order,
                "resource: user",
                "label: 用户",
                "service: cloud-system",
                "kind: column_only",
                "vo-class: com.cloudai.system.vo.SysUserVo",
                "page-routes:",
                "  - /system/user",
                "read-paths:",
                "  - com.cloudai.system.service.SysUserManageService#pageList",
                "  - com.cloudai.system.service.SysUserManageService#findById"));
        for (String readPath : extraReadPaths) {
            lines.add("  - " + readPath);
        }
        lines.add("columns:");
        lines.add("  - mobile");
        lines.add("  - email");
        return lines;
    }

    /** 合法的跨服务资源声明（规则库所在服务持有的副本：无类名、无 mapper 文件） */
    private static List<String> remoteProviderCopy(int order) {
        return new ArrayList<>(List.of(
                "order: " + order,
                "resource: bpmn_approval",
                "label: 审批单",
                "service: cloud-bpmn",
                "kind: remote",
                "page-routes:",
                "  - /bpmn/approval",
                "read-paths:",
                "  - com.cloudai.bpmn.service.ApprovalQueryService#pageListMy",
                "columns:",
                "  - title",
                "filter-columns:",
                "  - field: id",
                "    column: id",
                "    type: NUMBER",
                "    label: 审批单号"));
    }

    /** 顶层追加一行 */
    private static List<String> appended(List<String> lines, String extraLine) {
        List<String> copy = new ArrayList<>(lines);
        copy.add(extraLine);
        return copy;
    }

    /** 把某一行原文换成另一行（改坏单个键值） */
    private static List<String> set(List<String> lines, String oldLine, String newLine) {
        List<String> copy = new ArrayList<>(lines);
        int idx = copy.indexOf(oldLine);
        assertThat(idx).as("夹具行必须存在: " + oldLine).isNotNegative();
        copy.set(idx, newLine);
        return copy;
    }

    /** 删掉命中原文的行；顶层键带缩进续行时续行一并删 */
    private static List<String> without(List<String> lines, String line) {
        List<String> copy = new ArrayList<>(lines);
        int idx = copy.indexOf(line);
        assertThat(idx).as("夹具行必须存在: " + line).isNotNegative();
        copy.remove(idx);
        if (!line.startsWith(" ")) {
            while (idx < copy.size() && copy.get(idx).startsWith(" ")) {
                copy.remove(idx);
            }
        }
        return copy;
    }

    /** 把顶层键 blockKey 的行连同缩进续行整体替换为给定行 */
    private static List<String> withBlock(List<String> lines, String blockKey, List<String> replacement) {
        List<String> copy = new ArrayList<>();
        boolean replaced = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (!replaced && line.startsWith(blockKey + ":")) {
                copy.addAll(replacement);
                replaced = true;
                while (i + 1 < lines.size() && lines.get(i + 1).startsWith(" ")) {
                    i++;
                }
                continue;
            }
            copy.add(line);
        }
        assertThat(replaced).as("夹具块必须存在: " + blockKey).isTrue();
        return copy;
    }
}
