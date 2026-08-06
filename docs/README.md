# OpenST Downloader — 设计文档

将 [OpenST 档案馆](https://github.com/OpenST-mc/website) 集成进 Minecraft 的纯客户端 Fabric 模组，支持浏览、搜索与一键下载生电投影文件（`.litematic`）至 `schematics/OpenST/`。

---

## 技术栈

| 项 | 说明 |
|---|---|
| Minecraft | 1.21 |
| 加载器 | Fabric Loader 0.19.3 |
| 映射 | Mojang Official (mojmap) |
| 运行时 | Java 21 |
| 前置依赖 | Fabric API |
| UI 框架 | [owo-lib](https://docs.wispforest.io/owo/ui/) |
| 网络请求 | Java 内置 `java.net.http.HttpClient`（Java 11+），全异步 |
| 线程模型 | 所有网络与文件 I/O 在独立线程池执行，UI 更新通过 `MinecraftClient.execute()` 回主线程 |
| 图片解码 | [webp-imageio](https://github.com/nintha/webp-imageio) 运行时 WebP → BufferedImage |
| 图片解码 | [webp-imageio](https://github.com/nintha/webp-imageio) 运行时 WebP → BufferedImage |
| 配置 | [owo-config](https://docs.wispforest.io/owo/config/) 注解驱动，自动生成 GUI 配置界面 |
| i18n | 暂不实施，代码预留国际化扩展点 |
| ModMenu | 兼容集成（owo-config 自动注册配置入口） |

---

## 项目结构

```
src/main/     → 公共代码（数据模型、工具类）
src/client/   → 客户端专属（UI、下载、缓存、纹理渲染）
```

---

## 架构概览

```
┌─────────────────────────────────────────────┐
│  Minecraft 客户端                            │
│  ┌──────────┐  ┌──────────┐  ┌────────────┐ │
│  │  GUI 层  │  │ 数据层   │  │  下载层     │ │
│  │ (owo-ui) │  │(database)│  │(HttpClient) │ │
│  └────┬─────┘  └────┬─────┘  └──────┬─────┘ │
│       │             │              │         │
│       ▼             ▼              ▼         │
│  浏览/搜索      离线缓存        下载文件       │
│  标签筛选      版本比对      schematics/     │
│  预览图渲染    JSON解析       OpenST/        │
└─────────────────────────────────────────────┘
        │                      ▲
        ▼                      │
  CDN / GitHub Raw ────────────┘
  (cdn.openstmc.com)
```

---

## 一、数据加载

### 数据源

| 来源 | 路径 | 用途 |
|---|---|---|
| 种子数据 | jar 内 `resources/assets/openst_downloader/data/` | 首次启动无缓存时使用，复制到 `config/openst_downloader/` |
| 本地缓存 | `config/openst_downloader/database.json` | 离线使用，启动时加载 |
| 在线实时 | GitHub Raw | 在线更新源 |

> `database.json` 和 `tags.json` 均打包在 jar 内作为种子数据，确保离线首次启动也可正常浏览。

### 版本比对策略

- 启动时加载本地数据库，同时后台向在线源发起请求。
- 对在线源的 JSON 全文计算 **SHA-256** 哈希，与本地缓存哈希比对。
- 若哈希不一致 → 弹出通知"档案馆有更新，是否加载？"。
- 用户可在 GUI 中手动点击"刷新"按钮强制更新。

---

## 二、下载

### URL 构造

```
默认 CDN:
https://cdn.openstmc.com/https:/raw.githubusercontent.com/OpenST-mc/website/main/archive/archive/

可选直连:
https://raw.githubusercontent.com/OpenST-mc/website/main/archive/archive/

拼接规则:
{base_url}/{机器id}/{filename}
```

### 配置文件

使用 **owo-config**（owo-lib 自带注解配置系统），提供游戏内 GUI 配置界面，自动集成 ModMenu。

配置类示例结构：

```java
@Config(name = "openst-downloader", wrapperName = "OpenSTDownloaderConfig")
public class OpenSTConfig {
    @RangeConstraint(min = 1, max = 600)
    public int requestTimeout = 60;
    
    public String downloadBaseUrl = "https://cdn.openstmc.com/...";
    public String databaseUrl = "https://raw.githubusercontent.com/.../database.json";
    public String tagsUrl = "https://raw.githubusercontent.com/.../tags.json";
}
```

- 自动序列化为 `config/openst-downloader.json`。
- 选项通过 owo-ui 自动生成配置界面，无需手动编辑 JSON。
- 默认可使用 CDN 代理，用户可在 GUI 内改为直连或自定义地址。

### 下载目录

```
.minecraft/schematics/OpenST/{filename}
```

### 下载行为

1. 玩家点击下载按钮 → 弹出确认对话框（显示文件名、大小预估）。
2. 文件已存在 → 弹出询问：覆盖 / 跳过 / 取消。
3. 下载中 → GUI 显示进度条（需要从 HTTP 响应头 `Content-Length` 获取总大小，按已接收字节计算百分比）。
4. 下载完成 → Toast 提示或 GUI 内反馈。

### 下载质量控制

- **传输校验**：下载完成后比对 `Content-Length` 与实际字节数，不一致则自动重试（最多 3 次）。
- **格式校验**：`.litematic` 文件实质为 ZIP 内含 NBT 数据，通过 `ZipInputStream` 尝试读取，能正常打开即为有效。`.zip` 文件同理。
- **并发限制**：最多同时 10 个文件并行下载（文件体积小，无需断点续传）。
- **原子写入**：先写入临时文件（`.tmp`），完成后 `rename` 到目标路径，避免下载中断留下残缺文件。

### 权限处理

- 启动时校验 `schematics/OpenST/` 目录是否可创建/可写，不可写则弹警告并禁用下载按钮。
- 每次下载前确保目标目录存在，失败弹窗提示手动创建。

---

## 三、GUI 设计（owo-lib）

### 主界面布局

```
┌──────────────┬──────────────────────────────┐
│  分类筛选栏   │                              │
│              │    机器列表                   │
│  ▸ 非编码存储  │  ┌────────────────────────┐  │
│    全物品单片  │  │ 【1.16+】0t 堆肥桶可访问打包 │  │
│    大宗仓库    │  │ ZeroTwo                │  │
│    ...       │  │ 标签: 1.16+, 潜影盒打包机  │  │
│              │  └────────────────────────┘  │
│  ▸ 潜影盒处理  │  ┌────────────────────────┐  │
│  ▸ 编码存储科技 │  │ 16gt 多物品分类 v2.0     │  │
│  ▸ 其他杂物    │  │ 77                     │  │
│              │  └────────────────────────┘  │
│  ▸ 生产/合成   │                              │
│              │                              │
├──────────────┼──────────────────────────────┤
│  [搜索框]                                       │
└──────────────────────────────────────────────┘
```

### 交互流程

1. 打开 GUI → 左侧显示分类树（来自 `tags.json`），右侧显示全部机器列表。
2. 点击左侧标签节点 → 右侧列表按标签过滤。
3. 搜索框输入关键词 → 实时匹配：**名称 + 作者 + 标签 + 简介内容**。
4. 搜索结果叠加标签筛选（AND 逻辑）。
5. 点击列表项 → 展开详情面板：
   - 预览图（异步加载）
   - Markdown 渲染的简介
   - 作者、版本标签
   - [下载] 按钮
   - [反馈] 按钮（占位，暂不绑定 URL）

### 预览图

- 来源：`preview` 字段为相对路径，拼接 CDN 基础 URL 获取。
- 格式：WebP → 客户端引入 `webp-imageio` 库运行时解码为 `NativeImage`/纹理（CDN 不提供 PNG 转换）。
- 加载策略：懒加载（滚到可视区域才请求），本地磁盘缓存避免重复下载。

### GUI 入口

- 快捷键：默认先按 `M` 再按 `A`（顺序检测，非同时组合键），可在原版按键设置中自定义。
- 通过 Fabric KeyBinding API 注册，使用 `MinecraftClient.setScreen()` 打开 GUI。

---

## 四、搜索与筛选

### 搜索维度

| 维度 | 匹配方式 | 备注 |
|---|---|---|
| 关键词 | 模糊匹配 | 同时搜索 name、author、description |
| 标签 | 精确匹配 | 选中左侧标签树节点即过滤 |
| 版本 | 标签内匹配 | `1.16+`、`1.19+` 等含在 tags 数组中 |

### 实现策略

- 客户端全量过滤（数据量约 70 条，不需要后端搜索）。
- 去抖动输入：搜索框输入后 300ms 无新输入才触发过滤。

---

## 五、数据文件说明

### database.json

```json
{
  "id": "机器唯一标识（中文）",
  "name": "显示名称",
  "author": "作者",
  "tags": ["标签", "用于筛选"],
  "description": "Markdown 格式详细说明",
  "preview": "预览图相对路径 /archive/archive/...",
  "filename": "下载文件名",
  "sub_id": "提交编号（唯一）"
}
```

> 当前共约 70 条记录。

### tags.json

多层级标签树，顶层分类包括：
- 非编码存储科技（全物品单片、大宗仓库、不可堆叠相关、多物品相关）
- 潜影盒处理（打包机、拆包机、展示、分类、分盒器、合并器等）
- 编码存储科技（编码单片、编码大宗、逻辑/传输、编码器、解码器）
- 其他杂物（仓库成品、进阶组件、整流器、分流器、地狱门加载器等）
- 生产/合成
- 版本（1.21.x、1.20.x、1.19+、1.17+、1.16+）

---

## 六、简介渲染

- `description` 字段为 Markdown 格式（标题 `###`、列表 `-`、粗体 `**text**`、链接等）。
- 自研简易 Markdown → `TextComponent` 转换器，保留基础格式（标题、无序列表、粗体、链接、段落）。

---

## 七、Alpha 开发计划

- [ ] 数据加载：本地缓存 + 在线 SHA-256 比对
- [ ] 主 GUI：左侧分类树 + 右侧机器列表
- [ ] 搜索：关键词模糊匹配 + 标签筛选
- [ ] 详情面板：预览图（WebP→纹理）+ Markdown 简介 + 下载按钮
- [ ] 快捷键：默认 `M` 后按 `A`（可自定义），弹窗警告网络错误
- [ ] 下载校验：`Content-Length` 比对 + `ZipInputStream` 格式校验 + 最多 3 次重试
- [ ] 并发下载：最多 10 个并行，原子写入（`.tmp` → `rename`）
- [ ] 权限检查：启动时校验 `schematics/OpenST/` 可写性
- [ ] 反馈按钮：详情面板占位，URL 留空待定

---

## 八、构建 & 运行

```powershell
.\gradlew build      # 构建
.\gradlew runClient  # 运行客户端
```
