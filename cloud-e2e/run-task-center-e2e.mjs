/**
 * 异步任务总览 e2e（契约 2026-12-03-async-task-component-api §14 / 计划 2026-12-03-async-task-component F3）
 *
 * 运行前提：**仅前端 dev 5173**（后端由并行轨道实现，本脚本零后端依赖）——
 * 登录链（sso/system 菜单权限）、工作台首屏、聚合总览、各服务任务端点与演示提交端点全部在浏览器
 * 网络层 route mock（沿 run-aggregate-e2e.mjs 段三态先例；mock 态在脚本内存，结束即清）。
 * 运行：cd cloud-e2e && npm run e2e:taskcenter（单跑，不进 run-e2e.mjs 聚合，沿 aichat/notify 先例）；
 * E2E_HEADLESS=1 或 --headless 无头。判定口径：**只认输出里 FAIL 行计数为 0（退出码不可信）**。
 * 黑盒纪律：只经 URL 与选择器交互，禁止 import 前端工程内部代码。
 * 测试数据：全部在 route mock 内存态（零真实后端写）；admin 种子账号只登录不改。
 *
 * 场景：
 * - S0 总览：汇总表三段（cloud-system 200 计数 / cloud-bpmn 200 全终态计数 / cloud-base-rag 7002「不可用」tag）
 *   + 总计行 = 200 段求和且标注「部分服务不可用」+ 默认下钻第一个 200 段（请求 /system 前缀）
 *   → 点行切到 cloud-bpmn：明细请求前缀随之变 /bpmn、行来自该服务、「提交演示任务」禁用并 title 提示
 *   → 点 7002 行：toast 段 msg、不切换、零 /ai/rag 请求、高亮还原 → 点回 cloud-system
 * - S0c 无权限态（mock 全 7001）：三行「无权限」tag + 总计全 0 且标注 + 下钻区空态文案 + 零明细请求；
 *   切回正常态后自动落回第一个 200 段
 * - S1 菜单「任务中心/异步任务」→ 明细渲染：五状态行（tag 色板文案映射）+ 进度列
 *   （仅执行中行渲染 el-progress，终态行纯文本）+ 失败行 title 悬浮 error_msg + 表头 + 分页 total
 * - S2 提交演示任务（默认参数）→ toast → 排队新行出现 + 行数 5→6
 * - S3 进度轮询：mock 分次返回 progress 30→70→100、状态 1→2（2s 轮询驱动）→
 *   断言行内进度文本流转 + 状态 tag 转「成功」+ 终态后进度条让位纯文本
 * - S4 取消两态：排队行 → 确认文案「取消立即生效」→ 状态变已取消、按钮消失；
 *   执行中行 → 确认文案必含「将在任务下一检查点生效」（契约 §4 协作式语义）→
 *   toast 后状态仍执行中（生效前不变）
 * - S5 重试：失败行 → toast → 状态回排队、errorMsg 清空（title 属性消失）、retryCount +1；
 *   成功行无重试/取消按钮（按钮显隐断言——6005 的 UI 面防线）
 * - S6 详情弹窗：全字段回显 + params/result JSON 格式化 pre 展示 + 底部动作按钮显隐同列表口径
 *   + 详情/取消/重试请求走选中服务前缀
 * - S7 定时器不泄漏（keep-alive 失活）：点「刷新」后立刻切到工作台，让汇总与明细响应在页面失活之后才落地——
 *   迟到响应不得重启轮询（此后 13s 零 async-task 请求）；切回页面后轮询恢复且只有一份（2s 节奏）
 * - S8 详情弹窗轮询随页面活跃停起：弹窗开着（执行中任务）用浏览器后退切走页面——弹窗轮询立即停、迟到的详情
 *   响应不重启（13s 零详情请求）；切回后弹窗轮询恢复；关闭弹窗后不再有详情请求
 * - S-VERIFY 环境卫生（console/pageerror/>=400/网络失败——favicon 404 噪音滤除）+ 汇总 10s 轮询确有触发
 *
 * 不在本面：6004/6005/6006 toast 分支（按钮显隐已把不可达态挡在 UI 外，业务码 toast 由
 * 拦截器结构保证——route mock 下无真实后端可构造并发竞争窗口）；真后端联动场景归主控集成段。
 */
import { chromium } from 'playwright'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { createHarness } from './lib/harness.mjs'

const BASE = process.env.E2E_BASE_URL || 'http://localhost:5173'
const ART = path.join(path.dirname(fileURLToPath(import.meta.url)), 'artifacts')

const h = createHarness({ base: BASE, artDir: ART })
const { log, sleep, step, assert, assertEq, shot, login, waitToast, waitDialogGone, waitTableIdle, rowCells } = h

const PAGE_PATH = '/task/async'

/** 汇总表表头 7 列（契约 §8 计数六字段 + 服务名） */
const SUMMARY_HEADERS = ['服务', '排队', '执行中', '成功', '失败', '已取消', '合计']
/** 明细表表头 9 列（实现面 index.vue 列序） */
const HEADERS = ['任务ID', '类型', '状态', '进度', '重试', '提交人', '来源', '提交时间', '操作']

/** 明细状态列下标（rowCells 锚点）：0 任务ID / 2 状态 / 3 进度 / 4 重试 / 6 来源 */
const CELL_STATUS = 2
const CELL_PROGRESS = 3
const CELL_RETRY = 4
const CELL_SOURCE = 6

// ---------- mock 数据（分层：汇总三段 / 五状态种子行 / 轮询 tick 序列 / 取消重试状态机迁移） ----------
const R = (data) => JSON.stringify({ code: 200, msg: '操作成功', data })
const ERR = (code, msg) => JSON.stringify({ code, msg, data: null })
const json = (body) => ({ status: 200, contentType: 'application/json', body })

const mkTask = (over) => ({
  taskId: '0',
  taskType: 'demo-batch',
  bizKey: null,
  status: 0,
  progress: 0,
  phase: null,
  retryCount: 0,
  maxRetries: 3,
  errorMsg: null,
  submitBy: 'admin',
  submitSource: 'cloud-system',
  createTime: '2026-11-12 10:00:00',
  startTime: null,
  finishTime: null,
  ...over,
})

/**
 * 聚合总览三段（契约 §8 AsyncTaskSectionVo 形态：service/gatewayPath/status/msg/data，status≠200 时 data 恒 null）。
 * 两个 200 段用于「点行切换服务 → 明细请求前缀随之变化」断言（单段无法区分前缀是拼出来的还是写死的）；
 * cloud-bpmn 段全终态计数（与明细两行成功任务一致），cloud-base-rag 段 7002 用于失败态断言。
 * 总计 total 由 mock 按两个 200 段求和给出（≠ 任一单段，防前端误渲染单段计数当总计）。
 */
const SECTION_OK = 200
const SECTION_FORBIDDEN = 7001
const SECTION_DOWN = 7002
const sumSystem = { service: 'cloud-system', queued: 2, running: 1, success: 138, failed: 12, canceled: 3, total: 156 }
const sumBpmn = { service: 'cloud-bpmn', queued: 0, running: 0, success: 2, failed: 0, canceled: 0, total: 2 }
const sumOf = (list) => list.reduce((acc, s) => {
  for (const k of Object.keys(acc)) acc[k] += s[k]
  return acc
}, { queued: 0, running: 0, success: 0, failed: 0, canceled: 0, total: 0 })

