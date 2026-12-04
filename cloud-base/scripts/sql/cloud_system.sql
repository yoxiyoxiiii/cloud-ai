-- cloud-system 库初始化（最小闭环：RBAC 5 表 + 初始数据）
-- ⚠️ 开发环境初始化脚本：DROP 并重建 cloud_system 全部表，生产环境禁止执行
CREATE DATABASE IF NOT EXISTS cloud_system DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
-- 引用完整性由服务层维护（微服务惯例，不建外键）；实测 MySQL 5.7.24+
USE cloud_system;

DROP TABLE IF EXISTS sys_user_role;
DROP TABLE IF EXISTS sys_role_menu;
DROP TABLE IF EXISTS sys_user;
DROP TABLE IF EXISTS sys_role;
DROP TABLE IF EXISTS sys_menu;
DROP TABLE IF EXISTS sys_dict_data;
DROP TABLE IF EXISTS sys_dict_type;
DROP TABLE IF EXISTS sys_leave;
DROP TABLE IF EXISTS sys_dept;
DROP TABLE IF EXISTS sys_data_perm_rule;
DROP TABLE IF EXISTS sys_data_perm_column;
DROP TABLE IF EXISTS sys_data_perm_log;
DROP TABLE IF EXISTS mq_tx_log;
DROP TABLE IF EXISTS mq_consume_dedup;
DROP TABLE IF EXISTS approval_projection;
DROP TABLE IF EXISTS mq_dlq_log;
DROP TABLE IF EXISTS sys_table_config;
DROP TABLE IF EXISTS sys_notify_user_stat;
DROP TABLE IF EXISTS sys_notify_user_message;
DROP TABLE IF EXISTS sys_notify_message;
DROP TABLE IF EXISTS sys_notify_template;
DROP TABLE IF EXISTS sys_shared_secret;
DROP TABLE IF EXISTS async_task;

-- 用户
CREATE TABLE sys_user (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '用户ID',
    account     VARCHAR(30)  NOT NULL COMMENT '登录账号',
    nickname    VARCHAR(30)  NOT NULL DEFAULT '' COMMENT '昵称',
    mobile      VARCHAR(20)  DEFAULT NULL COMMENT '手机号（可空=未填；数据权限资源 user 的可配列，可被列规则脱敏为 *** 或隐藏为 null）',
    email       VARCHAR(64)  DEFAULT NULL COMMENT '邮箱（可空=未填；数据权限资源 user 的可配列，可被列规则脱敏为 *** 或隐藏为 null）',
    dept_id     BIGINT       NULL     COMMENT '部门ID（sys_dept.id；NULL=未挂部门，部门类档位求值展开为空集）',
    password    VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码散列',
    status      TINYINT      NOT NULL DEFAULT 0 COMMENT '0正常 1停用',
    is_builtin  TINYINT      NOT NULL DEFAULT 0 COMMENT '内置标记：1=系统内置（禁删禁停用，昵称可改），0=用户创建',
    create_by   VARCHAR(30)  DEFAULT NULL COMMENT '创建人',
    create_time DATETIME     DEFAULT NULL COMMENT '创建时间',
    update_by   VARCHAR(30)  DEFAULT NULL COMMENT '更新人',
    update_time DATETIME     DEFAULT NULL COMMENT '更新时间',
    deleted     TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_account (account),
    KEY idx_dept_id (dept_id)
) ENGINE = InnoDB COMMENT = '用户表';

-- 角色
CREATE TABLE sys_role (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '角色ID',
    name        VARCHAR(30) NOT NULL COMMENT '角色名称',
    role_key    VARCHAR(30) NOT NULL COMMENT '角色标识',
    status      TINYINT     NOT NULL DEFAULT 0 COMMENT '0正常 1停用',
    is_builtin  TINYINT     NOT NULL DEFAULT 0 COMMENT '内置标记：1=系统内置（禁删禁改含停用），0=用户创建',
    create_by   VARCHAR(30)  DEFAULT NULL COMMENT '创建人',
    create_time DATETIME    DEFAULT NULL COMMENT '创建时间',
    update_by   VARCHAR(30)  DEFAULT NULL COMMENT '更新人',
    update_time DATETIME    DEFAULT NULL COMMENT '更新时间',
    deleted     TINYINT     NOT NULL DEFAULT 0 COMMENT '逻辑删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_role_key (role_key)
) ENGINE = InnoDB COMMENT = '角色表';

-- 菜单/权限（M目录 C菜单 F按钮；perms 为权限标识，按钮/菜单有效）
CREATE TABLE sys_menu (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '菜单ID',
    parent_id   BIGINT      NOT NULL DEFAULT 0 COMMENT '父ID，0为根',
    name        VARCHAR(30) NOT NULL COMMENT '名称',
    perms       VARCHAR(50) NOT NULL DEFAULT '' COMMENT '权限标识，如 system:user:list',
    type        CHAR(1)     NOT NULL DEFAULT 'C' COMMENT 'M目录 C菜单 F按钮',
    path        VARCHAR(100) NOT NULL DEFAULT '' COMMENT '前端路由路径，C型菜单有效（以/开头），空串=不进导航',
    icon        VARCHAR(50)  NOT NULL DEFAULT '' COMMENT '菜单图标名（@element-plus/icons-vue 组件名），空串=默认图标',
    sort        INT         NOT NULL DEFAULT 0 COMMENT '排序',
    status      TINYINT     NOT NULL DEFAULT 0 COMMENT '0正常 1停用',
    is_builtin  TINYINT     NOT NULL DEFAULT 0 COMMENT '内置标记：1=系统内置（禁删禁改含停用），0=用户创建',
    create_by   VARCHAR(30)  DEFAULT NULL COMMENT '创建人',
    create_time DATETIME    DEFAULT NULL COMMENT '创建时间',
    update_by   VARCHAR(30)  DEFAULT NULL COMMENT '更新人',
    update_time DATETIME    DEFAULT NULL COMMENT '更新时间',
    deleted     TINYINT     NOT NULL DEFAULT 0 COMMENT '逻辑删除',
    PRIMARY KEY (id),
    KEY idx_parent_id (parent_id)
) ENGINE = InnoDB COMMENT = '菜单权限表';

-- 部门表（数据权限轮 2026-10-10，设计 §3.1；与增量脚本 2026-10-10-data-permission.sql 同步落同一份定义）：
-- parent_id=0 为根的邻接表（沿 sys_menu 先例）。
-- 索引取舍：uk_parent_name 一键三用——同级重名查重 / 父节点子级扫描（最左前缀 parent_id）；
--   不另建 idx_parent_id（被 uk 最左前缀覆盖，沿 uk_type_value 先例）；不建 deleted 单列（0/1 低选择性）。
CREATE TABLE sys_dept (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '部门ID',
    parent_id   BIGINT      NOT NULL DEFAULT 0 COMMENT '父部门ID，0为根',
    name        VARCHAR(30) NOT NULL COMMENT '部门名称',
    sort        INT         NOT NULL DEFAULT 0 COMMENT '排序（同级内升序）',
    status      TINYINT     NOT NULL DEFAULT 0 COMMENT '0正常 1停用',
    is_builtin  TINYINT     NOT NULL DEFAULT 0 COMMENT '内置标记：1=系统内置根部门（禁删），0=用户创建',
    create_by   VARCHAR(30) DEFAULT NULL COMMENT '创建人',
    create_time DATETIME    DEFAULT NULL COMMENT '创建时间',
    update_by   VARCHAR(30) DEFAULT NULL COMMENT '更新人',
    update_time DATETIME    DEFAULT NULL COMMENT '更新时间',
    deleted     TINYINT     NOT NULL DEFAULT 0 COMMENT '逻辑删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_parent_name (parent_id, name)
) ENGINE = InnoDB COMMENT = '部门表（树形，parent_id=0 为根；同级重名由 uk_parent_name 约束）';

