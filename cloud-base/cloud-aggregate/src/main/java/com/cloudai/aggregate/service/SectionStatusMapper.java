package com.cloudai.aggregate.service;

import com.cloudai.aggregate.security.AggregateUserContext;
import com.cloudai.aggregate.vo.SectionStatusEnum;
import com.cloudai.common.core.domain.R;
import com.cloudai.common.core.exception.ErrorCode;
import com.cloudai.common.security.constant.SecurityConstants;

import java.util.Arrays;
import java.util.Map;

/**
 * 聚合段公共口径（工作台与异步任务总览两处编排共用，避免复制）：
 * 段准入预判（按 X-User-Perms 判权）与段状态转译（下游 code → 段状态/msg/data，契约转译表）。
 * 全部无状态静态方法，读当前线程的聚合用户上下文。
 */
final class SectionStatusMapper {

    /** Feign 调用异常段文案（契约转译表：非降级异常的兜底文案） */
    static final String DOWNSTREAM_CALL_FAILED_MSG = "下游调用异常";

    private SectionStatusMapper() {
    }

    /** 段准入预判：X-User-Perms 与下游 authorities 同源（网关同注入），预判与下游判定等价 */
    static boolean hasPerm(String perm) {
        Map<String, String> headers = AggregateUserContext.get();
        String perms = headers == null ? null : headers.get(SecurityConstants.HEADER_USER_PERMS);
        if (perms == null || perms.isBlank()) {
            return false;
        }
        return Arrays.stream(perms.split(SecurityConstants.PERMS_SEPARATOR))
                .map(String::trim)
                .anyMatch(perm::equals);
    }

    /** 下游 code → 段状态转译（契约转译表）：200→200 / 403→7001 / 其它→7002 */
    static SectionStatusEnum statusOf(R<?> resp) {
        if (resp.getCode() == ErrorCode.SUCCESS.getCode()) {
            return SectionStatusEnum.OK;
        }
        return resp.getCode() == ErrorCode.FORBIDDEN.getCode()
                ? SectionStatusEnum.NO_PERM : SectionStatusEnum.DOWNSTREAM_ERROR;
    }

    /** 段 msg：正常取 SUCCESS 文案、403 沿下游 FORBIDDEN 文案（同源同字）、失败取下游 msg */
    static String msgOf(R<?> resp) {
        if (resp.getCode() == ErrorCode.SUCCESS.getCode()) {
            return ErrorCode.SUCCESS.getMsg();
        }
        return resp.getCode() == ErrorCode.FORBIDDEN.getCode()
                ? ErrorCode.FORBIDDEN.getMsg() : resp.getMsg();
    }

    /** 段 data：仅正常段透传下游数据，失败段恒 null（契约约定，前端不解引用） */
    static <D> D successData(R<D> resp) {
        return resp.getCode() == ErrorCode.SUCCESS.getCode() ? resp.getData() : null;
    }
}
