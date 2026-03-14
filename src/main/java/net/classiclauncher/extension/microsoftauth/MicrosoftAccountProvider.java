package net.classiclauncher.extension.microsoftauth;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import javax.swing.*;

import dev.utano.ymlite.config.YmlConfig;
import net.classiclauncher.launcher.account.Account;
import net.classiclauncher.launcher.account.AccountProvider;
import net.classiclauncher.launcher.account.Accounts;
import net.classiclauncher.launcher.account.AuthMethod;
import net.classiclauncher.launcher.game.Game;
import net.classiclauncher.launcher.settings.Settings;
import net.raphimc.minecraftauth.msa.model.MsaDeviceCode;
import top.wavelength.betterreflection.BetterReflectionClass;

/**
 * Full Microsoft OAuth 2.0 account provider for Minecraft.
 *
 * <p>
 * This provider replaces the built-in stub {@code MicrosoftAccountProvider} in the Launcher core. Because
 * {@link Accounts#registerProvider} replaces by type ID, registering this provider automatically removes the stub.
 *
 * <h3>Sign-in flow</h3>
 * <p>
 * Uses the Azure AD Device Authorization Grant (RFC 8628). A {@link DeviceCodeDialog} is shown with a short code and
 * the {@code microsoft.com/devicelogin} URL; the user enters the code in any browser. No redirect server or browser
 * popup is needed.
 *
 * <h3>Test mode</h3> Set {@code -Dlauncher.microsoft.test-mode=true} to bypass all OAuth.
 * <ul>
 * <li>{@code -Dlauncher.microsoft.test-username=YourName} (default: {@code TestPlayer})</li>
 * <li>{@code -Dlauncher.microsoft.test-uuid=...} (default: a fixed dummy UUID)</li>
 * </ul>
 *
 * <h3>Games</h3> Games are registered dynamically via {@link #addGame(Game)}. Game extensions (e.g.
 * classiclauncher-minecraft-java) call this method during their bootstrap to associate their game with this provider.
 */
public class MicrosoftAccountProvider extends AccountProvider {

	private static final boolean TEST_MODE = Boolean.getBoolean("launcher.microsoft.test-mode");
	private static final String TEST_USERNAME = System.getProperty("launcher.microsoft.test-username", "TestPlayer");
	private static final String TEST_UUID = System.getProperty("launcher.microsoft.test-uuid",
			"00000000-0000-0000-0000-000000000001");

	private final List<Game> games = new ArrayList<>();

	public MicrosoftAccountProvider() {
	}

	@Override
	public String getTypeId() {
		return MicrosoftAccountType.MICROSOFT;
	}

	@Override
	public String getDisplayName() {
		return "Microsoft";
	}

	@Override
	public String getIconResourcePath() {
		return "/icons/microsoft.svg";
	}

	@Override
	public boolean requiresPassword() {
		return false;
	}

	@Override
	public AuthMethod getAuthMethod() {
		return AuthMethod.BROWSER;
	}

	@Override
	public String getCallbackUri() {
		return MicrosoftAuthService.REDIRECT_URI;
	}

	/**
	 * Adds a game to this provider's supported game list. Called by game extensions during their bootstrap to register
	 * their game with this provider (e.g. classiclauncher-minecraft-java adds MinecraftJava.GAME).
	 *
	 * @param game
	 *            the game descriptor to add
	 */
	public void addGame(Game game) {
		if (game == null) throw new IllegalArgumentException("game must not be null");
		games.add(game);
	}

	/**
	 * Returns the games this provider supports authentication for. Games are registered dynamically via
	 * {@link #addGame(Game)}.
	 */
	@Override
	public List<Game> getGames() {
		return Collections.unmodifiableList(games);
	}

	@Override
	public String getUpdateNotesUrl() {
		return null;
	}

