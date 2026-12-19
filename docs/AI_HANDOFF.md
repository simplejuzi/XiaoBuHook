# 开发者 / AI 交接文档（小布指令hook）

> 配套阅读：仓库根目录 [`AGENTS.md`](../AGENTS.md)（快速约束与文件地图）。
> 本文记录：运行架构、小布 17.8.0 逆向到的关键类、数据格式、功能实现细节、排查方法与**尚未真机验证的清单**。

---

## 1. 运行架构

模块有两个执行环境，别搞混：

| 环境 | 进程 | 代码 | 权限/能力 |
|---|---|---|---|
| **模块 App 进程** | `com.xiaobu.condition`（`SettingsActivity` 等） | `SettingsActivity`、`Shell`、`AppRestarter`、`UpdateManager`、`ApkProvider` | 自身权限 + 可选 root（`su`）；不能直接访问小布的 hook 对象 |
| **小布进程（hook 侧）** | `com.coloros.shortcuts`（通常在 `:remote`/主进程，见 `xb_diag.txt` 的 `proc=`） | `HookEntry` 及被它调用的 `EditPageInjector`、`CallRingController`、`CallTriggerHelper`、`ConditionStore`、`CallRingStore`、`Coui`、`Diag` 等 | 使用**小布自己的 uid/权限**，运行在小布进程内；没有 `READ_CONTACTS`；root 命令需设备已 root |

数据完全在小布私有目录闭环（默认 `/data/data/com.coloros.shortcuts/files/`，ColorOS 可能实际落在 `/data/user_de/0/com.coloros.shortcuts/files/`）：

| 文件 | 写入方 | 内容 |
|---|---|---|
| `xb_conditions.json` | 编辑页 UI | 每条指令的执行条件 |
| `xb_call_ring.json` | 编辑页来电弹层 | 每条指令的来电联系人/触发配置 |
| `xb_diag.txt` | `Diag.log`（hook 侧） | 启动 / hook 注册 / 命中 / 来电切换诊断，≤24KB 滚动写 |
| `xb_last_check.txt` | `HookEntry.writeLastCheck` | 最近一次条件判定摘要（编辑页诊断区展示） |

管理页读取/清理这些文件走 `Shell` root 命令（`find` 定位 CE/DE 真实路径，`cat/rm` 操作）。
**重要**：编辑页内设置条件/来电不需要 root；管理页的状态读取、导入导出、清空需要 root。

### 数据格式

`xb_conditions.json`（`ConditionStore`）：

```json
{
  "v": 1,
  "items": {
    "12": {
      "enabled": true, "anyMatch": false, "blockWhenUnknown": false, "logBlocked": true,
      "blacklistEnabled": true, "blacklistApps": ["com.tencent.mm"],
      "whitelistEnabled": false, "whitelistApps": [],
      "screen": {"enabled": false, "mode": 0},
      "lock": {"enabled": false, "mode": 1},
      "time": {"enabled": false, "start": 0, "end": 1439},
      "charge": {"enabled": false, "mode": 1},
      "battery": {"enabled": false, "mode": 1, "threshold": 20}
    }
  }
}
```

`xb_call_ring.json`（`CallRingStore`）：

```json
{
  "v": 1,
  "items": {
    "12": {
      "enabled": false, "restore": true, "ringPct": 80, "mediaPct": 50,
      "contacts": [{"name": "张三", "number": "13800138000"}]
    }
  }
}
```

- 电量条件写在 `xb_conditions.json` 的 `battery` 对象里：`enabled`、`mode`（1 = 低于阈值，2 = 不低于阈值）、`threshold`（0–100，默认 20）。旧配置没有该对象时默认关闭。

`xb_wechat_ring.json`（`WeChatRingStore`，v5.0 起由触发条件推导）：

```json
{
  "v": 1,
  "items": {
    "12": {"enabled": true}
  }
}
```

- 不是用户直接编辑的开关；`wx5.a0(Shortcut)` 保存时根据快捷方式是否含 specId=19999 的触发条件更新（`HookEntry.hookShortcutSave`），`WeChatTriggerHelper.reconcile` 在进程启动后全量校正。
- 小布主进程的 `HostWeChatMonitor` 每轮读取该文件，只有 `id>0 && enabled` 时才轮询通知；模块 App 不再接收该状态。
- 管理页不再展示微信触发数量；在自动指令编辑页「调试信息」里看 `xb_wechat_diag.txt`。

