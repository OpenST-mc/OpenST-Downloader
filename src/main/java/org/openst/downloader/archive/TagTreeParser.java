package org.openst.downloader.archive;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public final class TagTreeParser {
  private TagTreeParser() {
  }

  public static TagNode parse(InputStream stream) {
    return parse(new InputStreamReader(stream, StandardCharsets.UTF_8));
  }

  public static TagNode parse(Reader reader) {
    try {
      JsonObject snapshot = JsonParser.parseReader(reader).getAsJsonObject();
      JsonElement config = snapshot.get("TAG_CONFIG");
      if (config == null || !config.isJsonObject() || config.getAsJsonObject().size() == 0) {
        throw new IllegalArgumentException("Missing TAG_CONFIG taxonomy");
      }
      TagNode root = new TagNode("root");
      addChildren(root, config.getAsJsonObject());
      return root;
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("Invalid archive taxonomy", e);
    }
  }

  private static void addChildren(TagNode parent, JsonObject children) {
    for (var entry : children.entrySet()) {
      TagNode node = new TagNode(entry.getKey());
      JsonElement value = entry.getValue();
      if (value.isJsonObject()) {
        addChildren(node, value.getAsJsonObject());
      } else if (value.isJsonArray()) {
        for (JsonElement tag : value.getAsJsonArray()) {
          if (!tag.isJsonPrimitive() || !tag.getAsJsonPrimitive().isString()
              || tag.getAsString().isBlank()) {
            throw new IllegalArgumentException("Invalid archive tag");
          }
          node.getTags().add(tag.getAsString());
        }
        // 空数组本身也是可筛选标签，而不是空目录。
        if (node.getTags().isEmpty()) node.getTags().add(node.getName());
      } else {
        throw new IllegalArgumentException("Invalid archive category");
      }
      parent.getChildren().add(node);
    }
  }
}
