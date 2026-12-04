package com.cloudai.aggregate.vo;

import com.cloudai.system.api.domain.AsyncTaskSummaryVo;
import lombok.Data;

import java.io.Serializable;

/**
 * 异步任务摘要段（一个下游服务一段）：段对象统一结构 status/msg/data——status ≠ 200 时 data 恒 null。
 * 段状态 200 / 7001 / 7002 沿工作台段状态枚举 SectionStatusEnum。
 */
@Data
public class AsyncTaskSectionVo implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Nacos 服务名（来自聚合静态配置） */
    private String service;

    /** 该服务的网关前缀（前端据此拼明细接口 {gatewayPath}/async-task/...） */
    private String gatewayPath;

    /** 段状态码（SectionStatusEnum：200/7001/7002） */
    private Integer status;

    /** 段状态说明文案（判断只认 status，msg 仅展示） */
    private String msg;

    /** 段数据（该服务的状态计数摘要；失败段 null） */
    private AsyncTaskSummaryVo data;
}
