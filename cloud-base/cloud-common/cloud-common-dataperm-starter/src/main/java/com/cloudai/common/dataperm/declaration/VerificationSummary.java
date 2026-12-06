package com.cloudai.common.dataperm.declaration;

/**
 * 一组声明文件通过校验后的汇总：资源总数按三种资源种类分计，外加可配列、可过滤列、受控读路径三项总数。
 * 启动校验 bean 把 {@link #logLine()} 打成一行日志，运维看这一行就知道本服务声明了多少资源、校验覆盖了哪些检查项。
 */
public record VerificationSummary(int resourceCount, int localCount, int remoteCount, int columnOnlyCount,
        int configurableColumnCount, int filterColumnCount, int readPathCount) {

    /** 启动日志里的汇总行（通过校验后打印，一行一个服务） */
    public String logLine() {
        return String.format(
                "数据权限资源声明校验通过：资源 %d 个（本地 %d / 跨服务 %d / 仅列级 %d），可配列 %d 个，可过滤列 %d 个，"
                        + "受控读路径 %d 条；检查项：文件结构、归属、类与字段、读路径标注",
                resourceCount, localCount, remoteCount, columnOnlyCount,
                configurableColumnCount, filterColumnCount, readPathCount);
    }
}
