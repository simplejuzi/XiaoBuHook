# AGENTS.md · 接手须知（给下一位开发者 / AI）

本文件是仓库的「快速上手 + 改动地图」。接手前先读本文件，再按需读
[`docs/AI_HANDOFF.md`](docs/AI_HANDOFF.md)（逆向细节、排查日志、真机验证清单）。

---

## 1. 这是什么项目

- **名称**：小布指令hook（应用名，包名 `com.xiaobu.condition`）
- **形态**：LSPosed / libxposed API 102 模块（`minApiVersion=101`、`targetApiVersion=102`）
- **作用域**：仅 **小布指令**（`com.coloros.shortcuts`）
- **适配版本**：小布指令 **17.8.0**（ColorOS 17 / 一加 16 实测；其他版本未测试）
- **仓库**：<https://github.com/simplejuzi/XiaoBuHook>
- **当前版本**：`5.0.4`（`versionCode 21`）

功能有三块（外加一个模块管理页）：

1. **每条自动指令独立的执行条件**
   前台 App 黑名单 / 白名单、屏幕亮熄、锁屏解锁、时间段、充电状态、电量阈值（低于 / 不低于）；支持 AND / OR 与「检测失败兜底」。
   在「小布指令 → 编辑自动指令」页里以 COUI 风格卡片 + 底部弹层呈现，按指令 id 保存在小布自己的私有目录。
2. **来电自动响铃（联系人过滤）**
   在编辑页「如果」里点击原生「来电」触发项（行内带「点击设置联系人与来电范围」提示）打开自定义弹层：
   切换「来电 / 有未接来电」；多选联系人（不选 = 全部来电）。
   来电命中时模块先强制切响铃并关免打扰，再放行指令自身任务（音量由「就」里小布自带的音量任务调），挂断后恢复原状态。
3. **微信语音 / 视频来电响铃（v5.0，作为自动指令「如果」触发条件）**
   在小布触发条件选择器里动态注入自定义 `TriggerSpec`（id=19999，名称「微信语音/视频来电」），选择后直接加入自动指令的「如果」列表；保存时 `HookEntry` 把带该触发的指令 id 同步到 `xb_wechat_ring.json`，并通过广播告诉模块 App 是否有指令开启。
   模块 App 进程用 `NotificationListenerService` 监听 `com.tencent.mm` 通知；识别到微信语音/视频来电后切响铃、关免打扰、把铃声/媒体音量提到至少 30%，同时广播给小布进程执行带该触发条件的自动指令「就」任务；通话通知结束后恢复响铃模式/免打扰，但**音量不恢复**。自定义触发不进入小布原生 Metis 规则生成。需要用户授予通知使用权；勿扰权限可选，root 可兜底 `alert_slider_mode`。不需要把微信加入 LSPosed 作用域。
4. **模块管理页**（`SettingsActivity`）
   运行状态、快捷重启小布、已配置指令列表、导入导出、运行日志、应用内检查更新 / 下载安装、使用说明与关于。

---

## 2. 硬约束（改代码前必须知道）

1. **全部宿主代码走反射 / 字符串类名**。不要 `import com.coloros.shortcuts...` 或混淆类 `defpackage.*`；
   类查找要用带 `defpackage.` 兜底的 helper（`HookEntry.findClass` 等），因为小布默认包下类名可能带前缀。
2. **模块被注入到小布进程里运行**，使用的是小布的 uid 与权限。小布 manifest **没有声明 `READ_CONTACTS`**，
   因此不能自己读通讯录列表，联系人只能走系统 `ACTION_PICK` 选择器 + 返回 URI 的临时读权限（`ClipData` 处理多选）。
   不要擅自在小布进程里申请宿主未声明的权限（会直接拒绝）。
3. **不引入 androidx / 第三方库**。`app/build.gradle` 只有 `compileOnly files('../libxposed-api-local.jar')`；
   UI 全部用原生 `android.view.*` 手写，配色/圆角统一走 `Coui.java`。
