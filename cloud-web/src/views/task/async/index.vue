<script setup lang="ts">
/**
 * 异步任务总览页（契约 2026-12-03-async-task-component-api §2-§8、§10，菜单种子 401 /task/async）
 * 任务引擎是内嵌到各业务服务的组件，每个服务在自己的网关前缀下提供 /async-task/**；
 * 本页按多服务设计——上块汇总表看全局，选中服务后下钻看明细：
 * - 汇总表：GET /aggregate/async-task/summary（登录即可）每服务一段（status/msg/data + gatewayPath）。
 *   段 200 渲染计数；段 7001/7002 服务名照显示、计数列合并为一个状态 tag（「无权限 / 不可用」+ 段 msg）；
 *   总计行取 overview.total（后端只对 200 段求和，有段失败即标注「部分服务不可用」）。
 *   点行或下拉选中服务（失败段不可下钻）；有排队或执行中任务时每 10s 静默刷新，卸载必清
 * - 下钻区：明细请求路径一律由选中段的 gatewayPath 拼（`${gatewayPath}/async-task/page`），不写死前缀；
 *   筛选 status 精确下拉 + taskType / submitBy 文本；服务切换重置分页与筛选并重起轮询；
 *   列 taskId / 类型(+幂等键) / 状态 tag / 进度（仅执行中行渲染 el-progress+阶段文本，其余纯文本——
 *   避免终态行大量进度条占屏）/ 重试次数 / 提交人 / 来源 / 提交时间；存在 status∈{排队,执行中} 行时
 *   2 秒静默刷新，无活动行即停，卸载必清——进度是低频状态流，契约定稿为轮询而非 SSE
 * - 操作：详情 / 取消（仅排队+执行中行，perms task:asyncTask:cancel；执行中为协作式取消，确认文案必须
 *   明示「将在任务下一检查点生效」）/ 重试（仅失败+已取消行，perms task:asyncTask:retry）；行级 loading 防重复点击
 * - 「提交演示任务」端点固定在 cloud-system（契约 §7）：只有下钻到 cloud-system 段才可用，其余段禁用并 title 提示
 * - 6004/6005/6006 等业务错误由拦截器统一 toast 后端 msg，页面 catch 留空
 */
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, reactive, ref, watch } from 'vue'
import type { TableInstance } from 'element-plus'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getAsyncTaskOverview } from '../../../api/aggregate'
import { cancelTask, pageTask, retryTask } from '../../../api/task'
import {
  SECTION_STATUS_DOWNSTREAM_FAILED,
  SECTION_STATUS_FORBIDDEN,
  SECTION_STATUS_OK,
  TASK_STATUS_CANCELED,
  TASK_STATUS_FAILED,
  TASK_STATUS_MAP,
  TASK_STATUS_QUEUED,
  TASK_STATUS_RUNNING,
  TASK_STATUS_TAG,
  type AsyncTaskOverviewVo,
  type AsyncTaskPageQuery,
  type AsyncTaskSectionVo,
  type AsyncTaskVo,
} from '../../../types/api'
import TaskDetailDialog from './components/TaskDetailDialog.vue'
import DemoSubmitDialog from './components/DemoSubmitDialog.vue'

/** 组件名必须显式固定 = route.name（pathToRouteName('/task/async')='TaskAsync'）：
 * script setup 推断名取文件名（全为 index），keep-alive include 按组件名匹配会失效 */
defineOptions({ name: 'TaskAsync' })

/** EP 列插槽 row 固定 DefaultRow，全页断言集中此两处（汇总表段 / 明细表行），模板禁散落裸 as */
function sectionOf(row: unknown): AsyncTaskSectionVo {
  return row as AsyncTaskSectionVo
}

function rowOf(row: unknown): AsyncTaskVo {
  return row as AsyncTaskVo
}

/* ============ 字面量与映射（状态/段状态走常量，禁魔法数与魔法文案） ============ */

/** 活动态集合（契约 §10：轮询只服务未到终态的行） */
const ACTIVE_STATUSES: readonly number[] = [TASK_STATUS_QUEUED, TASK_STATUS_RUNNING]
/** 可取消集合（契约 §4：终态取消得 6004，按钮面先行收敛） */
const CANCELABLE_STATUSES: readonly number[] = [TASK_STATUS_QUEUED, TASK_STATUS_RUNNING]
/** 可重试集合（契约 §5：仅失败/已取消，成功与活动态得 6005） */
const RETRYABLE_STATUSES: readonly number[] = [TASK_STATUS_FAILED, TASK_STATUS_CANCELED]

