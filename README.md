# OpenST-Downloader

## Setup

For setup instructions, please see the [Fabric Documentation page](https://docs.fabricmc.net/develop/getting-started/creating-a-project#setting-up) related to the IDE that you are using.

## 下载

- 文件直接来自 OpenST archive 或其 CDN，不依赖官网的浏览器下载接口。
- `OSTLTM01` 投影会在本机还原为原始 `.litematic`，并核对长度和 SHA-256；
  校验失败或取消时不会覆盖已有文件。
- 首次还原会从[官方发布页](https://github.com/schnaader/precomp-cpp/releases/tag/v0.4.7)
  下载并校验固定版本 Precomp 0.4.7，缓存在 `config/openst_downloader/tools/`，
  后续重复使用。无需安装 Go，也不会启动 HTTP 服务端。
- 原生还原支持 Windows/Linux x64。普通 gzip 投影、世界 ZIP 与 ZIP/RAR 文件不需要还原工具。
- 上游可执行文件仍标注 ALPHA，仅用于可信档案数据；本机还原后始终核对原始摘要。
- 自定义下载地址仅使用可信的 archive 镜像，并保留原始目录结构；不再需要配置官网下载 API。
- Precomp 及其许可由上游发布包提供；mod 不捆绑该可执行文件。

## 配置

- 无需 owo-lib 或其他配置界面库；在档案馆右上角点击齿轮即可设置。
- 继续读取 `config/openst-downloader.json5`，保留已有代理、下载路径等选项。
- 保存前可以取消、按 ESC 返回或恢复默认；网络与下载目录选项修改后应重启游戏。
- Mod Menu 为可选集成，不安装也不影响使用。

## License

This template is available under the CC0 license. Feel free to learn from it and incorporate it in your own projects.
