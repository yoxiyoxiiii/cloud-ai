package com.cloudai.common.asynctask.engine;

import com.cloudai.common.asynctask.config.AsyncTaskProperties;
import com.cloudai.common.asynctask.config.ExecutorIdentity;
import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.cloudai.common.asynctask.spi.TaskCanceledException;
import com.cloudai.common.asynctask.spi.TaskContext;
import com.cloudai.common.asynctask.spi.TaskFailureListener;
import com.cloudai.common.asynctask.spi.TaskHandler;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 任务执行引擎：认领行派发执行池，包装 handler 调用做终态分类——
 * 正常返回=成功(2)/TaskCanceledException=取消(4)/异常=自动重试或失败(3+告警)；
 * 本机看门狗按数据库时钟找超时的本机行，中断线程并判失败。
 * 状态推进全部单语句条件 UPDATE（WHERE status=1 AND executor_id=本机）：看门狗、执行线程、停机交接竞争时空更新无害。
 * 三条失败终态路径（异常耗尽 / 看门狗超时 / 僵尸判死）统一走 failTerminal——「首次终态失败只告警一次」在那里成立。
 */
@Slf4j
public class AsyncTaskEngine {

    /** error_msg 列宽（VARCHAR(1000)），异常摘要截断 */
    private static final int ERROR_MSG_MAX_LEN = 1000;

    /** 本机看门狗判死文案 */
    static final String TIMEOUT_REASON = "执行超时";

    private final AsyncTaskMapper mapper;
    private final TaskHandlerRegistry registry;
    private final ObjectProvider<TaskFailureListener> listeners;
    private final AsyncTaskProperties properties;
    private final Clock clock;
    private final ExecutorIdentity identity;
    private final ThreadPoolExecutor executor;

    /** 本机运行表：taskId → Future（看门狗超时中断用；只含本机认领的在途任务）。
     *  包可见：同包单测直接断言运行表收拢行为。 */
    final Map<Long, Future<?>> runningTasks = new ConcurrentHashMap<>();

    @Autowired
    public AsyncTaskEngine(AsyncTaskMapper mapper, TaskHandlerRegistry registry,
                           ObjectProvider<TaskFailureListener> listeners,
                           AsyncTaskProperties properties, Clock clock, ExecutorIdentity identity) {
        this(mapper, registry, listeners, properties, clock, identity, newExecutor(properties));
    }

    /** 指定线程池的构造（同包单测用 spy 池验证停机顺序） */
    AsyncTaskEngine(AsyncTaskMapper mapper, TaskHandlerRegistry registry,
                    ObjectProvider<TaskFailureListener> listeners,
                    AsyncTaskProperties properties, Clock clock, ExecutorIdentity identity,
                    ThreadPoolExecutor executor) {
        this.mapper = mapper;
        this.registry = registry;
        this.listeners = listeners;
        this.properties = properties;
        this.clock = clock;
        this.identity = identity;
        this.executor = executor;
    }

    /** core = max = concurrency；队列满时调用方线程自己跑（认领侧容量计算为主限流，CallerRuns 只是兜底不丢任务） */
    private static ThreadPoolExecutor newExecutor(AsyncTaskProperties properties) {
        int concurrency = properties.getExecutor().getConcurrency();
        return new ThreadPoolExecutor(concurrency, concurrency, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(concurrency * 2), new ThreadPoolExecutor.CallerRunsPolicy());
    }

    /** 本机运行数（轮询容量=并发上限-运行数） */
    public int runningCount() {
        return runningTasks.size();
    }

    /** 本机执行器身份（轮询认领、启动恢复、停机交接共用） */
    public String executorId() {
        return identity.getId();
    }

    /** 派发认领行到执行池：先把 Future 登记进运行表再 execute——submit 返回后再登记会有
     *  「任务已跑完收拢、登记才到」的窗口，留下永不过期的陈旧条目，看门狗与停机交接都会被它误导 */
    public void dispatch(AsyncTask task) {
        FutureTask<Void> future = new FutureTask<>(() -> {
            run(task);
            return null;
        });
        runningTasks.put(task.getId(), future);
        try {
            // 线程池异步任务执行
            executor.execute(future);
        } catch (RuntimeException e) {
            runningTasks.remove(task.getId());
            throw e;
        }
    }

    /** 单任务执行包装（终态分类推进）；包内可见供单测直调同步路径 */
    void run(AsyncTask task) {
        String executorId = identity.getId();
        TaskContext ctx = new TaskContext(task.getId(), task.getParams(), executorId, mapper,
                properties.getProgressThrottleMs(), clock);
        try {
            TaskHandler handler = registry.get(task.getTaskType());
            String result = handler.execute(ctx);
            mapper.updateTerminal(task.getId(), AsyncTask.StatusEnum.SUCCESS.getCode(), null, result, executorId);
        } catch (TaskCanceledException e) {
            mapper.updateTerminal(task.getId(), AsyncTask.StatusEnum.CANCELED.getCode(), null, null, executorId);
            log.info("任务已取消: id={}, type={}", task.getId(), task.getTaskType());
        } catch (Exception e) {
            handleFailure(task, e);
        } finally {
            runningTasks.remove(task.getId());
        }
    }

