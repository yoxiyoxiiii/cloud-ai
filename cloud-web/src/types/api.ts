/**
 * 全局 API 类型定义——与契约 §6 数据类型字典逐项对齐
 * （契约：docs/superpowers/contracts/2026-10-05-pilot-auth-user-api.md）
 *
 * 注意：后端 Jackson 将 Long 全局序列化为字符串（防 JS 精度丢失），
 * id / total / expiresIn / userId / roleIds 等一律按 string 处理。
 */

/** 统一返回结构：HTTP 恒 200，业务状态看 code */
export interface R<T = unknown> {
  code: number
  msg: string
  data: T
}

/** 分页结果：total 为字符串（Long→String），给分页组件前需 Number() */
export interface PageResult<T> {
  total: string
  rows: T[]
}

/** 登录/刷新返回（契约 §2.1）：expiresIn 单位秒 */
export interface LoginResult {
  accessToken: string
  refreshToken: string
  expiresIn: string
}

/**
 * 当前会话信息 VO（契约 2026-10-07-perms-api §2，/sso/auth/me 出参，additive 新端点）：
 * permissions 为登录时权限快照（会话内不变，契约 §1；零角色/零绑定为 [] 合法态，按钮全隐）；
 * 最小暴露面：不含 userId/ip/loginTime/tokenId（与 token 声明及网关执法同一 Redis 快照）
 */
export interface CurrentUserVo {
  account: string
  permissions: string[]
}

/**
 * 用户 VO（契约 §6）：status 语义 0=正常 1=停用
 * 译文字段三项为 additive 追加（契约 2026-10-07-translation-api §3/§6，必返但值可 null）：
 * null = 翻译未命中降级（字典缺项/用户已删等，契约 §1）——展示走降级链，
 * 业务处理（编辑回填/颜色映射/行内判断）仍用原字段，原字段永不因翻译被覆盖（契约 §1 红线）
 */
export interface SysUserVo {
  id: string
  account: string
  nickname: string
  status: number
  createBy: string | null
  createTime: string | null
  updateBy: string | null
  updateTime: string | null
  /** 状态译文（契约 2026-10-07-translation-api §3.1）：user_status 字典消费口径 label；null 时降级本地文案 */
  statusLabel: string | null
  /** 创建人译文（契约 2026-10-07-translation-api §3.1）：createBy(account) 对应 nickname；null 时降级显示 createBy */
  createByName: string | null
  /** 更新人译文（契约 2026-10-07-translation-api §3.1）：updateBy(account) 对应 nickname；null 时降级显示 updateBy */
  updateByName: string | null
  /** 内置标记（契约 2026-10-07-builtin-protection-api §7.1/§7.4）：true=系统内置（admin）——徽标/按钮禁用依据（§7.2 矩阵） */
  builtin: boolean
  /** 部门 id（契约 2026-10-10-data-permission-api §5.2 additive）：null=未挂部门；用户表单部门选择回显依据 */
  deptId: string | null
  /** 部门名（契约 2026-10-10-data-permission-api §5.2 additive）：LEFT JOIN sys_dept 派生；挂靠部门被删后 null 降级不阻断 */
  deptName: string | null
  /** 手机号（契约 2026-10-22-dataperm-column-visibility-api §3.2 additive）：null=未填或被列规则隐藏（两态不可区分，展示 '-'）；'***'=被列规则脱敏（原样展示，回填置空见 DATAPERM_MASK） */
  mobile: string | null
  /** 邮箱（契约 2026-10-22-dataperm-column-visibility-api §3.2 additive）：取值语义同 mobile */
  email: string | null
}

/**
 * 角色 VO（契约 §4/§6）：status 语义 0=正常 1=停用；审计四字段可空
 * 译文字段三项 + builtin 为 additive 追加（契约 2026-10-07-translation-api §8.1 +
 * 2026-10-07-builtin-protection-api §7.1/§7.4）：必返但译文可 null——展示走降级链
 * （statusLabel ?? 本地 STATUS_MAP ?? status；*Name ?? 原字段 ?? '-'），
 * 业务处理（编辑回填/颜色映射/行内判断）仍用原字段，原字段永不因翻译被覆盖（契约 §1 红线）
 */
export interface SysRoleVo {
  id: string
  name: string
  roleKey: string
  status: number
  createBy: string | null
  createTime: string | null
  updateBy: string | null
  updateTime: string | null
  /** 状态译文（契约 2026-10-07-translation-api §8.1）：common_status 字典消费口径 label；null 时降级本地文案 */
  statusLabel: string | null
  /** 创建人译文（契约 2026-10-07-translation-api §8.1）：createBy(account) 对应 nickname；null 时降级显示 createBy */
  createByName: string | null
  /** 更新人译文（契约 2026-10-07-translation-api §8.1）：updateBy(account) 对应 nickname；null 时降级显示 updateBy */
  updateByName: string | null
  /** 内置标记（契约 2026-10-07-builtin-protection-api §7.1/§7.4）：true=系统内置（admin 角色）——徽标/按钮禁用依据（§7.2 矩阵） */
  builtin: boolean
}

/** 在线会话 VO（契约 §2.4）：loginTime 为 epoch 毫秒字符串，展示需自行格式化 */
export interface OnlineSessionVo {
  tokenId: string
  userId: string
  account: string
  permissions: string[]
  loginTime: string
  ip: string
}

/**
 * 菜单树节点（契约 v2：2026-10-06-menu-management-api §3，取代 pilot §5.1，additive 扩展）：
 * type 枚举 'M' 目录 / 'C' 菜单 / 'F' 按钮；叶子 children 恒为空数组 []（非 null，契约已核实）；
 * 目录节点 perms 为空串；tree 不过滤停用菜单（管理页靠 status 区分，契约 §1）
 * 译文字段三项 + builtin 为 additive 追加（契约 2026-10-07-translation-api §8.1 +
 * 2026-10-07-builtin-protection-api §7.1/§7.4）：必返但译文可 null——展示走降级链（同 SysRoleVo 注释）
 */
export interface MenuTreeNode {
  id: string
  parentId: string
  name: string
  perms: string
  type: 'M' | 'C' | 'F'
  sort: number
  /** 状态（契约 v2 §3 新增）：0=正常 1=停用 */
  status: number
  /** 创建人（契约 v2 §3 新增）：种子数据可能为 null */
  createBy: string | null
  /** 创建时间（契约 v2 §3 新增）：yyyy-MM-dd HH:mm:ss 或 null */
  createTime: string | null
  /** 更新人（契约 v2 §3 新增）：未更新过为 null */
  updateBy: string | null
  /** 更新时间（契约 v2 §3 新增）：未更新过为 null */
  updateTime: string | null
  /** 路径（契约 v2 增补 §5.1）：C 为 / 开头或空串；M/F 通常空串（前端约定不采编） */
  path: string
  /** 图标名（契约 v2 增补 §5.1）：@element-plus/icons-vue 组件名，空串 = 默认图标 */
  icon: string
  /** 状态译文（契约 2026-10-07-translation-api §8.1）：common_status 字典消费口径 label；null 时降级本地文案 */
  statusLabel: string | null
  /** 创建人译文（契约 2026-10-07-translation-api §8.1）：createBy(account) 对应 nickname；null 时降级显示 createBy */
  createByName: string | null
  /** 更新人译文（契约 2026-10-07-translation-api §8.1）：updateBy(account) 对应 nickname；null 时降级显示 updateBy */
  updateByName: string | null
  /** 内置标记（契约 2026-10-07-builtin-protection-api §7.1/§7.4）：true=系统内置（23 行种子菜单）——徽标/按钮禁用依据（§7.2 矩阵） */
  builtin: boolean
  children: MenuTreeNode[]
}

/**
 * 当前用户导航树节点（契约 2026-10-07-menu-nav-api §2/§7）：user-nav 端点出参
 * - type 只含 'M' 目录 / 'C' 菜单（F 按钮与空 path 的 C 在 SQL 层已排除）
 * - M 的 path 恒空串；进入本树的 C 恒有 / 开头的 path（空串 = 绑而不可导航，不进树）
 * - 孤儿 C 提升根级后 parentId 保留原值；叶子 children 恒为空数组 []（非 null）
 */
export interface UserNavNode {
  id: string
  parentId: string
  name: string
  type: 'M' | 'C'
  path: string
  icon: string
  sort: number
  children: UserNavNode[]
}

/**
 * 字典类型 VO（契约 2026-10-07-dict-api §4.1/§7）：status 语义 0=正常 1=停用（两级各自独立）；
 * dict_key 全库唯一、可修改；审计四字段可空（yyyy-MM-dd HH:mm:ss 或 null）；不含 deleted（VO 隔离）
 * 译文字段三项 + builtin 为 additive 追加（契约 2026-10-07-translation-api §8.1 +
 * 2026-10-07-builtin-protection-api §7.1/§7.4）：审计译文后端照给、UI 暂不消费（Round E 取舍，
 * 契约 §8.4）；statusLabel/builtin 管理页消费（降级链同 SysRoleVo 注释）
 */
export interface SysDictTypeVo {
  id: string
  dictName: string
  dictKey: string
  status: number
  createBy: string | null
  createTime: string | null
  updateBy: string | null
  updateTime: string | null
  /** 状态译文（契约 2026-10-07-translation-api §8.1）：common_status 字典消费口径 label；null 时降级本地文案 */
  statusLabel: string | null
  /** 创建人译文（契约 2026-10-07-translation-api §8.1）：后端照给；UI 审计列不展示（Round E 取舍），暂不消费 */
  createByName: string | null
  /** 更新人译文（契约 2026-10-07-translation-api §8.1）：同上，暂不消费 */
  updateByName: string | null
  /** 内置标记（契约 2026-10-07-builtin-protection-api §7.1/§7.4）：true=系统内置（user_status/common_status）——徽标/按钮禁用依据（§7.2 矩阵，「字典项」按钮放行） */
  builtin: boolean
}

/**
 * 字典项 VO（契约 2026-10-07-dict-api §4.2/§7）：经 typeId（数值 id 的字符串）归属类型——
 * dict_key 不冗余进项表；value 同类型内唯一（消费键），label 类型内不唯一；sort 恒有值（DDL 默认 0）
 * 译文字段三项 + builtin 为 additive 追加（契约 2026-10-07-translation-api §8.1 +
 * 2026-10-07-builtin-protection-api §7.1/§7.4）：审计译文 UI 不消费（Round E 取舍）；
 * statusLabel/builtin 项弹框消费；builtin 行编辑/删除禁用、「新增」放行（契约 §7.3）
 */
export interface SysDictDataVo {
  id: string
  typeId: string
  label: string
  value: string
  sort: number
  status: number
  createBy: string | null
  createTime: string | null
  updateBy: string | null
  updateTime: string | null
  /** 状态译文（契约 2026-10-07-translation-api §8.1）：common_status 字典消费口径 label；null 时降级本地文案 */
  statusLabel: string | null
  /** 创建人译文（契约 2026-10-07-translation-api §8.1）：后端照给；UI 审计列不展示（Round E 取舍），暂不消费 */
  createByName: string | null
  /** 更新人译文（契约 2026-10-07-translation-api §8.1）：同上，暂不消费 */
  updateByName: string | null
  /** 内置标记（契约 2026-10-07-builtin-protection-api §7.1/§7.4）：true=系统内置（种子项）——徽标/行内编辑删除禁用依据（§7.2 矩阵，「新增」放行 §7.3） */
  builtin: boolean
}

