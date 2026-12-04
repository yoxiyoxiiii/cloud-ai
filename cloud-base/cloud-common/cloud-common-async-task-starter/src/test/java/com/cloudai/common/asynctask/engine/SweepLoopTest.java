package com.cloudai.common.asynctask.engine;

import com.cloudai.common.asynctask.config.AsyncTaskProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 清扫循环单测：sweep-interval-ms=0 不起线程（关闭自管清扫）；开启后周期调用 sweep()，
 * 单趟异常吞掉（上抛会终止 scheduleWithFixedDelay 的后续调度）；stop 停调度。
 */
@ExtendWith(MockitoExtension.class)
class SweepLoopTest {

    @Mock
    private AsyncTaskSweeper sweeper;

    private SweepLoop loop;

    @Test
    void intervalZero_notRunning_neverSweeps() {
        AsyncTaskProperties props = new AsyncTaskProperties();
        props.setSweepIntervalMs(0);
        loop = new SweepLoop(sweeper, props);
        loop.start();
        assertThat(loop.isRunning()).isFalse();
        verify(sweeper, never()).sweep();
        loop.stop();
    }

    @Test
    void running_swallowsSweeperException_andKeepsScheduling() {
        AsyncTaskProperties props = new AsyncTaskProperties();
        props.setSweepIntervalMs(20);
        loop = new SweepLoop(sweeper, props);
        doThrow(new RuntimeException("db down")).when(sweeper).sweep();
        loop.start();
        assertThat(loop.isRunning()).isTrue();
        verify(sweeper, timeout(2000).atLeast(3)).sweep();
        assertThat(loop.isRunning()).as("单趟异常不终止后续调度").isTrue();
        loop.stop();
        assertThat(loop.isRunning()).isFalse();
    }

    @Test
    void running_normalOutcome_keepsScheduling() {
        AsyncTaskProperties props = new AsyncTaskProperties();
        props.setSweepIntervalMs(20);
        loop = new SweepLoop(sweeper, props);
        when(sweeper.sweep()).thenReturn(new int[]{1, 5});
        loop.start();
        verify(sweeper, timeout(2000).atLeast(2)).sweep();
        loop.stop();
        assertThat(loop.isRunning()).isFalse();
    }

    @Test
    void stop_beforeStart_isNoop() {
        loop = new SweepLoop(sweeper, new AsyncTaskProperties());
        loop.stop();
        assertThat(loop.isRunning()).isFalse();
        verify(sweeper, never()).sweep();
    }

    /** 首趟延迟 = 间隔（不在启动瞬间立刻清扫：启动恢复与首轮判死之间留出窗口） */
    @Test
    void start_firstSweepDelayedByInterval() {
        AsyncTaskProperties props = new AsyncTaskProperties();
        props.setSweepIntervalMs(600_000L);
        loop = new SweepLoop(sweeper, props);
        loop.start();
        assertThat(loop.isRunning()).isTrue();
        verify(sweeper, never()).sweep();
        loop.stop();
    }
}
