package com.cloudai.common.dataperm.declaration;

/**
 * 声明文件里资源的种类，对应注册表的三个注册方法：本地（规则与受控读路径都在本服务）、跨服务（规则库在
 * 另一个服务）、仅列级（只有列裁剪、没有行级过滤）。文件里的写法是小写取值（local、remote、column_only），
 * 与枚举常量名不同，所以带一个文件取值字段。
 */
public enum DeclarationKindEnum {

    LOCAL("local"),
    REMOTE("remote"),
    COLUMN_ONLY("column_only");

    /** 文件里的写法 */
    private final String fileValue;

    DeclarationKindEnum(String fileValue) {
        this.fileValue = fileValue;
    }

    public String getFileValue() {
        return fileValue;
    }

    /** 按文件里的写法查找；写法不在三种之内返回 null，由调用方报错 */
    public static DeclarationKindEnum fromFileValue(String fileValue) {
        for (DeclarationKindEnum kind : values()) {
            if (kind.fileValue.equals(fileValue)) {
                return kind;
            }
        }
        return null;
    }
}
