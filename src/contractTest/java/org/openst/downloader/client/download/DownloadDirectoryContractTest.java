package org.openst.downloader.client.download;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.openst.downloader.config.DownloaderConfig;

final class DownloadDirectoryContractTest {
  private static final byte[] ZIP = HexFormat.of()
    .parseHex("504b0506000000000000000000000000000000000000");

  static void verify() throws Exception {
    try (var fixture = new DownloadContractTest.Fixture(1, null, 3, "schematics/OpenST")) {
      Path originalDirectory = fixture.directory.resolve("schematics/OpenST");
      Files.writeString(fixture.directory.resolve("occupied"), "not a directory");
      saveDirectory(fixture.configuration, "occupied/child");
      equal(false, fixture.manager.isDirectoryWritable());
      saveDirectory(fixture.configuration, "schematics/OpenST");
      Files.createDirectories(originalDirectory);
      Path marker = originalDirectory.resolve(".write-test");
      Files.writeString(marker, "user-owned marker");
      equal(true, fixture.manager.isDirectoryWritable());
      equal("user-owned marker", Files.readString(marker));
      try (var files = Files.list(originalDirectory)) {
        equal(java.util.List.of(marker), files.toList());
      }
      Path chosenDirectory = fixture.directory.resolve("用户 下载目录")
        .resolve("a long custom directory beyond thirty two characters").toAbsolutePath();
      CountDownLatch started = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      fixture.server.createContext("/content/original.zip", exchange -> {
        try (exchange) {
          started.countDown();
          await(release);
          exchange.sendResponseHeaders(200, ZIP.length);
          exchange.getResponseBody().write(ZIP);
        } catch (InterruptedException error) {
          Thread.currentThread().interrupt();
        }
      });
      String hash = HexFormat.of().formatHex(
        java.security.MessageDigest.getInstance("SHA-256").digest(ZIP));
      DownloadTask original = fixture.task("original", "original.zip", "", hash);
      CompletableFuture<Boolean> complete = fixture.start(original);
      try {
        await(started);
        saveDirectory(fixture.configuration, chosenDirectory.toString());
        equal(chosenDirectory.toString(), DownloaderConfig.load(
          fixture.directory.resolve("settings.json5")).values().downloadPath());
      } finally {
        release.countDown();
      }
      equal(false, complete.get(5, TimeUnit.SECONDS));
      equal(DownloadTask.State.DONE, original.getState());
      equal(originalDirectory.resolve("original.zip"), original.getSavedPath());
      output(originalDirectory.resolve("original.zip"));
      equal(false, Files.exists(chosenDirectory.resolve("original.zip")));
      fixture.serve("/chosen.zip", ZIP);
      DownloadTask chosen = fixture.task("chosen", "chosen.zip", "", hash);
      fixture.download(chosen);
      equal(DownloadTask.State.DONE, chosen.getState());
      equal(chosenDirectory.resolve("chosen.zip"), chosen.getSavedPath());
      equal(originalDirectory.resolve("original.zip"), original.getSavedPath());
      output(chosenDirectory.resolve("chosen.zip"));
      equal(false, Files.exists(originalDirectory.resolve("chosen.zip")));

      saveDirectory(fixture.configuration, "relative 目录/投影");
      fixture.serve("/relative.zip", ZIP);
      DownloadTask relative = fixture.task("relative", "relative.zip", "", hash);
      fixture.download(relative);
      equal(DownloadTask.State.DONE, relative.getState());
      output(fixture.directory.resolve("relative 目录/投影/relative.zip"));
      equal(false, Files.exists(chosenDirectory.resolve("relative.zip")));

      saveDirectory(fixture.configuration, "");
      fixture.serve("/root.zip", ZIP);
      DownloadTask root = fixture.task("root", "root.zip", "", hash);
      fixture.download(root);
      equal(DownloadTask.State.DONE, root.getState());
      output(fixture.directory.resolve("root.zip"));
      equal(false, Files.exists(fixture.directory.resolve("relative 目录/投影/root.zip")));
    }
  }

  static void saveDirectory(DownloaderConfig configuration, String directory) throws IOException {
    var values = configuration.values();
    configuration.save(new DownloaderConfig.Values(values.requestTimeout(), values.useCdn(),
      values.customDownloadBase(), directory, values.proxyEnabled(), values.proxyType(),
      values.proxyHost(), values.proxyPort()));
    equal(directory, configuration.values().downloadPath());
  }

  private static void output(Path path) throws IOException {
    if (!Arrays.equals(ZIP, Files.readAllBytes(path))) {
      throw new AssertionError("Downloaded archive bytes changed at " + path);
    }
  }

  private static void await(CountDownLatch latch) throws InterruptedException {
    if (!latch.await(3, TimeUnit.SECONDS)) {
      throw new AssertionError("Timed out waiting for download coordination");
    }
  }

  private static void equal(Object expected, Object actual) {
    if (!Objects.equals(expected, actual)) {
      throw new AssertionError("Expected " + expected + ", got " + actual);
    }
  }
}
