package com.cloudai.common.asynctask.service;

import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.domain.AsyncTaskSubmitRequest;
import com.cloudai.common.asynctask.engine.TaskHandlerRegistry;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.cloudai.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 提交校验链单测（契约 §9）：6001 未注册 → 6002 参数（params 非 JSON 对象/数值越界/必填与长度）
 * → 6003 幂等键（查重与 DuplicateKey 并发兜底，msg 含既有 taskId）；缺省值兜底；submitSource 空取应用名。
 */
@ExtendWith(MockitoExtension.class)
class AsyncTaskSubmitServiceTest {

    private static final String APP = "cloud-system";

    @Mock
    private AsyncTaskMapper mapper;
    @Mock
    private TaskHandlerRegistry registry;

    private AsyncTaskSubmitService service;

    private AsyncTaskSubmitService serviceWithEnvironment(String applicationName) {
        MockEnvironment environment = new MockEnvironment();
        if (applicationName != null) {
            environment.setProperty("spring.application.name", applicationName);
        }
        service = new AsyncTaskSubmitService(mapper, registry, environment);
        return service;
    }

    private AsyncTaskSubmitRequest request(String taskType, String params, String bizKey,
                                           Integer maxRetries, Integer timeoutSeconds) {
        AsyncTaskSubmitRequest req = new AsyncTaskSubmitRequest();
        req.setTaskType(taskType);
        req.setParams(params);
        req.setBizKey(bizKey);
        req.setMaxRetries(maxRetries);
        req.setTimeoutSeconds(timeoutSeconds);
        req.setSubmitBy("admin");
        return req;
    }

