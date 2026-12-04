package com.cloudai.common.asynctask.engine;

import com.cloudai.common.asynctask.annotation.Task;
import com.cloudai.common.asynctask.config.AsyncTaskProperties;
import com.cloudai.common.asynctask.config.ExecutorIdentity;
import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.cloudai.common.asynctask.spi.TaskCanceledException;
import com.cloudai.common.asynctask.spi.TaskContext;
import com.cloudai.common.asynctask.spi.TaskFailureListener;
import com.cloudai.common.asynctask.spi.TaskHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 执行引擎单测：终态分类（成功/取消/异常重试或耗尽）、首次终态失败告警判定（手动重试顶过 max 不重发）、
 * 看门狗只处理数据库判超时且在本机运行表中的行、停机交接顺序（shutdown → await → requeueOwnRunning → shutdownNow）。
 * 测试 handler 须带 @Task 注解（注册表启动校验的一致性要求），故具名声明。
 */
@ExtendWith(MockitoExtension.class)
class AsyncTaskEngineTest {

    private static final long POLL_TIMEOUT_MS = 5000;

    private static final String ME = "me:9202";

    /** 正常返回 handler */
    @Task("t-ok")
    static class OkHandler implements TaskHandler {
        @Override
        public String taskType() {
            return "t-ok";
        }

        @Override
        public String execute(TaskContext ctx) {
            return "{\"processed\": 5}";
        }
    }

    /** 检查点即取消 handler */
    @Task("t-cancel")
    static class CancelHandler implements TaskHandler {
        @Override
        public String taskType() {
            return "t-cancel";
        }

        @Override
        public String execute(TaskContext ctx) {
            throw new TaskCanceledException("checkpoint");
        }
    }

    /** 恒抛异常 handler（重试/耗尽场景共用） */
    @Task("t-fail")
    static class FailingHandler implements TaskHandler {
        @Override
        public String taskType() {
            return "t-fail";
        }

        @Override
        public String execute(TaskContext ctx) {
            throw new RuntimeException("boom");
        }
    }

    /** 阻塞至释放/中断的 handler（看门狗超时场景） */
    @Task("t-block")
    static class BlockingHandler implements TaskHandler {
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch started = new CountDownLatch(1);
        final AtomicBoolean interrupted = new AtomicBoolean(false);

        @Override
        public String taskType() {
            return "t-block";
        }