const ovByMode = {
  ok: {
    services: [
      { service: 'cloud-system', gatewayPath: '/system', status: SECTION_OK, msg: '操作成功', data: { ...sumSystem } },
      { service: 'cloud-bpmn', gatewayPath: '/bpmn', status: SECTION_OK, msg: '操作成功', data: { ...sumBpmn } },
      { service: 'cloud-base-rag', gatewayPath: '/ai/rag', status: SECTION_DOWN, msg: 'cloud-base-rag 服务不可用', data: null },
    ],
    total: sumOf([sumSystem, sumBpmn]),
  },
  // 无权限态（契约 §8：段准入预判不通过时全部段 7001、零下游调用）
  noPerm: {
    services: [
      { service: 'cloud-system', gatewayPath: '/system', status: SECTION_FORBIDDEN, msg: '无操作权限', data: null },
      { service: 'cloud-bpmn', gatewayPath: '/bpmn', status: SECTION_FORBIDDEN, msg: '无操作权限', data: null },
      { service: 'cloud-base-rag', gatewayPath: '/ai/rag', status: SECTION_FORBIDDEN, msg: '无操作权限', data: null },
    ],
    total: sumOf([]),
  },
}
/** 场景开关：S0/S1-S6 ok → S0c 中段 noPerm → 再切回 ok */
let ovMode = 'ok'

/**
 * cloud-system 任务表（mock 唯一真相源：page/detail/cancel/retry/submit 全部读改此表）。
 * 六行覆盖全五状态（契约 §10「五状态 mock 行」逐状态可断言）：两执行中行分工——
 * 9001…01 是 S3 轮询演示行（tick 流转）、9001…02 是 S4 执行中取消靶行（须恒留执行中）
 */
const tasks = [
  mkTask({ taskId: '9001000000000001', status: 1, progress: 30, phase: '批处理中 3/10', createTime: '2026-11-12 10:00:06', startTime: '2026-11-12 10:00:07' }),
  mkTask({ taskId: '9001000000000002', status: 1, progress: 45, phase: '批处理中 5/10', createTime: '2026-11-12 10:00:05', startTime: '2026-11-12 10:00:06' }),
  mkTask({ taskId: '9001000000000003', status: 0, createTime: '2026-11-12 10:00:04' }),
  mkTask({ taskId: '9001000000000004', status: 2, progress: 100, createTime: '2026-11-12 10:00:03', startTime: '2026-11-12 10:00:04', finishTime: '2026-11-12 10:00:20' }),
  mkTask({ taskId: '9001000000000005', status: 3, progress: 60, phase: null, retryCount: 2, errorMsg: '模拟失败：注入失败百分比 100%', createTime: '2026-11-12 10:00:02', startTime: '2026-11-12 10:00:03', finishTime: '2026-11-12 10:00:30' }),
  mkTask({ taskId: '9001000000000006', status: 4, createTime: '2026-11-12 10:00:01', finishTime: '2026-11-12 10:00:15' }),
]

/** cloud-bpmn 任务表：两行成功任务（全终态——切到该服务不应触发 2s 轮询），与汇总段计数一致 */
const bpmnTasks = [
  mkTask({ taskId: '9002000000000001', status: 2, progress: 100, submitSource: 'cloud-bpmn', createTime: '2026-11-12 09:00:02', startTime: '2026-11-12 09:00:03', finishTime: '2026-11-12 09:00:10' }),
  mkTask({ taskId: '9002000000000002', status: 2, progress: 100, submitSource: 'cloud-bpmn', createTime: '2026-11-12 09:00:01', startTime: '2026-11-12 09:00:02', finishTime: '2026-11-12 09:00:09' }),
]

/** 网关前缀 → 该服务的任务表（明细请求路径由前端按段 gatewayPath 拼，mock 按前缀分表） */
const tablesByPath = { '/system': tasks, '/bpmn': bpmnTasks }

/**
 * 轮询演示任务（9001…01）的 tick 序列：每次 /system/async-task/page 响应后步进（仅 pollArmed 时）。
 * 30%(执行中) → 70%(执行中) → 100%(成功终态，停进)——S3 armed 前恒 30%，场景间互不抢拍。
 */
const POLL_TASK_ID = '9001000000000001'
const POLL_TICKS = [
  { status: 1, progress: 30, phase: '批处理中 3/10' },
  { status: 1, progress: 70, phase: '批处理中 7/10' },
  { status: 2, progress: 100, phase: null },
]
let pollArmed = false
let pollTick = 0

let nextDemoId = 9001000000000100

/** 明细请求留痕（前缀 + 路径），S0 断言「请求前缀 = 选中段 gatewayPath」与「失败段零请求」 */
const pageCalls = []
const ragCalls = []

/** S7 用：置真时汇总与明细响应各延迟 4s 落地——制造「切走页面后响应才到」的在途请求 */
let slowAsyncTask = false
const SLOW_MS = 4000
/** mock 侧在途的汇总/明细请求数（S7 快照前等它归零——apiCalls 按响应时刻记录，在途请求落地会被算成新增） */
let asyncTaskInflight = 0
/** 详情请求到达 mock 的时刻（≈浏览器发出时刻）：S8 用来判定页面失活后是否还发出过详情请求 */
const detailSentAt = []

const rowById = (table, id) => table.find((t) => t.taskId === String(id))

/** 分页切片 + 三可选筛选（契约 §2） */
function slicePage(table, q) {
  let rows = [...table].sort((a, b) => (a.createTime < b.createTime ? 1 : -1))
  if (q.get('status')) rows = rows.filter((t) => t.status === Number(q.get('status')))
  if (q.get('taskType')) rows = rows.filter((t) => t.taskType === q.get('taskType'))
  if (q.get('submitBy')) rows = rows.filter((t) => t.submitBy === q.get('submitBy'))
  const pageNum = Math.max(1, Number(q.get('pageNum') ?? 1))
  const pageSize = Math.max(1, Number(q.get('pageSize') ?? 10))
  return { total: String(rows.length), rows: rows.slice((pageNum - 1) * pageSize, pageNum * pageSize) }
}

/** 明细分页响应体（JSON 字符串）：按前缀分表 + 轮询 tick 步进 */
function servePage(svcPath, q) {
  // 失败段（cloud-base-rag 7002）前端不应下钻——留痕供 S0 断言零请求
  if (svcPath === '/ai') ragCalls.push(`${svcPath}/async-task/page`)
  const table = tablesByPath[svcPath]
  if (!table) return ERR(1002, `${svcPath} 服务不可用`)
  // 轮询 tick 步进：响应前迁移到下一态（30→30→70→100，tick 走满即停——终态恒定返回）
  if (svcPath === '/system' && pollArmed && pollTick < POLL_TICKS.length) {
    const row = rowById(table, POLL_TASK_ID)
    const tick = POLL_TICKS[pollTick]
    Object.assign(row, tick)
    if (tick.status === 2) {
      row.finishTime = '2026-11-12 10:01:00'
      row.startTime = row.startTime ?? '2026-11-12 10:00:06'
    }
    pollTick += 1
  }
  return R(slicePage(table, q))
}

// ---------- route mock（登录链 + 工作台首屏 + 铃铛轮询 + 聚合总览 + 各服务任务端点） ----------
const HEADLESS = process.env.E2E_HEADLESS === '1' || process.argv.includes('--headless')
log(`浏览器模式: ${HEADLESS ? 'headless' : 'headed + slowMo(300ms)'}；mock 总览三段（两 200 + 一 7002）+ 明细两服务分表 + 五状态六行 + 轮询/取消/重试状态机`)
const browser = await chromium.launch({ channel: 'chrome', headless: HEADLESS, slowMo: HEADLESS ? 0 : 300 })
const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
const page = await ctx.newPage()
h.state.ctx = ctx
h.state.page = page
h.attachListeners(page)

