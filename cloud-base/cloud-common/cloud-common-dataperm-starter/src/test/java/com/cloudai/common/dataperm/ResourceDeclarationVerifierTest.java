package com.cloudai.common.dataperm;

import com.cloudai.common.dataperm.declaration.DeclarationKindEnum;
import com.cloudai.common.dataperm.declaration.ResourceDeclaration;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationException;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationVerifier;
import com.cloudai.common.dataperm.declaration.VerificationSummary;
import com.cloudai.common.dataperm.domain.FilterColumn;
import com.cloudai.common.dataperm.domain.FilterColumnTypeEnum;
import org.assertj.core.api.AbstractThrowableAssert;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 声明校验器单测：绿态——持有方三种资源种类各通过一次、对方资源的副本不做类与读路径核对、汇总七项计数与汇总行文本；
 * 红态——归属、类与字段、读路径标注逐条，每个用例只改坏一处，断言异常类型且消息含文件名与出错位置。
 */
class ResourceDeclarationVerifierTest {

    private static final String APP = "cloud-system";
    private static final String OTHER_APP = "cloud-bpmn";
    private static final String FILE = "leave.yaml";

    private static final String SERVICE = "com.cloudai.common.dataperm.DeclarationSampleService";
    private static final String VO = "com.cloudai.common.dataperm.DeclarationSampleVo";
    private static final String ENTITY = "com.cloudai.common.dataperm.DeclarationSampleEntity";
    private static final String PAGE_LIST = SERVICE + "#pageList";
    private static final String FIND_BY_ID = SERVICE + "#findById";

    /** 每个资源对应的受控读路径（样例 Service 里带该资源标注的方法） */
    private static final Map<String, List<String>> READ_PATHS = Map.of(
            "leave", List.of(PAGE_LIST, FIND_BY_ID),
            "bpmn_approval", List.of(SERVICE + "#pageMine", SERVICE + "#findApproval"),
            "user", List.of(SERVICE + "#pageUsers", SERVICE + "#findUser"));

    private static final List<FilterColumn> FILTER_COLUMNS = List.of(
            new FilterColumn("id", "id", FilterColumnTypeEnum.NUMBER, "单号", null),
            new FilterColumn("leaveType", "leave_type", FilterColumnTypeEnum.NUMBER, "请假类型", null),
            new FilterColumn("startDate", "start_date", FilterColumnTypeEnum.DATE, "开始日期", null),
            new FilterColumn("endDate", "end_date", FilterColumnTypeEnum.DATE, "结束日期", null),
            new FilterColumn("title", "title", FilterColumnTypeEnum.STRING, "标题", null));

    // ---- 绿态 ----

    @Test
    void verifyStartup_holderLocal_passes() {
        ResourceDeclaration holder = new Sample().kind(DeclarationKindEnum.LOCAL).build();

        assertThatCode(() -> ResourceDeclarationVerifier.verifyStartup(List.of(holder), APP))
                .doesNotThrowAnyException();
    }

    @Test
    void verifyStartup_holderRemote_passes() {
        // 跨服务资源在规则库所在服务之外也有一份持有方副本：service 等于本服务应用名、带类名，照常核对
        ResourceDeclaration holder = new Sample().kind(DeclarationKindEnum.REMOTE)
                .fileName("bpmn_approval.yaml").resource("bpmn_approval").service(OTHER_APP).build();

        assertThatCode(() -> ResourceDeclarationVerifier.verifyStartup(List.of(holder), OTHER_APP))
                .doesNotThrowAnyException();
    }

    @Test
    void verifyStartup_holderColumnOnly_passes() {
        ResourceDeclaration holder = new Sample().kind(DeclarationKindEnum.COLUMN_ONLY)
                .fileName("user.yaml").resource("user").build();

        assertThatCode(() -> ResourceDeclarationVerifier.verifyStartup(List.of(holder), APP))
                .doesNotThrowAnyException();
    }

