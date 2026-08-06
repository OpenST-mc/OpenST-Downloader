package org.openst.downloader.data;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

public class DataManager {
  private static final Gson GSON = new GsonBuilder().setLenient().create();

  private MachineEntry[] entries;
  private TagNode tagRoot;
  private String currentSha256;

  public void loadLocal(Path databasePath, Path tagsPath) {
    entries = loadEntries(databasePath);
    tagRoot = parseTagTree(tagsPath);
    currentSha256 = Sha256Util.computeFileHash(databasePath);
  }

  public void loadFromResources(Path databasePath, Path tagsPath) {
    String dbResource = "/assets/openst_downloader/data/database.json";
    String tagsResource = "/assets/openst_downloader/data/tags.json";

    try (InputStream dbStream = getClass().getResourceAsStream(dbResource);
         InputStream tagStream = getClass().getResourceAsStream(tagsResource)) {
      if (dbStream == null || tagStream == null) {
        throw new IllegalStateException("Seed data not found in jar");
      }
      entries = GSON.fromJson(new InputStreamReader(dbStream, StandardCharsets.UTF_8),
        new TypeToken<MachineEntry[]>() {}.getType());
      tagRoot = parseTagTreeFromStream(tagStream);
      currentSha256 = null;
    } catch (Exception e) {
      throw new RuntimeException("Failed to load seed data", e);
    }
  }

  public void loadFromString(String json) {
    entries = GSON.fromJson(json, new TypeToken<MachineEntry[]>() {}.getType());
    currentSha256 = Sha256Util.computeStringHash(json);
  }

  private MachineEntry[] loadEntries(Path path) {
    try (Reader reader = new InputStreamReader(
        java.nio.file.Files.newInputStream(path), StandardCharsets.UTF_8)) {
      return GSON.fromJson(reader, new TypeToken<MachineEntry[]>() {}.getType());
    } catch (Exception e) {
      throw new RuntimeException("Failed to load database: " + path, e);
    }
  }

  private TagNode parseTagTree(Path path) {
    try (InputStream stream = java.nio.file.Files.newInputStream(path)) {
      return parseTagTreeFromStream(stream);
    } catch (Exception e) {
      throw new RuntimeException("Failed to load tags: " + path, e);
    }
  }

  private TagNode parseTagTreeFromStream(InputStream stream) {
    return TagTreeParser.parse(stream);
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
