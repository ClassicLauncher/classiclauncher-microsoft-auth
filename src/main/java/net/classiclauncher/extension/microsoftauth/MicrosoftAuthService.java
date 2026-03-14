package net.classiclauncher.extension.microsoftauth;

import java.util.function.Consumer;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import dev.utano.formatter.DefaultFormatter;
import dev.utano.formatter.PlaceHolder;
import net.classiclauncher.launcher.LauncherVersion;
import net.lenni0451.commons.gson.elements.GsonObject;
import net.lenni0451.commons.httpclient.HttpClient;
import net.raphimc.minecraftauth.MinecraftAuth;
import net.raphimc.minecraftauth.java.JavaAuthManager;
import net.raphimc.minecraftauth.msa.data.MsaConstants;
import net.raphimc.minecraftauth.msa.data.MsaEnvironment;
import net.raphimc.minecraftauth.msa.model.MsaApplicationConfig;
import net.raphimc.minecraftauth.msa.model.MsaDeviceCode;
import net.raphimc.minecraftauth.msa.service.impl.DeviceCodeMsaAuthService;
import net.raphimc.minecraftauth.msa.service.util.MsaAuthServiceSupplier;

/**
 * Orchestrates the full Microsoft → Xbox Live → Minecraft authentication chain using the {@code MinecraftAuth} library.
 *
 * <p>
 * Provides:
 * <ul>
 * <li>{@link #startDeviceCodeAuth} — OAuth 2.0 Device Authorization Grant (RFC 8628)</li>
 * <li>{@link #refreshAccount} — silent re-auth from serialised {@link JavaAuthManager} state</li>
 * <li>{@link #ensureAccessToken} — refresh only when the access token is absent/expired</li>
 * </ul>
 *
 * <h3>Configuration</h3>
 * <ul>
 * <li>Set {@link #USE_AZURE_APP} to {@code true} to use the registered Azure AD app with guaranteed
 * {@code offline_access} refresh tokens.</li>
 * <li>Set {@link #USE_AZURE_APP} to {@code false} (default) to use the built-in Minecraft title client ID — no Azure
 * app registration required.</li>
 * <li>Override IDs at runtime via {@code -Dlauncher.microsoft.client-id} and
 * {@code -Dlauncher.microsoft.tenant-id}.</li>
 * </ul>
 */
public final class MicrosoftAuthService {

	/**
	 * When {@code false} (default): uses the built-in Minecraft title client ID — no Azure app registration needed, but
	 * refresh token availability is limited to the title-auth scope lifecycle.
	 * <p>
	 * When {@code true}: uses the registered Azure AD app client ID for guaranteed {@code offline_access} refresh
	 * tokens. Requires a valid Azure app registration.
	 * <p>
	 * Toggle this constant to switch between the two modes.
	 */
	static final boolean USE_AZURE_APP = false;

	/**
	 * Registered Azure AD application (client) ID used when {@link #USE_AZURE_APP} is {@code true}.
	 */
	static final String DEFAULT_CLIENT_ID = "3dcb3cee-d436-412d-8b73-30e5360bc760";

	/**
	 * Azure AD tenant used when {@link #USE_AZURE_APP} is {@code true}. Must be {@code consumers} for apps registered
	 * as "Personal Microsoft accounts only".
	 */
	static final String DEFAULT_TENANT_ID = "consumers";

	/**
	 * Local callback server port.
	 */
	static final int CALLBACK_PORT = 32323;

	/**
	 * Local redirect URI (used by PKCE browser flows; kept for reference).
	 */
	static final String REDIRECT_URI = DefaultFormatter.format("http://localhost:{port}/callback",
			new PlaceHolder("port", CALLBACK_PORT));

	/**
	 * Resolved client ID: system property {@code launcher.microsoft.client-id} takes precedence over
	 * {@link #DEFAULT_CLIENT_ID}.
	 */
	static final String CLIENT_ID;

	/**
	 * Resolved tenant ID: system property {@code launcher.microsoft.tenant-id} takes precedence over
	 * {@link #DEFAULT_TENANT_ID}.
	 */
	static final String TENANT_ID;

