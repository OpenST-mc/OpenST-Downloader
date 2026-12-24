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

用户只需安装一个 `openst_downloader-<版本>.jar`。包内的适配模块由 Fabric 根据
Minecraft 和 Java 版本选择，不会在 Java 17 上加载 Java 25 的模块；不捆绑游戏、
Fabric Loader 或 Fabric API。升级时移除旧版 OpenST jar，不能与旧版单目标包同时安装。

Loader/API 的构建版本和最低运行版本分开记录。最低版本来自官方分发包的依赖、
实际使用的 API 及 Mixin/ASM 的 Java 支持；不再要求所有游戏都使用 Loader 0.20.1。
不支持的 Minecraft 版本仍明确拒绝加载，不使用任意版本通配符。

## 构建与回归

构建需要 JDK 25 和 Python 3.11+；游戏与编译 JVM 由 Gradle toolchain 选择。
以下命令逐目标以最低依赖构建，再原子组装通用包，无需手工运行 31 次：

```shell
python .github/scripts/universal-jar.py build
```

正式产物位于 `build/libs/openst_downloader-<版本>.jar`。已有全部内部适配包时，
可运行 `./gradlew assembleUniversal` 仅重新组装。

单目标开发默认使用较新依赖；`minimum` 与 `current` 选择依赖边界，参数加引号以兼容
PowerShell：

```shell
./gradlew "-PmcVersion=1.19.2" build
./gradlew "-PmcVersion=26.4.1" runClient
./gradlew "-PmcVersion=1.21" "-PdependencyProfile=minimum" dependencyProfileContractTest
./gradlew "-PmcVersion=1.21" "-PdependencyProfile=minimum" universalClientSmokeTest
./gradlew "-PmcVersion=1.21" "-PdependencyProfile=current" universalClientSmokeTest
```

- `build/versions/<Minecraft>/libs/` 下的 `+mc` jar 是内部组装输入，不作为正式下载分发。
- macOS 使用 `portableCheck remapJar`，不运行没有官方 macOS 工具的 Precomp 原生还原契约。
- `codeCheck` 检查全部 Java 源集；CI 先以最低依赖构建全部目标，再使用同一个通用 jar，
  对每个 Minecraft 的最低与较新 Loader/API 组合执行正式环境客户端烟测。
- Windows、Linux、macOS Intel/ARM 仍在 Java 17/21/25 代表版本上执行共享回归。
- `universalClientSmokeTest` 不把开发目录加入游戏 classpath，验证真实嵌套模块选择、
  通用包摘要、实际 Loader/API、图片像素、原生输入、保存/取消与纹理释放。
- 烟测仅使用隔离目录、非音频资源和本地 HTTP fixture，不修改用户配置或存档；
  证明与截图在 `build/versions/<Minecraft>/universal-smoke/<依赖边界>/`。
- `clientSmokeTest` 仍用于单目标开发验证，不能代替最终通用包的正式加载门禁。

## 自动发布

先将 `gradle.properties` 中的 `mod_version` 更新为待发布版本并提交，
再推送对应的 `v<mod_version>` 标签，例如：

```shell
git tag -a v1.1.0 -m "Release v1.1.0"
git push origin v1.1.0
```

- 标签必须与 `mod_version` 一致；普通分支提交和 PR 不会创建 Release。
- 全部 Minecraft 构建、代码检查、通用包的双依赖边界正式烟测及四平台共享回归成功后，
  GitHub Release 只发布经过验证的同一个通用 jar。
- 任一目标缺失或文件为空都会阻止发布；不附带 sources、dev 或测试 mod。
- 附件全部上传成功后才公开 Release，不覆盖已发布版本。
- `v1.1.0-beta.1` 这类标签自动标记为预发布，不设为 Latest。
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
