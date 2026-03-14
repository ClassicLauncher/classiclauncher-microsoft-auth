package net.classiclauncher.extension.microsoftauth;

import net.classiclauncher.launcher.account.Account;

/**
 * Abstract base for any account that can authenticate to Minecraft.
 *
 * <p>
 * Implementations include {@link MicrosoftAccount} (OAuth) and any future providers (e.g. offline accounts, third-party
 * authenticators). Launch strategies cast the account to this type and use these methods to populate the launch
 * command.
 */
public abstract class MinecraftAccount extends Account {

	protected MinecraftAccount(String id, String displayName) {
		super(id, displayName);
	}

	/**
	 * Returns the Minecraft player username (e.g. {@code "Notch"}).
	 */
	public abstract String getMinecraftUsername();

	/**
	 * Returns the Minecraft player UUID without dashes (32 hex characters). Example:
	 * {@code "069a79f444e94726a5befca90e38aaf5"}
	 */
	public abstract String getMinecraftUUID();

	/**
	 * Returns the raw Minecraft access token (no {@code "Bearer "} prefix). This is the value passed directly to
	 * {@code --accessToken} in the game command.
	 */
	public abstract String getMinecraftAccessToken();

	/**
	 * Ensures a valid access token is available, refreshing if necessary. Blocks until the token is ready.
	 *
	 * <p>
	 * The default implementation returns {@link #getMinecraftAccessToken()} directly. Subclasses that support token
	 * refresh (e.g. {@link MicrosoftAccount}) should override this to perform the refresh before returning.
	 *
	 * @return a valid access token string, or empty string if unavailable
	 * @throws Exception
	 *             if the refresh fails irrecoverably
	 */
	public String ensureAccessToken() throws Exception {
		String token = getMinecraftAccessToken();
		return token != null ? token : "";
	}

	/**
	 * Returns the user type string passed to {@code --userType}. Microsoft accounts return {@code "msa"}; offline
	 * accounts return {@code "offline"}.
	 */
	public String getUserType() {
		return "msa";
	}

	/**
	 * Returns the Xbox UID for Xbox Live authentication. Returns an empty string if not applicable.
	 */
	public String getXuid() {
		return "";
	}

	/**
	 * Returns the client ID for Xbox Live authentication. Returns an empty string if not applicable.
	 */
	public String getClientId() {
		return "";
	}

}