/**
 * 字典消费项 VO（契约 2026-10-07-translation-api §2.1/§6）：GET /system/dict/data/type/{dictKey} 出参——
 * 消费口径（类型启用 ∧ 项启用）按 sort 升序；value 为表单提交原值（与契约 §1 红线同源：翻译不覆盖原值）；
 * 未知 dictKey / 类型停用 / 无启用项一律空数组（表单容错语义，非错误）
 */
export interface DictItemVo {
  value: string
  label: string
  sort: number
}

/** 字典类型分页入参（契约 2026-10-07-dict-api §7）：无搜索参数（契约现状） */
export interface DictTypePageQuery {
  pageNum: number
  pageSize: number
}

/** 新增字典类型入参（契约 2026-10-07-dict-api §7，字段表 §2.2）：dictKey 重复得 3009 */
export interface SaveDictTypePayload {
  dictName: string
  dictKey: string
  status: number
}

/** 修改字典类型入参（契约 2026-10-07-dict-api §7）：PUT 部分更新语义（null 不更新），前端全量提交三写字段规避 */
export type UpdateDictTypePayload = SaveDictTypePayload & { id: string }

/** 字典项分页入参（契约 2026-10-07-dict-api §7）：typeId 必传（项经 typeId 归属类型，§3.1） */
export interface DictDataPageQuery {
  typeId: string
  pageNum: number
  pageSize: number
}

/** 新增字典项入参（契约 2026-10-07-dict-api §7，字段表 §3.2）：同类型 value 重复得 3012 */
export interface SaveDictDataPayload {
  typeId: string
  label: string
  value: string
  sort: number
  status: number
}

/** 修改字典项入参（契约 2026-10-07-dict-api §7）：前端全量提交五写字段 + id（typeId 亦提交，§3.3） */
export type UpdateDictDataPayload = SaveDictDataPayload & { id: string }

/* ============ bpmn 审批平台域（契约 2026-10-08-approval-platform-api §2/§3/§10，取代 bpmn-leave-api） ============ */

/**
 * 审批时间线步骤 VO（契约 §3.2，字段与 v1 §2.3 逐字相同——语义零变化）：
 * stepKey 枚举 'apply' 发起 / 'approval' 审批意见 / 'end' 流程结束；
 * steps 按时间升序；result 仅 end 步骤有值（已通过/已拒绝/已撤销，与 statusLabel 同文案）
 */
export interface ApprovalStepVo {
  stepKey: string
  title: string
  operator: string | null
  /** 操作人昵称译文；null 时降级显示 operator */
  operatorName: string | null
  comment: string | null
  time: string | null
  result: string | null
}

/**
 * 通用审批单 VO（契约 §3.1）：我的审批分页行 / 详情主体（id 即流程实例 businessKey）。
 * - status 契约形态为字符串 "0"-"3"（对齐字典 value，DB TINYINT 出参 String 化）
 * - 译文字段随 translation-api §8 体系（必返但值可 null）：展示走降级链
 *   （statusLabel ?? APPROVAL_STATUS_MAP[status] ?? status；*Name ?? 原 account），
 *   业务判断（tag 颜色/撤销按钮显隐）永远用原字段，原字段永不因翻译被覆盖（契约 §1 红线）
 * - 状态语义（字典 bpmn_approval_status，契约 §7）：0=审批中 1=已通过 2=已拒绝 3=已撤销
 *   （bpmn_approval 永不落 4=发起失败——该终态仅 system 产生，契约 2026-10-09 §2.2）
 */
export interface ApprovalVo {
  id: string
  businessType: string
  /** 业务类型名（配置表 join，契约 §9：必返非空，非字典翻译） */
  businessTypeName: string
  /** 业务单据标识（业务方主键字符串化，如请假单 id） */
  businessKey: string
  title: string
  status: string
  /** 状态译文（字典 bpmn_approval_status）；null 时降级 APPROVAL_STATUS_MAP[status] */
  statusLabel: string | null
  applyUser: string
  /** 申请人昵称译文；null 时降级显示 applyUser */
  applyUserName: string | null
  approver: string
  /** 审批人昵称译文；null 时降级显示 approver */
  approverName: string | null
  /** 详情跳转路径（detail_route 配置渲染；渲染失败/未配 null → 前端隐藏跳转，契约 §1） */
  detailPath: string | null
  /** 流程实例 id；撤销后实例已删 → null */
  processInstanceId: string | null
  createTime: string
  /** 最近状态变更时间；未变更过为 null */
  updateTime: string | null
}

/** 审批单详情 VO（契约 §3.2）：approval 主体 + steps 时间线（升序） */
export interface ApprovalDetailVo {
  approval: ApprovalVo
  steps: ApprovalStepVo[]
}

/**
 * 待办任务 VO（契约 §2.1，通用化）：数据源 ACT_RU_TASK → businessKey（=approvalId）
 * 回查 bpmn_approval 快照 + 配置表渲染（零业务表回查、零跨服务）；
 * 不分页（个人待办量级小——契约现状）
 */
export interface TaskVo {
  /** 引擎任务 id（办理回传锚点） */
  taskId: string
  /** 审批单 id（=流程实例 businessKey） */
  approvalId: string
  /** 业务类型编码（如 "leave"） */
  businessType: string
  /** 业务类型名（配置表，契约 §9：必返非空） */
  businessTypeName: string
  /** 单据标题快照 */
  title: string
  /** 详情跳转路径（渲染失败/未配 null → 前端隐藏跳转，契约 §1 待办跳转协议） */
  detailPath: string | null
  applyUser: string
  /** 申请人昵称译文；null 时降级显示 applyUser */
  applyUserName: string | null
  /** 任务创建时间 */
  createTime: string
}

/**
 * 已办任务 VO（契约 §2.2 = TaskVo 全字段 + 四字段）：approve 为 "true"/"false" 字符串
 * （办理结果，tag 颜色判断用原字段）；approvalStatus 为审批单当前状态原值
 */
export interface TaskDoneVo extends TaskVo {
  /** 办理时间 */
  endTime: string | null
  /** 办理结果 "true"/"false"（endActivityId 判定） */
  approve: string | null
  /** 审批意见（ACT_HI_COMMENT 最新一条） */
  comment: string | null
  /** 审批单当前状态原值（@DictTrans 源字段）；译文缺位时降级 APPROVAL_STATUS_MAP[approvalStatus] */
  approvalStatus: string
  /** 审批单当前状态译文（字典 bpmn_approval_status） */
  approvalStatusLabel: string | null
}

/**
 * 流程定义 VO（契约 §4.1）：latestVersion 过滤，key 升序；只读域
 * （无部署/删除/挂起端点——契约 §4 只读语义）；version 为 int 字符串化
 */
export interface DefinitionVo {
  id: string
  key: string
  name: string | null
  version: string
  deploymentTime: string | null
}

/**
 * 审批人投影 VO（契约 §5.5）：id/account/nickname 三字段，system 本库直查；
 * **仅启用账号**——v1 含停用的宽松语义随迁移收紧（契约 §0 变更点口径）
 */
export interface UserOptionVo {
  id: string
  account: string
  nickname: string
}

/** 发起请假入参（契约 §5.1，字段与 v1 §2.1 逐字相同）：leaveType 为字典 system_leave_type 的 value（"1"-"3"）；reason 可空 */
export interface LeaveCreatePayload {
  title: string
  leaveType: string
  startDate: string
  endDate: string
  reason?: string
  /** 审批人 account（须为启用账号，否则 3023） */
  approver: string
}

/** 办理任务入参（契约 §2.3）：approve 为 "true"/"false" 字符串；comment 可空（同意/拒绝均不强制） */
export interface TaskCompletePayload {
  taskId: string
  approve: string
  comment?: string
}

/**
 * 审批状态本地降级映射（契约 §9 降级链 / §10，字典 bpmn_approval_status）：status 值 → 中文文案，
 * 仅作 statusLabel 缺位时的展示兜底（防翻译链路抖动）；tag 颜色映射用原 status 字段。
 * 4=发起失败（契约 2026-10-09-rocketmq-tx-approval-api §2.2/§4：字典增项，仅 system 域产生——
 * bpmn 域（ApprovalVo/TaskDoneVo）永不落 4，本映射保字典镜像完整）
 */
export const APPROVAL_STATUS_MAP: Record<string, string> = {
  '0': '审批中',
  '1': '已通过',
  '2': '已拒绝',
  '3': '已撤销',
  '4': '发起失败',
}

/** 请假类型本地降级映射（契约 §9 / §10，字典 system_leave_type）：leaveType 值 → 中文文案，leaveTypeLabel 缺位兜底 */
export const LEAVE_TYPE_MAP: Record<string, string> = {
  '1': '事假',
  '2': '病假',
  '3': '年假',
}

/* ============ system 请假域（契约 §5，自 v1 §2 迁移 cloud-system；状态域修订 2026-10-09-rocketmq-tx-approval-api §2.2） ============ */

/**
 * 请假单状态值域（契约 2026-10-09-rocketmq-tx-approval-api §5）：0=审批中 1=已通过 2=已拒绝
 * 3=已撤销 4=发起失败（终态，仅 system 产生——bpmn_approval 永不落 4；approvalId 恒 null，
 * 无审批跳转/图/时间线）。文案走字典 bpmn_approval_status（新项 4=发起失败），降级兜底 APPROVAL_STATUS_MAP
 */
export type LeaveStatus = '0' | '1' | '2' | '3' | '4'

/**
 * 请假单 VO（契约 §5.2）：列表与详情共用主体（恒按当前登录人，id 倒序）。
 * - leaveType/status 契约形态为字符串；status 为纠偏后实时值（真相源 bpmn_approval，契约 §1）
 * - 译文字段随 translation-api §8 体系（必返但值可 null）：展示走降级链
 *   （statusLabel ?? APPROVAL_STATUS_MAP[status] ?? status；leaveTypeLabel ?? LEAVE_TYPE_MAP；
 *   *Name ?? 原 account），业务判断（tag 颜色/撤销按钮显隐）永远用原字段（契约 §1 红线）
 * - 状态语义（字典 bpmn_approval_status，与审批单同值域）：0=审批中 1=已通过 2=已拒绝 3=已撤销
 *   4=发起失败（终态，仅 system 产生，approvalId 恒 null——契约 2026-10-09 §2.2）；
 *   类型语义（字典 system_leave_type）：1=事假 2=病假 3=年假
 * - approvalId 为异步收敛（MQ 事件回填，正常秒级；发起后短暂 null 窗口前端按 §2.2 容错）
 * - 数据权限语义变更（契约 2026-10-10-data-permission-api §4.1，取代「恒按当前登录人」）：
 *   行级=按当前登录人数据权限规则求值（无规则=仅自己，行为不变；admin 种子=全部），
 *   applyUserName/approverName 列表恒返（原仅详情回填）；title 可能 null（列隐藏）、
 *   reason 可能 null（列隐藏）或 "***"（列脱敏）——前端展示空/原样，不本地加工
 */