/** 状态下拉候选（值域固定，文案走 types 常量映射） */
const statusOptions = Object.entries(TASK_STATUS_MAP).map(([value, label]) => ({ value: Number(value), label }))

/** 汇总表计数列（契约 §8 AsyncTaskCountVo 六字段，同时是总计行的取值键）；第 0 列是服务名 */
const COUNT_KEYS = ['queued', 'running', 'success', 'failed', 'canceled', 'total'] as const
type CountKey = (typeof COUNT_KEYS)[number]
const SUMMARY_FIRST_COUNT_COL = 1
const COUNT_LABELS: Record<CountKey, string> = {
  queued: '排队',
  running: '执行中',
  success: '成功',
  failed: '失败',
  canceled: '已取消',
  total: '合计',
}

/** el-table 列 property → 计数键收窄（summary-method 拿到的是字符串 property） */
function isCountKey(value: string | undefined): value is CountKey {
  return value !== undefined && COUNT_KEYS.some((key) => key === value)
}

/** 段失败态文案（契约 §8 转译表）：7001 无权限 / 7002 不可用；其余非 200 码统一按不可用展示 */
const SECTION_STATE_TEXT: Record<number, string> = {
  [SECTION_STATUS_FORBIDDEN]: '无权限',
  [SECTION_STATUS_DOWNSTREAM_FAILED]: '不可用',
}
const SECTION_STATE_UNKNOWN = '不可用'
const SECTION_STATE_TAG: Record<number, 'info' | 'danger'> = {
  [SECTION_STATUS_FORBIDDEN]: 'info',
  [SECTION_STATUS_DOWNSTREAM_FAILED]: 'danger',
}

/** 汇总表总计行首列文案（任一段非 200 时总计只是部分值，明示提醒） */
const SUMMARY_TOTAL_LABEL = '总计'
const SUMMARY_TOTAL_PARTIAL_LABEL = '总计（部分服务不可用）'

/** 演示提交端点 /system/task-demo/submit 固定在 cloud-system（契约 §1/§7）——按段的 service 名判定，不看前缀 */
const DEMO_TASK_SERVICE = 'cloud-system'

/** 下钻区无服务可看时的空态文案（全部段失败/无权限） */
const DETAIL_EMPTY_NO_SERVICE = '没有可查看的服务（全部不可用或无权限）'

const PAGE_SIZE_DEFAULT = 10
/** 明细 2 秒轮询：进度是低频状态流；汇总 10 秒轮询：计数变化更慢 */
const DETAIL_POLL_MS = 2000
const OVERVIEW_POLL_MS = 10000

/* ============ 汇总（聚合总览）：加载、选中服务、条件 10s 刷新 ============ */

const overviewLoading = ref(false)
/** 聚合响应（契约 §8）：null = 尚未拿到；汇总行/总计行/下钻选项全部由它派生 */
const overview = ref<AsyncTaskOverviewVo | null>(null)

/** 下钻目标服务的段（按 service 名匹配）；undefined = 当前没有可下钻的 200 段 */
const selectedService = ref<string>()
const currentSection = computed<AsyncTaskSectionVo | undefined>(() =>
  overview.value?.services.find((section) => section.service === selectedService.value),
)
/** 下钻请求前缀：只取选中段的 gatewayPath（聚合静态配置），前端不写死任何服务前缀 */
const servicePath = computed<string>(() => currentSection.value?.gatewayPath ?? '')

/** 任一段非 200 → 总计只是部分值 */
const hasFailedSection = computed(
  () => (overview.value?.services ?? []).some((section) => section.status !== SECTION_STATUS_OK),
)

/** 服务下拉选项：全部段都列出，失败段禁选并在标签上标明状态（可见但不可下钻） */
const serviceOptions = computed(() =>
  (overview.value?.services ?? []).map((section) => ({
    service: section.service,
    status: section.status,
    label:
      section.status === SECTION_STATUS_OK
        ? section.service
        : `${section.service}（${SECTION_STATE_TEXT[section.status] ?? SECTION_STATE_UNKNOWN}）`,
  })),
)