- `contacts` 为空 = 全部来电。
- `enabled` / `restore` / `ringPct` / `mediaPct` 是 v4.6 及以前的兼容字段，现在弹层不再改音量/开关，仅 `restore` 默认 `true` 仍被 `CallRingController` 使用；`contacts` 是现在唯一核心数据。
- `id = 0` 是**新建指令临时槽**：新建编辑页（`key_shortcut_id=0`）里改的数据先存 id=0，保存时 `HookEntry.migratePending(newId)` 把 id=0 的条件与来电配置搬到新 id 并删掉 0。

---

## 2. 小布指令 17.8.0 逆向信息（全部是混淆名，升级必变）

以下类名/方法均来自 jadx 反编译小布 APK（`com.coloros.shortcuts`）。源码里一律用字符串 + 反射，改适配时逐个替换。

### 2.1 执行入口（`HookEntry.java`）

| 钩子 | 说明 |
|---|---|
| `defpackage.tr#i(int)` | 触发收敛/入队前的 canRun 判定，返回是否可执行；拦截返回 false/对应值 |
| `defpackage.e16#a(List ids, boolean)` | 自动指令批量入队 WorkManager 前，按条件过滤 id 列表；过滤空直接 return |
| `defpackage.lw5#B(List ids, String, boolean)` | WorkManager 真正执行前最终入口；**同时在这里逐个调用 `CallRingController.handleBeforeExecute`，把不匹配来电的指令 id 剔除** |
| `defpackage.lw5#C / #D` | 单条/手动「立即执行」入口，单独检查 `blockedReason` |

> 条件拦截逻辑集中 `HookEntry.blockedReason(id, where, ProbeCache)`：调用 `Config.check(fgPkgs, screenOn, locked, minute, charging)`；前台 App 通过 `ForegroundApp.probe(cl, 4)` 获取（多路兜底，见 `ForegroundApp` 注释）。

### 2.2 编辑页

| 点 | 说明 |
|---|---|
| `com.coloros.shortcuts.ui.my.auto.edit.BaseEditAutoShortcutActivity#onCreate(Bundle)` | 页面构建完成后注入「执行条件」卡片、安装来电提示监听。`intent.getIntExtra("key_shortcut_id", 0)` 取当前指令 id（0=新建）。`onCreate` 的 `Bundle` 参数为 null 或空 args 表示 freshStart，用于清理 id=0 临时槽 |
| `BaseEditAutoShortcutActivity#b(wx0, View)` | 原生「如果」触发项整行点击（`wx0` 为触发项，`View` 为点击视图）。我们 hook 它：若 `CallTriggerHelper.isCallTrigger(wx0)` 为 true，就 `return null` 跳过原生「来电/未接来电」小弹窗，改为 `showCallTriggerSheet(...)` |
| `BaseEditAutoShortcutActivity#onActivityResult(int,int,Intent)` | 承接系统联系人选择器结果，转给 `EditPageInjector.handleActivityResult`（请求码 `REQ_CONTACT = 0x58A1`） |
| `R.id.recycler_view = 0x7f0904e0` | 编辑页内容 RecyclerView；我们的卡片插入其父容器中 `recycler_view` 的下一个位置（`EditPageInjector.inject`） |
| `defpackage.wx0` | 「如果」触发项包装类。`g()`→specId；`a()`→数据库实体；`c()`→配置值 `ConfigSettingValue`；`m(int)`→切换选中索引；`h(ConfigSettingValue)`→写回配置值 |
| `defpackage.wx5#a0(Shortcut)` | 保存指令入库并**返回新 id**；hook 它在 `oldId<=0 && newId>0` 时 `migratePending(newId)` |
| `wx5.j.c().B(int id)` | 从 ShortcutRepo 取单条指令对象（`CallRingController.shortcutOf`） |

### 2.3 来电触发与响铃相关