    /** 执行异常处置：重试未耗尽重置回队尾（自动重试，不告警），耗尽则失败终态 + 首次告警 */
    private void handleFailure(AsyncTask task, Exception e) {
        log.error("任务执行异常: id={}, type={}, retry={}/{}",
                task.getId(), task.getTaskType(), task.getRetryCount(), task.getMaxRetries(), e);
        if (task.getRetryCount() < task.getMaxRetries()) {
            mapper.requeueFailed(task.getId(), identity.getId());
            return;
        }
        String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        failTerminal(task, reason, identity.getId());
    }

    /**
     * 统一失败终态方法（异常耗尽 / 看门狗超时 / 僵尸判死三路径共用）：条件写 1→3，
     * 命中（affected&gt;0）且 retry_count&lt;=max_retries 才回调监听器——状态 1→3 只发生一次，命中也只发生一次；
     * 手动重试会把计数顶过 max，再失败不重发（同任务一次）。看门狗与执行线程传本机身份，僵尸判死传行自带身份。
     *
     * @return 本方是否完成了终态写（false=他方已判，不再告警）
     */
    public boolean failTerminal(AsyncTask task, String reason, String executorId) {
        String message = truncate(reason);
        int affected = mapper.updateTerminal(task.getId(), AsyncTask.StatusEnum.FAILED.getCode(), message, null, executorId);
        if (affected == 0) {
            return false;
        }
        log.error("任务终态失败: id={}, type={}, reason={}", task.getId(), task.getTaskType(), message);
        if (task.getRetryCount() != null && task.getMaxRetries() != null
                && task.getRetryCount() <= task.getMaxRetries()) {
            notifyFailure(task, message);
        }
        return true;
    }

    /** 回调全部宿主监听器；监听器抛异常只记日志（告警软失败，不阻断终态推进与执行线程） */
    private void notifyFailure(AsyncTask task, String reason) {
        listeners.orderedStream().forEach(listener -> {
            try {
                listener.onTerminalFailure(task, reason);
            } catch (Exception e) {
                log.error("任务失败告警回调异常（已吞）: id={}, listener={}",
                        task.getId(), listener.getClass().getName(), e);
            }
        });
    }

    /** 本机看门狗（轮询线程每轮顺带）：数据库按库时钟判超时的本机行 ∩ 本机运行表 → 中断线程 + 失败终态；
     *  不在运行表的超时 id（执行线程已收拢/行已被交接）跳过，不动别节点的行 */
    public void checkTimeouts() {
        List<Long> timedOutIds = mapper.listOwnTimedOutIds(identity.getId());
        for (Long taskId : timedOutIds) {
            Future<?> future = runningTasks.remove(taskId);
            if (future == null) {
                continue;
            }
            future.cancel(true);
            AsyncTask row = mapper.findById(taskId);
            if (row != null) {
                failTerminal(row, TIMEOUT_REASON, identity.getId());
            }
        }
    }

    /**
     * 优雅停机（交接优先）：停接单 → 等在途 handler 跑完（上限 shutdown-wait-seconds）→ 仍执行中的本机行交接回队
     * → 中断剩余线程。顺序不可换：先交接再中断，被中断副本的后续写因归属条件落空。
     * 交接 SQL 失败不阻断停机（残留行由下次启动恢复/僵尸判死兜底）。
     */
    public void shutdownGracefully() {
        executor.shutdown();
        try {
            boolean finished = executor.awaitTermination(properties.getShutdownWaitSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                log.warn("停机等待在途任务超时（{}s），未完成任务交接回队", properties.getShutdownWaitSeconds());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            int handedOver = mapper.requeueOwnRunning(identity.getId());
            if (handedOver > 0) {
                log.info("停机交接: {} 个在途任务重置回排队（由重启后的本机或其它节点接手）", handedOver);
            }
        } catch (Exception e) {
            log.error("停机交接 SQL 失败，残留执行中行由启动恢复/僵尸判死兜底", e);
        }
        executor.shutdownNow();
    }

    /** 兜底强制停机（容器销毁阶段）：正常停机走 PollingLoop.stop → shutdownGracefully，这里只保证线程池不泄漏 */
    @PreDestroy
    public void shutdownNow() {
        executor.shutdownNow();
    }

    private String truncate(String msg) {
        return msg.length() <= ERROR_MSG_MAX_LEN ? msg : msg.substring(0, ERROR_MSG_MAX_LEN);
    }
}