4. **所有 hook 回调必须 try/catch**，异常时 `chain.proceed()` 放行，不能把宿主办崩。
5. **数据即时落盘**：编辑页改动立刻 `store.save()`；执行钩子每次从内存 `store` 读，启动时 `reload()`。
6. **文件位置**：配置写在小布进程 `Context.getFilesDir()`（通常 `/data/data/com.coloros.shortcuts/files/`），
   管理页用 root `Shell` 兼容 CE/DE 路径。
7. **UI 操作必须在主线程**（`activity.runOnUiThread` / `post`）。
8. **改版本要同步**：`app/build.gradle` 的 `versionCode/versionName`、`app/src/main/resources/META-INF/xposed/module.prop`、
   `README.md` 更新日志、`docs/coolapk-post.md`（酷安文案）、`SettingsActivity` 使用说明（如有功能描述变化）。
9. **仅适配小布 17.8.0**：所有写死的资源 id / 类名（`ID_RECYCLER_VIEW`、`0x7f0604xx` 色值等）都对应 17.8.0；升级适配见 §5。
10. **提交信息用中文**，风格参考 `git log`（如 `小布指令hook v4.6.3: ...`）。

---

## 3. 构建

- 需要 JDK 17、Android SDK（compileSdk 35）。
- `local.properties`（已 gitignore）里写 `sdk.dir=...`，或设置环境变量 `ANDROID_HOME`。
- 命令（仓库根目录）：

```bash
./gradlew assembleDebug --no-daemon
# 或指定本地 SDK / Gradle 缓存：
ANDROID_HOME=/path/to/android-sdk GRADLE_USER_HOME=/path/to/gradle-home ./gradlew assembleDebug --no-daemon
```

- 产物：`app/build/outputs/apk/debug/app-debug.apk`（不是签名的 release 包，但可直接安装；签名需与已安装版本一致才能覆盖）。
- 交付 APK 命名习惯：`小布指令hook_v<版本>-<简注>.apk`（如 `小布指令hook_v4.6.3-联系人多选.apk`）。
- 发布新版本：打 tag `v<版本>` 并推送，在 GitHub Releases 上传 APK；
  应用内更新（`UpdateManager`）读 `https://api.github.com/repos/simplejuzi/XiaoBuHook/releases/latest`，
  资源需含 `.apk` asset，且 `tag_name` 版本号大于当前 `versionName` 才会提示更新。

---

## 4. 文件地图

