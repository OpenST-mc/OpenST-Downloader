package org.openst.downloader;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

import net.minecraft.resources.ResourceLocation;

import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.config.DownloaderConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class OpenSTDownloader implements ModInitializer {
  public static final String MOD_ID = "openst_downloader";

  public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

  public static final DownloaderConfig CONFIG = DownloaderConfig.load(
    FabricLoader.getInstance().getConfigDir().resolve("openst-downloader.json5"));

  @Override
  public void onInitialize() {
    DefaultConfig.init(CONFIG);
    LOGGER.info("OpenST Downloader initialized");
  }

  public static ResourceLocation id(String path) {
    return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
  }
}

