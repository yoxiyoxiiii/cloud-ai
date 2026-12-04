package com.cloudai.common.asynctask.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.domain.AsyncTaskStatusCount;
import com.cloudai.common.asynctask.support.H2ContextRunner;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * mapper XML 真连接冒烟（H2 内存库 MySQL 模式）：每条语句在真实 SQL 引擎上执行一遍——
 * 分页插件 LIMIT 与 COUNT、GROUP BY 投影、归属条件写、数据库时钟超时判定、僵尸宽限、保留期清理。
 * MySQL 方言与 H2 的兼容面在此固化；dev 环境的真库验证另由冒烟脚本承担。
 * 种子口径：save 只落排队行需要的列（executor_id/start_time/phase 由认领与进度语句维护），
 * 执行中形态的种子行由 save 后 jdbc 补齐。
 */
class AsyncTaskMapperH2Test {

    private static final String ME = "me:9202";

    private static final String OTHER = "other:9202";

    private final ApplicationContextRunner runner = H2ContextRunner.runner("asynctask-mapper")
            .withPropertyValues(H2ContextRunner.enabledIdle());

    private AsyncTask row(String taskType, String bizKey, int status, String executorId) {
        AsyncTask task = new AsyncTask();
        task.setTaskType(taskType);
        task.setBizKey(bizKey);
        task.setStatus(status);
        task.setProgress(0);
        task.setRetryCount(0);
        task.setMaxRetries(3);
        task.setTimeoutSeconds(600);
        task.setExecutorId(executorId);
        task.setSubmitBy("admin");
        task.setSubmitSource("cloud-system");
        return task;
    }

    /** 种子执行中行（带归属、进度 40、阶段、start_time=当前库时钟） */
    private AsyncTask running(Harness h, String taskType, String bizKey, String executorId) {
        AsyncTask task = row(taskType, bizKey, AsyncTask.StatusEnum.RUNNING.getCode(), executorId);
        h.mapper().save(task);
        h.jdbc().update("UPDATE async_task SET progress = 40, phase = ?, executor_id = ?, start_time = NOW() WHERE id = ?",
                "batching", executorId, task.getId());
        return task;
    }

