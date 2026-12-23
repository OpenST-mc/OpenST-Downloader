package org.openst.downloader.archive;

import org.openst.downloader.util.Sha256Util;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashSet;

import com.google.gson.Gson;

public class DataManager {
  private static final Gson GSON = new Gson();

  private MachineEntry[] entries;
  private TagNode tagRoot;
  private String currentSha256;

  public void loadLocal(Path databasePath, Path tagsPath) {
    try (Reader database = Files.newBufferedReader(databasePath, StandardCharsets.UTF_8);
         InputStream tags = Files.newInputStream(tagsPath)) {
      MachineEntry[] loaded = parseEntries(database);
      TagNode root = TagTreeParser.parse(tags);
      setData(loaded, root, Sha256Util.computeFileHash(databasePath));
    } catch (Exception e) {
      throw new IllegalArgumentException("Failed to load local archive", e);
    }
  }

  public void loadFromResources() {
    String databaseResource = "/assets/openst_downloader/archive/database.json";
    String tagsResource = "/assets/openst_downloader/archive/tags.json";
    try (InputStream database = getClass().getResourceAsStream(databaseResource);
         InputStream tags = getClass().getResourceAsStream(tagsResource)) {
      if (database == null || tags == null) {
        throw new IllegalStateException("Seed data not found in jar");
      }
      MachineEntry[] loaded = parseEntries(new InputStreamReader(database, StandardCharsets.UTF_8));
      setData(loaded, TagTreeParser.parse(tags), null);
    } catch (Exception e) {
      throw new IllegalArgumentException("Failed to load seed archive", e);
    }
  }

  public void loadFromString(String databaseJson, String tagsJson) {
    MachineEntry[] loaded = parseEntries(new StringReader(databaseJson));
    TagNode root = TagTreeParser.parse(new StringReader(tagsJson));
    setData(loaded, root, Sha256Util.computeStringHash(databaseJson));
  }

  private MachineEntry[] parseEntries(Reader reader) {
    MachineEntry[] loaded;
    try {
      loaded = GSON.fromJson(reader, MachineEntry[].class);
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("Invalid archive database", e);
    }
    if (loaded == null) throw new IllegalArgumentException("Missing archive database");
    var ids = new HashSet<String>();
    for (MachineEntry entry : loaded) {
      if (entry == null) throw new IllegalArgumentException("Null archive entry");
      entry.validate();
      if (!ids.add(entry.getId())) throw new IllegalArgumentException("Duplicate archive id");
    }
    return loaded;
  }

  private void setData(MachineEntry[] loaded, TagNode root, String hash) {
    // 分类快照不含版本，版本筛选必须从稿件的原始标签补齐。
    var versions = new LinkedHashSet<String>();
    for (MachineEntry entry : loaded) {
      for (String tag : entry.getTags()) {
        if (tag.matches("\\d+\\.\\d+.*")) versions.add(tag);
      }
    }
    if (!versions.isEmpty()) {
      TagNode versionNode = new TagNode("版本");
      versionNode.getTags().addAll(versions);
      root.getChildren().add(versionNode);
    }
    entries = loaded;
    tagRoot = root;
    currentSha256 = hash;
  }

  public MachineEntry[] getEntries() {
    return entries;
  }

  public int getTotalCount() {
    return entries != null ? entries.length : 0;
  }

  public TagNode getTagRoot() {
    return tagRoot;
  }

  public String getCurrentSha256() {
    return currentSha256;
  }
}
