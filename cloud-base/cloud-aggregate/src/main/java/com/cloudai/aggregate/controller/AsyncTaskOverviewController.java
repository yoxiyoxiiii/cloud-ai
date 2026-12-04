package com.cloudai.aggregate.controller;

import com.cloudai.aggregate.service.AsyncTaskOverviewService;
import com.cloudai.aggregate.vo.AsyncTaskOverviewVo;
import com.cloudai.common.core.domain.R;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 异步任务总览聚合端点（契约 2026-12-03-async-task-component-api §8：登录即可无 perms，
 * 权限把关在段准入预判 + 下游 @PreAuthorize 双层；网关 /aggregate/async-task/summary）。
 */
@RestController
@RequiredArgsConstructor
public class AsyncTaskOverviewController {

    private final AsyncTaskOverviewService overviewService;

    /** 异步任务总览：各服务状态计数摘要并行汇总 + 只对 200 段求和的合计（段式失败状态） */
    @GetMapping("/async-task/summary")
    public R<AsyncTaskOverviewVo> summary() {
        AsyncTaskOverviewVo overview = overviewService.overview();
        return R.ok(overview);
    }
}
