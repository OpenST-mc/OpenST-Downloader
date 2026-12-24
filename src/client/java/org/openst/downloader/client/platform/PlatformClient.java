package org.openst.downloader.client.platform;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class PlatformClient {
  private PlatformClient() {}

  public static Screen currentScreen(Minecraft client) {
    //? if >=26.2 {
    /*return client.gui.screen();
    *///?} else {
    return client.screen;
    //?}
  }

  public static void setScreen(Minecraft client, Screen screen) {
    //? if >=26.2 {
    /*client.gui.setScreen(screen);
    *///?} else {
    client.setScreen(screen);
    //?}
  }

  public static void overlay(Minecraft client, Component text, boolean animate) {
    //? if >=26.2 {
    /*client.gui.hud.setOverlayMessage(text, animate);
    *///?} else {
    client.gui.setOverlayMessage(text, animate);
    //?}
  }

  public static boolean loadingOverlay(Minecraft client) {
    //? if >=26.2 {
    /*return client.gui.overlay() != null;
    *///?} else {
    return client.getOverlay() != null;
    //?}
  }

  public static void resizeGui(Minecraft client) {
    //? if >=26.1 {
    /*client.resizeGui();
    *///?} else {
    client.resizeDisplay();
    //?}
  }
}
