package org.openst.downloader.client.archive;

import org.openst.downloader.client.download.DownloadTask;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.openst.downloader.archive.MachineEntry;
import org.openst.downloader.archive.TagNode;

public class ScreenState {
  private final List<MachineEntry> allEntries;
  private final TagNode tagRoot;

  private List<MachineEntry> filteredEntries;
  private String searchQuery = "";
  private final Set<String> selectedTags = new HashSet<>();
  private int currentPage = 0;
  private int pageSize = 20;
  private MachineEntry selectedEntry;
  private Consumer<Runnable> uiUpdateCallback;
  private final List<DownloadTask> activeDownloads = new ArrayList<>();

  private boolean downloadsAllowed = true;

  public ScreenState(List<MachineEntry> allEntries, TagNode tagRoot) {
    this.allEntries = allEntries;
    this.tagRoot = tagRoot;
    this.filteredEntries = new ArrayList<>(allEntries);
  }

  public void setUiUpdateCallback(Consumer<Runnable> cb) { uiUpdateCallback = cb; }
  public void requestUiUpdate(Runnable a) { if (uiUpdateCallback != null) uiUpdateCallback.accept(a); }

  public void filter(String q) { searchQuery = q.toLowerCase().trim(); applyFilters(); }

  // 切换单个标签
  public void toggleTag(String tag) {
    if (selectedTags.contains(tag)) selectedTags.remove(tag); else selectedTags.add(tag);
    applyFilters();
  }

  // 切换节点（展开为叶子标签后批量切换）
  public void toggleTagNode(TagNode node) {
    List<String> leaves = new ArrayList<>();
    node.collectAllTags(leaves);
    if (leaves.isEmpty()) return;
    boolean all = leaves.stream().allMatch(selectedTags::contains);
    if (all) leaves.forEach(selectedTags::remove); else selectedTags.addAll(leaves);
    applyFilters();
  }

  public void clearTags() { selectedTags.clear(); applyFilters(); }
  public boolean hasSelectedTags() { return !selectedTags.isEmpty(); }
  public boolean isTagSelected(String tag) { return selectedTags.contains(tag); }

  public boolean isNodeFullySelected(TagNode node) {
    List<String> leaves = new ArrayList<>();
    node.collectAllTags(leaves);
    return !leaves.isEmpty() && leaves.stream().allMatch(selectedTags::contains);
  }

  public String getTagsSummary() {
    if (selectedTags.isEmpty()) return null;
    if (selectedTags.size() <= 3) return "Tags: " + String.join(", ", selectedTags);
    return selectedTags.size() + " tags selected";
  }

  private void applyFilters() {
    filteredEntries.clear();
    for (MachineEntry e : allEntries) {
      if (!selectedTags.isEmpty() && !matchesAnyTag(e)) continue;
      if (!searchQuery.isEmpty() && !matchesSearch(e, searchQuery)) continue;
      filteredEntries.add(e);
    }
    currentPage = 0;
  }

  private boolean matchesAnyTag(MachineEntry e) {
    for (String t : e.getTags()) if (selectedTags.contains(t)) return true;
    return false;
  }

  private boolean matchesSearch(MachineEntry e, String q) {
    if (q.startsWith("#")) { String tq = q.substring(1); return tq.isEmpty() || e.getTags().stream().anyMatch(t -> t.toLowerCase().contains(tq)); }
    if (q.contains("sub-") && e.getId().toLowerCase().contains(q)) return true;
    if (e.getName().toLowerCase().contains(q)) return true;
    if (e.getAuthor().toLowerCase().contains(q)) return true;
    if (e.getDescription().toLowerCase().contains(q)) return true;
    return e.getTags().stream().anyMatch(t -> t.toLowerCase().contains(q));
  }

  public List<MachineEntry> getPageEntries() {
    int s = currentPage * pageSize, e = Math.min(s + pageSize, filteredEntries.size());
    return s >= filteredEntries.size() ? List.of() : filteredEntries.subList(s, e);
  }

  public int getTotalPages() { return Math.max(1, (int) Math.ceil((double) filteredEntries.size() / pageSize)); }
  public int getCurrentPage() { return currentPage; }
  public boolean nextPage() { if (currentPage + 1 < getTotalPages()) { currentPage++; return true; } return false; }
  public boolean prevPage() { if (currentPage > 0) { currentPage--; return true; } return false; }
  public MachineEntry getSelectedEntry() { return selectedEntry; }
  public void setSelectedEntry(MachineEntry e) { selectedEntry = e; }
  public String getSearchQuery() { return searchQuery; }
  public int getTotalFiltered() { return filteredEntries.size(); }
  public TagNode getTagRoot() { return tagRoot; }
  public List<DownloadTask> getActiveDownloads() { return activeDownloads; }
  public void addDownload(DownloadTask t) { activeDownloads.add(t); }
  public void removeDownload(DownloadTask t) { activeDownloads.remove(t); }
  public boolean isDownloadsAllowed() { return downloadsAllowed; }
  public void setDownloadsAllowed(boolean allowed) { downloadsAllowed = allowed; }
}
