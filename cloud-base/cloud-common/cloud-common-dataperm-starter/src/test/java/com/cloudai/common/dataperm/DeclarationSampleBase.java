package com.cloudai.common.dataperm;

/**
 * 校验器测试夹具：实体的父类，只放主键。可过滤列断言必须沿类层级找到父类字段，
 * 这里的 id 就是用来验证「父类字段也算实体字段」的。
 */
public class DeclarationSampleBase {

    private Long id;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }
}
