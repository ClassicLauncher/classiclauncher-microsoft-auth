package net.classiclauncher.extension.microsoftauth;

import java.util.UUID;

import dev.utano.ymlite.config.YmlConfig;
import net.raphimc.minecraftauth.java.JavaAuthManager;
import net.raphimc.minecraftauth.java.model.MinecraftToken;
import net.raphimc.minecraftauth.msa.model.MsaToken;
import top.wavelength.betterreflection.BetterReflectionClass;

/**
 * Represents a Microsoft / Minecraft account backed by a {@link JavaAuthManager} for full token lifecycle management.
 *
 * <h3>Persistence model</h3>
 * <table>
 * <tr>
 * <td><b>minecraftUsername / uuid</b></td>
 * <td>Persisted to disk (non-secrets)</td>
 * </tr>
 * <tr>
 * <td><b>javaAuthStateJson</b></td>
 * <td>Serialised {@link JavaAuthManager} state (includes refresh token) — persisted as the {@code auth-state} YAML
 * field.</td>
 * </tr>
 * <tr>
 * <td><b>javaAuthManager</b></td>
 * <td>In-memory only — never serialised directly; serialised on save via {@link JavaAuthManager#toJson}.</td>
 * </tr>
 * </table>
 *
 * <h3>Lifecycle</h3>
 * <ol>
 * <li><b>First login</b>: {@link MicrosoftAuthService#startDeviceCodeAuth} builds a {@link JavaAuthManager}, creates a
 * {@link MicrosoftAccount}, and calls {@link #setJavaAuthManager}.</li>
 * <li><b>Launcher restart</b>: {@link #fromConfig} restores the account; the {@code auth-state} JSON is kept in
 * {@link #javaAuthStateJson} until {@link MicrosoftAuthService#ensureAccessToken} rebuilds the manager lazily.</li>
 * <li><b>Token refresh</b>: {@link MicrosoftAuthService#refreshAccount} calls {@link #setJavaAuthManager} and the
 * caller persists via the save callback.</li>
 * </ol>
 */
public class MicrosoftAccount extends MinecraftAccount {

	/**
	 * Type identifier matching {@link MicrosoftAccountType#MICROSOFT}.
	 */
	public static final String TYPE_ID = MicrosoftAccountType.MICROSOFT;

	private volatile String minecraftUuid;
	private volatile String minecraftUsername;

	/**
	 * Serialised {@link JavaAuthManager} state (JSON string). Loaded from the {@code auth-state} YAML field on startup.
	 * Cleared when a live manager is set via {@link #setJavaAuthManager}. Re-populated on save if the manager has been
	 * serialised.
	 */
	private volatile String javaAuthStateJson;

	/**
	 * Live, in-memory auth manager. {@code null} after a launcher restart until {@link MicrosoftAuthService} rebuilds
	 * it from {@link #javaAuthStateJson} or a new login. Never serialised directly — see {@link #saveData(YmlConfig)}.
	 */
	private volatile JavaAuthManager javaAuthManager;

	private MicrosoftAccount(String id, String minecraftUuid, String minecraftUsername, String javaAuthStateJson) {
		super(id, minecraftUsername != null ? minecraftUsername : ""); // calls MinecraftAccount(id, displayName)
		this.minecraftUuid = minecraftUuid != null ? minecraftUuid : "";
		this.minecraftUsername = minecraftUsername != null ? minecraftUsername : "";
		this.javaAuthStateJson = javaAuthStateJson;
		this.javaAuthManager = null;
	}

	// ── Factory methods ───────────────────────────────────────────────────────

	/**
	 * Creates a brand-new account shell before the first successful authentication. The caller must subsequently call
	 * {@link #setJavaAuthManager} to attach the manager.
	 *
	 * @param uuid
	 *            Minecraft UUID (may be empty string; updated after auth)
	 * @param username
	 *            Minecraft username (may be empty string; updated after auth)
	 */
	static MicrosoftAccount createNew(String uuid, String username) {
		return new MicrosoftAccount(generateId(), uuid != null ? uuid : "", username != null ? username : "", null);
	}

	/**
	 * Reconstructs an account from its persisted YAML config.
	 *
	 * <p>
	 * The {@link JavaAuthManager} is NOT instantiated here — it requires an {@code HttpClient} and is built lazily by
	 * {@link MicrosoftAuthService}.
	 *
	 * @param id
	 *            account UUID (file name without extension)
	 * @param config
	 *            the loaded YAML config for this account
	 */
	public static MicrosoftAccount fromConfig(String id, YmlConfig config) {
		String username = config.getString("username", config.getString("display-name", "Player"));
		String uuid = config.getString("uuid", "");
		String authStateJson = config.getString("auth-state", null);
		return new MicrosoftAccount(id, uuid, username, authStateJson);
	}

