package org.openst.downloader.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.openst.downloader.config.DownloaderConfig.Values;

public final class ConfigContractTest {
  public static void main(String[] args) throws Exception {
    preservesStrictConfiguration();
    preservesJson5Configuration();
    createsMissingConfiguration();
    fillsMissingFieldsWithoutRewriting();
    isolatesInvalidFields();
    enforcesIntegralBounds();
    roundTripsUtf8AndPublishesAfterSave();
    rejectsInvalidDirectoryWithoutChangingSavedSettings();
    preservesMalformedFilesUntilExplicitSave();
    preservesOversizedAndUnreadableFiles();
    failedReplacementPreservesSnapshotAndCleansTemp();
    System.out.println("Configuration contracts verified");
  }

  private static void preservesStrictConfiguration() throws Exception {
    try (Fixture fixture = new Fixture()) {
      String text = """
        {
          "requestTimeout": 37,
          "useCdn": false,
          "customDownloadBase": "https://mirror.invalid/archive/",
          "downloadPath": "D:\\\\投影 空间\\\\OpenST",
          "proxyEnabled": true,
          "proxyType": "sOcKs",
          "proxyHost": "代理.example.invalid",
          "proxyPort": 12345,
          "obsolete": {"nested": [1, 2, 3]}
        }
        """;
      fixture.write(text);
      Values expected = new Values(37, false, "https://mirror.invalid/archive/",
        "D:\\投影 空间\\OpenST", true, "sOcKs", "代理.example.invalid", 12345);
      equal(expected, DownloaderConfig.load(fixture.file).values());
      fixture.unchanged(text);
    }
  }

  private static void preservesJson5Configuration() throws Exception {
    try (Fixture fixture = new Fixture()) {
      String text = """
        // Existing owo configuration
        {
          requestTimeout: 43, // seconds
          useCdn: false,
          customDownloadBase: 'https://mirror.invalid/a,}/b/*literal*/?q=//ok',
          downloadPath: 'C:\\\\用户\\\\it\\'s,}\\\\投影',
          proxyEnabled: true,
          proxyType: 'SOCKS',
          proxyHost: 'proxy.invalid',
          proxyPort: 3128,
          obsolete: {list: ['x,]', /* keep nested commas safe */],},
          /* final object comma */
        }
        """;
      fixture.write(text);
      Values expected = new Values(43, false,
        "https://mirror.invalid/a,}/b/*literal*/?q=//ok", "C:\\用户\\it's,}\\投影",
        true, "SOCKS", "proxy.invalid", 3128);
      equal(expected, DownloaderConfig.load(fixture.file).values());
      fixture.unchanged(text);
    }
  }

  private static void createsMissingConfiguration() throws Exception {
    try (Fixture fixture = new Fixture()) {
      Path nested = fixture.directory.resolve("config/openst-downloader.json5");
      DownloaderConfig config = DownloaderConfig.load(nested);
      equal(DownloaderConfig.defaults(), config.values());
      equal(config.values(), DownloaderConfig.load(nested).values());
      if (!Files.isRegularFile(nested)) {
        throw new AssertionError("Missing configuration was not persisted");
      }
    }
  }

  private static void fillsMissingFieldsWithoutRewriting() throws Exception {
    try (Fixture fixture = new Fixture()) {
      String text = "{useCdn: false, downloadPath: '', proxyType: 'legacy-http', oldKey: 19}";
      fixture.write(text);
      equal(new Values(60, false, "", "", false, "legacy-http", "127.0.0.1", 1080),
        DownloaderConfig.load(fixture.file).values());
      fixture.unchanged(text);
      fixture.write("{}");
      equal(DownloaderConfig.defaults(), DownloaderConfig.load(fixture.file).values());
      fixture.unchanged("{}");
    }
  }

  private static void isolatesInvalidFields() throws Exception {
    try (Fixture fixture = new Fixture()) {
      String text = """
        {requestTimeout: 601, proxyPort: 0, useCdn: false,
         downloadPath: '/absolute/投影', customDownloadBase: 'https://mirror.invalid/',
         proxyEnabled: true, proxyType: 'unknown-old-type', proxyHost: 'my-proxy'}
        """;
      fixture.write(text);
      equal(new Values(60, false, "https://mirror.invalid/", "/absolute/投影", true,
        "unknown-old-type", "my-proxy", 1080), DownloaderConfig.load(fixture.file).values());
      fixture.unchanged(text);
      fixture.write("""
        {requestTimeout: 17, proxyPort: 8080, useCdn: 'false', proxyEnabled: null,
         customDownloadBase: {}, downloadPath: null, proxyHost: 42, proxyType: false}
        """);
      equal(new Values(17, true, "", "schematics/OpenST", false, "HTTP", "127.0.0.1", 8080),
        DownloaderConfig.load(fixture.file).values());
    }
  }

