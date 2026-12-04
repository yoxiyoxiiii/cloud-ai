package com.cloudai.common.asynctask.spi;

import com.cloudai.common.asynctask.domain.AsyncTask;

/**
 * 任务首次终态失败回调 SPI（宿主可选实现）：任务首次进入终态失败——自动重试耗尽 / 本机看门狗超时 / 僵尸判死——
 * 时由引擎回调；三条路径经引擎同一方法判定（状态 1→3 的条件写命中且 retry_count 不超过 max_retries），同任务最多一次。
 * 实现必须自吞异常（软失败：告警不阻断终态推进、不重试），引擎侧另有一层 catch 兜底。
 * 宿主无实现时引擎只记 error 日志（组件不强加告警通道）。
 */
public interface TaskFailureListener {

    /**
     * 任务到达终态失败。
     *
     * @param task   判定时的任务行（可能尚带执行中状态值，终态已由引擎写入）
     * @param reason 失败原因（异常摘要 / 超时说明，已按 error_msg 列宽截断）
     */
    void onTerminalFailure(AsyncTask task, String reason);
}
