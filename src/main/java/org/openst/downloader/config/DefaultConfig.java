package org.openst.downloader.config;

public final class DefaultConfig {
  private DefaultConfig() {
  }

  public static final String DATABASE_URL =
    "https://raw.githubusercontent.com/OpenST-mc/website"
      + "/refs/heads/main/archive/data/database.json";

  public static final String TAGS_URL =
    "https://raw.githubusercontent.com/OpenST-mc/website"
      + "/refs/heads/main/archive/data/tags.json";

  public static final String CDN_DOWNLOAD_BASE =
    "https://cdn.openstmc.com/https:/raw.githubusercontent.com"
      + "/OpenST-mc/website/main/archive/archive/";

  public static final String DIRECT_DOWNLOAD_BASE =
    "https://raw.githubusercontent.com/OpenST-mc/website"
      + "/main/archive/archive/";

  public static final boolean USE_CDN = true;

  public static final int REQUEST_TIMEOUT_SECONDS = 60;

  public static final int MAX_CONCURRENT_DOWNLOADS = 10;

  public static final int PAGE_SIZE = 20;
}