export interface SysLeaveVo {
  id: string
  /** 审批单 id（撤销后仍在；发起失败 status=4 恒 null；发起后至事件回填前短暂 null）；详情弹窗经它拼装平台时间线+图（契约 §5.3） */
  approvalId: string | null
  /** 列隐藏时为 null（数据权限列级，契约 2026-10-10 §4.1）——展示空 */
  title: string | null
  leaveType: string
  /** 类型译文（字典 system_leave_type）；null 时降级 LEAVE_TYPE_MAP[leaveType] */
  leaveTypeLabel: string | null
  startDate: string
  endDate: string
  reason: string | null
  status: LeaveStatus
  /** 状态译文（字典 bpmn_approval_status）；null 时降级 APPROVAL_STATUS_MAP[status] */
  statusLabel: string | null
  applyUser: string
  /** 申请人昵称译文；null 时降级显示 applyUser */
  applyUserName: string | null
  approver: string
  /** 审批人昵称译文；null 时降级显示 approver */
  approverName: string | null
  createTime: string
}

/**
 * 请假单详情 VO（契约 §5.3）：仅 leave 主体——**不含时间线/图**，
 * 前端另调平台 §3.2/§3.4 按 approvalId 拼装（详情纠偏同 5.2，Feign 失败抛 3022 诚实报错）
 */
export interface SysLeaveDetailVo {
  leave: SysLeaveVo
}

/* ==== bpmn 图渲染/设计器增量（契约 2026-10-08-bpmn-diagram-designer-api §7，additive） ==== */

/**
 * 流程定义 XML VO（契约 §2.1）：GET /bpmn/definition/{id}/xml 出参——
 * xml 为部署时原始资源字符串（UTF-8，非 BpmnModel 往返重建，注释等细节零丢失）；
 * version 为 int 字符串化
 */
export interface DefinitionXmlVo {
  id: string
  key: string
  name: string | null
  version: string
  /** BPMN 2.0 XML 原文（含中文） */
  xml: string
}

/**
 * 部署结果 VO（契约 §2.2）：POST /bpmn/definition/deploy 出参——
 * definitions 为本次部署产生的定义（DefinitionVo 复用，不做 latestVersion 过滤；
 * 同名原样重部署亦产生新版本 version+1——引擎行为记档）
 */
export interface DeployResultVo {
  deploymentId: string
  definitions: DefinitionVo[]
}

/**
 * 审批单图数据 VO（契约 §3.4，取代 diagram 契约 §3 LeaveDiagramVo——字段与三态矩阵零变化）：
 * GET /bpmn/approval/{id}/diagram 出参（businessKey 历史锚点对三态均有痕）。
 * 三态矩阵（diagram 契约 §3 表沿承，前端主高亮渲染权威）：
 * - 0 审批中：activeActivityIds=当前节点、endActivityId=null → 主高亮 active 节点
 * - 1 已通过 / 2 已拒绝：active=[]、endActivityId=endApprove/endReject → 主高亮 end 节点 + 路径浅色
 * - 3 已撤销：active=[]、endActivityId=null → 无主高亮，仅路径浅色
 * definitionId=null 为历史实例缺失防御态 → 前端隐藏图区（不设「无图」错误码）
 */
export interface ApprovalDiagramVo {
  /** 实例所用定义 id（key:version:generated 形态，冒号合法无需编码）；防御态 null */
  definitionId: string | null
  processInstanceId: string | null
  /** 当前活动节点（终态/撤销恒空数组） */
  activeActivityIds: string[]
  /** 已执行活动 id 集合（含网关/事件节点，多余 id 对 Viewer 无害） */
  completedActivityIds: string[]
  /** 结束节点 id（endApprove/endReject）；审批中/撤销为 null */
  endActivityId: string | null
}

/* ============ 部门域（契约 2026-10-10-data-permission-api §2/§6.1，新域 v1） ============ */

/**
 * 部门树节点（契约 §6.1）：GET /system/dept/tree 出参（森林根级数组）
 * - 全量未删除部门（含停用，靠 status 列区分——沿 dict §1 口径，契约 §1）
 * - parentId "0"=根级；叶子 children 恒为空数组 []（非 null）
 * - builtin=true 为内置根部门（id=1 总公司）——删除按钮禁用依据（§2.4：3029 为最终防线）
 */
export interface SysDeptTreeNode {
  id: string
  parentId: string
  name: string
  sort: number
  /** 0=正常 1=停用（tag 颜色映射用原字段） */
  status: number
  builtin: boolean
  createTime: string | null
  children: SysDeptTreeNode[]
}

/**
 * 新增部门入参（契约 §2.2）：parentId 必填（缺失/空 1002；不存在或已删 3027）；
 * name 非空白（1002）同层级唯一（3028）；sort/status 缺省落库默认 0
 */
export interface DeptSavePayload {
  parentId: string
  name: string
  sort?: number
  status?: number
}

/**
 * 修改部门入参（契约 §2.3）：部分更新语义 null 不更新，前端全量提交可编辑字段；
 * **不含 parentId**——MVP 禁改上级（传入与库中现值不同得 1002「暂不支持修改上级部门」，
 * 不传放行），编辑弹窗上级只读展示、提交恒不带此字段
 */
export interface DeptUpdatePayload {
  id: string
  name: string
  sort: number
  status: number
}

/* ============ 数据权限域（契约 2026-10-10-data-permission-api §3/§6，新域 v1） ============ */

/**
 * 列规则 VO（契约 §6.2/§6.3）：action 0=隐藏（VO 字段置 null）/ 1=脱敏（整值替换 "***"）；
 * 同列多规则冲突取最宽松（可视 > 脱敏 > 隐藏，契约 §1）
 */
export interface ColumnRuleVo {
  columnKey: string
  action: number
}

/**
 * 谓词操作符封闭集 v2（契约 2026-10-11-dataperm-operators-api §1.1——取代谓词契约 §1.2 表与
 * 「明确不在值域」冻结句，联合类型即值域镜像）：五操作符 + GT/LT/NE/PREFIX 九操作符；
 * 明确不在值域——LIKE/中缀后缀模糊（%x/%x%）、REGEXP、IS-NULL（配了后端 1002「操作符无效」）
 */
export type PredicateOperator = 'EQ' | 'IN' | 'BETWEEN' | 'GTE' | 'LTE' | 'GT' | 'LT' | 'NE' | 'PREFIX'

/**
 * 可过滤列类型（契约 2026-10-11-dataperm-predicate-api §1.3，联合类型即值域镜像）：
 * 值输入器与格式校验的类型驱动依据——NUMBER `^-?\d+(\.\d+)?$`（禁科学计数）/
 * STRING ≤50 字符（大小写+尾随空格不敏感比较）/ DATE `yyyy-MM-dd` / DATETIME `yyyy-MM-dd HH:mm:ss`
 */
export type FilterColumnType = 'NUMBER' | 'STRING' | 'DATE' | 'DATETIME'

/**
 * 条件谓词三元组（契约 2026-10-11-dataperm-predicate-api §5.1，save 入参与 rule/config/explain 出参共用）：
 * 规则的条件组成员，组内多条件 AND、与档位行内 AND（可见行 = 档位账号集合 ∧ 条件组全满足，§1.1）；
 * field 为 entity 字段名（camelCase 如 leaveType——与列级可配列 columnKey 的 VO 字段名锚点不同，§1.4）；
 * values 统一字符串承载（Long→String 既有约定防精度）：EQ/GTE/LTE/GT/LT/NE/PREFIX=1 个、
 * BETWEEN=2 个（有序闭区间）、IN=1~30 个（操作符值数契约 2026-10-11-dataperm-operators-api §1.1/§1.2——
 * PREFIX 值即 STRING 规则 ≤50 字符且不禁 %/_/|，转义在 SQL 渲染层消解）
 */
export interface PredicateItem {
  field: string
  operator: PredicateOperator
  values: string[]
}

/**
 * 可过滤列 VO v2（契约 2026-10-11-dataperm-predicate-api §5.2 + 2026-10-11-dataperm-operators-api
 * §5.2 增量 +dictKey）：资源注册表 filterColumns 项——条件段「列」下拉与值输入器的数据源；
 * field=entity 字段名（条件配置与回显的 key），column=裸 DB 列名（调试参考，前端不消费），
 * label=中文列名（下拉与摘要文案），dictKey=值域字典键（见字段注释）
 */
export interface FilterColumnVo {
  field: string
  column: string
  type: FilterColumnType
  label: string
  /**
   * 值域字典键（契约 2026-10-11-dataperm-operators-api §5.2 v2 增量，必返）：
   * 非空=值输入器切字典下拉（getDictItems(dictKey) 数据源，filterable+allow-create 兜底存量原值）、
   * 后端摘要值译标签；null=无字典（原值显示与既有类型驱动输入器）
   */
  dictKey: string | null
}

/**
 * 规则分页行 VO（契约 §6.2）：GET /system/data-perm/rule/page 出参行
 * - subjectType 0=角色 / 1=用户；subjectName 后端补（主体已删时 "(已删除)" 降级）
 * - customAccounts 仅 CUSTOM 档非空（其余档 []）；columns 无列规则为 []
 */
export interface DataPermRuleVo {
  id: string
  resource: string
  subjectType: number
  subjectId: string
  subjectName: string
  rowScope: number
  customAccounts: string[]
  columns: ColumnRuleVo[]
  /** 条件组配置原样（契约 2026-10-11-dataperm-predicate-api §2.1 增量，必返，无条件 []） */
  predicates?: PredicateItem[]
  /** 条件中文摘要（后端单源生成，契约 §2.1 增量，必返；无条件 null → 表格「条件」列显示 '-'） */
  predicateSummary?: string | null
  updateBy: string | null
  updateTime: string | null
}

/**
 * 规则配置回显 VO（契约 §6.3）：GET /system/data-perm/rule/config 出参——
 * configured=false 为新增态（rowScope=null、customAccounts/columns 空数组），弹窗据此走新增默认
 */
export interface DataPermRuleConfigVo {
  configured: boolean
  resource: string
  subjectType: number
  subjectId: string
  rowScope: number | null
  customAccounts: string[]
  columns: ColumnRuleVo[]
  /** 条件组回显（契约 2026-10-11-dataperm-predicate-api §2.2 增量，必返；configured=false 时空数组）——弹窗条件段据此回显 */
  predicates?: PredicateItem[]
  /** 条件中文摘要（契约 §2.2 增量，必返；无条件 null） */
  predicateSummary?: string | null
}

/** 资源注册表 VO（契约 §6.4）：列配置动态渲染数据源；filterColumns 为谓词增量（见下） */
export interface DataPermResourceVo {
  resource: string
  columns: string[]
  /** 可过滤列清单（契约 2026-10-11-dataperm-predicate-api §2.4 增量，必返）——条件段列下拉数据源；
   * 与 columns（列级可配列，VO 字段名，String only）语义/锚点显式区分（契约 §1.4） */
  filterColumns: FilterColumnVo[]
  /** 是否仅列级权限（契约 2026-10-22-dataperm-column-visibility-api §2 additive）：true=行档位与谓词不参与求值，
   * 配置台对这类资源禁用行档区与条件段并提示；既有资源恒 false（防御旧后端缺字段按 false 消费） */
  columnOnly: boolean
}

/** 主体选项 VO（契约 §6.5）：id 为字符串（Long→String）；label 后端拼好（角色=角色名；用户=`昵称(账号)`） */
export interface SubjectOptionVo {
  id: string
  label: string
}

/**
 * 决策留痕行 VO（契约 §6.6）：GET /system/data-perm/log/page 出参行
 * - operation 'list' 列表 / 'detail' 详情 / 'deny' 详情被拒补记（红 tag）
 * - ruleIds null=无规则默认档；scopeSummary 形如 all / accounts=12 / empty
 * - explain 模拟与 my-scope 自查不留痕（契约 §1）——不会出现在本表
 */
