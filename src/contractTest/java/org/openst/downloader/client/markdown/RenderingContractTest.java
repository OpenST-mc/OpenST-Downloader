package org.openst.downloader.client.markdown;

import com.google.gson.Gson;
import org.openst.downloader.archive.MachineEntry;
import org.openst.downloader.client.network.UrlBuilder;
import org.openst.downloader.client.preview.ImageLayout;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.openst.downloader.client.preview.PreviewLoader;

public final class RenderingContractTest {
  public static void main(String[] args) {
    equal(new ImageLayout.Size(200, 113), ImageLayout.fit(1920, 1080, 200, 150),
      "landscape uses original aspect ratio");
    equal(new ImageLayout.Size(100, 200), ImageLayout.fit(800, 1600, 300, 200),
      "portrait constrains both axes together");
    equal(new ImageLayout.Size(64, 32), ImageLayout.fit(64, 32, 300, 200),
      "small images are not upscaled");
    equal(true, ImageLayout.intersects(10, 100, 50, 80),
      "image spanning the viewport remains visible");
    equal(true, ImageLayout.intersects(60, 100, 50, 80),
      "partially visible image remains visible");
    equal(false, ImageLayout.intersects(80, 100, 50, 80),
      "image outside viewport is skipped");
    int[] columns = MarkdownView.columnWidths(new int[] {30, 400, 60}, 170);
    equal(170, java.util.Arrays.stream(columns).sum(), "table fits content width");
    equal(true, columns[1] > columns[0] && columns[0] > 8 && columns[2] > 8,
      "table retains room to wrap every cell");
    MachineEntry entry = new Gson().fromJson("""
      {"folderPath":"装置/a b"}
      """, MachineEntry.class);
    String base = "https://media.invalid/archive/main/";
    String first = base + "content/%E8%A3%85%E7%BD%AE/a%20b/raw%20space.png";
    String second = base + "content/%E8%A3%85%E7%BD%AE/shared/escaped%20space.png?raw=1&size=full";
    String third = base + "content/shared/diagram.png";
    MarkdownView images = new MarkdownView(null, MarkdownRenderer.render("""
      ![first](<raw space.png>)

      <img src="../shared/escaped%20space.png?raw=1&amp;size=full" alt="second">

      ![third](/content/shared/diagram.png)
      """), path -> UrlBuilder.resolveImageUrl(entry, path, base));
    images.height(300);
    Set<String> visible = new HashSet<>();
    images.collectVisibleImages(visible, 0, 50, 250);
    equal(Set.of(first, second), visible, "collects resolved Markdown and HTML image targets");
    for (String url : List.of(first, second, third)) {
      equal(false, PreviewLoader.isLoading(url), "layout never starts image requests");
    }
    visible.clear();
    images.collectVisibleImages(visible, -212, 0, 200);
    equal(Set.of(second), visible, "scrolling changes the protected working set");
    System.out.println("Rendering geometry contracts verified");
  }

  private static void equal(Object expected, Object actual, String label) {
    if (!expected.equals(actual)) {
      throw new AssertionError(label + ": expected " + expected + ", got " + actual);
    }
  }
}
