package com.cloudai.aggregate.vo;

import com.cloudai.system.api.domain.AsyncTaskCountVo;
import lombok.Data;

import java.io.Serializable;
import java.util.List;

/**
 * 异步任务总览出参（契约 2026-12-03-async-task-component-api §8）：每个配置的服务一段 + 各状态计数合计。
 * 整体恒 HTTP 200 + code 200，段内自述状态（status ≠ 200 的段不计入 total——有段失败时合计为部分值）。
 */
@Data
public class AsyncTaskOverviewVo implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 各服务段（顺序 = 聚合配置顺序） */
    private List<AsyncTaskSectionVo> services;

    /** 只对 status=200 的段求和的各状态计数 */
    private AsyncTaskCountVo total;
}