-- 字典类型/字典项（数据字典管理，2026-10-07；与增量脚本 2026-10-07-dict-mgmt.sql 同步落同一份定义）
CREATE TABLE sys_dict_type (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '字典类型ID',
    dict_name   VARCHAR(30) NOT NULL COMMENT '字典名称，如：用户状态',
    dict_key    VARCHAR(50) NOT NULL COMMENT '字典键，全库唯一，如：user_status',
    status      TINYINT     NOT NULL DEFAULT 0 COMMENT '0正常 1停用',
    is_builtin  TINYINT     NOT NULL DEFAULT 0 COMMENT '内置标记：1=系统内置（禁删禁改含停用），0=用户创建',
    create_by   VARCHAR(30)  DEFAULT NULL COMMENT '创建人',
    create_time DATETIME     DEFAULT NULL COMMENT '创建时间',
    update_by   VARCHAR(30)  DEFAULT NULL COMMENT '更新人',
    update_time DATETIME     DEFAULT NULL COMMENT '更新时间',
    deleted     TINYINT     NOT NULL DEFAULT 0 COMMENT '逻辑删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_dict_key (dict_key)
) ENGINE = InnoDB COMMENT = '字典类型表';

-- (dict_type_id, value) 类型内唯一；最左前缀兼作项列表索引，不另建 idx；value 非保留关键字可裸用
CREATE TABLE sys_dict_data (
    id           BIGINT      NOT NULL AUTO_INCREMENT COMMENT '字典项ID',
    dict_type_id BIGINT      NOT NULL COMMENT '所属字典类型ID（sys_dict_type.id，引用完整性由服务层维护，无外键）',
    label        VARCHAR(50) NOT NULL COMMENT '展示标签，如：启用',
    value        VARCHAR(50) NOT NULL COMMENT '存库值，同类型内唯一，如：0',
    sort         INT         NOT NULL DEFAULT 0 COMMENT '排序（同类型内升序）',
    status       TINYINT     NOT NULL DEFAULT 0 COMMENT '0正常 1停用',
    is_builtin   TINYINT     NOT NULL DEFAULT 0 COMMENT '内置标记：1=系统内置（禁删禁改含停用），0=用户创建',
    create_by    VARCHAR(30)  DEFAULT NULL COMMENT '创建人',
    create_time  DATETIME     DEFAULT NULL COMMENT '创建时间',
    update_by    VARCHAR(30)  DEFAULT NULL COMMENT '更新人',
    update_time  DATETIME     DEFAULT NULL COMMENT '更新时间',
    deleted      TINYINT     NOT NULL DEFAULT 0 COMMENT '逻辑删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_type_value (dict_type_id, value)
) ENGINE = InnoDB COMMENT = '字典项表';

-- 请假单（审批平台化：业务台账迁 cloud-system，契约 2026-10-08-approval-platform-api §5/设计 D4；
-- 2026-10-09 投影改造：快照列 status/approval_id 退役物理删除（Q2=A）——对外 status/approvalId 由
-- 读路径 LEFT JOIN approval_projection 派生/直出（契约 2026-10-09-approval-projection-api §4.1），
-- 本表仅业务台账字段；同一业务单据唯一审批由平台侧 bpmn_approval.uk_business 保证）
-- 索引设计（沿 bpmn_leave 先例）：idx_apply_user(apply_user, deleted)：唯一过滤面「我的请假」
--   WHERE apply_user=? AND deleted=0 ORDER BY id DESC；uk_ 无（title 可重名）
CREATE TABLE sys_leave (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '请假单ID（即平台 bpmn_approval.business_key；MQ 事务消息形态下 snowflake 预生成显式插入）',
    title        VARCHAR(100) NOT NULL COMMENT '请假标题（e2e 前缀锚点）',
    leave_type   TINYINT      NOT NULL COMMENT '请假类型：1事假 2病假 3年假（字典 system_leave_type）',
    start_date   DATE         NOT NULL COMMENT '开始日期',
    end_date     DATE         NOT NULL COMMENT '结束日期',
    reason       VARCHAR(500) NULL     COMMENT '事由说明',
    apply_user   VARCHAR(30)  NOT NULL COMMENT '申请人账号（sys_user.account）',
    approver     VARCHAR(30)  NOT NULL COMMENT '审批人账号（发起时指定，引擎 assignee）',
    create_by    VARCHAR(30)  NULL     COMMENT '创建人',
    create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by    VARCHAR(30)  NULL     COMMENT '更新人',
    update_time  DATETIME     NULL     COMMENT '更新时间',
    deleted      TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除：0正常 1已删',
    PRIMARY KEY (id),
    KEY idx_apply_user (apply_user, deleted)
) ENGINE = InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT = '请假单（cloud-system 业务台账；审批编排经 cloud-bpmn /inner/approval）';

CREATE TABLE sys_user_role (
    id          BIGINT   NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    user_id     BIGINT   NOT NULL COMMENT '用户ID',
    role_id     BIGINT   NOT NULL COMMENT '角色ID',
    create_time DATETIME DEFAULT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_role (user_id, role_id),
    KEY idx_role_id (role_id)
) ENGINE = InnoDB COMMENT = '用户角色关联（纯关系表：物理删除，无逻辑删除列）';

CREATE TABLE sys_role_menu (
    id          BIGINT   NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    role_id     BIGINT   NOT NULL COMMENT '角色ID',
    menu_id     BIGINT   NOT NULL COMMENT '菜单ID',
    create_time DATETIME DEFAULT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_role_menu (role_id, menu_id),
    KEY idx_menu_id (menu_id)
) ENGINE = InnoDB COMMENT = '角色菜单关联（纯关系表：物理删除，无逻辑删除列）';

