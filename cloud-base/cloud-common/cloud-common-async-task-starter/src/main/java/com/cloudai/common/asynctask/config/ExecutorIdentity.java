package com.cloudai.common.asynctask.config;

import org.springframework.core.env.Environment;

import java.net.InetAddress;
import java.util.Objects;

/**
 * 执行器身份：写进 async_task.executor_id 的归属标识，也是启动恢复与停机交接「只动本机行」的筛选键。
 * 默认 hostname:server.port——同主机同端口不能绑两次，活实例间天然唯一；同机重启身份不变，这正是只恢复本节点任务的前提。
 * 可用 cloud.common.async-task.executor-id 覆盖（容器化每次部署换主机名时钉稳定值）。
 */
public final class ExecutorIdentity {

    /** 未显式配置 server.port 时按框架默认端口兜底（非 web 测试上下文 / 未配端口的宿主不得因此抛异常） */
    static final String DEFAULT_PORT = "8080";

    private static final String UNKNOWN_HOST = "unknown-host";

    private final String id;

    public ExecutorIdentity(String id) {
        this.id = Objects.requireNonNull(id, "executor id");
    }

    /** 配置值优先；否则 hostname:server.port，主机名取不到回退 unknown-host */
    public static ExecutorIdentity resolve(AsyncTaskProperties properties, Environment environment) {
        String configured = properties.getExecutorId();
        if (configured != null && !configured.isBlank()) {
            return new ExecutorIdentity(configured.trim());
        }
        return new ExecutorIdentity(hostname() + ":" + port(environment));
    }

    private static String hostname() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            return (host == null || host.isBlank()) ? UNKNOWN_HOST : host;
        } catch (Exception e) {
            return UNKNOWN_HOST;
        }
    }

    private static String port(Environment environment) {
        String port = environment.getProperty("server.port");
        return (port == null || port.isBlank()) ? DEFAULT_PORT : port.trim();
    }

    public String getId() {
        return id;
    }

    @Override
    public String toString() {
        return id;
    }
}
