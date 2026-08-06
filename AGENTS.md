# AGENTS.md

## Build commands

```powershell
# Build the mod
.\gradlew build

# Run the Minecraft client with the mod loaded
.\gradlew runClient

# Run the Minecraft server with the mod loaded
.\gradlew runServer
```

## Architecture

- **Fabric mod** for Minecraft 1.21, using official Mojang mappings.
- **Mod ID**: `openst_downloader`, package `org.openst.downloader`.
- **Split source sets** (via `loom.splitEnvironmentSourceSets()` in build.gradle):
  - `src/main/` — common code (loaded on both client and server).
  - `src/client/` — client-only code.
- **Entrypoints** defined in `src/main/resources/fabric.mod.json`:
  - `main`: `org.openst.downloader.OpenSTDownloader` (implements `ModInitializer`)
  - `client`: `org.openst.downloader.client.OpenSTDownloaderClient` (implements `ClientModInitializer`)
- **Mixins** are registered in two JSON configs:
  - `src/main/resources/openst_downloader.mixins.json` — common mixins
  - `src/client/resources/openst_downloader.client.mixins.json` — client-only mixins
- **When adding a new mixin class**, you must also add its reference in the corresponding mixins JSON file.

## Gotchas

- The Loom plugin ID is `net.fabricmc.fabric-loom-remap`, not the standard `fabric-loom`.
- Configuration cache is disabled (`org.gradle.configuration-cache=false`) due to a known Fabric Loom + IntelliJ incompatibility.
- `fabric.mod.json` uses `${version}` which is expanded from `gradle.properties` during `processResources`. The version value is `project.mod_version`.
- Java 21 is required (`it.options.release = 21` in build.gradle; `JAVA_21` in mixin configs).
- Gradle wrapper is included — use `.\gradlew`, not a system Gradle installation.

## Code style

- **Comments**: Chinese single-line (`//`), explain **why** not what. Only for complex logic, special business context, enums, or magic numbers.
- **Naming**: camelCase. Prefer self-explanatory names over comments.
- **File size**: ≤ 800 lines per file.
- **Line length**: ≤ 100 characters.
- **Indentation**: 2 spaces (no tabs).
- **Functions**: one responsibility per function. Split long functions into smaller ones.
- **DRY**: extract repeated code into shared utility methods.
- **Errors**: handle exceptions and edge cases uniformly, avoid crashes.
- **Physical layout**: `src/client/` code under `org.openst.downloader.client`, `src/main/` code under `org.openst.downloader`.
