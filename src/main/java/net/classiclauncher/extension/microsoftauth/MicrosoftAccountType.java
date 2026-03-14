package net.classiclauncher.extension.microsoftauth;

import net.classiclauncher.launcher.account.AccountType;

/**
 * Account type identifier for Microsoft / Minecraft accounts.
 *
 * <p>
 * The constant is registered with {@link AccountType} during extension bootstrap ({@link MicrosoftExtension#onLoad}) so
 * that introspection tools and downstream code can resolve the associated {@link MicrosoftAccount} and
 * {@link MicrosoftAccountProvider} {@code BetterReflectionClass} objects from the registry.
 */
public final class MicrosoftAccountType {

	/**
	 * Stable, uppercase type ID stored in account YAML files.
	 */
	public static final String MICROSOFT = "MICROSOFT";

	private MicrosoftAccountType() {
	}

}
