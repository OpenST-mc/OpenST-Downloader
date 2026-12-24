# OpenST-Downloader

## Setup

For setup instructions, please see the [Fabric Documentation page](https://docs.fabricmc.net/develop/getting-started/creating-a-project#setting-up) related to the IDE that you are using.

## 版本兼容

支持 Fabric 的 Minecraft **1.19 至 26.4.1**，包含全部 31 个正式版本及其补丁版本，
不包含快照。完整依赖清单见 [`gradle/minecraft-targets.json`](gradle/minecraft-targets.json)。

| Minecraft | 游戏 Java |
| --- | --- |
| 1.19–1.20.4 | 17 |
| 1.20.5–1.21.11 | 21 |
| 26.1–26.4.1 | 25 |

构建使用 JDK 25；Gradle toolchain 按目标版本选择编译和运行的 JDK。
每个 Minecraft 版本单独生成 jar，不应将其他游戏版本的 jar 混用。

## 构建与回归

默认目标为 1.21；指定 `mcVersion` 切换目标，参数加引号以兼容 PowerShell：

```shell
./gradlew "-PmcVersion=1.19.2" build
./gradlew "-PmcVersion=26.4.1" runClient
./gradlew "-PmcVersion=1.21" clientSmokeTest
```

- 正式产物位于 `build/versions/<Minecraft>/libs/`，文件名包含 `+mc<Minecraft>`。
- macOS 使用 `portableCheck remapJar`，不运行没有官方 macOS 工具的 Precomp 原生还原契约。
- `codeCheck` 检查全部 Java 源集；CI 对 31 个版本构建并启动真实客户端，
  同时在 Java 17/21/25 代表版本上运行 Windows、Linux、macOS Intel/ARM 共享回归。
- `clientSmokeTest` 使用隔离的游戏目录和非音频资源、本地 HTTP 数据 fixture，
  不修改正常游戏配置或存档；测试 mod 不进入正式发布目录。
- 烟测验证图片实际显示的像素、原生输入、设置保存/取消和纹理释放；
  结果在 `build/versions/<Minecraft>/client-smoke.properties`，
  截图在同版本的 `smoke-run/screenshots/`。

## 自动发布

先将 `gradle.properties` 中的 `mod_version` 更新为待发布版本并提交，
再推送对应的 `v<mod_version>` 标签，例如：

```shell
git tag -a v1.0.1 -m "Release v1.0.1"
git push origin v1.0.1
```

- 标签必须与 `mod_version` 一致；普通分支提交和 PR 不会创建 Release。
- 全部 Minecraft 版本构建、代码检查、客户端烟测及四平台共享回归成功后，
  自动将每个版本的正式 jar 发布到同一个 GitHub Release。
- 任一目标缺失或文件为空都会阻止发布；不附带 sources、dev 或测试 mod。
- 附件全部上传成功后才公开 Release，不覆盖已发布版本。
- `v1.0.1-beta.1` 这类标签自动标记为预发布，不设为 Latest。
- 使用 GitHub Actions 自带令牌，不需要额外配置发布密钥。

## 下载

- 文件直接来自 OpenST archive 或其 CDN，不依赖官网的浏览器下载接口。
- `OSTLTM01` 投影会在本机还原为原始 `.litematic`，并核对长度和 SHA-256；
  校验失败或取消时不会覆盖已有文件。
- 首次还原会从[官方发布页](https://github.com/schnaader/precomp-cpp/releases/tag/v0.4.7)
  下载并校验固定版本 Precomp 0.4.7，缓存在 `config/openst_downloader/tools/`，
  后续重复使用。正式 mod 无需安装 Go，也不会启动 HTTP 服务端。
- 原生还原支持 Windows/Linux x64。普通 gzip 投影、世界 ZIP 与 ZIP/RAR 文件不需要还原工具。
- 上游可执行文件仍标注 ALPHA，仅用于可信档案数据；本机还原后始终核对原始摘要。
- 自定义下载地址需指向可信的 archive 仓库根目录（不是 `content/`），并保留原始目录结构；不影响元数据地址。
- Precomp 及其许可由上游发布包提供；mod 不捆绑该可执行文件。

## 配置

- 无需 owo-lib 或其他配置界面库；在档案馆右上角点击齿轮即可设置。
- 继续读取 `config/openst-downloader.json5`，保留已有代理、下载路径等选项。
- 保存前可以取消、按 ESC 返回或恢复默认；网络选项修改后可能需要重启游戏。
- 下载路径保存后对新任务立即生效；进行中的下载仍写入开始时的目录。
- Mod Menu 为可选集成，不安装也不影响使用。

## License

This template is available under the CC0 license. Feel free to learn from it and incorporate it in your own projects.