    @Test
    void unregisteredType_rejected6001() {
        serviceWithEnvironment(APP);
        when(registry.containsType("nope")).thenReturn(false);
        assertThatThrownBy(() -> service.submit(request("nope", null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6001);
        verify(mapper, never()).save(any());
    }

    @Test
    void blankType_rejected6001() {
        serviceWithEnvironment(APP);
        assertThatThrownBy(() -> service.submit(request(" ", null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6001);
    }

    @Test
    void invalidParams_rejected6002() {
        serviceWithEnvironment(APP);
        when(registry.containsType("demo-batch")).thenReturn(true);
        // 非 JSON
        assertThatThrownBy(() -> service.submit(request("demo-batch", "not-json", null, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6002);
        // JSON 但非对象（数组）
        assertThatThrownBy(() -> service.submit(request("demo-batch", "[1,2]", null, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6002);
        // 数值越界
        assertThatThrownBy(() -> service.submit(request("demo-batch", null, null, 11, null)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6002);
        assertThatThrownBy(() -> service.submit(request("demo-batch", null, null, null, 5)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6002);
        verify(mapper, never()).save(any());
    }

    /** 进程内调用没有 Bean Validation 边界：必填与长度约束由提交器落实为 6002（否则超长值在落库时才炸 SQL 异常） */
    @Test
    void blankSubmitOrOversizedFields_rejected6002() {
        serviceWithEnvironment(APP);
        when(registry.containsType("demo-batch")).thenReturn(true);
        AsyncTaskSubmitRequest noSubmitter = request("demo-batch", null, null, null, null);
        noSubmitter.setSubmitBy(" ");
        assertThatThrownBy(() -> service.submit(noSubmitter))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6002)
                .hasMessageContaining("submitBy");
        assertThatThrownBy(() -> service.submit(request("demo-batch", null, "x".repeat(101), null, null)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6002)
                .hasMessageContaining("bizKey");
        AsyncTaskSubmitRequest longSubmitter = request("demo-batch", null, null, null, null);
        longSubmitter.setSubmitBy("u".repeat(51));
        assertThatThrownBy(() -> service.submit(longSubmitter))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6002);
        verify(mapper, never()).save(any());
    }

    @Test
    void oversizedTaskType_rejected6002_beforeRegistryLookup() {
        serviceWithEnvironment(APP);
        assertThatThrownBy(() -> service.submit(request("t".repeat(51), null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6002)
                .hasMessageContaining("taskType");
    }

    @Test
    void bizKeyConflict_rejected6003_withExistingTaskId() {
        serviceWithEnvironment(APP);
        when(registry.containsType("demo-batch")).thenReturn(true);
        AsyncTask existing = new AsyncTask();
        existing.setId(42L);
        when(mapper.findByTypeBiz("demo-batch", "order-1")).thenReturn(existing);
        assertThatThrownBy(() -> service.submit(request("demo-batch", null, "order-1", null, null)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6003)
                .hasMessageContaining("42");
    }

    @Test
    void concurrentDuplicateKey_rejected6003() {
        serviceWithEnvironment(APP);
        when(registry.containsType("demo-batch")).thenReturn(true);
        when(mapper.findByTypeBiz("demo-batch", "order-1")).thenReturn(null);
        when(mapper.save(any())).thenThrow(new DuplicateKeyException("uk_type_biz"));
        assertThatThrownBy(() -> service.submit(request("demo-batch", null, "order-1", null, null)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6003);
    }

    @Test
    void blankBizKey_skipsDedupProbe() {
        serviceWithEnvironment(APP);
        when(registry.containsType("demo-batch")).thenReturn(true);
        when(mapper.save(any())).thenAnswer(inv -> {
            ((AsyncTask) inv.getArgument(0)).setId(9L);
            return 1;
        });
        Long id = service.submit(request("demo-batch", "{\"total\": 10}", " ", null, null));
        assertThat(id).isEqualTo(9L);
        verify(mapper, never()).findByTypeBiz(any(), any());
    }

    /** 落库实体口径钉：排队态零进度、缺省 maxRetries=3/timeout=600、提交人直传、submitSource 空取应用名 */
    @Test
    void submit_defaultsApplied_submitSourceFallsBackToApplicationName() {
        serviceWithEnvironment(APP);
        when(registry.containsType("demo-batch")).thenReturn(true);
        ArgumentCaptor<AsyncTask> captor = ArgumentCaptor.forClass(AsyncTask.class);
        service.submit(request("demo-batch", "{\"total\": 10}", null, null, null));
        verify(mapper).save(captor.capture());
        AsyncTask saved = captor.getValue();
        assertThat(saved.getStatus()).isEqualTo(AsyncTask.StatusEnum.QUEUED.getCode());
        assertThat(saved.getProgress()).isZero();
        assertThat(saved.getRetryCount()).isZero();
        assertThat(saved.getMaxRetries()).isEqualTo(3);
        assertThat(saved.getTimeoutSeconds()).isEqualTo(600);
        assertThat(saved.getSubmitBy()).isEqualTo("admin");
        assertThat(saved.getSubmitSource()).isEqualTo(APP);
        assertThat(saved.getTaskType()).isEqualTo("demo-batch");
    }

    @Test
    void submit_explicitSubmitSourceKept() {
        serviceWithEnvironment(APP);
        when(registry.containsType("demo-batch")).thenReturn(true);
        AsyncTaskSubmitRequest req = request("demo-batch", null, null, 1, 60);
        req.setSubmitSource("cloud-bpmn");
        service.submit(req);
        ArgumentCaptor<AsyncTask> captor = ArgumentCaptor.forClass(AsyncTask.class);
        verify(mapper).save(captor.capture());
        assertThat(captor.getValue().getSubmitSource()).isEqualTo("cloud-bpmn");
        assertThat(captor.getValue().getMaxRetries()).isEqualTo(1);
        assertThat(captor.getValue().getTimeoutSeconds()).isEqualTo(60);
    }

    /** 应用名也缺失（异常形态）：submitSource 留空（列 DEFAULT NULL），不阻断提交 */
    @Test
    void submit_noApplicationName_submitSourceNull() {
        serviceWithEnvironment(null);
        when(registry.containsType("demo-batch")).thenReturn(true);
        service.submit(request("demo-batch", null, null, null, null));
        ArgumentCaptor<AsyncTask> captor = ArgumentCaptor.forClass(AsyncTask.class);
        verify(mapper).save(captor.capture());
        assertThat(captor.getValue().getSubmitSource()).isNull();
    }

    /** 提交器自身不得带事务：实现类不标注 @Transactional（事务边界归调用方业务方法） */
    @Test
    void submitService_isNotTransactional() {
        assertThat(AsyncTaskSubmitService.class.getAnnotationsByType(
                org.springframework.transaction.annotation.Transactional.class)).isEmpty();
        List.of(AsyncTaskSubmitService.class.getDeclaredMethods()).forEach(method ->
                assertThat(method.getAnnotationsByType(org.springframework.transaction.annotation.Transactional.class))
                        .as(method.getName() + " 不带 @Transactional").isEmpty());
    }
}
