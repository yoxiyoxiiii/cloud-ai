package com.cloudai.common.asynctask.domain;

import lombok.Data;

import java.io.Serializable;

/**
 * 任务提交出参（契约 2026-12-03-async-task-component-api §7：宿主演示提交端点直接透出）。
 * taskId 为 Long，线上 JSON 按全局 Jackson 口径序列化为 string（防前端精度丢失）。
 */
@Data
public class AsyncTaskSubmitResult implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 任务 ID（后续查询/取消/重试凭据） */
    private Long taskId;

    public AsyncTaskSubmitResult() {
    }

    public AsyncTaskSubmitResult(Long taskId) {
        this.taskId = taskId;
    }
}