/** 演示提交只属于 cloud-system：选中其它服务时按钮禁用，title 说明原因 */
const canSubmitDemo = computed(() => currentSection.value?.service === DEMO_TASK_SERVICE)
const demoButtonTitle = computed(() =>
  canSubmitDemo.value ? undefined : `演示任务只能提交到 ${DEMO_TASK_SERVICE}，请先在汇总表选中该服务`,
)

const detailEmptyText = computed(() => (servicePath.value ? undefined : DETAIL_EMPTY_NO_SERVICE))

const summaryTableRef = ref<TableInstance>()

// 全部段失败（无可下钻服务）时清掉汇总表残留高亮：current-row-key 为空时 el-table 不会自动清
// （属性 watch 对空值直接返回），且数据刷新会按键把高亮重新落回旧行——故在刷新落定后显式清
watch(
  currentSection,
  (section) => {
    if (!section) {
      summaryTableRef.value?.setCurrentRow(undefined)
    }
  },
  { flush: 'post' },
)

/**
 * 拉聚合总览。silent=true 供定时刷新与动作后的静默对齐（不落遮罩）；
 * 成功后把下钻目标与最新段状态对齐，目标变了（首次/失选/落到新段）才重拉明细首页。
 * 返回下钻目标是否已重拉（供「刷新」决定要不要单独刷新明细）
 */
async function loadOverview(silent = false): Promise<boolean> {
  if (!silent) {
    overviewLoading.value = true
  }
  try {
    overview.value = await getAsyncTaskOverview()
    const reloaded = reconcileSelection()
    syncOverviewPolling()
    if (reloaded) {
      await loadPage(1)
    }
    return reloaded
  } catch {
    // 拦截器已统一 toast；保持既有汇总与明细
    return false
  } finally {
    if (!silent) {
      overviewLoading.value = false
    }
  }
}

/**
 * 下钻目标与最新汇总对齐：选中段仍是 200 段则不动；否则落到第一个 200 段（没有则清空）。
 * 返回下钻目标是否需要重拉首页（首次进入 / 目标切换 / 落到新段）
 */
function reconcileSelection(): boolean {
  const okSections = (overview.value?.services ?? []).filter((section) => section.status === SECTION_STATUS_OK)
  if (okSections.some((section) => section.service === selectedService.value)) {
    return false
  }
  selectedService.value = okSections[0]?.service
  resetDrillDown()
  return selectedService.value !== undefined
}

/** 该服务是否有可下钻的 200 段（点行与下拉共用口径） */
function isDrillable(service: string): boolean {
  return (
    overview.value?.services.some((section) => section.service === service && section.status === SECTION_STATUS_OK) ??
    false
  )
}

/** 用户点行/下拉切服务：只接受 200 段（失败段在入口处已拦截，此处再兜一层） */
function selectService(service: string): void {
  if (service === selectedService.value || !isDrillable(service)) {
    return
  }
  selectedService.value = service
  resetDrillDown()
  void loadPage(1)
}

function onSummaryRowClick(row: unknown): void {
  const section = sectionOf(row)
  if (section.status === SECTION_STATUS_OK) {
    selectService(section.service)
    return
  }
  // 失败段没有可下钻的数据：不切换目标，toast 段文案，并把 el-table 点上去的高亮还原到真正选中的段
  ElMessage.info(`服务 ${section.service} 暂不可查看：${section.msg}`)
  summaryTableRef.value?.setCurrentRow(currentSection.value)
}

/** 汇总表总计行：服务名列给文案，计数列按 column.property 从 overview.total 取值（后端只对 200 段求和） */
function summaryMethod({ columns }: { columns: { property?: string }[] }): string[] {
  return columns.map((column) => {
    if (!isCountKey(column.property)) {
      return hasFailedSection.value ? SUMMARY_TOTAL_PARTIAL_LABEL : SUMMARY_TOTAL_LABEL
    }
    return String(overview.value?.total[column.property] ?? 0)
  })
}

/**
 * 汇总表列合并：失败段没有计数可展示——从排队列起横跨全部计数列，整行只留一个状态 tag + 段 msg；
 * 被覆盖的列返回 colspan 0（el-table 对 colspan 0 的单元格不渲染）
 */