| 文件 | 职责 |
|---|---|
| `HookEntry.java` | **模块入口**（`HookEntry extends XposedModule`）。`onPackageReady` 里初始化 store、注册全部 hook：执行入口、保存迁移、编辑页注入 / 点击 / 联系人回调、诊断日志。 |
| `EditPageInjector.java` | **编辑页注入器**（约 2400 行）。执行条件卡片与弹层、应用选择器、**来电弹层 `showCallTriggerSheet`**、联系人多选 `pickContacts/handleActivityResult`、已选联系人勾选行、编辑页「来电」触发项提示 `attachCallTriggerHint`。 |
| `Config.java` / `ConditionStore.java` | 执行条件模型（字段带默认值 + JSON）/ 按指令 id 持久化 `xb_conditions.json`（含 id=0 新建临时槽）。 |
| `CallRingConfig.java` / `CallRingStore.java` | 来电配置模型（`contacts` 名单、兼容字段、`matchNumber` 后 11 位 / `+86` 归一化、`addContact` 去重）/ 持久化 `xb_call_ring.json`（id=0 新建临时槽）。 |
| `CallTriggerHelper.java` | 反射操作小布 `wx0`（specId=10015 来电触发）的 `ConfigSettingValue$ListOptionsValue`（`ringing` / `missed`）并刷新编辑页。 |
| `CallRingController.java` | 来电运行期：通话状态广播（ringing 预取号码、idle 约 1.2s 后恢复）、`handleBeforeExecute` 判断是否来电指令 / 号码是否命中 / 强制响铃并关免打扰 / 挂断恢复、root `dumpsys telephony.registry` 读取来电号码（主线程回退 `TelephonyManager`+缓存）。 |
| `BatteryProbe.java` | 当前电量百分比读取：`ACTION_BATTERY_CHANGED` 粘性广播优先，`BatteryManager` 兜底，失败返回 -1（无需额外权限）。 |
| `WeChatCallService.java` / `WeChatCallMonitor.java` | 模块 App 进程的通知监听服务与微信来电识别/响铃控制：`NotificationListenerService` → `onNotificationPosted` → 过滤 `com.tencent.mm` → 切响铃/提音量；结束后恢复响铃模式/免打扰但不恢复音量；日志写模块 App 私有目录 `xb_wechat_diag.txt`。 |
| `WeChatRingConfig.java` / `WeChatRingStore.java` | 由自定义触发条件推导出的指令 id 集合 / 持久化 `xb_wechat_ring.json`（小布私有目录）。 |
| `WeChatTriggerHelper.java` / `WeChatTriggerBridge.java` | 注入触发选择器与规则过滤、微信来电事件广播、按触发条件查找并执行指令（`lw5.B`）。 |
| `WeChatConfigSync.java` / `WeChatConfigReceiver.java` | 保存 hook / reconcile → 模块 App 的显式广播（带 token）与接收器，同步「是否有已保存指令带微信触发条件」，不依赖 root 读取小布目录。 |
| `SettingsActivity.java` | 模块管理页（状态、日志、条件列表、导入导出、微信已开启指令数/权限入口/监听日志/复制完整日志、使用说明/关于/链接、更新入口）。 |
| `ForegroundApp.java` | 前台 App 检测（OplusActivityManager 多路 → ActivityManager → UsageStats 兜底）。 |
| `Coui.java` | 从小布资源取 COUI 颜色/字体/圆角，带色值兜底（避免主题 attr 解析成洋红）。 |
| `Shell.java` | 管理页 root shell（读写小布私有文件）；集中定义 `xb_conditions.json` / `xb_call_ring.json` / `xb_diag.txt` / `xb_last_check.txt` 路径。 |
| `Diag.java` | 运行期诊断日志 `xb_diag.txt`（无法抓 logcat 时在管理页/编辑页诊断区查看）。 |
| `AppRestarter.java` | 重启小布（root force-stop 或 killBackgroundProcesses + 重新拉起）。 |
| `UpdateManager.java` / `ApkProvider.java` | GitHub Releases 检查更新、下载 APK、`content://` 交给系统安装器。 |
| `docs/AI_HANDOFF.md` | 详细逆向信息、数据结构、关键方法清单、排查与待办。 |
| `docs/coolapk-post.md` | 酷安发布文案（发版时同步）。 |

---

## 5. 常见改动入口

- **改「如果 → 来电」弹层 / 联系人 / 勾选状态**：`EditPageInjector.showCallTriggerSheet`、`checkedContactRow`、`pickContacts`、`handleActivityResult`、`queryContact`、`persistContacts`。
  点击来电触发项由 `HookEntry.hookEditPage` 里对 `BaseEditAutoShortcutActivity.b(wx0, View)` 的 hook 拦截，命中 `CallTriggerHelper.isCallTrigger(wx0)` 就 `return null` 跳过原生弹窗并打开我们的弹层。
- **改编辑页「来电」提示文案**：`EditPageInjector.CALL_TRIGGER_HINT`（当前「点击设置联系人与来电范围」），
  通过遍历 RecyclerView 里文本为「来电」的 TextView，找到同一行副标题 TextView 写入；
  若小布改版导致找不到，可在真机用 `dumpsys` / Layout Inspector 看行内 View 层级后调整 `findCallSubtitle`。
- **改来电响铃行为**：`CallRingController.handleBeforeExecute`（执行前）与 `apply` / `restoreIfNeeded`（强制响铃/恢复）。
  注意：**不要再在模块里直接调音量**，音量交给小布「就」里的 `task_name_ringing_volume` / `task_name_media_volume`；
  但小布这些任务依赖 `alert_slider_mode` 正常，所以模块来电前会设置 `ringerMode=NORMAL` + 关闭免打扰（`INTERRUPTION_FILTER_ALL`），必要时 `settings put global alert_slider_mode 3`。
