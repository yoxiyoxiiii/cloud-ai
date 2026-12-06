package com.cloudai.common.dataperm;

import com.cloudai.common.dataperm.declaration.ResourceDeclaration;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationCrossChecks;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationException;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 构建期交叉核对单测：可过滤列与 mapper XML 谓词分支、两份声明文件的共有部分比对、页面路由与前端路由注册表。
 * 声明对象经加载器从 YAML 文本解析得到（加载器自身另有单测），这里只关心三个核对方法的行为。
 */
class ResourceDeclarationCrossChecksTest {

    private static final String CONSUMER_YAML = """
            order: 20
            resource: bpmn_approval
            label: 审批单
            service: cloud-bpmn
            kind: remote
            vo-class: com.cloudai.common.dataperm.DeclarationSampleVo
            entity-class: com.cloudai.common.dataperm.DeclarationSampleEntity
            mapper-xml: SampleMapper.xml
            page-routes:
              - /bpmn/approval
            read-paths:
              - com.cloudai.common.dataperm.DeclarationSampleService#pageMine
              - com.cloudai.common.dataperm.DeclarationSampleService#findApproval
            columns:
              - title
            filter-columns:
              - field: id
                column: id
                type: NUMBER
                label: 单号
              - field: title
                column: title
                type: STRING
                label: 标题
            """;

    private static final String FULL_MAPPER_XML = """
            <select id="pageList" resultType="x">
              SELECT * FROM bpmn_approval
              <where>
                <choose>
                  <when test="p.field == 'id'">AND id = #{p.value}</when>
                  <when test="p.field=='title'">AND title LIKE #{p.value}</when>
                  <otherwise>AND 1 = 0</otherwise>
                </choose>
              </where>
            </select>
            """;

    private static final String ROUTE_REGISTRY = """
            const routes = {
              '/system/leave': LeaveManageView,
                    '/bpmn/approval': ApprovalListView,
              // '/system/legacy': LegacyView,
              path: '/login',
              '/system/user': UserManageView,
            };
            """;

    private static final String COLUMN_ONLY_YAML = """
            order: 30
            resource: user
            label: 用户
            service: cloud-system
            kind: column_only
            vo-class: com.cloudai.common.dataperm.DeclarationSampleVo
            page-routes:
              - /system/user
            read-paths:
              - com.cloudai.common.dataperm.DeclarationSampleService#pageUsers
              - com.cloudai.common.dataperm.DeclarationSampleService#findUser
            columns:
              - title
              - reason
            """;

    @TempDir
    private Path dir;

    // ---- 可过滤列与 SQL 分支 ----

    @Test
    void listMissingFilterBranches_allBranchesPresent_returnsEmpty() throws IOException {
        assertThat(ResourceDeclarationCrossChecks.listMissingFilterBranches(consumerCopy(), FULL_MAPPER_XML))
                .isEmpty();
    }

    @Test
    void listMissingFilterBranches_missingOneBranch_returnsThatField() throws IOException {
        String withoutTitle = FULL_MAPPER_XML.replaceAll("(?s)<when test=\"p\\.field=='title'\">.*?</when>", "");

        assertThat(ResourceDeclarationCrossChecks.listMissingFilterBranches(consumerCopy(), withoutTitle))
                .containsExactly("title");
    }

    @Test
    void listMissingFilterBranches_matchesFieldNameExactly() throws IOException {
        // 另一个字段的分支不能冒充：titleX 的分支不算 title 有分支
        String similarOnly = FULL_MAPPER_XML.replace("p.field=='title'", "p.field=='titleX'");

        assertThat(ResourceDeclarationCrossChecks.listMissingFilterBranches(consumerCopy(), similarOnly))
                .containsExactly("title");
    }

    @Test
    void listMissingFilterBranches_noFilterColumns_returnsEmpty() throws IOException {
        ResourceDeclaration declaration = load("user", "user.yaml", COLUMN_ONLY_YAML);

        assertThat(ResourceDeclarationCrossChecks.listMissingFilterBranches(declaration, ""))
                .isEmpty();
    }

    // ---- 两份声明文件比对 ----

    @Test
    void assertSharedSectionEquals_onlyClassKeysDiffer_passes() throws IOException {
        assertThatCode(() -> ResourceDeclarationCrossChecks.assertSharedSectionEquals(providerCopy(), consumerCopy()))
                .doesNotThrowAnyException();
    }