export interface DataPermLogVo {
  id: string
  account: string
  resource: string
  operation: string
  ruleIds: string | null
  ruleDigest: string | null
  scopeSummary: string
  columnSummary: string | null
  /** detail/deny 时目标单据 id；list 为 null */
  businessKey: string | null
  createTime: string
}

/** 命中规则明细 VO（契约 §6.7 HitRuleVo）：explain 出参内嵌 */
export interface HitRuleVo {
  ruleId: string
  subjectType: number
  subjectName: string
  rowScope: number
  /** CUSTOM 档配置账号数 */
  customCount: number
  /** 该规则展开账号数 */
  expandedCount: number
  /** 命中规则的条件配置回显（契约 2026-10-11-dataperm-predicate-api §2.5 增量，必返，无条件 []） */
  predicates?: PredicateItem[]
}

/** 列决策 VO（契约 §6.7 ColumnDecisionVo）：explain 出参内嵌 + my-scope columns 复用（契约 2026-10-22-dataperm-column-visibility-api §1.1——术语同源无第二命名体系）；无动作为 [] */
export interface ColumnDecisionVo {
  columnKey: string
  action: number
}

/**
 * 模拟解释 VO（契约 §6.7）：GET /system/data-perm/explain 出参——
 * 以被模拟账号身份完整求值（不执行业务查询、不留痕）；narratives 为中文解释句
 * （每命中规则一句 + 收敛结论 + 列结论）
 */
export interface DataPermExplainVo {
  account: string
  resource: string
  hitRules: HitRuleVo[]
  /** 行范围=全部（过滤豁免）；true 时 rowAccountCount=0 */
  rowAll: boolean
  rowAccountCount: number
  selfIncluded: boolean
  columns: ColumnDecisionVo[]
  narratives: string[]
}

/**
 * 我的数据范围 VO（契约 §6.8）：列表页提示条（leave / bpmn 审批页，后者见 2026-10-10-dataperm-component §4）；columnSummary null=无列动作。
 * 增量（契约 2026-10-22-dataperm-column-visibility-api §1）：columns 结构化清单（前端动态列渲染驱动源）；
 * scopeLabel 新取值「不适用（该资源仅列级权限）」（§1.2，仅 columnOnly 资源返回，不落入既有五态判定序）
 */
export interface MyScopeVo {
  scopeLabel: string
  columnSummary: string | null
  /** 列动作终态清单（契约 2026-10-22-dataperm-column-visibility-api §1.1 additive，必返，无动作 []）：
   * 消费口径——action=0 的列页面整列不渲染（v-if 隐藏）、action=1 的列保留显示（值已是 ***，后端处理）；
   * 拉取失败降级=按全列渲染（值层后端防线兜底）；输出按 columnKey 字典序稳定 */
  columns: ColumnDecisionVo[]
}

/** 规则分页入参（契约 §3.1）：筛选全部可选（组合）；非法 resource 不报错返回空集（筛选宽松语义） */
export interface DataPermRulePageQuery {
  pageNum: number
  pageSize: number
  resource?: string
  subjectType?: number
  subjectId?: string
}

/** 规则配置回显入参（契约 §3.2）：三项全必填 */
export interface RuleConfigQuery {
  resource: string
  subjectType: number
  subjectId: string
}

/** 列规则项（契约 §3.3 ColumnRuleItem）：columnKey 不在资源可配列清单得 3034 */
export interface ColumnRuleItem {
  columnKey: string
  /** 0=隐藏 / 1=脱敏 */
  action: number
}

/**
 * 保存规则入参（契约 §3.3，POST upsert 全量覆盖语义）：
 * - rowScope=3（CUSTOM）时 customAccounts 必填非空（1002）且逐账号存在启用（3033）；
 *   其余档位必须空/null（1002「仅自定义范围档可配置账号集合」）
 * - columns null/[] = 清空列规则；columnKey 不重复（1002）
 */
export interface DataPermRuleSavePayload {
  resource: string
  subjectType: number
  subjectId: string
  rowScope: number
  customAccounts?: string[]
  columns?: ColumnRuleItem[]
  /**
   * 条件组（契约 2026-10-11-dataperm-predicate-api §2.3 增量）：组内 AND、与档位行内 AND；
   * null/[] = 无条件（档位即全量语义）——upsert 全量覆盖语义下不传即清空条件，前端显式提交 []；
   * 后端校验链权威（3035 列不在清单 / 1002 操作符无效与同列重复 / 3036 矩阵 / 3037 值形态），前端同值拦截仅友好提示
   */
  predicates?: PredicateItem[]
}

/** 决策留痕分页入参（契约 §3.7）：筛选可选（账号/资源精确） */
export interface DataPermLogPageQuery {
  pageNum: number
  pageSize: number
  account?: string
  resource?: string
}

/** 模拟解释入参（契约 §3.8）：目标用户不存在/停用得 3032；resource 非法得 3034 */
export interface ExplainQuery {
  account: string
  resource: string
}

/** 我的数据范围入参（契约 §3.9）：免 @PreAuthorize（登录即可，自查本人范围） */
export interface MyScopeQuery {
  resource: string
}

/* ---- 数据权限域常量（契约 §7：禁魔法数） ---- */

/** 行范围档位（契约 §1/§7）：0 仅自己 / 1 本部门 / 2 本部门及以下 / 3 自定义集合 / 4 全部 */
export const ROW_SCOPE_SELF = 0
export const ROW_SCOPE_DEPT = 1
export const ROW_SCOPE_DEPT_AND_CHILD = 2
export const ROW_SCOPE_CUSTOM = 3
export const ROW_SCOPE_ALL = 4

/** 列动作（契约 §1/§7）：0 隐藏（VO 字段置 null）/ 1 脱敏（整值替换 ***） */
export const ACTION_HIDDEN = 0
export const ACTION_MASKED = 1

/** 列脱敏哨兵值（契约 2026-10-22-dataperm-column-visibility-api §4.3）：编辑回填检测行值 === 本常量
 * 时置空 + placeholder「已脱敏，留空保持不变」；后端 update 对该值按「不修改」处理（库值保持原值）——
 * 它永远不是合法新值（新增路径提交被后端格式校验 1002 拦截） */
export const DATAPERM_MASK = '***'

/** 规则主体类型（契约 §1/§7）：0 角色 / 1 用户 */
export const SUBJECT_ROLE = 0
export const SUBJECT_USER = 1

/** 决策留痕操作类型（契约 §6.6）：'list' 列表 / 'detail' 详情 / 'deny' 详情被拒补记 */
export const OP_LIST = 'list'
export const OP_DETAIL = 'detail'
export const OP_DENY = 'deny'

/* ---- 数据权限谓词常量（契约 2026-10-11-dataperm-predicate-api §1/§2.3/§8 + 操作符扩展契约
   2026-10-11-dataperm-operators-api §1.1/§8：禁魔法数/散落字面量） ---- */

/** 谓词操作符 name（契约 2026-10-11-dataperm-operators-api §1.1 封闭集 v2）：
 * 等于/属于/介于/大于等于/小于等于 + 大于/小于/不等于/前缀（按枚举声明序） */
export const OPERATOR_EQ = 'EQ'
export const OPERATOR_IN = 'IN'
export const OPERATOR_BETWEEN = 'BETWEEN'
export const OPERATOR_GTE = 'GTE'
export const OPERATOR_LTE = 'LTE'
export const OPERATOR_GT = 'GT'
export const OPERATOR_LT = 'LT'
export const OPERATOR_NE = 'NE'
export const OPERATOR_PREFIX = 'PREFIX'

/** 可过滤列类型（契约 §1.3）：值输入器类型驱动依据（NUMBER 数值/STRING 短文本/DATE 日期/DATETIME 日期时间） */
export const FILTER_TYPE_NUMBER = 'NUMBER'
export const FILTER_TYPE_STRING = 'STRING'
export const FILTER_TYPE_DATE = 'DATE'
export const FILTER_TYPE_DATETIME = 'DATETIME'

/** 谓词上限（契约 §1.1：后端 §2.3 校验链 3037 权威，前端同值拦截仅友好提示）：
 * PREDICATE_MAX 条件数/规则、IN_VALUE_MAX 属于值个数、STRING_VALUE_MAX 字符串值字符数 */
export const PREDICATE_MAX = 5
export const IN_VALUE_MAX = 30
export const STRING_VALUE_MAX = 50

/**
 * 操作符候选表（契约 2026-10-11-dataperm-operators-api §1.1 取代谓词契约 §1.2）：
 * 中文 label **双处冻结点**——契约 §1.1 与本前端常量两处逐字对齐，任一变更即契约变更
 * （中文同时是后端 predicateSummary/narratives 文案用字，改字会造成前后端摘要口径漂移）
 */
export const OPERATOR_OPTIONS: { value: PredicateOperator; label: string }[] = [
  { value: OPERATOR_EQ, label: '等于' },
  { value: OPERATOR_IN, label: '属于' },
  { value: OPERATOR_BETWEEN, label: '介于' },
  { value: OPERATOR_GTE, label: '大于等于' },
  { value: OPERATOR_LTE, label: '小于等于' },
  { value: OPERATOR_GT, label: '大于' },
  { value: OPERATOR_LT, label: '小于' },
  { value: OPERATOR_NE, label: '不等于' },
  { value: OPERATOR_PREFIX, label: '前缀' },
]

/**
 * 操作符×类型矩阵前端镜像 v2（契约 2026-10-11-dataperm-operators-api §1.1「适用类型」列——
 * 与后端 supports() v2 逐格一致）：NUMBER/DATE/DATETIME 八操作符（除 PREFIX）、STRING 四操作符
 * （EQ/IN/NE/PREFIX）；矩阵违例（STRING×{BETWEEN,GTE,LTE,GT,LT}、非 STRING×PREFIX）后端 3036
 * 拒绝——下拉过滤使其不可选
 */
export function operatorsForType(type: FilterColumnType): { value: PredicateOperator; label: string }[] {
  if (type === FILTER_TYPE_STRING) {
    return OPERATOR_OPTIONS.filter(
      (opt) =>
        opt.value === OPERATOR_EQ ||
        opt.value === OPERATOR_IN ||
        opt.value === OPERATOR_NE ||
        opt.value === OPERATOR_PREFIX,
    )
  }
  return OPERATOR_OPTIONS.filter((opt) => opt.value !== OPERATOR_PREFIX)
}

/** 数据权限资源标识（契约 2026-10-10-dataperm-component-api §1/§4）：审批单（bpmn 远程资源，
 * 可配列 title）——审批页 my-scope 提示条入参；资源字面量唯一声明点，页面一律引本常量 */
export const DATAPERM_RESOURCE_APPROVAL = 'bpmn_approval'

/** 数据权限资源标识（契约 2026-10-22-dataperm-column-visibility-api §3.1）：用户管理（本地资源，
 * columnOnly=true——行档位与谓词不参与求值，可配列 mobile/email）——用户管理页动态列 my-scope 入参；
 * 资源字面量唯一声明点，页面一律引本常量 */
export const DATAPERM_RESOURCE_USER = 'user'

/* ============ MQ 死信治理域（契约 2026-10-11-mq-dlq-governance-api §2/§3，新域 v1） ============ */

