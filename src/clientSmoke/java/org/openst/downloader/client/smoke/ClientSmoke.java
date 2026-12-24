package org.openst.downloader.client.smoke;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
//? if >=1.21.9 {
/*import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
*///?}
import org.openst.downloader.OpenSTDownloader;
import org.openst.downloader.archive.DataManager;
import org.openst.downloader.client.archive.OpenSTScreen;
import org.openst.downloader.client.archive.ScreenState;
import org.openst.downloader.client.config.DownloaderSettingsScreen;
import org.openst.downloader.client.download.DownloadManager;
import org.openst.downloader.client.network.UrlBuilder;
import org.openst.downloader.client.platform.PlatformClient;
import org.openst.downloader.client.platform.PlatformScreen;
import org.openst.downloader.client.platform.PlatformWidgets;
import org.openst.downloader.client.platform.PreviewTexture;
import org.openst.downloader.client.platform.SmokeTextureProbe;
import org.openst.downloader.client.preview.PreviewLoader;
import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.config.DownloaderConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ClientSmoke implements ClientModInitializer {
  private enum Stage {
    STARTING, LIST, DETAIL, CLOSED_DETAIL, SETTINGS, EDITED, REOPEN_SETTINGS, CANCEL,
    CANCEL_EDITED, OBSERVING, STOPPING
  }

  private static final Logger LOGGER = LoggerFactory.getLogger("openst-client-smoke");
  private static ClientSmoke active;
  private final Properties observations = new Properties();
  private final Map<PreviewTexture, SmokeTextureProbe.Observation> textureObservations =
    new IdentityHashMap<>();
  private Stage stage = Stage.STARTING;
  private OpenSTScreen archive;
  private DownloaderSettingsScreen settings;
  private ScreenState state;
  private DownloadManager downloads;
  private List<String> imageUrls = List.of();
  private int archiveFrames;
  private int imageFrames;
  private int settingsFrames;
  private int frameBaseline;
  private long observeUntil;
  private byte[] savedConfigBytes;
  private Path selectedDownloadDirectory;
  private Throwable renderFailure;
  private CompletableFuture<Path> detailScreenshot;
  private CompletableFuture<Path> settingsScreenshot;
  private boolean started;
  private boolean completed;
  private boolean failed;

  @Override
  public void onInitializeClient() {
    active = this;
    ClientLifecycleEvents.CLIENT_STARTED.register(client -> started = true);
    ClientTickEvents.END_CLIENT_TICK.register(this::tick);
  }

  // 只在生产 renderUi 返回后计数，不能用直接调用渲染方法代替真正的窗口绘制。
  public static void rendered(Object screen) {
    ClientSmoke smoke = active;
    if (smoke == null || smoke.stage == Stage.STOPPING || smoke.renderFailure != null) return;
    try {
      if (screen == smoke.archive) {
        smoke.archiveFrames++;
        if (smoke.state.getSelectedEntry() != null && smoke.texturesReady()) {
          smoke.imageFrames++;
          if (smoke.detailScreenshot == null) {
            smoke.detailScreenshot = screenshot("detail.png");
          }
        }
      } else if (screen == smoke.settings) {
        smoke.settingsFrames++;
        if (smoke.settingsScreenshot == null) {
          smoke.settingsScreenshot = screenshot("settings.png");
        }
      }
    } catch (Throwable failure) {
      // 渲染钩子不能把原始断言抛给游戏崩溃处理；下一 tick 统一记录并正常退出。
      smoke.renderFailure = failure;
    }
  }

  public static void previewStopped() {
    if (active != null) active.stopped();
  }

  private void tick(Minecraft client) {
    if (stage == Stage.STOPPING) return;
    try {
      if (renderFailure != null) throw renderFailure;
      SmokeFixture.require(System.nanoTime() - SmokeFixture.STARTED < TimeUnit.SECONDS.toNanos(120),
        "Real client smoke timed out in stage " + stage);
      SmokeFixture.require(client.level == null && client.getConnection() == null,
        "Smoke must not open a world or connect to a server");
      if (!started || PlatformClient.loadingOverlay(client)) return;
      switch (stage) {
        case STARTING -> {
          if (PlatformClient.currentScreen(client) instanceof TitleScreen) openArchive(client);
        }
        case LIST -> {
          requireScreen(client, archive);
          if (archiveFrames < 2) return;
          SmokeFixture.require(click(archive, 10, 10) && !state.getTagRoot().isExpanded(),
            "Native left click was not normalized to the shared sidebar expand/collapse action");
          SmokeFixture.require(click(archive, 10, 10) && state.getTagRoot().isExpanded(),
            "Native left click did not restore the expanded sidebar");
          observations.setProperty("nativeLeftClick", "true");
          SmokeFixture.require(click(archive, 200, 15), "List click was not handled");
          SmokeFixture.require(state.getSelectedEntry() == state.getPageEntries().get(0),
            "Left-clicking the rendered list did not select the fixture entry");
          observations.setProperty("listClicked", "true");
          stage = Stage.DETAIL;
        }
        case DETAIL -> {
          requireScreen(client, archive);
          if (imageFrames < 3 || !SmokeFixture.updateRequested()
              || !screenshotSaved(detailScreenshot, "detailScreenshot")) return;
          SmokeFixture.verifyRequests();
          observations.setProperty("textures", "preview,markdown-raw-space,html-percent20-query");
          observations.setProperty("textureDimensions", "32x16");
          observations.setProperty("imageFrames", Integer.toString(imageFrames));
          int panelWidth = Math.min(340, archive.width - 10);
          int closeX = (archive.width - panelWidth) / 2 + panelWidth - 15;
          SmokeFixture.require(click(archive, closeX, 33), "Detail close was not handled");
          SmokeFixture.require(state.getSelectedEntry() == null,
            "Detail close did not clear selection");
          frameBaseline = archiveFrames;
          stage = Stage.CLOSED_DETAIL;
        }
        case CLOSED_DETAIL -> {
          requireScreen(client, archive);
          if (archiveFrames <= frameBaseline) return;
          openSettings(client);
          stage = Stage.SETTINGS;
        }
        case SETTINGS -> {
          requireScreen(client, settings);
          if (settingsFrames - frameBaseline < 2
              || !screenshotSaved(settingsScreenshot, "settingsScreenshot")) return;
          editSetting(0, 0, "45");
          editSetting(2, 3, selectedDownloadDirectory.toString());
          observations.setProperty("settingsTyped", "45");
          frameBaseline = settingsFrames;
          stage = Stage.EDITED;
        }
        case EDITED -> {
          requireScreen(client, settings);
          if (settingsFrames <= frameBaseline) return;
          clickSettingsButton(0);
          requireScreen(client, archive);
          Path file = FabricLoader.getInstance().getConfigDir().resolve("openst-downloader.json5");
          SmokeFixture.require(OpenSTDownloader.CONFIG.values().requestTimeout() == 45
              && DownloaderConfig.load(file).values().requestTimeout() == 45,
            "Settings Save did not persist the typed timeout in isolated config");
          verifySavedDirectory("Settings Save");
          savedConfigBytes = Files.readAllBytes(file);
          observations.setProperty("settingsSaved", "true");
          observations.setProperty("downloadDirectory", selectedDownloadDirectory.toString());
          frameBaseline = archiveFrames;
          stage = Stage.REOPEN_SETTINGS;
        }
        case REOPEN_SETTINGS -> {
          requireScreen(client, archive);
          if (archiveFrames <= frameBaseline) return;
          openSettings(client);
          stage = Stage.CANCEL;
        }
        case CANCEL -> {
          requireScreen(client, settings);
          if (settingsFrames - frameBaseline < 2) return;
          EditBox directory = settings.children().stream().filter(EditBox.class::isInstance)
            .map(EditBox.class::cast).skip(2).findFirst().orElseThrow();
          SmokeFixture.require(selectedDownloadDirectory.toString().equals(directory.getValue()),
            "Reopened settings did not preserve the complete absolute download directory");
          editSetting(0, 0, "46");
          editSetting(2, 3, selectedDownloadDirectory.resolve("cancelled directory").toString());
          observations.setProperty("settingsCancelTyped", "46");
          frameBaseline = settingsFrames;
          stage = Stage.CANCEL_EDITED;
        }
        case CANCEL_EDITED -> {
          requireScreen(client, settings);
          if (settingsFrames <= frameBaseline) return;
          verifySavedSettings("Editing before Cancel");
          clickSettingsButton(1);
          requireScreen(client, archive);
          verifySavedSettings("Settings Cancel");
          observations.setProperty("settingsCancelled", "true");
          SmokeFixture.require(click(archive, 200, 15), "Cannot reopen observed detail");
          long seconds = Long.parseLong(
            System.getProperty("openst.smoke.observeSeconds", "0"));
          observeUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
          frameBaseline = imageFrames;
          stage = Stage.OBSERVING;
        }
        case OBSERVING -> {
          requireScreen(client, archive);
          if (imageFrames - frameBaseline < 3 || System.nanoTime() < observeUntil) return;
          SmokeFixture.verifyRequests();
          if (!screenshotSaved(detailScreenshot, "detailScreenshot")
              || !screenshotSaved(settingsScreenshot, "settingsScreenshot")) return;
          completed = true;
          stage = Stage.STOPPING;
          // 必须正常退出，让正式 mod 的 CLIENT_STOPPING 执行 PreviewLoader.shutdown。
          client.stop();
        }
        case STOPPING -> { }
        default -> throw new AssertionError("Unhandled smoke stage " + stage);
      }
    } catch (Throwable failure) {
      fail(failure);
      stage = Stage.STOPPING;
      client.stop();
    }
  }

  private void openArchive(Minecraft client) {
    String expected = SmokeFixture.requiredProperty("openst.smoke.minecraft");
    String actual = FabricLoader.getInstance().getModContainer("minecraft").orElseThrow()
      .getMetadata().getVersion().getFriendlyString();
    SmokeFixture.require(expected.equals(actual), "Wrong launched Minecraft: " + actual);
    observations.setProperty("minecraft", actual);
    UniversalSmoke.verify(observations, actual);
    observations.setProperty("token", SmokeFixture.requiredProperty("openst.smoke.token"));
    observations.setProperty("java", System.getProperty("java.version"));
    observations.setProperty("customDownloadBase", DefaultConfig.customDownloadBase());
    SmokeFixture.require(DefaultConfig.customDownloadBase().equals(SmokeFixture.mirrorBase()),
      "Production image loader is not using the explicit loopback mirror");
    String backend;
    //? if >=26.2 {
    /*backend = RenderSystem.getDevice().getDeviceInfo().backendName();
    SmokeFixture.require(backend.toLowerCase(java.util.Locale.ROOT).contains("vulkan"),
      "Vulkan smoke silently fell back to another graphics backend: " + backend);
    *///?} else {
    backend = RenderSystem.getBackendDescription();
    //?}
    observations.setProperty("backend", backend);
    client.options.guiScale().set(1);
    PlatformClient.resizeGui(client);
    SmokeFixture.require(client.getWindow().getGuiScale() == 1,
      "Smoke window did not apply guiScale=1");
    observations.setProperty("guiScale", "1");
    DataManager data = new DataManager();
    data.loadLocal(SmokeFixture.cacheDirectory().resolve("database.json"),
      SmokeFixture.cacheDirectory().resolve("tags.json"));
    SmokeFixture.require(data.getTotalCount() == 1, "Isolated archive fixture was not loaded");
    state = new ScreenState(Arrays.asList(data.getEntries()), data.getTagRoot());
    state.setUiUpdateCallback(client::execute);
    Path gameDirectory = FabricLoader.getInstance().getGameDir();
    selectedDownloadDirectory = gameDirectory.resolve("custom downloads")
      .resolve("中文路径 with spaces beyond the default text limit").toAbsolutePath().normalize();
    downloads = new DownloadManager(() -> gameDirectory.resolve(DefaultConfig.downloadPath()));
    var entry = data.getEntries()[0];
    imageUrls = List.of(UrlBuilder.buildPreviewUrl(entry),
      UrlBuilder.resolveImageUrl(entry, "raw space.png"),
      UrlBuilder.resolveImageUrl(entry, "escaped%20space.png?raw=1&size=full"));
    archive = new OpenSTScreen(state, downloads);
    PlatformClient.setScreen(client, archive);
    SmokeFixture.require(!state.isDownloadsAllowed(),
      "A regular file was incorrectly accepted as a writable download directory");
    SmokeFixture.require(archive.width >= 1000 && archive.height >= 800,
      "Smoke window is too small for all fixture images: " + archive.width + "x" + archive.height);
    observations.setProperty("window", archive.width + "x" + archive.height);
    stage = Stage.LIST;
  }

  private boolean texturesReady() {
    if (imageUrls.isEmpty()) return false;
    for (String url : imageUrls) {
      SmokeFixture.require(!PreviewLoader.hasFailed(url), "Production preview failed: " + url);
      PreviewTexture texture = PreviewLoader.getTexture(url);
      if (texture == null) return false;
      SmokeTextureProbe.Observation observation = textureObservations.get(texture);
      if (observation == null) {
        observation = SmokeTextureProbe.observe(texture, 32, 16, SmokeFixture::expectedArgb);
        textureObservations.put(texture, observation);
      }
      if (!observation.ready()) return false;
    }
    return true;
  }

  private void openSettings(Minecraft client) {
    SmokeFixture.require(click(archive, archive.width - 12, 13),
      "Settings button did not handle left click");
    Screen current = PlatformClient.currentScreen(client);
    SmokeFixture.require(current instanceof DownloaderSettingsScreen,
      "Settings button did not open the production DownloaderSettingsScreen");
    settings = (DownloaderSettingsScreen) current;
    frameBaseline = settingsFrames;
  }

  private void editSetting(int fieldIndex, int row, String value) {
    EditBox box = settings.children().stream().filter(EditBox.class::isInstance)
      .map(EditBox.class::cast).skip(fieldIndex).findFirst().orElseThrow();
    int formWidth = Math.min(540, settings.width - 20);
    int inputX = (settings.width - formWidth) / 2 + Math.min(180, (formWidth - 8) / 2) + 8;
    int top = Math.max(20, (settings.height - 240) / 2 + 20);
    SmokeFixture.require(click(settings, inputX + 8, top + row * 20 + 8),
      "Settings text field did not handle focus click");
    SmokeFixture.require(settings.getFocused() == box && box.isFocused(),
      "Click did not focus the native settings text field");
    PlatformWidgets.selectAll(box);
    for (int index = 0; index < value.length(); index++) {
      type(settings, value.charAt(index));
    }
    SmokeFixture.require(value.equals(box.getValue()),
      "Native character events did not replace selected settings text: " + box.getValue());
  }

  private void verifySavedSettings(String action) throws IOException {
    Path file = FabricLoader.getInstance().getConfigDir().resolve("openst-downloader.json5");
    SmokeFixture.require(OpenSTDownloader.CONFIG.values().requestTimeout() == 45
        && DownloaderConfig.load(file).values().requestTimeout() == 45,
      action + " overwrote the saved timeout in memory or on disk");
    SmokeFixture.require(Arrays.equals(savedConfigBytes, Files.readAllBytes(file)),
      action + " overwrote the saved config file");
    verifySavedDirectory(action);
  }

  private void verifySavedDirectory(String action) {
    Path file = FabricLoader.getInstance().getConfigDir().resolve("openst-downloader.json5");
    String expected = selectedDownloadDirectory.toString();
    SmokeFixture.require(expected.equals(OpenSTDownloader.CONFIG.values().downloadPath())
        && expected.equals(DownloaderConfig.load(file).values().downloadPath())
        && selectedDownloadDirectory.equals(downloads.getSchematicsDir())
        && state.isDownloadsAllowed(),
      action + " did not preserve the saved directory or restore the live download gate");
    SmokeFixture.require(DefaultConfig.customDownloadBase().equals(SmokeFixture.mirrorBase()),
      action + " changed the repository-root image mirror");
  }

  private static CompletableFuture<Path> screenshot(String name) {
    Minecraft client = Minecraft.getInstance();
    Path file = FabricLoader.getInstance().getGameDir().resolve("screenshots").resolve(name);
    return SmokeTextureProbe.screenshot(client, file);
  }

  private boolean screenshotSaved(CompletableFuture<Path> capture, String key) throws Throwable {
    if (capture == null || !capture.isDone()) return false;
    Path file;
    try {
      file = capture.join();
    } catch (CompletionException failure) {
      throw failure.getCause() == null ? failure : failure.getCause();
    }
    SmokeFixture.require(Files.isRegularFile(file) && Files.size(file) > 0,
      "Full client frame screenshot was not saved: " + file);
    observations.setProperty(key, file.toString());
    return true;
  }

  private static void type(PlatformScreen screen, char character) {
    boolean handled;
    //? if >=26.1 {
    /*handled = screen.charTyped(new CharacterEvent(character));
    *///?} else if >=1.21.9 {
    /*handled = screen.charTyped(new CharacterEvent(character, 0));
    *///?} else {
    handled = screen.charTyped(character, 0);
    //?}
    SmokeFixture.require(handled, "Settings did not handle native character input");
  }

  private void clickSettingsButton(int button) {
    int formWidth = Math.min(540, settings.width - 20);
    int left = (settings.width - formWidth) / 2;
    int top = Math.max(20, (settings.height - 240) / 2 + 20);
    int buttonWidth = (formWidth - 8) / 3;
    SmokeFixture.require(click(settings, left + button * (buttonWidth + 4) + 10, top + 204),
      "Settings action button did not handle left click");
  }

  private static boolean click(PlatformScreen screen, double x, double y) {
    // 必须从原生回调进入，才能覆盖 SDL 按键编号到共享 UI 的归一化桥接。
    boolean handled;
    //? if >=1.21.9 {
    /*MouseButtonEvent event = new MouseButtonEvent(x, y,
      new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0));
    handled = screen.mouseClicked(event, false);
    screen.mouseReleased(event);
    *///?} else {
    handled = screen.mouseClicked(x, y, InputConstants.MOUSE_BUTTON_LEFT);
    screen.mouseReleased(x, y, InputConstants.MOUSE_BUTTON_LEFT);
    //?}
    return handled;
  }

  private static void requireScreen(Minecraft client, Screen expected) {
    SmokeFixture.require(PlatformClient.currentScreen(client) == expected,
      "Unexpected native screen during client smoke");
  }

  private void stopped() {
    try {
      if (renderFailure != null) fail(renderFailure);
      if (downloads != null) downloads.shutdown();
      Throwable releaseFailure = null;
      for (SmokeTextureProbe.Observation observation : textureObservations.values()) {
        try {
          observation.verifyReleased();
        } catch (Throwable failure) {
          if (releaseFailure == null) releaseFailure = failure;
          else releaseFailure.addSuppressed(failure);
        }
      }
      if (releaseFailure != null) throw releaseFailure;
      SmokeFixture.require(completed && !failed, "Client stopped before smoke workflow completed");
      // 结果在生产 shutdown 返回后、原生资源释放检查完成后才落盘。
      for (String url : imageUrls) {
        SmokeFixture.require(PreviewLoader.getTexture(url) == null,
          "Production PreviewLoader.shutdown did not clear an uploaded texture cache entry");
      }
      SmokeFixture.require(screenshotSaved(detailScreenshot, "detailScreenshot")
          && screenshotSaved(settingsScreenshot, "settingsScreenshot"),
        "Client stopped before full frame screenshots were saved");
      SmokeFixture.require(SmokeFixture.close(), "Local HTTP fixture workers did not stop");
      observations.setProperty("previewShutdown", "true");
      observations.setProperty("fixtureStopped", "true");
      observations.setProperty("settingsFrames", Integer.toString(settingsFrames));
      observations.setProperty("archiveFrames", Integer.toString(archiveFrames));
      observations.setProperty("status", "passed");
      Path result = Path.of(SmokeFixture.requiredProperty("openst.smoke.result"));
      try (Writer writer = Files.newBufferedWriter(result)) {
        observations.store(writer, "Observed real Minecraft client smoke behavior");
      }
      LOGGER.info("OPENST_CLIENT_SMOKE_PASSED {}", observations.getProperty("minecraft"));
    } catch (Throwable failure) {
      fail(failure);
    } finally {
      SmokeFixture.close();
    }
  }

  private void fail(Throwable failure) {
    if (failed) return;
    failed = true;
    LOGGER.error("OPENST_CLIENT_SMOKE_FAILED at {}", stage, failure);
    StringWriter text = new StringWriter();
    failure.printStackTrace(new PrintWriter(text));
    try {
      Path file = Path.of(SmokeFixture.requiredProperty("openst.smoke.failure"));
      Files.writeString(file, "Stage: " + stage + "\n" + text);
    } catch (IOException writeFailure) {
      LOGGER.error("Cannot save client smoke failure", writeFailure);
    }
  }
}
