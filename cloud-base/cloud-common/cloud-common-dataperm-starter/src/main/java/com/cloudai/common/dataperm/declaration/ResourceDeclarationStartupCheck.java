package com.cloudai.common.dataperm.declaration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;

import java.util.List;
import java.util.function.Supplier;

/**
 * 数据权限资源声明的启动校验：bean 初始化时读一遍 classpath 上的声明文件，做「声明与代码一致」的全套核对
 * （文件结构、归属、类与字段、读路径标注），通过后打一行汇总日志，失败则抛 {@link ResourceDeclarationException}
 * 中断启动。实现 {@link InitializingBean} 是为了让核对早于 Web 端口开放——声明有错的服务不应该先对外提供服务再失败。
 *
 * <p>没有声明文件的服务（cloud-sso、cloud-aggregate 这类只是经依赖传递带着本组件）在这里是空操作：直接返回，
 * 不输出日志，也不要求任何配置。</p>
 */
@Slf4j
public final class ResourceDeclarationStartupCheck implements InitializingBean {

    private final String applicationName;
    private final Supplier<List<ResourceDeclaration>> source;

    /** 生产路径：声明文件从 classpath 读取 */
    public ResourceDeclarationStartupCheck(String applicationName) {
        this(applicationName, ResourceDeclarationLoader::loadFromClasspath);
    }

    /** 测试路径：声明清单由调用方提供 */
    public ResourceDeclarationStartupCheck(String applicationName, Supplier<List<ResourceDeclaration>> source) {
        this.applicationName = applicationName;
        this.source = source;
    }

    @Override
    public void afterPropertiesSet() {
        List<ResourceDeclaration> declarations = source.get();
        if (declarations.isEmpty()) {
            return;
        }
        VerificationSummary summary = ResourceDeclarationVerifier.verifyStartup(declarations, applicationName);
        log.info(summary.logLine());
    }
}