    @Test
    void verifyStartup_countsAllSevenItems() {
        List<ResourceDeclaration> declarations = List.of(
                new Sample().kind(DeclarationKindEnum.LOCAL).build(),
                new Sample().kind(DeclarationKindEnum.REMOTE).fileName("bpmn_approval.yaml")
                        .resource("bpmn_approval").build(),
                new Sample().kind(DeclarationKindEnum.COLUMN_ONLY).fileName("user.yaml").resource("user").build());

        VerificationSummary summary = ResourceDeclarationVerifier.verifyStartup(declarations, APP);

        assertThat(summary.resourceCount()).isEqualTo(3);
        assertThat(summary.localCount()).isEqualTo(1);
        assertThat(summary.remoteCount()).isEqualTo(1);
        assertThat(summary.columnOnlyCount()).isEqualTo(1);
        assertThat(summary.configurableColumnCount()).isEqualTo(6);
        assertThat(summary.filterColumnCount()).isEqualTo(10);
        assertThat(summary.readPathCount()).isEqualTo(6);
    }

    @Test
    void verifyStartup_providerCopyOfRemoteResource_passesWithoutClassChecks() {
        // service 不是本服务：对方的类在这里不可见，只做归属核对，不做类与读路径核对
        ResourceDeclaration copy = copy().build();

        assertThatCode(() -> ResourceDeclarationVerifier.verifyStartup(List.of(copy), APP))
                .doesNotThrowAnyException();
    }

    @Test
    void verifyStartup_emptyList_returnsZeroSummary() {
        VerificationSummary summary = ResourceDeclarationVerifier.verifyStartup(List.of(), APP);

        assertThat(summary.resourceCount()).isZero();
        assertThat(summary.localCount()).isZero();
        assertThat(summary.remoteCount()).isZero();
        assertThat(summary.columnOnlyCount()).isZero();
        assertThat(summary.configurableColumnCount()).isZero();
        assertThat(summary.filterColumnCount()).isZero();
        assertThat(summary.readPathCount()).isZero();
    }

    @Test
    void logLine_matchesSpecifiedFormat() {
        List<ResourceDeclaration> declarations = List.of(
                new Sample().kind(DeclarationKindEnum.LOCAL).build(),
                copy().filterColumns(FILTER_COLUMNS.toArray(new FilterColumn[0]))
                        .readPaths("com.cloudai.bpmn.service.ApprovalQueryService#pageListMy",
                                "com.cloudai.bpmn.service.ApprovalQueryService#findById",
                                "com.cloudai.bpmn.service.ApprovalQueryService#findDiagram").build(),
                new Sample().kind(DeclarationKindEnum.COLUMN_ONLY).fileName("user.yaml").resource("user").build());

        String line = ResourceDeclarationVerifier.verifyStartup(declarations, APP).logLine();

        assertThat(line).isEqualTo("数据权限资源声明校验通过：资源 3 个（本地 1 / 跨服务 1 / 仅列级 1），"
                + "可配列 5 个，可过滤列 10 个，受控读路径 7 条；检查项：文件结构、归属、类与字段、读路径标注");
    }

    // ---- 红态：归属 ----

    @Test
    void verifyStartup_rejectsCopyCarryingVoClass() {
        assertRejectedByStartup(copy().voClass(VO).build(), "vo-class");
    }

    @Test
    void verifyStartup_rejectsCopyCarryingEntityClass() {
        assertRejectedByStartup(copy().entityClass(ENTITY).build(), "entity-class");
    }

    @Test
    void verifyStartup_rejectsCopyCarryingMapperXml() {
        assertRejectedByStartup(copy().mapperXml("SampleMapper.xml").build(), "mapper-xml");
    }

    @Test
    void verifyStartup_rejectsCopyWhoseKindIsNotRemote() {
        assertRejectedByStartup(copy().kind(DeclarationKindEnum.LOCAL).build(), "kind");
    }

    @Test
    void verifyStartup_rejectsHolderWithoutVoClass() {
        assertRejectedByStartup(new Sample().voClass(null).build(), "vo-class");
    }

    @Test
    void verifyStartup_rejectsHolderLocalWithoutEntityClass() {
        assertRejectedByStartup(new Sample().entityClass(null).build(), "entity-class");
    }

    @Test
    void verifyStartup_rejectsBlankApplicationNameWhenDeclarationsExist() {
        for (String blank : List.of("", "  ")) {
            assertThatThrownBy(() -> ResourceDeclarationVerifier.verifyStartup(List.of(new Sample().build()), blank))
                    .isInstanceOf(ResourceDeclarationException.class)
                    .hasMessageContaining("spring.application.name");
        }
    }