	static {
		String clientProp = System.getProperty("launcher.microsoft.client-id");
		CLIENT_ID = (clientProp != null && !clientProp.isEmpty()) ? clientProp : DEFAULT_CLIENT_ID;

		String tenantProp = System.getProperty("launcher.microsoft.tenant-id");
		TENANT_ID = (tenantProp != null && !tenantProp.isEmpty()) ? tenantProp : DEFAULT_TENANT_ID;
	}

	private MicrosoftAuthService() {
	}

	// ── MSA application config builders ──────────────────────────────────────

	/**
	 * Builds the {@link MsaApplicationConfig} for Java Edition authentication.
	 *
	 * <ul>
	 * <li>{@link #USE_AZURE_APP} = {@code false} → Minecraft's built-in Java title ID with title-auth scope via the
	 * LIVE environment.</li>
	 * <li>{@link #USE_AZURE_APP} = {@code true} → registered Azure app with {@code offline_access} scope via the
	 * CONSUMERS environment.</li>
	 * </ul>
	 */
	private static MsaApplicationConfig buildJavaAppConfig() {
		if (USE_AZURE_APP) {
			return new MsaApplicationConfig(CLIENT_ID, MsaConstants.SCOPE_OFFLINE_ACCESS, null, null,
					MsaEnvironment.MICROSOFT_ONLINE_CONSUMERS);
		}
		return new MsaApplicationConfig(MsaConstants.JAVA_TITLE_ID, MsaConstants.SCOPE_TITLE_AUTH);
	}

	/**
	 * Builds the {@link MsaApplicationConfig} for Bedrock Edition authentication.
	 *
	 * <ul>
	 * <li>{@link #USE_AZURE_APP} = {@code false} → Minecraft's built-in Bedrock Win32 title ID with title-auth scope
	 * via the LIVE environment.</li>
	 * <li>{@link #USE_AZURE_APP} = {@code true} → registered Azure app with {@code offline_access} scope via the
	 * CONSUMERS environment.</li>
	 * </ul>
	 */
	private static MsaApplicationConfig buildBedrockAppConfig() {
		if (USE_AZURE_APP) {
			return new MsaApplicationConfig(CLIENT_ID, MsaConstants.SCOPE_OFFLINE_ACCESS, null, null,
					MsaEnvironment.MICROSOFT_ONLINE_CONSUMERS);
		}
		return new MsaApplicationConfig(MsaConstants.BEDROCK_WIN32_TITLE_ID, MsaConstants.SCOPE_TITLE_AUTH);
	}

	// ── Public API ────────────────────────────────────────────────────────────

