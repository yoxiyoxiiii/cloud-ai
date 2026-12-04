package com.cloudai.common.asynctask.service;

import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.domain.AsyncTaskSubmitRequest;
import com.cloudai.common.asynctask.engine.TaskHandlerRegistry;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.cloudai.common.asynctask.spi.AsyncTaskSubmitter;
import com.cloudai.common.core.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.dao.DuplicateKeyException;

/**
 * 任务提交（契约 2026-12-03-async-task-component-api §9）：类型校验 6001 → 参数校验 6002 →
 * 幂等查重 6003 → 落库（DuplicateKey 并发兜底 6003）。
 * 不带事务：SqlSession 加入调用方线程上活跃的 Spring 事务（业务回滚则任务行同回滚），没有事务则自动提交——
 * 若本类自带事务，6003 异常穿过代理边界会把调用方外层事务标成 rollback-only，调用方 catch 后继续走会在提交时失败。
 * 组件不引校验注解依赖：原 Feign 入参的 Bean Validation 约束（必填/长度）在进程内调用没有边界，由本类校验链落实。
 */
@Slf4j
@RequiredArgsConstructor
public class AsyncTaskSubmitService implements AsyncTaskSubmitter {

    /** 错误码 6xxx 异步任务组件段（契约 §11） */
    private static final int ERR_TYPE_UNREGISTERED = 6001;
    private static final int ERR_PARAMS_INVALID = 6002;
    private static final int ERR_BIZ_KEY_CONFLICT = 6003;

    /** maxRetries 默认与范围（契约 §9） */
    private static final int DEFAULT_MAX_RETRIES = 3;
    private static final int MAX_RETRIES_MIN = 0;
    private static final int MAX_RETRIES_MAX = 10;

    /** timeoutSeconds 默认与范围（契约 §9） */
    private static final int DEFAULT_TIMEOUT_SECONDS = 600;
    private static final int TIMEOUT_MIN = 10;
    private static final int TIMEOUT_MAX = 86400;

    /** 列宽上限（async_task DDL：task_type/submit_by/submit_source VARCHAR(50)，biz_key VARCHAR(100)） */
    private static final int TASK_TYPE_MAX_LEN = 50;
    private static final int BIZ_KEY_MAX_LEN = 100;
    private static final int SUBMIT_BY_MAX_LEN = 50;
    private static final int SUBMIT_SOURCE_MAX_LEN = 50;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final AsyncTaskMapper mapper;
    private final TaskHandlerRegistry registry;
    private final Environment environment;

    @Override
    public Long submit(AsyncTaskSubmitRequest req) {
        assertTypeRegistered(req);
        assertParamsValid(req);
        assertBizKeyFree(req);
        AsyncTask task = buildTask(req);
        try {
            mapper.save(task);
        } catch (DuplicateKeyException e) {
            // 并发双击/重试风暴的 TOCTOU 兜底：查重通过后仍可能撞 uk_type_biz
            log.error("任务提交唯一键冲突: type={}, bizKey={}", req.getTaskType(), req.getBizKey(), e);
            throw new BusinessException(ERR_BIZ_KEY_CONFLICT, "幂等键已存在");
        }
        return task.getId();
    }

    /** 类型码：空白 6001；超长 6002（落库前拦截，否则炸 SQL 异常）；未注册 6001 */
    private void assertTypeRegistered(AsyncTaskSubmitRequest req) {
        String taskType = req.getTaskType();
        if (taskType == null || taskType.isBlank()) {
            throw new BusinessException(ERR_TYPE_UNREGISTERED, "任务类型未注册: " + taskType);
        }
        if (taskType.length() > TASK_TYPE_MAX_LEN) {
            throw new BusinessException(ERR_PARAMS_INVALID, "taskType 超长（≤" + TASK_TYPE_MAX_LEN + "）");
        }
        if (!registry.containsType(taskType)) {
            throw new BusinessException(ERR_TYPE_UNREGISTERED, "任务类型未注册: " + taskType);
        }
    }