    @Test
    void assertSharedSectionEquals_sharedKeyDiffers_listsThatKey() throws IOException {
        Map<String, String[]> edits = new LinkedHashMap<>();
        edits.put("order", new String[]{"order: 20", "order: 21"});
        edits.put("label", new String[]{"label: 审批单", "label: 审批"});
        edits.put("service", new String[]{"service: cloud-bpmn", "service: cloud-task"});
        edits.put("kind", new String[]{"kind: remote", "kind: local"});
        edits.put("columns", new String[]{"  - title\n", "  - reason\n"});
        edits.put("filter-columns", new String[]{"label: 标题", "label: 标题X"});
        edits.put("page-routes", new String[]{"- /bpmn/approval", "- /bpmn/approvalX"});
        edits.put("read-paths", new String[]{"#pageMine", "#pageUsers"});
        for (Map.Entry<String, String[]> edit : edits.entrySet()) {
            ResourceDeclaration changed = load("consumer", "bpmn_approval.yaml",
                    CONSUMER_YAML.replace(edit.getValue()[0], edit.getValue()[1]));

            assertThatThrownBy(() -> ResourceDeclarationCrossChecks.assertSharedSectionEquals(providerCopy(), changed))
                    .as("共有键 %s 不同必须报出", edit.getKey())
                    .isInstanceOf(ResourceDeclarationException.class)
                    .hasMessageContaining("bpmn_approval.yaml")
                    .hasMessageContaining(edit.getKey());
        }
    }

    @Test
    void assertSharedSectionEquals_resourceDiffers_isReported() throws IOException {
        // 改资源标识必须连文件名一起改，否则加载器先报不一致
        ResourceDeclaration renamed = load("renamed", "bpmn_approval_v2.yaml",
                CONSUMER_YAML.replace("resource: bpmn_approval", "resource: bpmn_approval_v2"));

        assertThatThrownBy(() -> ResourceDeclarationCrossChecks.assertSharedSectionEquals(providerCopy(), renamed))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining("resource");
    }

    @Test
    void assertSharedSectionEquals_severalKeysDiffer_listsAllOfThem() throws IOException {
        ResourceDeclaration changed = load("consumer", "bpmn_approval.yaml",
                CONSUMER_YAML.replace("label: 审批单", "label: 审批").replace("- /bpmn/approval", "- /bpmn/approvalX"));

        assertThatThrownBy(() -> ResourceDeclarationCrossChecks.assertSharedSectionEquals(providerCopy(), changed))
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining("label")
                .hasMessageContaining("page-routes")
                .hasMessageNotContaining("order");
    }

    // ---- 页面路由与前端路由注册表 ----

    @Test
    void listUnregisteredPageRoutes_allRegistered_returnsEmpty() throws IOException {
        List<ResourceDeclaration> declarations = List.of(providerCopy(), consumerCopy(),
                load("user", "user.yaml", COLUMN_ONLY_YAML));

        assertThat(ResourceDeclarationCrossChecks.listUnregisteredPageRoutes(declarations, ROUTE_REGISTRY))
                .isEmpty();
    }

    @Test
    void listUnregisteredPageRoutes_returnsMissingRoutesOnceEach() throws IOException {
        ResourceDeclaration changed = load("changed", "bpmn_approval.yaml",
                CONSUMER_YAML.replace("- /bpmn/approval", "- /bpmn/approvalX"));
        ResourceDeclaration legacy = load("legacy", "legacy.yaml", COLUMN_ONLY_YAML
                .replace("resource: user", "resource: legacy").replace("- /system/user", "- /system/legacy")
                .replace("order: 30", "order: 40"));
        List<ResourceDeclaration> declarations = List.of(changed, changed, legacy);

        // /system/legacy 在注册表里只出现在注释行，不算登记
        assertThat(ResourceDeclarationCrossChecks.listUnregisteredPageRoutes(declarations, ROUTE_REGISTRY))
                .containsExactly("/bpmn/approvalX", "/system/legacy");
    }

    // ---- 夹具 ----

    /** 规则库所在服务持有的副本：去掉三个类名键 */
    private ResourceDeclaration providerCopy() throws IOException {
        String withoutClassKeys = CONSUMER_YAML
                .replace("vo-class: com.cloudai.common.dataperm.DeclarationSampleVo\n", "")
                .replace("entity-class: com.cloudai.common.dataperm.DeclarationSampleEntity\n", "")
                .replace("mapper-xml: SampleMapper.xml\n", "");
        return load("provider", "bpmn_approval.yaml", withoutClassKeys);
    }

    private ResourceDeclaration consumerCopy() throws IOException {
        return load("consumer", "bpmn_approval.yaml", CONSUMER_YAML);
    }

    /** 把 YAML 文本写进临时目录的子目录后用加载器解析（子目录隔开同名文件） */
    private ResourceDeclaration load(String subDirectory, String fileName, String yaml) throws IOException {
        Path folder = Files.createDirectories(dir.resolve(subDirectory));
        Path file = folder.resolve(fileName);
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        return ResourceDeclarationLoader.loadFile(file);
    }
}
