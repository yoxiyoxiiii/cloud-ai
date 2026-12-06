package com.cloudai.common.dataperm;

import java.time.LocalDate;

/**
 * 校验器测试夹具：可过滤列所在的实体，继承 {@link DeclarationSampleBase}。
 * 四个自身字段加父类的主键共五个可过滤列，覆盖数值、字符串、日期三种类型。
 */
public class DeclarationSampleEntity extends DeclarationSampleBase {

    private Integer leaveType;

    private LocalDate startDate;

    private LocalDate endDate;

    private String title;

    public Integer getLeaveType() {
        return leaveType;
    }

    public void setLeaveType(Integer leaveType) {
        this.leaveType = leaveType;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
    }

    public LocalDate getEndDate() {
        return endDate;
    }

    public void setEndDate(LocalDate endDate) {
        this.endDate = endDate;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }
}
