package com.cloudai.system.service;

import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.spi.TaskFailureListener;
import com.cloudai.system.api.domain.SendByCodeRequest;
import com.cloudai.system.entity.SysNotifyMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 任务失败站内信告警（任务组件告警回调实现；模板与变量口径沿任务中心契约 2026-11-10 §11）：
 * 任务首次进入终态失败（自动重试耗尽/超时/僵尸兜底）时按模板 code 发 admin 角色。
 * 进程内直调通知发送门面（任务引擎与本服务同进程，不再经 Feign）；软失败语义：任何异常仅 log.error 吞掉——
 * 告警不阻断任务终态推进、不重试。本回调在引擎执行线程上运行，无登录态，审计操作人传系统标识。
 * 「首次」判定由引擎以 retry_count<=max_retries 完成：手动重试会把 retry_count 顶过 max，再失败不再发（同任务一次）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskAlertListener implements TaskFailureListener {

    /** 告警模板 code（sys_notify_template 种子 id 5） */
    static final String TEMPLATE_CODE = "task_fail_alert";

    /** admin 角色 id（告警对象拍板：提交人反查链路记演进项） */
    private static final long ROLE_ADMIN = 1L;

    /** reason 截断上限（防模板渲染后超出消息内容列宽 1000 触发 3046） */
    private static final int REASON_MAX_LEN = 200;

    /** 审计操作人：引擎线程无登录态，消息表 create_by 落系统标识 */
    static final String OPERATOR = "async-task";

    /** 告警落点页面（任务管理页） */
    private static final String LINK_URL = "/task/async";

    private final NotifySendService notifySendService;

    /** 发送失败告警（吞一切异常，软失败） */
    @Override
    public void onTerminalFailure(AsyncTask task, String reason) {
        try {
            notifySendService.sendByCode(buildRequest(task, reason), OPERATOR);
        } catch (Exception e) {
            log.error("任务失败告警发送异常（软失败，不重试）: taskId={}, type={}",
                    task.getId(), task.getTaskType(), e);
        }
    }

    /** 组装按模板码发送请求：收 admin 角色，变量三元组 taskType/taskId/reason（reason 截断） */
    private SendByCodeRequest buildRequest(AsyncTask task, String reason) {
        SendByCodeRequest request = new SendByCodeRequest();
        request.setTemplateCode(TEMPLATE_CODE);
        request.setReceiverType(SysNotifyMessage.ReceiverTypeEnum.ROLE.getCode());
        request.setRoleIds(List.of(ROLE_ADMIN));
        request.setLinkUrl(LINK_URL);
        request.setVariables(Map.of(
                "taskType", task.getTaskType(),
                "taskId", String.valueOf(task.getId()),
                "reason", truncate(reason)));
        return request;
    }

    private String truncate(String reason) {
        if (reason == null) {
            return "";
        }
        return reason.length() <= REASON_MAX_LEN ? reason : reason.substring(0, REASON_MAX_LEN);
    }
}