| 点 | 说明 |
|---|---|
| specId `10015` | 小布「来电」触发规则（`CallStatusTriggerRule`）的 `specId` |
| `ConfigSettingValue$ListOptionsValue` | 触发配置值，`index/value`：`0/"ringing"`（来电）、`1/"missed"`（有未接来电）。修改需同时 `wx0.m(index)` + `wx0.h(ListOptionsValue)`，随后 `CallTriggerHelper.refreshEditPage(a)`（反射 `a.Y()` 取 ViewModel 调 `h0()` 刷新 UI） |
| `Shortcut.getTriggers()` / `_triggers` | 取指令的触发项列表；实体字段 `specId`、`configSettingValue`（无配置=默认「来电」） |
| 任务 `task_name_ringing_volume` / `task_name_media_volume` / `task_name_not_disturb` | 小布「就」里自带的音量任务；其底层 `xn`/`AudioRingProxy` 依赖 `alert_slider_mode`，静音/振动下调铃声音量会报错，所以模块执行前要先把铃声模式恢复为 `NORMAL` 并关免打扰，音量由小布任务自己调 |
| 通话状态广播 | `TelephonyManager.ACTION_PHONE_STATE_CHANGED`，`EXTRA_STATE_RINGING` 时后台预取 `dumpsys telephony.registry`；`EXTRA_STATE_IDLE` 后延迟 1.2s 检查非响铃再恢复 |
| 来电号码读取 | root `dumpsys telephony.registry` 解析 `mCallState`（1=RINGING）与多个 `mCallIncomingNumber`（双卡多行）；主线程不能阻塞时回退 `TelephonyManager` + 缓存 `lastReg`（`fallbackTmAware`） |

### 2.4 资源与配色

`Coui.java` 从小布资源按名称/id 读取颜色与字体（`coui_color_*`），不再用主题 attr（会解析成洋红）。`EditPageInjector` 里的 `0x7f0904e0`、`Coui` 里的 `0x7f0604xx` 都是 17.8.0 的硬编码兜底，新版本需要重新核对。

---

## 3. 各功能实现细节

### 3.1 执行条件（v4 基础功能，v4.7 起含电量）

- 注入：`HookEntry.hookEditPage` → `EditPageInjector.inject(activity, shortcutId, store, callRingStore, freshStart)`。
  - 先移除父容器中带 tag `xb_condition_card` / `xb_call_ring_card` 的旧视图（重进页面时避免重复）。
  - 插入 `buildCard`（标题「执行条件」+ 卡片行：图标 / 标题 + 摘要 / 箭头）。
  - 点击卡片 → `showPanel(...)`（COUI 底部弹层）：总开关、6 类条件与开关、AND/OR 分段、检测失败兜底、复制/粘贴条件、调试信息。
  - 应用选择器：搜索应用名/包名，点选即存；支持黑/白名单。
- 判定：`Config.check()`；`ForegroundApp.probe()` 按 `OplusActivityManager.getRunningTasks` → `getAllTopAppInfos` → `getRunningAppProcesses` → `ActivityManager` → `UsageStatsManager` 顺序。
- `blockWhenUnknown`：前台探测失败时，黑/白名单可配置「拦截」兜底。
- v4.7 电量条件：`HookEntry.blockedReason` 在 `batteryEnabled` 时调用 `BatteryProbe.percent(ctx)`，把 0–100 的百分比（读取失败为 -1）传给 `Config.check(...)`；判定为「低于阈值」严格小于、「不低于阈值」大于等于。读取失败按不满足处理，拦截原因写「电量读取失败」，不套用前台检测的 `blockWhenUnknown`。
- 电量读取：`BatteryProbe` 先用 `ACTION_BATTERY_CHANGED` 粘性广播的 `EXTRA_LEVEL/EXTRA_SCALE`，失败再回退 `BatteryManager.BATTERY_PROPERTY_CAPACITY`；不需要额外权限。编辑页弹层「调试信息」也会显示当前电量。

### 3.2 来电自动响铃（v4.6.x，最新改动集中在这里）

**设计演进（别看旧代码搞混）**：

- v4.6 曾经有一个「来电响铃」独立卡片（`buildCallRingCard` / `showCallRingPanel`，位于 `EditPageInjector` 约 960-1300 行），会自己调音量。
- v4.6.2 按用户要求**改成嵌入「如果 → 来电」**：删除独立卡片，联系人/触发时机在点击来电项后的 `showCallTriggerSheet` 里配置；音量交给小布「就」里自带任务，模块不再调音量。
- 旧卡片/旧面板方法目前是**未被调用的死代码**（可通过 grep 确认），清理前注意 `callSummary` 等是否被别处引用。