	/**
	 * Silently refreshes the account's tokens and identity (username, UUID) in the background.
	 *
	 * <p>
	 * Called at launcher startup and on account switch so the displayed username is always current. If the refresh
	 * fails (e.g. expired refresh token on the title-ID path), the error is reported via {@code onError} and the caller
	 * continues with the cached username — no dialog is shown for this non-fatal background operation.
	 */
	@Override
	public void refreshIdentityAsync(Account account, Consumer<Account> onUpdated, Consumer<String> onError) {
		if (!(account instanceof MicrosoftAccount)) {
			onUpdated.accept(account);
			return;
		}
		MicrosoftAuthService.refreshAccount((MicrosoftAccount) account, refreshed -> {
			Settings.getInstance().getAccounts().save(refreshed);
			onUpdated.accept(refreshed);
		}, onError);
	}

	/**
	 * Not supported — Microsoft accounts authenticate via OAuth flows.
	 *
	 * @throws UnsupportedOperationException
	 *             always
	 */
	@Override
	public Account createFromForm(String username, char[] password) {
		throw new UnsupportedOperationException("Microsoft accounts authenticate via OAuth — use startBrowserAuth().");
	}

	/**
	 * Initiates Microsoft sign-in:
	 * <ul>
	 * <li>Test mode → returns a fake account immediately (no OAuth).</li>
	 * <li>Otherwise → Azure AD device code flow via {@link MicrosoftAuthService#startDeviceCodeAuth} with a
	 * {@link DeviceCodeDialog}.</li>
	 * </ul>
	 */
	@Override
	public void startBrowserAuth(Consumer<Account> onComplete, Consumer<String> onError) {
		if (TEST_MODE) {
			System.out.println("[MicrosoftAccountProvider] TEST MODE — bypassing OAuth. " + "username=" + TEST_USERNAME
					+ " uuid=" + TEST_UUID);
			onComplete.accept(MicrosoftAuthService.createTestAccount(TEST_USERNAME, TEST_UUID));
			return;
		}

		startDeviceCodeSignIn(onComplete, onError);
	}

	/**
	 * Deserializes a {@link MicrosoftAccount} from its persisted YAML config.
	 *
	 * <p>
	 * The {@link net.raphimc.minecraftauth.java.JavaAuthManager} is not restored here — it is rebuilt lazily by
	 * {@link MicrosoftAuthService#ensureAccessToken} before launch.
	 */
	@Override
	public Account fromConfig(String id, YmlConfig config) {
		return MicrosoftAccount.fromConfig(id, config);
	}

	// ── Device code flow ──────────────────────────────────────────────────────

	/**
	 * Starts the Azure AD device code sign-in. Shows a {@link DeviceCodeDialog} on the EDT, polls in the background,
	 * and auto-closes the dialog on success or error.
	 */
	private void startDeviceCodeSignIn(Consumer<Account> onComplete, Consumer<String> onError) {
		AtomicReference<DeviceCodeDialog> dialogRef = new AtomicReference<>();
		AtomicReference<MicrosoftAuthService.DeviceCodeHandle> handleRef = new AtomicReference<>();

		// The cancel action is a lambda — by the time the user can click Cancel, handleRef is
		// populated (the device code request involves a network round-trip taking >> 1 ms).
		Runnable cancelAction = () -> {
			MicrosoftAuthService.DeviceCodeHandle h = handleRef.get();
			if (h != null) h.cancel();
		};

		MicrosoftAuthService.DeviceCodeHandle handle = MicrosoftAuthService
				.startDeviceCodeAuth((MsaDeviceCode deviceCode) -> SwingUtilities.invokeLater(() -> {
					DeviceCodeDialog dialog = new DeviceCodeDialog(deviceCode, cancelAction);
					dialogRef.set(dialog);
					dialog.setVisible(true);
				}), account -> {
					SwingUtilities.invokeLater(() -> {
						DeviceCodeDialog d = dialogRef.get();
						if (d != null) d.dispose();
					});
					onComplete.accept(account);
				}, errorMsg -> {
					SwingUtilities.invokeLater(() -> {
						DeviceCodeDialog d = dialogRef.get();
						if (d != null) d.dispose();
					});
					onError.accept(errorMsg);
				});

		handleRef.set(handle);
	}

	public static BetterReflectionClass<MicrosoftAccountProvider> CLASS = new BetterReflectionClass<>(
			MicrosoftAccountProvider.class);

}
