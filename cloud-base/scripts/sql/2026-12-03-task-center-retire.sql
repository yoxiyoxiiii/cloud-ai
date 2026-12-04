-- =====================================================================
-- 任务中心退役：删旧任务库 + 清 xxl-job 执行器组与清扫任务（2026-12-03 异步任务组件化轮）
-- 设计 docs/superpowers/specs/2026-12-03-async-task-component-design.md（§6 退役面）
-- 契约 docs/superpowers/contracts/2026-12-03-async-task-component-api.md（§1：/inner/task/submit 与 /task/** 路由随服务退役删除）
-- 三段：① xxl_job 任务 13（task-center-sweep）② xxl_job 执行器组 5（cloud-task）③ 删库 cloud_task。
--   顺序刻意先清调度再删数据：先摘掉 admin 对已退役执行器的触发，再移除其数据——即便中途失败也不会留下
--   「调度仍在打、数据已没了」的半退役态（反过来先删库，若后两步失败 admin 仍每分钟回调死端口报错）。
-- ⚠️ 执行前前置断言（不满足→停下排查回报，不盲跑；落库脚本 scripts/sql/2026-12-03-async-task-apply.py 已内置
--   （retire 子命令，断言含端口 9204 无监听）：uv run --project cloud-ai-common python cloud-base/scripts/sql/2026-12-03-async-task-apply.py retire）：
--   1) SHOW DATABASES LIKE 'cloud_task';                                       -- 0 行 = 库不存在，跳过第 ③ 段只做 ①②
--   2) SELECT task_type, status, COUNT(*) FROM cloud_task.async_task
--      GROUP BY task_type, status;                                             -- 只允许 task_type=demo-batch 且无 status=1（执行中）行；
--                                                                              --   空表视为满足；有其它类型或执行中行→停下上报（可能是未迁走的业务任务）
--   3) SELECT id, app_name FROM xxl_job.xxl_job_group WHERE id = 5;            -- 应 0 行或 app_name='cloud-task'（非 cloud-task 说明 id 被复用，停下上报）
--   4) SELECT id, job_group, executor_handler FROM xxl_job.xxl_job_info WHERE id = 13; -- 应 0 行或 job_group=5 且 executor_handler='taskSweepJobHandler'
-- 执行前确认 cloud-task 服务已停（9204 无监听）——执行器在线时 admin 仍会向它派发。
-- 幂等：三段均可重放（DELETE 不存在的行无副作用；DROP DATABASE IF EXISTS）。
-- 配套建表（迁入 cloud_system 库）：2026-12-03-async-task-component.sql。基线：cloud_task.sql 已删除；
--   xxl-job 基线 2026-10-09-xxl-job-init.sql 已去组 5 / 任务 13。
-- 不在本脚本范围：Nacos 配置 cloud-task.yaml（双租户）的删除——需停起 nacos 容器，属运维步骤另行执行。
-- =====================================================================

-- ---------- ① xxl-job 清扫任务（CRON 每分钟 taskSweepJobHandler） ----------
USE `xxl_job`;
DELETE FROM `xxl_job_info` WHERE id = 13 AND job_group = 5 AND executor_handler = 'taskSweepJobHandler';

-- ---------- ② xxl-job 执行器组（app_name=cloud-task） ----------
DELETE FROM `xxl_job_group` WHERE id = 5 AND app_name = 'cloud-task';

-- ---------- ③ 旧任务库（任务表已迁入 cloud_system.async_task，本库整体退役） ----------
DROP DATABASE IF EXISTS cloud_task;

commit;
