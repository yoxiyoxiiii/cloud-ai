package com.cloudai.aggregate.service;

import com.cloudai.aggregate.config.AggregateProperties;
import com.cloudai.aggregate.config.AsyncTaskSummaryClientRegistry;
import com.cloudai.aggregate.security.AggregateUserContext;
import com.cloudai.aggregate.vo.AsyncTaskOverviewVo;
import com.cloudai.aggregate.vo.AsyncTaskSectionVo;
import com.cloudai.common.core.domain.R;
import com.cloudai.common.core.exception.BusinessException;
import com.cloudai.common.security.constant.SecurityConstants;
import com.cloudai.system.api.client.AsyncTaskSummaryClient;
import com.cloudai.system.api.domain.AsyncTaskSummaryVo;
import feign.FeignException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 异步任务总览段转译逐行（契约 2026-12-03-async-task-component-api §8）+ total 只求 200 段 + 段准入预判跳过
 * + 无客户端段 7002 + 身份缺失 401 + 上下文清理。mock Feign client 返回各形态 R，注册表用真实实现，
 * 线程池用真实小池（并行路径真实执行）。
 */
@ExtendWith(MockitoExtension.class)
class AsyncTaskOverviewServiceTest {

    /** 配置里有服务名但注册表无对应客户端的服务（本轮只有 cloud-system 有客户端） */
    private static final String SERVICE_WITHOUT_CLIENT = "cloud-bpmn";

    @Mock
    private AsyncTaskSummaryClient summaryClient;

    private AsyncTaskOverviewService service;

    private AggregateProperties properties;

