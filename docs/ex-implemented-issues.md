# RikkaHub Ex 上游 Issue 追踪清单

> 本清单记录 `rikkahub/rikkahub` 上游 Issues 在 **RikkaHub Ex** 中的处理状态，用于防止后续会话或新对话重复评估、重复提议或重复实现已覆盖的需求。
>
> **维护规则**：
> - 调研上游 Issues 或规划新功能前，先核对本文件。
> - 每次实现、等价覆盖、撤回或明确排除某个上游 Issue 后，在对应表格中同步登记。

---

## 一、已明确实现 / 修复的上游 Issues

| 上游 Issue | 状态 | 对应 PR / 版本 | 实现概要 |
| --- | --- | --- | --- |
| `#1814` / `#1837` | 已整合 | 上游 `4da52bd79` | 快速模型审核仅用于 Ex 自动档允许的候选操作，审核失败回退手动审批，不增加独立开关 |
| `#2492` | 已修复 | 上游 `f9b7ba02c` | 未知类型附件按内容识别可读文本，保留 Ex 大小限制 |
| `#2441` | 已修复 | 上游 `e9ced3b54` | 块级公式支持选中和复制 |
| `#2484` | 已修复 | PR #17 / 上游 `559c1dafc` | Gemini / Vertex 工具声明改用 Schema 关键字白名单，保留名为 `deprecated` 的正常参数和默认值 |
| `#2482` / `#2464` / `#2327` | 已修复 | PR #17 / `v3.4.1-ex.4` | Gemini 内置搜索与记忆/MCP 并行调用时保持单轮边界、跨帧 `parts` 顺序及多帧 `thoughtSignature` 合并 |
| `#2480` | 已实现 | PR #20 / `v3.4.1-ex.4` | SSH 与非 rootfs 工作区 Skill 创建支持，新增审批门控 `save_skill` 工具与内置 `skill-creator` 模板 |
| `#2474` | 已实现 | PR #19 / `v3.4.1-ex.4` | `:search` 模块 18 个 API Key 搜索源支持同请求多 Key 故障转移（`ApiKeyFailover`） |
| `#2470` | 已实现 | PR #20 / `v3.4.1-ex.4` | 工作区文件通过 `workspace_present_file` 以文件卡片回传对话，支持打开、SAF 保存与分享 |
| `#2469` | 已实现 | PR #18 / `v3.4.1-ex.4` | 支持上传 `.dat` 等未知后缀可读文本文件（8 KiB 文本嗅探 + UTF-16 BOM） |
| `#2467` | 已实现 | PR #30 | `svg` / `svg-card` 围栏和裸 SVG 统一使用聊天卡片，支持自适应预览、源码和全屏。Mermaid 预览与卡片区内手势接管已分别由 `Mermaid` 和 `CardTouchGestureDecider` 实现 |
| `#2463` | 已实现 | PR #18 / `v3.4.1-ex.4` | 助手/全局记忆独立导出与预览式合并导入（`MemoryTransfer`） |
| `#2443` | 已实现 | PR #18 / 上游 `c8a5486ce` | 保留 `forkFromLastCompression` 自动精简设置，未启用时可按分支选择是否从上次压缩处开始 |
| `#2434` / `#2334` | 已修复 | PR #17 / `v3.4.1-ex.4` | 聊天与悬浮窗 Markdown 中本地及自定义根 SSH 工作区文件链接点击处理与路径越界防护 |
| `#2424` | 已实现 | PR #20 / 上游 `090f23017` | 保留单条及拆分气泡引用入口，支持 Markdown 引用并兼容旧草稿 `ChatDraft.quotedText` |
| `#2419` | 已实现 | PR #20 / `v3.4.1-ex.4` | 自定义主题支持用户/助手聊天气泡配色及 WCAG 对比度文字色自动计算 |
| `#2411` | 已实现 | PR #19 / `v3.4.1-ex.4` | MCP Server 新增 `forwardInstructions` 可选开关，将服务端指令按确定顺序注入稳定前缀 |
| `#2394` | 已实现 | PR #18 / `v3.4.1-ex.4` | 普通助手开启近期对话参考时提供分页 `conversation_read` 工具（按助手严格隔离） |
| `#2386` | 已实现 | PR #20 / `v3.4.1-ex.4` | 实时记忆整理与周期性做梦（全量复盘）模型分离，支持实时阶段跟随当前聊天模型 |
| `#2312` | 已实现 | PR #19 / `v3.4.1-ex.4` | 助手级持久化上下文压缩提示词（`Assistant.compressPrompt`），同步接入自动与手动压缩 |
| `#2311` | 已修复 | PR #17 / `v3.4.1-ex.4` | 持久化前将内联 Base64 图片（含嵌套工具输出与中断流）本地化为文件 |
| `#2298` | 已实现 | PR #19 / `v3.4.1-ex.4` | 聊天多选模式下批量删除消息/整轮对话，联动清理收藏与孤立附件 |
| `#2282` | 已实现 | PR #19 / `v3.4.1-ex.4` | 提供商刷新远端模型目录后标记已配置但缺失的模型，不自动删除用户配置 |
| `#2255` | 已实现 | PR #30 | 划选助手正文或推理中的片段后可「引用并提问」，选中文字直接进入输入框的引用，系统剪贴板保持原样 |
| `#2127` | 已修复 | PR #17 / `v3.4.1-ex.4` | 文件清理保护设置中正在引用的助手头像、背景与用户头像资源 |
| `#2126` | 已修复 | PR #17 / `v3.4.1-ex.4` | 工作区缓存导出按唯一目录隔离，安全保留文件名/后缀并自动清理 24 小时过期缓存 |
| `#1763` | 已实现 | PR #19 / `v3.4.1-ex.4` | Skill frontmatter 支持 `disable-model-invocation: true`，屏蔽模型自动调用，仅允许显式 `/skill-name` |