- **新增一种执行条件**：`Config.java` 加字段与 `check()` 判定 → `EditPageInjector.showPanel` 加 UI → 更新 `Config.parse` 兼容旧数据 → 管理页摘要如需展示再改 `SettingsActivity` → 运行期需要系统数据的再加探测类（参考 `BatteryProbe.java`），并在 `HookEntry.blockedReason` 把数据传给 `Config.check`。
- **改微信来电识别 / 响铃**：`WeChatCallMonitor.isWeChatCall`（通知字段过滤）、`onPosted/onRemoved/onConnected`（事件与去重）、`apply`（切响铃/提音量）、`restore`（恢复响铃模式/免打扰，不恢复音量）。新增微信版本字段时先看 `xb_wechat_diag.txt`。
- **改微信触发条件**：`WeChatTriggerHelper.getCustomSpec`（造 TriggerSpec）、`HookEntry.hookWeChatTrigger`（注入 `lt6.L`/`lt6.p`、过滤 `vs6.a`、`getParamIsValid`/`getComponentDesc`）、`WeChatTriggerBridge.fire`（模块 App → 小布）、`HookEntry.registerWeChatTriggerReceiver`（小布进程收事件）、`WeChatTriggerHelper.dispatch`（找指令并调用 `lw5.B`）。
- **适配小布新版本**：用 jadx 反编译小布 APK，按 `docs/AI_HANDOFF.md` 的类/方法表重新定位混淆类（`tr/e16/lw5/wx5/wx0` 等）与资源 id，更新各常量与 `findClass`；升级后先在真机看 `xb_diag.txt` 的 `BOOT/HOOK` 行确认每个 `hooked xxx OK`。

---

## 6. 当前状态 & 待办（重要）

- **v5.0.4 微信触发条件尚未真机验证**：需要确认「如果」触发条件选择器出现「微信语音/视频来电」、选择后能保存并重进仍在、保存时广播能同步到模块 App、微信来电时能触发响铃并执行「就」任务、普通微信消息不误触发。v5.0.2 将「视频通话 / 语音通话 / 视频电话 / 语音电话」作为强关键字直接触发；v5.0.3 增加管理页「复制日志（微信 + 小布运行）」；v5.0.4 增加通知监听服务连接/断开日志与管理页状态。
- **v4.8 微信语音/视频来电响铃尚未真机验证**：需要确认通知使用权开启后能收到 `com.tencent.mm` 通知、真实微信语音/视频来电是否被识别、静音/振动下切响铃与提音量是否生效、普通微信消息不误触发、通话结束后响铃模式/免打扰恢复且音量不恢复、真实蜂窝来电不冲突。
- **v4.7 新增的电量条件尚未真机验证**：需要确认编辑页电量卡片能显示、滑块阈值保存后重进仍在、判定时「低于 / 不低于」边界正确、读取不到电量时按不满足处理并能在日志看到原因。
- **v4.6.3 尚未真机验证完整链路**（截至 2026-12-19）：编辑页来电点击 hook 是否命中、弹层里切换来电/未接来电能否回写并保存、系统通讯录多选 `ClipData` 返回、来电时 root 读号码、静音→响铃是否立即生效、免打扰恢复、广播注册等，都需要真机按 `docs/AI_HANDOFF.md` §6 的清单走一遍。
- 小布没有通讯录权限 → 弹层内无法展示完整通讯录列表；多选依赖系统通讯录选择器，已选联系人仅在我们弹层里以蓝色勾选行展示。
- 模块仅适配小布 17.8.0，其他版本不保证。
- 已知死代码：`EditPageInjector` 里 `buildCallRingCard` / `showCallRingPanel` / `callSummary` / `optionRow` 等是 v4.6 之前独立来电卡片遗留，目前未调用，可在合适时清理（清理前 grep 确认无引用）。
- `docs/coolapk-post.md` 与酷安发布文案在发版时同步更新；GitHub Release 需另传 APK 附件。
