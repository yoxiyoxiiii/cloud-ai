package com.cloudai.common.asynctask.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.domain.AsyncTaskDetailVo;
import com.cloudai.common.asynctask.domain.AsyncTaskPageQuery;
import com.cloudai.common.asynctask.domain.AsyncTaskStatusCount;
import com.cloudai.common.asynctask.domain.AsyncTaskSummaryVo;
import com.cloudai.common.asynctask.domain.AsyncTaskVo;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.cloudai.common.core.domain.PageResult;
import com.cloudai.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 查询面单测（契约 §2/§3/§6）：分页筛选透传；详情 6006；摘要按五状态映射、缺状态计 0、total=五者之和、
 * service 名取 spring.application.name。
 */
@ExtendWith(MockitoExtension.class)
class AsyncTaskQueryServiceTest {

    @Mock
    private AsyncTaskMapper mapper;

    private AsyncTaskQueryService service(String applicationName) {
        MockEnvironment environment = new MockEnvironment().withProperty("spring.application.name", applicationName);
        return new AsyncTaskQueryService(mapper, environment);
    }

    private AsyncTask task(long id, int status) {
        AsyncTask task = new AsyncTask();
        task.setId(id);
        task.setTaskType("demo-batch");
        task.setStatus(status);
        task.setParams("{\"total\": 5}");
        task.setResult("{\"processed\": 5}");
        task.setTimeoutSeconds(600);
        task.setCancelRequested(0);
        task.setExecutorId("host:9202");
        return task;
    }

    private AsyncTaskStatusCount count(int status, long cnt) {
        AsyncTaskStatusCount count = new AsyncTaskStatusCount();
        count.setStatus(status);
        count.setCnt(cnt);
        return count;
    }

    @Test
    void pageList_passesFiltersAndConvertsRows() {
        AsyncTaskQueryService service = service("cloud-system");
        AsyncTaskPageQuery query = new AsyncTaskPageQuery();
        query.setPageNum(2);
        query.setPageSize(5);
        query.setStatus(0);
        query.setTaskType("demo-batch");
        query.setSubmitBy("admin");
        Page<AsyncTask> page = new Page<>(2, 5);
        page.setTotal(42);
        page.setRecords(List.of(task(7L, 0)));
        when(mapper.pageList(any(Page.class), any(Integer.class), any(String.class), any(String.class))).thenReturn(page);

        PageResult<AsyncTaskVo> result = service.pageList(query);

        ArgumentCaptor<Page<AsyncTask>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(mapper).pageList(pageCaptor.capture(), org.mockito.ArgumentMatchers.eq(0),
                org.mockito.ArgumentMatchers.eq("demo-batch"), org.mockito.ArgumentMatchers.eq("admin"));
        assertThat(pageCaptor.getValue().getCurrent()).isEqualTo(2);
        assertThat(pageCaptor.getValue().getSize()).isEqualTo(5);
        assertThat(result.getTotal()).isEqualTo(42);
        assertThat(result.getRows()).hasSize(1);
        assertThat(result.getRows().get(0).getTaskId()).isEqualTo(7L);
        assertThat(result.getRows().get(0).getStatus()).isZero();
    }

    @Test
    void pageList_blankFiltersPassedAsNull() {
        AsyncTaskQueryService service = service("cloud-system");
        AsyncTaskPageQuery query = new AsyncTaskPageQuery();
        query.setPageNum(1);
        query.setPageSize(10);
        query.setTaskType("");
        query.setSubmitBy("");
        when(mapper.pageList(any(Page.class), isNull(), any(String.class), any(String.class)))
                .thenReturn(new Page<>(1, 10));
        assertThat(service.pageList(query).getTotal()).isZero();
    }

    @Test
    void findById_returnsDetailVo() {
        AsyncTaskQueryService service = service("cloud-system");
        when(mapper.findById(1L)).thenReturn(task(1L, AsyncTask.StatusEnum.SUCCESS.getCode()));
        AsyncTaskDetailVo vo = service.findById(1L);
        assertThat(vo.getTaskId()).isEqualTo(1L);
        assertThat(vo.getParams()).isEqualTo("{\"total\": 5}");
        assertThat(vo.getResult()).isEqualTo("{\"processed\": 5}");
        assertThat(vo.getCancelRequested()).isZero();
        assertThat(vo.getExecutorId()).isEqualTo("host:9202");
        assertThat(vo.getTimeoutSeconds()).isEqualTo(600);
    }

    @Test
    void findById_missing_6006() {
        AsyncTaskQueryService service = service("cloud-system");
        when(mapper.findById(99L)).thenReturn(null);
        assertThatThrownBy(() -> service.findById(99L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 6006);
    }

    @Test
    void findSummary_mapsFiveStatuses_serviceNameFromApplicationName() {
        AsyncTaskQueryService service = service("cloud-system");
        when(mapper.countGroupByStatus()).thenReturn(List.of(count(0, 2L), count(1, 1L), count(2, 138L), count(3, 12L), count(4, 3L)));
        AsyncTaskSummaryVo vo = service.findSummary();
        assertThat(vo.getService()).isEqualTo("cloud-system");
        assertThat(vo.getQueued()).isEqualTo(2);
        assertThat(vo.getRunning()).isEqualTo(1);
        assertThat(vo.getSuccess()).isEqualTo(138);
        assertThat(vo.getFailed()).isEqualTo(12);
        assertThat(vo.getCanceled()).isEqualTo(3);
        assertThat(vo.getTotal()).isEqualTo(156);
    }

    @Test
    void findSummary_missingStatusesCountedAsZero() {
        AsyncTaskQueryService service = service("cloud-bpmn");
        when(mapper.countGroupByStatus()).thenReturn(List.of(count(2, 5L)));
        AsyncTaskSummaryVo vo = service.findSummary();
        assertThat(vo.getService()).isEqualTo("cloud-bpmn");
        assertThat(vo.getQueued()).isZero();
        assertThat(vo.getRunning()).isZero();
        assertThat(vo.getSuccess()).isEqualTo(5);
        assertThat(vo.getFailed()).isZero();
        assertThat(vo.getCanceled()).isZero();
        assertThat(vo.getTotal()).isEqualTo(5);
    }

    @Test
    void findSummary_emptyTable_allZero() {
        AsyncTaskQueryService service = service("cloud-system");
        when(mapper.countGroupByStatus()).thenReturn(List.of());
        assertThat(service.findSummary().getTotal()).isZero();
    }

    @Test
    void findSummary_noSingleRowCounts_noExtraQueries() {
        AsyncTaskQueryService service = service("cloud-system");
        when(mapper.countGroupByStatus()).thenReturn(List.of(count(1, 7L)));
        service.findSummary();
        verify(mapper, never()).findById(any());
    }

    @Test
    void findSummary_ignoresNullProjectionEntries() {
        AsyncTaskQueryService service = service("cloud-system");
        when(mapper.countGroupByStatus()).thenReturn(List.of(count(0, 1L), new AsyncTaskStatusCount()));
        assertThat(service.findSummary().getQueued()).isEqualTo(1);
        assertThat(service.findSummary().getTotal()).isEqualTo(1);
    }
}
