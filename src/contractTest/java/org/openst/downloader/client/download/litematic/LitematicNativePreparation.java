package org.openst.downloader.client.download.litematic;

import java.nio.file.Path;
import java.time.Duration;
import okhttp3.OkHttpClient;

// 仅由显式 Gradle 准备任务调用；合同测试本身不访问发布站点。
public final class LitematicNativePreparation {
  public static void main(String[] args) throws Exception {
    var client = new OkHttpClient.Builder().connectTimeout(Duration.ofSeconds(30))
      .followRedirects(false).followSslRedirects(false).build();
    try {
      var tool = new PrecompTool(client, Path.of(args[0]));
      tool.prepare(() -> false);
    } finally {
      client.dispatcher().executorService().shutdownNow();
      client.connectionPool().evictAll();
    }
  }
}