/**
 * 死信处置状态值域（契约 §2 字典 mq_dlq_status / 设计 D6 状态机）：契约形态为字符串 "0"-"3"——
 * 0=待处理（watch 落库态）/ 1=已重投 / 2=已忽略（终态）/ 3=已放弃（终态，重投上限自动置）；
 * 终态仅 reset（admin）可回 0 并清零 resendCount；忽略仅作用于 0 态
 */
export type MqDlqStatus = '0' | '1' | '2' | '3'

/** 死信状态字典键（契约 §2）：状态标签与状态过滤下拉的字典驱动数据源（getDictItems 消费口径） */
export const MQ_DLQ_STATUS_DICT_KEY = 'mq_dlq_status'

/**
 * 死信状态本地降级映射（契约 §2 字典 mq_dlq_status 四项镜像）：仅作字典未命中/未加载时的
 * label 展示兜底（防字典链路抖动）；tag 颜色不走字典，见 MQ_DLQ_STATUS_TAG
 */
export const MQ_DLQ_STATUS_MAP: Record<string, string> = {
  '0': '待处理',
  '1': '已重投',
  '2': '已忽略',
  '3': '已放弃',
}

/** 死信状态→tag 颜色（固定映射）：0 待处理 warning / 1 已重投 primary / 2 已忽略 info / 3 已放弃 danger */
export const MQ_DLQ_STATUS_TAG: Record<string, 'warning' | 'primary' | 'info' | 'danger'> = {
  '0': 'warning',
  '1': 'primary',
  '2': 'info',
  '3': 'danger',
}

/** 重投次数上限（设计 D6：resendCount=5 时前端 disabled；后端亦拦 3041 并自动置 3 已放弃） */
export const MQ_DLQ_RESEND_MAX = 5

/**
 * 死信台账行 VO（契约 §3.1）：分页出参行——**列表不返 body**（行多体大，详情端点取）。
 * msgKey=消息幂等键（KEYS 优先/退化 msgId）；同 msgKey 多行即重投代际链（设计 D5/D6：
 * 重投产生新 msgId，再死信落新行），前端按 msgKey 聚合做视觉提示（契约 §2，不新增接口）
 */
export interface MqDlqVo {
  id: string
  msgId: string
  /** 事务流水号（非事务消息为 null） */
  txNo: string | null
  bornTopic: string
  bornGroup: string
  watchGroup: string
  /** 消息 tag（无 tag 消息为 null，如 TX_APPROVAL_CREATE） */
  tag: string | null
  msgKey: string
  /** body 前 120 字符预览（辅助列表辨识，超长省略号） */
  bodyPreview: string | null
  /** 死信时重试投递计数（broker 口径恒 4=1 首发+3 重试，B7 实证——契约 §3.1） */
  reconsumeTimes: number
  bornTime: string
  /** 进死信时间（主排序，列表 dlq_time 倒序） */
  dlqTime: string
  status: MqDlqStatus
  resendCount: number
  lastResendTime: string | null
  operateAccount: string | null
  operateTime: string | null
}

/**
 * 死信详情 VO（契约 §3.2）：MqDlqVo 全字段 + 四增列——
 * body 原文全文（<pre> 展示，截断行尾部有截断标记）；bodyTruncated=true 时 body 已被
 * 60000 字节截断（设计 R4，前端需提示）；查行缺失 3038
 */
export interface MqDlqDetailVo extends MqDlqVo {
  body: string | null
  bodyTruncated: boolean
  createTime: string
  updateTime: string | null
}

/**
 * 死信分页查询入参（契约 §3.1）：过滤全部可选——status "0"-"3"（缺省全部）、
 * bornGroup 精确、msgKey 前后模糊（LIKE %x%）、dlqTimeBegin/End 闭区间（yyyy-MM-dd HH:mm:ss）
 */
export interface MqDlqPageQuery {
  pageNum: number
  pageSize: number
  status?: string
  bornGroup?: string
  msgKey?: string
  dlqTimeBegin?: string
  dlqTimeEnd?: string
}

/**
 * 死信来源消费组静态候选（契约 §3.1 bornGroup 值域 = 本轮 watch 覆盖的两原消费组，设计 D11 配置）：
 * 来源组过滤下拉数据源；新增 watch 组时随契约同步增项
 */
export const MQ_DLQ_BORN_GROUP_OPTIONS: string[] = ['g_bpmn_approval_create', 'g_system_approval_event']


/** ===== AI 对话（契约 2026-10-13-ai-rag-chat-api；对话入参已换轨，见下方会话契约 §6）===== */
export interface RagChatMessage {
  role: 'user' | 'assistant'
  content: string
}

export interface RagChatAnswerVo {
  answer: string
  model: string
}

/* ===== AI 对话会话管理（契约 2026-10-19-ai-chat-session-api）
   会话三端点 + 消息回显 + 对话两端点入参换轨；全端点复用 perms ai:chat:list（契约 §1）。
   AI 域出参口径同 kb 契约 §1：字段 snake_case、id/total 为 JSON number */

/** 会话 VO（契约 §2/§3，创建返回与列表行同构）：title 创建恒「新对话」，首问由服务端更新为问句前 16 字符 */
export interface ChatSessionVo {
  /** 会话 id（AI 域口径：JSON number，chat/回显/删除的引用键） */
  id: number
  title: string
  /** 创建时间 yyyy-MM-dd HH:mm:ss 字符串直显 */
  create_time: string
}

/** 回显消息（契约 §5）：该会话全部保留消息（≤100 条，时间升序旧→新）；流式中断的半截答照实回显 */
export interface SessionMessageVo {
  role: 'user' | 'assistant'
  content: string
}

/** 消息回显出参（契约 §5）：全量返回不设分页（上限放开移交后续轮） */
export interface SessionMessagesVo {
  messages: SessionMessageVo[]
}

/** 会话分页入参（契约 §3）：AI 域参数名 page/size；越界后端钳制不报错 */
export interface ChatSessionPageQuery {
  /** 页码（1 起） */
  page: number
  /** 每页条数（1..200） */
  size: number
}

/** 对话两端点入参（契约 §6 breaking 换轨）：历史不再上送——由服务端拼装落档（单源）；旧形态 {messages} 得 1001 */
export interface ChatSendPayload {
  /** 目标会话 id（必须 JSON number——数字串后端 strict 拒收 1001） */
  session_id: number
  /** 本次提问（1..4000 字符，strip 后非空） */
  question: string
}

/* ===== AI 知识库管理（契约 2026-10-14-ai-kb-api）
   AI 域出参口径与 Java 域不同（契约 §1）：字段 snake_case、id/total 为 JSON number
   （Python 域不做 Long→String）、时间 yyyy-MM-dd HH:mm:ss 字符串——勿按 Long→String 口径消费 ===== */

/**
 * AI 域分页容器（契约 §1，§4/§7 分页端点出参）：total 为 number，不复用 Java 域
 * PageResult<T>（其 total 为 string）——分页组件可直接消费，无需 Number() 转换
 */
export interface AiPageResult<T> {
  total: number
  rows: T[]
}

/**
 * 知识库 VO（契约 §4，2026-10-15 列表管理轮修订）：管理页表格行，
 * 分页 id 倒序（新建库居首）、软删不可见；不含库级计数（契约拍板：不显示文档数/分块数）
 */
export interface KbVo {
  /** 知识库 id（AI 域口径：JSON number，契约 §1） */
  id: number
  name: string
  /** 描述信息；DDL 列可空故可为 null（表格降级显示「暂无描述」） */
  description: string | null
  /** 创建时间 yyyy-MM-dd HH:mm:ss 字符串直显（列表管理轮 additive 补列） */
  create_time: string
}

/**
 * 知识库文件 VO（契约 §7）：文件抽屉表格行，文件 id 倒序；
 * file_split_type 值域 "parent-child"（父子分片），预留 "recursion"（递归分片）；
 * create_time 为 yyyy-MM-dd HH:mm:ss 字符串直显；
 * file_chunk_size/file_chunk_overlap 为 additive 补列（增量新增）
 * （该文件当前快照值，旧消费方忽略即兼容）——重新向量化参数弹窗的预填数据源
 */
export interface KbFileVo {
  /** 文件 id（AI 域口径：JSON number，契约 §1） */
  id: number
  file_name: string
  file_split_type: string
  create_time: string
  /** 子块分片大小·当前快照（契约 §7 additive）：随重新向量化（§8）成功更新为最新生效参数 */
  file_chunk_size: number
  /** 子块重叠大小·当前快照（契约 §7 additive）：同上 */
  file_chunk_overlap: number
}

/**
 * 新建知识库入参（契约 §2）：name 1..50 必填唯一（活记录重名或墓碑占键得 5003）；
 * description ≤500 必填（契约拍板口径：DDL 列可空、必填由入参层表达）
 */
export interface CreateKbPayload {
  name: string
  description: string
}

/**
 * 知识库分页入参（契约 §4）：AI 域参数名 page/size（非 Java 域 pageNum/pageSize）；
 * name 可选——包含匹配语义，不传或空串 = 不过滤全量分页；越界后端钳制不报错
 */
export interface KbPageQuery {
  /** 页码（1 起） */
  page: number
  /** 每页条数（1..200） */
  size: number
  /** 名称搜索（可选，包含匹配；超 50 字后端 1001） */
  name?: string
}

/**
 * 编辑知识库入参（契约 §5）：name + description 全量覆盖语义（双必填，无部分更新通道），
 * 与创建 §2 同口径；改名为他库现有名得 5003（保持自身当前名放行）
 */
export interface UpdateKbPayload {
  name: string
  description: string
}

/**
 * 文件重新向量化入参（契约 §8）：
 * 两分片参数可选——不传 = 沿用该文件快照值（覆盖换 embedding 模型后原参刷新场景）；
 * chunk_size 整数 1..499（上限因父块固定 500、子块必须更小）、chunk_overlap 整数 ≥0
 * 且须小于**生效的** chunk_size（含只传其一的组合，后端 service 对生效值判定，违例 1001）
 */
export interface ReembedPayload {
  /** 目标文件 id（≥1；文件行自带库归属，端点不收 kb_id） */
  file_id: number
  chunk_size?: number
  chunk_overlap?: number
}

/* ===== AI 知识库授权（契约 2026-10-18-kb-permission-api，权限标识复用 ai:kb:update 零新增） ===== */

/**
 * 知识库授权回显 VO（kb-perm 契约 §2，perms ai:kb:update）：按主体类型分三组的
 * 当前全部授权行。注意 id 类型换轨（契约 §1 专段）：本 VO 三数组为 AI 域 JSON number，
 * 而选择器数据源（system 域 subject-options / dept/tree）出参 id 为 string（Java
 * Long→String）——弹窗内回显 Number→String 进勾选态、提交前 String→Number 转换
 */
export interface KbPermsVo {
  /** 被授权角色 id 集合（sys_role.id）；无则 [] */
  role_ids: number[]
  /** 被授权部门 id 集合（sys_dept.id，仅被勾选节点——含子树语义由服务端求值侧生效）；无则 [] */
  dept_ids: number[]
  /** 被授权用户 id 集合（sys_user.id）；无则 [] */
  user_ids: number[]
}

/**
 * 保存知识库授权入参（kb-perm 契约 §3）：全量覆盖语义（按 kb_id 物理删全部旧行后批插，
 * 同一事务）；三数组可选缺省 []，全空/不传 = 清空授权（库回落「仅创建者+豁免者」可见）；
 * 每元素整数 ≥1、每数组 ≤100（后端 1001 权威，前端友好提示）；重复元素服务端静默去重
 */