**编辑页点击流**：

1. 用户点「如果」里的「来电」行 → `HookEntry` 对 `b(wx0, View)` 的 hook 命中 `isCallTrigger` → `showCallTriggerSheet(activity, wx0, shortcutId, callRingStore)`，`return null`。
2. 弹层结构（`EditPageInjector.showCallTriggerSheet`）：
   - 标题「来电」；
   - 「触发时机」PillGroup：`来电` / `有未接来电` → `CallTriggerHelper.setOption` + 刷新编辑页；
   - 「来电联系人」：
     - 选中「有未接来电」时整卡隐藏（模块只对 `ringing` 触发做响铃/号码过滤，`missed` 不拦截）；
     - 顶部状态：「当前：全部来电（未勾选联系人）」或「当前：已勾选 N 位联系人」；
     - 已选列表：`checkedContactRow` → 左侧蓝色圆形 ✓ + 姓名/号码 + 右侧「取消勾选」，点击整行或按钮移除；无名单时不显示列表；
     - 按钮「＋ 选择联系人（可多选）」→ `pickContacts` 打开系统通讯录选择器；非空时还有「清空已勾选（改为全部来电）」；
   - 底部提示与「完成」按钮；`dismiss` 时 `refreshCallTriggerHint(a)` 刷新编辑页提示。
3. 选联系人（重点，小布无 `READ_CONTACTS` 权限）：
   - `pickContacts`：`Intent.ACTION_PICK` + `Phone.CONTENT_URI` + `EXTRA_ALLOW_MULTIPLE=true` + `FLAG_GRANT_READ_URI_PERMISSION`，请求码 `REQ_CONTACT`。
   - `onActivityResult` hook → `handleActivityResult`：
     - 多选结果在 `data.getClipData()` 里逐项 `getItemAt(i).getUri()`；
     - 单选结果在 `data.getData()`；
     - 每个 URI 用 `queryContact` 查 `DISPLAY_NAME` / `NUMBER`（靠选择器给的临时 URI 权限，不需要宿主有通讯录权限）；
     - 全部取不到号码 → 回退 `showManualContactDialog` 手动输入姓名/号码；
     - 取消/无数据 → 回调空列表。
   - 回调里 `for ct: holder[0].addContact(ct.name, ct.number)`（按后 11 位去重）→ `persistContacts`（空名单则 `store.remove`，否则 `store.put + save`）→ Toast 提示新增数量 → 重新打开弹层刷新勾选状态。
4. 单独的联系人备注：
   - `CallRingConfig.matchNumber(a,b)` 归一化 `+86`/`0086`/空格横杠后比较，长度 ≥7 支持后 11 位尾部匹配；
   - `addContact` 自动去重；空名单 `hasContent()` 为 false，不落盘。

**编辑页提示（v4.6.3 新增）**：

- `EditPageInjector.attachCallTriggerHint(activity)` 在 `inject` 末尾调用，并在 `rv.postDelayed(350/1000)` 重试、挂 `OnGlobalLayoutListener` 持续修正（因为 RecyclerView 会复用/重绑）。
- `applyCallTriggerHint` 遍历 RecyclerView 下所有 TextView，找文本严格等于 `来电` 的标题，`findCallSubtitle` 向上最多 5 层找同一行里字号最小的另一个 TextView 作为副标题，写入 `CALL_TRIGGER_HINT = "点击设置联系人与来电范围"`（已有其它文字时用 ` · ` 拼接）。
- 风险点：如果小布改版导致 View 层级变化，需真机看布局后调整 `findCallSubtitle`；当前无法在无设备环境验证。

**运行期（`CallRingController`）**：