	// ── Account contract ──────────────────────────────────────────────────────

	@Override
	public String getType() {
		return TYPE_ID;
	}

	/**
	 * Persists identity fields and the current auth state.
	 *
	 * <p>
	 * If a live {@link JavaAuthManager} is set, it is serialised to JSON and saved as {@code auth-state}. Otherwise,
	 * the previously loaded {@link #javaAuthStateJson} is preserved unchanged.
	 */
	@Override
	protected void saveData(YmlConfig config) {
		config.set("display-name", minecraftUsername);
		config.set("username", minecraftUsername);
		config.set("uuid", minecraftUuid);

		JavaAuthManager mgr = javaAuthManager;
		if (mgr != null) {
			try {
				com.google.gson.JsonObject json = JavaAuthManager.toJson(mgr);
				config.set("auth-state", json.toString());
			} catch (Exception e) {
				System.err.println("[MicrosoftAccount] Failed to serialise JavaAuthManager: " + e.getMessage());
				// Fall back to whatever state JSON we had before
				if (javaAuthStateJson != null && !javaAuthStateJson.isEmpty()) {
					config.set("auth-state", javaAuthStateJson);
				}
			}
		} else if (javaAuthStateJson != null && !javaAuthStateJson.isEmpty()) {
			config.set("auth-state", javaAuthStateJson);
		}

		config.save();
	}

	// ── JavaAuthManager attachment ────────────────────────────────────────────

	/**
	 * Attaches a live {@link JavaAuthManager} to this account and clears the stored JSON (it will be re-serialised on
	 * the next {@link #saveData} call).
	 *
	 * <p>
	 * Also updates the in-memory identity fields from the manager's cached profile and token, if available.
	 *
	 * @param manager
	 *            the fully authenticated manager; must not be {@code null}
	 */
	public void setJavaAuthManager(JavaAuthManager manager) {
		if (manager == null) throw new IllegalArgumentException("manager must not be null");
		this.javaAuthManager = manager;
		this.javaAuthStateJson = null; // will be re-written on save

		// Eagerly update identity from the manager's cached Minecraft profile
		try {
			net.raphimc.minecraftauth.java.model.MinecraftProfile profile = manager.getMinecraftProfile().getCached();
			if (profile != null) {
				UUID profileId = profile.getId();
				String profileName = profile.getName();
				if (profileId != null) {
					this.minecraftUuid = profileId.toString();
				}
				if (profileName != null && !profileName.isEmpty()) {
					this.minecraftUsername = profileName;
				}
			}
		} catch (Exception ignored) {
			// Profile may not be cached yet — identity will be updated by the caller
		}
	}

	/**
	 * Returns the live in-memory {@link JavaAuthManager}, or {@code null} if not yet instantiated (e.g. immediately
	 * after a launcher restart).
	 */
	public JavaAuthManager getJavaAuthManager() {
		return javaAuthManager;
	}

	/**
	 * Returns the stored serialised auth-state JSON, or {@code null} if none is present (new accounts before the first
	 * save, or after {@link #setJavaAuthManager} clears it).
	 */
	public String getJavaAuthStateJson() {
		return javaAuthStateJson;
	}

	// ── Token validity checks ─────────────────────────────────────────────────

	/**
	 * Returns {@code true} if the in-memory {@link JavaAuthManager} has a cached, non-expired Minecraft access token.
	 * Applies a 60-second safety margin.
	 */
	public boolean hasValidAccessToken() {
		JavaAuthManager mgr = javaAuthManager;
		if (mgr == null) return false;
		try {
			MinecraftToken token = mgr.getMinecraftToken().getCached();
			if (token == null) return false;
			// isExpired() is true when null OR past expiry; we want NOT expired
			return !token.isExpired() && System.currentTimeMillis() < token.getExpireTimeMs() - 60_000L;
		} catch (Exception e) {
			return false;
		}
	}