  private static void enforcesIntegralBounds() throws Exception {
    try (Fixture fixture = new Fixture()) {
      for (int[] bounds : new int[][] {{1, 1}, {600, 65535}}) {
        Values values = new Values(bounds[0], false, "", "", false, "HTTP", "", bounds[1]);
        fixture.write("{requestTimeout: " + bounds[0] + ", proxyPort: " + bounds[1] + "}");
        DownloaderConfig config = DownloaderConfig.load(fixture.file);
        equal(bounds[0], config.values().requestTimeout());
        equal(bounds[1], config.values().proxyPort());
        config.save(values);
        equal(values, DownloaderConfig.load(fixture.file).values());
      }
      String[] badNumbers = {"0", "-1", "65536", "2147483648", "1.25", "1e1000",
        "null", "true", "'12'"};
      for (String number : badNumbers) {
        fixture.write("{requestTimeout: " + number + ", proxyPort: " + number
          + ", useCdn: false, downloadPath: 'kept'}");
        Values loaded = DownloaderConfig.load(fixture.file).values();
        equal(60, loaded.requestTimeout());
        equal(1080, loaded.proxyPort());
        equal(false, loaded.useCdn());
        equal("kept", loaded.downloadPath());
      }
      fixture.write("{requestTimeout: 6e2, proxyPort: 65535.0}");
      equal(600, DownloaderConfig.load(fixture.file).values().requestTimeout());
      equal(65535, DownloaderConfig.load(fixture.file).values().proxyPort());
      for (int timeout : new int[] {0, 601, Integer.MAX_VALUE}) {
        invalid("requestTimeout", () -> new Values(timeout, true, "", "", false,
          "HTTP", "", 1080));
      }
      for (int port : new int[] {0, 65536, Integer.MIN_VALUE}) {
        invalid("proxyPort", () -> new Values(60, true, "", "", false, "HTTP", "", port));
      }
      fixture.write("{requestTimeout: 601, proxyPort: 599, useCdn: false}");
      Values independent = DownloaderConfig.load(fixture.file).values();
      equal(60, independent.requestTimeout());
      equal(599, independent.proxyPort());
      equal(false, independent.useCdn());
    }
  }

  private static void roundTripsUtf8AndPublishesAfterSave() throws Exception {
    try (Fixture fixture = new Fixture()) {
      DownloaderConfig config = DownloaderConfig.load(fixture.file);
      Values previous = config.values();
      String directory = fixture.directory.resolve("用户 下载目录")
        .resolve("long directory name beyond the edit box default limit")
        .resolve("投影 'quoted'").toAbsolutePath().toString();
      Values next = new Values(22, false, "https://镜像.invalid/a,}/?q=/*literal*/",
        directory, true, "socks", "代理.invalid", 65535);
      config.save(next);
      equal(next, config.values());
      equal(DownloaderConfig.defaults(), previous);
      equal(next, DownloaderConfig.load(fixture.file).values());
      String saved = Files.readString(fixture.file, StandardCharsets.UTF_8);
      if (!saved.contains("投影") || !saved.contains("镜像")) {
        throw new AssertionError("Saved configuration lost UTF-8 text");
      }
      fixture.onlyFiles("openst-downloader.json5");
    }
  }

  private static void rejectsInvalidDirectoryWithoutChangingSavedSettings() throws Exception {
    try (Fixture fixture = new Fixture()) {
      DownloaderConfig config = DownloaderConfig.load(fixture.file);
      Values saved = new Values(29, false, "", "用户 下载/投影", false, "HTTP", "", 1080);
      config.save(saved);
      byte[] previous = Files.readAllBytes(fixture.file);
      try {
        config.save(new Values(41, true, "", "invalid\0directory", false, "HTTP", "", 1080));
        throw new AssertionError("Invalid directory was saved");
      } catch (java.nio.file.InvalidPathException expected) {
        equal(saved, config.values());
        equal(saved, DownloaderConfig.load(fixture.file).values());
        equalBytes(previous, Files.readAllBytes(fixture.file));
      }
      String invalid = "{requestTimeout: 47, useCdn: false, downloadPath: 'bad\\u0000path'}";
      fixture.write(invalid);
      Values loaded = DownloaderConfig.load(fixture.file).values();
      equal(47, loaded.requestTimeout());
      equal(false, loaded.useCdn());
      equal(DownloaderConfig.defaults().downloadPath(), loaded.downloadPath());
      fixture.unchanged(invalid);
    }
  }