1. `init(ctx)`：注册通话状态广播接收器（Android 13+ 用 `Context.RECEIVER_EXPORTED`）。`RINGING` 时后台 `prefetchRegistry`；`IDLE` 后 1.2s 确认不在响铃再 `restoreIfNeeded`。
2. `HookEntry` 在 `lw5.B` 里对过滤后的 id 逐个调用 `handleBeforeExecute(ctx, cl, id, store)`，返回 true 表示从本次执行列表剔除这条指令：
   - `hasRingingCallTrigger(cl, id)`：从 `wx5.j.c().B(id)` 取 Shortcut，检查 `getTriggers()` 中存在 specId=10015 且不是 `missed` 的触发（无配置默认来电）；不是 → 返回 false 不介入。
   - `readRegistry(ctx)`：解析 `msim`/`gsm` 的 `mCallState` 与 `mCallIncomingNumber`；不是 `CALL_STATE_RINGING`（如手动执行、未接来电）→ 返回 false 放行。
   - 配置有联系人名单且来电号码都不匹配 → 写 `[CALL]` 日志并返回 true 跳过本次指令。
   - 命中/无名单 → `apply(ctx, info, id)`：
     - 首次保存 `Snapshot`（ringerMode / STREAM_RING 音量 / STREAM_MUSIC 音量 / interruption filter / `alert_slider_mode`）；
     - `ensureDndAccess`（照小布 `xn.b` 的做法通过 `OplusNotificationManager` 授通知策略权限）→ `setInterruptionFilter(INTERRUPTION_FILTER_ALL)` 关免打扰；
     - `setRingerMode(RINGER_MODE_NORMAL)`；若 `Settings.Global alert_slider_mode` 不是 3（静音 1 / 振动 2），用 root `settings put global alert_slider_mode 3` 兜底；
     - **不调音量**，写 `[CALL] 命中来电 ... 交由小布任务调音量` 诊断日志；
     - 返回 false 放行，让小布继续执行「就」里的铃声音量 / 媒体音量任务。
3. 挂断后 `restoreIfNeeded`：若 `snapshot.restore=true`（默认），恢复 ringerMode、铃声音量、媒体音量、免打扰 filter，以及 `alert_slider_mode`（若被改动且有保存值）。注意 `restore` 字段目前弹层没暴露开关，默认 true。

> 注意：模块只「帮助把静音/振动切到响铃并关免打扰」，**音量百分比完全由「就」里的原生音量任务决定**；弹层不再出现音量滑块。

---

### 3.3 微信语音 / 视频来电响铃（v5.1.0：全部在小布进程，root 读通知）

**架构**：小布指令 manifest 里没有 `NotificationListenerService`，LSPosed 也不能给宿主增加 manifest 组件，所以模块 App 不再声明/运行通知监听服务。模块 App 现在只负责 Hook 注入、条件 UI、管理页和更新；微信来电的监听、响铃、执行全部在小布进程里完成。

- **v5.1.2 起严禁在 `onPackageReady` 里触碰 `wx5`/`lw5`**：早期静态初始化会让小布启动闪退。`onPackageReady` 只登记，`HostWeChatMonitor` 线程延后 10s 再检查 `WeChatHelper.canDispatch(cl)`（`WeChatTriggerHelper.canDispatch`），再竞争小布文件的 `xb_wechat_monitor.lock`，只有拿到锁的进程真正轮询；进程死掉锁释放，其它进程接手（v5.1.1，修复多进程/编辑页进程下监听没启动）。
- `HostWeChatMonitor` 只有 `WeChatRingStore` 里存在 `id>0 && enabled` 的触发时才每 2s 轮询一次；没有触发条件就每 3s 检查 store，不跑 root 命令。
- 轮询命令（root）：`dumpsys notification --noredact | awk ...`，只输出 `com.tencent.mm` 的 `NotificationRecord` 块；避免 512KB 上限和全量输出。
- 识别：块内包含 **`视频通话`、`语音通话`、`视频电话`、`语音电话`** 即判为来电；排除 `未接来电/未接听/已取消/已结束/已拒绝/通话结束/已挂断/对方拒绝/group summary`。
- 命中后 `HostWeChatMonitor.apply`：
  - 记录 `AudioManager.getRingerMode()`、`settings get global zen_mode`、`settings get global alert_slider_mode`（不记录音量）；
  - 如果当前音频模式是 `MODE_RINGTONE` / `MODE_IN_CALL`，跳过；
  - root：`settings put global zen_mode 0`、`cmd audio set-ringer-mode 2`、`settings put global alert_slider_mode 3`；
  - 用 root `cmd audio set-stream-volume 2 <target>` / `3 <target>` 把铃声/媒体提到最大音量至少 30%（只升不降）；失败时尝试 `cmd media_session volume` 与 `AudioManager.setStreamVolume`；
  - 在主线程调用 `WeChatTriggerHelper.dispatch(ctx, cl)`，通过 `wx5.j.c().G()` 找带 19999 触发的自动指令，反射调用 `lw5.j.B(ids, "wechat_call", false)` 执行它们的「就」任务。