function summarySpanMethod({ row, columnIndex }: { row: unknown; columnIndex: number }): {
  rowspan: number
  colspan: number
} {
  if (sectionOf(row).status !== SECTION_STATUS_OK && columnIndex >= SUMMARY_FIRST_COUNT_COL) {
    return { rowspan: 1, colspan: columnIndex === SUMMARY_FIRST_COUNT_COL ? COUNT_KEYS.length : 0 }
  }
  return { rowspan: 1, colspan: 1 }
}

/** 手动刷新：汇总与当前页明细一起重拉（汇总落定后若下钻目标已变，明细首页已在 loadOverview 内重拉过） */
async function refreshAll(): Promise<void> {
  const reloaded = await loadOverview()
  if (!reloaded) {
    await loadPage(filter.pageNum, true)
  }
}

/* ============ 汇总 10 秒条件轮询（有排队/执行中任务才轮询，卸载/失活必清） ============ */

/**
 * 页面活跃标志（响应式：详情弹窗也要跟着它停起自己的轮询）：挂载/激活置真，失活/卸载前置假。
 * 两个 sync*Polling 在不活跃时只停不起——切走页面后在途请求的迟到响应仍会走到 sync*Polling，
 * 不设防就会把定时器重新起来，页面在后台持续打接口（卸载后更没有人再停它）
 */
const pageActive = ref(false)

let overviewTimer: ReturnType<typeof setInterval> | undefined

function stopOverviewPolling(): void {
  if (overviewTimer !== undefined) {
    clearInterval(overviewTimer)
    overviewTimer = undefined
  }
}

/** 按总计行启停：仅页面活跃且 queued+running>0 时启动；无活动任务或页面不活跃 → 停止 */
function syncOverviewPolling(): void {
  const counts = overview.value?.total
  const hasActiveTasks = (counts?.queued ?? 0) + (counts?.running ?? 0) > 0
  if (!pageActive.value || !hasActiveTasks) {
    stopOverviewPolling()
    return
  }
  if (overviewTimer === undefined) {
    overviewTimer = setInterval(() => {
      void loadOverview(true)
    }, OVERVIEW_POLL_MS)
  }
}

/* ============ 明细：筛选、加载、2 秒条件轮询 ============ */

const loading = ref(false)
const rows = ref<AsyncTaskVo[]>([])
const total = ref('0')
const filter = reactive({
  pageNum: 1,
  pageSize: PAGE_SIZE_DEFAULT,
  status: undefined as number | undefined,
  taskType: '',
  submitBy: '',
})

/** 明细请求序号：服务切换时在途的旧请求回来后不得覆盖新服务的行/遮罩 */
let pageSeq = 0

function buildQuery(): AsyncTaskPageQuery {
  return {
    pageNum: filter.pageNum,
    pageSize: filter.pageSize,
    status: filter.status,
    taskType: filter.taskType.trim() || undefined,
    submitBy: filter.submitBy.trim() || undefined,
  }
}

/**
 * 加载当前页（请求路径 = 选中段 gatewayPath + /async-task/page）。silent=true 供轮询静默刷新
 * （不落 loading 遮罩——2 秒一次的遮罩闪烁会让表格不可交互）；失败 catch 留空保住既有行
 */
async function loadPage(pageNum: number = filter.pageNum, silent = false): Promise<void> {
  if (!servicePath.value) {
    rows.value = []
    total.value = '0'
    return
  }
  const seq = ++pageSeq
  if (!silent) {
    loading.value = true
  }
  try {
    filter.pageNum = pageNum
    const page = await pageTask(servicePath.value, buildQuery())
    if (seq !== pageSeq) {
      return
    }
    rows.value = page.rows
    total.value = page.total
    syncPolling()
  } catch {
    // 拦截器已统一 toast（6006 等业务码 msg 透出），表格保持现状
  } finally {
    if (!silent && seq === pageSeq) {
      loading.value = false
    }
  }
}

function search(): void {
  void loadPage(1)
}

/** 「重置」只清筛选，不动选中的服务 */
function resetFilter(): void {
  filter.status = undefined
  filter.taskType = ''
  filter.submitBy = ''
  void loadPage(1)
}

/** 服务切换/失选时清空下钻区：停轮询、筛选与分页回初始、清行（防旧服务的行在新请求落定前闪现） */
function resetDrillDown(): void {
  stopPolling()
  filter.pageNum = 1
  filter.pageSize = PAGE_SIZE_DEFAULT
  filter.status = undefined
  filter.taskType = ''
  filter.submitBy = ''
  rows.value = []
  total.value = '0'
}

