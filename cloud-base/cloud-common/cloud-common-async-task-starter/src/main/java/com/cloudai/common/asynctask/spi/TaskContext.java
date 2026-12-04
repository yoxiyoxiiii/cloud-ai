package com.cloudai.common.asynctask.spi;

import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;

import java.io.IOException;
import java.time.Clock;

/**
 * handler 执行上下文：进度上报（节流写库）+ 协作式取消检查 + 参数解析。
 * 每次执行新建实例，非线程安全（单任务单线程）。持有本机执行器身份 executorId：进度写与取消检查点都按它比对归属，
 * 行被别的执行器接手（停机交接后重新认领）时本机旧副本立刻停，进度写也落空。
 */
public class TaskContext {

    /** 进度上限（百分比语义） */
    private static final int PROGRESS_MAX = 100;

    private static final ObjectMapper JSON = new ObjectMapper();

    @Getter
    private final long taskId;

    /** 提交参数 JSON 原文（可空），handler 经 paramsAs 按类型自解析 */
    private final String params;

    /** 本机执行器身份（归属比对键） */
    private final String executorId;

    private final AsyncTaskMapper mapper;

    /** 进度写库节流间隔（毫秒） */
    private final long throttleMs;

    private final Clock clock;

    /** 上次进度写库时刻（-1=尚未写过），与 throttleMs 联合节流 */
    private long lastWriteAt = -1;

    public TaskContext(long taskId, String params, String executorId, AsyncTaskMapper mapper, long throttleMs, Clock clock) {
        this.taskId = taskId;
        this.params = params;
        this.executorId = executorId;
        this.mapper = mapper;
        this.throttleMs = throttleMs;
        this.clock = clock;
    }

    /**
     * 上报进度（0-100 自动钳位）：距上次写库 ≥ 节流间隔或已达 100% 才落库，
     * 防千条批量任务打满 UPDATE；条件写仅执行中且归属本机的行生效（终态后/交接后迟到的进度为空更新）。
     */
    public void reportProgress(int percent, String phase) {
        int pct = Math.max(0, Math.min(PROGRESS_MAX, percent));
        long now = clock.millis();
        boolean throttled = lastWriteAt >= 0 && now - lastWriteAt < throttleMs && pct < PROGRESS_MAX;
        if (throttled) {
            return;
        }
        mapper.updateProgress(taskId, pct, phase, executorId);
        lastWriteAt = now;
    }

    /**
     * 协作式取消检查点：查库判定——已请求取消、行已不在执行中（超时判死/终态/被清理）、
     * 或行归属已是别的执行器（交接后被重新认领）均抛 TaskCanceledException 停止后续工作；
     * 不检查取消的坏 handler 由超时兜底。
     */
    public void checkCanceled() {
        AsyncTask row = mapper.findById(taskId);
        if (row == null) {
            throw new TaskCanceledException("任务已请求取消或不再执行中: " + taskId);
        }
        boolean cancelFlagged = row.getCancelRequested() != null && row.getCancelRequested() == 1;
        boolean notRunning = row.getStatus() == null || row.getStatus() != AsyncTask.StatusEnum.RUNNING.getCode();
        if (cancelFlagged || notRunning) {
            throw new TaskCanceledException("任务已请求取消或不再执行中: " + taskId);
        }
        boolean ownedByOther = row.getExecutorId() != null && !row.getExecutorId().isBlank()
                && !row.getExecutorId().equals(executorId);
        if (ownedByOther) {
            throw new TaskCanceledException("任务归属已转移至其它执行器，本机副本停止: " + taskId
                    + " owner=" + row.getExecutorId());
        }
    }

    /** 参数按类型解析（params 为 null 时返回全默认值实例） */
    public <T> T paramsAs(Class<T> type) {
        if (params == null || params.isBlank()) {
            try {
                return JSON.readValue("{}", type);
            } catch (IOException e) {
                throw new IllegalArgumentException("参数解析失败", e);
            }
        }
        try {
            return JSON.readValue(params, type);
        } catch (IOException e) {
            throw new IllegalArgumentException("参数解析失败: " + params, e);
        }
    }
}
