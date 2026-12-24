package org.openst.downloader.client.platform;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
//? if >=26.1 {
/*import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
*///?} else {
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
//?}

public final class PlatformInput {
  private PlatformInput() {}

  public static KeyMapping registerOpenKey() {
    //? if >=1.21.11 {
    /*KeyMapping.Category category = KeyMapping.Category.register(
      net.minecraft.resources.Identifier.fromNamespaceAndPath(
        "openst_downloader", "openst_downloader"));
    *///?} elif >=1.21.9 {
    /*KeyMapping.Category category = KeyMapping.Category.register(
      net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(
        "openst_downloader", "openst_downloader"));
    *///?} else {
    String category = "category.openst_downloader";
    //?}
    //? if >=26.3 {
    /*InputConstants.Type type = InputConstants.Type.KEYBOARD;
    *///?} else {
    InputConstants.Type type = InputConstants.Type.KEYSYM;
    //?}
    KeyMapping key = new KeyMapping("key.openst_downloader.open", type,
      InputConstants.KEY_H, category);
    //? if >=26.1 {
    /*return KeyMappingHelper.registerKeyMapping(key);
    *///?} else {
    return KeyBindingHelper.registerKeyBinding(key);
    //?}
  }

  public static boolean mDown(Minecraft minecraft) {
    return down(minecraft, InputConstants.KEY_M);
  }

  public static boolean aDown(Minecraft minecraft) {
    return down(minecraft, InputConstants.KEY_A);
  }

  public static boolean isEscape(int key) {
    return key == InputConstants.KEY_ESCAPE;
  }

  private static boolean down(Minecraft minecraft, int key) {
    //? if >=26.3 {
    /*return InputConstants.isKeyDown(key);
    *///?} elif >=1.21.9 {
    /*return InputConstants.isKeyDown(minecraft.getWindow(), key);
    *///?} else {
    return InputConstants.isKeyDown(minecraft.getWindow().getWindow(), key);
    //?}
  }
}