let pollTimer: ReturnType<typeof setInterval> | undefined

function stopPolling(): void {
  if (pollTimer !== undefined) {
    clearInterval(pollTimer)
    pollTimer = undefined
  }
}

/** 按当前行集启停轮询：仅页面活跃且有 status∈{0,1} 行时启动；无活动行或页面不活跃 → 停止 */
function syncPolling(): void {
  const hasActiveRows = rows.value.some((row) => ACTIVE_STATUSES.includes(row.status))
  if (!pageActive.value || !hasActiveRows) {
    stopPolling()
    return
  }
  if (pollTimer === undefined) {
    pollTimer = setInterval(() => {
      void loadPage(filter.pageNum, true)
    }, DETAIL_POLL_MS)
  }
}

/* ============ 取消 / 重试（行级 loading 防重复点击） ============ */

const actingTaskId = ref<string>()

/** 取消/重试/提交后计数已变：明细重查 + 汇总静默对齐（不等汇总，10s 轮询兜底） */
function reloadAfterAction(): void {
  void loadOverview(true)
}

async function handleCancel(row: AsyncTaskVo): Promise<void> {
  // 执行中是协作式取消：确认文案必须明示非瞬时语义（契约 §4，用户需知生效前状态不变）
  const message =
    row.status === TASK_STATUS_RUNNING
      ? `任务 ${row.taskId} 正在执行中，取消请求将在任务下一检查点生效（生效前状态仍显示执行中）。确定请求取消吗？`
      : `确定取消排队中的任务 ${row.taskId}（${row.taskType}）吗？取消立即生效。`
  const confirmed = await ElMessageBox.confirm(message, '取消确认', { type: 'warning' }).catch(() => false)
  if (!confirmed) {
    return
  }
  actingTaskId.value = row.taskId
  try {
    await cancelTask(servicePath.value, row.taskId)
    ElMessage.success(
      row.status === TASK_STATUS_RUNNING ? '已请求取消，将在任务下一检查点生效' : '已取消',
    )
  } catch {
    // 拦截器已统一 toast（6004 终态不可取消 / 6006 不存在）
  } finally {
    actingTaskId.value = undefined
    await loadPage()
    reloadAfterAction()
  }
}

async function handleRetry(row: AsyncTaskVo): Promise<void> {
  const confirmed = await ElMessageBox.confirm(
    `确定重试任务 ${row.taskId}（${row.taskType}）吗？状态将重置回排队并重新执行（重试次数 +1）。`,
    '重试确认',
    { type: 'warning' },
  ).catch(() => false)
  if (!confirmed) {
    return
  }
  actingTaskId.value = row.taskId
  try {
    await retryTask(servicePath.value, row.taskId)
    ElMessage.success('已重新排队')
  } catch {
    // 拦截器已统一 toast（6005 当前状态不可重试 / 6006 不存在）
  } finally {
    actingTaskId.value = undefined
    await loadPage()
    reloadAfterAction()
  }
}

/* ============ 弹窗：详情 / 提交演示任务 ============ */

const detailVisible = ref(false)
const detailRow = ref<AsyncTaskVo>()

function openDetail(row: AsyncTaskVo): void {
  detailRow.value = row
  detailVisible.value = true
}

/** 弹窗内取消/重试已生效：明细重查对齐真态 + 汇总静默对齐 */
function onDetailChanged(): void {
  void loadPage()
  reloadAfterAction()
}

const demoVisible = ref(false)

/** 演示任务已提交：回首页看新排队行 + 汇总静默对齐 */
function onDemoSubmitted(): void {
  void loadPage(1)
  reloadAfterAction()
}

/* ============ 生命周期：进页拉汇总（明细首页随下钻目标落定自动加载）；两个定时器卸载/失活必清 ============ */

onMounted(() => {
  pageActive.value = true
  void loadOverview()
})

// 页面在 Layout keep-alive 内：切走只失活不卸载，定时器若不停会持续打接口；切回时先置回活跃再静默重拉对齐，
// 两个 sync*Polling 据此恢复轮询（定时器在失活时已停且各自带「未启动才启动」守卫，不会重复起）
let activatedOnce = false
onActivated(() => {
  pageActive.value = true
  if (!activatedOnce) {
    // 首次挂载也会触发一次 activated，紧随 onMounted 的首拉——跳过防重复请求
    activatedOnce = true
    return
  }
  void loadOverview(true)
  syncPolling()
})

