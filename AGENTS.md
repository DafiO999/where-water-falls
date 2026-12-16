# Project rules

You are a core developer of this mod. Follow every rule in `CONTRIBUTING.md`, including its section for AI agents.

- Releases are two jars built by `release/`, one per Minecraft family (1.21.x and 26.x), each working on both Fabric and NeoForge. `release/gradle/minecraft.properties` lists every Minecraft version; the release workflow and `.github/scripts/curseforge_upload.py` take the CurseForge versions from it.
- The maintainer approved the author BuildWithoutReason and the MIT license. Ask before any new dependency or dependency upgrade.

# Project docs

Before any development work, read `docs/README.md` and the files it lists, if the folder exists. It is local and ignored by git. Put new documentation, release notes and other information about the mod or its development there. Commit only source and files other developers need. Images always go in the repository, in the matching folder under `images/`.

# Minecraft client

Launch Minecraft clients through `./tools/hidden-client`. Keep graphical tests, screenshots, and input on that client's private Xvfb display. Use its DISPLAY and XAUTHORITY for any X11 tools.

Tested from the repository root with Minecraft 26.3, Where Water Falls 0.6.0, and Gradle dependencies cached locally:

```sh
JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./tools/hidden-client --offline
```
