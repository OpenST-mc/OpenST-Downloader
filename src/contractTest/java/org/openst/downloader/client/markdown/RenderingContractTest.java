package org.openst.downloader.client.markdown;

import org.openst.downloader.client.preview.ImageLayout;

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
    System.out.println("Rendering geometry contracts verified");
  }

  private static void equal(Object expected, Object actual, String label) {
    if (!expected.equals(actual)) {
      throw new AssertionError(label + ": expected " + expected + ", got " + actual);
    }
  }
}