    @BeforeEach
    void setUp() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS,
                new SynchronousQueue<>(), new ThreadPoolExecutor.CallerRunsPolicy());
        properties = new AggregateProperties();
        properties.getAsyncTask().setServices(List.of(item("cloud-system", "/system")));
        service = new AsyncTaskOverviewService(new AsyncTaskSummaryClientRegistry(summaryClient), properties, executor);
    }

    @AfterEach
    void tearDown() {
        AggregateUserContext.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    /** 模拟网关注入五头的登录请求（perms 可空=无权限用户） */
    private void loginAs(String perms) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(SecurityConstants.HEADER_USER_ID, "1");
        request.addHeader(SecurityConstants.HEADER_USER_ACCOUNT, "admin");
        if (perms != null) {
            request.addHeader(SecurityConstants.HEADER_USER_PERMS, perms);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private static AggregateProperties.ServiceItem item(String service, String gatewayPath) {
        AggregateProperties.ServiceItem item = new AggregateProperties.ServiceItem();
        item.setService(service);
        item.setGatewayPath(gatewayPath);
        return item;
    }

    private static AsyncTaskSummaryVo summaryVo(String service, int queued, int running, int success, int failed, int canceled) {
        AsyncTaskSummaryVo vo = new AsyncTaskSummaryVo();
        vo.setService(service);
        vo.setQueued(queued);
        vo.setRunning(running);
        vo.setSuccess(success);
        vo.setFailed(failed);
        vo.setCanceled(canceled);
        vo.setTotal(queued + running + success + failed + canceled);
        return vo;
    }

    private static AsyncTaskSectionVo sectionOf(AsyncTaskOverviewVo vo, String service) {
        return vo.getServices().stream()
                .filter(s -> service.equals(s.getService()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("缺少服务段: " + service));
    }

    @Test
    void downstream_ok_section_ok_with_data_and_total_equals_section_counts() {
        loginAs("task:asyncTask:list");
        when(summaryClient.summary()).thenReturn(R.ok(summaryVo("cloud-system", 2, 1, 138, 12, 3)));

        AsyncTaskOverviewVo vo = service.overview();

        assertThat(vo.getServices()).hasSize(1);
        AsyncTaskSectionVo section = vo.getServices().get(0);
        assertThat(section.getService()).isEqualTo("cloud-system");
        assertThat(section.getGatewayPath()).isEqualTo("/system");
        assertThat(section.getStatus()).isEqualTo(200);
        assertThat(section.getMsg()).isEqualTo("操作成功");
        assertThat(section.getData().getService()).isEqualTo("cloud-system");
        assertThat(section.getData().getQueued()).isEqualTo(2);
        assertThat(vo.getTotal().getQueued()).isEqualTo(2);
        assertThat(vo.getTotal().getRunning()).isEqualTo(1);
        assertThat(vo.getTotal().getSuccess()).isEqualTo(138);
        assertThat(vo.getTotal().getFailed()).isEqualTo(12);
        assertThat(vo.getTotal().getCanceled()).isEqualTo(3);
        assertThat(vo.getTotal().getTotal()).isEqualTo(156);
    }

    @Test
    void downstream_403_translates_to_7001_noPerm_and_not_counted() {
        loginAs("task:asyncTask:list");
        when(summaryClient.summary()).thenReturn(R.fail(403, "无操作权限"));

        AsyncTaskOverviewVo vo = service.overview();

        assertThat(vo.getServices().get(0).getStatus()).isEqualTo(7001);
        assertThat(vo.getServices().get(0).getMsg()).isEqualTo("无操作权限");
        assertThat(vo.getServices().get(0).getData()).isNull();
        assertThat(vo.getTotal().getTotal()).isZero();
    }

    @Test
    void downstream_degraded_1002_translates_to_7002_with_downstream_msg() {
        loginAs("task:asyncTask:list");
        when(summaryClient.summary()).thenReturn(R.fail(1002, "cloud-system 服务不可用"));

        AsyncTaskOverviewVo vo = service.overview();

        assertThat(vo.getServices().get(0).getStatus()).isEqualTo(7002);
        assertThat(vo.getServices().get(0).getMsg()).isEqualTo("cloud-system 服务不可用");
        assertThat(vo.getServices().get(0).getData()).isNull();
        assertThat(vo.getTotal().getTotal()).isZero();
    }

    @Test
    void downstream_other_code_translates_to_7002_with_downstream_msg() {
        loginAs("task:asyncTask:list");
        when(summaryClient.summary()).thenReturn(R.fail(500, "系统异常，请稍后重试"));

        AsyncTaskOverviewVo vo = service.overview();

        assertThat(vo.getServices().get(0).getStatus()).isEqualTo(7002);
        assertThat(vo.getServices().get(0).getMsg()).isEqualTo("系统异常，请稍后重试");
    }

    @Test
    void feign_exception_translates_to_7002_fixed_msg() {
        loginAs("task:asyncTask:list");
        when(summaryClient.summary()).thenThrow(FeignException.class);

        AsyncTaskOverviewVo vo = service.overview();

        assertThat(vo.getServices().get(0).getStatus()).isEqualTo(7002);
        assertThat(vo.getServices().get(0).getMsg()).isEqualTo("下游调用异常");
        assertThat(vo.getServices().get(0).getData()).isNull();
    }

    /** 配置里有服务名但无对应 Feign 客户端：该段 7002 固定文案（配置错误可见），不计入 total */
    @Test
    void configured_service_without_client_translates_to_7002_fixed_msg() {
        loginAs("task:asyncTask:list");
        properties.getAsyncTask().setServices(List.of(
                item("cloud-system", "/system"),
                item(SERVICE_WITHOUT_CLIENT, "/bpmn")));
        when(summaryClient.summary()).thenReturn(R.ok(summaryVo("cloud-system", 1, 0, 4, 0, 0)));

        AsyncTaskOverviewVo vo = service.overview();

        assertThat(vo.getServices()).hasSize(2);
        // 顺序 = 聚合配置顺序
        assertThat(vo.getServices()).extracting(AsyncTaskSectionVo::getService)
                .containsExactly("cloud-system", SERVICE_WITHOUT_CLIENT);
        assertThat(sectionOf(vo, SERVICE_WITHOUT_CLIENT).getStatus()).isEqualTo(7002);
        assertThat(sectionOf(vo, SERVICE_WITHOUT_CLIENT).getMsg()).isEqualTo("未配置该服务的摘要客户端");
        assertThat(sectionOf(vo, SERVICE_WITHOUT_CLIENT).getData()).isNull();
        assertThat(sectionOf(vo, SERVICE_WITHOUT_CLIENT).getGatewayPath()).isEqualTo("/bpmn");
        // 有客户端的段照常，total 只含它
        assertThat(sectionOf(vo, "cloud-system").getStatus()).isEqualTo(200);
        assertThat(vo.getTotal().getTotal()).isEqualTo(5);
    }

    @Test
    void total_sums_only_200_sections_across_multiple_sections() {
        loginAs("task:asyncTask:list");
        properties.getAsyncTask().setServices(List.of(
                item("cloud-system", "/system"),
                item(SERVICE_WITHOUT_CLIENT, "/bpmn")));
        when(summaryClient.summary()).thenReturn(R.ok(summaryVo("cloud-system", 2, 1, 10, 1, 1)));

        AsyncTaskOverviewVo vo = service.overview();

        // 一个 200 段 + 一个 7002 段：total 只等于 200 段的计数
        assertThat(vo.getTotal().getQueued()).isEqualTo(2);
        assertThat(vo.getTotal().getRunning()).isEqualTo(1);
        assertThat(vo.getTotal().getSuccess()).isEqualTo(10);
        assertThat(vo.getTotal().getFailed()).isEqualTo(1);
        assertThat(vo.getTotal().getCanceled()).isEqualTo(1);
        assertThat(vo.getTotal().getTotal()).isEqualTo(15);
    }

    @Test
    void total_treats_null_counts_as_zero() {
        loginAs("task:asyncTask:list");
        AsyncTaskSummaryVo partial = new AsyncTaskSummaryVo();
        partial.setService("cloud-system");
        partial.setQueued(3);
        when(summaryClient.summary()).thenReturn(R.ok(partial));

        AsyncTaskOverviewVo vo = service.overview();

        assertThat(vo.getTotal().getQueued()).isEqualTo(3);
        assertThat(vo.getTotal().getRunning()).isZero();
        assertThat(vo.getTotal().getTotal()).isZero();
    }

    @Test
    void no_perm_precheck_all_sections_7001_and_zero_client_calls() {
        loginAs("system:user:list");

        AsyncTaskOverviewVo vo = service.overview();

        // 无 task:asyncTask:list：段直接 7001，不发下游调用（省掉注定 403 的请求）
        assertThat(vo.getServices().get(0).getStatus()).isEqualTo(7001);
        assertThat(vo.getServices().get(0).getMsg()).isEqualTo("无操作权限");
        assertThat(vo.getServices().get(0).getData()).isNull();
        verify(summaryClient, never()).summary();
        assertThat(vo.getTotal().getTotal()).isZero();
    }

    @Test
    void empty_services_config_yields_empty_overview() {
        loginAs("task:asyncTask:list");
        properties.getAsyncTask().setServices(List.of());

        AsyncTaskOverviewVo vo = service.overview();

        assertThat(vo.getServices()).isEmpty();
        assertThat(vo.getTotal().getTotal()).isZero();
        verify(summaryClient, never()).summary();
    }

    @Test
    void missing_user_identity_throws_401() {
        RequestContextHolder.resetRequestAttributes();
        assertThatThrownBy(() -> service.overview())
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(401);
    }

    @Test
    void user_context_cleared_after_orchestration() {
        loginAs("task:asyncTask:list");
        when(summaryClient.summary()).thenReturn(R.ok(summaryVo("cloud-system", 0, 0, 0, 0, 0)));

        service.overview();

        // 编排结束主线程上下文已清理（段任务 finally 各自清理，主线程 finally 兜底）——线程池复用防串号
        assertThat(AggregateUserContext.get()).isNull();
    }
}
