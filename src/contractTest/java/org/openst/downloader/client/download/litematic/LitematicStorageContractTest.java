package org.openst.downloader.client.download.litematic;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;

public final class LitematicStorageContractTest {
  public static void main(String[] args) throws Exception {
    var resource = LitematicStorageContractTest.class.getResourceAsStream(
      "/download/litematic/litematic-golden.json");
    if (resource == null) throw new AssertionError("Missing official fixture");
    byte[] original;
    byte[] stored;
    try (resource) {
      var json = JsonParser.parseString(new String(resource.readAllBytes(),
        java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
      original = Base64.getDecoder().decode(json.get("original").getAsString());
      stored = Base64.getDecoder().decode(json.get("stored").getAsString());
      equal(json.get("storedSha256").getAsString(), hash(stored));
    }
    Path root = Files.createTempDirectory("openst-storage-contract-");
    try (var client = HttpClient.newBuilder().proxy(new java.net.ProxySelector() {
      @Override public java.util.List<java.net.Proxy> select(java.net.URI uri) {
        throw new AssertionError("Contract tests must not access the network: " + uri);
      }
      @Override public void connectFailed(java.net.URI uri, java.net.SocketAddress address,
          IOException error) {
        throw new AssertionError("Contract tests must not access the network", error);
      }
    }).build()) {
      Path cache = Path.of(System.getProperty("openst.test.nativeCache"));
      var platform = PrecompTool.platform(System.getProperty("os.name"),
        System.getProperty("os.arch"));
      Path executable = cache.resolve("precomp-0.4.7").resolve(platform.name());
      check(Files.isRegularFile(executable), "Run prepareLitematicNative before this test");
      equal(platform.hash(), HexFormat.of().formatHex(
        LitematicStorage.digest(executable, () -> false)));
      var codec = new LitematicStorage(client, cache);
      Path source = root.resolve("source");
      Path output = root.resolve("output");
      Files.write(source, stored);
      check(codec.restoreIfStored(source, output, hash(original), () -> false),
        "Stored fixture was not recognized");
      check(Arrays.equals(original, Files.readAllBytes(output)), "Original bytes changed");
      check(Arrays.equals(stored, Files.readAllBytes(source)), "Stored source was changed");
      Files.delete(output);

      Files.writeString(output, "existing user file");
      try {
        codec.restoreIfStored(source, output, hash(original), () -> false);
        throw new AssertionError("Existing destination was overwritten");
      } catch (IOException expected) {
        equal("existing user file", Files.readString(output));
      }
      Files.delete(output);

      // 损坏的缓存程序只能从已校验的固定 ZIP 离线重装。
      Path repairCache = root.resolve("repair-cache");
      Path repairVersion = repairCache.resolve("precomp-0.4.7");
      Files.createDirectories(repairVersion);
      Files.copy(cache.resolve("precomp-0.4.7/precomp.zip"), repairVersion.resolve("precomp.zip"));
      Files.writeString(repairVersion.resolve(platform.name()), "not a trusted executable");
      var repairCodec = new LitematicStorage(client, repairCache);
      check(repairCodec.restoreIfStored(source, output, hash(original), () -> false),
        "Verified ZIP did not repair corrupted executable offline");
      check(Arrays.equals(original, Files.readAllBytes(output)), "Offline repair changed original");
      Files.delete(output);

      // 原始 gzip 和世界 ZIP 不能触发安装，也不能生成目标文件。
      var offline = new LitematicStorage(client, root.resolve("unused-cache"));
      for (byte[] raw : new byte[][] {original, {0x50, 0x4b, 3, 4}}) {
        Files.write(source, raw);
        check(!offline.restoreIfStored(source, output, "", () -> false),
          "Original input was treated as storage");
        check(Arrays.equals(raw, Files.readAllBytes(source)), "Passthrough changed source");
        check(!Files.exists(output), "Passthrough published output");
      }
      check(!Files.exists(root.resolve("unused-cache")), "Passthrough installed native tool");

      byte[] bad = stored.clone();
      bad[16] ^= 1;
      rejected(offline, source, output, bad, hash(original));
      check(!Files.exists(root.resolve("unused-cache")), "Bad metadata ran installer");
      rejected(offline, source, output, Arrays.copyOf(stored, 20), hash(original));
      bad = stored.clone();
      ByteBuffer.wrap(bad, 8, 8).putLong(LitematicStorage.MAX_FILE_BYTES + 1);
      rejected(offline, source, output, bad, hash(original));
      bad = stored.clone();
      Arrays.fill(bad, 51, bad.length, (byte) 0);
      rejected(codec, source, output, bad, hash(original));
      bad = stored.clone();
      ByteBuffer.wrap(bad, 8, 8).putLong(original.length + 1);
      rejected(codec, source, output, bad, hash(original));
      bad = stored.clone();
      bad[16] ^= 1;
      rejected(codec, source, output, bad,
        HexFormat.of().formatHex(Arrays.copyOfRange(bad, 16, 48)));

      Files.write(source, stored);
      try {
        codec.restoreIfStored(source, output, hash(original), () -> true);
        throw new AssertionError("Cancellation was ignored");
      } catch (InterruptedException expected) {
        check(!Files.exists(output), "Cancellation published output");
      }
      Thread.currentThread().interrupt();
      try {
        codec.restoreIfStored(source, output, hash(original), () -> false);
        throw new AssertionError("Thread interruption was ignored");
      } catch (InterruptedException expected) {
        check(!Files.exists(output), "Thread interruption published output");
      } finally {
        Thread.interrupted();
      }
      // 取消先通过启动前检查，再在运行中的原生调用检查点生效，不依赖 sleep。
      Path nativeWorkspace = Files.createDirectory(root.resolve("native-cancel"));
      Files.write(nativeWorkspace.resolve("input.pcf"),
        Arrays.copyOfRange(stored, 48, stored.length));
      var cancellationChecks = new java.util.concurrent.atomic.AtomicInteger();
      try {
        new PrecompTool(client, cache).restore(executable, nativeWorkspace,
          nativeWorkspace.resolve("restored.litematic"), original.length,
          () -> cancellationChecks.incrementAndGet() > 1);
        throw new AssertionError("Native invocation ignored cancellation");
      } catch (InterruptedException expected) {
        // Windows 的控制台宿主可能归属于 JVM；这里只检查固定解码器是否残留。
        var runningChildren = ProcessHandle.current().children()
          .filter(ProcessHandle::isAlive)
          .filter(child -> child.info().command()
            .map(command -> Path.of(command).getFileName().toString()
              .equalsIgnoreCase(platform.name())).orElse(false))
          .map(child -> child.pid() + ":" + child.info().command().orElse("unknown"))
          .toList();
        check(runningChildren.isEmpty(),
          "Cancellation left native decoder running: " + runningChildren);
      }

      equal("windows/precomp.exe", PrecompTool.platform("Windows 11", "amd64").member());
      equal("linux/precomp", PrecompTool.platform("Linux", "x86_64").member());
      try {
        PrecompTool.platform("Darwin", "aarch64");
        throw new AssertionError("Unsupported platform accepted");
      } catch (IOException expected) {
        check(expected.getMessage().contains("x64"), "Unclear unsupported platform error");
      }
    } finally {
      try (var files = Files.walk(root)) {
        for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
      }
    }
  }

  private static void rejected(LitematicStorage codec, Path source, Path output,
      byte[] bytes, String hash) throws Exception {
    Files.write(source, bytes);
    try {
      codec.restoreIfStored(source, output, hash, () -> false);
      throw new AssertionError("Corrupt storage accepted");
    } catch (IOException expected) {
      check(!Files.exists(output), "Failed restoration published output");
      check(Arrays.equals(bytes, Files.readAllBytes(source)), "Failure changed source");
    }
  }

  private static String hash(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  private static void equal(Object expected, Object actual) {
    if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
  }
}