export interface KbPermsSavePayload {
  role_ids?: number[]
  dept_ids?: number[]
  user_ids?: number[]
}

/* ===== 用户表格列配置（契约 2026-10-23-table-config-api，登录即可、零新增权限标识） ===== */

/**
 * 表格列配置项（契约 §2.1）：数组顺序即列序；width null=未自定义（用页面列定义默认宽）。
 * key = VO 字段名（如 account/dictName），与数据权限 columnKey 同一命名空间；
 * 锁列（选择列/操作列）永不出现（保存时前端已过滤）
 */
export interface TableColumnConfig {
  /** 列标识（字符集 [A-Za-z0-9_]，长度 ≤32） */
  key: string
  /** true=显示 / false=用户自选隐藏 */
  visible: boolean
  /** 列宽 px（40-1000 整数）；null=未自定义 */
  width: number | null
}

/** 表格配置 VO（契约 §2.1）：GET 无配置时 data=null（前端按页面默认列序渲染） */
export interface TableConfigVo {
  columns: TableColumnConfig[]
}

/** 保存表格配置 payload（契约 §2.2）：整体覆盖（upsert 幂等） */
export interface TableConfigSavePayload {
  columns: TableColumnConfig[]
}

/** 表格标识（契约 §1 声明点唯一）：页面一律引常量，禁字面量——用户管理页 */
export const TABLE_KEY_USER = 'system:user'
/** 表格标识（契约 §1 声明点唯一）：数据字典页 */
export const TABLE_KEY_DICT = 'system:dict'

/* ===== 平台 Agent 管理（契约 2026-10-29-agent-platform-api）
   管理面 §2 八端点（perms ai:agent:list/add/update/delete）+ 运行面 §3 两端点与
   会话面 §4 四端点（perms ai:agent:run）。AI 域出参口径同 kb 契约 §1：字段 snake_case、
   id/total 为 JSON number（非 Java 域 Long→String）、分页查询参数名 page/size。
   流式端点 §3.2 帧协议逐字沿 RAG 对话母契约——前端 utils/sse.ts 零改动直接复用。
   2026-10-31 修订（agent 绑定 MCP 服务轮）：§2.1/§2.2/§2.3/§2.4 增 mcp_server_ids
   相关字段、新增 §2.8 绑定选项端点（修订记录见契约 §8） */

/**
 * 智能体列表行 VO（契约 §2.1）：分页 id 倒序、软删不可见；
 * status 语义 0=启用 1=停用；tool_names 为生效工具显示名（2026-10-31 修订：合并展开 =
 * 直接绑定 ∪ MCP 服务级绑定展开，仅可见工具——已发布且归属 server 启用未删，同一工具
 * 双路径绑定不重复；空数组=纯对话 agent）；
 * 列表行不含 system_prompt/tool_ids/mcp_server_ids——编辑回显须走 §2.3 详情端点
 */
export interface AgentSummaryVo {
  /** 智能体 id（AI 域口径：JSON number） */
  id: number
  name: string
  /** 描述；可 null */
  description: string | null
  /** LLM 采样温度（0~2） */
  temperature: number
  status: number
  tool_names: string[]
  /** yyyy-MM-dd HH:mm:ss 或 null */
  create_time: string | null
  /** yyyy-MM-dd HH:mm:ss 或 null */
  update_time: string | null
}

/**
 * 智能体详情 VO（契约 §2.3）：列表行全字段 + 提示词/两类绑定 id/配置版本；
 * config_version 每次成功编辑 SQL 原子 +1（运行时缓存失效键，前端仅回显展示值不消费）。
 * 2026-10-31 修订：tool_ids/mcp_server_ids 均为纯绑定行（配置事实，不做可见性过滤——
 * 工具停用/失效、server 停用/软删不改变「绑了什么」）
 */
export interface AgentDetailVo extends AgentSummaryVo {
  system_prompt: string
  /** 绑定工具 id 集（ai_tool.id）；编辑提交原样回传 */
  tool_ids: number[]
  /** 绑定 MCP 服务 id 集（ai_mcp_server.id，升序）；编辑提交原样回传 */
  mcp_server_ids: number[]
  /** 绑定 MCP 服务名（按绑定行 join server 行取名，软删 server 名照回——台账完整） */
  mcp_server_names: string[]
  config_version: number
}

/**
 * 创建智能体入参（契约 §2.2）：name 唯一（重名/墓碑占键 5016）；
 * tool_ids 可选默认 []，含无效项 5017（服务端去重）；mcp_server_ids 订阅语义
 * （2026-10-31 修订）：该 server 名下已发布工具全部进入 agent 工具面，停用行可绑
 * （预绑定，运行期静默过滤），软删/不存在项 5029
 */
export interface CreateAgentPayload {
  name: string
  system_prompt: string
  /** 可选 ≤512 */
  description?: string
  /** 可选，默认 0.7，0 ≤ x ≤ 2 */
  temperature?: number
  tool_ids?: number[]
  /** 可选默认 []（服务端去重） */
  mcp_server_ids?: number[]
}

/**
 * 编辑智能体入参（契约 §2.4）：与创建同构 + status 必填；全量覆盖语义
 * （不传字段=清空/回默认）——前端恒提交完整表单；每次成功编辑 config_version +1
 */
export interface UpdateAgentPayload extends CreateAgentPayload {
  /** 0=启用 1=停用 */
  status: number
}

/**
 * 工具注册表 VO（契约 §2.6）：只读不分页（量级个位数）、管理面不提供编辑；
 * required_perms 空数组=登录即可；description 与注入 LLM 的 doc 同源
 */
export interface ToolVo {
  /** 工具 id（ai_tool.id） */
  id: number
  /** 工具标识（对齐 MCP 工具名，如 system_query_users） */
  tool_key: string
  /** 显示名 */
  name: string
  description: string
  /** 所需权限标识（空数组=登录即可） */
  required_perms: string[]
}

/**
 * MCP 服务绑定选项 VO（契约 §2.8，2026-10-31 新增）：编辑弹窗「MCP 服务」多选的
 * 选项源；只读不分页（id 升序），仅启用未软删行（停用行不可作为新绑定选项，
 * 已绑定的停用行回显走 §2.3 详情）；字段收窄无 url/凭据——只需 ai:agent:list 权限，
 * 不依赖 ai:mcp:list
 */
export interface AgentMcpServerOptionVo {
  /** MCP 服务 id（ai_mcp_server.id，AI 域口径：JSON number） */
  id: number
  /** 服务名（大写蛇形，如 SYSTEM） */
  name: string
  /** 备注；可 null */
  description: string | null
  /** 名下已发布（status=1）工具数；0 也列出（订阅语义——绑定后出工具即自动生效） */
  published_tool_count: number
}

/**
 * 运行日志内工具调用明细（契约 §2.7 tool_calls 项）：arguments 为工具入参原对象
 */
export interface RunToolCallVo {
  tool_key: string
  arguments: object
  /** 工具调用是否成功 */
  ok: boolean
  /** 失败原因；成功为 null */
  error: string | null
}

/**
 * 运行日志行 VO（契约 §2.7）：时间倒序分页；
 * status 语义 0=成功 1=失败（失败=异常终止；模型对工具错误的正常转述属成功）
 */
export interface RunLogVo {
  id: number
  /** 会话 id */
  session_id: number
  /** 运行者用户 id（跨库昵称不做，展示账号由前端按需另查——本页直显 id） */
  user_id: number
  status: number
  /** 工具调用明细（无工具运行为空数组） */
  tool_calls: RunToolCallVo[]
  /** 失败摘要（不含 key 与上游原文）；成功为 null */
  error_msg: string | null
  /** 耗时毫秒 */
  duration_ms: number
  /** 运行结束落库时间 */
  create_time: string
}

/**
 * 智能体会话 VO（契约 §4）：创建返回与列表行同构；
 * title 创建恒「新对话」，首问后服务端取前 16 字符更新
 */
export interface AgentSessionVo {
  /** 会话 id（AI 域口径：JSON number） */
  id: number
  /** 归属智能体 id */
  agent_id: number
  title: string
  /** 创建时间 yyyy-MM-dd HH:mm:ss 字符串直显 */
  create_time: string
}

/**
 * 智能体会话消息回显出参（契约 §4）：全量时间升序 ≤100 条；
 * 消息项结构与 RAG 会话回显同构（role/content 两字段），复用 SessionMessageVo
 */
export interface AgentSessionMessagesVo {
  messages: SessionMessageVo[]
}

/**
 * 非流式运行出参（契约 §3.1）：answer 为完整回答、model 为实际模型名；
 * 流式 §3.2 出参为 SSE 帧流（utils/sse.ts 通道，非本类型）
 */
export interface AgentAnswerVo {
  answer: string
  model: string
}

/**
 * 运行两端点入参（契约 §3）：session_id 须归属当前用户且属于路径 agent_id
 * （5019 会话不存在 / 5020 访问被拒）；question 1..4000
 */
export interface AgentRunPayload {
  /** 目标会话 id（必须 JSON number） */
  session_id: number
  question: string
}

/** 智能体分页入参（契约 §2.1）：AI 域参数名 page/size；name 可选包含匹配（≤50 字符） */
export interface AgentPageQuery {
  /** 页码（1 起） */
  page: number
  /** 每页条数（1..200，越界后端钳制不报错） */
  size: number
  /** 名称搜索（可选，包含匹配；仅非空时携带） */
  name?: string
}

/** 运行历史分页入参（契约 §2.7）：同智能体分页口径（无 name 过滤） */
export interface AgentRunsPageQuery {
  page: number
  size: number
}

/** 智能体会话分页入参（契约 §4）：同 AI 域 page/size 口径 */
export interface AgentSessionPageQuery {
  page: number
  size: number
}

/* ===== MCP Server 配置化管理（契约 2026-10-30-mcp-server-mgmt-api）
   管理面九端点（§0/§2，perms ai:mcp:list/add/update/delete/sync）。AI 域出参口径同
   agent 契约 §0：字段 snake_case、id/total 为 JSON number、分页参数名 page/size */

/**
 * MCP 服务列表行 VO（契约 §2.1）：分页 id 倒序、软删不可见；
 * status 语义 0=启用 1=停用；is_builtin=1 为内置平台服务（删除/改名受限）；
 * tool_counts 为实时聚合摘要串「草稿/已发布/失效」（如 "1/2/0"）；
 * 列表行不含 headers/credential_headers/timeout_ms——编辑回显须走 §2.3 详情端点
 */
export interface McpServerSummaryVo {
  /** MCP 服务 id（AI 域口径：JSON number） */
  id: number
  /** 服务名（大写蛇形 ^[A-Z][A-Z0-9_]{1,29}$；SYSTEM 为内置占用） */
  name: string
  /** 管理备注；可 null */
  description: string | null
  /** MCP 端点完整地址 */
  url: string
  /** http / sse（stdio 后端 5022 拒绝） */
  transport: string
  /** 1=内置平台服务（删除/改名受限 5022） */
  is_builtin: number
  /** 0=启用 1=停用（停用后其工具对 agent 运行不可见） */
  status: number
  /** 工具计数摘要「草稿/已发布/失效」 */
  tool_counts: string
  /** yyyy-MM-dd HH:mm:ss 或 null */
  create_time: string | null
  /** yyyy-MM-dd HH:mm:ss 或 null */
  update_time: string | null
}