  private static void preservesMalformedFilesUntilExplicitSave() throws Exception {
    try (Fixture fixture = new Fixture()) {
      for (String broken : List.of("{requestTimeout: 12, useCdn:", "",
          "[]", "{} {}", "{downloadPath: 'unterminated}", "{useCdn: false, proxyPort: [1,2}")) {
        fixture.write(broken);
        DownloaderConfig config = DownloaderConfig.load(fixture.file);
        equal(DownloaderConfig.defaults(), config.values());
        fixture.unchanged(broken);
        fixture.onlyFiles("openst-downloader.json5");
      }
      fixture.write("{broken");
      DownloaderConfig repair = DownloaderConfig.load(fixture.file);
      Values next = new Values(9, false, "", "repaired", false, "HTTP", "", 1080);
      repair.save(next);
      equal(next, DownloaderConfig.load(fixture.file).values());
    }
  }

  private static void preservesOversizedAndUnreadableFiles() throws Exception {
    try (Fixture fixture = new Fixture()) {
      String oversized = "{downloadPath: '" + "x".repeat(1_100_000) + "'}";
      fixture.write(oversized);
      equal(DownloaderConfig.defaults(), DownloaderConfig.load(fixture.file).values());
      fixture.unchanged(oversized);
      byte[] badUtf8 = {(byte) 0xc3, (byte) 0x28};
      Files.write(fixture.file, badUtf8);
      equal(DownloaderConfig.defaults(), DownloaderConfig.load(fixture.file).values());
      equalBytes(badUtf8, Files.readAllBytes(fixture.file));
      Files.delete(fixture.file);
      Files.createDirectory(fixture.file);
      Files.writeString(fixture.file.resolve("keep"), "not a configuration");
      equal(DownloaderConfig.defaults(), DownloaderConfig.load(fixture.file).values());
      equal("not a configuration", Files.readString(fixture.file.resolve("keep")));
    }
  }

  private static void failedReplacementPreservesSnapshotAndCleansTemp() throws Exception {
    try (Fixture fixture = new Fixture()) {
      fixture.write("{requestTimeout: 19, useCdn: false, downloadPath: 'original'}");
      DownloaderConfig config = DownloaderConfig.load(fixture.file);
      Values previous = config.values();
      Files.delete(fixture.file);
      Files.createDirectory(fixture.file);
      Files.writeString(fixture.file.resolve("keep"), "must survive failed replacement");
      Values next = new Values(80, true, "", "unsaved", true, "SOCKS", "localhost", 1234);
      try {
        config.save(next);
        throw new AssertionError("Replacing a nonempty directory must fail");
      } catch (IOException expected) {
        equal(previous, config.values());
        equal("must survive failed replacement", Files.readString(fixture.file.resolve("keep")));
        fixture.onlyFiles("openst-downloader.json5");
      }
    }
  }

  private static void invalid(String field, Runnable constructor) {
    try {
      constructor.run();
      throw new AssertionError("Expected invalid " + field);
    } catch (IllegalArgumentException expected) {
      equal(field, expected.getMessage());
    }
  }

  private static void equal(Object expected, Object actual) {
    if (!Objects.equals(expected, actual)) {
      throw new AssertionError("Expected " + expected + ", got " + actual);
    }
  }

  private static void equalBytes(byte[] expected, byte[] actual) {
    if (!Arrays.equals(expected, actual)) {
      throw new AssertionError("Existing configuration bytes changed");
    }
  }

  private static final class Fixture implements AutoCloseable {
    private final Path directory = Files.createTempDirectory("openst-config-contract-");
    private final Path file = directory.resolve("openst-downloader.json5");

    private Fixture() throws IOException {
    }

    private void write(String text) throws IOException {
      Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private void unchanged(String text) throws IOException {
      equalBytes(text.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));
    }

    private void onlyFiles(String... names) throws IOException {
      try (var files = Files.list(directory)) {
        equal(Arrays.stream(names).sorted().toList(),
          files.map(path -> path.getFileName().toString()).sorted().toList());
      }
    }

    @Override
    public void close() throws IOException {
      try (var files = Files.walk(directory)) {
        for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
          Files.delete(path);
        }
      }
    }
  }
}
