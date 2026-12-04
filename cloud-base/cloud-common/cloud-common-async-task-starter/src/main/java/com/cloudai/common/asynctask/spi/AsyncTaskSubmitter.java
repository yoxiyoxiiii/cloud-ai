package com.cloudai.common.asynctask.spi;

import com.cloudai.common.asynctask.domain.AsyncTaskSubmitRequest;

/**
 * 进程内提交入口（契约 2026-12-03-async-task-component-api §9）：宿主业务服务注入本接口即可提交任务，任务域无跨服务调用。
 */
public interface AsyncTaskSubmitter {

    /**
     * 提交任务：校验链 6001 类型未注册 → 6002 参数非法 → 6003 幂等键冲突 → 排队态落库，返回任务 ID。
     * 事务范围由调用方决定（本方法不带事务）：调用方业务方法有事务则任务行随其提交/回滚，没有则自动提交。
     */
    Long submit(AsyncTaskSubmitRequest request);
}
