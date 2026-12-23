package org.openst.downloader.client.download.litematic;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;

// 仅由显式 Gradle 准备任务调用；合同测试本身不访问发布站点。
public final class LitematicNativePreparation {
  public static void main(String[] args) throws Exception {
    try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30))
        .followRedirects(HttpClient.Redirect.NEVER).build()) {
      var tool = new PrecompTool(client, Path.of(args[0]));
      tool.prepare(() -> false);
    }
  }
}
