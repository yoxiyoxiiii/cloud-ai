package com.cloudai.common.asynctask.mapper;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Mapper XML 绑定冒烟：XML 可解析且 18 个语句与接口一一绑定，状态推进语句保持单语句条件写形态。
 * resultType 写错/命名空间错位/归属条件（executor_id）被改丢在编译期无捕获（Maven 不校验 XML 语义），
 * 此测试封住该回归面。不连库：直接以 XMLMapperBuilder 解析 XML 构建 SqlSessionFactory（配置与生产一致：
 * MP MybatisConfiguration + mapUnderscoreToCamelCase=true，宿主 application.yml 显式声明）。
 */
class MapperXmlBindingTest {

    private static final String NAMESPACE = AsyncTaskMapper.class.getName() + ".";

    private static final String[] XML_LOCATIONS = {
            "mapper/AsyncTaskMapper.xml"
    };

    @Test
    void allXmlStatementsBound() throws IOException {
        SqlSessionFactory factory = buildFactory();

        Collection<String> mappings = factory.getConfiguration().getMappedStatementNames();
        // 18 语句：findById/pageList/findByTypeBiz/save/listQueuedIds/claimTasks/listClaimed/
        // updateProgress/updateTerminal/cancelQueued/flagCancelRunning/retryTask/requeueFailed/
        // requeueOwnRunning/listOwnTimedOutIds/listZombieRunning/deleteTerminalBefore/countGroupByStatus
        assertThat(mappings.stream().filter(n -> n.startsWith(AsyncTaskMapper.class.getName())).count())
                .isEqualTo(18);
        assertThat(mappings).contains(
                NAMESPACE + "findById",
                NAMESPACE + "pageList",
                NAMESPACE + "findByTypeBiz",
                NAMESPACE + "save",
                NAMESPACE + "listQueuedIds",
                NAMESPACE + "claimTasks",
                NAMESPACE + "listClaimed",
                NAMESPACE + "updateProgress",
                NAMESPACE + "updateTerminal",
                NAMESPACE + "cancelQueued",
                NAMESPACE + "flagCancelRunning",
                NAMESPACE + "retryTask",
                NAMESPACE + "requeueFailed",
                NAMESPACE + "requeueOwnRunning",
                NAMESPACE + "listOwnTimedOutIds",
                NAMESPACE + "listZombieRunning",
                NAMESPACE + "deleteTerminalBefore",
                NAMESPACE + "countGroupByStatus");
        // 全表 requeueRunning 已删除：恢复/交接只能动本机身份的行
        assertThat(mappings).doesNotContain(NAMESPACE + "requeueRunning");
    }

    @Test
    void claimAndUpdateStatementsAreConditionalWrites() throws IOException {
        // 状态机零事务口径钉：认领与终态推进必须是单语句条件写（WHERE 带 status 条件），
        // CAS 语义依赖——被改丢条件写即并发竞争破坏，构建期红
        SqlSessionFactory factory = buildFactory();
        // 含动态标签（foreach/<if>）的语句须传参 Map 才能求值 BoundSql
        Map<String, Object> claimParams = new HashMap<>();
        claimParams.put("ids", List.of(1L));
        claimParams.put("executorId", "host:9202");
        assertSqlContains(factory, "claimTasks", claimParams, "AND status = 0");
        assertSqlContains(factory, "claimTasks", claimParams, "executor_id = ?");
        Map<String, Object> terminalParams = new HashMap<>();
        terminalParams.put("id", 1L);
        terminalParams.put("status", 3);
        terminalParams.put("errorMsg", "e");
        terminalParams.put("result", "r");
        terminalParams.put("executorId", "host:9202");
        assertSqlContains(factory, "updateTerminal", terminalParams, "AND status = 1");
        assertSqlContains(factory, "updateTerminal", terminalParams, "AND executor_id = ?");
        assertSqlContains(factory, "cancelQueued", null, "AND status = 0");
        assertSqlContains(factory, "flagCancelRunning", null, "AND status = 1");
        assertSqlContains(factory, "retryTask", null, "AND status IN (3, 4)");
        assertSqlContains(factory, "requeueOwnRunning", Map.of("executorId", "host:9202"), "WHERE status = 1");
        assertSqlContains(factory, "requeueOwnRunning", Map.of("executorId", "host:9202"), "AND executor_id = ?");
        assertSqlContains(factory, "requeueOwnRunning", Map.of("executorId", "host:9202"), "executor_id = NULL");
    }