    // ---- 红态：类与字段 ----

    @Test
    void verifyClassMembers_rejectsMissingClass() {
        assertRejectedByClassMembers(new Sample().voClass("com.cloudai.common.dataperm.NoSuchVo").build(),
                "vo-class", "com.cloudai.common.dataperm.NoSuchVo");
    }

    @Test
    void verifyClassMembers_rejectsColumnNotVoField() {
        assertRejectedByClassMembers(new Sample().columns("title", "ghost").build(), "columns", "ghost");
    }

    @Test
    void verifyClassMembers_rejectsColumnNotString() {
        assertRejectedByClassMembers(new Sample().columns("id").build(), "columns", "id", "String");
    }

    @Test
    void verifyClassMembers_rejectsVoWithoutAnnotation() {
        // 实体没有 @DataPermVo，当 VO 用必须被拦
        assertRejectedByClassMembers(new Sample().voClass(ENTITY).build(), "columns", "@DataPermVo");
    }

    @Test
    void verifyClassMembers_rejectsFilterColumnNotEntityField() {
        assertRejectedByClassMembers(new Sample().filterColumns(
                new FilterColumn("ghost", "ghost", FilterColumnTypeEnum.STRING, "幽灵列", null)).build(),
                "filter-columns", "ghost");
    }

    @Test
    void verifyClassMembers_rejectsFilterColumnTypeMismatch() {
        assertRejectedByClassMembers(new Sample().filterColumns(
                new FilterColumn("title", "title", FilterColumnTypeEnum.NUMBER, "标题", null)).build(),
                "filter-columns", "title", "不匹配");
    }

    @Test
    void verifyClassMembers_acceptsFilterColumnDeclaredInParentClass() {
        ResourceDeclaration declaration = new Sample().filterColumns(
                new FilterColumn("id", "id", FilterColumnTypeEnum.NUMBER, "主键（声明在父类）", null)).build();

        assertThatCode(() -> ResourceDeclarationVerifier.verifyClassMembers(declaration))
                .doesNotThrowAnyException();
    }

    @Test
    void verifyClassMembers_wrapsAssertionWithFileNameAndKeepsCause() {
        ResourceDeclaration declaration = new Sample().columns("ghost").build();

        assertThatThrownBy(() -> ResourceDeclarationVerifier.verifyClassMembers(declaration))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageStartingWith("数据权限资源声明文件 " + FILE + "：columns")
                .hasCauseInstanceOf(IllegalStateException.class);
    }

    // ---- 红态：读路径 ----

    @Test
    void verifyReadPath_rejectsMissingClass() {
        assertReadPathRejected("com.cloudai.common.dataperm.NoSuchService#pageList", "NoSuchService");
    }

    @Test
    void verifyReadPath_rejectsMissingMethod() {
        assertReadPathRejected(SERVICE + "#noSuchMethod", "#noSuchMethod");
    }

    @Test
    void verifyReadPath_rejectsMethodWithoutAnnotation() {
        assertReadPathRejected(SERVICE + "#listAll", "#listAll", "@DataPermEvaluate");
    }

    @Test
    void verifyReadPath_rejectsAnnotatedWithDifferentResource() {
        assertReadPathRejected(SERVICE + "#pageMine", "#pageMine", "bpmn_approval", "leave");
    }

    @Test
    void verifyReadPath_rejectsWrongFormat() {
        assertReadPathRejected("com.cloudai.common.dataperm.DeclarationSampleService", "类全名#方法名");
    }

    @Test
    void verifyReadPath_acceptsOverloadFamilyWithOneAnnotatedMethod() {
        // export 有两个重载，其中一个带标注且资源一致即通过
        assertThatCode(() -> ResourceDeclarationVerifier.verifyReadPath(SERVICE + "#export", "leave"))
                .doesNotThrowAnyException();
    }

