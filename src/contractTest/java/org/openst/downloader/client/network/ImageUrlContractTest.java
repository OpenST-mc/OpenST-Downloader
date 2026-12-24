package org.openst.downloader.client.network;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.net.URI;
import java.util.List;
import org.openst.downloader.archive.MachineEntry;

public final class ImageUrlContractTest {
  private static final String BASE = "https://media.invalid/archive/main/";
  private static final String FOLDER = "装置/a b+c#%20";

  public static void main(String[] args) {
    normalizesAbsoluteSpacesWithoutChangingUriComponents();
    preservesEscapedRelativeNamesAndUriComponents();
    keepsRepositoryMetadataAsLiteralNames();
    normalizesRelativePathsWithinTheRepository();
    rejectsAmbiguousAndUnsafeReferences();
    System.out.println("Image URL contracts verified");
  }

  private static void normalizesAbsoluteSpacesWithoutChangingUriComponents() {
    URI image = resolved("https://images.invalid/图片/a b.png?size=full+raw&name=a%20b#full view");
    equal("https", image.getScheme());
    equal("images.invalid", image.getHost());
    equal("/图片/a b.png", image.getPath());
    equal("size=full+raw&name=a%20b", image.getRawQuery());
    equal("full view", image.getFragment());
    contains(image.toASCIIString(), "a%20b.png");
    URI signed = resolved("https://images.invalid/a//b.png?signature=a%2Bb%2Fz%3D");
    equal("/a//b.png", signed.getRawPath());
    equal("signature=a%2Bb%2Fz%3D", signed.getRawQuery());
  }

  private static void preservesEscapedRelativeNamesAndUriComponents() {
    URI image = resolved("images/a%20b+%23%25.png?size=full+raw&name=a%20b#full view");
    equal("/archive/main/content/" + FOLDER + "/images/a b+#%.png", image.getPath());
    equal("size=full+raw&name=a%20b", image.getRawQuery());
    equal("full view", image.getFragment());
    contains(image.getRawPath(), "/images/a%20b+%23%25.png");
    URI anchor = resolved("images/picture.png#caption");
    equal("/archive/main/content/" + FOLDER + "/images/picture.png", anchor.getPath());
    equal("caption", anchor.getFragment());
    URI root = resolved("/content/shared/a%20b.png?raw=1#detail");
    equal("/archive/main/content/shared/a b.png", root.getPath());
    equal("raw=1", root.getRawQuery());
    equal("detail", root.getFragment());
  }

  private static void keepsRepositoryMetadataAsLiteralNames() {
    String filename = "原图 +#%20.zip";
    String original = "/content/" + FOLDER + "/原图 +#%20.png";
    MachineEntry entry = entry(filename, original, "display.png", "preview.webp");
    URI download = URI.create(UrlBuilder.buildDownloadUrl(entry, BASE));
    equal("/archive/main/content/" + FOLDER + "/" + filename, download.getPath());
    equal(null, download.getQuery());
    equal(null, download.getFragment());
    equal(original, entry.getOriginal());
    equal(FOLDER, entry.getFolderPath());
    equal(filename, entry.getFilename());
    equal("/archive/main" + original,
      URI.create(UrlBuilder.buildPreviewUrl(entry, BASE)).getPath());
    String display = "/content/" + FOLDER + "/展示 +#%.png";
    MachineEntry displayEntry = entry(filename, null, display, "preview.webp");
    equal("/archive/main" + display,
      URI.create(UrlBuilder.buildPreviewUrl(displayEntry, BASE)).getPath());
    String preview = "/content/" + FOLDER + "/预览 +#%.webp";
    MachineEntry previewEntry = entry(filename, null, null, preview);
    equal("/archive/main" + preview,
      URI.create(UrlBuilder.buildPreviewUrl(previewEntry, BASE)).getPath());
    URI relative = resolved("images/图片 +%23%25.png");
    equal("/archive/main/content/" + FOLDER + "/images/图片 +#%.png", relative.getPath());
  }

  private static void normalizesRelativePathsWithinTheRepository() {
    URI image = resolved("images/.././a%20b.png");
    equal("/archive/main/content/" + FOLDER + "/a b.png", image.getPath());
    URI parent = resolved("../shared/picture.png");
    equal("/archive/main/content/装置/shared/picture.png", parent.getPath());
    equal("", resolve("../../../outside.png"));
  }

  private static void rejectsAmbiguousAndUnsafeReferences() {
    for (String reference : List.of(
        "//images.invalid/a.png", "file:///secret", "data:image/png;base64,AAAA",
        "ftp://images.invalid/a.png", "https://user:pass@images.invalid/a.png",
        "https://images.invalid/a\\b.png", "images\\a.png", "images/a\nb.png",
        "images/a\u007fb.png", "images/a%.png", "images/a%2.png", "images/a%GG.png",
        "https://images.invalid/a%GG.png", "images/a.png?x=%GG", "images/a.png#%GG",
        "%2e%2e/%2E%2E/outside.png", "images/.%2e/outside.png",
        "images/%2f..%2foutside.png", "images/%5coutside.png", "images/a%00.png",
        "https://images.invalid/%2e%2e/secret", "images/a.png?x=%0A")) {
      equal("", resolve(reference));
    }
  }

  private static URI resolved(String reference) {
    String result = resolve(reference);
    if (result.isEmpty()) throw new AssertionError("Image reference rejected: " + reference);
    URI uri = URI.create(result);
    if (!uri.isAbsolute()) throw new AssertionError("Non-request URL: " + result);
    return uri;
  }

  private static String resolve(String reference) {
    return UrlBuilder.resolveImageUrl(entry("file.zip", null, null, null), reference, BASE);
  }

  private static MachineEntry entry(String filename, String original, String display,
      String preview) {
    JsonObject json = new JsonObject();
    json.addProperty("folderPath", FOLDER);
    json.addProperty("filename", filename);
    json.addProperty("original", original);
    json.addProperty("display", display);
    json.addProperty("preview", preview);
    return new Gson().fromJson(json, MachineEntry.class);
  }

  private static void contains(String actual, String expected) {
    if (!actual.contains(expected)) {
      throw new AssertionError("Expected " + actual + " to contain " + expected);
    }
  }

  private static void equal(Object expected, Object actual) {
    if (!java.util.Objects.equals(expected, actual)) {
      throw new AssertionError("Expected " + expected + " but got " + actual);
    }
  }
}
