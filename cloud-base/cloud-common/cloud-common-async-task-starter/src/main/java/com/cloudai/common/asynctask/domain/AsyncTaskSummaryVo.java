package com.cloudai.common.asynctask.domain;

import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serializable;

/**
 * 服务摘要 VO（契约 2026-12-03-async-task-component-api §6）：五状态计数 + 提供方服务名，共 7 字段。
 * 这是跨服务、跨语言的对齐物（聚合服务经 Feign 镜像消费；契约要求纯字段），字段清单冻结在守护测试。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class AsyncTaskSummaryVo extends AsyncTaskCountVo {

    private static final long serialVersionUID = 1L;

    /** 提供方服务名（spring.application.name） */
    private String service;
}