	/**
	 * Initiates an Azure AD Device Authorization Grant (RFC 8628) on a background thread.
	 *
	 * <p>
	 * The flow:
	 * <ol>
	 * <li>Builds an HTTP client and creates a {@link DeviceCodeMsaAuthService}.</li>
	 * <li>Requests a device code and immediately calls {@code onDeviceCode} so the UI can display the code and
	 * verification URL.</li>
	 * <li>Polls until the user completes sign-in or the returned {@link DeviceCodeHandle} is cancelled.</li>
	 * <li>On success: builds a fully authenticated {@link JavaAuthManager}, creates a {@link MicrosoftAccount}, and
	 * calls {@code onComplete}.</li>
	 * </ol>
	 *
	 * <p>
	 * All callbacks may be invoked from a background thread; update the UI via
	 * {@link javax.swing.SwingUtilities#invokeLater}.
	 *
	 * @param onDeviceCode
	 *            called once with the {@link MsaDeviceCode} to display in the UI
	 * @param onComplete
	 *            called with the authenticated {@link MicrosoftAccount} on success
	 * @param onError
	 *            called with a human-readable message on terminal failure
	 * @return a {@link DeviceCodeHandle} that can be used to cancel the flow
	 */
	public static DeviceCodeHandle startDeviceCodeAuth(final Consumer<MsaDeviceCode> onDeviceCode,
			final Consumer<MicrosoftAccount> onComplete, final Consumer<String> onError) {

		DeviceCodeHandle handle = new DeviceCodeHandle();

		Thread thread = new Thread(() -> {
			try {
				HttpClient httpClient = createHttpClient();
				MsaApplicationConfig appConfig = buildJavaAppConfig();

				if (handle.isCancelled()) return;

				// MsaAuthServiceSupplier: (HttpClient, MsaApplicationConfig) -> MsaAuthService
				// The supplier is called by JavaAuthManager.Builder.login() with the same
				// httpClient and appConfig, creating our DeviceCodeMsaAuthService on demand.
				final MsaApplicationConfig finalAppConfig = appConfig;
				MsaAuthServiceSupplier supplier = (http, cfg) -> new DeviceCodeMsaAuthService(http, cfg,
						onDeviceCode::accept);

				JavaAuthManager authManager = JavaAuthManager.create(httpClient).msaApplicationConfig(finalAppConfig)
						.login(supplier);

				if (handle.isCancelled()) return;

				// Force-fetch the Minecraft profile so the username and UUID are available.
				// getCached() returns null here — login() fetches the token chain but not the profile.
				authManager.getMinecraftToken().getUpToDate();
				authManager.getMinecraftProfile().getUpToDate();

				if (handle.isCancelled()) return;

				// Extract identity from the now-populated profile
				String uuid = "";
				String username = "";
				try {
					net.raphimc.minecraftauth.java.model.MinecraftProfile profile = authManager.getMinecraftProfile()
							.getCached();
					if (profile != null) {
						if (profile.getId() != null) uuid = profile.getId().toString();
						if (profile.getName() != null) username = profile.getName();
					}
				} catch (Exception ignored) {
					// Best-effort; identity will be empty if the profile API is unavailable
				}

				MicrosoftAccount account = MicrosoftAccount.createNew(uuid, username);
				account.setJavaAuthManager(authManager);

				onComplete.accept(account);

			} catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
				// Cancellation via interrupt — exit silently
			} catch (Exception e) {
				if (!handle.isCancelled()) {
					onError.accept(toUserMessage(e));
				}
			}
		}, "microsoft-device-auth");

		thread.setDaemon(true);
		handle.setThread(thread);
		thread.start();