        @Override
        public String execute(TaskContext ctx) {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                interrupted.set(true);
                throw new IllegalStateException("interrupted", e);
            }
            return "{}";
        }
    }

    @Mock
    private AsyncTaskMapper mapper;
    @Mock
    private TaskFailureListener listener;

    private AsyncTaskEngine engine;

    private AsyncTaskProperties properties() {
        AsyncTaskProperties props = new AsyncTaskProperties();
        props.getExecutor().setConcurrency(4);
        return props;
    }

    /** 监听器 provider：传 null 表示宿主无任何 TaskFailureListener 实现 */
    private ObjectProvider<TaskFailureListener> listeners(TaskFailureListener... impls) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        for (int i = 0; i < impls.length; i++) {
            beans.addBean("listener" + i, impls[i]);
        }
        return beans.getBeanProvider(TaskFailureListener.class);
    }

    /** 注册表直建（绕过 Spring 容器；单 handler 场景） */
    private TaskHandlerRegistry registryOf(TaskHandler handler) {
        TaskHandlerRegistry registry = new TaskHandlerRegistry(List.of(handler));
        registry.afterSingletonsInstantiated();
        return registry;
    }

    private AsyncTaskEngine engineOf(TaskHandler handler, ObjectProvider<TaskFailureListener> listeners) {
        return new AsyncTaskEngine(mapper, registryOf(handler), listeners, properties(),
                Clock.systemDefaultZone(), new ExecutorIdentity(ME));
    }

    private AsyncTask task(long id, String type, int retryCount, int maxRetries) {
        AsyncTask task = new AsyncTask();
        task.setId(id);
        task.setTaskType(type);
        task.setRetryCount(retryCount);
        task.setMaxRetries(maxRetries);
        task.setTimeoutSeconds(600);
        return task;
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.shutdownNow();
        }
    }

    /** 简易轮询等待（无 Awaitility 依赖；超时返回末次判定值由调用方断言） */
    private static boolean awaitTrue(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            TimeUnit.MILLISECONDS.sleep(20);
        }
        return condition.getAsBoolean();
    }

    @Test
    void run_successWritesTerminalWithOwnExecutorId() {
        engine = engineOf(new OkHandler(), listeners());
        engine.run(task(1L, "t-ok", 0, 3));
        verify(mapper).updateTerminal(1L, AsyncTask.StatusEnum.SUCCESS.getCode(), null, "{\"processed\": 5}", ME);
        verify(mapper, never()).requeueFailed(anyLong(), any());
    }

    @Test
    void run_canceledExceptionWritesCancelTerminal() {
        engine = engineOf(new CancelHandler(), listeners());
        engine.run(task(2L, "t-cancel", 0, 3));
        verify(mapper).updateTerminal(2L, AsyncTask.StatusEnum.CANCELED.getCode(), null, null, ME);
    }

    @Test
    void run_failureWithRetriesLeft_requeuesWithOwnExecutorId() {
        engine = engineOf(new FailingHandler(), listeners());
        engine.run(task(3L, "t-fail", 1, 3));
        verify(mapper).requeueFailed(3L, ME);
        verify(mapper, never()).updateTerminal(anyLong(), anyInt(), any(), any(), any());
    }

    @Test
    void run_retriesExhausted_failsTerminalAndAlerts() {
        when(mapper.updateTerminal(4L, AsyncTask.StatusEnum.FAILED.getCode(), "boom", null, ME)).thenReturn(1);
        engine = engineOf(new FailingHandler(), listeners(listener));
        engine.run(task(4L, "t-fail", 3, 3));
        verify(mapper).updateTerminal(4L, AsyncTask.StatusEnum.FAILED.getCode(), "boom", null, ME);
        verify(listener).onTerminalFailure(any(AsyncTask.class), eq("boom"));
    }

    /** 手动重试把 retry_count 顶过 max 后再失败：终态照写但告警不重发（每任务一次） */
    @Test
    void run_manualRetryOverMax_failsTerminalWithoutReAlert() {
        when(mapper.updateTerminal(5L, AsyncTask.StatusEnum.FAILED.getCode(), "boom", null, ME)).thenReturn(1);
        engine = engineOf(new FailingHandler(), listeners(listener));
        engine.run(task(5L, "t-fail", 4, 3));
        verify(mapper).updateTerminal(5L, AsyncTask.StatusEnum.FAILED.getCode(), "boom", null, ME);
        verify(listener, never()).onTerminalFailure(any(), any());
    }

    /** 终态写落空（看门狗/判死已先行判失败）：不重发告警 */
    @Test
    void run_terminalWriteLostRace_noAlert() {
        when(mapper.updateTerminal(6L, AsyncTask.StatusEnum.FAILED.getCode(), "boom", null, ME)).thenReturn(0);
        engine = engineOf(new FailingHandler(), listeners(listener));
        engine.run(task(6L, "t-fail", 3, 3));
        verify(listener, never()).onTerminalFailure(any(), any());
    }

    /** 监听器抛异常：引擎兜底吞掉，不影响终态推进与执行线程 */
    @Test
    void run_listenerThrows_swallowed() {
        when(mapper.updateTerminal(7L, AsyncTask.StatusEnum.FAILED.getCode(), "boom", null, ME)).thenReturn(1);
        doThrow(new RuntimeException("notify down")).when(listener).onTerminalFailure(any(), any());
        engine = engineOf(new FailingHandler(), listeners(listener));
        assertThatCode(() -> engine.run(task(7L, "t-fail", 3, 3))).doesNotThrowAnyException();
    }

    /** 宿主无监听器实现：终态照写，不报错（组件不强加告警通道） */
    @Test
    void run_noListener_failsTerminalQuietly() {
        when(mapper.updateTerminal(8L, AsyncTask.StatusEnum.FAILED.getCode(), "boom", null, ME)).thenReturn(1);
        engine = engineOf(new FailingHandler(), listeners());
        assertThatCode(() -> engine.run(task(8L, "t-fail", 3, 3))).doesNotThrowAnyException();
    }

    /** 看门狗：只处理数据库判超时（listOwnTimedOutIds 返回）且仍在本机运行表中的行；未超时的行不读不写 */
    @Test
    void checkTimeouts_onlyProcessesDbTimedOutIdsInRunningTable() throws Exception {
        BlockingHandler blocking = new BlockingHandler();
        engine = engineOf(blocking, listeners(listener));
        AsyncTask timedOut = runningTask(9L, "t-block", 3, 3);
        AsyncTask healthy = runningTask(10L, "t-block", 0, 3);
        engine.dispatch(timedOut);
        engine.dispatch(healthy);
        assertThat(awaitTrue(() -> blocking.started.getCount() == 0)).isTrue();

        when(mapper.listOwnTimedOutIds(ME)).thenReturn(List.of(9L));
        when(mapper.findById(9L)).thenReturn(timedOut);
        when(mapper.updateTerminal(9L, AsyncTask.StatusEnum.FAILED.getCode(), "执行超时", null, ME)).thenReturn(1);
        engine.checkTimeouts();

        verify(mapper).updateTerminal(9L, AsyncTask.StatusEnum.FAILED.getCode(), "执行超时", null, ME);
        verify(listener).onTerminalFailure(any(AsyncTask.class), eq("执行超时"));
        verify(mapper, never()).findById(10L);
        verify(mapper, never()).updateTerminal(eq(10L), anyInt(), any(), any(), any());
        assertThat(engine.runningTasks).doesNotContainKey(9L).containsKey(10L);
        assertThat(awaitTrue(blocking.interrupted::get)).isTrue();
        blocking.release.countDown();
    }

    @Test
    void checkTimeouts_timedOutIdNotInRunningTable_skipped() {
        engine = engineOf(new OkHandler(), listeners(listener));
        when(mapper.listOwnTimedOutIds(ME)).thenReturn(List.of(11L));
        engine.checkTimeouts();
        verify(mapper, never()).findById(anyLong());
        verify(mapper, never()).updateTerminal(anyLong(), anyInt(), any(), any(), any());
        verify(listener, never()).onTerminalFailure(any(), any());
    }

    @Test
    void checkTimeouts_dbReturnsNothing_noRowAccess() {
        engine = engineOf(new OkHandler(), listeners());
        engine.runningTasks.put(12L, new FutureTask<>(() -> null));
        when(mapper.listOwnTimedOutIds(ME)).thenReturn(List.of());
        engine.checkTimeouts();
        verify(mapper, never()).findById(anyLong());
        assertThat(engine.runningTasks).containsKey(12L);
    }

    /** 看门狗终态写落空（他方已判）：不告警 */
    @Test
    void checkTimeouts_terminalWriteLostRace_noAlert() {
        engine = engineOf(new OkHandler(), listeners(listener));
        AsyncTask timedOut = runningTask(13L, "t-ok", 3, 3);
        engine.runningTasks.put(13L, new FutureTask<>(() -> null));
        when(mapper.listOwnTimedOutIds(ME)).thenReturn(List.of(13L));
        when(mapper.findById(13L)).thenReturn(timedOut);
        when(mapper.updateTerminal(13L, AsyncTask.StatusEnum.FAILED.getCode(), "执行超时", null, ME)).thenReturn(0);
        engine.checkTimeouts();
        verify(listener, never()).onTerminalFailure(any(), any());
        assertThat(engine.runningTasks).doesNotContainKey(13L);
    }

    /** 手动重试后（retry_count>max）超时：终态照写但不重发 */
    @Test
    void checkTimeouts_manualRetryOverMax_noAlert() {
        engine = engineOf(new OkHandler(), listeners(listener));
        AsyncTask timedOut = runningTask(14L, "t-ok", 4, 3);
        engine.runningTasks.put(14L, new FutureTask<>(() -> null));
        when(mapper.listOwnTimedOutIds(ME)).thenReturn(List.of(14L));
        when(mapper.findById(14L)).thenReturn(timedOut);
        when(mapper.updateTerminal(14L, AsyncTask.StatusEnum.FAILED.getCode(), "执行超时", null, ME)).thenReturn(1);
        engine.checkTimeouts();
        verify(mapper).updateTerminal(14L, AsyncTask.StatusEnum.FAILED.getCode(), "执行超时", null, ME);
        verify(listener, never()).onTerminalFailure(any(), any());
    }

    /** 僵尸判死路径：终态写归属条件用行自带 executor_id（不是本机身份），判定与告警走同一方法 */
    @Test
    void failTerminal_zombieRow_usesRowExecutorId() {
        engine = engineOf(new OkHandler(), listeners(listener));
        AsyncTask zombie = runningTask(15L, "t-ok", 3, 3);
        zombie.setExecutorId("dead-node:9202");
        when(mapper.updateTerminal(15L, AsyncTask.StatusEnum.FAILED.getCode(), "执行超时（僵尸兜底）", null, "dead-node:9202"))
                .thenReturn(1);
        boolean killed = engine.failTerminal(zombie, "执行超时（僵尸兜底）", zombie.getExecutorId());
        assertThat(killed).isTrue();
        verify(listener).onTerminalFailure(zombie, "执行超时（僵尸兜底）");
    }

    /** 停机交接顺序：shutdown → awaitTermination → requeueOwnRunning(本机) → shutdownNow（先交接再中断，顺序不可换） */
    @Test
    void shutdownGracefully_shutdownAwaitRequeueThenShutdownNow() throws Exception {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        ThreadPoolExecutor spyPool = org.mockito.Mockito.spy(pool);
        engine = new AsyncTaskEngine(mapper, registryOf(new OkHandler()), listeners(), properties(),
                Clock.systemDefaultZone(), new ExecutorIdentity(ME), spyPool);
        when(spyPool.awaitTermination(30, TimeUnit.SECONDS)).thenReturn(true);
        when(mapper.requeueOwnRunning(ME)).thenReturn(2);

        engine.shutdownGracefully();

        InOrder order = inOrder(spyPool, mapper);
        order.verify(spyPool).shutdown();
        order.verify(spyPool).awaitTermination(30, TimeUnit.SECONDS);
        order.verify(mapper).requeueOwnRunning(ME);
        order.verify(spyPool).shutdownNow();
    }

    /** 交接 SQL 失败不阻断停机：仍走到 shutdownNow（残留行由启动恢复/僵尸判死兜底） */
    @Test
    void shutdownGracefully_requeueFailure_stillShutdownNow() throws Exception {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        ThreadPoolExecutor spyPool = org.mockito.Mockito.spy(pool);
        engine = new AsyncTaskEngine(mapper, registryOf(new OkHandler()), listeners(), properties(),
                Clock.systemDefaultZone(), new ExecutorIdentity(ME), spyPool);
        when(spyPool.awaitTermination(30, TimeUnit.SECONDS)).thenReturn(true);
        when(mapper.requeueOwnRunning(ME)).thenThrow(new RuntimeException("db down"));

        assertThatCode(engine::shutdownGracefully).doesNotThrowAnyException();
        verify(spyPool).shutdown();
        verify(spyPool).shutdownNow();
    }

    /** 终态写未命中：failTerminal 返回 false 且不回调监听器 */
    @Test
    void failTerminal_lostRace_returnsFalseWithoutAlert() {
        engine = engineOf(new OkHandler(), listeners(listener));
        AsyncTask row = runningTask(16L, "t-ok", 3, 3);
        when(mapper.updateTerminal(eq(16L), eq(AsyncTask.StatusEnum.FAILED.getCode()), eq("x"), isNull(), eq(ME)))
                .thenReturn(0);
        assertThat(engine.failTerminal(row, "x", ME)).isFalse();
        verify(listener, never()).onTerminalFailure(any(), any());
    }

    private AsyncTask runningTask(long id, String type, int retryCount, int maxRetries) {
        AsyncTask task = task(id, type, retryCount, maxRetries);
        task.setStatus(AsyncTask.StatusEnum.RUNNING.getCode());
        task.setExecutorId(ME);
        return task;
    }
}
