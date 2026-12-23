package org.openst.downloader.client.integration;

import org.openst.downloader.client.config.DownloaderSettingsScreen;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import org.openst.downloader.OpenSTDownloader;

public final class ModMenuIntegration implements ModMenuApi {
  @Override
  public ConfigScreenFactory<?> getModConfigScreenFactory() {
    return parent -> new DownloaderSettingsScreen(parent, OpenSTDownloader.CONFIG);
  }
}
