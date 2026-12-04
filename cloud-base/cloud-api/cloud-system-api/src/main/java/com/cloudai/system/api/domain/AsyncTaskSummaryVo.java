package com.cloudai.system.api.domain;

import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 异步任务服务摘要出参镜像（契约 2026-12-03-async-task-component-api §6：复用宿主外部用户面
 * GET /async-task/summary）。字段与组件 com.cloudai.common.asynctask.domain.AsyncTaskSummaryVo 逐字一致
 * （6 个计数字段继承 + service，合计 7 字段）；不带任何注解。字段漂移检查基准：cloud-aggregate 的守护测试字段清单断言。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class AsyncTaskSummaryVo extends AsyncTaskCountVo {

    private static final long serialVersionUID = 1L;

    /** 提供方服务名（spring.application.name） */
    private String service;
}