### 上游已实现（旧 Issue 未关闭）

| 上游 Issue | 实现概要 | 源码位置 |
| --- | --- | --- |
| `#1629` | Responses API 解码 `reasoning_text` 流式片段，并在重放非加密推理时回传该字段 | [ResponseApiStreamDecoder.kt:61](../ai/src/main/java/me/rerere/ai/provider/providers/openai/ResponseApiStreamDecoder.kt#L61)、[ResponseAPI.kt:409](../ai/src/main/java/me/rerere/ai/provider/providers/openai/ResponseAPI.kt#L409)、[ResponseApiRequestMessageTest.kt:359](../ai/src/test/java/me/rerere/ai/provider/providers/openai/ResponseApiRequestMessageTest.kt#L359) |
| `#1006` | 模型被移除后，历史消息仍可通过 `modelSnapshot` 显示原模型名称 | [Message.kt:26](../ai/src/main/java/me/rerere/ai/ui/Message.kt#L26)、[Message.kt:104](../ai/src/main/java/me/rerere/ai/ui/Message.kt#L104)、[Conversation.kt:230](../app/src/main/java/me/rerere/rikkahub/data/model/Conversation.kt#L230) |
| `#1938` | 原单为单会话内多选删轮次（与 `#2298` 重复，已在 PR #19 实现）；全部历史对话的批量勾选删除可从侧边抽屉进入历史页使用 | [ChatDrawer.kt:741](../app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatDrawer.kt#L741)、[HistoryPage.kt:72](../app/src/main/java/me/rerere/rikkahub/ui/pages/history/HistoryPage.kt#L72)、[HistoryVM.kt:37](../app/src/main/java/me/rerere/rikkahub/ui/pages/history/HistoryVM.kt#L37) |

---

## 二、已由 RikkaHub Ex 自有增强方案等价覆盖的上游 Issues

| 上游 Issue | 覆盖程度 | 对应 PR / 版本 | Ex 实现说明 |
| --- | --- | --- | --- |
| `#1324` | 已覆盖 | PR #1 / #13 / #15 | QuickJS 扩展脚本系统（渲染卡片、AI 工具、动态提示词、回复后处理、卡片动作、斜杠命令、全局/会话 KV、URL 安装更新、AI 调试包） |
| `#2475` / `#535` | 已覆盖（HTML 卡片） | PR #1 / #10 / #13 / #22 / #24–#27 | 对话内嵌可交互 HTML 卡片（WebView 池化、近视口保活、`SafeCardSlotLayout` 防崩、全屏预览、顶栏溢出菜单、PNG 分享），SVG 与 Mermaid 见 `#2467` |
| `#264` | 已覆盖 | PR #7 / #12 / #15 | SillyTavern V2/V3 角色卡完整导入（世界书、次关键词与逻辑、正则、备选开场白分支、头像与背景）、大世界书搜索/筛选/批量启停/触发模拟器、AI 设置助手世界书工具 |
| `#1542` / `#1669` | 部分覆盖 | PR #8 / #11 / #15 | 协议级缓存标记、用户锚点前缀稳定、阶梯瞬态折叠、磁盘持久化、12 轮缓存命中走势与 7 类上下文 Token 构成诊断 |

---

## 三、已撤回 / 明确暂不纳入的上游 Issues

| 上游 Issue | 决策 | 记录说明 |
| --- | --- | --- |
| `#2296` | **已撤回（不再引入）** | PR #18 曾实现消息下方内联完整用量统计开关，已于 `c9a8c55f` 主动撤回，不再重新加入 |
| `#1899` | **暂不纳入（等上游）** | 远程服务器模式 / 多端同步；上游已在独立仓库 `rikkahub-core` 推进 Rust 后端迁移，避免分叉冲突 |
| `#972` | **暂不纳入（等上游）** | 无限上下文与分层记忆底层大重构；同上，等待上游架构定型 |

---

## 四、已盘点但尚未实现的高价值候选（供后续参考）

> 以下条目确认尚未实现，后续若决定开发，完成后请移至表一。

- `#1053`：实时 Token 计价、消费明细与缓存节省金额统计
- `#1927`：模型添加/删除记忆时的用户审批确认开关