- 结束后恢复 `ringerMode`、`zen_mode`、`alert_slider_mode`，**按用户要求音量不恢复**；如果 store 被清空，也会恢复并停止轮询。
- 日志通过 `HostWeChatLog` 广播转发到模块 App；模块 App 的 `WeChatLogReceiver` 写到自己的 `files/xb_wechat_diag.txt`，管理页「微信语音/视频来电」里查看/复制。**日志文件不在小布目录**。
- 需要给小布指令 root 权限；不需要模块 App 的通知使用权、勿扰权限，也不需要把微信加入 LSPosed 作用域。

**自动指令「如果」触发条件**（v5.0 起）：
- `WeChatTriggerHelper.getCustomSpec` 用反射造 `TriggerSpec`：`id=19999`、`resourceId=19999`、名称「微信语音/视频来电」、图标/分类/排序复制原生「来电」触发（specId=10015），`viewType=0`（选完直接加入，不弹原生配置页）。
- `HookEntry.hookWeChatTrigger` 注入：
  - `lt6.L()`：触发条件选择器数据源里插入自定义 spec（紧跟 10015）；
  - `lt6.p(int)`：19999 返回自定义 spec；
  - `vs6.a(Shortcut)`：生成小布原生 Metis 规则前临时移除 19999 触发，生成完恢复；原生引擎不认识这个 specId；
  - `ShortcutTrigger.getParamIsValid()`：自定义触发返回 true；
  - `ShortcutTrigger.getComponentDesc()`：返回「微信语音/视频来电时执行」；
  - `bp1.setShortcutTrigger` / `Shortcut.checkAutoShortcutConfigureFinished`：确保 `configSettingValue` 非空（v5.0.1 修复完成按钮灰色）。
- 保存时 `HookEntry.hookShortcutSave`（`wx5.a0(Shortcut)`）检查快捷方式是否带 19999，写 `xb_wechat_ring.json`（`WeChatRingStore`）；`WeChatTriggerHelper.reconcile` 启动 6s 后全量校正一次。**不再有模块 App 广播同步**。
- 管理页只显示/复制小布转发来的微信日志，不再显示微信开关/通知使用权；触发条件仍在小布编辑页。

**v5.0.1 修复**：`ShortcutTrigger.configSettingValue` 为空会被 `Shortcut.checkAutoShortcutConfigureFinished()` 判为未配置，导致完成按钮灰色。现在补一个 `ConfigSettingValue.ListOptionsValue(value="wechat")`；`getComponentDesc` 仍显示自定义文案，`vs6.a` 仍过滤该触发。

---

## 4. 管理页（`SettingsActivity`）

- 状态卡：小布版本与适配检查、root、小布进程 pid、模块加载记录、已配置条件数、**来电响铃指令数**（读 `Shell.CALL_FILE`，统计 `id>0` 的项）。
- 快捷操作：刷新状态、打开小布指令、重启小布（`AppRestarter`）、复制项目链接、打开酷安主页 / GitHub / Releases。
- 微信日志区：只显示/复制小布进程通过 `HostWeChatLog` 转发的 `xb_wechat_diag.txt`；不做通知监听，不显示通知使用权/微信开关。
- 已配置的指令列表（过滤 id≤0 临时槽）。
- 备份恢复：导出/导入条件 JSON（剪贴板）。
- 运行日志：读 `xb_diag.txt`，清空。
- 使用说明与关于：首启自动弹三步指南（SharedPreferences `xb_guide_shown`），说明文字里包含来电玩法；页脚版本 + 作者。
- 应用内更新：`UpdateManager` 查 `releases/latest`，下载到 `cache/update`，`ApkProvider` 以 `content://com.xiaobu.condition.apk/...` 交给安装器（需要 `REQUEST_INSTALL_PACKAGES` 权限引导）。
- 无 root 时的 `killBackgroundProcesses` 兜底（`KILL_BACKGROUND_PROCESSES` 普通权限）。

