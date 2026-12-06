package com.cloudai.common.dataperm;

import com.cloudai.common.dataperm.config.DataPermDeclarationAutoConfiguration;
import com.cloudai.common.dataperm.declaration.ResourceDeclaration;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationException;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationLoader;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationStartupCheck;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 启动校验 bean 单测：没有声明文件时静默返回；有声明且通过时打一行汇总；核对失败即抛异常且不打汇总；
 * 自动装配后 bean 存在、上下文可启动、应用名取自 Environment，用户自定义的同名 bean 可覆盖。
 */
@ExtendWith(OutputCaptureExtension.class)
class ResourceDeclarationStartupCheckTest {

    private static final String APP = "cloud-system";
    private static final String SUMMARY_PREFIX = "数据权限资源声明校验通过：";

    private static final String LEAVE_YAML = """
            order: 10
            resource: leave
            label: 请假申请
            service: cloud-system
            kind: local
            vo-class: com.cloudai.common.dataperm.DeclarationSampleVo
            entity-class: com.cloudai.common.dataperm.DeclarationSampleEntity
            mapper-xml: SampleMapper.xml
            page-routes:
              - /system/leave
            read-paths:
              - com.cloudai.common.dataperm.DeclarationSampleService#pageList
              - com.cloudai.common.dataperm.DeclarationSampleService#findById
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
            """;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DataPermDeclarationAutoConfiguration.class));

    @TempDir
    private Path dir;

    // ---- afterPropertiesSet ----

    @Test
    void afterPropertiesSet_withoutDeclarations_isSilent(CapturedOutput output) {
        assertThatCode(() -> new ResourceDeclarationStartupCheck(APP, List::of).afterPropertiesSet())
                .doesNotThrowAnyException();

        assertThat(output).doesNotContain(SUMMARY_PREFIX);
    }

    @Test
    void afterPropertiesSet_withValidDeclarations_logsOneSummaryLine(CapturedOutput output) throws IOException {
        ResourceDeclaration leave = loadLeave(LEAVE_YAML);

        new ResourceDeclarationStartupCheck(APP, () -> List.of(leave)).afterPropertiesSet();

        assertThat(output).contains(SUMMARY_PREFIX + "资源 1 个（本地 1 / 跨服务 0 / 仅列级 0），可配列 2 个，"
                + "可过滤列 5 个，受控读路径 2 条；检查项：文件结构、归属、类与字段、读路径标注");
    }

    @Test
    void afterPropertiesSet_withInvalidDeclaration_failsWithoutSummaryLine(CapturedOutput output) throws IOException {
        ResourceDeclaration broken = loadLeave("broken", LEAVE_YAML.replace(
                "vo-class: com.cloudai.common.dataperm.DeclarationSampleVo", "vo-class: com.cloudai.common.dataperm.MissingVo"));

        assertThatThrownBy(() -> new ResourceDeclarationStartupCheck(APP, () -> List.of(broken)).afterPropertiesSet())
                .isInstanceOf(ResourceDeclarationException.class)
                .hasMessageContaining("leave.yaml")
                .hasMessageContaining("vo-class");

        assertThat(output).doesNotContain(SUMMARY_PREFIX);
    }

    @Test
    void classpathConstructor_withoutDeclarationFiles_isNoOp(CapturedOutput output) {
        // 测试 classpath 上没有 dataperm/ 目录：等同没有数据权限资源的服务
        assertThatCode(() -> new ResourceDeclarationStartupCheck(APP).afterPropertiesSet())
                .doesNotThrowAnyException();

        assertThat(output).doesNotContain(SUMMARY_PREFIX);
    }

    // ---- 自动装配 ----

    @Test
    void autoConfiguration_registersBeanInNonWebContext() {
        runner.withPropertyValues("spring.application.name=cloud-sso")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ResourceDeclarationStartupCheck.class);
                });
    }

    @Test
    void autoConfiguration_backsOffWhenUserDefinesOwnBean() {
        runner.withPropertyValues("spring.application.name=cloud-sso")
                .withBean(ResourceDeclarationStartupCheck.class, () -> new ResourceDeclarationStartupCheck("mine", List::of))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ResourceDeclarationStartupCheck.class);
                });
    }

    @Test
    void autoConfiguration_readsApplicationNameFromEnvironment(CapturedOutput output) throws Exception {
        // 临时 classpath 根下放一份 dataperm/leave.yaml（service 为 cloud-system）：应用名与之一致才算持有方
        Path root = Files.createDirectories(dir.resolve("root"));
        Files.createDirectories(root.resolve("dataperm"));
        Files.writeString(root.resolve("dataperm/leave.yaml"), LEAVE_YAML, StandardCharsets.UTF_8);

        Thread current = Thread.currentThread();
        ClassLoader original = current.getContextClassLoader();
        // 父加载器保持为原 TCCL：上下文仍要能加载自动配置类，只是多一个声明文件所在的根
        try (URLClassLoader loader = new URLClassLoader(new URL[]{root.toUri().toURL()}, original)) {
            current.setContextClassLoader(loader);
            try {
                runner.withPropertyValues("spring.application.name=" + APP)
                        .run(context -> assertThat(context).hasNotFailed());
                assertThat(output).contains(SUMMARY_PREFIX + "资源 1 个");

                // 应用名对不上：这份文件被当成对方资源的副本，而它带着本地种类与类名，启动失败
                runner.withPropertyValues("spring.application.name=cloud-other").run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .isInstanceOf(ResourceDeclarationException.class)
                            .hasMessageContaining("leave.yaml")
                            .hasMessageContaining("cloud-other")
                            .hasMessageContaining("kind");
                });
            } finally {
                current.setContextClassLoader(original);
            }
        }
    }

    private ResourceDeclaration loadLeave(String yaml) throws IOException {
        return loadLeave("valid", yaml);
    }

    private ResourceDeclaration loadLeave(String subDirectory, String yaml) throws IOException {
        Path file = dir.resolve(subDirectory).resolve("leave.yaml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        return ResourceDeclarationLoader.loadFile(file);
    }
}
