package com.cloudai.common.asynctask.domain;

import lombok.Data;

import java.io.Serializable;

/**
 * 任务状态计数 VO（契约 2026-12-03-async-task-component-api §8）：五状态行数 + 合计。
 * 计数是 JSON number（Integer 不经全局 Long→String 转换）。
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