await page.route('**/api/**', async (route) => {
  const req = route.request()
  const u = new URL(req.url())
  // 只拦网关代理前缀 /api/**（防误拦 Vite dev 模块 URL——如 /src/api/xxx.ts 含 "/api/" 字样）
  if (!u.pathname.startsWith('/api/')) {
    return route.fallback()
  }
  const p = u.pathname.replace(/^\/api/, '')
  const q = u.searchParams

  // ---- 登录链（sso/system：登录、权限快照、导航树、注销）----
  if (p === '/sso/auth/login' && req.method() === 'POST') {
    const ts = Date.now()
    return route.fulfill(json(R({ accessToken: `e2e-token-${ts}`, refreshToken: `e2e-refresh-${ts}`, expiresIn: '3600' })))
  }
  if (p === '/sso/auth/me' && req.method() === 'GET') {
    return route.fulfill(json(R({ account: 'admin', permissions: ['task:asyncTask:list', 'task:asyncTask:cancel', 'task:asyncTask:retry', 'task:demo:submit'] })))
  }
  if (p === '/sso/auth/logout' && req.method() === 'POST') {
    return route.fulfill(json(R(null)))
  }
  if (p === '/system/menu/user-nav' && req.method() === 'GET') {
    // 最小导航树：任务中心(M 40, sort 5, icon Timer) > 异步任务(C 401, /task/async, icon List)——侧边栏夹具零漂移（菜单种子不变）
    return route.fulfill(json(R([
      { id: '40', parentId: '0', name: '任务中心', type: 'M', path: '', icon: 'Timer', sort: 5, children: [
        { id: '401', parentId: '40', name: '异步任务', type: 'C', path: '/task/async', icon: 'List', sort: 1, children: [] },
      ] },
    ])))
  }
  // 工作台首屏聚合单请求（登录落首页触发——mock 空段防后端未起报网络失败；段结构见契约 2026-11-14-aggregate-workbench-api §1.2）
  if (p === '/aggregate/workbench' && req.method() === 'GET') {
    return route.fulfill(json(R({
      todo: { status: 200, msg: '操作成功', data: { total: '0', rows: [] } },
      approval: { status: 200, msg: '操作成功', data: { total: '0', rows: [] } },
      notify: { status: 200, msg: '操作成功', data: { unreadCount: '0', latestId: '0' } },
    })))
  }
  // Navbar 铃铛 30s 轮询（mock 零未读——不触发弹框链路）
  if (p === '/system/notify/summary' && req.method() === 'GET') {
    return route.fulfill(json(R({ unreadCount: '0', latestId: '0' })))
  }

  // ---- 聚合总览（契约 §8）：整体恒 code 200，段级失败在段 status ----
  if (p === '/aggregate/async-task/summary' && req.method() === 'GET') {
    log(`  [mock] /aggregate/async-task/summary → ${ovMode}`)
    asyncTaskInflight += 1
    try {
      if (slowAsyncTask) await sleep(SLOW_MS)
      return await route.fulfill(json(R(ovByMode[ovMode])))
    } finally {
      asyncTaskInflight -= 1
    }
  }

  // ---- 任务端点（契约 §2-§5）：路径 = {svc}/async-task/...，按前缀分表 ----
  const mPage = /^\/([^/]+)\/async-task\/page$/.exec(p)
  if (mPage && req.method() === 'GET') {
    const svcPath = `/${mPage[1]}`
    pageCalls.push(svcPath)
    asyncTaskInflight += 1
    try {
      if (slowAsyncTask) await sleep(SLOW_MS)
      return await route.fulfill(json(servePage(svcPath, q)))
    } finally {
      asyncTaskInflight -= 1
    }
  }
  // 详情（/{id}）：列表行字段 + params/result/timeoutSeconds/cancelRequested/executorId
  const mDetail = /^\/([^/]+)\/async-task\/(\d+)$/.exec(p)
  if (mDetail && req.method() === 'GET') {
    detailSentAt.push(Date.now())
    asyncTaskInflight += 1
    try {
      if (slowAsyncTask) await sleep(SLOW_MS)
      const table = tablesByPath[`/${mDetail[1]}`]
      const row = table && rowById(table, mDetail[2])
      if (!row) return route.fulfill(json(ERR(6006, '任务不存在')))
      return route.fulfill(json(R({
        ...row,
        params: '{"total":100,"failPercent":0}',
        result: row.status === 2 ? '{"processed": 100}' : null,
        timeoutSeconds: 600,
        cancelRequested: row.cancelRequested ?? 0,
        executorId: row.status === 1 ? 'task-host:9202' : null,
      })))
    } finally {
      asyncTaskInflight -= 1
    }
  }
  // 取消（契约 §4 两态语义）：排队直接置终态；执行中协作式（仅置标志，状态不变）
  const mCancel = /^\/([^/]+)\/async-task\/(\d+)\/cancel$/.exec(p)
  if (mCancel && req.method() === 'POST') {
    const row = rowById(tablesByPath[`/${mCancel[1]}`], mCancel[2])
    if (!row) return route.fulfill(json(ERR(6006, '任务不存在')))
    if (row.status === 0) {
      row.status = 4
      row.finishTime = '2026-11-12 10:02:00'
      return route.fulfill(json(R(null)))
    }
    if (row.status === 1) {
      row.cancelRequested = 1
      return route.fulfill(json(R(null)))
    }
    return route.fulfill(json(ERR(6004, '当前状态不允许取消')))
  }
  // 重试（契约 §5）：仅失败/已取消 → 回排队（retryCount+1、进度/错误/结果清空）
  const mRetry = /^\/([^/]+)\/async-task\/(\d+)\/retry$/.exec(p)
  if (mRetry && req.method() === 'POST') {
    const row = rowById(tablesByPath[`/${mRetry[1]}`], mRetry[2])
    if (!row) return route.fulfill(json(ERR(6006, '任务不存在')))
    if (row.status === 3 || row.status === 4) {
      row.status = 0
      row.progress = 0
      row.phase = null
      row.errorMsg = null
      row.result = null
      row.retryCount += 1
      row.startTime = null
      row.finishTime = null
      row.cancelRequested = 0
      row.executorId = null
      return route.fulfill(json(R(null)))
    }
    return route.fulfill(json(ERR(6005, '当前状态不允许重试')))
  }
  // 演示提交（契约 §7，端点固定在 cloud-system）
  if (p === '/system/task-demo/submit' && req.method() === 'POST') {
    const body = req.postDataJSON() ?? {}
    const id = String(nextDemoId++)
    tasks.push(mkTask({ taskId: id, createTime: '2026-11-12 10:03:30' }))
    log(`  [mock] task-demo/submit total=${body.total ?? 100} failPercent=${body.failPercent ?? 0} → taskId=${id}`)
    return route.fulfill(json(R({ taskId: id })))
  }
  return route.fulfill(json(R(null)))
})

// ---------- 定位器（页内两张表：汇总表 .summary-table / 明细表 .detail-table，选择器按表收窄） ----------
/** 汇总表按服务名定位行 */
const summaryRow = (service) => page.locator('.summary-table .el-table__body .el-table__row', { hasText: service }).first()
/** 明细表行定位（任务ID 列锚定唯一） */
const rowOf = (taskId) => page.locator('.detail-table .el-table__row', { hasText: taskId }).first()
/** 服务下拉（筛选栏首个 el-select）当前显示值 */
const serviceSelect = () => page.locator('.filter-bar .el-select').first()
/** 汇总表总计行单元格文本 */
async function summaryFooterTexts() {
  return page.evaluate(() => Array.from(document.querySelectorAll('.summary-table .el-table__footer .cell')).map((el) => (el.textContent || '').trim()))
}
/** 「提交演示任务」按钮（v-perms 命中 mock 权限快照，恒在场） */
const demoButton = () => page.getByRole('button', { name: '提交演示任务' })

/** 行状态 tag 文案（明细表） */
async function rowTagText(taskId) {
  const row = rowOf(taskId)
  return (await row.locator('.el-tag').first().innerText()).trim()
}

/**
 * 轮询等待行的进度单元格出现目标百分比（2s 轮询驱动，最多 15s）。
 * @param expected 如 '70%' / '100%'
 */