---

## 5. 构建与发布

- 构建见 `AGENTS.md` §3。
- `app/src/main/resources/META-INF/xposed/`：
  - `module.prop`：`name`、`description`、`minApiVersion=101`、`targetApiVersion=102`、`staticScope=true`
  - `java_init.list`：`com.xiaobu.condition.HookEntry`
  - `scope.list`：`com.coloros.shortcuts`
- 版本号：`app/build.gradle` 的 `versionCode` / `versionName`；当前 v5.1.4（27）。
- 发版步骤：
  1. 改版本号 + 更新 `module.prop` description（如功能变化）+ README 更新日志 + `docs/coolapk-post.md`；
  2. `./gradlew assembleDebug`，把 APK 重命名并上传到 GitHub Releases（tag `vX.Y.Z`，asset 必须包含 `.apk`，`UpdateManager` 才能匹配下载）；
  3. `git tag vX.Y.Z && git push origin main --tags`；
  4. GitHub Release 正文可直接用更新日志；应用内检查更新读的是 `releases/latest`。

---

## 6. 排查与真机验证清单

### 6.1 日志位置

- 小布私有目录 `files/xb_diag.txt`（管理页「运行日志」/ 编辑页调试信息）：关键字 `BOOT` / `HOOK` / `HIT` / `CALL` / `WXTRIG`。
- 模块 App 私有目录 `files/xb_wechat_diag.txt`（管理页「查看微信监听日志」）：由小布进程通过 `HostWeChatLog` 转发，记录微信通知块/命中/恢复/root 命令失败，关键字 `WECHAT`。
- logcat：`adb logcat -s XiaoBuCondition`（TAG = `Config.TAG`）。
- 管理页日志/状态需要 root；编辑页内的条件判定摘要写在 `xb_last_check.txt`，在条件弹层「调试信息」里。

### 6.2 预期日志

- 启动：`BOOT v5.1.4 pid=.. proc=.. app=17.8.0 ...`，`HOOK e16.a OK / lw5.B OK / tr.i OK / wx5.a0 OK / edit.b(call) OK` 等；
- 编辑页打开：`COUI 条件卡片注入 OK, #id new=...`；
- 点击来电：`HOOK edit.b(call) OK`，弹层打开；
- 勾选联系人：`来电联系人保存 #id contacts=N ok=true`；
- 新建保存迁移：`wx5.a0` 后 `MIGRATE`（看 HookEntry.migratePending 日志）；
- 来电命中：`CALL 命中来电 #id 号码=138****8000 → 已切响铃，交由小布任务调音量 ringer:0→2 alert:1→3 ...`；
- 名单未命中：`CALL 来电 #id 号码=... 不在名单(N人) → 跳过本次指令`；
- 挂断：`CALL 通话结束：已恢复 ringer=...`。

### 6.3 v5.1.2 / v4.8 微信来电验证点（截至 2026-12-19 未验证）

1. 「如果」触发条件选择器里是否出现「微信语音/视频来电」（分类应在「通话」附近）；选择后是否直接出现在自动指令的「如果」列表，保存、退出重进仍在；
2. 添加后右上角「完成」按钮是否可用、能保存；保存后 `xb_wechat_ring.json` 是否有对应 id，小布是否已授予 root；
3. 打一次微信语音、一次微信视频，模块 App 管理页「查看微信监听日志」是否出现 `宿主微信监听线程启动（进程=...）`、`微信通知块`、`命中微信来电`；小布 `xb_diag.txt` 是否出现 `WXTRIG` 执行指令 id；如果只有 `dumpsys notification 失败` 或 `root 命令失败`，检查小布 root 授权；
4. 真实微信语音/视频来电是否被 `HostWeChatMonitor.isWeChatCall` 识别（看 `微信通知块`/`命中微信来电`）；普通微信消息、群消息、未接来电是否不误触发；
5. 静音 / 振动 / 锁屏 / 后台时，命中后是否切到响铃、免打扰是否关闭、铃声/媒体音量是否升到至少 30%；检查 `cmd audio` 是否生效（日志里 root 命令失败会记录）；
6. 微信铃声是否真的响（若微信自身铃声不跟随系统响铃模式，需要再考虑模块侧播放提示音兜底）；
7. 接听 / 拒接 / 未接 / 对方取消后，通知移除或超时是否恢复原响铃模式/勿扰；音量应保持提高后的值不恢复；
8. 系统通话（蜂窝来电/通话中）期间是否跳过，不覆盖现有来电功能；
9. 多次微信通知/重复更新是否只触发一次，不反复切换；
10. 重启手机、ColorOS 后台限制下小布主进程是否还活着、root 轮询是否还能检测；如果小布进程被杀，需要重新打开小布/重启模块。

