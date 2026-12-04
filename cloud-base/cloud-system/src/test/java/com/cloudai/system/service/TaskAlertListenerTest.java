package com.cloudai.system.service;

import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.spi.TaskFailureListener;
import com.cloudai.system.api.domain.SendByCodeRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 任务失败告警链单测（契约 2026-12-03-async-task-component-api §9 告警回调；模板与变量口径沿任务中心契约 §11）：
 * 模板 code/收件维度/角色/变量三元组/linkUrl/操作人口径钉、reason 截断、发送异常软失败不外抛
 * （引擎执行线程调用本回调，外抛会污染任务终态推进）。
 */
@ExtendWith(MockitoExtension.class)
class TaskAlertListenerTest {

    @Mock
    private NotifySendService notifySendService;

    @InjectMocks
    private TaskAlertListener listener;

    private AsyncTask task() {
        AsyncTask task = new AsyncTask();
        task.setId(77L);
        task.setTaskType("demo-batch");
        return task;
    }

    @Test
    void sendsAlertWithContractPayload() {
        listener.onTerminalFailure(task(), "boom");
        ArgumentCaptor<SendByCodeRequest> captor = ArgumentCaptor.forClass(SendByCodeRequest.class);
        verify(notifySendService).sendByCode(captor.capture(), eq("async-task"));
        SendByCodeRequest req = captor.getValue();
        assertThat(req.getTemplateCode()).isEqualTo("task_fail_alert");
        assertThat(req.getReceiverType()).isEqualTo(2);
        assertThat(req.getRoleIds()).containsExactly(1L);
        assertThat(req.getLinkUrl()).isEqualTo("/task/async");
        assertThat(req.getVariables())
                .containsEntry("taskType", "demo-batch")
                .containsEntry("taskId", "77")
                .containsEntry("reason", "boom");
    }

    /** 超长 reason 截断（防模板渲染后超消息列宽触发 3046） */
    @Test
    void truncatesLongReason() {
        String longReason = "x".repeat(500);
        listener.onTerminalFailure(task(), longReason);
        ArgumentCaptor<SendByCodeRequest> captor = ArgumentCaptor.forClass(SendByCodeRequest.class);
        verify(notifySendService).sendByCode(captor.capture(), eq("async-task"));
        assertThat(captor.getValue().getVariables().get("reason")).hasSize(200);
    }

    /** 发送异常软失败：自吞不外抛（模板缺失 3044 / 库异常都属此类） */
    @Test
    void sendException_swallowed() {
        when(notifySendService.sendByCode(any(), eq("async-task")))
                .thenThrow(new RuntimeException("template missing"));
        assertThatCode(() -> listener.onTerminalFailure(task(), "boom")).doesNotThrowAnyException();
    }

    /** reason 为 null 时变量给空串（模板渲染不得因缺变量 3045） */
    @Test
    void nullReason_rendersAsEmpty() {
        listener.onTerminalFailure(task(), null);
        ArgumentCaptor<SendByCodeRequest> captor = ArgumentCaptor.forClass(SendByCodeRequest.class);
        verify(notifySendService).sendByCode(captor.capture(), eq("async-task"));
        assertThat(captor.getValue().getVariables()).containsEntry("reason", "");
    }

    @Test
    void implementsTaskFailureListenerSpi() {
        assertThat(listener).isInstanceOf(TaskFailureListener.class);
    }
}
