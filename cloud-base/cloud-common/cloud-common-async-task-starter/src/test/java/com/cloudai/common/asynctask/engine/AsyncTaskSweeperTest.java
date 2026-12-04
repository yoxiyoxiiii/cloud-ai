package com.cloudai.common.asynctask.engine;

import com.cloudai.common.asynctask.config.AsyncTaskProperties;
import com.cloudai.common.asynctask.config.ExecutorIdentity;
import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.cloudai.common.asynctask.spi.TaskFailureListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 清扫单测：僵尸判死走引擎统一终态方法（归属条件=行自带 executor_id、affected&gt;0 才告警、手动重试顶过 max 不重发）、
 * 宽限秒数取配置（不再 SQL 写死 300）、终态保留期物理清理（只删终态）、异常上抛（清扫线程记日志后继续调度）。
 */
@ExtendWith(MockitoExtension.class)
class AsyncTaskSweeperTest {

    private static final String REASON = "执行超时（僵尸兜底）";

    @Mock
    private AsyncTaskMapper mapper;
    @Mock
    private TaskFailureListener listener;

    private AsyncTaskEngine engine;
    private AsyncTaskSweeper sweeper;

    private void sweeperOf(int graceSeconds, int retentionDays) {
        AsyncTaskProperties properties = new AsyncTaskProperties();
        properties.setZombieGraceSeconds(graceSeconds);
        properties.setRetentionDays(retentionDays);
        properties.getExecutor().setConcurrency(1);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("listener", listener);
        ObjectProvider<TaskFailureListener> listeners = beans.getBeanProvider(TaskFailureListener.class);
        TaskHandlerRegistry registry = new TaskHandlerRegistry(List.of());
        registry.afterSingletonsInstantiated();
        engine = new AsyncTaskEngine(mapper, registry, listeners, properties, Clock.systemDefaultZone(),
                new ExecutorIdentity("me:9202"));
        sweeper = new AsyncTaskSweeper(mapper, engine, properties, Clock.systemDefaultZone());
    }

    private AsyncTask zombie(long id, String executorId, int retryCount, int maxRetries) {
        AsyncTask task = new AsyncTask();
        task.setId(id);
        task.setTaskType("demo-batch");
        task.setStatus(AsyncTask.StatusEnum.RUNNING.getCode());
        task.setExecutorId(executorId);
        task.setRetryCount(retryCount);
        task.setMaxRetries(maxRetries);
        task.setStartTime(LocalDateTime.now().minusHours(2));
        task.setTimeoutSeconds(600);
        return task;
    }

    @Test
    void sweep_zombies_failTerminalWithRowExecutorId_alertsFirstFailureOnly() {
        sweeperOf(300, 30);
        AsyncTask firstFailure = zombie(1L, "dead-a:9202", 3, 3);    // 重试耗尽（==max）→ 告警
        AsyncTask manualRetried = zombie(2L, "dead-b:9202", 4, 3);   // 手动重试顶过 max → 不重发
        when(mapper.listZombieRunning(200, 300)).thenReturn(List.of(firstFailure, manualRetried));
        when(mapper.updateTerminal(1L, AsyncTask.StatusEnum.FAILED.getCode(), REASON, null, "dead-a:9202")).thenReturn(1);
        when(mapper.updateTerminal(2L, AsyncTask.StatusEnum.FAILED.getCode(), REASON, null, "dead-b:9202")).thenReturn(1);
        when(mapper.deleteTerminalBefore(any(LocalDateTime.class), anyInt())).thenReturn(0);

        int[] result = sweeper.sweep();

        assertThat(result).containsExactly(2, 0);
        verify(mapper).updateTerminal(1L, AsyncTask.StatusEnum.FAILED.getCode(), REASON, null, "dead-a:9202");
        verify(mapper).updateTerminal(2L, AsyncTask.StatusEnum.FAILED.getCode(), REASON, null, "dead-b:9202");
        verify(listener).onTerminalFailure(firstFailure, REASON);
        verify(listener, never()).onTerminalFailure(manualRetried, REASON);
    }

    /** 判死条件写空更新（他方已终态）：不误告警 */
    @Test
    void sweep_zombies_lostRace_noAlert() {
        sweeperOf(300, 30);
        AsyncTask raced = zombie(3L, "dead-c:9202", 3, 3);
        when(mapper.listZombieRunning(200, 300)).thenReturn(List.of(raced));
        when(mapper.updateTerminal(3L, AsyncTask.StatusEnum.FAILED.getCode(), REASON, null, "dead-c:9202")).thenReturn(0);
        when(mapper.deleteTerminalBefore(any(LocalDateTime.class), anyInt())).thenReturn(0);
        sweeper.sweep();
        verify(listener, never()).onTerminalFailure(any(), any());
    }

    /** 宽限秒数来自配置 zombie-grace-seconds（60 → 判死窗口缩短，SQL 不再写死 300） */
    @Test
    void sweep_zombieGraceSeconds_fromProperties() {
        sweeperOf(60, 30);
        when(mapper.listZombieRunning(200, 60)).thenReturn(List.of());
        when(mapper.deleteTerminalBefore(any(LocalDateTime.class), anyInt())).thenReturn(0);
        sweeper.sweep();
        verify(mapper).listZombieRunning(200, 60);
    }

    @Test
    void sweep_expired_deletesOnlyTerminalBeforeCutoff() {
        sweeperOf(300, 7);
        when(mapper.listZombieRunning(200, 300)).thenReturn(List.of());
        when(mapper.deleteTerminalBefore(any(LocalDateTime.class), anyInt())).thenReturn(5);
        int[] result = sweeper.sweep();
        assertThat(result).containsExactly(0, 5);
        verify(mapper).deleteTerminalBefore(any(LocalDateTime.class), org.mockito.ArgumentMatchers.eq(200));
    }

    /** 保留期截止时刻 = now - retentionDays（数据库时钟之外的 JVM 时钟只用于算截止点，按天粒度无漂移问题） */
    @Test
    void sweep_expired_cutoffIsNowMinusRetentionDays() {
        sweeperOf(300, 7);
        when(mapper.listZombieRunning(200, 300)).thenReturn(List.of());
        when(mapper.deleteTerminalBefore(any(LocalDateTime.class), anyInt())).thenReturn(0);
        LocalDateTime before = LocalDateTime.now();
        sweeper.sweep();
        LocalDateTime after = LocalDateTime.now();
        org.mockito.ArgumentCaptor<LocalDateTime> captor = org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
        verify(mapper).deleteTerminalBefore(captor.capture(), anyInt());
        assertThat(captor.getValue()).isBetween(before.minusDays(7), after.minusDays(7));
    }

    /** 单趟异常必须上抛——由清扫循环记日志，下一轮调度自然重试 */
    @Test
    void sweepFailure_rethrown() {
        sweeperOf(300, 30);
        when(mapper.listZombieRunning(200, 300)).thenThrow(new RuntimeException("db down"));
        assertThatThrownBy(sweeper::sweep)
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("db down");
        verify(mapper, never()).deleteTerminalBefore(any(), anyInt());
    }

    @Test
    void sweep_noZombies_noTerminalWrites() {
        sweeperOf(300, 30);
        when(mapper.listZombieRunning(200, 300)).thenReturn(List.of());
        when(mapper.deleteTerminalBefore(any(LocalDateTime.class), anyInt())).thenReturn(0);
        sweeper.sweep();
        verify(mapper, never()).updateTerminal(anyLong(), anyInt(), any(), any(), any());
    }
}