    @Test
    void verifyStartup_rejectsUnannotatedReadPath_withFilePrefix() {
        ResourceDeclaration holder = new Sample().readPaths(PAGE_LIST, SERVICE + "#listAll").build();

        assertThatThrownBy(() -> ResourceDeclarationVerifier.verifyStartup(List.of(holder), APP))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining(FILE)
                .hasMessageContaining("read-paths")
                .hasMessageContaining("#listAll")
                .hasCauseInstanceOf(ResourceDeclarationException.class);
    }

    // ---- 辅助与夹具 ----

    private static void assertRejectedByStartup(ResourceDeclaration declaration, String... expectedFragments) {
        AbstractThrowableAssert<?, ?> assertion = assertThatThrownBy(
                () -> ResourceDeclarationVerifier.verifyStartup(List.of(declaration), APP))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining(declaration.fileName());
        for (String fragment : expectedFragments) {
            assertion = assertion.hasMessageContaining(fragment);
        }
    }

    private static void assertRejectedByClassMembers(ResourceDeclaration declaration, String... expectedFragments) {
        AbstractThrowableAssert<?, ?> assertion = assertThatThrownBy(
                () -> ResourceDeclarationVerifier.verifyClassMembers(declaration))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining(declaration.fileName());
        for (String fragment : expectedFragments) {
            assertion = assertion.hasMessageContaining(fragment);
        }
    }

    private static void assertReadPathRejected(String readPath, String... expectedFragments) {
        AbstractThrowableAssert<?, ?> assertion = assertThatThrownBy(
                () -> ResourceDeclarationVerifier.verifyReadPath(readPath, "leave"))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining(readPath);
        for (String fragment : expectedFragments) {
            assertion = assertion.hasMessageContaining(fragment);
        }
    }

    /** 对方资源的副本（规则库所在服务持有）：跨服务、不带任何类名与 mapper 文件 */
    private static Sample copy() {
        return new Sample().kind(DeclarationKindEnum.REMOTE).fileName("bpmn_approval.yaml")
                .resource("bpmn_approval").service(OTHER_APP).voClass(null).entityClass(null).mapperXml(null)
                .columns("title").readPaths("com.cloudai.bpmn.service.ApprovalQueryService#pageListMy");
    }

    /** 一份合法的本地持有方声明，各字段可单独改坏；仅列级种类自动去掉实体类、mapper 文件与可过滤列 */
    private static final class Sample {

        private String fileName = FILE;
        private String resource = "leave";
        private DeclarationKindEnum kind = DeclarationKindEnum.LOCAL;
        private String service = APP;
        private String voClass = VO;
        private String entityClass = ENTITY;
        private String mapperXml = "SampleMapper.xml";
        private List<String> columns = List.of("title", "reason");
        private List<FilterColumn> filterColumns = FILTER_COLUMNS;
        private List<String> readPaths = READ_PATHS.get("leave");

        Sample fileName(String value) {
            this.fileName = value;
            return this;
        }

        /** 换资源标识时受控读路径一起换成样例 Service 里带该资源标注的方法 */
        Sample resource(String value) {
            this.resource = value;
            this.readPaths = READ_PATHS.getOrDefault(value, readPaths);
            return this;
        }

        Sample kind(DeclarationKindEnum value) {
            this.kind = value;
            return this;
        }

        Sample service(String value) {
            this.service = value;
            return this;
        }

        Sample voClass(String value) {
            this.voClass = value;
            return this;
        }

        Sample entityClass(String value) {
            this.entityClass = value;
            return this;
        }

        Sample mapperXml(String value) {
            this.mapperXml = value;
            return this;
        }

        Sample columns(String... values) {
            this.columns = Arrays.asList(values);
            return this;
        }

        Sample filterColumns(FilterColumn... values) {
            this.filterColumns = Arrays.asList(values);
            return this;
        }

        Sample readPaths(String... values) {
            this.readPaths = Arrays.asList(values);
            return this;
        }

        ResourceDeclaration build() {
            boolean columnOnly = kind == DeclarationKindEnum.COLUMN_ONLY;
            return new ResourceDeclaration(fileName, 10, resource, "样例", service, kind, voClass,
                    columnOnly ? null : entityClass, columns, columnOnly ? List.of() : filterColumns,
                    columnOnly ? null : mapperXml, List.of("/system/" + resource), readPaths);
        }
    }
}
