package com.cloudai.common.asynctask.convert;

import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.domain.AsyncTaskDetailVo;
import com.cloudai.common.asynctask.domain.AsyncTaskSummaryVo;
import com.cloudai.common.asynctask.domain.AsyncTaskVo;

import java.util.Map;

/** 实体 → VO 转换（原生 setter 逐字段，禁三方拷贝工具） */
public final class AsyncTaskConvert {

    private AsyncTaskConvert() {
    }

    public static AsyncTaskVo toVo(AsyncTask task) {
        AsyncTaskVo vo = new AsyncTaskVo();
        vo.setTaskId(task.getId());
        vo.setTaskType(task.getTaskType());
        vo.setBizKey(task.getBizKey());
        vo.setStatus(task.getStatus());
        vo.setProgress(task.getProgress());
        vo.setPhase(task.getPhase());
        vo.setRetryCount(task.getRetryCount());
        vo.setMaxRetries(task.getMaxRetries());
        vo.setErrorMsg(task.getErrorMsg());
        vo.setSubmitBy(task.getSubmitBy());
        vo.setSubmitSource(task.getSubmitSource());
        vo.setCreateTime(task.getCreateTime());
        vo.setStartTime(task.getStartTime());
        vo.setFinishTime(task.getFinishTime());
        return vo;
    }

    public static AsyncTaskDetailVo toDetailVo(AsyncTask task) {
        AsyncTaskDetailVo vo = new AsyncTaskDetailVo();
        vo.setTaskId(task.getId());
        vo.setTaskType(task.getTaskType());
        vo.setBizKey(task.getBizKey());
        vo.setStatus(task.getStatus());
        vo.setProgress(task.getProgress());
        vo.setPhase(task.getPhase());
        vo.setRetryCount(task.getRetryCount());
        vo.setMaxRetries(task.getMaxRetries());
        vo.setErrorMsg(task.getErrorMsg());
        vo.setSubmitBy(task.getSubmitBy());
        vo.setSubmitSource(task.getSubmitSource());
        vo.setCreateTime(task.getCreateTime());
        vo.setStartTime(task.getStartTime());
        vo.setFinishTime(task.getFinishTime());
        vo.setParams(task.getParams());
        vo.setResult(task.getResult());
        vo.setTimeoutSeconds(task.getTimeoutSeconds());
        vo.setCancelRequested(task.getCancelRequested());
        vo.setExecutorId(task.getExecutorId());
        return vo;
    }

    /**
     * 按状态分组计数折叠为服务摘要：五个状态各取计数值，缺状态计 0，total 为五者之和
     * （只算任务状态行，与分页 total 的统计口径一致）。
     */
    public static AsyncTaskSummaryVo toSummary(String service, Map<Integer, Long> countsByStatus) {
        AsyncTaskSummaryVo vo = new AsyncTaskSummaryVo();
        vo.setService(service);
        int queued = countOf(countsByStatus, AsyncTask.StatusEnum.QUEUED);
        int running = countOf(countsByStatus, AsyncTask.StatusEnum.RUNNING);
        int success = countOf(countsByStatus, AsyncTask.StatusEnum.SUCCESS);
        int failed = countOf(countsByStatus, AsyncTask.StatusEnum.FAILED);
        int canceled = countOf(countsByStatus, AsyncTask.StatusEnum.CANCELED);
        vo.setQueued(queued);
        vo.setRunning(running);
        vo.setSuccess(success);
        vo.setFailed(failed);
        vo.setCanceled(canceled);
        vo.setTotal(queued + running + success + failed + canceled);
        return vo;
    }

    private static int countOf(Map<Integer, Long> countsByStatus, AsyncTask.StatusEnum status) {
        Long count = countsByStatus.get(status.getCode());
        return count == null ? 0 : count.intValue();
    }
}
