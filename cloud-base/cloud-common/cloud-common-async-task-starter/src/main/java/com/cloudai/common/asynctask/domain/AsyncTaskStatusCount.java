package com.cloudai.common.asynctask.domain;

import lombok.Data;

import java.io.Serializable;

/**
 * 按状态分组计数的查询投影（async_task GROUP BY status 一行一个状态）。
 * 不是契约对象：服务层把它折叠进 AsyncTaskSummaryVo，对外不出现。
 */
@Data
public class AsyncTaskStatusCount implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 状态码 */
    private Integer status;

    /** 该状态行数 */
    private Long cnt;
}
