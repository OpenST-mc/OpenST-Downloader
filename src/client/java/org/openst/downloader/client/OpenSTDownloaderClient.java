package org.openst.downloader.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.network.chat.Component;

import org.lwjgl.glfw.GLFW;

import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.archive.DataManager;
import org.openst.downloader.util.Sha256Util;
import org.openst.downloader.client.archive.CacheManager;
import org.openst.downloader.client.archive.OpenSTScreen;
import org.openst.downloader.client.archive.ScreenState;
import org.openst.downloader.client.download.DownloadManager;
import org.openst.downloader.client.preview.PreviewLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class OpenSTDownloaderClient implements ClientModInitializer {
  private static final Logger LOGGER = LoggerFactory.getLogger("OpenST-Downloader");
  private static final long SEQUENCE_WINDOW_MS = 800;

  private static KeyMapping directOpenKey;
  private static boolean mMjustPressed;
  private static long mMpressedTime;
  private static boolean mMwasDown;
  private static boolean mAwasDown;

  private DataManager dataManager;
  private CacheManager cacheManager;
  private DownloadManager downloadManager;
  private ScreenState screenState;

  @Override
  public void onInitializeClient() {
    ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
      PreviewLoader.clearCache(client.getTextureManager());
    });
    directOpenKey = KeyBindingHelper.registerKeyBinding(
      new KeyMapping("key.openst_downloader.open",
        GLFW.GLFW_KEY_H, "category.openst_downloader"));

    dataManager = new DataManager();
    cacheManager = new CacheManager();
    downloadManager = new DownloadManager(cacheManager.getSchematicsDir());

    ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);

    loadData();
    checkOnlineUpdate();
  }

  private void loadData() {
    try {
      cacheManager.ensureCacheDir();
      cacheManager.ensureSchematicsDir();

      if (cacheManager.hasLocalCache()) {
        String storedSha = cacheManager.readStoredSha256();
        dataManager.loadLocal(cacheManager.getDatabasePath(),
          cacheManager.getTagsPath());
        String currentSha = dataManager.getCurrentSha256();

        if (currentSha == null || !currentSha.equals(storedSha)) {
          cacheManager.invalidateCache();
          cacheManager.seedCacheIfNeeded();
          dataManager.loadLocal(cacheManager.getDatabasePath(),
            cacheManager.getTagsPath());
        }
      } else {
        cacheManager.seedCacheIfNeeded();
        dataManager.loadLocal(cacheManager.getDatabasePath(),
          cacheManager.getTagsPath());
      }
    } catch (Exception e) {
      LOGGER.warn("Local cache failed, using seed data", e);
      cacheManager.invalidateCache();
      cacheManager.seedCacheIfNeeded();
      try {
        dataManager.loadLocal(cacheManager.getDatabasePath(),
          cacheManager.getTagsPath());
      } catch (Exception e2) {
        LOGGER.warn("Seed cache failed, loading from jar", e2);
        dataManager.loadFromResources();
      }
    }

    screenState = new ScreenState(
      Arrays.asList(dataManager.getEntries()), dataManager.getTagRoot());
    boolean writable = cacheManager.schematicsDirIsWritable();
    if (!writable) {
      LOGGER.warn("Schematics dir is not writable: {}", cacheManager.getSchematicsDir());
      Minecraft.getInstance().execute(() ->
        Minecraft.getInstance().gui.setOverlayMessage(
          Component.translatable("toast.schematics_not_writable")
            .withStyle(ChatFormatting.RED), false));
    }
    screenState.setDownloadsAllowed(writable);
    LOGGER.info("Loaded {} machines", dataManager.getTotalCount());
  }

  private void onClientTick(Minecraft client) {
    while (directOpenKey.consumeClick()) {
      openScreen();
      return;
    }

    long window = client.getWindow().getWindow();
    if (window == 0L) return;

    boolean mDown = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_M) == GLFW.GLFW_PRESS;
    boolean aDown = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_A) == GLFW.GLFW_PRESS;

    if (!mMwasDown && mDown) {
      mMjustPressed = true;
      mMpressedTime = System.currentTimeMillis();
    }

    long elapsed = System.currentTimeMillis() - mMpressedTime;
    if (elapsed > SEQUENCE_WINDOW_MS) {
      mMjustPressed = false;
    }

    if (!mAwasDown && aDown && mMjustPressed) {
      mMjustPressed = false;
      openScreen();
    }

    mMwasDown = mDown;
    mAwasDown = aDown;
  }

  private void openScreen() {
    Minecraft client = Minecraft.getInstance();
    if (client.screen != null || screenState == null) {
      return;
    }
    client.execute(() -> {
      if (screenState != null) {
        screenState.setUiUpdateCallback(action -> client.execute(action));
        client.setScreen(new OpenSTScreen(screenState, downloadManager));
      }
    });
  }

  private void checkOnlineUpdate() {
    CompletableFuture.runAsync(() -> {
      try {
        HttpClient client = DefaultConfig.httpClientBuilder(30).build();
        HttpRequest req = HttpRequest.newBuilder()
          .uri(URI.create(DefaultConfig.databaseUrl()))
          .GET()
          .header("User-Agent", "Mozilla/5.0 OpenST-Downloader")
          .timeout(Duration.ofSeconds(30))
          .build();
        HttpResponse<String> resp = client.send(req,
          HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) return;

        String remoteDb = resp.body();
        String remoteSha = Sha256Util.computeStringHash(remoteDb);
        String localSha = cacheManager.readStoredSha256();

        if (remoteSha == null || remoteSha.equals(localSha)) return;

        Minecraft.getInstance().execute(() -> {
          if (Minecraft.getInstance().screen != null) return;
          Minecraft.getInstance().setScreen(new ConfirmScreen(confirmed -> {
            if (confirmed) {
              applyOnlineUpdate(remoteDb);
            }
            Minecraft.getInstance().setScreen(null);
          }, Component.translatable("dialog.update.title"),
            Component.translatable("dialog.update.text"),
            Component.translatable("dialog.update.yes"),
            Component.translatable("dialog.update.no")));
        });
      } catch (Exception e) {
        LOGGER.warn("Online update check failed", e);
        Minecraft.getInstance().execute(() ->
          Minecraft.getInstance().gui.setOverlayMessage(
            Component.translatable("toast.update_failed")
              .withStyle(ChatFormatting.YELLOW), false));
      }
    });
  }

  private void applyOnlineUpdate(String remoteDb) {
    CompletableFuture.runAsync(() -> {
      try {
        HttpClient client = DefaultConfig.httpClientBuilder(30).build();
        HttpRequest req = HttpRequest.newBuilder()
          .uri(URI.create(DefaultConfig.tagsUrl()))
          .GET()
          .header("User-Agent", "Mozilla/5.0 OpenST-Downloader")
          .timeout(Duration.ofSeconds(30))
          .build();
        HttpResponse<String> resp = client.send(req,
          HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
          throw new RuntimeException("Failed to fetch tags: HTTP " + resp.statusCode());
        }
        String tagsJson = resp.body();
        DataManager updated = cacheManager.saveCacheAtomically(remoteDb, tagsJson);
        Minecraft.getInstance().execute(() -> reloadData(updated));
      } catch (Exception e) {
        LOGGER.warn("Failed to apply online update", e);
        Minecraft.getInstance().execute(() ->
          Minecraft.getInstance().gui.setOverlayMessage(
            Component.literal("OpenST: Failed to update archives")
              .withStyle(ChatFormatting.RED), false));
      }
    });
  }

  private void reloadData(DataManager updated) {
    try {
      dataManager = updated;
      screenState = new ScreenState(
        Arrays.asList(dataManager.getEntries()), dataManager.getTagRoot());
      boolean writable = cacheManager.schematicsDirIsWritable();
      screenState.setDownloadsAllowed(writable);
      LOGGER.info("Reloaded {} machines", dataManager.getTotalCount());
    } catch (Exception e) {
      LOGGER.warn("Failed to reload data after update", e);
    }
  }
}