/**
 * MCP 服务详情 VO（契约 §2.3）：列表行全字段 + 请求头两组与超时；
 * credential_headers 只回显键名映射，不含 .env 真值（凭据红线）
 */
export interface McpServerDetailVo extends McpServerSummaryVo {
  /** 非敏感静态请求头（字面值）；详情未配置时后端给空对象 */
  headers: Record<string, string>
  /** 凭据请求头 {header名: .env键名}——只存键名，真值在 .env */
  credential_headers: Record<string, string>
  /** 单次调用超时毫秒（1000..120000） */
  timeout_ms: number
}

/**
 * 创建 MCP 服务入参（契约 §1/§2.2）：JSON 导入格式（canonical mcpServers 条目为基底）；
 * name 全局唯一（重名 5023）；transport 省略=按 url 推断、stdio → 5022；
 * credential_headers 值必须匹配 ^CLOUD_BASE_AI_MCP__SERVERS__[A-Z0-9_]+__[A-Z0-9_]+$（违例 1001）
 */
export interface CreateMcpServerPayload {
  /** 必填 2..30，^[A-Z][A-Z0-9_]{1,29}$ */
  name: string
  /** 必填 ≤512，http(s) URL */
  url: string
  /** 可选 ≤512 */
  description?: string
  /** 可选 http|sse（省略=按 url 推断） */
  transport?: string
  /** 可选，非敏感静态请求头（secret/token 必须走 credential_headers） */
  headers?: Record<string, string>
  /** 可选，{header名: .env键名}——只传键名 */
  credential_headers?: Record<string, string>
  /** 可选 1000..120000，默认 30000 */
  timeout_ms?: number
  /** 可选默认 0（0=启用 1=停用） */
  status?: number
}

/**
 * 编辑 MCP 服务入参（契约 §2.4）：与创建同构 + status 必填；全量覆盖语义。
 * 内置行（is_builtin=1）name 不可改（改名 5022），其余字段可编辑
 */
export interface UpdateMcpServerPayload extends CreateMcpServerPayload {
  /** 0=启用 1=停用（编辑必填） */
  status: number
}

/**
 * 保存前连通测试入参（契约 §2.6）：§1 配置对象 + 平台鉴权开关；
 * platform_auth=true 按内置服务双主体注入调用方 JWT + 服务密钥（测平台 /mcp 端点用）
 */
export interface TestMcpConfigPayload extends CreateMcpServerPayload {
  /** 默认 false */
  platform_auth?: boolean
}

/**
 * 连通测试出参（契约 §2.6）：失败不走本出参（5025/5026/1001 走 R 错误分支）；
 * 连通成功但清单为空是合法结果（ok=true, tool_count=0）
 */
export interface McpTestResultVo {
  ok: boolean
  /** 远端 tools/list 工具总数 */
  tool_count: number
  /** 前 5 个工具名 */
  sample_tools: string[]
  /** 恒 null（失败走 R 错误分支，本字段保留对齐契约形态） */
  error: string | null
}

/**
 * 工具同步报告（契约 §2.7）：updated 含失效复活回退草稿的行；
 * conflicts 为与其他 server 撞 tool_key 而跳过的工具名清单（空数组=无冲突）；
 * 同步失败（5021/5024/5025/5026）库内零变更
 */
export interface McpSyncReportVo {
  added: number
  updated: number
  missing: number
  conflicts: string[]
}

/**
 * 工具清单行 VO（契约 §2.8）：管理面（含草稿/失效），不分页；
 * status 语义 0=草稿 1=已发布 2=已失效；input_schema 同步自 server
 * （注入 LLM 的 doc 同源）；required_perms 空数组=登录即可
 */
export interface McpToolManageVo {
  /** 工具 id（ai_tool.id） */
  id: number
  /** 工具标识（=server 上报名，原名直存不加前缀） */
  tool_key: string
  /** 显示名（初始=tool_key，审核时可改） */
  name: string
  /** 工具描述（同步自 server） */
  description: string
  /** 入参 JSON Schema（同步自 server） */
  input_schema: object
  /** 所需权限（空数组=登录即可；审核时配置） */
  required_perms: string[]
  /** 0=草稿 1=已发布 2=已失效 */
  status: number
  /** 归属服务 id */
  server_id: number
  /** 归属服务名 */
  server_name: string
  /** 登记时间 yyyy-MM-dd HH:mm:ss 或 null */
  create_time: string | null
  /** 最近同步/审核时间 yyyy-MM-dd HH:mm:ss 或 null */
  update_time: string | null
}

/**
 * 工具审核入参（契约 §2.9）：required_perms 必填（可空数组=登录即可），
 * 每项 ≤100 字符、≤5 项、须匹配 ^[a-z]+:[a-zA-Z]+:[a-zA-Z]+$；
 * name 不传=不改；description/input_schema 以同步为准不可经本端点修改
 */
export interface ReviewMcpToolPayload {
  required_perms: string[]
  /** 可选 ≤50，显示名 */
  name?: string
}

/** MCP 服务分页入参（契约 §2.1）：AI 域参数名 page/size；name 可选包含匹配（≤30 字符） */
export interface McpServerPageQuery {
  /** 页码（1 起） */
  page: number
  /** 每页条数（1..200，越界后端钳制不报错） */
  size: number
  /** 服务名搜索（可选，包含匹配；仅非空时携带） */
  name?: string
}

/** 工具清单入参（契约 §2.8）：不分页；server_id/status 均可选过滤 */
export interface McpToolListQuery {
  /** 过滤某 server；不传=全部 */
  server_id?: number
  /** 0=草稿 1=已发布 2=已失效；不传=全部 */
  status?: number
}

/* ===== MCP Server 用户授权（契约 2026-10-30-mcp-server-permission-api，权限标识复用 ai:mcp:update 零新增） ===== */

/**
 * MCP 服务授权回显 VO（契约 §2，perms ai:mcp:update）：按主体类型分三组的当前全部授权行。
 * 注意 id 类型换轨（沿 kb-perm 契约同款）：本 VO 三数组为 AI 域 JSON number，而选择器
 * 数据源（system 域 subject-options / dept/tree）出参 id 为 string（Java Long→String）——
 * 弹窗内回显 Number→String 进勾选态、提交前 String→Number 转换
 */
export interface McpServerPermsVo {
  /** 被授权角色 id 集合（sys_role.id）；无则 [] */
  role_ids: number[]
  /** 被授权部门 id 集合（sys_dept.id，仅被勾选节点——子树语义由服务端求值侧生效）；无则 [] */
  dept_ids: number[]
  /** 被授权用户 id 集合（sys_user.id）；无则 [] */
  user_ids: number[]
}

/**
 * 保存 MCP 服务授权入参（契约 §3）：全量覆盖语义（按 server_id 物理删全部旧行后批插，
 * 同一事务）；三数组可选缺省 []，全空/不传 = 清空授权（服务回到默认拒绝，仅持 ai:mcp:list
 * 豁免者可用）；每元素整数 ≥1 且必须 JSON number（数字串拒收）、每数组 ≤100（后端 1001
 * 权威，前端友好提示同值）；重复元素服务端静默去重
 */
export interface McpServerPermsSavePayload {
  role_ids?: number[]
  dept_ids?: number[]
  user_ids?: number[]
}

/* ============ 通知中心域（契约 2026-11-08-notify-api §1-§3） ============ */

/** 消息类型（契约 §1.1 type 字段）：1=公告 2=提醒；标签/下拉共用映射 */
export const NOTIFY_TYPE_MAP: Record<number, string> = {
  1: '公告',
  2: '提醒',
}

/**
 * 消息级别（契约 §1.1 level 字段）：0=普通 1=重要 2=紧急。
 * tag 颜色与弹框样式共用值域——NOTIFY_LEVEL_TAG 管列表/下拉色点，
 * 弹框 (type, duration) 映射在 notify store（0:(info,4500) / 1:(warning,8000) / 2:(error,常驻)）
 */
export const NOTIFY_LEVEL_MAP: Record<number, string> = {
  0: '普通',
  1: '重要',
  2: '紧急',
}

/** 消息级别→tag 颜色（固定映射）：0 普通 info / 1 重要 warning / 2 紧急 danger */
export const NOTIFY_LEVEL_TAG: Record<number, 'info' | 'warning' | 'danger'> = {
  0: 'info',
  1: 'warning',
  2: 'danger',
}

/** 已读标记（契约 §3.2 readFlag 字段）：0=未读 1=已读（单状态口径） */
export const NOTIFY_READ_MAP: Record<number, string> = {
  0: '未读',
  1: '已读',
}

/**
 * 通知模板 VO（契约 §1.1，列表与详情共用同构）：type 1公告 2提醒 / level 0普通 1重要 2紧急；
 * isBuiltin 1=内置模板（禁删可改，删除按钮置灰——后端 3049 亦拦）0=用户创建；
 * titleTemplate/contentTemplate 含 `${var}` 占位符（发送弹窗前端解析生成变量表单）
 */
export interface NotifyTemplateVo {
  id: string
  code: string
  name: string
  titleTemplate: string
  contentTemplate: string
  type: number
  level: number
  /** 变量说明（人工维护文档文本，可空串） */
  variablesDesc: string
  isBuiltin: number
  createBy: string
  createTime: string
  updateTime: string
}

/**
 * 模板分页查询入参（契约 §1.1）：name/code 均为模糊匹配，type 精确（1/2）；三项全可选
 */
export interface NotifyTemplatePageQuery {
  pageNum: number
  pageSize: number
  name?: string
  code?: string
  type?: number
}

/**
 * 新增模板入参（契约 §1.3）：code 2-50 位且 `^[a-z][a-z0-9_]*$`（小写下划线编码）；
 * titleTemplate 1-100 / contentTemplate 1-1000 / variablesDesc ≤500 可空；撞 code 得 3043
 */
export interface NotifyTemplateSavePayload {
  code: string
  name: string
  titleTemplate: string
  contentTemplate: string
  type: number
  level: number
  variablesDesc: string
}

/** 修改模板入参（契约 §1.4）：新增全字段 + id 置首；code 可改（同样查重 3043），不存在 3044 */
export interface NotifyTemplateEditPayload extends NotifyTemplateSavePayload {
  id: string
}

/**
 * 发送通知入参（契约 §2.1）：receiverType 1按用户（userIds 必填非空）2按角色（roleIds
 * 必填非空）3全员；variables 键须匹配 `^[a-zA-Z][a-zA-Z0-9_]*$`（缺失必填变量 3045，
 * 多余忽略）；linkUrl 前端相对路由（非空必须 / 开头），null=纯展示
 */
export interface NotifySendRequest {
  templateId: string
  receiverType: number
  userIds?: string[]
  roleIds?: string[]
  variables?: Record<string, string>
  linkUrl?: string
}

/** 发送结果 VO（契约 §2.1）：receiverCount=实际展开收件人数（剔除无效用户后） */
export interface NotifySendResultVo {
  messageId: string
  receiverCount: number
}

/**
 * 未读摘要 VO（契约 §3.1，30s 轮询唯一接口）：unreadCount 为 Long→String（消费侧 Number()）；
 * latestId 是水位锚——无任何收件="0"，变化才拉 §3.2 弹框（增量去重依据）
 */
export interface NotifySummaryVo {
  unreadCount: string
  latestId: string
}