### 6.4 v4.7 电量条件验证点（截至 2026-12-19 未验证）

1. 编辑页条件弹层里「电量」卡片是否显示，开关、阈值滑块能否拖动并保存；
2. 退出编辑页重新打开，阈值与「低于 / 不低于」是否保持；
3. 电量低于阈值时放行、达到/超过阈值时拦截（或反向模式），边界值（等于阈值）符合「低于 = 严格小于」；
4. 「调试信息」里当前电量与最近判定是否带电量，`xb_diag.txt` 是否有 `电量=xx%`；
5. 电量读取失败（模拟异常）时是否按不满足处理并显示「电量读取失败」；
6. 与其它条件按 AND / OR 组合时结果正确，复制 / 粘贴后电量条件也能带过去。

### 6.5 v4.6.3 必须真机确认的点（截至 2026-12-19 未验证）

1. `edit.b(call) OK` 是否出现；点击「来电」是否真的弹出我们的弹层而不是原生弹窗。
2. 编辑页「来电」行下方是否出现「点击设置联系人与来电范围」提示（`findCallSubtitle` 是否能定位到副标题；若不显示需看 View 树调整）。
3. 弹层切换「来电 / 有未接来电」是否回写并保存（`setOption` 反射的 `m` / `h` 方法签名、`refreshEditPage` 的 `a.Y().h0()` 在 17.8.0 是否可用）。
4. 系统联系人选择器是否支持多选并返回 `ClipData`（若系统不支持，逐次单选累积也可用）；弹层内蓝色勾选行是否显示/取消勾选正常。
5. 来电时 root `dumpsys telephony.registry` 能否读到号码（小布进程 su 是否被允许）；无 root/读不到时 `fallbackTmAware` 是否拿到号码。
6. 静音/振动模式下命中来电后，`setRingerMode(NORMAL)` + `alert_slider_mode=3` 是否立即响铃（`AudioManager` 设置是否被 ColorOS 拦截需 root 兜底）。
7. 免打扰关闭（`OplusNotificationManager` 授权 + `setInterruptionFilter`）是否生效；挂断后 `restoreIfNeeded` 是否恢复原模式/音量/免打扰（注意系统是否触发 `ACTION_PHONE_STATE_CHANGED` 的 IDLE）。
8. 新建指令（id=0）配置后保存，临时槽是否正确迁移到新 id（检查 `xb_call_ring.json` / `xb_conditions.json` 及管理页统计）。
9. 广播接收注册是否异常（Android 13+ `RECEIVER_EXPORTED` 标志）。

### 6.6 历史踩坑（避免回归）

- 宿主默认包类名必须同时尝试 `wx5` / `defpackage.wx5`；换版本可能换混淆名。
- 颜色曾因主题 attr 解析成洋红 → 已改为 `Coui` 直接读资源 + 色值兜底。
- 编辑页卡片曾经贴边/不保存/不生效 → 已修复：`recycler_view` 父容器插入、`store.save()` 即时落盘、多入口拦截（`tr.i`/`e16.a`/`lw5.B`/`lw5.C`/`lw5.D`）。
- DE 数据目录与包可见性（`<queries>` 声明 `com.coloros.shortcuts`）已处理。
- v4.6 新建页 `shortcutId=0` 曾未注入卡片 → v4.6.1 修复并增加 `wx5.a0` 迁移。
- v4.6.2 之前有独立来电卡片和自调音量 → 已删除独立卡片、改嵌入来电触发项并交由小布音量任务；遗留死代码见 §3.2。