onDeactivated(() => {
  // 先置假再停：之后到达的迟到响应走到 sync*Polling 时只停不起（详情弹窗也在置假的同一拍停掉自己的轮询）
  pageActive.value = false
  stopPolling()
  stopOverviewPolling()
})

onBeforeUnmount(() => {
  // 卸载必清：keep-alive 场景下页面仍可能被卸载（路由清理），interval 残留会持续打接口；
  // 卸载后没有钩子再停定时器，迟到的响应更不能把它起起来——先置假
  pageActive.value = false
  stopPolling()
  stopOverviewPolling()
})
</script>

<template>
  <el-card shadow="never">
    <template #header>
      <div class="table-header">
        <span>异步任务总览</span>
        <div>
          <el-button :loading="overviewLoading" @click="refreshAll">刷新</el-button>
          <el-button
            v-perms="'task:demo:submit'"
            type="primary"
            :disabled="!canSubmitDemo"
            :title="demoButtonTitle"
            @click="demoVisible = true"
          >
            提交演示任务
          </el-button>
        </div>
      </div>
    </template>

    <!-- 上块：各服务任务计数汇总。点行选中服务下钻；失败段计数列合并为一个状态 tag -->
    <el-table
      ref="summaryTableRef"
      v-loading="overviewLoading"
      :data="overview?.services ?? []"
      row-key="service"
      :current-row-key="selectedService"
      highlight-current-row
      show-summary
      :summary-method="summaryMethod"
      :span-method="summarySpanMethod"
      class="summary-table"
      @row-click="onSummaryRowClick"
    >
      <el-table-column label="服务" min-width="160">
        <template #default="{ row }">
          <span :class="{ 'service-failed': sectionOf(row).status !== SECTION_STATUS_OK }">
            {{ sectionOf(row).service }}
          </span>
        </template>
      </el-table-column>
      <el-table-column
        v-for="key in COUNT_KEYS"
        :key="key"
        :prop="key"
        :label="COUNT_LABELS[key]"
        align="center"
        min-width="80"
      >
        <template #default="{ row }">
          <template v-if="sectionOf(row).status === SECTION_STATUS_OK">
            {{ sectionOf(row).data?.[key] ?? 0 }}
          </template>
          <!-- 失败段：排队列横跨全部计数列（span-method），只放状态 tag + 段 msg -->
          <template v-else-if="key === COUNT_KEYS[0]">
            <el-tag size="small" :type="SECTION_STATE_TAG[sectionOf(row).status] ?? 'info'">
              {{ SECTION_STATE_TEXT[sectionOf(row).status] ?? SECTION_STATE_UNKNOWN }}
            </el-tag>
            <span class="section-msg">{{ sectionOf(row).msg }}</span>
          </template>
          <template v-else>--</template>
        </template>
      </el-table-column>
    </el-table>

    <!-- 下钻区：选服务看明细。请求路径由选中段 gatewayPath 拼，前端不写死前缀 -->
    <div class="drill-down">
      <div class="filter-bar">
        <el-select
          :model-value="selectedService"
          placeholder="选择服务"
          class="filter-item"
          @update:model-value="selectService"
        >
          <el-option
            v-for="opt in serviceOptions"
            :key="opt.service"
            :label="opt.label"
            :value="opt.service"
            :disabled="opt.status !== SECTION_STATUS_OK"
          />
        </el-select>
        <el-select v-model="filter.status" placeholder="状态（全部）" clearable class="filter-item">
          <el-option v-for="opt in statusOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
        </el-select>
        <el-input
          v-model="filter.taskType"
          placeholder="任务类型（如 demo-batch）"
          clearable
          class="filter-item"
          @keyup.enter="search"
        />
        <el-input
          v-model="filter.submitBy"
          placeholder="提交人"
          clearable
          class="filter-item"
          @keyup.enter="search"
        />
        <el-button @click="search">查询</el-button>
        <el-button @click="resetFilter">重置</el-button>
      </div>

      <ProTable
        :rows="rows"
        :loading="loading"
        :total="total"
        v-model:page-num="filter.pageNum"
        v-model:page-size="filter.pageSize"
        row-key="taskId"
        :empty-text="detailEmptyText"
        class="detail-table"
        @page-change="loadPage()"
      >
        <el-table-column label="任务ID" min-width="160">
          <template #default="{ row }">
            <span class="mono-text">{{ rowOf(row).taskId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类型" min-width="120">
          <template #default="{ row }">
            <div>{{ rowOf(row).taskType }}</div>
            <div v-if="rowOf(row).bizKey" class="mono-text sub-line">键: {{ rowOf(row).bizKey }}</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <!-- 失败行原生 title 悬浮展示原因（error_msg 审计线索进列表面，无需开详情） -->
            <span :title="rowOf(row).errorMsg ?? undefined">
              <el-tag :type="TASK_STATUS_TAG[rowOf(row).status] ?? 'info'">
                {{ TASK_STATUS_MAP[rowOf(row).status] ?? rowOf(row).status }}
              </el-tag>
            </span>
          </template>
        </el-table-column>
        <!-- 列宽总预算 ~1130（1440 视口 − 200 侧边栏 − 内边距 ≈ 1168 可用）：
             总宽超出容器时固定右列会覆盖提交时间尾部，故各列从紧 -->
        <el-table-column label="进度" min-width="185">
          <template #default="{ row }">
            <!-- 仅执行中行渲染进度条（活动态才有推进语义）；阶段文本随行展示 -->
            <div v-if="rowOf(row).status === TASK_STATUS_RUNNING" class="progress-cell">
              <el-progress :percentage="rowOf(row).progress" :stroke-width="8" />
              <div v-if="rowOf(row).phase" class="sub-line">{{ rowOf(row).phase }}</div>
            </div>
            <span v-else>{{ rowOf(row).progress }}%</span>
          </template>
        </el-table-column>
        <el-table-column label="重试" width="70">
          <template #default="{ row }">
            {{ rowOf(row).retryCount }}/{{ rowOf(row).maxRetries }}
          </template>
        </el-table-column>
        <el-table-column prop="submitBy" label="提交人" min-width="80" />
        <el-table-column prop="submitSource" label="来源" min-width="125" show-overflow-tooltip />
        <el-table-column prop="createTime" label="提交时间" min-width="160" />
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(rowOf(row))">详情</el-button>
            <el-button
              v-if="CANCELABLE_STATUSES.includes(rowOf(row).status)"
              v-perms="'task:asyncTask:cancel'"
              link
              type="danger"
              :loading="actingTaskId === rowOf(row).taskId"
              :disabled="actingTaskId !== undefined && actingTaskId !== rowOf(row).taskId"
              @click="handleCancel(rowOf(row))"
            >
              取消
            </el-button>
            <el-button
              v-if="RETRYABLE_STATUSES.includes(rowOf(row).status)"
              v-perms="'task:asyncTask:retry'"
              link
              type="warning"
              :loading="actingTaskId === rowOf(row).taskId"
              :disabled="actingTaskId !== undefined && actingTaskId !== rowOf(row).taskId"
              @click="handleRetry(rowOf(row))"
            >
              重试
            </el-button>
          </template>
        </el-table-column>
      </ProTable>
    </div>

    <!-- changed=弹窗内取消/重试已生效，列表重查对齐真态；active=页面活跃，弹窗轮询随之停起 -->
    <TaskDetailDialog
      v-model="detailVisible"
      :task="detailRow"
      :service-path="servicePath"
      :active="pageActive"
      @changed="onDetailChanged"
    />
    <DemoSubmitDialog v-model="demoVisible" @success="onDemoSubmitted" />
  </el-card>
</template>

<style scoped>
.table-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

/* 汇总表：行可点击下钻，失活段名弱化 */
.summary-table {
  margin-bottom: 16px;
}

.summary-table :deep(.el-table__row) {
  cursor: pointer;
}

.service-failed {
  color: var(--el-text-color-secondary);
}

.section-msg {
  margin-left: 8px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.drill-down {
  padding-top: 16px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 8px;
  margin-bottom: 12px;
}

.filter-item {
  width: 180px;
}

.mono-text {
  font-family: ui-monospace, SFMono-Regular, Consolas, 'Courier New', monospace;
  font-size: 12px;
  word-break: break-all;
}

.sub-line {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.progress-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
</style>
