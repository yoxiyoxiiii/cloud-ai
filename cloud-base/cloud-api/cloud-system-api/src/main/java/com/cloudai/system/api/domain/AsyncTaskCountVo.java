package com.cloudai.system.api.domain;

import lombok.Data;

import java.io.Serializable;

/**
 * 异步任务五状态计数出参镜像（契约 2026-12-03-async-task-component-api §8 total / §6 计数字段）。
 * 字段与组件 com.cloudai.common.asynctask.domain.AsyncTaskCountVo 逐字一致（6 字段 Integer——计数是 JSON number）；
 * 不带任何注解，聚合透传场景纯转发 JSON。字段漂移检查基准：cloud-aggregate 的守护测试字段清单断言。
 */
@Data
public class AsyncTaskCountVo implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 排队行数 */
    private Integer queued;

    /** 执行中行数 */
    private Integer running;

    /** 成功行数 */
    private Integer success;

    /** 失败行数 */
    private Integer failed;

    /** 已取消行数 */
    private Integer canceled;

    /** 五者之和 */
    private Integer total;
}
