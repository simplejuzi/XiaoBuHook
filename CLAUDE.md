# CLAUDE.md

接手本项目前请先读：

1. [`AGENTS.md`](AGENTS.md)：项目定位、硬约束、构建命令、文件地图、常见改动入口、当前状态与待办。
2. [`docs/AI_HANDOFF.md`](docs/AI_HANDOFF.md)：小布 17.8.0 逆向到的关键类/方法、数据文件格式、各功能实现细节、排查日志与真机验证清单。

核心提醒：

- 这是 LSPosed 模块（`com.xiaobu.condition`），作用域仅小布指令（`com.coloros.shortcuts`），适配 17.8.0；宿主类全部走反射，不要硬引用。
- 当前版本 v5.1.2。功能：每条自动指令的执行条件（含电量阈值）+ 「如果 → 来电」联系人多选/自动响铃 + 「如果」触发条件里的「微信语音/视频来电」（小布进程 root 监听，模块 App 只负责 Hook）。
- 修改后同步 `app/build.gradle` 版本号、`README.md` 更新日志、`docs/coolapk-post.md`；构建用 `./gradlew assembleDebug --no-daemon`。
- v5.1.2 微信触发条件、v4.8 微信来电、v4.7 电量条件、v4.6.3 来电全链路均尚未真机验证，清单见 `docs/AI_HANDOFF.md` §6。
