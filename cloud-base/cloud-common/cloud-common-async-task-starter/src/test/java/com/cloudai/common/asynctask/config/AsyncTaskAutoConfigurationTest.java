package com.cloudai.common.asynctask.config;

import com.cloudai.common.asynctask.controller.AsyncTaskController;
import com.cloudai.common.asynctask.engine.AsyncTaskEngine;
import com.cloudai.common.asynctask.engine.AsyncTaskSweeper;
import com.cloudai.common.asynctask.engine.PollingLoop;
import com.cloudai.common.asynctask.engine.SweepLoop;
import com.cloudai.common.asynctask.engine.TaskHandlerRegistry;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.cloudai.common.asynctask.service.AsyncTaskManageService;
import com.cloudai.common.asynctask.service.AsyncTaskQueryService;
import com.cloudai.common.asynctask.service.AsyncTaskSubmitService;
import com.cloudai.common.asynctask.spi.AsyncTaskSubmitter;
import com.cloudai.common.asynctask.support.H2ContextRunner;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 组件自动装配测试：开关默认关 → 零装配；开启 → 配置/身份/mapper（接口注册 + jar 内 XML 语句绑定）
 * 与引擎、轮询、清扫、提交器、管理面控制器齐全。测试数据源用内存库，表结构由 {@link H2TaskSchema} 在刷新期建好。
 */
class AsyncTaskAutoConfigurationTest {

    /** XML 语句全量清单（与 MapperXmlBindingTest 的接口绑定清单同源维护） */
    static final String[] STATEMENTS = {
            "findById", "pageList", "findByTypeBiz", "save", "listQueuedIds", "claimTasks", "listClaimed",
            "updateProgress", "updateTerminal", "cancelQueued", "flagCancelRunning", "retryTask",
            "requeueFailed", "requeueOwnRunning", "listOwnTimedOutIds", "listZombieRunning",
            "deleteTerminalBefore", "countGroupByStatus"};

    private final ApplicationContextRunner runner = H2ContextRunner.runner("asynctask-autowire");

    @Test
    void disabledByDefault_zeroComponentBeans() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(AsyncTaskProperties.class);
            assertThat(context).doesNotHaveBean(ExecutorIdentity.class);
            assertThat(context).doesNotHaveBean(AsyncTaskMapper.class);
            assertThat(context).doesNotHaveBean(AsyncTaskEngine.class);
            assertThat(context).doesNotHaveBean(AsyncTaskSubmitter.class);
            assertThat(context).doesNotHaveBean(AsyncTaskController.class);
        });
    }

    @Test
    void enabled_registersMapperAndBindsXmlStatements() {
        runner.withPropertyValues("cloud.common.async-task.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(AsyncTaskMapper.class);
            SqlSessionFactory factory = context.getBean(SqlSessionFactory.class);
            String namespace = AsyncTaskMapper.class.getName() + ".";
            for (String statement : STATEMENTS) {
                assertThat(factory.getConfiguration().hasStatement(namespace + statement))
                        .as("XML 语句未绑定: " + statement).isTrue();
            }
            assertThat(factory.getConfiguration().hasStatement(namespace + "requeueRunning"))
                    .as("全表 requeueRunning 已被只动本机行的 requeueOwnRunning 取代").isFalse();
        });
    }

    @Test
    void enabled_registersPropertiesAndIdentity() {
        runner.withPropertyValues(
                        "cloud.common.async-task.enabled=true",
                        "server.port=9202",
                        "cloud.common.async-task.poll-interval-ms=250",
                        "cloud.common.async-task.sweep-interval-ms=0",
                        "cloud.common.async-task.zombie-grace-seconds=60",
                        "cloud.common.async-task.retention-days=7",
                        "cloud.common.async-task.progress-throttle-ms=100",
                        "cloud.common.async-task.shutdown-wait-seconds=5",
                        "cloud.common.async-task.executor.concurrency=2")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AsyncTaskProperties properties = context.getBean(AsyncTaskProperties.class);
                    assertThat(properties.getExecutorId()).isNull();
                    assertThat(properties.getPollIntervalMs()).isEqualTo(250L);
                    assertThat(properties.getSweepIntervalMs()).isZero();
                    assertThat(properties.getZombieGraceSeconds()).isEqualTo(60);
                    assertThat(properties.getRetentionDays()).isEqualTo(7);
                    assertThat(properties.getProgressThrottleMs()).isEqualTo(100L);
                    assertThat(properties.getShutdownWaitSeconds()).isEqualTo(5);
                    assertThat(properties.getExecutor().getConcurrency()).isEqualTo(2);

                    ExecutorIdentity identity = context.getBean(ExecutorIdentity.class);
                    assertThat(identity.getId()).endsWith(":9202");
                });
    }

    @Test
    void identity_configuredValueOverridesHostAndPort() {
        runner.withPropertyValues(
                        "cloud.common.async-task.enabled=true",
                        "server.port=9202",
                        "cloud.common.async-task.executor-id=node-a")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ExecutorIdentity.class).getId()).isEqualTo("node-a");
                });
    }

    /** 没有 server.port 属性的上下文（非 web 测试环境、未显式配端口）不得抛异常 */
    @Test
    void identity_withoutServerPort_doesNotFail() {
        runner.withPropertyValues("cloud.common.async-task.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            String id = context.getBean(ExecutorIdentity.class).getId();
            assertThat(id).contains(":").doesNotStartWith(":");
        });
    }

    /** 开启后引擎 / 轮询 / 清扫 / 提交器 / 管理面控制器齐全，且无任何 handler 的宿主也能启动（注册表为空不报错）；
     *  实现类 AsyncTaskSubmitService 就是 AsyncTaskSubmitter SPI 的唯一实现 */
    @Test
    void enabled_registersEngineLoopsServicesAndController() {
        runner.withPropertyValues("cloud.common.async-task.enabled=true", "cloud.common.async-task.sweep-interval-ms=0")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(TaskHandlerRegistry.class);
                    assertThat(context).hasSingleBean(AsyncTaskEngine.class);
                    assertThat(context).hasSingleBean(AsyncTaskSweeper.class);
                    assertThat(context).hasSingleBean(PollingLoop.class);
                    assertThat(context).hasSingleBean(SweepLoop.class);
                    assertThat(context).hasSingleBean(AsyncTaskSubmitService.class);
                    assertThat(context).hasSingleBean(AsyncTaskSubmitter.class);
                    assertThat(context.getBean(AsyncTaskSubmitter.class)).isInstanceOf(AsyncTaskSubmitService.class);
                    assertThat(context).hasSingleBean(AsyncTaskQueryService.class);
                    assertThat(context).hasSingleBean(AsyncTaskManageService.class);
                    assertThat(context).hasSingleBean(AsyncTaskController.class);
                    // sweep-interval-ms=0：清扫循环 bean 仍在但不运行（关闭自管清扫，不拆装配）
                    assertThat(context.getBean(SweepLoop.class).isRunning()).isFalse();
                    assertThat(context.getBean(PollingLoop.class).isRunning()).isTrue();
                });
    }
}