    /** params 为 null 合法（列 DEFAULT NULL）；非 null 必须可解析且为 JSON 对象；数值范围、必填与长度越界同码 6002 */
    private void assertParamsValid(AsyncTaskSubmitRequest req) {
        if (req.getParams() != null) {
            try {
                JsonNode node = JSON.readTree(req.getParams());
                if (!node.isObject()) {
                    throw new BusinessException(ERR_PARAMS_INVALID, "params 必须为 JSON 对象文本");
                }
            } catch (BusinessException e) {
                throw e;
            } catch (Exception e) {
                log.error("任务参数不是合法 JSON: type={}", req.getTaskType(), e);
                throw new BusinessException(ERR_PARAMS_INVALID, "params 不是合法 JSON: " + req.getParams());
            }
        }
        if (req.getMaxRetries() != null
                && (req.getMaxRetries() < MAX_RETRIES_MIN || req.getMaxRetries() > MAX_RETRIES_MAX)) {
            throw new BusinessException(ERR_PARAMS_INVALID, "maxRetries 越界（" + MAX_RETRIES_MIN + "-" + MAX_RETRIES_MAX + "）: "
                    + req.getMaxRetries());
        }
        if (req.getTimeoutSeconds() != null
                && (req.getTimeoutSeconds() < TIMEOUT_MIN || req.getTimeoutSeconds() > TIMEOUT_MAX)) {
            throw new BusinessException(ERR_PARAMS_INVALID,
                    "timeoutSeconds 越界（" + TIMEOUT_MIN + "-" + TIMEOUT_MAX + "）: " + req.getTimeoutSeconds());
        }
        if (req.getSubmitBy() == null || req.getSubmitBy().isBlank()) {
            throw new BusinessException(ERR_PARAMS_INVALID, "submitBy 不能为空（提交人账号由调用方显式传入）");
        }
        if (req.getSubmitBy().length() > SUBMIT_BY_MAX_LEN) {
            throw new BusinessException(ERR_PARAMS_INVALID, "submitBy 超长（≤" + SUBMIT_BY_MAX_LEN + "）");
        }
        if (req.getBizKey() != null && req.getBizKey().length() > BIZ_KEY_MAX_LEN) {
            throw new BusinessException(ERR_PARAMS_INVALID, "bizKey 超长（≤" + BIZ_KEY_MAX_LEN + "）");
        }
        if (req.getSubmitSource() != null && req.getSubmitSource().length() > SUBMIT_SOURCE_MAX_LEN) {
            throw new BusinessException(ERR_PARAMS_INVALID, "submitSource 超长（≤" + SUBMIT_SOURCE_MAX_LEN + "）");
        }
    }

    /** 幂等键查重（uk_type_biz 等值）：任意状态已存在即 6003，msg 携带既有任务 ID */
    private void assertBizKeyFree(AsyncTaskSubmitRequest req) {
        if (req.getBizKey() == null || req.getBizKey().isBlank()) {
            return;
        }
        AsyncTask existing = mapper.findByTypeBiz(req.getTaskType(), req.getBizKey());
        if (existing != null) {
            throw new BusinessException(ERR_BIZ_KEY_CONFLICT, "幂等键已存在，任务ID: " + existing.getId());
        }
    }

    /** 组装落库实体：排队态零进度，默认值兜底，审计时间由 XML 的 NOW() 落库 */
    private AsyncTask buildTask(AsyncTaskSubmitRequest req) {
        AsyncTask task = new AsyncTask();
        task.setTaskType(req.getTaskType());
        task.setBizKey(req.getBizKey());
        task.setStatus(AsyncTask.StatusEnum.QUEUED.getCode());
        task.setProgress(0);
        task.setParams(req.getParams());
        task.setRetryCount(0);
        task.setMaxRetries(req.getMaxRetries() == null ? DEFAULT_MAX_RETRIES : req.getMaxRetries());
        task.setTimeoutSeconds(req.getTimeoutSeconds() == null ? DEFAULT_TIMEOUT_SECONDS : req.getTimeoutSeconds());
        task.setSubmitBy(req.getSubmitBy());
        task.setSubmitSource(resolveSubmitSource(req.getSubmitSource()));
        return task;
    }

    /** 提交来源：调用方显式传入优先，空则取应用名（应用名也缺失时留空，列 DEFAULT NULL，不阻断提交） */
    private String resolveSubmitSource(String submitSource) {
        if (submitSource != null && !submitSource.isBlank()) {
            return submitSource;
        }
        return environment.getProperty("spring.application.name");
    }
}
