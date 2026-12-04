package com.cloudai.common.asynctask.engine;

import com.cloudai.common.asynctask.config.AsyncTaskProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 清扫循环：SmartLifecycle 自管单线程守护调度，按 sweepIntervalMs 周期调 AsyncTaskSweeper.sweep()。
 * sweep-interval-ms=0 关闭自管清扫（bean 仍在、不运行）：宿主若想把清扫交回 xxl-job 治理，
 * 在 job/ 包写薄壳调 sweeper.sweep()；关闭期间僵尸判死与保留期清理都由宿主自行负责。
 * 首趟延迟=间隔：启动恢复与首轮判死之间留出窗口，别的节点重启中的行不被立刻判死。
 */
@Slf4j
@RequiredArgsConstructor
public class SweepLoop implements SmartLifecycle {

    private final AsyncTaskSweeper sweeper;
    private final AsyncTaskProperties properties;

    private ScheduledExecutorService scheduler;

    private volatile boolean running = false;

    @Override
    public void start() {
        long interval = properties.getSweepIntervalMs();
        if (interval <= 0) {
            log.info("异步任务自管清扫已关闭（sweep-interval-ms={}）：僵尸判死与保留期清理需宿主另行调度 AsyncTaskSweeper.sweep()",
                    interval);
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "async-task-sweep");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::sweepOnce, interval, interval, TimeUnit.MILLISECONDS);
        running = true;
        log.info("任务清扫循环已启动: intervalMs={}, zombieGraceSeconds={}, retentionDays={}",
                interval, properties.getZombieGraceSeconds(), properties.getRetentionDays());
    }

    /** 单趟清扫（异常必须吞——scheduleWithFixedDelay 任务抛异常会终止后续调度） */
    private void sweepOnce() {
        try {
            int[] result = sweeper.sweep();
            if (result[0] > 0 || result[1] > 0) {
                log.info("任务清扫: 僵尸判死候选={}, 物理清理={}", result[0], result[1]);
            }
        } catch (Exception e) {
            log.error("任务清扫单趟异常（不影响后续调度）", e);
        }
    }

    @Override
    public void stop() {
        running = false;
        ScheduledExecutorService current = scheduler;
        if (current != null) {
            current.shutdownNow();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
