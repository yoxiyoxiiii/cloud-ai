package com.cloudai.common.asynctask.service;

import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.cloudai.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理面单测（契约 2026-12-03-async-task-component-api §4/§5/§11）：取消两分支（排队直接终态 / 执行中协作标记）+ affected=0 → 6004、
 * 终态不可取消；重试仅失败/已取消（6005 分支）；不存在 6006。条件写 affected=0 即状态已变迁，转对应业务码。
 */
@ExtendWith(MockitoExtension.class)
class AsyncTaskManageServiceTest {

    @Mock
    private AsyncTaskMapper mapper;

    @InjectMocks
    private AsyncTaskManageService service;

    private AsyncTask task(int status) {
        AsyncTask task = new AsyncTask();
        task.setId(1L);
        task.setTaskType("demo-batch");
        task.setStatus(status);
        return task;
    }

    @Test
    void cancel_queuedTask_terminalCancelImmediately() {
        when(mapper.findById(1L)).thenReturn(task(AsyncTask.StatusEnum.QUEUED.getCode()));
        when(mapper.cancelQueued(1L)).thenReturn(1);
        service.cancel(1L);
        verify(mapper).cancelQueued(1L);
        verify(mapper, never()).flagCancelRunning(1L);
    }

    /** 查询后到他方已认领（状态变迁）：条件写落空 → 6004 */
    @Test
    void cancel_queuedButLostRace_6004() {
        when(mapper.findById(1L)).thenReturn(task(AsyncTask.StatusEnum.QUEUED.getCode()));
        when(mapper.cancelQueued(1L)).thenReturn(0);
        assertThatThrownBy(() -> service.cancel(1L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6004)
                .hasMessageContaining("任务不在排队状态");
    }

    @Test
    void cancel_runningTask_flagsCooperativeCancel() {
        when(mapper.findById(1L)).thenReturn(task(AsyncTask.StatusEnum.RUNNING.getCode()));
        when(mapper.flagCancelRunning(1L)).thenReturn(1);
        service.cancel(1L);
        verify(mapper).flagCancelRunning(1L);
        verify(mapper, never()).cancelQueued(1L);
    }

    @Test
    void cancel_runningButAlreadyEnded_6004() {
        when(mapper.findById(1L)).thenReturn(task(AsyncTask.StatusEnum.RUNNING.getCode()));
        when(mapper.flagCancelRunning(1L)).thenReturn(0);
        assertThatThrownBy(() -> service.cancel(1L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6004)
                .hasMessageContaining("任务已结束");
    }

    @Test
    void cancel_terminalStates_6004() {
        for (int status : new int[]{AsyncTask.StatusEnum.SUCCESS.getCode(),
                AsyncTask.StatusEnum.FAILED.getCode(), AsyncTask.StatusEnum.CANCELED.getCode()}) {
            when(mapper.findById(1L)).thenReturn(task(status));
            assertThatThrownBy(() -> service.cancel(1L))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("code", 6004)
                    .hasMessageContaining("任务已终态");
        }
        verify(mapper, never()).cancelQueued(1L);
        verify(mapper, never()).flagCancelRunning(1L);
    }

    @Test
    void retry_failedOrCanceled_ok() {
        when(mapper.findById(1L)).thenReturn(task(AsyncTask.StatusEnum.FAILED.getCode()));
        when(mapper.retryTask(1L)).thenReturn(1);
        service.retry(1L);

        when(mapper.findById(1L)).thenReturn(task(AsyncTask.StatusEnum.CANCELED.getCode()));
        when(mapper.retryTask(1L)).thenReturn(1);
        service.retry(1L);
        verify(mapper, org.mockito.Mockito.times(2)).retryTask(1L);
    }

    @Test
    void retry_successOrActive_6005() {
        for (int status : new int[]{AsyncTask.StatusEnum.QUEUED.getCode(),
                AsyncTask.StatusEnum.RUNNING.getCode(), AsyncTask.StatusEnum.SUCCESS.getCode()}) {
            when(mapper.findById(1L)).thenReturn(task(status));
            assertThatThrownBy(() -> service.retry(1L))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("code", 6005)
                    .hasMessageContaining("仅失败/已取消任务可重试");
        }
        verify(mapper, never()).retryTask(1L);
    }

    /** 查询后状态已被并发改变（如另一用户先重试成功）：条件写落空 → 6005 */
    @Test
    void retry_lostRace_6005() {
        when(mapper.findById(1L)).thenReturn(task(AsyncTask.StatusEnum.FAILED.getCode()));
        when(mapper.retryTask(1L)).thenReturn(0);
        assertThatThrownBy(() -> service.retry(1L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6005)
                .hasMessageContaining("任务状态已变化");
    }

    @Test
    void missingTask_6006() {
        when(mapper.findById(99L)).thenReturn(null);
        assertThatThrownBy(() -> service.cancel(99L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6006);
        assertThatThrownBy(() -> service.retry(99L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6006)
                .hasMessageContaining("任务不存在");
    }
}
