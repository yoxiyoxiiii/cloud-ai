package com.cloudai.aggregate.service;

import com.cloudai.aggregate.config.AggregateProperties;
import com.cloudai.aggregate.config.AsyncTaskSummaryClientRegistry;
import com.cloudai.aggregate.security.AggregateUserContext;
import com.cloudai.aggregate.vo.AsyncTaskOverviewVo;
import com.cloudai.aggregate.vo.AsyncTaskSectionVo;
import com.cloudai.aggregate.vo.SectionStatusEnum;
import com.cloudai.common.core.domain.R;
import com.cloudai.common.core.exception.BusinessException;
import com.cloudai.common.core.exception.ErrorCode;
import com.cloudai.common.security.constant.SecurityConstants;
import com.cloudai.system.api.domain.AsyncTaskCountVo;
import com.cloudai.system.api.domain.AsyncTaskSummaryVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Supplier;

/**
 * 异步任务总览编排（契约 2026-12-03-async-task-component-api §8）：身份校验 → 各服务段并行（各自独立
 * 预判/取数/转译）→ 装配合计。结构同工作台编排：段式失败状态，任何一段异常不外抛、不影响其它段与整体 code=200；
 * X-User-* 五头经 ThreadLocal 上下文透传（并行线程不继承请求上下文）。
 * 合计 total 只对 status=200 的段求和——有段失败时合计为部分值，前端据段状态提示。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AsyncTaskOverviewService {

    /** 段准入预判 perms（与下游摘要端点 @PreAuthorize 同源同判：无权限不发注定 403 的调用） */
    private static final String PERM_ASYNC_TASK_LIST = "task:asyncTask:list";

    /** 配置里有服务名但无对应摘要客户端的段文案（配置错误可见） */
    static final String NO_CLIENT_MSG = "未配置该服务的摘要客户端";

    private final AsyncTaskSummaryClientRegistry clientRegistry;
    private final AggregateProperties properties;
    private final ThreadPoolExecutor sectionExecutor;

    /** 总览入口（Controller 出参 AsyncTaskOverviewVo 直达，段内自述状态） */
    public AsyncTaskOverviewVo overview() {
        Map<String, String> headers = requireUserHeaders();
        return buildSections(headers);
    }

    /** 读请求头构建不可变五头 Map；缺 X-User-Id（绕过网关直连服务端口）→ 401 */
    private Map<String, String> requireUserHeaders() {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        HttpServletRequest request = attrs == null ? null : attrs.getRequest();
        String userId = request == null ? null : request.getHeader(SecurityConstants.HEADER_USER_ID);
        if (userId == null || userId.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        Map<String, String> headers = new HashMap<>();
        collectHeader(headers, SecurityConstants.HEADER_USER_ID, userId);
        collectHeader(headers, SecurityConstants.HEADER_USER_ACCOUNT,
                request.getHeader(SecurityConstants.HEADER_USER_ACCOUNT));
        collectHeader(headers, SecurityConstants.HEADER_USER_PERMS,
                request.getHeader(SecurityConstants.HEADER_USER_PERMS));
        collectHeader(headers, SecurityConstants.HEADER_USER_ROLE_IDS,
                request.getHeader(SecurityConstants.HEADER_USER_ROLE_IDS));
        collectHeader(headers, SecurityConstants.HEADER_USER_DEPT_IDS,
                request.getHeader(SecurityConstants.HEADER_USER_DEPT_IDS));
        return headers;
    }

    /** 非空头才收（网关对空角色/空部门注入空串——跳过，转发语义与下游解析为空列表一致） */
    private void collectHeader(Map<String, String> headers, String name, String value) {
        if (value != null && !value.isEmpty()) {
            headers.put(name, value);
        }
    }

    /** 各服务段并行提交（各自带 set/clear 上下文包装）→ 按配置顺序 join 装配；finally 清主线程上下文 */
    private AsyncTaskOverviewVo buildSections(Map<String, String> headers) {
        AggregateUserContext.set(headers);
        try {
            List<CompletableFuture<AsyncTaskSectionVo>> futures = properties.getAsyncTask().getServices().stream()
                    .map(item -> CompletableFuture.supplyAsync(
                            () -> withUserContext(headers, () -> buildSection(item)), sectionExecutor))
                    .toList();
            List<AsyncTaskSectionVo> sections = futures.stream().map(CompletableFuture::join).toList();
            return assemble(sections);
        } finally {
            AggregateUserContext.clear();
        }
    }

    /** 段任务上下文包装：开头 set、结束 clear（CallerRuns 退化到主线程执行时同样成立） */
    private <T> T withUserContext(Map<String, String> headers, Supplier<T> task) {
        AggregateUserContext.set(headers);
        try {
            return task.get();
        } finally {
            AggregateUserContext.clear();
        }
    }

    /** 单服务段：准入预判 → 取客户端（无则 7002）→ 调用 → 转译装配 */
    private AsyncTaskSectionVo buildSection(AggregateProperties.ServiceItem item) {
        if (!SectionStatusMapper.hasPerm(PERM_ASYNC_TASK_LIST)) {
            return section(item, SectionStatusEnum.NO_PERM, ErrorCode.FORBIDDEN.getMsg(), null);
        }
        Optional<Supplier<R<AsyncTaskSummaryVo>>> client = clientRegistry.find(item.getService());
        if (client.isEmpty()) {
            log.error("异步任务总览：配置的服务无对应摘要客户端: service={}", item.getService());
            return section(item, SectionStatusEnum.DOWNSTREAM_ERROR, NO_CLIENT_MSG, null);
        }
        try {
            R<AsyncTaskSummaryVo> resp = client.get().get();
            return section(item, SectionStatusMapper.statusOf(resp), SectionStatusMapper.msgOf(resp),
                    SectionStatusMapper.successData(resp));
        } catch (Exception e) {
            log.error("异步任务总览段下游调用失败: service={}", item.getService(), e);
            return section(item, SectionStatusEnum.DOWNSTREAM_ERROR, SectionStatusMapper.DOWNSTREAM_CALL_FAILED_MSG, null);
        }
    }

    private AsyncTaskSectionVo section(AggregateProperties.ServiceItem item, SectionStatusEnum status, String msg,
                                       AsyncTaskSummaryVo data) {
        AsyncTaskSectionVo vo = new AsyncTaskSectionVo();
        vo.setService(item.getService());
        vo.setGatewayPath(item.getGatewayPath());
        vo.setStatus(status.getCode());
        vo.setMsg(msg);
        vo.setData(data);
        return vo;
    }

    /** 各段装进总览出参 + 合计（段间完全隔离：任一段失败不改其它段） */
    private AsyncTaskOverviewVo assemble(List<AsyncTaskSectionVo> sections) {
        AsyncTaskOverviewVo vo = new AsyncTaskOverviewVo();
        vo.setServices(sections);
        vo.setTotal(sumTotal(sections));
        return vo;
    }

    /** 合计只累加 status=200 的段（六个计数字段各自求和，空值按 0） */
    private AsyncTaskCountVo sumTotal(List<AsyncTaskSectionVo> sections) {
        int queued = 0;
        int running = 0;
        int success = 0;
        int failed = 0;
        int canceled = 0;
        int total = 0;
        for (AsyncTaskSectionVo section : sections) {
            if (section.getStatus() == null || section.getStatus() != SectionStatusEnum.OK.getCode()
                    || section.getData() == null) {
                continue;
            }
            AsyncTaskSummaryVo data = section.getData();
            queued += zeroIfNull(data.getQueued());
            running += zeroIfNull(data.getRunning());
            success += zeroIfNull(data.getSuccess());
            failed += zeroIfNull(data.getFailed());
            canceled += zeroIfNull(data.getCanceled());
            total += zeroIfNull(data.getTotal());
        }
        AsyncTaskCountVo sum = new AsyncTaskCountVo();
        sum.setQueued(queued);
        sum.setRunning(running);
        sum.setSuccess(success);
        sum.setFailed(failed);
        sum.setCanceled(canceled);
        sum.setTotal(total);
        return sum;
    }

    private int zeroIfNull(Integer value) {
        return value == null ? 0 : value;
    }
}
