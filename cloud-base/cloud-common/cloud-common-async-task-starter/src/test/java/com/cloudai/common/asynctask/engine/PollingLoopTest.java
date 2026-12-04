package com.cloudai.common.asynctask.engine;

import com.cloudai.common.asynctask.config.AsyncTaskProperties;
import com.cloudai.common.asynctask.config.ExecutorIdentity;
import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 轮询循环单测：启动只恢复本机身份的行（requeueOwnRunning(本机 id)）；认领 affected&lt;候选数时只派发实际认领行；
 * 停机顺序：先停调度再交接（engine.shutdownGracefully）；轮询单趟异常吞（不终止后续调度）。
 * 轮询间隔设为远大于测试时长，避免真实调度干扰断言。
 */
@ExtendWith(MockitoExtension.class)
class PollingLoopTest {

    private static final String ME = "me:9202";

    @Mock
    private AsyncTaskMapper mapper;
    @Mock
    private AsyncTaskEngine engine;

    private PollingLoop loop;

    private AsyncTaskProperties properties() {
        AsyncTaskProperties props = new AsyncTaskProperties();
        props.setPollIntervalMs(600_000L);
        props.getExecutor().setConcurrency(4);
        return props;
    }

    private PollingLoop loopOf(AsyncTaskProperties props) {
        loop = new PollingLoop(mapper, engine, props, new ExecutorIdentity(ME));
        return loop;
    }

    @AfterEach
    void tearDown() {
        if (loop != null && loop.isRunning()) {
            loop.stop();
        }
    }

    @Test
    void start_requeuesOnlyOwnIdentityRows_beforeScheduling() {
        when(mapper.requeueOwnRunning(ME)).thenReturn(2);
        loopOf(properties()).start();
        verify(mapper).requeueOwnRunning(ME);
        verify(mapper, never()).listQueuedIds(anyInt());
        assertThat(loop.isRunning()).isTrue();
        assertThat(loop.scheduler.isShutdown()).isFalse();
    }

    /** 启动恢复的 SQL 失败不阻断宿主启动：循环照常运行（残留行由本机看门狗/僵尸判死兜底） */
    @Test
    void start_recoveryFailure_doesNotBlockStartup() {
        when(mapper.requeueOwnRunning(ME)).thenThrow(new RuntimeException("db down"));
        assertThatCode(() -> loopOf(properties()).start()).doesNotThrowAnyException();
        assertThat(loop.isRunning()).isTrue();
    }

    @Test
    void start_pollIntervalTooSmall_rejected() {
        AsyncTaskProperties props = properties();
        props.setPollIntervalMs(10L);
        assertThatThrownBy(() -> loopOf(props).start())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("poll-interval-ms");
    }

    @Test
    void stop_stopsSchedulerBeforeHandover() {
        loopOf(properties()).start();
        doAnswer(inv -> {
            assertThat(loop.scheduler.isShutdown()).as("调度器必须先停再交接").isTrue();
            return null;
        }).when(engine).shutdownGracefully();
        loop.stop();
        verify(engine).shutdownGracefully();
        assertThat(loop.isRunning()).isFalse();
    }

    @Test
    void pollOnce_dispatchesOnlyActuallyClaimedRows() {
        loopOf(properties());
        when(engine.runningCount()).thenReturn(0);
        when(mapper.listQueuedIds(4)).thenReturn(List.of(1L, 2L, 3L));
        when(mapper.claimTasks(List.of(1L, 2L, 3L), ME)).thenReturn(2);
        AsyncTask first = new AsyncTask();
        first.setId(1L);
        AsyncTask third = new AsyncTask();
        third.setId(3L);
        when(mapper.listClaimed(List.of(1L, 2L, 3L), ME)).thenReturn(List.of(first, third));

        loop.pollOnce();

        verify(engine).checkTimeouts();
        verify(engine).dispatch(first);
        verify(engine).dispatch(third);
        verify(engine, never()).dispatch(org.mockito.ArgumentMatchers.argThat(t -> t != null && t.getId() == 2L));
    }

    @Test
    void pollOnce_nothingClaimed_noDispatch() {
        loopOf(properties());
        when(engine.runningCount()).thenReturn(1);
        when(mapper.listQueuedIds(3)).thenReturn(List.of(1L));
        when(mapper.claimTasks(List.of(1L), ME)).thenReturn(0);
        loop.pollOnce();
        verify(mapper, never()).listClaimed(anyList(), org.mockito.ArgumentMatchers.anyString());
        verify(engine, never()).dispatch(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void pollOnce_capacityExhausted_noQuery() {
        loopOf(properties());
        when(engine.runningCount()).thenReturn(4);
        loop.pollOnce();
        verify(mapper, never()).listQueuedIds(anyInt());
        verify(engine, never()).dispatch(org.mockito.ArgumentMatchers.any());
    }

    /** 单趟异常必须吞——scheduleWithFixedDelay 任务抛异常会终止后续调度 */
    @Test
    void pollOnce_dbException_swallowed() {
        loopOf(properties());
        when(engine.runningCount()).thenReturn(0);
        when(mapper.listQueuedIds(4)).thenThrow(new RuntimeException("db down"));
        assertThatCode(loop::pollOnce).doesNotThrowAnyException();
    }

    @Test
    void pollOnce_noCandidates_noClaim() {
        loopOf(properties());
        when(engine.runningCount()).thenReturn(0);
        when(mapper.listQueuedIds(4)).thenReturn(List.of());
        loop.pollOnce();
        verify(mapper, never()).claimTasks(anyList(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void stop_beforeStart_isNoop() {
        loopOf(properties());
        assertThatCode(loop::stop).doesNotThrowAnyException();
        verify(engine, never()).shutdownGracefully();
    }
}