-- MQ 事务消息本地事务流水（MQ 化改造，契约 2026-10-09-rocketmq-tx-approval-api / 设计 D8；
-- 与增量脚本 2026-10-09-rocketmq-tx-approval.sql 语义等价。索引取舍：uk_tx_no 命中回查点查、
-- idx_business 命中运维排查；无按时间查询路径不建 create_time 索引——清理低峰全表扫可接受）
CREATE TABLE mq_tx_log (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    tx_no         VARCHAR(64)  NOT NULL COMMENT '事务消息流水号（发送前预生成 UUID，userProperty TX_NO 回传；回查唯一依据：行存在=COMMIT 行缺失=ROLLBACK）',
    topic         VARCHAR(64)  NOT NULL COMMENT '目标 topic（TX_APPROVAL_CREATE / APPROVAL_EVENT_NOTIFY）',
    channel       VARCHAR(64)  NOT NULL COMMENT '业务通道标识（starter TxLocalExecutor.channel，如 leave-create/terminal-complete/terminal-cancel）',
    business_type VARCHAR(50)  NOT NULL COMMENT '业务类型（消息业务维度，如 leave）',
    business_key  VARCHAR(64)  NOT NULL COMMENT '业务键（流1=leaveId 流2=approvalId）',
    result_digest VARCHAR(500) NULL     COMMENT '本地事务结果摘要（executor 返回值 JSON 截断，仅运维观测）',
    create_time   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间（=本地事务提交时间）',
    update_time   DATETIME     NULL     COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tx_no (tx_no),
    KEY idx_business (business_type, business_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
  COMMENT='MQ 事务消息本地事务流水（starter 回查依据；审计保留 N 天后定时清理）';

-- MQ 消费通用去重表（先插后消费/失败删行放行重试；仅事件消费方 cloud_system 库。
-- 索引取舍：uk_group_key 即约束即索引；idx_create_time 命中清理范围删除）
CREATE TABLE mq_consume_dedup (
    id             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    consumer_group VARCHAR(64)  NOT NULL COMMENT '消费组（g_<svc>_<purpose>，如 g_system_approval_event）',
    msg_key        VARCHAR(190) NOT NULL COMMENT '消息幂等键（优先消息 KEYS 业务键，缺省 msgId）',
    create_time    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间（=消费开始时间，清理锚点）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_group_key (consumer_group, msg_key),
    KEY idx_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
  COMMENT='MQ 消费通用去重表（先插后消费/失败删行放行重试；N 天定时清理）';

-- 审批状态本地投影（2026-10-09 投影改造，契约 2026-10-09-approval-projection-api §1 / 设计 D2；
-- 与增量脚本 2026-10-09-approval-projection.sql 段① 语义等价）：bpmn_approval 只读副本（read model），
-- 真相源不变；cloud-bpmn-api 框架组件写入（事件消费 upsert + 定时对账），业务表 JOIN 读，业务侧禁止直写。
-- 索引取舍：uk_business 一索三用——业务 JOIN 探针 / 消费 upsert 依据 / 对账按键回写；
--   idx_approval_status 命中对账范围扫描（低基数量小取舍记档，语义显式）；无按 approval_id 反查路径不建；
--   无逻辑删除列：行永不删（审批留档语义同 bpmn_approval），无 deleted 过滤负担。
CREATE TABLE approval_projection (
    id                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    business_type       VARCHAR(50)  NOT NULL COMMENT '业务类型编码（同 bpmn_approval.business_type，如 leave）',
    business_key        VARCHAR(64)  NOT NULL COMMENT '业务单据键（业务方主键字符串化，如请假单id）',
    approval_id         BIGINT       NULL     COMMENT '审批单id（bpmn_approval.id；CREATE_RESULT/SUCCESS 事件或对账回填；发起失败为 NULL）',
    process_instance_id VARCHAR(64)  NULL     COMMENT '流程实例ID（引擎实例标识；CREATE_RESULT/SUCCESS 事件或对账回填——Round E Q4 新增）',
    create_result       TINYINT      NOT NULL DEFAULT 0 COMMENT '发起结果：0未知(结果事件未达) 1成功 2失败（CREATE_RESULT 事件回填；与 approval_status 独立收敛，互不覆盖）',
    approval_status     TINYINT      NOT NULL DEFAULT 0 COMMENT '审批状态：0审批中 1已通过 2已拒绝 3已撤销（忠实投影 bpmn_approval.status，永不落4；对外 status=4 发起失败由读侧 CASE 从 create_result=2 派生）',
    create_by           VARCHAR(30)  NULL     COMMENT '创建人（写入方标识：bpmn-event=事件消费 / approval-reconcile=对账回写）',
    create_time         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by           VARCHAR(30)  NULL     COMMENT '更新人（同 create_by 语义）',
    update_time         DATETIME     NULL     COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_business (business_type, business_key),
    KEY idx_approval_status (approval_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
  COMMENT='审批状态本地投影（bpmn_approval 只读副本，真相源不变；cloud-bpmn-api 框架组件写入：事件消费 upsert + 定时对账；业务表 JOIN 读，业务侧禁止直写）';

-- MQ 死信治理台账（2026-10-11 死信治理轮，契约 2026-10-11-mq-dlq-governance-api / 设计 §4；
-- 与增量脚本 2026-10-11-mq-dlq-governance.sql 段① 语义等价）
-- 索引取舍：uk_msg_id 命中 watch 落库幂等（uk 即约束即索引）；idx_status_dlq_time 命中列表主路径
--   WHERE status=? ORDER BY dlq_time DESC 与清理 DELETE WHERE status IN (1,2,3) AND dlq_time<?
--   （复合索引首列 IN 列表多 range 扫描）；born_group/msg_key 过滤走回表（人工级行数不单建）；
--   无按 create_time 查询路径不建（沿 mq_tx_log 先例）。无 deleted 列——沿 mq_tx_log/mq_consume_dedup
--   先例（MQ 审计表物理清理，无 @TableLogic 语义）。
CREATE TABLE mq_dlq_log (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    msg_id           VARCHAR(64)  NOT NULL COMMENT '死信原消息 msgId（broker 全局唯一；uk 防 watch 重复投递双行；重投产生的新消息为新 msgId 落新行=重投代际链）',
    tx_no            VARCHAR(64)  NULL     COMMENT '事务消息流水号（原消息 userProperty TX_NO，可空；重投时恢复该属性；溯源 mq_tx_log 半消息审计）',
    born_topic       VARCHAR(64)  NOT NULL COMMENT '原 topic（重投目标，TX_APPROVAL_CREATE/APPROVAL_EVENT_NOTIFY）',
    born_group       VARCHAR(64)  NOT NULL COMMENT '死信来源消费组（DLQ topic 名 %DLQ% 前缀 strip 派生；重投前清 mq_consume_dedup 残留行的分组键）',
    watch_group      VARCHAR(64)  NOT NULL COMMENT 'watch 消费组（g_system_dlq_watch_*，落库行来源定位）',
    tag              VARCHAR(64)  NULL     COMMENT '消息 tag（可空；重投时拼 destination=topic:tag）',
    msg_key          VARCHAR(190) NOT NULL COMMENT '消息幂等键（与 DedupRocketMQListener.resolveMsgKey 同口径：KEYS 优先、缺省退化 msgId；重投清 dedup 行与恢复 KEYS header 的判定依据：msg_key≠msg_id 即原始 KEYS）',
    body             TEXT         NULL     COMMENT '消息体原文（UTF-8 解码；超 60000 字节截断——契约消息均为小 JSON，防御上限）',
    reconsume_times  INT          NOT NULL DEFAULT 0 COMMENT '死信时已重试次数（maxReconsumeTimes=3，实测 4：1 次首发+3 次重试，B7 实证）',
    born_time        DATETIME     NOT NULL COMMENT '消息产生时间（bornTimestamp，业务发生时间）',
    dlq_time         DATETIME     NOT NULL COMMENT '进死信时间（storeTimestamp，DLQ 落 broker 时间，列表主排序与清理锚点）',
    status           TINYINT      NOT NULL DEFAULT 0 COMMENT '处置状态（0待处理 1已重投 2已忽略 3已放弃——resend_count 达上限自动置 3；实体 StatusEnum）',
    resend_count     INT          NOT NULL DEFAULT 0 COMMENT '重投次数（上限 resend-max=5）',
    last_resend_time DATETIME     NULL     COMMENT '最近重投时间',
    operate_account  VARCHAR(64)  NULL     COMMENT '处置操作人（重投/忽略/重置操作账号；watch 落库不填——非处置动作）',
    operate_time     DATETIME     NULL     COMMENT '最近处置时间',
    create_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间（watch 落库时间）',
    update_time      DATETIME     NULL     COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_msg_id (msg_id),
    KEY idx_status_dlq_time (status, dlq_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
  COMMENT='MQ 死信治理台账（watch 监听 %DLQ% 落库；人工重投/忽略/重置留痕；终态行 N 天后定时清理，待处理行永不清）';

-- 数据权限行级规则（数据权限轮 2026-10-10 设计 §3.2，与增量脚本同步落同一份定义；物理删除——D9）：
-- 索引取舍：uk_resource_subject 兼查重与求值查询（求值器 resource 等值 + subject 过滤最左前缀命中）；
--   无 deleted 列（规则删除=物理 DELETE，墓碑占 uk 会废掉 upsert「删了再配」语义，配置历史观察归留痕表）。
CREATE TABLE sys_data_perm_rule (
    id              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '规则ID',
    resource        VARCHAR(50)   NOT NULL COMMENT '资源标识（DataPermResources 注册表管辖，如 leave）',
    subject_type    TINYINT       NOT NULL COMMENT '主体类型：0=角色 1=用户',
    subject_id      BIGINT        NOT NULL COMMENT '主体ID（subject_type=0 时 sys_role.id，=1 时 sys_user.id）',
    row_scope       TINYINT       NOT NULL COMMENT '行范围档位：0仅自己 1本部门 2本部门及以下 3自定义集合 4全部',
    custom_accounts VARCHAR(1000) NULL     COMMENT '自定义账号集合（row_scope=3 时生效，JSON 数组字符串如 ["zhang3","lisi4"]；其余档位 NULL）',
    predicates      VARCHAR(2000) NULL     COMMENT '行级条件组(JSON数组串,如 [{"field":"leaveType","operator":"EQ","values":["1"]}];NULL/空=无条件,档位即全量语义;组内多条件AND,跨规则并集;条件数≤5,IN值≤30)',
    create_by       VARCHAR(30)   DEFAULT NULL COMMENT '创建人',
    create_time     DATETIME      DEFAULT NULL COMMENT '创建时间',
    update_by       VARCHAR(30)   DEFAULT NULL COMMENT '更新人',
    update_time     DATETIME      DEFAULT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_resource_subject (resource, subject_type, subject_id)
) ENGINE = InnoDB COMMENT = '数据权限行级规则（配置态数据物理删除无 deleted 列；同主体同资源至多一条，upsert 依据即 uk）';

-- 数据权限列级规则（设计 §3.3，物理删除同 D9）：
-- 索引取舍：uk_subject_column 兼查重与求值/回显查询（最左前缀 resource+subject 覆盖按主体取列规则）；
--   列规则按 save 全删全插维护，无独立 update 路径。
CREATE TABLE sys_data_perm_column (
    id           BIGINT      NOT NULL AUTO_INCREMENT COMMENT '列规则ID',
    resource     VARCHAR(50) NOT NULL COMMENT '资源标识（同 sys_data_perm_rule.resource）',
    subject_type TINYINT     NOT NULL COMMENT '主体类型：0=角色 1=用户',
    subject_id   BIGINT      NOT NULL COMMENT '主体ID',
    column_key   VARCHAR(50) NOT NULL COMMENT '列标识（资源注册表 VO 字段名，如 reason；配置经 3034 校验）',
    action       TINYINT     NOT NULL COMMENT '列动作：0隐藏 1脱敏',
    create_by    VARCHAR(30) DEFAULT NULL COMMENT '创建人',
    create_time  DATETIME    DEFAULT NULL COMMENT '创建时间',
    update_by    VARCHAR(30) DEFAULT NULL COMMENT '更新人',
    update_time  DATETIME    DEFAULT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_subject_column (resource, subject_type, subject_id, column_key)
) ENGINE = InnoDB COMMENT = '数据权限列级规则（同 D9 物理删除；一主体一资源一列至多一条）';

-- 数据权限决策留痕（设计 §3.4，只插不删的流水表——沿 mq_tx_log 先例）：
-- 索引取舍：idx_account_time 命中排查页「按用户查决策史」（等值+时间倒序范围）；
--   idx_resource_time 命中「按资源查」；无 update 路径；清理任务（保留窗口）移交。
CREATE TABLE sys_data_perm_log (
    id             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '留痕ID',
    account        VARCHAR(30)  NOT NULL COMMENT '决策对象账号（求值时的登录人）',
    resource       VARCHAR(50)  NOT NULL COMMENT '资源标识',
    operation      VARCHAR(20)  NOT NULL COMMENT '操作：list 分页查询 / detail 详情查询 / deny 详情被拒（安全审计事件）',
    rule_ids       VARCHAR(500) NULL     COMMENT '命中行规则ID集合（逗号分隔；NULL=无规则命中走默认档）',
    rule_digest    VARCHAR(500) NULL     COMMENT '决策摘要（命中规则与档位可读描述，如 role:主管(id=2)本部门及以下|user:zhang3自定义集合2人）',
    scope_summary  VARCHAR(200) NOT NULL COMMENT '行范围结论：all=过滤豁免 / accounts=N（展开账号数）/ empty=空集',
    column_summary VARCHAR(200) NULL     COMMENT '列决策结论（如 reason:脱敏;title:隐藏；NULL=无列动作）',
    business_key   VARCHAR(64)  NULL     COMMENT '业务键（detail/deny 时为目标单据 id；list 为 NULL）',
    create_time    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '决策时间',
    PRIMARY KEY (id),
    KEY idx_account_time (account, create_time),
    KEY idx_resource_time (resource, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
  COMMENT='数据权限决策留痕（每次真实查询决策一条 + 详情拒绝补记 deny；排查页按账号/资源检索；只插不删，清理策略移交）';

-- 用户表格列配置（表格配置轮 2026-10-23 设计 §3.1，与增量脚本 2026-10-23-table-config.sql 同步落同一份定义）：
-- 每用户每表格一行，config VARCHAR(4000) JSON 串整存整取；物理删除同配置态先例（无 deleted 列）；
-- 无 create_by/update_by——本人自治数据操作人恒为 user_id 本人。索引取舍：uk_user_table 兼查重与
--   三端点唯一查询路径（user_id+table_key 等值定位）；零二级索引（无跨用户/按时间/管理面查询路径）。
CREATE TABLE sys_table_config (
    id          BIGINT        NOT NULL AUTO_INCREMENT COMMENT '配置ID',
    user_id     BIGINT        NOT NULL COMMENT '用户ID（sys_user.id；服务端从登录态取，不收前端传参——端点只能读写本人配置）',
    table_key   VARCHAR(64)   NOT NULL COMMENT '表格标识（页面级唯一，命名 <模块>:<页面> 如 system:user / system:dict；字符集限字母/数字/冒号/连字符）',
    config      VARCHAR(4000) NOT NULL COMMENT '列配置 JSON 串（{"columns":[{"key":"account","visible":true,"width":160}]}；数组顺序即列序，width 可选；服务端盲存——只校验格式与上限，不校验列含义）',
    create_time DATETIME      DEFAULT NULL COMMENT '创建时间',
    update_time DATETIME      DEFAULT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_table (user_id, table_key)
) ENGINE = InnoDB COMMENT = '用户表格列配置（个人视图偏好：列顺序/显隐/列宽；权限是硬边界，隐藏列由列级数据权限在前端合并时另行过滤，本表只存偏好；GET 无行=页面默认列序；PUT 整体覆盖 upsert；DELETE 物理删行=恢复默认——沿 sys_data_perm_rule 配置态物理删先例无 deleted 列；无 create_by/update_by 冗余——操作人恒为 user_id 本人）';

-- ---------- 站内信通知中心四表（2026-11-08 通知中心轮 + 同日未读统计表轮，前三表与增量脚本
--   2026-11-08-notify-center.sql、统计表与 2026-11-08-notify-unread-stat.sql 同步落同一份定义） ----------
-- 模型：模板(软删) + 消息主表(发送流水,无 deleted) + 用户收件表(写扩散,无 deleted) + 未读统计表(派生计数)——设计 §2.3 取舍：
--   配置域软删可追溯，流水域物理删保持表薄（沿 mq_tx_log/mq_consume_dedup 先例）；
--   消息内容为解析后快照，与模板此后变更解耦；收件行不冗余文案（列表 JOIN 主表）；
--   统计表取代 summary 的收件表 COUNT/MAX（30s 轮询最热路径），每日对账重建兜底。
-- 索引取舍（设计 §2.2）：模板表 uk_code 兼查重（小表不建 idx_type）；消息主表本轮仅 insert 走 PK；
--   收件表 uk_message_user=批量插入幂等防御+清理孤儿判断最左前缀 / idx_user_read=未读计数+用户分页+全部已读三查询共享 /
--   idx_read_time=清理任务范围删。
CREATE TABLE sys_notify_template (
    id               BIGINT        NOT NULL AUTO_INCREMENT COMMENT '模板ID',
    code             VARCHAR(50)   NOT NULL COMMENT '模板编码（业务引用键，如 welcome_notice；内置模板供未来 inner 接口按 code 引用）',
    name             VARCHAR(50)   NOT NULL COMMENT '模板名称（管理列表展示）',
    title_template   VARCHAR(100)  NOT NULL COMMENT '标题模板（支持 ${var} 占位符）',
    content_template VARCHAR(1000) NOT NULL COMMENT '内容模板（支持 ${var} 占位符）',
    type             TINYINT       NOT NULL DEFAULT 1 COMMENT '消息类型：1公告 2提醒（发送时快照到消息表）',
    level            TINYINT       NOT NULL DEFAULT 0 COMMENT '消息级别：0普通 1重要 2紧急（发送时快照；映射前端弹框样式与停留时长）',
    variables_desc   VARCHAR(500)  NOT NULL DEFAULT '' COMMENT '变量说明（人工维护的变量名与含义文本，仅文档用途；变量集合以模板内容正则解析为准，不重复存储）',
    is_builtin       TINYINT       NOT NULL DEFAULT 0 COMMENT '内置标记：1=内置模板（禁删，内容可改）0=用户创建',
    create_by        VARCHAR(30)   DEFAULT NULL COMMENT '创建人（登录账号）',
    create_time      DATETIME      DEFAULT NULL COMMENT '创建时间',
    update_by        VARCHAR(30)   DEFAULT NULL COMMENT '更新人（登录账号）',
    update_time      DATETIME      DEFAULT NULL COMMENT '更新时间',
    deleted          TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0未删除 1已删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_code (code)
) ENGINE = InnoDB COMMENT = '站内信模板表（管理域：逻辑删除）';

CREATE TABLE sys_notify_message (
    id             BIGINT        NOT NULL AUTO_INCREMENT COMMENT '消息ID',
    template_id    BIGINT        NOT NULL COMMENT '来源模板ID（sys_notify_template.id，发送时快照）',
    title          VARCHAR(100)  NOT NULL COMMENT '消息标题（模板解析后最终文本，快照）',
    content        VARCHAR(1000) NOT NULL COMMENT '消息内容（模板解析后最终文本，快照）',
    type           TINYINT       NOT NULL COMMENT '消息类型：1公告 2提醒（模板快照）',
    level          TINYINT       NOT NULL COMMENT '消息级别：0普通 1重要 2紧急（模板快照）',
    link_url       VARCHAR(200)  DEFAULT NULL COMMENT '前端跳转路由（相对 path 如 /bpmn/task；NULL=纯展示无跳转）',
    receiver_type   TINYINT      NOT NULL COMMENT '接收人维度：1按用户 2按角色 3全员（发送时快照，审计用）',
    receiver_count INT           NOT NULL COMMENT '实际展开收件人数（发送时快照，审计用）',
    create_by      VARCHAR(30)   DEFAULT NULL COMMENT '发送人（登录账号）',
    create_time    DATETIME      DEFAULT NULL COMMENT '发送时间',
    update_by      VARCHAR(30)   DEFAULT NULL COMMENT '更新人（本表不可编辑，恒 NULL，列保留对齐审计基线）',
    update_time    DATETIME      DEFAULT NULL COMMENT '更新时间（本表不可编辑，恒 NULL）',
    PRIMARY KEY (id)
) ENGINE = InnoDB COMMENT = '站内信消息表（发送流水：不可编辑、无业务删除入口；过期由清理任务物理删，沿 mq_tx_log 流水表先例）';

CREATE TABLE sys_notify_user_message (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '收件记录ID（用户侧列表行与已读操作的目标标识）',
    message_id  BIGINT      NOT NULL COMMENT '消息ID（sys_notify_message.id）',
    user_id     BIGINT      NOT NULL COMMENT '收件用户ID（sys_user.id）',
    read_flag   TINYINT     NOT NULL DEFAULT 0 COMMENT '已读标记：0未读 1已读（未读=未处理，单状态口径）',
    read_time   DATETIME    DEFAULT NULL COMMENT '已读时间（未读为 NULL）',
    create_by   VARCHAR(30) DEFAULT NULL COMMENT '创建人（=发送人账号，批量展开时统一填写）',
    create_time DATETIME    DEFAULT NULL COMMENT '投递时间（=发送时间）',
    update_by   VARCHAR(30) DEFAULT NULL COMMENT '更新人（已读操作时=操作用户账号）',
    update_time DATETIME    DEFAULT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_message_user (message_id, user_id),
    KEY idx_user_read (user_id, read_flag),
    KEY idx_read_time (read_time)
) ENGINE = InnoDB COMMENT = '站内信用户收件表（写扩散：一条消息 N 行；无业务删除入口，过期由清理任务物理删，沿 mq_consume_dedup 先例）';

-- 未读统计表：收件表派生计数（真相源不变），发送/已读写路径同事务维护 + 清理任务第三步每日对账全量重建兜底；
-- 仅主键（user_id 每用户一行）——summary 30s 轮询单行 PK 查询取代收件表 COUNT/MAX
CREATE TABLE sys_notify_user_stat (
    user_id         BIGINT      NOT NULL COMMENT '用户ID（sys_user.id，主键=每用户一行）',
    unread_count    INT         NOT NULL DEFAULT 0 COMMENT '未读数（发送+1、已读按影响行数递减；每日对账重建兜底）',
    last_receipt_id BIGINT      NOT NULL DEFAULT 0 COMMENT '该用户最新收件行 id（summary 轮询水位；0=无任何收件）',
    update_time     DATETIME    DEFAULT NULL COMMENT '最近维护时间',
    PRIMARY KEY (user_id)
) ENGINE = InnoDB COMMENT = '站内信未读统计表（收件表派生计数：真相源 sys_notify_user_message，写路径同事务维护+每日对账）';

-- 共享密钥生命周期表（2026-11-09 inner 密钥轮换轮，设计 §7；与增量脚本 2026-11-09-inner-secret-rotation.sql 段① 等价）：
-- 追加式流水（不可编辑/不可物理删/状态单调推进/无 deleted 列，沿 mq_tx_log 先例）；
-- uk_scene_seq=MAX(seq)+1 取值与并发幂等兜底 + 最新生效行最左前缀；idx_scene_status=分页过滤+任务清扫扫描
CREATE TABLE sys_shared_secret (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '密钥ID',
    scene         VARCHAR(30)  NOT NULL DEFAULT 'inner' COMMENT '密钥场景：inner=服务间inner面共享密钥（预留未来其他场景如MCP client-secret 复用本表）',
    seq           INT          NOT NULL COMMENT '轮换代数（场景内单调递增，活跃集 version 由此取 MAX）',
    secret_value  VARCHAR(128) NOT NULL COMMENT '密钥真值（32字节随机base64约44字符；仅运行时分发，任何接口永不返回）',
    status        TINYINT      NOT NULL DEFAULT 1 COMMENT '状态：1生效中 2重叠期（已有继任者） 3已过期 4已作废',
    source        TINYINT      NOT NULL DEFAULT 1 COMMENT '来源：1定时任务 2手动操作',
    activate_time DATETIME     NOT NULL COMMENT '生效时间（创建即生效）',
    expire_time   DATETIME     NOT NULL COMMENT '过期时间（=生效时间+有效期，创建时快照）',
    retire_time   DATETIME     DEFAULT NULL COMMENT '退场时间（被继任者顶替时=轮换时刻+重叠窗；NULL=未被顶替；与expire_time取小者为实际退场时刻）',
    create_by     VARCHAR(30)  NOT NULL DEFAULT '' COMMENT '创建人（定时任务=handler名，手动=操作账号）',
    create_time   DATETIME     DEFAULT NULL COMMENT '创建时间（SQL NOW()）',
    update_by     VARCHAR(30)  DEFAULT NULL COMMENT '更新人（状态推进时=handler名或账号）',
    update_time   DATETIME     DEFAULT NULL COMMENT '更新时间（SQL NOW()）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_scene_seq (scene, seq),
    KEY idx_scene_status (scene, status)
) ENGINE = InnoDB COMMENT = '共享密钥生命周期表（追加式流水：不可编辑不可物理删，状态单调推进）';

-- 异步任务流水表（2026-12-03 异步任务组件化轮，与增量脚本 2026-12-03-async-task-component.sql 等价）：
-- 由通用组件 cloud-common-async-task-starter 读写，表落宿主库（本库为 cloud-system 接入实例）；
-- 流水式表：任务行无软删语义，终态行到期物理清理（沿 mq_tx_log / sys_shared_secret 先例）——无 deleted 列；
-- uk_type_biz=提交幂等查重 + 并发 TOCTOU 兜底（biz_key 可 NULL：多 NULL 共存=不传键不查重）；
-- idx_status_create=认领扫描（status=0 等值 + create_time 升序）+ 状态筛选分页 + 看门狗/僵尸扫描 + 摘要分组计数；
-- idx_create_time=无筛选时默认时间倒序分页
CREATE TABLE async_task (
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

-- ---------- 初始数据 ----------
-- 内置种子一律显式 is_builtin=1（内置保护契约 §1：后续新增内置种子 SQL 须带 is_builtin=1）
INSERT INTO sys_role (id, name, role_key, is_builtin, create_time) VALUES (1, '管理员', 'admin', 1, NOW());

-- path/icon 初值与增量脚本 2026-10-07-menu-nav.sql 语义等价（21 在线用户 path/icon 均空串，不进导航）
INSERT INTO sys_menu (id, parent_id, name, perms, type, path, icon, sort, is_builtin, create_time) VALUES
(10, 0, '系统管理',   '',                   'M', '',             'Setting',    1, 1, NOW()),
(11, 10, '用户管理',  'system:user:list',   'C', '/system/user', 'User',       1, 1, NOW()),
(12, 10, '角色管理',  'system:role:list',   'C', '/system/role', 'UserFilled', 2, 1, NOW()),
(13, 10, '菜单管理',  'system:menu:list',   'C', '/system/menu', 'Menu',       3, 1, NOW()),
(111, 11, '用户新增', 'system:user:add',    'F', '',             '',           1, 1, NOW()),
(112, 11, '用户修改', 'system:user:edit',   'F', '',             '',           2, 1, NOW()),
(113, 11, '用户删除', 'system:user:remove', 'F', '',             '',           3, 1, NOW()),
(114, 11, '重置密码', 'system:user:resetPwd','F', '',            '',           4, 1, NOW()),
(115, 11, '分配角色', 'system:user:assignRole','F', '',          '',           5, 1, NOW()),
(121, 12, '角色新增', 'system:role:add',    'F', '',             '',           1, 1, NOW()),
(122, 12, '角色修改', 'system:role:edit',   'F', '',             '',           2, 1, NOW()),
(123, 12, '角色删除', 'system:role:remove', 'F', '',             '',           3, 1, NOW()),
(124, 12, '分配权限', 'system:role:assignMenu','F', '',          '',           4, 1, NOW()),
(131, 13, '菜单新增', 'system:menu:add',    'F', '',             '',           1, 1, NOW()),
(132, 13, '菜单修改', 'system:menu:edit',   'F', '',             '',           2, 1, NOW()),
(133, 13, '菜单删除', 'system:menu:remove', 'F', '',             '',           3, 1, NOW()),
(20, 0, '认证管理',   '',                   'M', '',             'Lock',       2, 1, NOW()),
(21, 20, '在线用户',  'sso:online:list',    'C', '',             '',           1, 1, NOW()),
(211, 21, '强制下线', 'sso:online:kick',    'F', '',             '',           1, 1, NOW()),
-- 字典管理菜单（种子分段 14x；与增量脚本 2026-10-07-dict-mgmt.sql 语义等价，
-- admin 绑定由下方 sys_role_menu 的 SELECT 全量式天然覆盖，不重复加显式绑定）
(14, 10, '字典管理',  'system:dict:list',   'C', '/system/dict', 'Files',      4, 1, NOW()),
(141, 14, '字典新增', 'system:dict:add',    'F', '',             '',           1, 1, NOW()),
(142, 14, '字典修改', 'system:dict:edit',   'F', '',             '',           2, 1, NOW()),
(143, 14, '字典删除', 'system:dict:remove', 'F', '',             '',           3, 1, NOW()),
-- 流程管理菜单（30 段 10 行；与增量脚本 2026-10-07-bpmn-menus.sql / 2026-10-08-bpmn-deploy-menu.sql /
-- 2026-10-08-approval-platform.sql 语义等价——契约 2026-10-08-approval-platform-api §8：
-- 31 段改造为 system 请假域（请假申请/system:leave:*，path /system/leave），34/341 新增平台我的审批；
-- admin 绑定由下方 sys_role_menu 的 SELECT 全量式天然覆盖，不重复加显式绑定）
(30,  0,  '流程管理', '',                    'M', '',               'Tickets',   3, 1, NOW()),
(31,  30, '请假申请', 'system:leave:list',   'C', '/system/leave',   'Document',  1, 1, NOW()),
(34,  30, '我的审批', 'bpmn:approval:list',  'C', '/bpmn/approval',  'Document',  2, 1, NOW()),
(32,  30, '待办任务', 'bpmn:task:list',      'C', '/bpmn/task',      'Bell',      3, 1, NOW()),
(33,  30, '流程定义', 'bpmn:definition:list','C', '/bpmn/definition','Files',     4, 1, NOW()),
(311, 31, '发起申请', 'system:leave:add',    'F', '', '', 1, 1, NOW()),
(312, 31, '撤销申请', 'system:leave:cancel', 'F', '', '', 2, 1, NOW()),
(321, 32, '办理任务', 'bpmn:task:complete',  'F', '', '', 1, 1, NOW()),
(331, 33, '部署流程', 'bpmn:definition:deploy', 'F', '', '', 1, 1, NOW()),
(341, 34, '撤销审批', 'bpmn:approval:cancel','F', '', '', 1, 1, NOW()),
-- 数据权限菜单（15/16 菜单级 + 151/152/153、161/162 按钮级，全 is_builtin=1；与增量脚本
-- 2026-10-10-data-permission.sql 语义等价，admin 绑定由下方 sys_role_menu 的 SELECT 全量式天然覆盖）
(15,  10, '部门管理', 'system:dept:list',     'C', '/system/dept',      'OfficeBuilding', 5, 1, NOW()),
(151, 15, '部门新增', 'system:dept:add',      'F', '', '', 1, 1, NOW()),
(152, 15, '部门修改', 'system:dept:edit',     'F', '', '', 2, 1, NOW()),
(153, 15, '部门删除', 'system:dept:remove',   'F', '', '', 3, 1, NOW()),
(16,  10, '数据权限', 'system:dataPerm:list', 'C', '/system/data-perm', 'Key',            6, 1, NOW()),
(161, 16, '保存规则', 'system:dataPerm:save',   'F', '', '', 1, 1, NOW()),
(162, 16, '删除规则', 'system:dataPerm:remove', 'F', '', '', 2, 1, NOW());

-- 死信治理菜单（17 段 4 行；与增量脚本 2026-10-11-mq-dlq-governance.sql 段③ 语义等价，
-- admin 绑定由下方 sys_role_menu 的 SELECT 全量式天然覆盖，不重复加显式绑定）
INSERT INTO sys_menu (id, parent_id, name, perms, type, path, icon, sort, is_builtin, create_time) VALUES
(17,  10, '死信治理', 'system:mqDlq:list',   'C', '/system/mq-dlq', 'Message', 7, 1, NOW()),
(171, 17, '重投',     'system:mqDlq:resend', 'F', '', '', 1, 1, NOW()),
(172, 17, '忽略',     'system:mqDlq:ignore', 'F', '', '', 2, 1, NOW()),
(173, 17, '重置',     'system:mqDlq:reset',  'F', '', '', 3, 1, NOW());

-- AI 菜单（18 段 16 行；与增量脚本 2026-10-13-ai-rag-chat.sql、2026-10-14-ai-kb-create.sql、
-- 2026-10-15-ai-kb-perms.sql、2026-10-29-agent-platform.sql、2026-10-30-mcp-server-mgmt.sql
-- 语义等价，admin 绑定由下方 sys_role_menu 的 SELECT 全量式天然覆盖，不重复加显式绑定；
-- 2026-10-15 修订：182 perms 改 ai:kb:list（查询与菜单），按钮权限拆到 183 F「新增」ai:kb:add；
-- 2026-10-15 列表管理轮补 184 F「编辑」ai:kb:update / 185 F「删除」ai:kb:delete；
-- 2026-10-29 agent 平台轮补 186 段「智能体管理」C+187/188/189 F 按钮、190「智能体对话」C 挂 18 下；
-- 2026-10-30 MCP server 管理轮补 191「MCP服务管理」C+192/193/194/195 F 按钮挂 18 下）
INSERT INTO sys_menu (id, parent_id, name, perms, type, path, icon, sort, is_builtin, create_time) VALUES
(18,  0,   'AI 助手', '',             'M', '',          'ChatDotRound', 4, 1, NOW()),
(181, 18,   '对话',   'ai:chat:list', 'C', '/rag/chat', 'ChatLineRound', 1, 1, NOW()),
(182, 18,   '知识库', 'ai:kb:list',   'C', '/rag/kb',   'Collection',    2, 1, NOW()),
(183, 182,  '新增',   'ai:kb:add',    'F', '',          '',             1, 1, NOW()),
(184, 182,  '编辑',   'ai:kb:update', 'F', '',          '',             2, 1, NOW()),
(185, 182,  '删除',   'ai:kb:delete', 'F', '',          '',             3, 1, NOW()),
(186, 18,  '智能体管理', 'ai:agent:list',   'C', '/agent/manage', 'Monitor',       3, 1, NOW()),
(187, 186, '新增',       'ai:agent:add',    'F', '',              '',              1, 1, NOW()),
(188, 186, '编辑',       'ai:agent:update', 'F', '',              '',              2, 1, NOW()),
(189, 186, '删除',       'ai:agent:delete', 'F', '',              '',              3, 1, NOW()),
(190, 18,  '智能体对话', 'ai:agent:run',    'C', '/agent/chat',   'ChatLineSquare', 4, 1, NOW()),
(191, 18,  'MCP服务管理', 'ai:mcp:list',   'C', '/mcp/manage', 'Connection',      5, 1, NOW()),
(192, 191, '新增',        'ai:mcp:add',    'F', '',            '',               1, 1, NOW()),
(193, 191, '编辑',        'ai:mcp:update', 'F', '',            '',               2, 1, NOW()),
(194, 191, '删除',        'ai:mcp:delete', 'F', '',            '',               3, 1, NOW()),
(195, 191, '测试与同步',  'ai:mcp:sync',   'F', '',            '',               4, 1, NOW());

-- 通知中心菜单（19 段 5 行，2026-11-08 通知中心轮；与增量脚本 2026-11-08-notify-center.sql 段③ 语义等价，
-- admin 绑定由下方 sys_role_menu 的 SELECT 全量式天然覆盖，不重复加显式绑定；
-- 用户侧消息中心页 /notify/center 不挂 sys_menu——全员功能走前端静态路由，契约 2026-11-08-notify-api §5）
INSERT INTO sys_menu (id, parent_id, name, perms, type, path, icon, sort, is_builtin, create_time) VALUES
(19,  10, '通知管理', 'system:notify:list',   'C', '/system/notify', 'Bell', 8, 1, NOW()),
(196, 19, '新增模板', 'system:notify:add',    'F', '', '', 1, 1, NOW()),
(197, 19, '修改模板', 'system:notify:edit',   'F', '', '', 2, 1, NOW()),
(198, 19, '删除模板', 'system:notify:remove', 'F', '', '', 3, 1, NOW()),
(199, 19, '发送通知', 'system:notify:send',   'F', '', '', 4, 1, NOW());

-- 密钥管理菜单（22 段 3 行，2026-11-09 inner 密钥轮换轮；与增量脚本 2026-11-09-inner-secret-rotation.sql 段③ 语义等价，
-- admin 绑定由下方 sys_role_menu 的 SELECT 全量式天然覆盖，不重复加显式绑定；
-- 密钥不可新增/编辑/物理删——无对应按钮）
INSERT INTO sys_menu (id, parent_id, name, perms, type, path, icon, sort, is_builtin, create_time) VALUES
(22,  10, '密钥管理', 'system:innerSecret:list',   'C', '/system/inner-secret', 'Key', 9, 1, NOW()),
(200, 22, '立即轮换', 'system:innerSecret:rotate', 'F', '', '', 1, 1, NOW()),
(201, 22, '作废',     'system:innerSecret:revoke', 'F', '', '', 2, 1, NOW());

-- 任务中心菜单（40 段 5 行，2026-11-10 任务中心轮；与增量脚本 2026-11-10-task-center.sql 段③ 语义等价，
-- admin 绑定由下方 sys_role_menu 的 SELECT 全量式天然覆盖，不重复加显式绑定；
-- 顶级 M 40 与 bpmn 流程待办（32 段）不同域不同词——本域=异步任务）
INSERT INTO sys_menu (id, parent_id, name, perms, type, path, icon, sort, is_builtin, create_time) VALUES
(40,  0,   '任务中心',   '',                      'M', '',          'Timer', 5, 1, NOW()),
(401, 40,  '异步任务',   'task:asyncTask:list',   'C', '/task/async', 'List', 1, 1, NOW()),
(402, 401, '取消任务',   'task:asyncTask:cancel', 'F', '', '', 1, 1, NOW()),
(403, 401, '重试任务',   'task:asyncTask:retry',  'F', '', '', 2, 1, NOW()),
(404, 401, '提交演示任务', 'task:demo:submit',    'F', '', '', 3, 1, NOW());

-- 内置模板种子（欢迎公告无变量；审批提醒/审批结果与增量脚本 2026-11-08-approval-notify-integration.sql 同值，
-- 变量集以契约 2026-11-08-approval-notify-mq-api §2 为准；is_builtin=1 禁删可改）
INSERT INTO sys_notify_template (id, code, name, title_template, content_template, type, level,
                                 variables_desc, is_builtin, create_by, create_time, update_by, update_time)
VALUES (1, 'welcome_notice', '欢迎公告', '欢迎加入',
        '欢迎使用本平台，祝你工作顺利！', 1, 0, '', 1, 'admin', NOW(), 'admin', NOW()),
       (2, 'approval_remind', '审批提醒', '审批待办提醒',
        '您好 ${nickname}，${applyUserName} 提交的「${title}」（${businessTypeName}）有待办任务待您审批（节点：${taskName}），请及时处理。',
        2, 1, 'nickname=收件人昵称；applyUserName=申请人昵称（账号已删回退账号）；title=单据标题；businessTypeName=业务类型名；taskName=待办节点名',
        1, 'admin', NOW(), 'admin', NOW()),
       (3, 'approval_result', '审批结果通知', '审批结果通知',
        '您好 ${nickname}，您提交的「${title}」（${businessTypeName}）已${resultText}。',
        2, 0, 'nickname=收件人昵称；title=单据标题；businessTypeName=业务类型名；resultText=审批结果（已通过/已拒绝/已撤销）',
        1, 'admin', NOW(), 'admin', NOW());

-- inner 密钥轮换告警模板（2026-11-09 inner 密钥轮换轮；与增量脚本 2026-11-09-inner-secret-rotation.sql 段② 等价；
-- 轮换任务失败/活跃集为空时按 code 取用发 admin 角色）
INSERT INTO sys_notify_template (id, code, name, title_template, content_template, type, level,
                                 variables_desc, is_builtin, create_by, create_time, update_by, update_time)
VALUES (4, 'inner_secret_alert', 'inner 密钥轮换告警', 'inner 密钥轮换告警',
        '密钥轮换异常：${content}，请及时处理', 2, 1, 'content=告警内容摘要（不含密钥真值）',
        1, 'admin', NOW(), 'admin', NOW());

-- 异步任务失败告警模板（2026-11-10 任务中心轮；与增量脚本 2026-11-10-task-center.sql 段② 等价；
-- 任务首次终态失败时由宿主内的任务组件告警回调按 code 取用发 admin 角色——组件化后进程内直调通知发送门面）
INSERT INTO sys_notify_template (id, code, name, title_template, content_template, type, level,
                                 variables_desc, is_builtin, create_by, create_time, update_by, update_time)
VALUES (5, 'task_fail_alert', '异步任务失败提醒', '异步任务失败提醒',
        '异步任务 ${taskType}（ID: ${taskId}）执行失败：${reason}，请前往任务中心处理。',
        2, 1, 'taskType=任务类型码；taskId=任务ID；reason=失败原因摘要', 1, 'admin', NOW(), 'admin', NOW());

-- admin 账号（密码 admin123；数据权限轮起挂根部门 dept_id=1——与增量脚本 UPDATE 语义等价；
-- mobile/email 示例值与增量脚本 2026-10-22-dataperm-user-columns.sql 语义等价）
INSERT INTO sys_user (id, account, nickname, mobile, email, dept_id, password, is_builtin, create_time) VALUES
(1, 'admin', '管理员', '13800000001', 'admin@example.com', 1, '$2a$10$.8cM9ZR8tr7HxklhRPzmwORoIi.z8urt0wZ4a3QaGwgFyyGMle4sG', 1, NOW());

INSERT INTO sys_user_role (user_id, role_id, create_time) VALUES (1, 1, NOW());
INSERT INTO sys_role_menu (role_id, menu_id, create_time)
SELECT 1, id, NOW() FROM sys_menu;

-- 数据权限种子（设计 §3.6，与增量脚本 2026-10-10-data-permission.sql 语义等价）：
-- 根部门 is_builtin=1 内置保护禁删；admin 行规则=leave 全部档（无规则默认 SELF 会使 admin 看不到全量，
-- 违背管理员预期——代码无 admin 特例，规则面前人人平等，设计 D3）
INSERT INTO sys_dept (id, parent_id, name, sort, status, is_builtin, create_by, create_time, update_by, update_time)
VALUES (1, 0, '总公司', 0, 0, 1, 'admin', NOW(), 'admin', NOW());

INSERT INTO sys_data_perm_rule (resource, subject_type, subject_id, row_scope, custom_accounts,
                                create_by, create_time, update_by, update_time)
VALUES ('leave', 0, 1, 4, NULL, 'admin', NOW(), 'admin', NOW());

-- 数据权限组件化种子（设计 D27，与增量脚本 2026-10-10-dataperm-component.sql 语义等价）：
-- admin 角色首个跨服务资源 bpmn_approval 全部档（审批列表「仅自己」→「全部」，与 leave 轮同款语义变更；
-- 复用 bpmn:approval:list 既有权限无菜单种子；resource 已由 DataPermResources.registerRemote 注册）
INSERT INTO sys_data_perm_rule (resource, subject_type, subject_id, row_scope, custom_accounts,
                                create_by, create_time, update_by, update_time)
VALUES ('bpmn_approval', 0, 1, 4, NULL, 'admin', NOW(), 'admin', NOW());

-- 内置字典种子 user_status（与增量脚本 2026-10-07-translation.sql 语义等价；
-- label 文案锁定契约 2026-10-07-translation-api §0.3，create_by='system' 内置标记）
INSERT INTO sys_dict_type (id, dict_name, dict_key, status, is_builtin, create_by, create_time, update_by, update_time) VALUES
(1, '用户状态', 'user_status', 0, 1, 'system', NOW(), 'system', NOW());

INSERT INTO sys_dict_data (id, dict_type_id, label, value, sort, status, is_builtin, create_by, create_time, update_by, update_time) VALUES
(1, 1, '正常', '0', 1, 0, 1, 'system', NOW(), 'system', NOW()),
(2, 1, '停用', '1', 2, 0, 1, 'system', NOW(), 'system', NOW());

-- 内置字典种子 common_status（通用状态；与增量脚本 2026-10-07-common-status-seed.sql 语义等价，
-- 存量环境 id 由 AUTO_INCREMENT 自动分配，id 非契约内容（内置保护按 is_builtin 判定，与 id 无关）；
-- role/menu/dict 四域 status 译文字典键（契约 2026-10-07-translation-api §8.1/§8.3））
INSERT INTO sys_dict_type (id, dict_name, dict_key, status, is_builtin, create_by, create_time, update_by, update_time) VALUES
(2, '通用状态', 'common_status', 0, 1, 'system', NOW(), 'system', NOW());

INSERT INTO sys_dict_data (id, dict_type_id, label, value, sort, status, is_builtin, create_by, create_time, update_by, update_time) VALUES
(3, 2, '正常', '0', 1, 0, 1, 'system', NOW(), 'system', NOW()),
(4, 2, '停用', '1', 2, 0, 1, 'system', NOW(), 'system', NOW());

-- 内置字典种子 bpmn_approval_status/system_leave_type（审批平台化迁移，契约 2026-10-08-approval-platform-api §7；
-- 与增量脚本 2026-10-08-approval-platform.sql 语义等价；基线 dict_type id=5/6 头注释 id 非契约内容——
-- 存量环境 AUTO_INCREMENT 分配，内置保护按 is_builtin 判定与 id 无关。原 bpmn_leave_status/bpmn_leave_type
-- 随请假域废弃删除（状态字典平台共用 bpmn_approval_status，类型字典键迁 system_leave_type）。
-- 「发起失败」(4) 为 MQ 化改造新增（契约 2026-10-09-rocketmq-tx-approval-api §1.2，与增量
-- 2026-10-09-rocketmq-tx-approval.sql 语义等价——增量环境 dict_data id 由 AUTO_INCREMENT 分配））
INSERT INTO sys_dict_type (id, dict_name, dict_key, status, is_builtin, create_by, create_time, update_by, update_time) VALUES
(5, '审批状态', 'bpmn_approval_status', 0, 1, 'system', NOW(), 'system', NOW()),
(6, '请假类型', 'system_leave_type',    0, 1, 'system', NOW(), 'system', NOW());

INSERT INTO sys_dict_data (id, dict_type_id, label, value, sort, status, is_builtin, create_by, create_time, update_by, update_time) VALUES
(5,  5, '审批中', '0', 1, 0, 1, 'system', NOW(), 'system', NOW()),
(6,  5, '已通过', '1', 2, 0, 1, 'system', NOW(), 'system', NOW()),
(7,  5, '已拒绝', '2', 3, 0, 1, 'system', NOW(), 'system', NOW()),
(8,  5, '已撤销', '3', 4, 0, 1, 'system', NOW(), 'system', NOW()),
(12, 5, '发起失败', '4', 5, 0, 1, 'system', NOW(), 'system', NOW()),
(9,  6, '事假',   '1', 1, 0, 1, 'system', NOW(), 'system', NOW()),
(10, 6, '病假',   '2', 2, 0, 1, 'system', NOW(), 'system', NOW()),
(11, 6, '年假',   '3', 3, 0, 1, 'system', NOW(), 'system', NOW());

-- 内置字典种子 mq_dlq_status（死信治理轮 2026-10-11，契约 2026-10-11-mq-dlq-governance-api §2；
-- 与增量脚本 2026-10-11-mq-dlq-governance.sql 段② 语义等价——增量环境 dict id 由 AUTO_INCREMENT
-- 分配，id 非契约内容（内置保护按 is_builtin 判定，与 id 无关））
INSERT INTO sys_dict_type (id, dict_name, dict_key, status, is_builtin, create_by, create_time, update_by, update_time) VALUES
(7, 'MQ死信状态', 'mq_dlq_status', 0, 1, 'system', NOW(), 'system', NOW());

INSERT INTO sys_dict_data (id, dict_type_id, label, value, sort, status, is_builtin, create_by, create_time, update_by, update_time) VALUES
(13, 7, '待处理', '0', 1, 0, 1, 'system', NOW(), 'system', NOW()),
(14, 7, '已重投', '1', 2, 0, 1, 'system', NOW(), 'system', NOW()),
(15, 7, '已忽略', '2', 3, 0, 1, 'system', NOW(), 'system', NOW()),
(16, 7, '已放弃', '3', 4, 0, 1, 'system', NOW(), 'system', NOW());
