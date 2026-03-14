# Microsoft Account Extension

<p align="center">
  <a href="https://extensions.classiclauncher.net/?url=https://raw.githubusercontent.com/ClassicLauncher/microsoft-auth-extension/main/manifest.yml">
    <img src="https://raw.githubusercontent.com/ClassicLauncher/ClassicLauncher/main/assets/install_extension.svg" alt="Install Extension"/>
  </a>
</p>

Microsoft OAuth 2.0 authentication for Minecraft, built as a first-party extension for
ClassicLauncher.

Implements the full device-code flow (RFC 8628) — no Azure app registration required by
default. Provides the `MinecraftAccount` abstract auth contract and
`MicrosoftAccountProvider` that game extensions register with.

---

## Architecture

```
MicrosoftExtension          LauncherExtension entry point
 ├─ MicrosoftAccountProvider  AccountProvider — browser auth, identity refresh
 │   ├─ MicrosoftAccount       Account subclass — stores username/UUID/auth-state
 │   └─ MicrosoftAuthService   Device-code OAuth orchestrator
 │       └─ DeviceCodeDialog   Swing dialog with code + browser button
 ├─ MinecraftAccount           Abstract Minecraft auth contract (shared by all games)
 └─ TiledBackgroundRenderer    Tiled background with darkness + saturation (shared UI)
```

Game extensions (e.g. `classiclauncher-minecraft-java`) depend on this extension and register
their games via `MicrosoftAccountProvider.addGame()`.

---

## Authentication flow

```
User clicks "Log In" (Microsoft provider)
  └─ MicrosoftAccountProvider.startBrowserAuth()
        └─ MicrosoftAuthService.startDeviceCodeAuth() [background thread]
              ├─ Requests device code from Azure AD / Minecraft title endpoint
              ├─ Shows DeviceCodeDialog: code, microsoft.com/devicelogin, "Open Browser"
              ├─ Polls until the user completes sign-in
              ├─ JavaAuthManager.login(): MSA → XBL → XSTS → Minecraft token
              ├─ Fetches Minecraft profile (username + UUID)
              └─ onComplete(MicrosoftAccount) → persisted to disk (YAML)
```

**Background identity refresh** runs at startup and on every account switch.
It restores the `JavaAuthManager` from the persisted `auth-state` JSON, refreshes the
Minecraft access token, and fetches the latest profile — silently; the UI continues
with cached data on any failure.

---

## Token & identity persistence

| Field             | Persisted      | Notes                                                |
|-------------------|----------------|------------------------------------------------------|
| `username`        | Yes (YAML)     | Minecraft display name                               |
| `uuid`            | Yes (YAML)     | Minecraft player UUID                                |
| `auth-state`      | Yes (YAML)     | Full `JavaAuthManager` JSON, including refresh token |
| `JavaAuthManager` | No (in-memory) | Rebuilt from `auth-state` on each launcher start     |

---

## Title ID vs. Azure app

By default (`USE_AZURE_APP = false`) the extension uses Minecraft's built-in Java title ID
(`MsaConstants.JAVA_TITLE_ID`) — no Azure app registration is needed.

Set `USE_AZURE_APP = true` and pass `-Dlauncher.microsoft.client-id=<YOUR_CLIENT_ID>` to use
a registered Azure AD application with guaranteed `offline_access` refresh tokens.

---

## Test mode

```
-Dlauncher.microsoft.test-mode=true
-Dlauncher.microsoft.test-username=Steve       (default: TestPlayer)
-Dlauncher.microsoft.test-uuid=<uuid>          (default: 00000000-0000-0000-0000-000000000001)
```

Creates a synthetic `MicrosoftAccount` immediately, bypassing OAuth entirely.
Useful for testing game launch strategies without going through the browser sign-in flow.

---

## Build

```bash
# Install the Launcher to your local Maven repo first (required — it is a provided dependency)
mvn -f ../Launcher/pom.xml install

# Build the extension JAR
mvn package
```

Output: `target/microsoft-auth-1.0-SNAPSHOT.jar`

Runtime dependencies (Gson, MinecraftAuth, lenni0451.commons) are **not** bundled.
The Launcher downloads them from the repositories declared in `manifest.yml` at install time.

---

## Install

1. Host the built JAR and `manifest.yml` at a publicly accessible URL
   (or a local `file://` URL for development).
2. In the Launcher, open **Settings → Extensions**, paste the manifest URL, and click **Install**.
3. Restart the Launcher. "Microsoft" appears in the provider picker on the login screen.

---

## Code formatting

All code must be formatted before commit. This project uses
[Spotless](https://github.com/diffplug/spotless) with the Eclipse JDT formatter
(see `eclipse-formatter.xml`). IntelliJ IDEA picks up the committed `.idea/codeStyles/`
automatically.

```bash
# Check formatting
mvn spotless:check

# Apply formatting
mvn spotless:apply
```

It is recommended to install the pre-commit hook so formatting is applied automatically
on every `git commit`:

```bash
pip install pre-commit   # or: brew install pre-commit
pre-commit install
```

See [`Formatting.md`](Formatting.md) for the full style guide.

---

## Dependencies

| Artifact                             | Version | Purpose                                                |
|--------------------------------------|---------|--------------------------------------------------------|
| `net.raphimc:MinecraftAuth`          | 5.0.0   | OAuth 2.0 device code, XBL/XSTS, Minecraft token chain |
| `com.google.code.gson:gson`          | 2.13.2  | JSON parsing                                           |
| `net.lenni0451.commons:httpclient`   | 1.9.2   | HTTP client (used by MinecraftAuth)                    |
| `net.lenni0451.commons:gson`         | 1.9.2   | Gson utilities (used by MinecraftAuth)                 |
| `org.apache.logging.log4j:log4j-api` | 2.24.3  | Logging                                                |