    /** 归属条件可空：僵尸判死传行自带 id（NULL 时不加条件，避免运行中行因 executor_id 为空而永远判不死）；
     *  只看 WHERE 子句——SET 里的 executor_id = NULL 是回队时清归属，与条件无关 */
    @Test
    void executorOwnershipConditionIsOptionalWhenExecutorIdNull() throws IOException {
        SqlSessionFactory factory = buildFactory();
        Map<String, Object> noExecutor = new HashMap<>();
        noExecutor.put("id", 1L);
        noExecutor.put("status", 3);
        noExecutor.put("errorMsg", "e");
        noExecutor.put("result", null);
        noExecutor.put("executorId", null);
        assertThat(whereOf(factory, "updateTerminal", noExecutor)).doesNotContain("executor_id");
        Map<String, Object> requeue = new HashMap<>();
        requeue.put("id", 1L);
        requeue.put("executorId", null);
        assertThat(whereOf(factory, "requeueFailed", requeue)).doesNotContain("executor_id");
        Map<String, Object> progress = new HashMap<>();
        progress.put("id", 1L);
        progress.put("progress", 50);
        progress.put("phase", "p");
        progress.put("executorId", null);
        assertThat(whereOf(factory, "updateProgress", progress)).doesNotContain("executor_id");
    }

    /** 超时判定一律用数据库时钟：本机看门狗与僵尸判死两条路径都是 TIMESTAMPADD(... start_time) 与 NOW() 比较 */
    @Test
    void timeoutStatementsUseDatabaseClock() throws IOException {
        SqlSessionFactory factory = buildFactory();
        String own = sqlOf(factory, "listOwnTimedOutIds", Map.of("executorId", "host:9202"));
        assertThat(own).contains("TIMESTAMPADD(SECOND, timeout_seconds, start_time) < NOW()")
                .contains("executor_id = ?").contains("status = 1");
        String zombie = sqlOf(factory, "listZombieRunning", Map.of("limit", 200, "graceSeconds", 300));
        assertThat(zombie).contains("TIMESTAMPADD(SECOND, timeout_seconds + ?, start_time) < NOW()")
                .doesNotContain("300");
        String summary = sqlOf(factory, "countGroupByStatus", null);
        assertThat(summary).contains("GROUP BY status");
    }

    private void assertSqlContains(SqlSessionFactory factory, String statement, Map<String, Object> params,
                                   String fragment) {
        assertThat(sqlOf(factory, statement, params))
                .as("语句 %s 须含条件片段 %s（单语句条件写口径）", statement, fragment).contains(fragment);
    }

    private String sqlOf(SqlSessionFactory factory, String statement, Map<String, Object> params) {
        return factory.getConfiguration().getMappedStatement(NAMESPACE + statement)
                .getBoundSql(params).getSql();
    }

    /** 只取 WHERE 起的部分（条件写形态的断言对象，排除 SET 列） */
    private String whereOf(SqlSessionFactory factory, String statement, Map<String, Object> params) {
        String sql = sqlOf(factory, statement, params);
        return sql.substring(sql.indexOf("WHERE"));
    }

    /** 与生产一致的配置构建 SqlSessionFactory（逐个解析 XML，不连库） */
    private static SqlSessionFactory buildFactory() throws IOException {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        for (String location : XML_LOCATIONS) {
            try (InputStream in = Resources.getResourceAsStream(location)) {
                new XMLMapperBuilder(in, configuration, location, configuration.getSqlFragments()).parse();
            }
        }
        return new SqlSessionFactoryBuilder().build(configuration);
    }
}
