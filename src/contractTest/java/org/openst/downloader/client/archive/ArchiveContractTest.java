package org.openst.downloader.client.archive;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.openst.downloader.archive.DataManager;
import org.openst.downloader.util.Sha256Util;
import org.openst.downloader.archive.TagNode;
import org.openst.downloader.archive.TagTreeParser;

public final class ArchiveContractTest {
  private static final String DATABASE = """
    [{"id":"sub-123-456","name":"分类器","author":"作者","tags":["潜影盒打包机","1.19+"],
      "description":"说明","category":"潜影盒处理/潜影盒打包机",
      "folderPath":"潜影盒处理/潜影盒打包机/机器 A+",
      "preview":"/content/潜影盒处理/潜影盒打包机/机器 A+/preview.webp",
      "filename":"机器.litematic",
      "sha256":"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"}]
    """;
  private static final String TAGS = """
    {"_comment":"snapshot","TAG_CONFIG":{
      "潜影盒处理":{"潜影盒打包机":["分类打包"],"空盒仓库":[]}}}
    """;

  public static void main(String[] args) throws Exception {
    stableIdsAreSearchable();
    snapshotPreservesCategoryFilteringAndVersions();
    invalidUpdatesLeaveLoadedDataUnchanged();
    cacheRejectsInvalidUpdateBeforeReplacingFiles();
    binaryHashesUseOriginalBytes();
    seedIsUsableWithoutNetwork();
    System.out.println("Archive contracts verified");
  }

  private static void stableIdsAreSearchable() {
    DataManager manager = load(DATABASE, TAGS);
    ScreenState state = new ScreenState(Arrays.asList(manager.getEntries()), manager.getTagRoot());
    state.filter("sub-123-456");
    equal(List.of("sub-123-456"), state.getPageEntries().stream()
      .map(entry -> entry.getId()).toList(), "stable id search");
    state.filter("#1.19+");
    equal(1, state.getTotalFiltered(), "version search");
  }

  private static void snapshotPreservesCategoryFilteringAndVersions() {
    DataManager manager = load(DATABASE, TAGS);
    TagNode category = manager.getTagRoot().getChildren().getFirst();
    equal("潜影盒处理", category.getName(), "snapshot wrapper must not become a category");
    TagNode empty = category.getChildren().get(1);
    equal(List.of("空盒仓库"), empty.getTags(), "empty-array categories remain selectable");
    ScreenState state = new ScreenState(Arrays.asList(manager.getEntries()), manager.getTagRoot());
    state.toggleTagNode(category);
    equal(1, state.getTotalFiltered(), "parent-only tagged entry belongs to subtree");
    TagNode versions = manager.getTagRoot().getChildren().stream()
      .filter(node -> node.getName().equals("版本")).findFirst().orElseThrow();
    equal(List.of("1.19+"), versions.getTags(), "versions come from catalog tags");
  }

  private static void invalidUpdatesLeaveLoadedDataUnchanged() {
    DataManager manager = load(DATABASE, TAGS);
    String hash = manager.getCurrentSha256();
    for (String invalid : List.of("null", "{}", "[null]",
        DATABASE.replace("sub-123-456", "old-folder-id"),
        DATABASE.replace("机器.litematic", "../escape.litematic"),
        DATABASE.replace("潜影盒处理/潜影盒打包机/机器 A+", "../outside"),
        DATABASE.replace("\"tags\":[\"潜影盒打包机\",\"1.19+\"]", "\"tags\":null"))) {
      rejects(() -> manager.loadFromString(invalid, TAGS), "invalid archive rejected");
      equal("sub-123-456", manager.getEntries()[0].getId(), "loaded archive preserved");
      equal(hash, manager.getCurrentSha256(), "loaded digest preserved");
    }
    rejects(() -> manager.loadFromString(DATABASE, "{}"), "missing taxonomy rejected");
    rejects(() -> parseTags("{\"TAG_CONFIG\":{\"分类\":42}}"), "invalid tag node rejected");
  }

  private static void cacheRejectsInvalidUpdateBeforeReplacingFiles() throws Exception {
    Path directory = Files.createTempDirectory("openst-cache-contract");
    try {
      CacheManager cache = new CacheManager(directory, directory.resolve("schematics"));
      cache.saveCacheAtomically(DATABASE, TAGS);
      String hash = cache.readStoredSha256();
      rejects(() -> cache.saveCacheAtomically("{}", TAGS), "invalid catalog not cached");
      rejects(() -> cache.saveCacheAtomically(DATABASE, "{}"), "invalid taxonomy not cached");
      equal(DATABASE, Files.readString(cache.getDatabasePath()), "catalog cache preserved");
      equal(TAGS, Files.readString(cache.getTagsPath()), "tag cache preserved");
      equal(hash, cache.readStoredSha256(), "cached digest preserved");
      DataManager reloaded = new DataManager();
      reloaded.loadLocal(cache.getDatabasePath(), cache.getTagsPath());
      equal("sub-123-456", reloaded.getEntries()[0].getId(), "offline reload");
    } finally {
      deleteTree(directory);
    }
  }

  private static void binaryHashesUseOriginalBytes() throws Exception {
    Path file = Files.createTempFile("openst-hash-contract", ".bin");
    try {
      Files.write(file, new byte[] {(byte) 0x80});
      equal("76be8b528d0075f7aae98d6fa57a6d3c83ae480a8469e668d7b0af968995ac71",
        Sha256Util.computeFileHash(file), "binary digest must not decode UTF-8");
      Files.writeString(file, "中文\n", StandardCharsets.UTF_8);
      equal(Sha256Util.computeStringHash("中文\n"), Sha256Util.computeFileHash(file),
        "database hash remains compatible");
    } finally {
      Files.delete(file);
    }
  }

  private static void seedIsUsableWithoutNetwork() {
    DataManager manager = new DataManager();
    manager.loadFromResources();
    var entry = Arrays.stream(manager.getEntries())
      .filter(item -> item.getId().equals("sub-1772764832049")).findFirst().orElseThrow();
    equal("0t堆肥桶可访问打包机.litematic", entry.getFilename(), "offline seed filename");
    equal("潜影盒处理/潜影盒打包机/可访问打包/0t堆肥桶可访问打包", entry.getFolderPath(),
      "offline seed nested directory");
  }

  private static DataManager load(String database, String tags) {
    DataManager manager = new DataManager();
    manager.loadFromString(database, tags);
    return manager;
  }

  private static void parseTags(String json) {
    TagTreeParser.parse(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
  }

  private static void rejects(CheckedRunnable action, String label) {
    try {
      action.run();
    } catch (IllegalArgumentException expected) {
      return;
    } catch (Exception unexpected) {
      throw new AssertionError(label, unexpected);
    }
    throw new AssertionError(label);
  }

  private static void equal(Object expected, Object actual, String label) {
    if (!expected.equals(actual)) {
      throw new AssertionError(label + ": expected " + expected + ", got " + actual);
    }
  }

  private static void deleteTree(Path directory) throws Exception {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }

  private interface CheckedRunnable {
    void run() throws Exception;
  }
}
