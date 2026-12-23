package org.openst.downloader.archive;

import com.google.gson.annotations.SerializedName;
import java.util.List;

public class MachineEntry {
  @SerializedName("id")
  private String id;

  @SerializedName("name")
  private String name;

  @SerializedName("author")
  private String author;

  @SerializedName("tags")
  private List<String> tags;

  @SerializedName("description")
  private String description;

  @SerializedName("preview")
  private String preview;

  @SerializedName("original")
  private String original;

  @SerializedName("display")
  private String display;

  @SerializedName("filename")
  private String filename;

  @SerializedName("category")
  private String category;

  @SerializedName("folderPath")
  private String folderPath;

  @SerializedName("sha256")
  private String sha256;

  public String getId() {
    return id;
  }

  public String getName() {
    return name;
  }

  public String getAuthor() {
    return author;
  }

  public List<String> getTags() {
    return tags;
  }

  public String getDescription() {
    return description;
  }

  public String getPreview() {
    return preview;
  }

  public String getOriginal() {
    return original;
  }

  public String getDisplay() {
    return display;
  }

  public String getMainImage() {
    if (original != null && !original.isBlank()) return original;
    if (display != null && !display.isBlank()) return display;
    return preview;
  }

  public String getFilename() {
    return filename;
  }

  public String getCategory() {
    return category;
  }

  public String getFolderPath() {
    return folderPath;
  }

  public String getSha256() {
    return sha256;
  }

  void validate() {
    require(id != null && id.matches("sub-\\d+(-\\d+)?"), "Invalid stable archive id");
    require(name != null && author != null && description != null, "Missing archive text");
    require(tags != null && tags.stream().allMatch(tag -> tag != null), "Invalid tags");
    require(category != null, "Missing category");
    requireSafePath(folderPath);
    int separator = folderPath.lastIndexOf('/');
    String parent = separator < 0 ? "" : folderPath.substring(0, separator);
    require(parent.equals(category), "Folder does not match category");
    requireSafePath(filename);
    require(!filename.contains("/"), "Filename must be a single path segment");
    require(preview != null, "Missing preview");
    validateImagePath(preview);
    if (original != null) validateImagePath(original);
    if (display != null) validateImagePath(display);
    require(sha256 != null && sha256.matches("[a-f0-9]{64}"), "Invalid original digest");
  }

  private void validateImagePath(String image) {
    if (image.isEmpty()) return;
    require(image.startsWith("/content/"), "Image must be inside /content/");
    String path = image.substring("/content/".length());
    requireSafePath(path);
    require(path.startsWith(folderPath + "/"), "Image does not match folder");
  }

  private static void requireSafePath(String path) {
    require(path != null && !path.isBlank(), "Missing archive path");
    require(path.indexOf('\\') < 0 && path.indexOf(':') < 0, "Invalid archive path");
    require(path.chars().noneMatch(c -> c < 32 || c == 127), "Invalid path character");
    for (String segment : path.split("/", -1)) {
      require(!segment.isEmpty() && !segment.equals(".") && !segment.equals(".."),
        "Invalid archive path segment");
    }
  }

  private static void require(boolean valid, String message) {
    if (!valid) throw new IllegalArgumentException(message);
  }
}
