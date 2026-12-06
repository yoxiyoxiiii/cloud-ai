package com.cloudai.common.dataperm;

import com.cloudai.common.dataperm.annotation.DataPermVo;

/**
 * 校验器测试夹具：带 {@link DataPermVo} 的列载体 VO。title、reason 是可配列（String），id 是非 String 字段，
 * 用来验证「可配列必须是 String」这条断言确实生效。
 */
@DataPermVo
public class DeclarationSampleVo {

    private Long id;

    private String title;

    private String reason;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
