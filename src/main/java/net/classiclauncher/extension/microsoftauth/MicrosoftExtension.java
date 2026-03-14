package net.classiclauncher.extension.microsoftauth;

import net.classiclauncher.launcher.account.AccountType;
import net.classiclauncher.launcher.account.Accounts;
import net.classiclauncher.launcher.extension.LauncherExtension;
import net.classiclauncher.launcher.settings.Settings;

/**
 * Entry point for the Microsoft Account Extension.
 *
 * <h3>What this extension registers</h3>
 * <ul>
 * <li>{@link MicrosoftAccountProvider} — replaces the Launcher's built-in {@code MicrosoftAccountProvider} stub with a
 * full Microsoft OAuth 2.0 device code implementation. The replacement happens automatically because
 * {@link Accounts#registerProvider} uses replace-by-typeId semantics.</li>
 * </ul>
 *
 * <h3>Why {@code Accounts.onReady} is used</h3> {@link LauncherExtension#onLoad(Settings)} fires during bootstrap,
 * before {@link Accounts#signalReady(Accounts)} is called. Using {@link Accounts#onReady} defers the registration until
 * the live {@code Accounts} instance is ready, which is safe regardless of bootstrap order — if {@code signalReady} has
 * already been called (e.g. in a test harness), the callback fires immediately on the calling thread.
 *
 * <h3>Configuration</h3> By default the extension authenticates via Minecraft's built-in title ID (no Azure
 * registration required). To use a registered Azure app, set:
 *
 * <pre>{@code -Dlauncher.microsoft.client-id=YOUR_AZURE_CLIENT_ID}</pre>
 * <p>
 * See {@link MicrosoftAuthService} for the full setup instructions.
 */
public class MicrosoftExtension implements LauncherExtension {

	/**
	 * Public no-arg constructor required by {@code JarClassFinder}.
	 */
	public MicrosoftExtension() {
	}

	@Override
	public void onLoad(Settings settings) {
		System.out.println("[MicrosoftExtension] onLoad called on: " + Thread.currentThread().getName());

		// Register the MICROSOFT type in the AccountType registry for introspection tools.
		AccountType.register(MicrosoftAccountType.MICROSOFT, MicrosoftAccount.CLASS, MicrosoftAccountProvider.CLASS);
		System.out.println("[MicrosoftExtension] Registered AccountType: " + MicrosoftAccountType.MICROSOFT);

		Accounts.onReady(accounts -> {
			System.out
					.println("[MicrosoftExtension] Registering MicrosoftAccountProvider " + "(replaces built-in stub)");
			accounts.registerProvider(new MicrosoftAccountProvider());
			System.out.println(
					"[MicrosoftExtension] Provider registered. Total providers: " + accounts.getProviders().size());
		});
	}

}