/**
 * 我的消息行 VO（契约 §3.2，按收件行 id 倒序）：id 是**收件行ID**（已读操作目标，
 * 非 messageId）；title/content 为发送时快照；linkUrl null=纯展示；sendTime=主表创建时间
 */
export interface NotifyUserMessageVo {
  id: string
  messageId: string
  title: string
  content: string
  type: number
  level: number
  linkUrl: string | null
  readFlag: number
  readTime: string | null
  sendTime: string
}

/** 我的消息分页查询入参（契约 §3.2）：type 1公告 2提醒 / readFlag 0未读 1已读，均可选 */
export interface NotifyUserMessagePageQuery {
  pageNum: number
  pageSize: number
  type?: number
  readFlag?: number
}

/* ===== inner 面共享密钥管理（契约 2026-11-09-inner-secret-admin-api）===== */

/**
 * 密钥状态（契约 §0 status 枚举）：1 生效中 / 2 重叠期（已有继任者，仍被接受）/
 * 3 已过期 / 4 已作废（终态——追加式流水无删除）
 */
export const INNER_SECRET_STATUS_MAP: Record<number, string> = {
  1: '生效中',
  2: '重叠期',
  3: '已过期',
  4: '已作废',
}

/** 密钥状态→tag 颜色（契约 §0 固定映射）：1 success / 2 warning / 3 info / 4 danger */
export const INNER_SECRET_STATUS_TAG: Record<number, 'success' | 'warning' | 'info' | 'danger'> = {
  1: 'success',
  2: 'warning',
  3: 'info',
  4: 'danger',
}

/** 密钥来源（契约 §0 source 枚举）：1 定时任务（createBy=handler 名）/ 2 手动操作 */
export const INNER_SECRET_SOURCE_MAP: Record<number, string> = {
  1: '定时任务',
  2: '手动操作',
}

/**
 * inner 密钥行 VO（契约 §1，列表 id 倒序追加式流水——含已过期/已作废行）：
 * secretMask 恒掩码形态（`****`+尾 4 字符）；契约红线：任何接口任何字段永不返回密钥明文
 */
export interface InnerSecretVo {
  id: string
  /** 轮换代数（场景内单调递增） */
  seq: number
  status: number
  secretMask: string
  source: number
  activateTime: string
  expireTime: string
  /** 退场时间：未被顶替为 null */
  retireTime: string | null
  createBy: string
  createTime: string
}

/** 密钥分页查询入参（契约 §1）：status 精确过滤（1/2/3/4）可选 */
export interface InnerSecretPageQuery {
  pageNum: number
  pageSize: number
  status?: number
}

/** 作废入参（契约 §4 RevokeRequest）：id 取列表行 */
export interface RevokePayload {
  id: string
}

/**
 * 轮换状态卡 VO（契约 §2，只读）：validityHours/overlapSeconds/leadHours 是 Nacos
 * `cloud.inner.rotation.*` 运维参数回显（无编辑端点，界面只读展示）；
 * redisVersion 是 Redis 活跃集 version（键缺失 null）；redisConsistent=false 表示
 * 发布落后——轮换任务一分钟内自愈重发，状态卡提示「等待自动重发」
 */
export interface InnerSecretStatusVo {
  validityHours: number
  overlapSeconds: number
  leadHours: number
  /** 最新生效代数（无生效密钥=0） */
  currentSeq: number
  /** 活跃集行数（status∈{1,2} 且未到退场时刻，通常 1-2） */
  activeCount: number
  /** 预计下次轮换时刻（=最新生效行 expireTime − lead；无生效行 null） */
  nextRotationTime: string | null
  redisVersion: number | null
  redisConsistent: boolean
}

/* ===== 异步任务组件管理面（契约 2026-12-03-async-task-component-api §2-§7、§10）===== */

/** 任务状态字面量（契约 §10 状态机）：状态列/按钮显隐/轮询判定统一引用，禁散落魔法数 */
export const TASK_STATUS_QUEUED = 0
export const TASK_STATUS_RUNNING = 1
export const TASK_STATUS_SUCCESS = 2
export const TASK_STATUS_FAILED = 3
export const TASK_STATUS_CANCELED = 4

/** 任务状态文案（契约 §10 枚举）：0 排队 1 执行中 2 成功 3 失败(含超时) 4 已取消 */
export const TASK_STATUS_MAP: Record<number, string> = {
  [TASK_STATUS_QUEUED]: '排队',
  [TASK_STATUS_RUNNING]: '执行中',
  [TASK_STATUS_SUCCESS]: '成功',
  [TASK_STATUS_FAILED]: '失败',
  [TASK_STATUS_CANCELED]: '已取消',
}

/** 任务状态→tag 颜色（固定映射）：排队 info / 执行中 warning / 成功 success / 失败 danger / 已取消 info */
export const TASK_STATUS_TAG: Record<number, 'info' | 'warning' | 'success' | 'danger'> = {
  [TASK_STATUS_QUEUED]: 'info',
  [TASK_STATUS_RUNNING]: 'warning',
  [TASK_STATUS_SUCCESS]: 'success',
  [TASK_STATUS_FAILED]: 'danger',
  [TASK_STATUS_CANCELED]: 'info',
}

/**
 * 异步任务行 VO（契约 §2）：taskId 为字符串（Long→String）；progress 0-100；
 * 活动态（排队/执行中）行由页面 2 秒轮询刷新，终态行字段不再变化；
 * bizKey/phase/errorMsg/createTime/startTime/finishTime 可空（null 展示为 -）。
 * 类型名带 Async 前缀：与 bpmn 待办 TaskVo 同名会触发接口声明合并（字段集不同即报错），
 * 两套 VO 必须各自独立
 */
export interface AsyncTaskVo {
  taskId: string
  taskType: string
  /** 业务幂等键（提交可不传） */
  bizKey: string | null
  status: number
  progress: number
  /** 执行阶段描述（handler 上报，如 批处理中） */
  phase: string | null
  retryCount: number
  maxRetries: number
  errorMsg: string | null
  submitBy: string
  submitSource: string
  createTime: string | null
  startTime: string | null
  finishTime: string | null
}

/**
 * 异步任务详情 VO（契约 §3）= 行全字段 + 提交/执行细节：params/result 为 JSON 原文
 * （前端解析失败兜底原文展示）；cancelRequested 1=执行中已请求取消（协作式，
 * handler 下一检查点生效后转已取消）；executorId 认领执行器标识（未认领 null）
 */
export interface AsyncTaskDetailVo extends AsyncTaskVo {
  params: string | null
  result: string | null
  timeoutSeconds: number
  cancelRequested: number
  executorId: string | null
}

/** 异步任务分页查询入参（契约 §2）：status 精确（0-4）/ taskType / submitBy 均可选，rows 按提交时间倒序 */
export interface AsyncTaskPageQuery {
  pageNum: number
  pageSize: number
  status?: number
  taskType?: string
  submitBy?: string
}

/**
 * 演示任务提交入参（契约 §7，端点在 cloud-system）：total 模拟处理条数 1-10000 默认 100；
 * failPercent 注入失败百分比 0-100 默认 0（>0 时任务在约该进度处失败，验证重试/告警链路）
 */
export interface DemoSubmitPayload {
  total?: number
  failPercent?: number
}

/** 任务提交结果（契约 §7）：taskId 为后续查询/取消/重试凭据（字符串） */
export interface TaskSubmitResult {
  taskId: string
}

/* ===== 聚合服务工作台（契约 2026-11-14-aggregate-workbench-api）===== */

/**
 * 段状态码常量（契约 §2，与整体 code 同语义空间）：前端判断口径统一为
 * section.status === SECTION_STATUS_OK；msg 是给人看的文案，禁止用于逻辑判断
 */
export const SECTION_STATUS_OK = 200
/** 段无权限（聚合层段准入预判不通过或下游 403）——工作台消费口径：整卡隐藏 */
export const SECTION_STATUS_FORBIDDEN = 7001
/** 段下游失败（降级/超时/非 200/403 码）——工作台消费口径：保留卡片、空态区展示段 msg */
export const SECTION_STATUS_DOWNSTREAM_FAILED = 7002

/**
 * 聚合段对象（契约 §1.2，三段同构仅 data 类型不同）：status ≠ 200 时 data 恒为 null，
 * 消费侧只允许在 status===200 分支解引用 data；msg 可直接展示在空态区（转译表见契约 §2）
 */
export interface AggregateSectionVo<T> {
  /** 段状态码（取值见上方 SECTION_STATUS_* 常量） */
  status: number
  /** 段状态说明文案（正常为「操作成功」；失败为可读原因，如「cloud-bpmn 服务不可用」） */
  msg: string
  /** 段数据；status ≠ 200 时恒为 null */
  data: T | null
}

/**
 * 工作台聚合 VO（契约 §1.2）：三段并置、各自带段级状态，单请求替代工作台页多服务拼装。
 * 段数据类型复用下游既有定义（TaskVo/ApprovalVo/NotifySummaryVo，字段冻结镜像声明见契约 §3——
 * 提供方改出参字段须同步该节）；todo/approval 段为分页形态（聚合取数固定 pageNum=1&pageSize=5，
 * rows ≤5 条）；notify 段为未读摘要
 */
export interface WorkbenchVo {
  /** 我的待办段（cloud-bpmn，perms bpmn:task:list） */
  todo: AggregateSectionVo<PageResult<TaskVo>>
  /** 我的审批段（cloud-bpmn，perms bpmn:approval:list） */
  approval: AggregateSectionVo<PageResult<ApprovalVo>>
  /** 未读通知摘要段（cloud-system，登录即可） */
  notify: AggregateSectionVo<NotifySummaryVo>
}

/* ===== 聚合服务异步任务总览（契约 2026-12-03-async-task-component-api §8）===== */

/**
 * 各状态计数（契约 §8 AsyncTaskCountVo）：计数是 JSON number（与分页 total 的 Long→String 口径
 * 不同，计数无精度问题）；终态计数受各服务保留期清理约束（默认 30 天内的行）
 */
export interface AsyncTaskCountVo {
  queued: number
  running: number
  success: number
  failed: number
  canceled: number
  /** 五者之和 */
  total: number
}

/** 服务摘要（契约 §6 / §8 AsyncTaskSummaryVo）= 计数 + 提供方服务名；每个接入任务组件的服务一份 */
export interface AsyncTaskSummaryVo extends AsyncTaskCountVo {
  /** 提供方服务名（spring.application.name） */
  service: string
}

/**
 * 总览聚合的服务段（契约 §8 AsyncTaskSectionVo）：通用段结构（status/msg/data）之上加 service/gatewayPath；
 * status ≠ 200 时 data 恒 null，只允许在 200 分支解引用计数
 */
export interface AsyncTaskSectionVo extends AggregateSectionVo<AsyncTaskSummaryVo> {
  /** 服务名（来自聚合静态配置） */
  service: string
  /** 该服务的网关前缀（来自聚合静态配置）——明细接口路径由此拼接：`${gatewayPath}/async-task/...` */
  gatewayPath: string
}

/**
 * 异步任务总览聚合 VO（契约 §8）：每个接入任务组件的服务一段，顺序 = 聚合配置顺序；
 * total 只对 status=200 的段求和——有段失败时它是部分值，消费侧据段状态给出提示
 */
export interface AsyncTaskOverviewVo {
  services: AsyncTaskSectionVo[]
  total: AsyncTaskCountVo
}
