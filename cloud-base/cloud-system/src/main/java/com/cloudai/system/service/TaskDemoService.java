package com.cloudai.system.service;

import com.cloudai.common.asynctask.domain.AsyncTaskSubmitRequest;
import com.cloudai.common.asynctask.domain.AsyncTaskSubmitResult;
import com.cloudai.common.asynctask.spi.AsyncTaskSubmitter;
import com.cloudai.common.core.exception.BusinessException;
import com.cloudai.common.security.util.SecurityUtils;
import com.cloudai.system.dto.DemoTaskSubmitRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 演示任务提交（契约 2026-12-03-async-task-component-api §7）：模拟业务模块经组件进程内提交面
 * AsyncTaskSubmitter 落任务行（任务引擎与本服务同进程，不再经 Feign）。提交人取当前登录账号显式传入
 * （引擎线程无登录态）。提交器业务异常（6001/6002/6003）原样透出，零翻译。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskDemoService {

    /** 演示 handler 类型码（DemoBatchHandler 注册键） */
    private static final String DEMO_TASK_TYPE = "demo-batch";

    /** 提交来源标识（任务列表「提交方」审计） */
    private static final String SUBMIT_SOURCE = "cloud-system";

    /** 任务参数非法（异步任务组件错误码段 6xxx，契约 §11） */
    private static final int ERR_PARAMS_INVALID = 6002;

    /** total 范围与默认（契约 §7） */
    private static final int TOTAL_DEFAULT = 100;
    private static final int TOTAL_MIN = 1;
    private static final int TOTAL_MAX = 10000;

    /** failPercent 范围与默认（契约 §7） */
    private static final int FAIL_PERCENT_DEFAULT = 0;
    private static final int FAIL_PERCENT_MIN = 0;
    private static final int FAIL_PERCENT_MAX = 100;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final AsyncTaskSubmitter submitter;

    /** 提交演示任务：本地范围校验（6002）→ 进程内提交 → 返回新任务 ID */
    public AsyncTaskSubmitResult submit(DemoTaskSubmitRequest req) {
        int total = normalized(req == null ? null : req.getTotal(), TOTAL_DEFAULT, TOTAL_MIN, TOTAL_MAX, "total");
        int failPercent = normalized(req == null ? null : req.getFailPercent(),
                FAIL_PERCENT_DEFAULT, FAIL_PERCENT_MIN, FAIL_PERCENT_MAX, "failPercent");
        Long taskId = submitter.submit(buildSubmitRequest(total, failPercent));
        return new AsyncTaskSubmitResult(taskId);
    }

    /** 数值归一：null 补默认，越界 6002（本地拦截） */
    private int normalized(Integer value, int defaultValue, int min, int max, String field) {
        if (value == null) {
            return defaultValue;
        }
        if (value < min || value > max) {
            throw new BusinessException(ERR_PARAMS_INVALID,
                    field + " 越界（" + min + "-" + max + "）: " + value);
        }
        return value;
    }

    /** 组装进程内提交请求：params 由两字段序列化为 JSON 对象文本（handler 自解析）；bizKey 不传 */
    private AsyncTaskSubmitRequest buildSubmitRequest(int total, int failPercent) {
        AsyncTaskSubmitRequest submit = new AsyncTaskSubmitRequest();
        submit.setTaskType(DEMO_TASK_TYPE);
        submit.setParams(toParamsJson(total, failPercent));
        submit.setSubmitBy(SecurityUtils.currentAccount());
        submit.setSubmitSource(SUBMIT_SOURCE);
        return submit;
    }

    /** params JSON 构造（变量键与 DemoBatchHandler.DemoParams 对齐；序列化失败按不可达处理） */
    private String toParamsJson(int total, int failPercent) {
        try {
            return JSON.writeValueAsString(new DemoParams(total, failPercent));
        } catch (Exception e) {
            log.error("演示任务 params 序列化失败: total={}, failPercent={}", total, failPercent, e);
            throw new BusinessException(ERR_PARAMS_INVALID, "任务参数构造失败");
        }
    }

    /** params 载荷（Jackson 反序列化目标，字段名即 JSON 键） */
    private record DemoParams(int total, int failPercent) {
    }
}
