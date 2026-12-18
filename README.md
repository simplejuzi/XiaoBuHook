# 小布指令hook

为 ColorOS「小布指令」的**自动指令**增加执行条件的 LSPosed 模块。  
典型场景：自动指令在连上指定蓝牙耳机时打开汽水音乐，但在**打游戏（游戏在前台）时不想被切走**——现在可以给这条指令加「前台 App 黑名单：游戏」，条件不满足就静默跳过本次执行。

> 适配版本：小布指令 **17.8.0**（ColorOS 17 / 一加 16 实测）  
> 框架要求：LSPosed **API 102**（minApiVersion 101 / targetApiVersion 102）  
> 当前版本：**v4.4**

---

## 功能一览

### 每条自动指令独立的条件

条件按「单条指令 id」保存在小布进程自己的数据目录中，互不影响。支持 6 类条件，每一类都有独立开关，并支持 **全部满足（AND）/ 任一满足（OR）**：

| 条件 | 说明 |
|---|---|
| 前台 App 黑名单 | 这些 App 在前台时**不执行**（如微信、游戏） |
| 前台 App 白名单 | 仅当这些 App 在前台时才执行 |
| 屏幕状态 | 不限制 / 仅亮屏 / 仅熄屏 |
| 锁屏状态 | 不限制 / 仅锁屏 / 仅解锁 |
| 时间段 | 24 小时制起止时间，支持跨午夜（22:00 ~ 06:00） |
| 充电状态 | 不限制 / 仅充电中 / 仅未充电 |

- 总开关「启用条件拦截」控制本条指令是否生效。
- 前台检测失败时的兜底策略可选「放行（默认）/ 拦截」。
- 条件改动**立即生效**，无需重启小布作用域。

### 在小布编写指令的页面内直接设置

打开任意一条已有自动指令的编辑页，在「如果 / 就」下方会出现与原页风格一致的「执行条件」卡片：

- 点击打开 COUI 风格底部弹层，逐项开关条件、设置黑/白名单、屏幕/锁屏/充电、时间段；
- 应用选择器支持按**应用名或包名搜索**，点选即存；已选应用以图标胶囊标签展示；
- 「复制 / 粘贴」可把一条指令的条件套用到另一条；
- 「调试信息」默认折叠，点开后能看到当前前台 App、最近一次判定结果与运行日志（前排障用）。

### 模块管理页

点击桌面图标进入「小布指令hook」管理页：

- **运行状态**：小布版本 / 适配检查、root 可用性、小布进程 pid、模块最近一次加载记录、已配置条件数量；
- **已配置的指令**：总览所有带条件的指令及其摘要，可逐条清除；
- **备份与恢复**：导出全部条件 JSON 到剪贴板、从剪贴板导入、清空全部条件；
- **运行日志**：查看 / 清空运行时诊断日志；
- **重启小布指令**：一键停止并重新拉起小布（升级模块后需重启一次作用域）；
- **版本更新**：启动时自动检查 GitHub Releases 是否有新版本，发现新版本后可在应用内下载（带进度条与百分比）并调起系统安装器。

### 检测与拦截点

在小布 17.8.0 的执行链上同时挂了多道判断，任一入口被调用都会检查条件：

- 触发判定前（`tr.i`）
- 入队 WorkManager 前（`e16.a`，批量剔除不满足条件的指令 id）
- WorkManager 真正执行前（`lw5.B`）
- 单条立即执行（`lw5.C / lw5.D`）
- 单条/入队入口均不满足时直接跳过，不再启动音乐 App

前台 App 探测按优先级依次尝试 `OplusActivityManager.getRunningTasks`、`getAllTopAppInfos`、`getRunningAppProcesses`、系统 `ActivityManager`、`UsageStatsManager`，取到即用。

---

## 安装与使用

1. 从 [Releases](../../releases) 下载最新 APK 安装（LSPosed 模块，覆盖安装签名不变）。
2. 在 LSPosed 管理器中启用「小布指令hook」，作用域勾选 **小布指令**（`com.coloros.shortcuts`），然后重启小布作用域。
3. 打开小布指令 → 编辑任意一条已有自动指令 → 下滑找到「执行条件」卡片即可设置。
4. 若在管理页使用状态读取、条件导入导出等需要 **root** 的功能，请给本应用授予 root 权限；小布编辑页内的条件设置本身不依赖 root。

**注意**

- 新建自动指令时还没有指令 id，先保存一次指令，再重新进入编辑页即可看到条件卡片。
- 条件跟随指令 id：删除指令后其条件不再生效，可在管理页「已配置的指令」中清除残留项。
- 模块内写死了小布 17.8.0 的类名与资源 id；小布升级后若管理页提示“未适配此版本”，需要重新适配。
- 应用内更新需要允许本应用「安装未知应用」，首次更新时会引导到系统设置页。

---

## 构建

环境：Android SDK（API 35 / build-tools 35）、JDK 17、Gradle Wrapper。

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug
```

- `libxposed-api-local.jar` 是按 libxposed API 102 官方 sources 编译出的编译期 API 桩，`compileOnly` 引入，不会打进 APK。
- 产物位于 `app/build/outputs/apk/debug/app-debug.apk`。

## 目录结构

```
app/src/main/java/com/xiaobu/condition/
  HookEntry.java         模块入口：保存 ClassLoader、注册各 hook、按条件过滤指令 id
  EditPageInjector.java  编辑页注入的条件卡片与各类弹层（全部用 COUI 资源/配色）
  ConditionStore.java    按指令 id 存取条件（小布进程内闭环读写）
  Config.java            条件模型、JSON 序列化与判定逻辑
  ForegroundApp.java     前台 App 多路探测
  Coui.java              COUI 资源取值助手（带兜底）
  Shell.java             管理页 root shell 读写助手（适配 CE/DE 数据目录）
  Diag.java              运行时诊断日志
  SettingsActivity.java  模块管理页与版本更新 UI
  UpdateManager.java     GitHub Releases 检查更新与 APK 下载
  ApkProvider.java       给系统安装器提供 content:// 安装包
  AppRestarter.java      重启小布指令
app/src/main/resources/META-INF/xposed/   LSPosed 入口与元数据
```

## 免责声明

本项目仅用于个人学习与设备自动化体验优化，请勿用于违反法律法规或侵犯他人权益的用途。修改系统应用运行逻辑存在一定风险，使用前请确保了解如何通过 LSPosed 停用模块。
