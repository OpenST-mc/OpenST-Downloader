package org.openst.downloader.data;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

public final class TagTreeParser {
  private static final Gson GSON = new GsonBuilder().setLenient().create();

  private TagTreeParser() {
  }

  public static TagNode parse(InputStream stream) {
    var type = new TypeToken<Map<String, Object>>() {}.getType();
    Map<String, Object> raw = GSON.fromJson(
      new InputStreamReader(stream, StandardCharsets.UTF_8), type);
    return buildTree(raw);
  }

  @SuppressWarnings("unchecked")
  private static TagNode buildTree(Map<String, Object> raw) {
    TagNode root = new TagNode("root");
    for (var entry : raw.entrySet()) {
      String key = entry.getKey();
      Object value = entry.getValue();

      if (value instanceof Map) {
        TagNode category = new TagNode(key);
        Map<String, Object> subMap = (Map<String, Object>) value;
        for (var subEntry : subMap.entrySet()) {
          TagNode sub = new TagNode(subEntry.getKey());
          if (subEntry.getValue() instanceof Iterable) {
            for (Object tag : (Iterable<?>) subEntry.getValue()) {
              sub.getTags().add(tag.toString());
            }
          }
          category.getChildren().add(sub);
        }
        root.getChildren().add(category);
      } else if (value instanceof Iterable) {
        TagNode category = new TagNode(key);
        for (Object tag : (Iterable<?>) value) {
          category.getTags().add(tag.toString());
        }
        root.getChildren().add(category);
      }
    }
    return root;
  }
}
