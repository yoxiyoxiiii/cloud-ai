# -*- coding: utf-8 -*-
"""一次性落库脚本：异步任务组件建表 + 旧任务库退役（2026-12-03 异步任务组件化轮）。

两个子命令，各自前置断言不满足立即终止（不盲跑），落库后回查后置断言：
  create（默认）：重放 cloud-base/scripts/sql/2026-12-03-async-task-component.sql
                  —— cloud_system.async_task 建表（表已存在即终止，增量不可重放）。
  retire        ：重放 cloud-base/scripts/sql/2026-12-03-task-center-retire.sql
                  —— 删 xxl_job 任务 13 / 执行器组 5 与旧库 cloud_task。前置：库内只有 demo-batch 且无执行中行
                  （有其它类型或执行中行=可能有未迁走的业务任务，停下上报不盲删）；9204 无监听（旧服务已停）。
连接本机 root 空密码（CLAUDE.md「对 MySQL 读写中文一律 pymysql 优先」，charset utf8mb4 参数化）。
用法：uv run --project cloud-ai-common python cloud-base/scripts/sql/2026-12-03-async-task-apply.py [create|retire]
"""
import re
import socket
import sys
from pathlib import Path

import pymysql

SQL_DIR = Path(__file__).resolve().parent
CREATE_SQL = SQL_DIR / "2026-12-03-async-task-component.sql"
RETIRE_SQL = SQL_DIR / "2026-12-03-task-center-retire.sql"

# 旧任务中心服务端口（服务模块已删除；仍有监听说明是未停的旧进程，退役前必须先停）
RETIRED_SERVICE_PORT = 9204

# 终态行不受影响的状态值：1 = 执行中（引擎只在运行期持有，退役前必须为 0 行）
STATUS_RUNNING = 1
ONLY_ALLOWED_TASK_TYPE = "demo-batch"


def pre_assert_create(cur) -> None:
    """前置：cloud_system.async_task 不存在（已存在说明执行过或另有来源，不重放）"""
    cur.execute("SELECT table_name FROM information_schema.tables "
                "WHERE table_schema = 'cloud_system' AND table_name = 'async_task'")
    row = cur.fetchone()
    assert row is None, "前置断言失败：cloud_system.async_task 已存在（增量不可重放）"


def post_assert_create(cur) -> None:
    """后置：表存在 + 三索引齐（uk_type_biz / idx_status_create / idx_create_time）"""
    cur.execute("SELECT table_name FROM information_schema.tables "
                "WHERE table_schema = 'cloud_system' AND table_name = 'async_task'")
    assert cur.fetchone() is not None, "后置断言失败：cloud_system.async_task 未建成"
    cur.execute("SELECT DISTINCT index_name FROM information_schema.statistics "
                "WHERE table_schema = 'cloud_system' AND table_name = 'async_task'")
    indexes = sorted(r[0] for r in cur.fetchall())
    print("async_task indexes:", indexes)
    for expected in ("uk_type_biz", "idx_status_create", "idx_create_time"):
        assert expected in indexes, f"后置断言失败：缺索引 {expected}"


def pre_assert_retire(cur) -> bool:
    """前置：旧库只含 demo-batch 且无执行中行；xxl 行身份核对；旧服务端口无监听。返回旧库是否存在"""
    try:
        socket.create_connection(("127.0.0.1", RETIRED_SERVICE_PORT), timeout=1).close()
    except OSError:
        pass
    else:
        raise AssertionError(f"前置断言失败：端口 {RETIRED_SERVICE_PORT} 仍有监听——旧任务中心进程未停，先停服再退役")

    cur.execute("SELECT SCHEMA_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = 'cloud_task'")
    db_exists = cur.fetchone() is not None
    if db_exists:
        cur.execute("SELECT task_type, status, COUNT(*) FROM cloud_task.async_task GROUP BY task_type, status")
        rows = cur.fetchall()
        print("cloud_task.async_task rows by type/status:", rows)
        bad = [r for r in rows if r[0] != ONLY_ALLOWED_TASK_TYPE or r[1] == STATUS_RUNNING]
        assert not bad, (f"前置断言失败：cloud_task.async_task 含非 {ONLY_ALLOWED_TASK_TYPE} 类型或执行中行 {bad}"
                         "（可能有未迁走的业务任务，停下上报不盲删）")
    cur.execute("SELECT id, app_name FROM xxl_job.xxl_job_group WHERE id = 5")
    group = cur.fetchone()
    assert group is None or group[1] == "cloud-task", f"前置断言失败：xxl_job_group id=5 不是 cloud-task: {group}"
    cur.execute("SELECT id, job_group, executor_handler FROM xxl_job.xxl_job_info WHERE id = 13")
    job = cur.fetchone()
    assert job is None or (job[1] == 5 and job[2] == "taskSweepJobHandler"), \
        f"前置断言失败：xxl_job_info id=13 不是旧清扫任务: {job}"
    return db_exists


def post_assert_retire(cur) -> None:
    """后置：旧库不存在、xxl 两行不存在"""
    cur.execute("SELECT SCHEMA_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = 'cloud_task'")
    assert cur.fetchone() is None, "后置断言失败：cloud_task 库仍存在"
    cur.execute("SELECT id FROM xxl_job.xxl_job_info WHERE id = 13")
    assert cur.fetchone() is None, "后置断言失败：xxl_job_info id=13 仍存在"
    cur.execute("SELECT id FROM xxl_job.xxl_job_group WHERE id = 5")
    assert cur.fetchone() is None, "后置断言失败：xxl_job_group id=5 仍存在"
    print("cloud_task dropped; xxl_job task 13 / group 5 removed")


def split_statements(sql_text: str) -> list[str]:
    """按行剥掉 -- 注释后以分号切分语句（本文件无字符串内分号）"""
    lines = [ln for ln in sql_text.splitlines() if not ln.strip().startswith("--")]
    statements = []
    for chunk in "\n".join(lines).split(";"):
        stmt = chunk.strip()
        if stmt:
            statements.append(stmt)
    return statements


def run_sql_file(conn, sql_file: Path) -> None:
    """逐句执行：USE 切库、commit 跳过（autocommit）"""
    with conn.cursor() as cur:
        for stmt in split_statements(sql_file.read_text(encoding="utf-8")):
            if stmt.upper().startswith("USE"):
                conn.select_db(re.sub(r"`", "", stmt.split(None, 1)[1]).strip())
            elif stmt.lower() == "commit":
                continue
            else:
                cur.execute(stmt)


def main() -> int:
    action = sys.argv[1] if len(sys.argv) > 1 else "create"
    if action not in ("create", "retire"):
        print(__doc__)
        return 2
    conn = pymysql.connect(host="127.0.0.1", port=3306, user="root", password="",
                           charset="utf8mb4", autocommit=True)
    try:
        with conn.cursor() as cur:
            if action == "create":
                pre_assert_create(cur)
                run_sql_file(conn, CREATE_SQL)
                post_assert_create(cur)
            else:
                db_exists = pre_assert_retire(cur)
                print("cloud_task exists:", db_exists, "(absent -> DROP DATABASE IF EXISTS is a no-op)")
                run_sql_file(conn, RETIRE_SQL)
                post_assert_retire(cur)
        print("APPLY OK:", action)
        return 0
    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(main())
