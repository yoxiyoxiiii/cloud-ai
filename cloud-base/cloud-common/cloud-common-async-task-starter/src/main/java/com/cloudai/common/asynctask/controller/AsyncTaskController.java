package com.cloudai.common.asynctask.controller;

import com.cloudai.common.asynctask.domain.AsyncTaskDetailVo;
import com.cloudai.common.asynctask.domain.AsyncTaskPageQuery;
import com.cloudai.common.asynctask.domain.AsyncTaskSummaryVo;
import com.cloudai.common.asynctask.domain.AsyncTaskVo;
import com.cloudai.common.asynctask.service.AsyncTaskManageService;
import com.cloudai.common.asynctask.service.AsyncTaskQueryService;
import com.cloudai.common.core.domain.PageResult;
import com.cloudai.common.core.domain.R;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 异步任务管理面（契约 2026-12-03-async-task-component-api §1，组件内置、落宿主进程）：
 * 经网关 = {svc}/async-task/**（如 /system/async-task/page）。权限标识统一 task:asyncTask:*，不按服务拆
 * （每接一个宿主服务不加一批菜单）。/summary 与 /{id} 同为 GET：字面量路径优先于路径变量匹配。
 */
@RestController
@RequestMapping("/async-task")
@RequiredArgsConstructor
public class AsyncTaskController {

    private final AsyncTaskQueryService queryService;
    private final AsyncTaskManageService manageService;

    /** 分页查询（状态/类型/提交人筛选，含终态全生命周期；rows 按创建时间倒序） */
    @GetMapping("/page")
    @PreAuthorize("hasAuthority('task:asyncTask:list')")
    public R<PageResult<AsyncTaskVo>> page(AsyncTaskPageQuery query) {
        PageResult<AsyncTaskVo> page = queryService.pageList(query);
        return R.ok(page);
    }

    /** 任务详情（含 params/result 执行明细；不存在 6006） */
    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('task:asyncTask:list')")
    public R<AsyncTaskDetailVo> detail(@PathVariable("id") Long id) {
        AsyncTaskDetailVo detail = queryService.findById(id);
        return R.ok(detail);
    }

    /** 取消任务：排队中直接终态取消；执行中置协作取消标记（handler 检查点生效）；已终态 6004 */
    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('task:asyncTask:cancel')")
    public R<Void> cancel(@PathVariable("id") Long id) {
        manageService.cancel(id);
        return R.ok();
    }

    /** 手动重试：仅失败/已取消可重试，回排队重新执行（retry_count+1）；其它状态 6005 */
    @PostMapping("/{id}/retry")
    @PreAuthorize("hasAuthority('task:asyncTask:retry')")
    public R<Void> retry(@PathVariable("id") Long id) {
        manageService.retry(id);
        return R.ok();
    }

    /** 服务摘要（五状态行数 + 提供方服务名；聚合服务经用户头透传调用，语言无关形态） */
    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('task:asyncTask:list')")
    public R<AsyncTaskSummaryVo> summary() {
        AsyncTaskSummaryVo summary = queryService.findSummary();
        return R.ok(summary);
    }
}
