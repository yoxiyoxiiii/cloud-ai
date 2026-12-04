package com.cloudai.common.asynctask.service;

import com.cloudai.common.asynctask.annotation.Task;
import com.cloudai.common.asynctask.domain.AsyncTaskSubmitRequest;
import com.cloudai.common.asynctask.spi.AsyncTaskSubmitter;
import com.cloudai.common.asynctask.spi.TaskContext;
import com.cloudai.common.asynctask.spi.TaskHandler;
import com.cloudai.common.asynctask.support.H2ContextRunner;
import com.cloudai.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * 「提交加入调用方事务」集成验证（H2 真连接 + 真事务管理器）：submitter 自身不带事务，
 * SqlSession 加入线程上活跃的 Spring 事务——调用方标记回滚则任务行同回滚，无事务时自动提交。
 */
class AsyncTaskSubmitTransactionTest {

    private static final String TYPE = "demo-batch";

    /** 注册一个演示类型，让提交校验链通过（6001 不触发） */
    @Task(TYPE)
    static class NoopHandler implements TaskHandler {
        @Override
        public String taskType() {
            return TYPE;
        }

        @Override
        public String execute(TaskContext ctx) {
            return "{}";
        }
    }

    private final ApplicationContextRunner runner = H2ContextRunner.runner("asynctask-submit-tx")
            .withPropertyValues(H2ContextRunner.enabledIdle())
            .withBean(NoopHandler.class);

    private AsyncTaskSubmitRequest request(String bizKey) {
        AsyncTaskSubmitRequest req = new AsyncTaskSubmitRequest();
        req.setTaskType(TYPE);
        req.setParams("{\"total\": 1}");
        req.setBizKey(bizKey);
        req.setSubmitBy("admin");
        return req;
    }

    private void withContext(java.util.function.Consumer<Harness> consumer) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            consumer.accept(new Harness(
                    context.getBean(AsyncTaskSubmitter.class),
                    context.getBean(TransactionTemplate.class),
                    new JdbcTemplate(context.getBean(DataSource.class))));
        });
    }

    private record Harness(AsyncTaskSubmitter submitter, TransactionTemplate tx, JdbcTemplate jdbc) {
        long count() {
            return jdbc.queryForObject("SELECT COUNT(*) FROM async_task", Long.class);
        }
    }

    /** 起事务 → submit → 标记回滚 → 断言无行 */
    @Test
    void submit_joinsCallerTransaction_rollbackLeavesNoRow() {
        withContext(h -> {
            h.tx().executeWithoutResult(status -> {
                Long taskId = h.submitter().submit(request("k1"));
                assertThat(taskId).isNotNull();
                assertThat(h.count()).as("同事务同连接可见未提交行").isEqualTo(1);
                status.setRollbackOnly();
            });
            assertThat(h.count()).as("调用方回滚则任务行同回滚").isZero();
        });
    }

    @Test
    void submit_insideCallerTransaction_commitsWithIt() {
        withContext(h -> {
            h.tx().executeWithoutResult(status -> {
                h.submitter().submit(request("k2"));
                h.submitter().submit(request("k3"));
            });
            assertThat(h.count()).isEqualTo(2);
        });
    }

    /** 调用方事务内抛异常（未标记回滚）→ 事务回滚，任务行不落库 */
    @Test
    void submit_callerThrowsAfterSubmit_rollsBack() {
        withContext(h -> {
            assertThatThrownBy(() -> h.tx().executeWithoutResult(status -> {
                h.submitter().submit(request("k4"));
                throw new IllegalStateException("business failure");
            })).isInstanceOf(IllegalStateException.class);
            assertThat(h.count()).isZero();
        });
    }

    /** 无事务上下文直接调用：自动提交 */
    @Test
    void submit_withoutTransaction_autocommits() {
        withContext(h -> {
            Long taskId = h.submitter().submit(request("k5"));
            assertThat(taskId).isNotNull();
            assertThat(h.count()).isEqualTo(1);
        });
    }

    /** 幂等键冲突在真库上：先查重命中 → 6003（msg 含既有 taskId） */
    @Test
    void submit_duplicateBizKey_rejected6003() {
        withContext(h -> {
            Long first = h.submitter().submit(request("k6"));
            Throwable thrown = catchThrowable(() -> h.submitter().submit(request("k6")));
            assertThat(thrown).isInstanceOf(BusinessException.class)
                    .hasMessageContaining(String.valueOf(first));
            assertThat(((BusinessException) thrown).getCode()).isEqualTo(6003);
            assertThat(h.count()).isEqualTo(1);
        });
    }

    /** 调用方捕获 6003 后继续提交另一任务：外层事务不被内层标成 rollback-only（submitter 无 @Transactional 的意义） */
    @Test
    void submit_catch6003InsideCallerTransaction_outerStillCommits() {
        withContext(h -> {
            h.tx().executeWithoutResult(status -> {
                try {
                    h.submitter().submit(request("k7"));
                    h.submitter().submit(request("k7"));
                } catch (BusinessException e) {
                    // 幂等键冲突按业务处理，不回滚外层事务
                }
                h.submitter().submit(request("k8"));
            });
            assertThat(h.count()).isEqualTo(2);
        });
    }
}
