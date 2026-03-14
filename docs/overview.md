# Architecture Overview — Microsoft Account Extension

## Class diagram

```
LauncherExtension (interface, Launcher)
    └── MicrosoftExtension               <- entry point; discovered by JarClassFinder

AccountProvider (abstract, Launcher)
    └── MicrosoftAccountProvider         <- registers via Accounts.onReady
                                           getGames() -> dynamically registered by game extensions
                                           refreshIdentityAsync() -> MicrosoftAuthService.refreshAccount

Account (abstract, Launcher)
    └── MinecraftAccount (abstract)      <- Minecraft auth contract (ensureAccessToken, username, UUID)
          └── MicrosoftAccount           <- username + UUID + JavaAuthManager (in-memory)
                                           auth-state JSON persisted to disk (refresh token)
                                           ensureAccessToken() -> latch-based refresh

BackgroundRenderer (@FunctionalInterface, Launcher)
    └── TiledBackgroundRenderer          <- tiles image; configurable darkness + saturation
                                           shared by all game extensions
```

---

## Bootstrap sequence

```
Main.main()
  |
  +- Settings.load()
  |
  +- Extensions.loadAll()
  |     +- dep JARs added to classloader
  |     |     MinecraftAuth 5.0.0
  |     |     lenni0451.commons:httpclient 1.9.2
  |     |     lenni0451.commons:gson 1.9.2
  |     |     gson 2.13.2
  |     +- JarClassFinder scans JAR       // discovers MicrosoftExtension
  |     +- MicrosoftExtension.onLoad()
  |           +- AccountType.register(MICROSOFT, MicrosoftAccount.CLASS, ...)
  |           +- Accounts.onReady(...)    // enqueues provider registration
  |
  +- Accounts.signalReady(accounts)       // drains queue -> callback fires
        +- accounts.registerProvider(new MicrosoftAccountProvider())

UI shown -> "Microsoft" appears in provider picker
```

Game extensions (loaded after this extension via `requiredExtensions` ordering) call
`MicrosoftAccountProvider.addGame()` during their own `Accounts.onReady` callbacks to
register their games with this provider.

---

## Authentication flow

```
User clicks "Log In" (Microsoft provider selected)
  +- MicrosoftAccountProvider.startBrowserAuth()
        +- MicrosoftAuthService.startDeviceCodeAuth()         [background thread]
              +- DeviceCodeMsaAuthService -> requests device code from Azure AD
              +- DeviceCodeDialog shown with code + microsoft.com/devicelogin URL
              +- Polls until user completes sign-in in browser
              +- JavaAuthManager.login() -> MSA token -> XBL -> XSTS -> Minecraft token
              +- getMinecraftToken().getUpToDate()             [force-fetch token]
              +- getMinecraftProfile().getUpToDate()           [force-fetch username/UUID]
              +- MicrosoftAccount created with correct username and UUID
                    +- onComplete -> accounts.add(account) -> saved to disk
```

### Title ID vs Azure App

By default (`USE_AZURE_APP = false`) the extension uses Minecraft's built-in Java title ID
(`MsaConstants.JAVA_TITLE_ID = "00000000402b5328"`) via the Live Connect endpoint. No Azure
app registration is required.

To use a registered Azure AD app with guaranteed `offline_access` refresh tokens, set
`USE_AZURE_APP = true` in `MicrosoftAuthService` and set:

```
-Dlauncher.microsoft.client-id=YOUR_CLIENT_ID
```

---

## Token & identity persistence

| Field             | Persisted               | Notes                                                |
|-------------------|-------------------------|------------------------------------------------------|
| `username`        | Yes (YAML)              | Minecraft display name                               |
| `uuid`            | Yes (YAML)              | Minecraft player UUID                                |
| `auth-state`      | Yes (YAML)              | Full `JavaAuthManager` JSON (includes refresh token) |
| `JavaAuthManager` | **No** (in-memory only) | Rebuilt from `auth-state` JSON on next launch        |
| MSA access token  | In `auth-state`         | Short-lived; refreshed by `getUpToDate()`            |

On launcher restart, `MicrosoftAccount.fromConfig()` restores `auth-state` JSON. The
`JavaAuthManager` is rebuilt lazily by `MicrosoftAuthService.ensureAccessToken()` before launch
(or eagerly by the background `refreshIdentityAsync` call at startup).

---

## Background identity refresh

`MicrosoftAccountProvider.refreshIdentityAsync()` is called by `LauncherV1_1` at startup and
on account switch. It calls `MicrosoftAuthService.refreshAccount()` which:

1. Restores the `JavaAuthManager` from disk JSON if not already live.
2. Calls `getMinecraftToken().getUpToDate()` --- refreshes the Minecraft access token if expired.
3. Calls `getMinecraftProfile().getUpToDate()` --- fetches the latest username and UUID.
4. Saves the updated account to disk.
5. Triggers a bottom-bar UI refresh to display the current username.

Failures are logged to stderr only --- the UI continues showing the cached username and no dialog
is shown.

---

## Background renderers

`TiledBackgroundRenderer` is a shared utility that tiles a source image across the panel area
with optional darkness overlay and saturation boost. Game extensions use it to declare per-style
background renderers via their `Game.backgroundRendererFactory`.

The background image is loaded from the game extension's own JAR (e.g.
`/assets/games/minecraft_java/style/v1_1/background.png`), not from this extension.

---

## Dynamic game registration

`MicrosoftAccountProvider` supports dynamic game registration via `addGame(Game)`. Game
extensions call this method during their `Accounts.onReady` callback to associate their game
with this provider. The ordering is guaranteed by `requiredExtensions` in `manifest.yml` ---
this extension's callback fires first, registering the provider, and game extension callbacks
fire after, adding their games.

---

## Manifest

`manifest.yml` is the file users paste into the Extensions panel to install this extension.
All runtime dependencies are declared here --- the extension JAR is thin (extension classes only).

---

## Test mode

Set `-Dlauncher.microsoft.test-mode=true` to bypass all OAuth. A fake account is created
immediately with the configured username and UUID:

```
-Dlauncher.microsoft.test-mode=true
-Dlauncher.microsoft.test-username=Steve    (default: TestPlayer)
-Dlauncher.microsoft.test-uuid=...          (default: 00000000-0000-0000-0000-000000000001)
```