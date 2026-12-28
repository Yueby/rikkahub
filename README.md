<div align="center">
  <img src="docs/icon-ex.png" alt="RikkaHub Ex Icon" width="108" />
  <h1>RikkaHub Ex</h1>

基于 [RikkaHub](https://github.com/rikkahub/rikkahub) 构建的个人增强版 Android 原生 LLM 客户端，遵循 Material 3 Expressive 设计语言，支持与官方原版独立共存。

[![Latest Release](https://img.shields.io/github/v/release/Yueby/rikkahub?include_prereleases&label=Release&color=6366F1)](https://github.com/Yueby/rikkahub/releases/latest)
[![License: AGPL-3.0](https://img.shields.io/badge/License-AGPL--3.0-blue.svg)](LICENSE)

</div>

---

## 下载与安装

前往 [GitHub Releases](https://github.com/Yueby/rikkahub/releases/latest) 下载安装包：

- **`RikkaHub-Ex-*-arm64-v8a.apk`**：推荐用于绝大多数现代 Android 手机（体积更小）。
- **`RikkaHub-Ex-*-universal.apk`**：通用架构安装包。

安装后支持**应用内检查更新与直连下载安装**（进入 **设置 → 关于 → 检查更新**，下载完成后自动校验并调起系统安装器，无需跳转浏览器）。

自动和手动检查均从 GitHub 最新正式版的附件读取 `update.json`，不消耗 GitHub REST API 额度。下载或复用缓存中的安装包时，应用会核对大小、SHA-256 和签名。若使用 ex.15 或更早版本时遇到 HTTP 403，可从上方发布页下载新版覆盖安装。

> [!NOTE]
> 本项目为基于上游 [rikkahub/rikkahub](https://github.com/rikkahub/rikkahub) 的独立增强分支，与上游官方团队无隶属关系。遇到本增强版相关问题请在本仓库反馈，请勿向上游仓库提交。

---

## RikkaHub Ex 核心增强特性

全部增强模块隔离在 `app/.../enhancement/` 独立包中，尽量减少对上游核心主链路的侵入，便于持续同步上游更新：

### 1. 独立共存与个人分发
- **独立应用标识**：使用独立包名 `me.rerere.rikkahub.ex`、带 **`EX`** 角标的自适应图标与独立 WebDAV 备份目录前缀，可与官方原版 RikkaHub 同时安装互不干扰。
- **应用内自更新**：从 `Yueby/rikkahub` GitHub Releases 获取更新，按设备 ABI 推荐安装包，复用应用代理设置并显示下载进度。下载及重定向仅允许 GitHub 受信任域名的 HTTPS 链接。下载完成和复用缓存时均核对已知的发布文件大小，解析 APK 并验证包名。同包名 APK 的签名证书 SHA-256 摘要必须与已安装应用相同。调试版可另行安装已签名的正式版包。更新详情打开期间完成的新下载可自动调起系统安装器。
- **自动化发布流水线**：提供独立的 `.github/workflows/ex-release.yml`，推送 `v*-ex.*` 标签即可自动签名打包双 APK + 混淆映射，并按提交类型自动汇总生成 Release Notes。

### 2. 交互式 HTML 卡片（`rikka-card`）
- **原生明暗主题同步**：卡片天然适配软件内的**亮色 / 暗色模式**与 Material 3 动态配色——无论卡片使用纯 HTML、`--md-*` 主题变量、`html[data-theme="dark"]`、标准 `@media (prefers-color-scheme)` 还是 `window.matchMedia` / `rikka-theme-change` 事件，均会随应用主题实时无刷新切换。
- **智能视口自动唤醒**：基于视口可见比例、滚动边缘与居中优先级自动管理活跃 WebView 池，单条长消息多卡滚动与手动固定唤醒均稳定流畅。
- **安全双向桥接与全屏交互**：支持卡片状态持久化、变量读写、扩展动作调用、二次确认发消息与一键全屏展开，默认严禁外链与非公开地址请求。

### 3. QuickJS 扩展脚本系统
- 内置沙箱化 QuickJS 运行时，支持为助手按需勾选启用脚本扩展。
- 在扩展脚本页点右上角「＋」新建脚本，或从文件、链接导入。点脚本卡片进入详情，在右上角「更多」里导出、检查更新、复制 AI 调试包或删除脚本。只有配置了更新链接的脚本才显示「检查更新」。
- 保留旧版单文件脚本的写法。新项目可以把逻辑、样式和数据拆到不同文件，也能引用其他项目共用的工具库。参见[多文件脚本与公共库示例](docs/quickjs-projects.md)。
- 导出或分享的是已保存的版本。单文件可选 `.js` 或 `.zip`，带额外文件、目录或依赖的项目使用 `.zip`。导出包含源码、清单和已锁定的库，不含 KV 存储。分享前请检查源码中是否写有密钥等私密信息。
- 支持输入/输出消息变换、自定义工具与斜杠命令、运行日志排查与独立存储；可将传统复杂正则状态栏重构为结构清晰的原生 MD3 卡片扩展。

### 4. AI 设置助手（Settings Agent）
- 通过对话直接查询与修改服务商、模型、助手参数、正则规则与扩展配置。
- 手动编辑世界书时，点条目会在同一个底部面板里打开编辑页。返回会放弃本次条目修改，点「确定」会把修改放入世界书草稿。最后在世界书页点「确定」才会保存，点「取消」会放弃整份草稿。
- 直接说「把世界书里角色的称呼从老周改成周叔」，助手可以定位原文并只提交需要修改的片段。助手提示词、正则、快捷消息、模式注入、部分全局提示词、QuickJS 脚本和自建 Skill 文本也支持局部替换。
- **审批与撤销**。确认前可以查看差异。同一目标可一次修改多处，版本变化、匹配不唯一或范围重叠时整批取消。可以在对话里要求撤销刚才的修改，反向修改仍需审批。无法生成唯一的反向匹配时，助手需要重新读取并核对。
- **设置快照**会恢复整份应用设置，也会影响后来改过的其他设置。快照不包含 QuickJS 源码和 Skill 文件，重要脚本请先导出留存。

### 5. 上下文优化与稳定性增强
- 当接口分段返回工具参数时，聊天页会显示工具名称和已收到的字符数。连续成功的同类设置读取可展开查看每次结果。独立的记忆、会话和设置读取最多可同时执行 3 项，写操作仍按顺序执行。长网页和工作区文本可分段读取，工作区还支持按关键词定位。
- **工具声明统计**在开启提示词缓存诊断后显示工具数量、声明大小、估算 Token 和重复描述数量。声明用量按 UTF-8 字节数估算，与消息用量分开显示。
- **提示词缓存诊断与 Token 构成透视**：聊天顶栏一键查看连续多轮的 Prompt 前缀命中率、分叉位置与 5 类（系统 / 记忆 / 文档与媒体 / 工具调用 / 对话历史）估算 Token 占比条。
- **Prompt 前缀稳定化**：按会话冻结动态日期等易变前缀、动态注入尾部合入，提升长对话 Prompt Cache 命中率。
- **历史长工具结果折叠 + 按需回查**：自动截断/折叠旧轮大体积工具输出以节省上下文，AI 可随时通过 `read_history_message` 工具精准取回原始细节。
- **无依赖本地记忆预召回（BM25）**：可选开启中英文分词 + CJK 二元组本地记忆预召回，减少额外工具翻找轮次。
- **中转兼容与安全附件清理**：中转异常空回复防空兜底；存储管理提供孤立附件安全扫描与清理（自动保护数据库消息、收藏、设置图片、草稿与活跃队列）。

---

## 继承自上游 RikkaHub 的完整能力

保留并持续同步上游全部原生特性：Material 3 Expressive 界面、多提供商（OpenAI / Google / Anthropic 兼容协议）、Workspace 本地 Linux 沙箱、Phone Use、多模态生图/生视频、MCP & Skills、Markdown / LaTeX / Mermaid 渲染、多引擎联网搜索、文件记忆库、SillyTavern 角色卡导入与 Web 访问等。

---

## 构建与开发

```bash
./gradlew assembleGithubDebug    # 构建 Debug APK (me.rerere.rikkahub.ex.debug)
./gradlew assembleGithubRelease  # 构建签名 Release APK (me.rerere.rikkahub.ex)
./gradlew test                   # 运行全量 JVM 单元测试
./gradlew spotlessApply          # 格式化相对上游修改的 Kotlin 文件
```

> Release 签名需在本地 `local.properties`（已被 `.gitignore` 忽略）或 GitHub Secrets（`KEY_BASE64`、`SIGNING_CONFIG`）中配置密钥库信息。

---

## 致谢与协议

- 上游项目：[rikkahub/rikkahub](https://github.com/rikkahub/rikkahub)
- 上游文档：[docs.rikka-ai.com](https://docs.rikka-ai.com/zh/introduction)
- 开源协议：本项目继续遵循 [GNU Affero General Public License v3.0](LICENSE)（AGPL-3.0）。
