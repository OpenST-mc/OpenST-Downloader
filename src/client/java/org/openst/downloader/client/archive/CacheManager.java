package org.openst.downloader.client.archive;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import net.fabricmc.loader.api.FabricLoader;

import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.archive.DataManager;
import org.openst.downloader.util.Sha256Util;

public class CacheManager {
  private final Path cacheDir;
  private final Path schematicsDir;

  public CacheManager() {
    Path gameDir = FabricLoader.getInstance().getGameDir();
    cacheDir = gameDir.resolve("config").resolve("openst_downloader").resolve("archive-v2");
    schematicsDir = gameDir.resolve(DefaultConfig.downloadPath());
  }

  CacheManager(Path cacheDir, Path schematicsDir) {
    this.cacheDir = cacheDir;
    this.schematicsDir = schematicsDir;
  }

  public Path getDatabasePath() {
    return cacheDir.resolve("database.json");
  }

  public Path getTagsPath() {
    return cacheDir.resolve("tags.json");
  }

  public Path getSha256Path() {
    return cacheDir.resolve("database.json.sha256");
  }

  public Path getSchematicsDir() {
    return schematicsDir;
  }

  public void ensureCacheDir() throws IOException {
    Files.createDirectories(cacheDir);
  }

  public void ensureSchematicsDir() throws IOException {
    Files.createDirectories(schematicsDir);
  }

  public boolean schematicsDirIsWritable() {
    try {
      ensureSchematicsDir();
      Path testFile = schematicsDir.resolve(".write-test");
      Files.writeString(testFile, "test");
      Files.deleteIfExists(testFile);
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  public boolean hasLocalCache() {
    return Files.exists(getDatabasePath())
      && Files.exists(getTagsPath())
      && Files.exists(getSha256Path());
  }

  public String readStoredSha256() {
    try {
      return Files.readString(getSha256Path()).trim();
    } catch (IOException e) {
      return null;
    }
  }

  public boolean seedCacheIfNeeded() {
    Path dbPath = getDatabasePath();
    Path tagsPath = getTagsPath();
    if (Files.exists(dbPath) && Files.exists(tagsPath)) {
      return false;
    }
    try {
      ensureCacheDir();
      copyResource("/assets/openst_downloader/archive/database.json", dbPath);
      copyResource("/assets/openst_downloader/archive/tags.json", tagsPath);
      saveSha256(dbPath);
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  public void invalidateCache() {
    try {
      Files.deleteIfExists(getDatabasePath());
      Files.deleteIfExists(getTagsPath());
      Files.deleteIfExists(getSha256Path());
    } catch (IOException ignored) {
    }
  }

  public DataManager saveCacheAtomically(String databaseJson, String tagsJson) throws IOException {
    DataManager updated = new DataManager();
    updated.loadFromString(databaseJson, tagsJson);
    byte[] dbBytes = databaseJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    byte[] tagBytes = tagsJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    ensureCacheDir();
    Path dbTmp = getDatabasePath().resolveSibling("database.json.tmp");
    Path tagTmp = getTagsPath().resolveSibling("tags.json.tmp");
    Files.write(dbTmp, dbBytes);
    Files.write(tagTmp, tagBytes);
    Files.move(dbTmp, getDatabasePath(),
      StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    Files.move(tagTmp, getTagsPath(),
      StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    saveSha256(getDatabasePath());
    return updated;
  }

  private void saveSha256(Path dbPath) {
    String hash = Sha256Util.computeFileHash(dbPath);
    if (hash != null) {
      try {
        Files.writeString(getSha256Path(), hash);
      } catch (IOException ignored) {
      }
    }
  }

  private void copyResource(String resourcePath, Path target) throws IOException {
    try (InputStream in = getClass().getResourceAsStream(resourcePath)) {
      if (in == null) {
        throw new IOException("Resource not found: " + resourcePath);
      }
      Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }
}
