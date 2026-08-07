package org.openst.downloader.config;

import io.wispforest.owo.config.annotation.Config;
import io.wispforest.owo.config.annotation.Modmenu;
import io.wispforest.owo.config.annotation.RangeConstraint;

@Modmenu(modId = "openst_downloader")
@Config(name = "openst-downloader", wrapperName = "OpenSTDownloaderConfig")
public class OpenSTDownloaderConfigModel {
  @RangeConstraint(min = 1, max = 600)
  public int requestTimeout = 60;

  public boolean useCdn = true;

  public String customDownloadBase = "";

  public String downloadPath = "schematics/OpenST";

  public boolean proxyEnabled = false;
  public String proxyType = "HTTP";
  public String proxyHost = "127.0.0.1";

  @RangeConstraint(min = 1, max = 65535)
  public int proxyPort = 1080;
}