async function waitRowProgress(taskId, expected, timeoutMs = 15000) {
  const t0 = Date.now()
  while (Date.now() - t0 < timeoutMs) {
    const text = (await rowOf(taskId).locator('td').nth(CELL_PROGRESS).innerText()).trim()
    if (text.includes(expected)) return text
    await sleep(400)
  }
  throw new Error(`等待行 ${taskId} 进度含 "${expected}" 超时`)
}

/** 等某服务前缀的明细请求落定（点击前注册防竞态） */
const waitPageCall = (svcPath, timeout = 15000) =>
  page.waitForResponse((r) => new URL(r.url()).pathname === `/api${svcPath}/async-task/page`, { timeout })
const waitOverview = (timeout = 15000) =>
  page.waitForResponse((r) => new URL(r.url()).pathname === '/api/aggregate/async-task/summary', { timeout })

/** 等 mock 侧在途的汇总/明细/详情请求全部落地（S7/S8 快照前用） */
async function waitAsyncTaskIdle(timeoutMs = 20000) {
  const t0 = Date.now()
  while (asyncTaskInflight > 0 && Date.now() - t0 < timeoutMs) {
    await sleep(100)
  }
  if (asyncTaskInflight > 0) {
    throw new Error(`等待在途 async-task 请求落地超时（仍有 ${asyncTaskInflight} 条）`)
  }
}

/** 侧边栏菜单项 */
const sidebarItem = (text) => page.locator('.el-menu .el-menu-item', { hasText: text }).first()
/** 各端点响应计数（harness 按响应时刻记录 apiCalls） */
const overviewCount = () => h.state.apiCalls.filter((c) => c.url.startsWith('/api/aggregate/async-task/summary')).length
const pageCount = () => h.state.apiCalls.filter((c) => c.url.startsWith('/api/system/async-task/page')).length

