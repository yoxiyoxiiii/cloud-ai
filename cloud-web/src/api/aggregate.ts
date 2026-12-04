/**
 * 聚合服务接口（cloud-aggregate :9205，网关前缀 /aggregate）
 * - 工作台：契约 2026-11-14-aggregate-workbench-api
 * - 异步任务总览：契约 2026-12-03-async-task-component-api §8
 * 段级状态语义见各契约的段转译表：前端判断只认 section.status === 200，msg 仅供展示不得做逻辑判断；
 * 段 data 为下游外部面出参纯透传——工作台段 id/total 等为字符串（Long→String 全局口径），
 * 异步任务总览段的计数则是 JSON number（契约明文），两者口径不同勿混用
 */
import { request } from '../utils/request'
import type { AsyncTaskOverviewVo, WorkbenchVo } from '../types/api'

/**
 * 工作台三段聚合（契约 §1，登录即可无 perms）：我的待办 top5 + 我的审批 top5 + 未读通知摘要
 * 一次拉全，单请求替代工作台页对 bpmn 两端点的直调；段间完全隔离——任一段失败不影响
 * 其它段与整体 code=200（契约 §2），段级失败由消费页按段 status 分流渲染
 */
export function getWorkbench(): Promise<WorkbenchVo> {
  return request<WorkbenchVo>({ url: '/aggregate/workbench', method: 'get' })
}

/**
 * 异步任务总览聚合（契约 §8，登录即可无 perms）：每个接入任务组件的服务一段
 * （service / gatewayPath / status / msg / data），段间隔离、整体恒 code 200。
 * 消费口径：只认 section.status === 200 才解引用 data 计数；明细接口路径由 section.gatewayPath
 * 拼接（`${gatewayPath}/async-task/page` 等）；total 只对 200 段求和，有段失败时是部分值
 */
export function getAsyncTaskOverview(): Promise<AsyncTaskOverviewVo> {
  return request<AsyncTaskOverviewVo>({ url: '/aggregate/async-task/summary', method: 'get' })
}
