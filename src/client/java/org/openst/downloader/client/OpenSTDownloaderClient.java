package org.openst.downloader.client;

import java.util.Arrays;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

import org.lwjgl.glfw.GLFW;

import org.openst.downloader.data.DataManager;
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
    PreviewLoader.init();
    directOpenKey = KeyBindingHelper.registerKeyBinding(
      new KeyMapping("key.openst_downloader.open",
        GLFW.GLFW_KEY_H, "category.openst_downloader"));

    dataManager = new DataManager();
    cacheManager = new CacheManager();
    downloadManager = new DownloadManager(cacheManager.getSchematicsDir());

    ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);

    loadData();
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

        if (currentSha == null || !storedSha.equals(currentSha)) {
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
        dataManager.loadFromResources(cacheManager.getDatabasePath(),
          cacheManager.getTagsPath());
      }
    }

    screenState = new ScreenState(
      Arrays.asList(dataManager.getEntries()), dataManager.getTagRoot());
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
}
