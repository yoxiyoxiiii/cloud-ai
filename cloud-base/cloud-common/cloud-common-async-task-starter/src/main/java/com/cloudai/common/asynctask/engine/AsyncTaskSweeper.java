package com.cloudai.common.asynctask.engine;

import com.cloudai.common.asynctask.config.AsyncTaskProperties;
import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 清扫单趟两件事：① 僵尸执行中行兜底判死——任意节点的执行中行超过「超时秒数 + 宽限秒数」仍执行中，
 * 说明归属节点已死或其看门狗漏网，这是唯一不依赖本机运行表的跨实例超时兜底；
 * ② 终态行保留期物理清理（分批 LIMIT，每轮推进一批）。
 * 判死走引擎统一失败终态方法（归属条件=行自带 executor_id、条件写命中才告警、手动重试顶过 max 不重发）。
 * 异常上抛：自管清扫线程记日志后继续调度；宿主若交回 xxl-job 治理（sweep-interval-ms=0 + job/ 薄壳调本方法），红记录可见。
 */
@Slf4j
@RequiredArgsConstructor
public class AsyncTaskSweeper {

    /** 僵尸判死单趟上限（执行中行数=并发上限量级，200 足够） */
    static final int ZOMBIE_BATCH = 200;

    /** 物理清理单趟批量（每轮一茬自然推进） */
    static final int DELETE_BATCH = 200;

    /** 判死 error_msg 文案（超时兜底形态） */
    static final String ZOMBIE_REASON = "执行超时（僵尸兜底）";

    private final AsyncTaskMapper mapper;
    private final AsyncTaskEngine engine;
    private final AsyncTaskProperties properties;
    private final Clock clock;

    /**
     * 清扫单趟：僵尸判死 + 过期终态清理
     *
     * @return {僵尸候选行数, 物理清理行数}
     */
    public int[] sweep() {
        int zombies = sweepZombies();
        int deleted = sweepExpired();
        return new int[]{zombies, deleted};
    }

    /** 僵尸兜底：宽限秒数取配置 zombie-grace-seconds；归属条件传行自带 executor_id（只改这条行，不加本机条件） */
    private int sweepZombies() {
        List<AsyncTask> zombies = mapper.listZombieRunning(ZOMBIE_BATCH, properties.getZombieGraceSeconds());
        for (AsyncTask zombie : zombies) {
            if (engine.failTerminal(zombie, ZOMBIE_REASON, zombie.getExecutorId())) {
                log.error("僵尸任务判死: id={}, type={}, start={}, timeout={}s",
                        zombie.getId(), zombie.getTaskType(), zombie.getStartTime(), zombie.getTimeoutSeconds());
            }
        }
        return zombies.size();
    }

    /** 终态行保留期物理清理（待处理/执行中行永不删）；截止点按天粒度用 JVM 时钟计算即可 */
    private int sweepExpired() {
        LocalDateTime cutoff = LocalDateTime.now(clock).minusDays(properties.getRetentionDays());
        return mapper.deleteTerminalBefore(cutoff, DELETE_BATCH);
    }
}
