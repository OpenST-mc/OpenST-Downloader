package org.openst.downloader.client.smoke;

import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;
import org.openst.downloader.util.Sha256Util;

final class UniversalSmoke {
  private UniversalSmoke() {}

  static void verify(Properties observations, String minecraft) {
    String file = System.getProperty("openst.smoke.universalJar");
    if (file == null) return;
    FabricLoader loader = FabricLoader.getInstance();
    SmokeFixture.require(!loader.isDevelopmentEnvironment(),
      "Universal smoke must not load a development namespace or project output");
    var bundle = loader.getModContainer("openst_downloader_bundle").orElseThrow();
    var selected = loader.getModContainer("openst_downloader").orElseThrow();
    String version = bundle.getMetadata().getVersion().getFriendlyString();
    SmokeFixture.require(selected.getMetadata().getVersion().getFriendlyString()
        .equals(version + "+mc" + minecraft),
      "Fabric selected a variant for another Minecraft version");
    SmokeFixture.require(selected.getOrigin().getKind() == ModOrigin.Kind.NESTED
        && selected.getContainingMod().orElseThrow().getMetadata().getId()
          .equals("openst_downloader_bundle"),
      "Production classes were not selected from the installed universal jar");
    SmokeFixture.require(selected.getOrigin().getParentSubLocation().equals(
        "META-INF/jars/variants/openst_downloader-" + version + "+mc" + minecraft + ".jar"),
      "Selected variant path does not match the canonical universal layout");
    SmokeFixture.require(bundle.getContainedMods().stream()
        .filter(mod -> mod.getMetadata().getId().equals("openst_downloader")).count() == 1,
      "Universal jar activated multiple Minecraft implementations");
    String checksum = Sha256Util.computeFileHash(Path.of(file));
    SmokeFixture.require(SmokeFixture.requiredProperty("openst.smoke.universalSha256")
        .equals(checksum), "Installed universal jar bytes changed during launch");
    String loaderVersion = version(loader, "fabricloader");
    String apiVersion = version(loader,
      SmokeFixture.requiredProperty("openst.smoke.fabricApiId"));
    SmokeFixture.require(loaderVersion.equals(SmokeFixture.requiredProperty("openst.smoke.loader"))
        && apiVersion.equals(SmokeFixture.requiredProperty("openst.smoke.fabricApi")),
      "Production smoke did not launch the requested Loader/API boundary");
    observations.setProperty("universal", "true");
    observations.setProperty("universalSha256", checksum);
    observations.setProperty("variant", selected.getOrigin().getParentSubLocation());
    observations.setProperty("dependencyProfile",
      SmokeFixture.requiredProperty("openst.smoke.profile"));
    observations.setProperty("loader", loaderVersion);
    observations.setProperty("fabricApi", apiVersion);
  }

  private static String version(FabricLoader loader, String id) {
    return loader.getModContainer(id).orElseThrow().getMetadata()
      .getVersion().getFriendlyString();
  }
}
