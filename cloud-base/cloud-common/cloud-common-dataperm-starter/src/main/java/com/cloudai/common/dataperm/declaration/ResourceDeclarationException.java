package com.cloudai.common.dataperm.declaration;

/**
 * 声明文件不合法：文件读不了、结构不对、或声明与代码不一致。它是 IllegalStateException 的子类——声明错误
 * 属于代码缺陷而不是运行时数据，所以没有开关、不降级为告警，启动期与构建期都直接失败。
 * 消息统一以「数据权限资源声明文件 <文件名>」开头，便于在启动日志里定位到具体文件。
 */
public class ResourceDeclarationException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public ResourceDeclarationException(String message) {
        super(message);
    }

    public ResourceDeclarationException(String message, Throwable cause) {
        super(message, cause);
    }
}