try {
  // ================= S0 登录 + 总览汇总表 + 下钻切换服务 =================
  await step('S0', '登录 + 菜单 → 汇总表三段（两 200 计数 + 7002「不可用」）+ 总计=200 段求和且标注 + 默认下钻 /system → 点行切 /bpmn（演示按钮禁用）→ 点 7002 行不切换 → 点回 /system', async () => {
    const lr = await login(page, 'admin', 'admin123')
    assert(lr.ok, `admin 登录应成功（route mock 链）: ${lr.msg || ''}`)
    await page.locator('.sidebar-menu').waitFor({ state: 'visible', timeout: 10000 })
    const menuTexts = await page.evaluate(() => Array.from(document.querySelectorAll('.el-menu .el-menu-item, .el-menu .el-sub-menu__title')).map((el) => (el.textContent || '').trim()).filter(Boolean))
    assert(menuTexts.includes('任务中心'), `侧边栏应含顶级目录「任务中心」（mock user-nav 菜单 40），实际 ${JSON.stringify(menuTexts)}`)
    assert(menuTexts.includes('异步任务'), `侧边栏应含「异步任务」（mock user-nav 菜单 401），实际 ${JSON.stringify(menuTexts)}`)
    await shot(page, 'tc-s0-menu.png')
    // 菜单点击导航（el-menu router 模式）；导航前注册等待：聚合总览 + 默认下钻首页两条请求都要落定
    const ovP = waitOverview()
    const sysP = waitPageCall('/system')
    await page.locator('.el-menu .el-menu-item', { hasText: '异步任务' }).first().click()
    await page.waitForURL(`**${PAGE_PATH}`, { timeout: 10000 })
    const ov = (await (await ovP).json()).data
    await sysP
    await waitTableIdle(page)
    await sleep(500)
    assertEq(new URL(page.url()).pathname, PAGE_PATH, '应停留在异步任务页')
    const crumbs = (await h.breadcrumbTexts(page)).join('>')
    assert(crumbs.includes('异步任务'), `面包屑应含异步任务，实际 "${crumbs}"`)

    // ---- 汇总表：页头文案 + 表头 7 列 + 三段三行 ----
    const cardTitle = (await page.locator('.el-card__header').first().innerText()).replace(/\s+/g, ' ')
    assert(cardTitle.includes('异步任务总览'), `页头文案应为「异步任务总览」，实际 "${cardTitle}"`)
    const sumHeaders = await page.evaluate(() => Array.from(document.querySelectorAll('.summary-table .el-table__header th .cell')).map((el) => (el.textContent || '').trim()).filter(Boolean))
    for (const hd of SUMMARY_HEADERS) assert(sumHeaders.includes(hd), `汇总表表头缺列「${hd}」，实际 ${JSON.stringify(sumHeaders)}`)
    const sumRows = page.locator('.summary-table .el-table__body .el-table__row')
    assertEq(await sumRows.count(), 3, '汇总表应 3 行（两段 200 + 一段 7002）')
    // cloud-system 段：七列逐格 = service + 六计数
    const sysCells = await rowCells(summaryRow('cloud-system'))
    assertEq(JSON.stringify(sysCells), JSON.stringify(['cloud-system', '2', '1', '138', '12', '3', '156']), 'cloud-system 行应逐列渲染段计数')
    // cloud-bpmn 段：全终态计数
    const bpmnCells = await rowCells(summaryRow('cloud-bpmn'))
    assertEq(JSON.stringify(bpmnCells), JSON.stringify(['cloud-bpmn', '0', '0', '2', '0', '0', '2']), 'cloud-bpmn 行应逐列渲染段计数')
    // 7002 段：服务名照显示，计数列合并为一个「不可用」tag + 段 msg（被合并的列不渲染单元格）
    const ragCells = await rowCells(summaryRow('cloud-base-rag'))
    assertEq(ragCells.length, 2, `7002 段行应只有服务名 + 合并单元格两格，实际 ${ragCells.length} 格`)
    assert(ragCells[1].includes('不可用'), `7002 段应显示「不可用」，实际 "${ragCells[1]}"`)
    assert(ragCells[1].includes('cloud-base-rag 服务不可用'), `7002 段应透出段 msg，实际 "${ragCells[1]}"`)
    assertEq((await summaryRow('cloud-base-rag').locator('.el-tag').innerText()).trim(), '不可用', '7002 段状态 tag 文案应为「不可用」')
    assert(((await summaryRow('cloud-base-rag').locator('.el-tag').getAttribute('class')) || '').includes('el-tag--danger'), '7002 段 tag 应为 danger 色')
    // 总计行 = 两 200 段逐列求和（≠ 任一单段），且因有 7002 段标注「部分服务不可用」
    const footer = await summaryFooterTexts()
    assertEq(JSON.stringify(footer), JSON.stringify(['总计（部分服务不可用）', '2', '1', '140', '12', '3', '158']), `总计行应 = 200 段求和且标注部分不可用，实际 ${JSON.stringify(footer)}`)
    // 默认下钻第一个 200 段：高亮 + 下拉显示 + 首次明细请求前缀 = /system（由段 gatewayPath 拼）
    assertEq(await page.locator('.summary-table .current-row').count(), 1, '应有且只有一行高亮（默认选中）')
    assert((await page.locator('.summary-table .current-row').innerText()).includes('cloud-system'), '默认高亮应为第一个 200 段 cloud-system')
    assert((await serviceSelect().innerText()).includes('cloud-system'), '服务下拉默认应显示 cloud-system')
    assertEq(await demoButton().isEnabled(), true, '下钻 cloud-system 时「提交演示任务」应可用')
    assertEq(await page.locator('.detail-table .el-table__row').count(), 6, '默认下钻 cloud-system 明细应 6 行')
    await shot(page, 'tc-s0-overview.png')

    // ---- 点行切到 cloud-bpmn：明细请求前缀随之变 /bpmn ----
    const bpmnP = waitPageCall('/bpmn')
    await summaryRow('cloud-bpmn').click()
    await bpmnP
    await waitTableIdle(page)
    await sleep(500)
    assert((await serviceSelect().innerText()).includes('cloud-bpmn'), '点行后服务下拉应显示 cloud-bpmn')
    assert((await page.locator('.summary-table .current-row').innerText()).includes('cloud-bpmn'), '高亮应跟到 cloud-bpmn 行')
    assertEq(await page.locator('.detail-table .el-table__row').count(), 2, 'cloud-bpmn 明细应 2 行（mock 分表）')
    const bpmnRowCells = await rowCells(rowOf('9002000000000001'))
    assertEq(bpmnRowCells[CELL_SOURCE], 'cloud-bpmn', 'cloud-bpmn 明细行来源应为 cloud-bpmn（数据确实来自该服务）')
    // 演示提交只属于 cloud-system：其它服务下按钮禁用 + title 提示
    assertEq(await demoButton().isDisabled(), true, '下钻非 cloud-system 时「提交演示任务」应禁用')
    const demoTitle = await demoButton().getAttribute('title')
    assert(demoTitle && demoTitle.includes('cloud-system'), `禁用时 title 应说明需选中 cloud-system，实际 "${demoTitle}"`)
    await shot(page, 'tc-s0b-drill-bpmn.png')

    // ---- 点 7002 行：toast 段 msg、不切换、零 /ai/rag 请求、高亮还原 ----
    const callsBefore = pageCalls.length
    const ragBefore = ragCalls.length
    await summaryRow('cloud-base-rag').click()
    const infoToast = await waitToast(page, '暂不可查看', 'info')
    assert(infoToast.includes('cloud-base-rag 服务不可用'), `点击失败段 toast 应含段 msg，实际 "${infoToast}"`)
    await sleep(600)
    assert((await serviceSelect().innerText()).includes('cloud-bpmn'), '点失败段不应切换下钻目标')
    assert((await page.locator('.summary-table .current-row').innerText()).includes('cloud-bpmn'), '点失败段后高亮应还原到真正选中的 cloud-bpmn 行')
    assertEq(pageCalls.length, callsBefore, '点失败段不应触发任何明细请求')
    assertEq(ragBefore, 0, `前端不得请求失败段前缀 /ai/rag，实际 ${JSON.stringify(ragCalls)}`)

    // ---- 点回 cloud-system：请求前缀回 /system，演示按钮恢复可用 ----
    const sysP2 = waitPageCall('/system')
    await summaryRow('cloud-system').click()
    await sysP2
    await waitTableIdle(page)
    await sleep(500)
    assert((await serviceSelect().innerText()).includes('cloud-system'), '点回后服务下拉应显示 cloud-system')
    assertEq(await demoButton().isEnabled(), true, '回到 cloud-system 后「提交演示任务」应恢复可用')
    assertEq(await page.locator('.detail-table .el-table__row').count(), 6, '点回 cloud-system 明细应恢复 6 行')
  })

  // ================= S0c 无权限态（mock 全 7001）：刷新后三行「无权限」+ 下钻区空态 =================
  await step('S0c', '无权限态（mock 全 7001）：三行「无权限」tag + 总计全 0 且标注 + 下钻区空态文案 + 零明细请求 + 演示按钮禁用；切回正常态自动落回 cloud-system', async () => {
    ovMode = 'noPerm'
    const ovP = waitOverview()
    const callsBefore = pageCalls.length
    await page.getByRole('button', { name: '刷新' }).click()
    const ov = (await (await ovP).json()).data
    assertEq(ov.services[0].status, 7001, 'mock 应返回 7001 段')
    await waitTableIdle(page)
    await sleep(600)
    for (const svc of ['cloud-system', 'cloud-bpmn', 'cloud-base-rag']) {
      const cells = await rowCells(summaryRow(svc))
      assertEq(cells.length, 2, `7001 段 ${svc} 行应只有服务名 + 合并单元格两格，实际 ${cells.length} 格`)
      assert(cells[1].includes('无权限'), `7001 段 ${svc} 应显示「无权限」，实际 "${cells[1]}"`)
    }
    assertEq((await summaryRow('cloud-system').locator('.el-tag').innerText()).trim(), '无权限', '7001 段状态 tag 文案应为「无权限」')
    const footer = await summaryFooterTexts()
    assertEq(JSON.stringify(footer), JSON.stringify(['总计（部分服务不可用）', '0', '0', '0', '0', '0', '0']), `全 7001 时总计应全 0 且标注，实际 ${JSON.stringify(footer)}`)
    // 下钻区：无可下钻服务 → 空态文案、下拉回占位、无高亮、演示按钮禁用、零明细请求
    const emptyText = (await page.locator('.detail-table .el-table__empty-text').innerText()).trim()
    assert(emptyText.includes('没有可查看的服务'), `无服务可看时空态应说明原因，实际 "${emptyText}"`)
    assert((await serviceSelect().innerText()).includes('选择服务'), `无服务可选时下拉应回占位「选择服务」，实际 "${(await serviceSelect().innerText()).trim()}"`)
    assertEq(await page.locator('.summary-table .current-row').count(), 0, '无服务可选时汇总表不应残留高亮')
    assertEq(await demoButton().isDisabled(), true, '无服务可选时「提交演示任务」应禁用')
    assertEq(pageCalls.length, callsBefore, '刷新后无可下钻段，不应再请求明细')
    assertEq(await page.locator('.el-message--error').count(), 0, '段级失败不应出现错误 toast（整体 code=200）')
    await shot(page, 'tc-s0c-no-perm.png')
    // 切回正常态刷新：自动落回第一个 200 段（cloud-system）并重拉明细
    ovMode = 'ok'
    const ovP2 = waitOverview()
    const sysP = waitPageCall('/system')
    await page.getByRole('button', { name: '刷新' }).click()
    await ovP2
    await sysP
    await waitTableIdle(page)
    await sleep(500)
    assert((await serviceSelect().innerText()).includes('cloud-system'), '恢复后应自动落回第一个 200 段 cloud-system')
    assertEq(await demoButton().isEnabled(), true, '恢复后「提交演示任务」应恢复可用')
    assertEq(await page.locator('.detail-table .el-table__row').count(), 6, '恢复后明细应重拉 cloud-system 6 行')
  })

  // ================= S1 明细渲染（五状态行 + 进度列 + 表头 + 分页） =================
  await step('S1', '明细（cloud-system）：五状态行 + 进度列（仅执行中 el-progress）+ 失败行 title + 表头 9 列 + 分页 total', async () => {
    // 表头 9 列（明细表收窄——页内还有汇总表）
    const headers = await page.evaluate(() => Array.from(document.querySelectorAll('.detail-table .el-table__header th .cell')).map((el) => el.textContent.trim()).filter(Boolean))
    for (const hd of HEADERS) assert(headers.includes(hd), `表头缺列「${hd}」，实际 ${JSON.stringify(headers)}`)
    assertEq(await page.locator('.detail-table .el-table__row').count(), 6, '初始应 6 行（五状态全覆盖，执行中两行）')
    assertEq(await rowTagText('9001000000000001'), '执行中', '9001…01 行应为「执行中」')
    assertEq(await rowTagText('9001000000000003'), '排队', '9001…03 行应为「排队」')
    assertEq(await rowTagText('9001000000000004'), '成功', '9001…04 行应为「成功」')
    assertEq(await rowTagText('9001000000000005'), '失败', '9001…05 行应为「失败」')
    assertEq(await rowTagText('9001000000000006'), '已取消', '9001…06 行应为「已取消」')
    // 进度列形态：执行中行渲染 el-progress（+阶段文本），成功终态行纯文本 100%、无进度条
    assertEq(await rowOf('9001000000000002').locator('.el-progress').count(), 1, '执行中行（9001…02）应渲染 el-progress')
    const runningProgress = (await rowOf('9001000000000002').locator('td').nth(CELL_PROGRESS).innerText()).trim()
    assert(runningProgress.includes('45%') && runningProgress.includes('批处理中'), `执行中行进度列应含 45% 与阶段文本，实际 "${runningProgress.replace(/\n/g, '|')}"`)
    const successProgress = (await rowOf('9001000000000004').locator('td').nth(CELL_PROGRESS).innerText()).trim()
    assertEq(successProgress, '100%', '成功终态行进度列应为纯文本 100%')
    assertEq(await rowOf('9001000000000004').locator('.el-progress').count(), 0, '终态行不应渲染 el-progress')
    // 失败行 error_msg 悬浮（原生 title 属性——列表面的失败原因审计线索）
    const failedTitle = await rowOf('9001000000000005').locator(`td:nth-child(${CELL_STATUS + 1}) span[title]`).first().getAttribute('title')
    assert(failedTitle && failedTitle.includes('模拟失败'), `失败行状态列 title 应含 error_msg，实际 "${failedTitle}"`)
    // 提交人/来源列
    const queuedCells = await rowCells(rowOf('9001000000000003'))
    assertEq(queuedCells[5], 'admin', '提交人列应为 admin')
    assertEq(queuedCells[CELL_SOURCE], 'cloud-system', '来源列应为 cloud-system')
    assert((await page.locator('.el-pagination__total').innerText()).includes('6'), '分页 total 应为 6')
    await shot(page, 'tc-s1-list.png')
  })

  // ================= S2 提交演示任务（默认参数） =================
  await step('S2', '提交演示任务（弹窗默认参数）→ mock 200 → toast → 排队新行出现（6→7 行）+ 请求端点固定 /system/task-demo/submit', async () => {
    await demoButton().click()
    const dlg = page.locator('.el-dialog', { hasText: '提交演示任务' }).last()
    await dlg.waitFor({ state: 'visible', timeout: 8000 })
    await shot(page, 'tc-s2-dialog.png')
    // 默认参数直接提交（total=100 / failPercent=0 是契约 §7 默认值）
    await dlg.getByRole('button', { name: '提交', exact: true }).click()
    await waitToast(page, '任务已提交', 'success')
    await waitDialogGone(page, '提交演示任务')
    await waitTableIdle(page)
    await sleep(500)
    assertEq(await page.locator('.detail-table .el-table__row').count(), 7, '提交后应 7 行（+1 排队行）')
    const demoRow = rowOf('9001000000000100')
    assert(await demoRow.count() > 0, '新提交任务行（taskId 9001000000000100）应出现')
    assertEq(await rowTagText('9001000000000100'), '排队', '新任务行应为「排队」')
    assert((await page.locator('.el-pagination__total').innerText()).includes('7'), '分页 total 应为 7')
    const submitCalls = h.state.apiCalls.filter((c) => c.url === '/api/system/task-demo/submit' && c.method === 'POST')
    assertEq(submitCalls.length, 1, `演示提交应打到固定端点 /system/task-demo/submit，实际 ${JSON.stringify(submitCalls)}`)
    await shot(page, 'tc-s2-submitted.png')
  })

  // ================= S3 进度轮询（2s 驱动 tick 30→70→100，状态 1→2） =================
  await step('S3', '进度轮询：mock 30%→70%→100%、状态 执行中→成功 → 行内进度与状态 tag 流转', async () => {
    // armed 前 tick 恒 0（30% 执行中）——先固化起点
    assertEq(await rowTagText(POLL_TASK_ID), '执行中', '轮询演示行起点应为「执行中」')
    const startProgress = (await rowOf(POLL_TASK_ID).locator('td').nth(CELL_PROGRESS).innerText()).trim()
    assert(startProgress.includes('30%'), `轮询演示行起点进度应为 30%，实际 "${startProgress.replace(/\n/g, '|')}"`)
    pollArmed = true
    // 2s 轮询驱动：等待 70%（执行中）→ 100%（成功）
    const midProgress = await waitRowProgress(POLL_TASK_ID, '70%')
    assert(midProgress.includes('70%'), `中间态应见 70%，实际 "${midProgress.replace(/\n/g, '|')}"`)
    assertEq(await rowTagText(POLL_TASK_ID), '执行中', '70% 时状态应仍「执行中」')
    await shot(page, 'tc-s3-progress-70.png')
    await waitRowProgress(POLL_TASK_ID, '100%')
    assertEq(await rowTagText(POLL_TASK_ID), '成功', '进度到 100% 后状态 tag 应转「成功」')
    assertEq(await rowOf(POLL_TASK_ID).locator('.el-progress').count(), 0, '转终态后进度条应让位纯文本')
    await shot(page, 'tc-s3-terminal.png')
  })

  // ================= S4 取消两态（排队立即 / 执行中协作式） =================
  await step('S4', '取消两态：排队行 → 「取消立即生效」→ 已取消+按钮消失；执行中行 → 确认文案含「下一检查点」→ 状态仍执行中', async () => {
    const box = page.locator('.el-message-box')
    // a. 排队行取消（立即生效语义）
    await rowOf('9001000000000003').getByRole('button', { name: '取消', exact: true }).click()
    await box.waitFor({ state: 'visible', timeout: 8000 })
    const queuedBoxText = await box.innerText()
    assert(queuedBoxText.includes('取消立即生效'), `排队行确认框应明示立即生效语义，实际 "${queuedBoxText.replace(/\n/g, '|')}"`)
    await box.getByRole('button', { name: '确定' }).click()
    await waitToast(page, '已取消', 'success')
    await waitTableIdle(page)
    await sleep(500)
    assertEq(await rowTagText('9001000000000003'), '已取消', '排队行取消后应转「已取消」')
    assertEq(await rowOf('9001000000000003').getByRole('button', { name: '取消', exact: true }).count(), 0, '已取消行不应再有取消按钮')
    const cancelCalls = h.state.apiCalls.filter((c) => c.url === '/api/system/async-task/9001000000000003/cancel' && c.method === 'POST')
    assertEq(cancelCalls.length, 1, `取消请求应打 /system/async-task/{id}/cancel，实际 ${JSON.stringify(cancelCalls)}`)

    // b. 执行中行取消（协作式——契约 §4 非瞬时语义文案）
    await rowOf('9001000000000002').getByRole('button', { name: '取消', exact: true }).click()
    await box.waitFor({ state: 'visible', timeout: 8000 })
    const runningBoxText = await box.innerText()
    assert(runningBoxText.includes('将在任务下一检查点生效'), `执行中行确认框必须明示契约 §4 协作式语义文案，实际 "${runningBoxText.replace(/\n/g, '|')}"`)
    await shot(page, 'tc-s4-cancel-confirm.png')
    await box.getByRole('button', { name: '确定' }).click()
    const toast = await waitToast(page, '已请求取消', 'success')
    assert(toast.includes('下一检查点'), `执行中取消 toast 应含检查点语义，实际 "${toast}"`)
    await waitTableIdle(page)
    await sleep(500)
    assertEq(await rowTagText('9001000000000002'), '执行中', '执行中取消请求后状态应仍「执行中」（检查点生效前不变）')
    await shot(page, 'tc-s4-after.png')
  })

  // ================= S5 重试（失败行）+ 成功行按钮显隐 =================
  await step('S5', '重试：失败行 → toast → 状态回排队 + errorMsg 清空 + retryCount+1；成功行无重试/取消按钮', async () => {
    // a. 失败行重试
    const beforeCells = await rowCells(rowOf('9001000000000005'))
    assertEq(beforeCells[CELL_RETRY], '2/3', '重试前 retryCount 应为 2/3')
    await rowOf('9001000000000005').getByRole('button', { name: '重试', exact: true }).click()
    const box = page.locator('.el-message-box')
    await box.waitFor({ state: 'visible', timeout: 8000 })
    await box.getByRole('button', { name: '确定' }).click()
    await waitToast(page, '已重新排队', 'success')
    await waitTableIdle(page)
    await sleep(500)
    assertEq(await rowTagText('9001000000000005'), '排队', '重试后状态应回「排队」')
    const afterCells = await rowCells(rowOf('9001000000000005'))
    assertEq(afterCells[CELL_RETRY], '3/3', '重试后 retryCount 应 +1 至 3/3')
    const failedTitle = await rowOf('9001000000000005').locator(`td:nth-child(${CELL_STATUS + 1}) span[title]`).count()
    assertEq(failedTitle, 0, '重试后 errorMsg 已清空，状态列 title 属性应消失')
    const retryCalls = h.state.apiCalls.filter((c) => c.url === '/api/system/async-task/9001000000000005/retry' && c.method === 'POST')
    assertEq(retryCalls.length, 1, `重试请求应打 /system/async-task/{id}/retry，实际 ${JSON.stringify(retryCalls)}`)
    // b. 成功行按钮显隐（6005 的 UI 面防线——终态行不给动作入口）
    assertEq(await rowOf('9001000000000004').getByRole('button', { name: '重试', exact: true }).count(), 0, '成功行不应有重试按钮')
    assertEq(await rowOf('9001000000000004').getByRole('button', { name: '取消', exact: true }).count(), 0, '成功行不应有取消按钮')
    await shot(page, 'tc-s5-after-retry.png')
  })

  // ================= S6 详情弹窗（字段回显 + JSON pre + 按钮口径 + 请求前缀） =================
  await step('S6', '详情弹窗：全字段回显 + params/result JSON 格式化 pre + 动作按钮显隐同列表口径 + 详情请求走 /system/async-task/{id}', async () => {
    // a. 成功行详情：params/result JSON 展示 + 终态无动作按钮
    const detailP = page.waitForResponse((r) => new URL(r.url()).pathname === '/api/system/async-task/9001000000000004', { timeout: 8000 })
    await rowOf('9001000000000004').getByRole('button', { name: '详情', exact: true }).click()
    await detailP
    let dlg = page.locator('.el-dialog', { hasText: '任务详情' }).last()
    await dlg.waitFor({ state: 'visible', timeout: 8000 })
    await sleep(400)
    let text = await dlg.innerText()
    for (const expect of ['9001000000000004', 'demo-batch', '成功', '100%', 'admin', 'cloud-system', '600 秒', '"total": 100', '"failPercent": 0', '"processed": 100']) {
      assert(text.includes(expect), `成功行详情应含「${expect}」，实际 "${text.replace(/\n/g, '|').slice(0, 400)}"`)
    }
    assertEq(await dlg.locator('pre').count(), 2, 'params/result 应各一个 pre 展示位')
    assertEq(await dlg.getByRole('button', { name: '取消任务' }).count(), 0, '终态详情不应有取消按钮')
    assertEq(await dlg.getByRole('button', { name: '重试任务' }).count(), 0, '终态详情不应有重试按钮')
    await shot(page, 'tc-s6-detail-success.png')
    // exact 防子串撞弹窗头部关闭钮（aria-label「关闭此对话框」——getByRole name 默认子串匹配）
    await dlg.getByRole('button', { name: '关闭', exact: true }).click()
    await waitDialogGone(page, '任务详情')

    // b. 执行中行详情：取消任务按钮在场（显隐同列表口径）
    await rowOf('9001000000000002').getByRole('button', { name: '详情', exact: true }).click()
    await dlg.waitFor({ state: 'visible', timeout: 8000 })
    await sleep(400)
    text = await dlg.innerText()
    assert(text.includes('task-host:9202'), `执行中详情应回显执行器标识，实际 "${text.replace(/\n/g, '|').slice(0, 400)}"`)
    assertEq(await dlg.getByRole('button', { name: '取消任务' }).count(), 1, '执行中详情应有取消任务按钮')
    await shot(page, 'tc-s6-detail-running.png')
    await dlg.getByRole('button', { name: '关闭', exact: true }).click()
    await waitDialogGone(page, '任务详情')
  })

  // ================= S7 定时器不泄漏：失活后迟到响应不重启轮询；回页恢复且不重复 =================
  await step('S7', '切走页面时在途请求迟到：汇总/明细响应在失活后落地也不得重启轮询（13s 零 async-task 请求）；切回后轮询恢复且只有一份（2s 节奏）', async () => {
    // 让汇总与明细响应各延迟 4s：点「刷新」后立刻切到工作台，两条响应都在页面失活之后才落地
    //（刷新链路 = 汇总响应 → 下钻目标未变 → 再发明细请求，所以两条响应先后迟到，分别走到两个 sync*Polling）
    slowAsyncTask = true
    const lateOverview = waitOverview(20000)
    const latePage = waitPageCall('/system', 20000)
    await page.getByRole('button', { name: '刷新' }).click()
    await sidebarItem('工作台').click()
    await page.waitForURL('**/dashboard', { timeout: 10000 })
    await lateOverview
    await latePage
    // 失活前恰已发出的 2s 轮询请求也会被 4s 延迟拖到失活后落地，latePage 等到的可能是它而非刷新链路那条——
    // 刷新链路的明细请求在汇总响应后立即发出，先给它发出时间，再等全部在途请求落地后才能拍快照
    await sleep(500)
    await waitAsyncTaskIdle()
    slowAsyncTask = false
    assertEq(await page.locator('.detail-table').count(), 0, '切到工作台后任务页应已失活（明细表不在 DOM）')
    // 两条迟到响应都已落地：此后失活期间不得再有任何 async-task 请求——泄露的 2s/10s 定时器 13s 内必然暴露
    const ov0 = overviewCount()
    const pg0 = pageCount()
    await sleep(13000)
    assertEq(overviewCount() - ov0, 0, `失活期间迟到的汇总响应不得重启 10s 轮询（13s 内新增 ${overviewCount() - ov0} 次）`)
    assertEq(pageCount() - pg0, 0, `失活期间迟到的明细响应不得重启 2s 轮询（13s 内新增 ${pageCount() - pg0} 次）`)
    await shot(page, 'tc-s7-away-dashboard.png')
    // 切回：页面置回活跃后静默重拉汇总并恢复明细轮询——只应有一份 2s 定时器（7s 内 2~4 次）；汇总 10s 定时器尚未到点
    const backOv = waitOverview(15000)
    await sidebarItem('异步任务').click()
    await page.waitForURL(`**${PAGE_PATH}`, { timeout: 10000 })
    await backOv
    await waitTableIdle(page)
    assertEq(await page.locator('.detail-table .el-table__row').count(), 7, '回页后明细表应恢复 7 行')
    const ov1 = overviewCount()
    const pg1 = pageCount()
    await sleep(7000)
    const pgDelta = pageCount() - pg1
    const ovDelta = overviewCount() - ov1
    assert(pgDelta >= 2 && pgDelta <= 4, `回页后明细 2s 轮询应恢复且只有一份（7s 内 2~4 次），实际 ${pgDelta} 次`)
    assert(ovDelta <= 1, `回页后汇总 10s 轮询不应重复（7s 内至多 1 次），实际 ${ovDelta} 次`)
    await shot(page, 'tc-s7-back.png')
  })

  // ================= S8 详情弹窗轮询随页面活跃停起 =================
  await step('S8', '详情弹窗开着（执行中任务）切走页面：弹窗轮询立即停、迟到的详情响应不重启（13s 零详情请求）；切回后弹窗轮询恢复；关闭弹窗后不再有详情请求', async () => {
    const DETAIL_PATH = '/api/system/async-task/9001000000000002'
    const isDetail = (r) => new URL(r.url()).pathname === DETAIL_PATH
    const detailCount = () => h.state.apiCalls.filter((c) => c.url.startsWith(DETAIL_PATH)).length
    const dlg = page.locator('.el-dialog', { hasText: '任务详情' }).last()
    // a. 打开执行中任务详情：先确认弹窗 2s 轮询确实在跑（否则后面「后台零请求」是空断言）
    const firstDetail = page.waitForResponse(isDetail, { timeout: 8000 })
    await rowOf('9001000000000002').getByRole('button', { name: '详情', exact: true }).click()
    await firstDetail
    await dlg.waitFor({ state: 'visible', timeout: 8000 })
    const d0 = detailCount()
    await sleep(4500)
    assert(detailCount() - d0 >= 1, `弹窗打开且任务执行中时应每 2s 拉详情（4.5s 内 ≥1 次），实际 ${detailCount() - d0} 次`)
    // b. 切走页面：模态遮罩挡住侧边栏，浏览器后退是弹窗开着时离开页面的真实途径；响应延迟 4s 制造
    //    「失活后才落地」的迟到详情响应——等下一次弹窗轮询发出后再后退，再等全部在途请求落地后拍快照
    slowAsyncTask = true
    await page.waitForRequest(isDetail, { timeout: 10000 })
    const lateDetail = page.waitForResponse(isDetail, { timeout: 20000 })
    const navStartAt = Date.now()
    await page.goBack()
    await page.waitForURL('**/dashboard', { timeout: 10000 })
    await lateDetail
    await sleep(500)
    await waitAsyncTaskIdle()
    slowAsyncTask = false
    // 失活后不得再「发出」详情请求：失活前已发出的迟到响应允许落地，但发出时刻晚于后退发动（留 300ms 给失活钩子落地）即泄漏
    const sentAfterLeave = detailSentAt.filter((t) => t > navStartAt + 300).length
    assertEq(sentAfterLeave, 0, `切走页面后弹窗不得再发出详情请求，实际发出 ${sentAfterLeave} 次`)
    assertEq(await dlg.isVisible(), false, '切走页面后详情弹窗不应仍显示')
    const d1 = detailCount()
    const pg1 = pageCount()
    const ov1 = overviewCount()
    await sleep(13000)
    assertEq(detailCount() - d1, 0, `失活期间弹窗轮询必须停、迟到响应不得重启（13s 内新增 ${detailCount() - d1} 次详情请求）`)
    assertEq(pageCount() - pg1, 0, `失活期间明细轮询不得重启（13s 内新增 ${pageCount() - pg1} 次）`)
    assertEq(overviewCount() - ov1, 0, `失活期间汇总轮询不得重启（13s 内新增 ${overviewCount() - ov1} 次）`)
    await shot(page, 'tc-s8-away-dialog-open.png')
    // c. 切回：弹窗仍开着 → 页面活跃变真 → 弹窗轮询恢复（2s 内一次详情请求）
    const backDetail = page.waitForResponse(isDetail, { timeout: 10000 })
    await sidebarItem('异步任务').click()
    await page.waitForURL(`**${PAGE_PATH}`, { timeout: 10000 })
    await backDetail
    assert(await dlg.isVisible(), '切回页面后详情弹窗应仍打开')
    // d. 关闭弹窗：等在途请求落地后不应再有详情请求
    await dlg.getByRole('button', { name: '关闭', exact: true }).click()
    await waitDialogGone(page, '任务详情')
    await sleep(500)
    await waitAsyncTaskIdle()
    const d2 = detailCount()
    await sleep(3500)
    assertEq(detailCount() - d2, 0, `关闭弹窗后不应再有详情请求，实际新增 ${detailCount() - d2} 次`)
  })

  // ================= 证据核验 =================
  await step('S-VERIFY', '证据核验：无 console error / pageerror / >=400 /api / 网络失败；汇总 10s 轮询确有触发', async () => {
    const NOISE_404 = /^Failed to load resource: the server responded with a status of 404/
    // Vite dev 的 HMR 热更新 WebSocket 偶发被拒：本机 dev server 只绑 IPv6 回环（localhost 先解析 ::1），
    // Chrome 对 ws://localhost 的地址族回退有时好有时坏——页面代码不使用 WebSocket，HTTP 有回退故页面照常。
    // 只按 Vite HMR 的 ws URL 形态滤除，其它 console error 照常判失败
    const NOISE_VITE_HMR_WS = /WebSocket connection to 'ws:\/\/localhost:\d+\/\?token=[^']*' failed: /
    const hmrNoise = h.state.consoleErrors.filter((e) => NOISE_VITE_HMR_WS.test(e.text)).length
    if (hmrNoise > 0) log(`  [verify] 已滤除 Vite HMR WebSocket 环境噪音 ${hmrNoise} 条（dev server 仅绑 ::1 所致，见上方注释）`)
    const realConsole = h.state.consoleErrors.filter((e) => !NOISE_404.test(e.text) && !NOISE_VITE_HMR_WS.test(e.text))
    assertEq(realConsole.length, 0, `不应有 console error（favicon 404 噪音除外），实际 ${JSON.stringify(realConsole)}`)
    assertEq(h.state.pageErrors.length, 0, `不应有未捕获异常，实际 ${JSON.stringify(h.state.pageErrors)}`)
    assertEq(h.state.badResponses.length, 0, `不应有 >=400 的 /api 响应（route mock 恒 200），实际 ${JSON.stringify(h.state.badResponses)}`)
    assertEq(h.state.requestFailures.length, 0, `不应有网络层失败，实际 ${JSON.stringify(h.state.requestFailures)}`)
    // 有排队/执行中任务（mock 总计 queued 2 + running 1）时汇总每 10s 静默刷新：整轮场景远超 10s，至少应再拉一次
    const summaryCalls = h.state.apiCalls.filter((c) => c.url === '/api/aggregate/async-task/summary' && c.method === 'GET')
    assert(summaryCalls.length >= 2, `汇总 10s 轮询应至少触发一次（首拉 + 轮询 ≥ 2），实际 ${summaryCalls.length} 次`)
    assertEq(ragCalls.length, 0, `全程不得请求失败段前缀 /ai/rag，实际 ${JSON.stringify(ragCalls)}`)
  })
} finally {
  h.summary({
    extras: [
      '测试数据: 全部在 route mock 内存态（tasks/bpmnTasks 两表状态机流转 + 总览 ovMode 两态开关），零真实后端写；admin 只登录不改',
      'mock 面: page.route(**/api/**)——登录链(sso/system user-nav+me+logout) + 工作台空态 + 铃铛 summary + /aggregate/async-task/summary（两态）+ /system/async-task/page|{id}|cancel|retry + /bpmn/async-task/page + /system/task-demo/submit；后端 gateway/cloud-aggregate 未启动亦可跑（联调归主控集成段）',
      '断言口径: 契约 §8 段三态（200 计数/7001 无权限/7002 不可用，失败段合并单元格 + 总计只求 200 段 + 部分不可用标注）/§2 五状态行/§3 详情全字段/§4 取消两态（执行中确认框必含「将在任务下一检查点生效」）/§5 重试回排队/§7 演示提交固定端点 + 仅 cloud-system 可提交/§10 仅执行中行 el-progress + 2s 轮询驱动 tick 流转；明细请求前缀由段 gatewayPath 拼（点行切服务断言 /system ↔ /bpmn）',
      '注记: 6004/6005/6006 toast 分支不在 UI 面——按钮显隐已把不可达态挡在 UI 外（业务码 toast 由拦截器结构保证）；明细轮询停止分支（全终态停轮询）由切到 cloud-bpmn（全终态两行）间接覆盖但未单独计时断言，归真后端回归',
      '定时器泄漏回归: S7——失活后迟到的汇总/明细响应不得重启轮询（此后 13s 零 async-task 请求）；回页恢复且单份（明细 2s 节奏 7s 内 2~4 次）；S8——详情弹窗轮询随页面活跃停起（弹窗开着后退切走：13s 零详情请求；切回恢复；关闭即停）',
      '判定口径: 本脚本退出码不可信，只认上方场景结果的 FAIL 行计数 = 0',
    ],
  })
  await browser.close()
}
