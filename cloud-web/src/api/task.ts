/**
 * 异步任务接口（契约 2026-12-03-async-task-component-api §2-§5、§7）
 * 任务引擎是内嵌到各业务服务的组件，每个宿主服务在自己的网关前缀下提供 /async-task/**——
 * 管理面四函数首参 servicePath 即该服务的网关前缀（如 cloud-system 为 /system），由总览页从
 * 聚合段的 gatewayPath 取得后传入，前端不写死任何服务前缀；演示提交端点固定在 cloud-system。
 * perms（契约 §12）：分页/详情 task:asyncTask:list / 取消 task:asyncTask:cancel /
 * 重试 task:asyncTask:retry / 演示提交 task:demo:submit。
 * 错误码 6xxx（契约 §11）：6004 当前状态不允许取消 / 6005 不允许重试 / 6006 任务不存在 /
 * 6002 参数越界——拦截器统一 toast 透出后端 msg，页面不重复处理。
 * 注意：taskId 一律字符串（Long→String 口径）。
 */
import { request } from '../utils/request'
import type {
  AsyncTaskDetailVo,
  AsyncTaskPageQuery,
  AsyncTaskVo,
  DemoSubmitPayload,
  PageResult,
  TaskSubmitResult,
} from '../types/api'

/** 任务分页（契约 §2，perms task:asyncTask:list）：servicePath = 宿主服务网关前缀；rows 按提交时间倒序 */
export function pageTask(servicePath: string, query: AsyncTaskPageQuery): Promise<PageResult<AsyncTaskVo>> {
  return request<PageResult<AsyncTaskVo>>({ url: `${servicePath}/async-task/page`, method: 'get', params: query })
}

/** 任务详情（契约 §3，perms task:asyncTask:list）：含 params/result/超时/取消标志/执行器；6006 不存在 */
export function getTaskDetail(servicePath: string, id: string): Promise<AsyncTaskDetailVo> {
  return request<AsyncTaskDetailVo>({ url: `${servicePath}/async-task/${id}`, method: 'get' })
}

/** 取消任务（契约 §4，perms task:asyncTask:cancel）：排队直接取消；执行中为协作式（下一检查点生效）；终态 6004 */
export function cancelTask(servicePath: string, id: string): Promise<null> {
  return request<null>({ url: `${servicePath}/async-task/${id}/cancel`, method: 'post' })
}

/** 重试任务（契约 §5，perms task:asyncTask:retry）：仅失败/已取消可重试（状态回排队、retryCount+1）；其余 6005 */
export function retryTask(servicePath: string, id: string): Promise<null> {
  return request<null>({ url: `${servicePath}/async-task/${id}/retry`, method: 'post' })
}

/** 提交演示任务（契约 §7，perms task:demo:submit）：端点固定在 cloud-system，进程内提交到其任务引擎，submitBy=当前登录账号 */
export function submitDemoTask(payload: DemoSubmitPayload): Promise<TaskSubmitResult> {
  return request<TaskSubmitResult>({ url: '/system/task-demo/submit', method: 'post', data: payload })
}
