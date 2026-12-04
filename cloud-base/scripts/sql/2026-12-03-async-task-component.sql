-- =====================================================================
-- 异步任务组件：cloud-system 库建表（2026-12-03 组件化轮）
-- 设计 docs/superpowers/specs/2026-12-03-async-task-component-design.md（§4.3 数据模型 / §6 退役面）
-- 契约 docs/superpowers/contracts/2026-12-03-async-task-component-api.md（§13 配置键与落库）
-- 一段：cloud_system.async_task 建表——DDL 与 2026-11-10 任务中心设计 §4 逐列相同（列、COMMENT、三索引）。
--   表由独立 cloud-task 服务库迁入宿主 cloud-system 库，由通用组件 cloud-common-async-task-starter 读写；
--   其它服务接入组件时在自己的库建同一张表（同一份 DDL 改库名）。
-- ⚠️ 执行前前置断言（不满足→停下排查回报，不盲跑；落库脚本 scripts/sql/2026-12-03-async-task-apply.py 已内置，
--   create 子命令：uv run --project cloud-ai-common python cloud-base/scripts/sql/2026-12-03-async-task-apply.py create）：
--   1) SHOW TABLES IN cloud_system LIKE 'async_task';   -- 应 0 行（已存在说明已执行过或另有来源，不重放）
-- 不可重放：无 IF NOT EXISTS——重放报 table already exists；需重建先 DROP TABLE cloud_system.async_task。
-- 配套：旧任务库 cloud_task 的删除与 xxl-job 组 5 / 任务 13 的清理见单独脚本 2026-12-03-task-center-retire.sql
--   （其前置断言更严：只允许 demo-batch 且无执行中行，否则停下上报不盲删）。
-- 基线同步：cloud_system.sql 已同步本表 DDL；cloud_task.sql 已删除；xxl-job 基线 2026-10-09-xxl-job-init.sql 已去组 5 / 任务 13。
-- =====================================================================

-- 流水式表：任务行无软删语义，终态行到期物理清理（沿 mq_tx_log / sys_shared_secret 先例）——无 deleted 列；
-- uk_type_biz=提交幂等查重 + 并发 TOCTOU 兜底（biz_key 可 NULL：多 NULL 共存=不传键不查重；
--   同 key 终态后不可再提交新行——重跑走重试端点，契约 §2 注明）；
-- idx_status_create=秒级认领扫描主路径（status=0 等值 + create_time 升序）+ 状态筛选分页
--   + 本机看门狗与僵尸扫描（status=1 等值后行级过滤）+ 摘要分组计数（GROUP BY status 覆盖索引，不另建）；
-- idx_create_time=无筛选时默认时间倒序分页（idx_status_create 最左列非等值用不上）
CREATE TABLE cloud_system.async_task (
    id               BIGINT        NOT NULL AUTO_INCREMENT COMMENT '任务ID（对外字符串化，全局 Jackson Long→String 口径）',
    task_type        VARCHAR(50)   NOT NULL COMMENT '任务类型码（handler 注册键，如 demo-batch）',
    biz_key          VARCHAR(100)  DEFAULT NULL COMMENT '业务幂等键（NULL=不查重；非空时与 task_type 库级唯一，防双击/重试风暴重复提交）',
    status           TINYINT       NOT NULL DEFAULT 0 COMMENT '状态：0排队 1执行中 2成功 3失败(含超时) 4已取消',
    progress         INT           NOT NULL DEFAULT 0 COMMENT '进度百分比 0-100',
    phase            VARCHAR(50)   DEFAULT NULL COMMENT '执行阶段描述（handler 上报，如 批处理中）',
    params           JSON          DEFAULT NULL COMMENT '任务参数（提交方 JSON 对象文本，handler 按类型自解析）',
    result           JSON          DEFAULT NULL COMMENT '成功结果摘要（handler 返回，JSON 文本）',
    error_msg        VARCHAR(1000) DEFAULT NULL COMMENT '失败原因（异常摘要或超时说明；成功/取消为 NULL）',
    cancel_requested TINYINT       NOT NULL DEFAULT 0 COMMENT '协作式取消标志：1=已请求取消（handler 检查点生效后转取消终态）',
    retry_count      INT           NOT NULL DEFAULT 0 COMMENT '已重试次数（自动+手动共计数）',
    max_retries      INT           NOT NULL DEFAULT 3 COMMENT '最大自动重试次数（提交可指定；耗尽后失败为终态）',
    timeout_seconds  INT           NOT NULL DEFAULT 600 COMMENT '执行超时秒数（提交可指定；超时判失败）',
    executor_id      VARCHAR(64)   DEFAULT NULL COMMENT '归属执行器标识 host:port（认领时写入；恢复/交接/进度/终态/自动重试按它限定只动本机行）',
    submit_by        VARCHAR(50)   DEFAULT NULL COMMENT '提交人账号（业务方从登录态显式传入，审计用）',
    submit_source    VARCHAR(50)   DEFAULT NULL COMMENT '提交来源服务名（如 cloud-system，列表筛选用）',
    start_time       DATETIME      DEFAULT NULL COMMENT '开始执行时间（超时判定基准，按数据库时钟比较）',
    finish_time      DATETIME      DEFAULT NULL COMMENT '终态时间',
    create_time      DATETIME      DEFAULT NULL COMMENT '提交时间',
    update_time      DATETIME      DEFAULT NULL COMMENT '状态/进度更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_type_biz (task_type, biz_key),
    KEY idx_status_create (status, create_time),
    KEY idx_create_time (create_time)
) ENGINE = InnoDB COMMENT = '异步任务表（异步任务组件流水表，每接入服务库一张；终态行到期物理清理）';
