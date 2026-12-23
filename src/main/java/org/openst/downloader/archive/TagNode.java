package org.openst.downloader.archive;

import java.util.ArrayList;
import java.util.List;

public class TagNode {
  private final String name;
  private final List<TagNode> children;
  private final List<String> tags;
  private boolean expanded;

  public TagNode(String name) {
    this.name = name;
    this.children = new ArrayList<>();
    this.tags = new ArrayList<>();
    this.expanded = false;
  }

  public String getName() {
    return name;
  }

  public List<TagNode> getChildren() {
    return children;
  }

  public List<String> getTags() {
    return tags;
  }

  public boolean isLeaf() {
    return children.isEmpty() && !tags.isEmpty();
  }

  public boolean isExpanded() {
    return expanded;
  }

  public void setExpanded(boolean expanded) {
    this.expanded = expanded;
  }

  public void collectAllTags(List<String> out) {
    if (!name.equals("root")) out.add(name);
    out.addAll(tags);
    for (TagNode child : children) {
      child.collectAllTags(out);
    }
  }
}
