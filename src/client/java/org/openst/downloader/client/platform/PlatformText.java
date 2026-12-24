package org.openst.downloader.client.platform;

//? if >=1.21.5 {
/*import java.net.URI;
*///?}
import net.minecraft.client.gui.Font;
//? if >=1.21.11 {
/*import net.minecraft.client.gui.ActiveTextCollector;
*///?}
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

public final class PlatformText {
  private PlatformText() {}

  public static ClickEvent openUrl(String url) {
    //? if >=1.21.5 {
    /*return new ClickEvent.OpenUrl(URI.create(url.replace(" ", "%20")));
    *///?} else {
    return new ClickEvent(ClickEvent.Action.OPEN_URL, url.replace(" ", "%20"));
    //?}
  }

  public static Style styleAt(Font font, FormattedCharSequence line, int x) {
    //? if >=1.21.11 {
    /*var finder = new ActiveTextCollector.ClickableStyleFinder(font, x, 0);
    finder.accept(0, 0, line);
    return finder.result();
    *///?} else {
    return font.getSplitter().componentStyleAtWidth(line, x);
    //?}
  }

  public static String linkTarget(ClickEvent event) {
    //? if >=1.21.5 {
    /*return event instanceof ClickEvent.OpenUrl open ? open.uri().toString() : "";
    *///?} else {
    return event != null && event.getAction() == ClickEvent.Action.OPEN_URL
      ? event.getValue() : "";
    //?}
  }
}
