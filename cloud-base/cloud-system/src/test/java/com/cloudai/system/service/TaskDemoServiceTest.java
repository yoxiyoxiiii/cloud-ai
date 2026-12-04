package com.cloudai.system.service;

import com.cloudai.common.asynctask.domain.AsyncTaskSubmitRequest;
import com.cloudai.common.asynctask.domain.AsyncTaskSubmitResult;
import com.cloudai.common.asynctask.spi.AsyncTaskSubmitter;
import com.cloudai.common.core.exception.BusinessException;
import com.cloudai.system.dto.DemoTaskSubmitRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 演示任务提交单测（契约 2026-12-03-async-task-component-api §7）：缺省归一、范围越界 6002（本地拦截不打到提交器）、
 * 提交人取当前登录账号、提交器返回的 taskId 透出、提交器业务异常（6001/6003）原样透出。
 */
@ExtendWith(MockitoExtension.class)
class TaskDemoServiceTest {

    @Mock
    private AsyncTaskSubmitter submitter;

    @InjectMocks
    private TaskDemoService service;

    @BeforeAll
    static void setUpAccount() {
        // SecurityUtils.currentAccount 走 UsernamePasswordAuthenticationToken + LoginUser principal
        com.cloudai.common.core.domain.LoginUser loginUser = new com.cloudai.common.core.domain.LoginUser();
        loginUser.setAccount("admin");
        Authentication auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                loginUser, null, java.util.List.of());
        SecurityContext context = org.mockito.Mockito.mock(SecurityContext.class);
        when(context.getAuthentication()).thenReturn(auth);
        SecurityContextHolder.setContext(context);
    }

    @AfterAll
    static void clearAccount() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void submit_defaultsAndPayload() {
        when(submitter.submit(any())).thenReturn(9L);
        AsyncTaskSubmitResult result = service.submit(new DemoTaskSubmitRequest());
        assertThat(result.getTaskId()).isEqualTo(9L);

        ArgumentCaptor<AsyncTaskSubmitRequest> captor = ArgumentCaptor.forClass(AsyncTaskSubmitRequest.class);
        verify(submitter).submit(captor.capture());
        AsyncTaskSubmitRequest sent = captor.getValue();
        assertThat(sent.getTaskType()).isEqualTo("demo-batch");
        assertThat(sent.getParams()).isEqualTo("{\"total\":100,\"failPercent\":0}");
        assertThat(sent.getSubmitBy()).isEqualTo("admin");
        assertThat(sent.getSubmitSource()).isEqualTo("cloud-system");
        assertThat(sent.getBizKey()).isNull();
        assertThat(sent.getMaxRetries()).isNull();
        assertThat(sent.getTimeoutSeconds()).isNull();
    }

    @Test
    void submit_outOfRange_6002_localIntercept() {
        DemoTaskSubmitRequest req = new DemoTaskSubmitRequest();
        req.setTotal(10001);
        assertThatThrownBy(() -> service.submit(req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6002);

        req.setTotal(100);
        req.setFailPercent(-1);
        assertThatThrownBy(() -> service.submit(req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6002);
        // 越界在本地拦截：提交器零调用
        verifyNoInteractions(submitter);
    }

    /** 提交器业务异常（类型未注册 6001 / 幂等键冲突 6003）原样透出，不做二次翻译 */
    @Test
    void submit_submitterBizException_passthrough() {
        when(submitter.submit(any())).thenThrow(new BusinessException(6003, "幂等键已存在，任务ID: 8"));
        assertThatThrownBy(() -> service.submit(new DemoTaskSubmitRequest()))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6003)
                .hasMessageContaining("幂等键已存在");
    }

    @Test
    void submit_nullRequest_usesDefaults() {
        when(submitter.submit(any())).thenReturn(10L);
        service.submit(null);
        ArgumentCaptor<AsyncTaskSubmitRequest> captor = ArgumentCaptor.forClass(AsyncTaskSubmitRequest.class);
        verify(submitter).submit(captor.capture());
        assertThat(captor.getValue().getParams()).contains("\"total\":100");
    }

    @Test
    void submit_explicitValues_passThrough() {
        DemoTaskSubmitRequest req = new DemoTaskSubmitRequest();
        req.setTotal(250);
        req.setFailPercent(20);
        when(submitter.submit(any())).thenReturn(11L);
        service.submit(req);
        ArgumentCaptor<AsyncTaskSubmitRequest> captor = ArgumentCaptor.forClass(AsyncTaskSubmitRequest.class);
        verify(submitter).submit(captor.capture());
        assertThat(captor.getValue().getParams()).isEqualTo("{\"total\":250,\"failPercent\":20}");
    }
}
