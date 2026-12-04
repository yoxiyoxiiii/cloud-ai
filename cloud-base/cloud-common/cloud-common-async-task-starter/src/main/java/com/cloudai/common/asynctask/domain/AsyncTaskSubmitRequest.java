package com.cloudai.common.asynctask.domain;

import lombok.Data;

import java.io.Serializable;

/**
 * 进程内提交入参（契约 2026-12-03-async-task-component-api §9 逐字段）。
 * 组件不引校验注解依赖——必填与长度约束由提交器校验链以 6002/6001 落实（见 AsyncTaskSubmitService）。
 * 提交人由调用方从登录态取账号显式传入：引擎线程无登录态，不信任任何隐式上下文。
 */
@Data
public class AsyncTaskSubmitRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 任务类型码（本服务 @Task 注册键，≤50）；未注册 6001 */
    private String taskType;

    /** 任务参数：JSON 对象文本（如 "{\"total\":100}"），透传不解析、handler 按类型自解析；非 JSON 对象 6002 */
    private String params;

    /** 业务幂等键（≤100）：非空时与 taskType 库级唯一，已存在（任意状态）6003；终态后同 key 不可再提交（重跑走重试端点） */
    private String bizKey;

    /** 自动重试上限，默认 3（0-10，越界 6002） */
    private Integer maxRetries;

    /** 执行超时秒数，默认 600（10-86400，越界 6002） */
    private Integer timeoutSeconds;

    /** 提交人账号（必填，≤50；无登录态上下文由调用方自定标识） */
    private String submitBy;

    /** 提交来源服务名（≤50）；空则取 spring.application.name */
    private String submitSource;
}
