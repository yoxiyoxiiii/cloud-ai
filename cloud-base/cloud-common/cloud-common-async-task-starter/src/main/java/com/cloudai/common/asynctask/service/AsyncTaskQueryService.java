package com.cloudai.common.asynctask.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cloudai.common.asynctask.convert.AsyncTaskConvert;
import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.domain.AsyncTaskDetailVo;
import com.cloudai.common.asynctask.domain.AsyncTaskPageQuery;
import com.cloudai.common.asynctask.domain.AsyncTaskStatusCount;
import com.cloudai.common.asynctask.domain.AsyncTaskSummaryVo;
import com.cloudai.common.asynctask.domain.AsyncTaskVo;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.cloudai.common.core.domain.PageResult;
import com.cloudai.common.core.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 任务查询面（契约 2026-12-03-async-task-component-api §2/§3/§6）：分页、详情、服务摘要。只读不加事务。
 * 摘要的 service 名取 spring.application.name（宿主服务名，聚合服务据此标识每段的提供方）。
 */
@RequiredArgsConstructor
public class AsyncTaskQueryService {

    /** 错误码 6xxx 异步任务组件段（契约 §11） */
    private static final int ERR_TASK_NOT_FOUND = 6006;

    private final AsyncTaskMapper mapper;
    private final Environment environment;

    /** 分页查询（全部任务，含终态——流水不清理前的全生命周期可见） */
    public PageResult<AsyncTaskVo> pageList(AsyncTaskPageQuery query) {
        IPage<AsyncTask> page = mapper.pageList(new Page<>(query.getPageNum(), query.getPageSize()),
                query.getStatus(), query.getTaskType(), query.getSubmitBy());
        List<AsyncTaskVo> rows = page.getRecords().stream().map(AsyncTaskConvert::toVo).toList();
        return PageResult.of(page.getTotal(), rows);
    }

    /** 详情（含 params/result 执行明细） */
    public AsyncTaskDetailVo findById(Long id) {
        AsyncTask task = requireTask(id);
        return AsyncTaskConvert.toDetailVo(task);
    }

    /** 服务摘要：按状态分组计数折叠为五状态计数（缺状态计 0，total=五者之和），单条 GROUP BY 查询 */
    public AsyncTaskSummaryVo findSummary() {
        Map<Integer, Long> countsByStatus = new HashMap<>();
        for (AsyncTaskStatusCount count : mapper.countGroupByStatus()) {
            if (count != null && count.getStatus() != null && count.getCnt() != null) {
                countsByStatus.put(count.getStatus(), count.getCnt());
            }
        }
        return AsyncTaskConvert.toSummary(environment.getProperty("spring.application.name"), countsByStatus);
    }

    /** 存在性前置：仅不存在时 6006 */
    private AsyncTask requireTask(Long id) {
        AsyncTask task = mapper.findById(id);
        if (task == null) {
            throw new BusinessException(ERR_TASK_NOT_FOUND, "任务不存在");
        }
        return task;
    }
}
