package com.cloudai.common.asynctask.engine;

import com.cloudai.common.asynctask.config.AsyncTaskProperties;
import com.cloudai.common.asynctask.config.ExecutorIdentity;
import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * DB 轮询认领循环：SmartLifecycle 自管单线程调度（秒级认领是服务内建运行机制，不属 xxl-job 治理域，
 * Spring 计划任务注解仓规禁用）。
 * 启动先做本机恢复（上一次生命周期遗留的、带本机身份的执行中行重置回排队），再按 pollIntervalMs 周期认领：
 * 容量=并发上限-本机运行数 → 取排队候选 → CAS 条件写认领 → 回查本批行派发执行池；每轮顺带本机看门狗。
 * 停机顺序：先停调度（不再认领新行）→ 引擎优雅交接（等在途 → 回队 → 中断）。
 *
 * 循环拉取异步任务
 * spring 容器启动后启动本节点定时任务
 */
@Slf4j
public class PollingLoop implements SmartLifecycle {

    /** 轮询间隔下限：更密只会空转打满数据库连接，属配置错误 */
    static final long MIN_POLL_INTERVAL_MS = 100L;

    private final AsyncTaskMapper mapper;
    private final AsyncTaskEngine engine;
    private final AsyncTaskProperties properties;
    private final ExecutorIdentity identity;

    /** 认领调度器（单线程守护）；包可见供同包单测断言停机顺序 */
    ScheduledExecutorService scheduler;

    private volatile boolean running = false;

    public PollingLoop(AsyncTaskMapper mapper, AsyncTaskEngine engine, AsyncTaskProperties properties,
                       ExecutorIdentity identity) {
        this.mapper = mapper;
        this.engine = engine;
        this.properties = properties;
        this.identity = identity;
    }

    /**
     * 容器回调启动
     */
    @Override
    public void start() {
        long interval = properties.getPollIntervalMs();
        if (interval < MIN_POLL_INTERVAL_MS) {
            throw new IllegalArgumentException("cloud.common.async-task.poll-interval-ms 不得小于 "
                    + MIN_POLL_INTERVAL_MS + "ms: " + interval);
        }

        // 服务启动的时候把（1-执行中）僵尸任务，重新设置状态为0-待执行（排队），重新执行
        recoverOwnRows();
        // 创建线程池
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "async-task-polling");
            thread.setDaemon(true);
            return thread;
        });

        // 定时调度
        scheduler.scheduleWithFixedDelay(this::pollOnce, interval, interval, TimeUnit.MILLISECONDS);
        running = true;
        log.info("任务轮询循环已启动: intervalMs={}, concurrency={}, executorId={}",
                interval, properties.getExecutor().getConcurrency(), identity.getId());
    }

    /** 启动恢复只动本机身份的行；SQL 失败不阻断宿主启动（残留行由本机看门狗/僵尸判死兜底） */
    private void recoverOwnRows() {
        try {
            int recovered = mapper.requeueOwnRunning(identity.getId());
            if (recovered > 0) {
                log.info("启动恢复: {} 个本机遗留的执行中任务重置回排队（at-least-once 重跑）", recovered);
            }
        } catch (Exception e) {
            log.error("启动恢复 SQL 失败（不影响启动，遗留行由看门狗/僵尸判死兜底）", e);
        }
    }

    @Override
    public void stop() {
        running = false;
        ScheduledExecutorService current = scheduler;
        if (current == null) {
            // 从未 start 过：无事可做
            return;
        }
        current.shutdownNow();
        engine.shutdownGracefully();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** 单趟认领（异常必须吞——scheduleWithFixedDelay 任务抛异常会终止后续调度） */
    void pollOnce() {
        try {
            engine.checkTimeouts();
            int capacity = properties.getExecutor().getConcurrency() - engine.runningCount();
            if (capacity <= 0) {
                return;
            }
            List<Long> candidates = mapper.listQueuedIds(capacity);
            if (candidates.isEmpty()) {
                return;
            }
            String executorId = identity.getId();
            int claimed = mapper.claimTasks(candidates, executorId);
            if (claimed == 0) {
                return;
            }
            // 获取任务
            List<AsyncTask> tasks = mapper.listClaimed(candidates, executorId);
            // 分发任务-执行
            tasks.forEach(engine::dispatch);
        } catch (Exception e) {
            log.error("任务轮询单趟异常（不影响后续调度）", e);
        }
    }
}
