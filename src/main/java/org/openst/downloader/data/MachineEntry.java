package org.openst.downloader.data;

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

  @SerializedName("filename")
  private String filename;

  @SerializedName("sub_id")
  private String subId;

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

  public String getFilename() {
    return filename;
  }

  public String getSubId() {
    return subId;
  }
}
