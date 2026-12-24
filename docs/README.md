# OpenST Downloader — 设计文档

将 [OpenST 档案馆](https://github.com/OpenST-mc/archive) 集成进 Minecraft 的纯客户端 Fabric 模组，支持浏览、搜索与一键下载生电投影文件（`.litematic`）至 `schematics/OpenST/`。文件直接从 archive 或其 CDN 下载，不依赖官网的浏览器下载接口。

---

## 技术栈

| 项 | 说明 |
|---|---|
| Minecraft | 1.21 |
| 加载器 | Fabric Loader 0.15.11 |
| 映射 | Mojang Official (mojmap) |
| 运行时 | Java 21 |
| 前置依赖 | Fabric API |
| UI | Minecraft 原生 `Screen`、`EditBox`、`Button`、`CycleButton` |
| 网络请求 | Java 内置 `java.net.http.HttpClient`（Java 11+），全异步 |
| 线程模型 | 所有网络与文件 I/O 在独立线程池执行，UI 更新通过 `MinecraftClient.execute()` 回主线程 |
| 图片解码 | 官方 libwebp 1.3.2 `dwebp`，支持 Windows/Linux x64、macOS Intel/Apple Silicon |
| 配置 | Minecraft 自带 Gson，保留既有 `.json5` 配置文件 |
| i18n | 中文、英文语言文件 |
| ModMenu | 可选，通过原生设置界面工厂接入；不随 mod 捆绑或强制安装 |

---

## 项目结构

```
src/main/java/org/openst/downloader/
  archive/        元数据、稿件模型和标签树
  config/         配置持久化与网络选项
  util/           跨模块摘要工具
src/client/java/org/openst/downloader/client/
  archive/        浏览界面、筛选状态与元数据缓存
  config/         原生设置界面
  download/       下载任务与原子保存
    litematic/    存储协议还原与 Precomp 工具
  integration/    可选 Mod Menu 接入
  markdown/       Markdown 解析与排版
  network/        归档文件和媒体 URL
  preview/        图片下载、解码、纹理缓存与布局
src/contractTest/  按对应功能分包的契约测试与样例
```

---

## 架构概览

```
┌─────────────────────────────────────────────┐
│  Minecraft 客户端                            │
│  ┌──────────┐  ┌──────────┐  ┌────────────┐ │
│  │  GUI 层  │  │ 数据层   │  │  下载层     │ │
│  │ (Screen) │  │(database)│  │(HttpClient) │ │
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
| 种子数据 | jar 内 `resources/assets/openst_downloader/archive/` | 首次启动无缓存时使用，复制到 `config/openst_downloader/archive-v2/` |
| 本地缓存 | `config/openst_downloader/archive-v2/database.json`、`tags.json` | 离线使用，启动时加载；与旧版缓存隔离 |
| 在线数据库 | `https://raw.githubusercontent.com/OpenST-mc/archive/main/data/release.json` | 在线更新源 |
| 在线标签 | `https://raw.githubusercontent.com/OpenST-mc/archive/main/scripts/config.snapshot.json` | `TAG_CONFIG` 标签快照 |

> `database.json` 和 `tags.json` 均打包在 jar 内作为种子数据，确保离线首次启动也可正常浏览。两份种子固定取自 archive 同一提交 [`320382e08ee11fdee3d88142a30bd41a3674037d`](https://github.com/OpenST-mc/archive/commit/320382e08ee11fdee3d88142a30bd41a3674037d)，由 GitHub commit API 解析提交后获取：[数据库原文](https://raw.githubusercontent.com/OpenST-mc/archive/320382e08ee11fdee3d88142a30bd41a3674037d/data/release.json)、[标签原文](https://raw.githubusercontent.com/OpenST-mc/archive/320382e08ee11fdee3d88142a30bd41a3674037d/scripts/config.snapshot.json)。数据库仅调整 JSON 排版，不改动上游内容。

### 版本比对策略

- 启动时加载本地数据库，同时后台向在线源发起请求。
- 对在线源的 JSON 全文计算 **SHA-256** 哈希，与本地缓存哈希比对。
- 若哈希不一致 → 弹出通知"档案馆有更新，是否加载？"。
- 用户可在 GUI 中手动点击"刷新"按钮强制更新。

---

## 二、下载

### URL 构造

```
仓库根地址（媒体与所有归档文件）:
https://raw.githubusercontent.com/OpenST-mc/archive/main/

媒体路径:
{repository_root}/{preview 去除 /content/ 前缀后的路径}

归档文件路径（.litematic、ZIP、RAR）:
{repository_root}/{folderPath}/{filename}
```

GitHub Raw 中的 `.litematic` 可能是 `OSTLTM01` 存储格式，不能直接保存为可用投影。
客户端按官方[存储协议](https://github.com/OpenST-mc/archive/blob/main/docs/litematic-storage.md)
在本机还原，并核对原始长度与 SHA-256；原始 gzip 与世界 ZIP 保持逐字节不变。

首次遇到存储格式时，从[官方发布包](https://github.com/schnaader/precomp-cpp/releases/tag/v0.4.7)
安装固定版本 Precomp 0.4.7，校验发布包及平台可执行文件的 SHA-256，
缓存在 `config/openst_downloader/tools/`。支持 Windows/Linux x64，不需要 Go。
工具以独立进程还原，不启动 HTTP 服务端；原生还原受超时及取消控制。
普通原始文件不会触发工具安装。mod 不捆绑 Precomp 可执行文件。
上游可执行文件仍标注 ALPHA，只处理可信档案来源，不作为任意上传文件的解码服务。

### 配置文件

配置保存在 `config/openst-downloader.json5`，使用 Minecraft 自带 Gson 读写，
不再依赖 owo-lib 或其他必装配置库。已有文件及代理、路径等选项继续读取，无需手动迁移。

- 档案馆右上角齿轮打开 Minecraft 原生设置界面；安装 Mod Menu 时也可从其配置入口打开。
- 保存前修改仅保留在界面草稿中；取消或 ESC 不写入文件，恢复默认也需保存后才生效。
- 请求超时范围为 1–600 秒，代理端口为 1–65535，非法输入会提示对应字段。
- 配置保存成功后才替换当前值；读取损坏的已有文件时不会直接覆盖它。
- 网络客户端及下载目录在启动时创建，修改相关选项后应重启游戏。
- 默认可使用 CDN 代理，用户可在 GUI 内改为直连或自定义地址。
- `customDownloadBase` 是媒体和所有归档文件的仓库根目录镜像，不是数据库地址；镜像应保留仓库相对路径。
- 不再使用 `downloadApiUrl`；存储格式的投影在客户端还原。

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

- **传输校验**：比对 `Content-Length` 与实际字节数；传输错误及服务端暂时错误最多尝试 3 次，HTTP 429 等限流或拒绝响应不盲目重复请求。
- **还原与格式校验**：识别 `OSTLTM01`，核对存储头的原始长度与摘要后再运行还原工具；原始及存储投影上限 128 MiB。最终仅接受 gzip 投影、世界 ZIP 例外及匹配扩展名的 ZIP/RAR。
- **内容校验**：数据库提供的 `sha256` 对应原始下载字节，下载完成后应据此校验。
- **并发限制**：最多同时 10 个文件并行下载，原生还原限制并发以控制内存。
- **超时与取消**：每次传输的超时包括响应正文；正文停滞或持续慢速发送也会终止，
  释放并发槽位。取消会关闭当前网络调用，返回后不会继续写临时文件。
- **代理**：配置的 HTTP/SOCKS 代理实际用于下载、图片及在线更新，代理失败不会回退直连。
- **原子写入**：每个任务使用独立临时文件，还原与校验完成后才原子替换目标；取消或失败时清理临时文件并保留已有原件。

### 权限处理

- 启动时校验 `schematics/OpenST/` 目录是否可创建/可写，不可写则弹警告并禁用下载按钮。
- 每次下载前确保目标目录存在，失败弹窗提示手动创建。

---

## 三、GUI 设计（Minecraft 原生）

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

- 默认优先加载 `original` 原图，缺省时使用 `display` 或 `preview`，不默认选择缩略图。
- 支持 PNG/JPEG 及 WebP，保留原始比例和分辨率，不再强制压成 256×256。
- WebP 使用随 mod 打包的官方 `dwebp`，支持 Windows/Linux x64、
  macOS Intel 和 Apple Silicon，不需安装系统工具或 Rosetta。
  各平台使用同版本 libwebp 1.3.2，来自
  [Google 官方发行目录](https://storage.googleapis.com/downloads.webmproject.org/?prefix=releases/webp/libwebp-1.3.2)。
  macOS 图片解码与投影还原是独立功能：Precomp 0.4.7 本地还原仍限 Windows/Linux x64。
- 图片部分滚出详情区域时由裁剪显示剩余部分，不再整张隐藏；加载占位高度保持稳定。
- 相同地址的加载请求合并，纹理在渲染线程发布。切换设置或确认对话框时保留缓存，
  退出客户端时取消工作线程、终止解码进程并释放纹理。
- 仅加载视口内图片，缓存保护当前可见纹理。可见图片总量超出容量时显示可点击的
  “图片缓存已满”，而非不断下载、互相淘汰；点击可替换当前显示的其他图片。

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

- 客户端全量过滤（当前种子数据 94 条，不需要后端搜索）。
- 版本筛选从数据库 `tags` 中的实际版本值补充生成；上游 `TAG_CONFIG` 快照不包含独立的版本分类。
- 去抖动输入：搜索框输入后 300ms 无新输入才触发过滤。

---

## 五、数据文件说明

### database.json

文件根节点是数组，条目示例（省略其他上游字段）：

```json
[
  {
    "id": "sub-1782403150143",
    "name": "[1.19+]1wt自适应堆分整流",
    "author": "慕斯丶白",
    "tags": ["堆分整流器", "整流器", "1.19+"],
    "description": "Markdown 格式详细说明",
    "category": "其他杂物/整流器/堆分整流器",
    "preview": "/content/其他杂物/整流器/堆分整流器/[1.19+]1wt自适应堆分整流/preview.webp",
    "filename": "1wt自适应堆分整流V2.rar",
    "folderPath": "其他杂物/整流器/堆分整流器/[1.19+]1wt自适应堆分整流",
    "sha256": "adcf48cd65abc007d741060885b32682944d7950f08a313bfeb54264278873fe"
  }
]
```

> 当前种子共 94 条记录。`id` 是稳定的 `sub-*` 标识，不是显示名称或目录名；旧 `sub_id` 已废弃。`folderPath` 是显式的仓库相对目录，不能由 `id` 推导。`category` 表示分类层级；分类名称本身也可能包含 `/`（如 `逻辑/传输`），筛选应结合标签树和条目标签，而非盲目按 `/` 拆分。

### tags.json

保留上游快照包装结构：根对象包含 `_comment` 与 `TAG_CONFIG`，实际多层级标签树位于 `TAG_CONFIG`，不要把包装字段当作分类。顶层分类包括：
- 非编码存储科技（全物品单片、大宗仓库、不可堆叠相关、多物品相关）
- 潜影盒处理（打包机、拆包机、展示、分类、分盒器、合并器等）
- 编码存储科技（编码单片、编码大宗、逻辑/传输、编码器、解码器）
- 其他杂物（仓库成品、进阶组件、整流器、分流器、地狱门加载器等）
- 生产合成

版本不在快照树中，需从数据库条目的版本标签补充（如 `1.19+`、`1.16+`）；不得因标签配置缺少版本节点而丢失版本筛选。

---

## 六、简介渲染

- 使用 [CommonMark Java](https://github.com/commonmark/commonmark-java) 解析简介，
  支持标题、段落、引用、嵌套有序/无序列表、任务列表、粗体、斜体、删除线、行内及围栏代码。
- 支持图片、保留图片前后说明文字、链接及引用链接、分隔线和 GFM 表格；
  表格按详情宽度换行并保留列对齐，文字链接可通过原版确认界面打开。
- 图片相对路径基于稿件目录解析；空格和已有百分号编码均保留正确含义，
  查询参数和 `#` 片段按 URI 语法处理，文件名中的字面 `#` 需写成 `%23`。
- HTTP(S) 公网图片继续自动加载。加载前检查全部 DNS 地址，并固定实际连接地址；
  每次重定向重新校验，禁止简介请求本机、内网和元数据端点。
  HTTPS 保留原域名的 SNI、证书与主机名校验。该策略同样适用于 HTTP/SOCKS 代理。
- 用户明确配置的 `customDownloadBase` 可访问其同源、路径前缀内的私有镜像；
  默认 CDN 和简介自行提供的地址不享有这一例外。HTML 仍作为普通文本显示。
- 内容高度与实际绘制使用同一份排版结果，避免滚动范围和显示内容不一致。

---

## 七、Alpha 开发计划

- [ ] 数据加载：本地缓存 + 在线 SHA-256 比对
- [ ] 主 GUI：左侧分类树 + 右侧机器列表
- [ ] 搜索：关键词模糊匹配 + 标签筛选
- [ ] 详情面板：预览图（WebP→纹理）+ Markdown 简介 + 下载按钮
- [ ] 快捷键：默认 `M` 后按 `A`（可自定义），弹窗警告网络错误
- [ ] 下载校验：`Content-Length` 比对 + 原始文件 SHA-256 与 gzip/ZIP/RAR 格式校验 + 最多 3 次重试
- [ ] 并发下载：最多 10 个并行，原子写入（`.tmp` → `rename`）
- [ ] 权限检查：启动时校验 `schematics/OpenST/` 可写性
- [ ] 反馈按钮：详情面板占位，URL 留空待定

---

## 八、构建 & 运行

- `./gradlew codeCheck`：检查全部 Java 源集的导入、相等性和控制流错误，零容忍且无违规豁免。
- `./gradlew portableCheck remapJar`：运行数据、配置、图片、Markdown、渲染及网络回归并打包，
  可在 macOS 使用，不依赖 Precomp 本地还原工具。
- `./gradlew build`：在 Windows/Linux x64 上执行上述检查及完整下载、投影还原契约。
  Windows 终端使用对应的 `.\gradlew.bat` 命令。
- CI 使用 Windows/Linux x64、macOS Intel/Apple Silicon 真实机器执行对应检查；
  WebP 回归比较已接受的完整像素基准，并验证进入 Minecraft 原生纹理前后的像素一致性。
- 网络回归使用本地 HTTP/HTTPS 服务及真实 HTTP CONNECT/SOCKS5 隧道，
  覆盖正文截止时间、取消、禁止直连回退、图片重定向与 TLS 身份；
  图片生命周期回归验证超容量视口稳定、滚动中的请求合并和解码子进程清理。

Gradle 使用 Java 21 工具链编译及启动游戏，缺少本地 JDK 时会自动下载到 Gradle 缓存。
`sourceCompatibility` 只约束字节码，不能代替启动 JVM 的工具链配置。

```powershell
.\gradlew build      # 构建
.\gradlew runClient  # 运行客户端
```