		return handle;
	}

	/**
	 * Silently refreshes a {@link MicrosoftAccount} on a background thread by restoring its {@link JavaAuthManager}
	 * from persisted JSON state and triggering an up-to-date fetch of the Minecraft token and profile.
	 *
	 * <p>
	 * Calls exactly one of {@code onComplete} or {@code onError} when done.
	 *
	 * @param account
	 *            account to refresh (must have either a live manager or serialised JSON)
	 * @param onComplete
	 *            called with the updated account on success
	 * @param onError
	 *            called with a human-readable message on failure
	 */
	public static void refreshAccount(final MicrosoftAccount account, final Consumer<MicrosoftAccount> onComplete,
			final Consumer<String> onError) {
		Thread thread = new Thread(() -> {
			try {
				HttpClient httpClient = createHttpClient();
				JavaAuthManager authManager = account.getJavaAuthManager();

				if (authManager == null) {
					// Restore from serialised JSON
					String stateJson = account.getJavaAuthStateJson();
					if (stateJson == null || stateJson.isEmpty()) {
						onError.accept("Cannot refresh account '" + account.getDisplayName()
								+ "': no authentication state found. Please sign in again.");
						return;
					}
					JsonObject json = new JsonParser().parse(stateJson).getAsJsonObject();
					authManager = JavaAuthManager.fromJson(httpClient, new GsonObject(json));
					account.setJavaAuthManager(authManager);
				}

				// Trigger an up-to-date fetch — this will refresh all expired tokens
				authManager.getMinecraftToken().getUpToDate();
				authManager.getMinecraftProfile().getUpToDate();

				// Sync identity fields from the refreshed profile
				try {
					net.raphimc.minecraftauth.java.model.MinecraftProfile profile = authManager.getMinecraftProfile()
							.getCached();
					if (profile != null) {
						String uuid = profile.getId() != null ? profile.getId().toString() : null;
						String username = profile.getName();
						account.applyIdentity(uuid, username);
					}
				} catch (Exception ignored) {
					// Profile update is best-effort; identity from earlier login is retained
				}

				onComplete.accept(account);

			} catch (Exception e) {
				onError.accept(toUserMessage(e));
			}
		}, "microsoft-refresh");

		thread.setDaemon(true);
		thread.start();
	}

	/**
	 * Ensures {@code account} has a valid in-memory Minecraft access token before game launch.
	 *
	 * <ul>
	 * <li>Token still valid → {@code onReady} called immediately on the calling thread.</li>
	 * <li>Token absent/expired with valid refresh state → {@link #refreshAccount} on a background thread;
	 * {@code onReady} receives the updated account.</li>
	 * <li>Neither usable → {@code onError} asking the user to sign in again.</li>
	 * </ul>
	 *
	 * @param account
	 *            account to check / refresh
	 * @param onReady
	 *            called with the account when a valid access token is available
	 * @param onError
	 *            called with a human-readable message when re-authentication is needed
	 * @param saveCallback
	 *            called after a successful refresh to persist the new state; may be {@code null} to skip persistence
	 */
	public static void ensureAccessToken(final MicrosoftAccount account, final Consumer<MicrosoftAccount> onReady,
			final Consumer<String> onError, final Consumer<MicrosoftAccount> saveCallback) {
		if (account.hasValidAccessToken()) {
			onReady.accept(account);
			return;
		}

		if (account.hasValidRefreshToken()
				|| (account.getJavaAuthStateJson() != null && !account.getJavaAuthStateJson().isEmpty())) {
			refreshAccount(account, refreshed -> {
				if (saveCallback != null) saveCallback.accept(refreshed);
				onReady.accept(refreshed);
			}, onError);
			return;
		}

		onError.accept("Your Microsoft session has expired. Please sign in again.");
	}

	// ── Test mode ─────────────────────────────────────────────────────────────

	/**
	 * Creates a fake {@link MicrosoftAccount} for development/testing without OAuth. Called by
	 * {@link MicrosoftAccountProvider} when {@code -Dlauncher.microsoft.test-mode=true} is set. Never use in
	 * production.
	 */
	static MicrosoftAccount createTestAccount(String minecraftUsername, String minecraftUuid) {
		return MicrosoftAccount.createNew(minecraftUuid, minecraftUsername);
	}

	// ── Private helpers ───────────────────────────────────────────────────────

	/**
	 * Creates a pre-configured {@link HttpClient} with the launcher's User-Agent header.
	 */
	private static HttpClient createHttpClient() {
		return MinecraftAuth.createHttpClient("ClassicLauncher/" + LauncherVersion.VERSION);
	}

	/**
	 * Maps an exception to a user-friendly error message.
	 */
	private static String toUserMessage(Exception e) {
		String msg = e.getMessage();
		return (msg != null && !msg.isEmpty()) ? msg : "Authentication failed: " + e.getClass().getSimpleName();
	}

	// ── Device code cancellation handle ──────────────────────────────────────

	/**
	 * Opaque handle returned by {@link #startDeviceCodeAuth} to cancel the polling loop.
	 *
	 * <p>
	 * {@link #cancel()} is idempotent and thread-safe; after cancellation the background thread is interrupted and
	 * exits silently without invoking any callbacks.
	 */
	public static final class DeviceCodeHandle {

		private volatile boolean cancelled = false;
		private volatile Thread thread = null;

		DeviceCodeHandle() {
		}

		/**
		 * Cancels the device code flow. The background thread is interrupted so that blocking
		 * {@link DeviceCodeMsaAuthService#acquireToken()} calls unblock promptly. Safe to call from any thread,
		 * including the EDT.
		 */
		public void cancel() {
			cancelled = true;
			Thread t = thread;
			if (t != null) t.interrupt();
		}

		boolean isCancelled() {
			return cancelled;
		}

		/**
		 * Called once by {@link #startDeviceCodeAuth} after starting the daemon thread.
		 */
		void setThread(Thread t) {
			this.thread = t;
		}

	}

}
