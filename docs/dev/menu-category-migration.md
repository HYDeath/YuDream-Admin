# 一级菜单分类收敛：迁移与核对

> **适用范围**：`sysMenu` 集合中插件共享分类（`plugin-category:*`）的重排。
> **背景**：后台一级图标栏原按插件业务继续分化，实际长到 10 个以上一级入口。收敛为 7 个：MC、内容、社交、题库、客户端、交易、工具。

## 1. 分类对照（权威值）

| 分类码 | 名称 | 图标 | sort | 收拢的原有入口 |
|---|---|---|---|---|
| `mc` | MC | `morph:gamepad-2` | 100 | 原 `mc`、`play`（休闲玩法） |
| `social` | 社交 | `morph:messages-square` | 90 | 原 `social`、`campus` 中身份/注册/档案类 |
| `content` | 内容 | `morph:newspaper` | 80 | 原 `content`、`appearance`（站点主题） |
| `exam` | 题库 | `morph:book-open` | 70 | 原 `campus` 中的题库（独立成栏） |
| `client` | 客户端 | `morph:monitor-down` | 60 | 原 `client` |
| `trade` | 交易 | `morph:coins` | 50 | 原 `trade` |
| `tools` | 工具 | `morph:wrench` | 40 | 原 `tools`、`todo`、插件自定义 `office` |

已下线：`campus`、`appearance`、`play`、`todo`、`office`。宿主保留这些编码的解析（名称/图标不变），旧插件清单不会加载失败，但新插件不得再声明。

## 2. 自动迁移（默认路径，无需人工操作）

1. 升级插件 JAR 与宿主后启动。`PluginAppService.projectRuntimeMenus` 在 `MISSING_ONLY` 提前返回**之前**调用 `PluginMenuProjectionService.rebindRetiredCategoryParents`。
2. 该方法遍历该插件名下的模块菜单（`plugin:{code}:module:{moduleName}`）：
   - 仅当 `parentCode` 是 `plugin-category:{已下线编码}` 且插件清单声明了分类时才改写；
   - 目标分类记录不存在时按内置常量补建（`saveIfMissing` 语义），不会覆盖管理员改过的名称/图标/排序；
   - 改完后父级不再属于下线集合，重复执行无写入，日志 `Rebound plugin menu ... from retired category ...` 只在真正改写时出现。
3. 不属于任何插件的自定义根分类、管理员手工建的一级节点保持不变。
4. 旧分类记录不删除：`MenuAppService` 在渲染时丢弃无可见子节点的 CATEGORY，因此校园等旧入口会自然从图标栏消失；需要彻底清理时可手工删除（见 §3）。

## 3. 人工核对与兜底

在 MongoDB 中查残留（只读）：

```javascript
// 仍挂在已下线分类下的插件模块菜单
db.sysMenu.find({
  type: "CATEGORY",
  parentCode: { $in: [
    "plugin-category:campus", "plugin-category:appearance",
    "plugin-category:play", "plugin-category:todo", "plugin-category:office"
  ]}
}, { code: 1, name: 1, parentCode: 1, pluginCode: 1 })

// 已下线分类记录本身
db.sysMenu.find({ code: { $in: [
  "plugin-category:campus", "plugin-category:appearance",
  "plugin-category:play", "plugin-category:todo", "plugin-category:office"
]}}, { code: 1, name: 1, visible: 1 })
```

正常情况下第一条应返回空。若仍有记录：

- 确认对应插件已升级到声明新分类的版本并已启用（未启用的插件不投影，也不会被重绑，启用时自动处理）；
- 确认记录的 `pluginRegistrationKey` 以 `module:` 开头；`parent:`/`route:` 节点的父级是模块菜单码，不参与本迁移；
- 管理员若把这些菜单挪到别处，宿主不会改回来，这是刻意保留的人工优先级。

需要彻底清理旧分类记录时（**不可逆，先备份**）：

```javascript
db.sysMenu.deleteMany({
  code: { $in: [
    "plugin-category:campus", "plugin-category:appearance",
    "plugin-category:play", "plugin-category:todo", "plugin-category:office"
  ]},
  // 双保险：只删已无子节点的记录
})
```

删除前先执行上面第一条查询确认无残留子节点，否则子菜单会变成孤儿（`MenuAppService` 会丢弃无父级的非根节点，表现为菜单整体消失）。

## 4. 插件侧清单改动

本次收敛涉及的插件（`plugin.yml` 的 `menu.category`）：

| 插件 | 原分类 | 新分类 |
|---|---|---|
| `questionbank` | campus | exam |
| `cas`、`edu-verify`、`yudream-student-info`、`registration-review` | campus | social |
| `minecraft-activity-proof` | campus | mc |
| `mc-terrain-theme`、`neco-pixel` | appearance | content |
| `mc-pet`、`mcguess`、`polls`、`pony`、`wordle` | play | mc |
| `todo`、`project-progress` | todo | tools |
| `ai-office` | office（自定义） | tools |

新增功能时不再新开一级入口：能落进上面 7 个分类的一律复用，确实跨业务面时才评估新分类，并在 `PluginMenuCategory` 与本文档同步登记。