	/**
	 * Returns {@code true} if there is reason to believe a refresh token is available and not expired.
	 *
	 * <ul>
	 * <li>If the manager is live and has a cached MSA token with a non-null, non-expired refresh token, returns
	 * {@code true}.</li>
	 * <li>If no live manager is present but {@link #javaAuthStateJson} is non-empty, returns {@code true} (the refresh
	 * token may be embedded in the JSON).</li>
	 * <li>Otherwise {@code false}.</li>
	 * </ul>
	 */
	public boolean hasValidRefreshToken() {
		JavaAuthManager mgr = javaAuthManager;
		if (mgr != null) {
			try {
				MsaToken msaToken = mgr.getMsaToken().getCached();
				if (msaToken != null && msaToken.getRefreshToken() != null && !msaToken.getRefreshToken().isEmpty()) {
					// Refresh tokens have their own expiry tracking; if MSA token is not expired,
					// the associated refresh token should still be valid
					return !msaToken.isExpired();
				}
			} catch (Exception ignored) {
				// Fall through
			}
		}
		// No live manager — fall back to JSON presence heuristic
		String json = javaAuthStateJson;
		return json != null && !json.isEmpty();
	}

	/**
	 * Returns the raw Minecraft access token (no {@code "Bearer "} prefix), or an empty string if no valid cached token
	 * is available.
	 *
	 * <p>
	 * This overrides the abstract method declared in {@link MinecraftAccount} and is the value passed directly to
	 * {@code --accessToken} in the game launch command.
	 */
	@Override
	public String getMinecraftAccessToken() {
		JavaAuthManager mgr = javaAuthManager;
		if (mgr == null) return "";
		try {
			MinecraftToken token = mgr.getMinecraftToken().getCached();
			if (token == null || token.isExpired()) return "";
			String header = token.getAuthorizationHeader();
			if (header != null && header.startsWith("Bearer ")) {
				return header.substring(7);
			}
			return header != null ? header : "";
		} catch (Exception e) {
			return "";
		}
	}

	/**
	 * Ensures a valid Minecraft access token is available, refreshing via {@link MicrosoftAuthService} if the current
	 * token is absent or expired. Blocks on a {@link java.util.concurrent.CountDownLatch} until the refresh completes.
	 *
	 * @return a valid access token string
	 * @throws Exception
	 *             if the refresh fails
	 */
	@Override
	public String ensureAccessToken() throws Exception {
		if (hasValidAccessToken()) {
			return getMinecraftAccessToken();
		}

		java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.atomic.AtomicReference<String> tokenRef = new java.util.concurrent.atomic.AtomicReference<>(
				"");
		java.util.concurrent.atomic.AtomicReference<String> errorRef = new java.util.concurrent.atomic.AtomicReference<>(
				null);

		MicrosoftAuthService.ensureAccessToken(this, refreshed -> {
			tokenRef.set(refreshed.getMinecraftAccessToken());
			latch.countDown();
		}, error -> {
			errorRef.set(error);
			latch.countDown();
		}, refreshed -> net.classiclauncher.launcher.settings.Settings.getInstance().getAccounts().save(refreshed));

		latch.await();

		if (errorRef.get() != null) {
			throw new java.io.IOException("Failed to obtain access token: " + errorRef.get());
		}
		return tokenRef.get();
	}

	// ── MinecraftAccount abstract method implementations ──────────────────────

	/**
	 * {@inheritDoc} Returns the Minecraft player username.
	 */
	@Override
	public String getMinecraftUsername() {
		return minecraftUsername;
	}

	/**
	 * {@inheritDoc} Returns the Minecraft player UUID without dashes (32 hex characters).
	 */
	@Override
	public String getMinecraftUUID() {
		return minecraftUuid != null ? minecraftUuid.replace("-", "") : "";
	}

	// ── Identity mutators (package-private) ───────────────────────────────────

	/**
	 * Updates the Minecraft identity fields in place. Called by {@link MicrosoftAuthService} after a successful auth or
	 * refresh.
	 *
	 * @param uuid
	 *            Minecraft UUID string; ignored if {@code null} or empty
	 * @param username
	 *            Minecraft username; ignored if {@code null} or empty
	 */
	void applyIdentity(String uuid, String username) {
		if (uuid != null && !uuid.isEmpty()) this.minecraftUuid = uuid;
		if (username != null && !username.isEmpty()) this.minecraftUsername = username;
	}

	// ── Getters ───────────────────────────────────────────────────────────────

	/**
	 * Minecraft player UUID string (8-4-4-4-12 format, or empty if not yet known). Kept for backwards compatibility —
	 * use {@link #getMinecraftUUID()} for launch use.
	 */
	public String getMinecraftUuid() {
		return minecraftUuid;
	}

	@Override
	public String getDisplayName() {
		return minecraftUsername != null && !minecraftUsername.isEmpty() ? minecraftUsername : super.getDisplayName();
	}

	public static BetterReflectionClass<MicrosoftAccount> CLASS = new BetterReflectionClass<>(MicrosoftAccount.class);

}
