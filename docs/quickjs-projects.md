# QuickJS 多文件脚本与公共库

已有的单文件脚本可以继续使用。不写 `moduleMode` 时，运行时沿用 `classic` 模式。如果需要用 `import` 拆分代码，把项目切到 `esm`，并在入口文件用 `export` 导出要调用的函数。

## 一张可拆分的车票

下面的项目把消息里完整的 `[车票]` 标记换成一行站名。将这四个文件按目录放好，用 UTF-8 保存。压缩时让 `manifest.json` 位于 ZIP 根目录，然后导入并在助手中启用。

| 路径 | 用途 |
| --- | --- |
| `manifest.json` | 声明脚本入口和消息渲染能力 |
| `main.js` | 处理消息 |
| `src/ticket.js` | 拼接车票文字 |
| `data/route.json` | 保存出发站和到达站 |

**manifest.json**

```json
{
  "id": "night-ticket",
  "name": "夜班车票",
  "moduleMode": "esm",
  "entry": "main.js",
  "capabilities": ["render"]
}
```

**main.js**

```js
import { ticket } from "./src/ticket.js"

export function renderMessage({ text }) {
  return text.replaceAll("[车票]", () => ticket())
}
```

**src/ticket.js**

```js
import route from "../data/route.json" with { type: "json" }

export function ticket() {
  return route.from + " 开往 " + route.to
}
```

**data/route.json**

```json
{ "from": "雾港北", "to": "松岭镇" }
```

助手回复「末班车 [车票]」时，聊天里会显示「末班车 雾港北 开往 松岭镇」。流式回复只写到「[车」时不会提前替换。

相对路径以发起导入的文件为准，写全扩展名。CSS 和 HTML 可以按文本导入，例如在 `main.js` 中用 `import css from "./styles/ticket.css" with { type: "text" }`。移动文件时，同步修改引用它的路径。保存会检查静态依赖，命名导出拼错等问题可能要到调用时才会出现在运行日志里。

## 多个脚本共用一份代码

把通用函数放到独立的公共库项目中。例如创建 ID 为 `ticket-utils` 的库，设置 `kind` 为 `library`、`moduleMode` 为 `esm`，入口 `main.js` 导出下面的函数。

```js
export function formatRoute({ from, to }) {
  return from + " 开往 " + to
}
```

在车票项目中添加并确认这个库的依赖，再将 `src/ticket.js` 改成以下内容。

```js
import { formatRoute } from "@lib/ticket-utils"
import route from "../data/route.json" with { type: "json" }

export const ticket = () => formatRoute(route)
```

- **只引用库入口。** 库可以拆成多个文件，其他项目只能从 `@lib/库ID` 导入公开的函数。公共库不能依赖其他库，也不能独立启用或注册命令、工具。
- **确认后才更新。** 项目保存一份库的版本和源码快照。修改或删除原库不会改变现有项目。需要新代码时，检查变更并主动更新依赖。
- **只添加信任的库。** 库和宿主脚本在同一个 QuickJS 实例中运行，能使用宿主当前调用获准的能力。确认依赖前，请检查代码和宿主权限，尤其是网络访问和存储权限。
- **离线分享用 ZIP。** 已锁定的依赖随项目一起导出。导入者可以直接使用该快照，无需另外安装同名库。不要手动修改 ZIP 内的 `.rikka/` 锁记录。