    private void withContext(Consumer<Harness> consumer) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            consumer.accept(new Harness(context.getBean(AsyncTaskMapper.class),
                    new JdbcTemplate(context.getBean(DataSource.class))));
        });
    }

    private record Harness(AsyncTaskMapper mapper, JdbcTemplate jdbc) {
        long count() {
            return jdbc.queryForObject("SELECT COUNT(*) FROM async_task", Long.class);
        }

        AsyncTask reload(long id) {
            return mapper.findById(id);
        }
    }

    @Test
    void saveAndFindById_roundTripWithDatabaseClockAudit() {
        withContext(h -> {
            AsyncTask task = row("demo-batch", "k1", 0, null);
            task.setParams("{\"total\": 100}");
            h.mapper().save(task);
            assertThat(task.getId()).as("useGeneratedKeys 回填主键").isNotNull();

            AsyncTask found = h.reload(task.getId());
            assertThat(found.getTaskType()).isEqualTo("demo-batch");
            assertThat(found.getBizKey()).isEqualTo("k1");
            assertThat(found.getStatus()).isZero();
            assertThat(found.getParams()).isEqualTo("{\"total\": 100}");
            assertThat(found.getRetryCount()).isZero();
            assertThat(found.getMaxRetries()).isEqualTo(3);
            assertThat(found.getTimeoutSeconds()).isEqualTo(600);
            assertThat(found.getExecutorId()).isNull();
            assertThat(found.getSubmitBy()).isEqualTo("admin");
            assertThat(found.getSubmitSource()).isEqualTo("cloud-system");
            assertThat(found.getCreateTime()).as("审计时间由 SQL NOW() 落库").isNotNull();
            assertThat(found.getUpdateTime()).isNotNull();
        });
    }

    @Test
    void pageList_paginatesFiltersAndOrdersNewestFirst() {
        withContext(h -> {
            for (int i = 1; i <= 3; i++) {
                h.mapper().save(row(i == 3 ? "other-type" : "demo-batch", "k" + i, 0, null));
            }
            running(h, "demo-batch", "k4", ME);

            IPage<AsyncTask> firstPage = h.mapper().pageList(new Page<>(1, 3), null, null, null);
            assertThat(firstPage.getTotal()).isEqualTo(4);
            assertThat(firstPage.getRecords()).hasSize(3);
            assertThat(firstPage.getRecords()).extracting(AsyncTask::getId)
                    .as("create_time 倒序、同秒按 id 倒序").isSortedAccordingTo((a, b) -> Long.compare(b, a));

            IPage<AsyncTask> secondPage = h.mapper().pageList(new Page<>(2, 3), null, null, null);
            assertThat(secondPage.getRecords()).hasSize(1);

            assertThat(h.mapper().pageList(new Page<>(1, 10), null, "demo-batch", null).getTotal()).isEqualTo(3);
            assertThat(h.mapper().pageList(new Page<>(1, 10), AsyncTask.StatusEnum.RUNNING.getCode(), null, null)
                    .getRecords()).extracting(AsyncTask::getTaskType).containsExactly("demo-batch");
            assertThat(h.mapper().pageList(new Page<>(1, 10), null, null, "admin").getTotal()).isEqualTo(4);
            assertThat(h.mapper().pageList(new Page<>(1, 10), null, null, "nobody").getTotal()).isZero();
        });
    }

    @Test
    void countGroupByStatus_returnsOneRowPerStatusPresent() {
        withContext(h -> {
            h.mapper().save(row("demo-batch", "a", 0, null));
            h.mapper().save(row("demo-batch", "b", 0, null));
            h.mapper().save(row("demo-batch", "c", 1, null));
            h.mapper().save(row("demo-batch", "d", 2, null));
            List<AsyncTaskStatusCount> counts = h.mapper().countGroupByStatus();
            assertThat(counts).extracting(AsyncTaskStatusCount::getStatus, AsyncTaskStatusCount::getCnt)
                    .containsExactlyInAnyOrder(
                            Tuple.tuple(0, 2L),
                            Tuple.tuple(1, 1L),
                            Tuple.tuple(2, 1L));
        });
    }

    @Test
    void claimAndListClaimed_onlyOwnRunningRows() {
        withContext(h -> {
            AsyncTask first = row("demo-batch", "a", 0, null);
            AsyncTask second = row("demo-batch", "b", 0, null);
            h.mapper().save(first);
            h.mapper().save(second);

            int claimed = h.mapper().claimTasks(List.of(first.getId(), second.getId(), 999_999L), ME);
            assertThat(claimed).isEqualTo(2);
            assertThat(h.mapper().claimTasks(List.of(first.getId()), OTHER)).as("已认领行不可重复认领").isZero();

            List<AsyncTask> mine = h.mapper().listClaimed(List.of(first.getId(), second.getId()), ME);
            assertThat(mine).hasSize(2).allSatisfy(t -> {
                assertThat(t.getStatus()).isEqualTo(AsyncTask.StatusEnum.RUNNING.getCode());
                assertThat(t.getExecutorId()).isEqualTo(ME);
                assertThat(t.getStartTime()).isNotNull();
            });
            assertThat(h.mapper().listClaimed(List.of(first.getId(), second.getId()), OTHER)).isEmpty();
        });
    }

    @Test
    void requeueOwnRunning_touchesOnlyOwnRows() {
        withContext(h -> {
            AsyncTask mine = running(h, "demo-batch", "a", ME);
            AsyncTask theirs = running(h, "demo-batch", "b", OTHER);
            h.jdbc().update("UPDATE async_task SET start_time = ? WHERE id = ?", LocalDateTime.now().minusMinutes(1),
                    mine.getId());

            assertThat(h.mapper().requeueOwnRunning(ME)).isEqualTo(1);
            AsyncTask recovered = h.reload(mine.getId());
            assertThat(recovered.getStatus()).isZero();
            assertThat(recovered.getExecutorId()).isNull();
            assertThat(recovered.getStartTime()).isNull();
            assertThat(recovered.getRetryCount()).as("恢复不算重试").isZero();
            AsyncTask untouched = h.reload(theirs.getId());
            assertThat(untouched.getStatus()).isEqualTo(AsyncTask.StatusEnum.RUNNING.getCode());
            assertThat(untouched.getExecutorId()).isEqualTo(OTHER);
        });
    }

    @Test
    void updateTerminal_conditionalOnRunningStatusAndOwnership() {
        withContext(h -> {
            AsyncTask mine = running(h, "demo-batch", "a", ME);
            AsyncTask queued = row("demo-batch", "b", 0, ME);
            h.mapper().save(queued);

            assertThat(h.mapper().updateTerminal(mine.getId(), AsyncTask.StatusEnum.FAILED.getCode(), "boom", null, OTHER))
                    .as("归属不匹配落空").isZero();
            assertThat(h.mapper().updateTerminal(queued.getId(), AsyncTask.StatusEnum.FAILED.getCode(), "boom", null, ME))
                    .as("排队行不可进终态").isZero();
            assertThat(h.mapper().updateTerminal(mine.getId(), AsyncTask.StatusEnum.SUCCESS.getCode(), null, "{\"processed\": 1}", ME))
                    .isEqualTo(1);
            AsyncTask done = h.reload(mine.getId());
            assertThat(done.getStatus()).isEqualTo(AsyncTask.StatusEnum.SUCCESS.getCode());
            assertThat(done.getResult()).isEqualTo("{\"processed\": 1}");
            assertThat(done.getErrorMsg()).isNull();
            assertThat(done.getFinishTime()).isNotNull();
            assertThat(h.mapper().updateTerminal(mine.getId(), AsyncTask.StatusEnum.FAILED.getCode(), "late", null, ME))
                    .as("终态后迟到的写为空更新").isZero();
        });
    }

    @Test
    void updateProgress_ownershipGuardAndThrottleIrrelevantAtSqlLevel() {
        withContext(h -> {
            AsyncTask mine = running(h, "demo-batch", "a", ME);
            assertThat(h.mapper().updateProgress(mine.getId(), 60, "phase", OTHER)).isZero();
            assertThat(h.mapper().updateProgress(mine.getId(), 60, "phase", ME)).isEqualTo(1);
            assertThat(h.mapper().updateProgress(mine.getId(), 70, "phase2", null)).as("僵尸路径不传归属").isEqualTo(1);
            assertThat(h.reload(mine.getId()).getProgress()).isEqualTo(70);
        });
    }

    @Test
    void listOwnTimedOutIds_usesDatabaseClockAndOwnership() {
        withContext(h -> {
            AsyncTask expired = running(h, "demo-batch", "a", ME);
            AsyncTask fresh = running(h, "demo-batch", "b", ME);
            AsyncTask foreignExpired = running(h, "demo-batch", "c", OTHER);
            h.jdbc().update("UPDATE async_task SET start_time = ? WHERE id = ?",
                    LocalDateTime.now().minusSeconds(700), expired.getId());
            h.jdbc().update("UPDATE async_task SET start_time = ? WHERE id = ?",
                    LocalDateTime.now().minusSeconds(700), foreignExpired.getId());

            assertThat(h.mapper().listOwnTimedOutIds(ME)).containsExactly(expired.getId());
            assertThat(h.mapper().listOwnTimedOutIds(OTHER)).containsExactly(foreignExpired.getId());
        });
    }

    @Test
    void listZombieRunning_appliesGraceSecondsBeyondTimeout() {
        withContext(h -> {
            AsyncTask justExpired = running(h, "demo-batch", "a", OTHER);   // 超时 100s，未超 300s 宽限
            AsyncTask longExpired = running(h, "demo-batch", "b", OTHER);   // 超时 400s，已超 300s 宽限
            h.jdbc().update("UPDATE async_task SET start_time = ? WHERE id = ?",
                    LocalDateTime.now().minusSeconds(700), justExpired.getId());
            h.jdbc().update("UPDATE async_task SET start_time = ? WHERE id = ?",
                    LocalDateTime.now().minusSeconds(1000), longExpired.getId());

            assertThat(h.mapper().listZombieRunning(200, 300)).extracting(AsyncTask::getId)
                    .containsExactly(longExpired.getId());
            assertThat(h.mapper().listZombieRunning(200, 60)).extracting(AsyncTask::getId)
                    .containsExactly(justExpired.getId(), longExpired.getId());
            assertThat(h.mapper().listZombieRunning(1, 60)).hasSize(1);
        });
    }

    @Test
    void cancelRetryAndRequeueFollowStateMachine() {
        withContext(h -> {
            AsyncTask queued = row("demo-batch", "a", 0, null);
            h.mapper().save(queued);
            AsyncTask runningMine = running(h, "demo-batch", "b", ME);
            running(h, "demo-batch", "c", OTHER);

            assertThat(h.mapper().cancelQueued(queued.getId())).isEqualTo(1);
            assertThat(h.reload(queued.getId()).getStatus()).isEqualTo(AsyncTask.StatusEnum.CANCELED.getCode());
            assertThat(h.reload(queued.getId()).getFinishTime()).isNotNull();
            assertThat(h.mapper().cancelQueued(queued.getId())).as("终态不可再取消").isZero();

            assertThat(h.mapper().flagCancelRunning(runningMine.getId())).isEqualTo(1);
            assertThat(h.reload(runningMine.getId()).getCancelRequested()).isEqualTo(1);
            assertThat(h.mapper().flagCancelRunning(queued.getId())).as("排队行无协作标记").isZero();

            assertThat(h.mapper().requeueFailed(runningMine.getId(), OTHER)).isZero();
            assertThat(h.mapper().requeueFailed(runningMine.getId(), ME)).isEqualTo(1);
            AsyncTask requeued = h.reload(runningMine.getId());
            assertThat(requeued.getStatus()).isZero();
            assertThat(requeued.getRetryCount()).isEqualTo(1);
            assertThat(requeued.getCancelRequested()).isZero();
            assertThat(requeued.getExecutorId()).isNull();

            assertThat(h.mapper().retryTask(requeued.getId())).as("排队不可手动重试").isZero();
            assertThat(h.mapper().retryTask(queued.getId())).isEqualTo(1);
            AsyncTask retried = h.reload(queued.getId());
            assertThat(retried.getStatus()).isZero();
            assertThat(retried.getRetryCount()).isEqualTo(1);
            assertThat(retried.getFinishTime()).isNull();
            assertThat(retried.getExecutorId()).isNull();
        });
    }

    @Test
    void deleteTerminalBefore_onlyTerminalRowsFinishedBeforeCutoff() {
        withContext(h -> {
            AsyncTask old = row("demo-batch", "a", AsyncTask.StatusEnum.SUCCESS.getCode(), null);
            AsyncTask recent = row("demo-batch", "b", AsyncTask.StatusEnum.FAILED.getCode(), null);
            h.mapper().save(old);
            h.mapper().save(recent);
            running(h, "demo-batch", "c", ME);
            h.jdbc().update("UPDATE async_task SET finish_time = ? WHERE id = ?",
                    LocalDateTime.now().minusDays(40), old.getId());
            h.jdbc().update("UPDATE async_task SET finish_time = ? WHERE id = ?",
                    LocalDateTime.now().minusDays(5), recent.getId());

            assertThat(h.mapper().deleteTerminalBefore(LocalDateTime.now().minusDays(30), 200)).isEqualTo(1);
            assertThat(h.reload(old.getId())).isNull();
            assertThat(h.reload(recent.getId())).isNotNull();
            assertThat(h.count()).isEqualTo(2);
        });
    }

    @Test
    void findByTypeBiz_dedupProbe() {
        withContext(h -> {
            h.mapper().save(row("demo-batch", "k", 0, null));
            h.mapper().save(row("demo-batch", null, 0, null));
            h.mapper().save(row("demo-batch", null, 0, null));
            assertThat(h.mapper().findByTypeBiz("demo-batch", "k")).isNotNull();
            assertThat(h.mapper().findByTypeBiz("demo-batch", "missing")).isNull();
            assertThat(h.count()).as("多 NULL 幂等键共存").isEqualTo(3);
        });
    }

    @Test
    void uniqueKeyRejectsDuplicateTypeBizPair() {
        withContext(h -> {
            h.mapper().save(row("demo-batch", "k", 0, null));
            assertThat(catchThrowable(() -> h.mapper().save(row("demo-batch", "k", 0, null))))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        });
    }

    @Test
    void countGroupByStatus_emptyTable_returnsEmptyList() {
        withContext(h -> {
            assertThat(h.mapper().countGroupByStatus()).isEmpty();
            assertThat(h.mapper().listOwnTimedOutIds(ME)).isEmpty();
            assertThat(h.mapper().listQueuedIds(10)).isEmpty();
            assertThat(h.mapper().requeueOwnRunning(ME)).isZero();
            assertThat(h.mapper().deleteTerminalBefore(LocalDateTime.now(), 200)).isZero();
            Map<String, Object> nothing = h.jdbc().queryForMap("SELECT COUNT(*) AS c FROM async_task");
            assertThat(((Number) nothing.get("c")).longValue()).isZero();
        });
    }
}
