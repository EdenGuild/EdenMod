package tel.eden.mod.update;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Switches fixed when the jar is built, from {@code edenmod-build.properties} (written by {@code processResources}). Every one
 * is off when the file is missing, as in tests and IDE runs, and CI refuses to build with any of them on, so a released jar
 * never has one.
 */
final class BuildFlags {
	private static final Properties PROPERTIES = load();

	private BuildFlags() {
	}

	/** The update check also considers alpha, beta and rc releases ({@code -PofferPrereleaseUpdates=true}, local builds only). */
	static boolean offerPrereleaseUpdates() {
		return Boolean.parseBoolean(PROPERTIES.getProperty("offerPrereleaseUpdates", "false"));
	}

	private static Properties load() {
		Properties properties = new Properties();
		try (InputStream in = BuildFlags.class.getResourceAsStream("/edenmod-build.properties")) {
			if (in != null) {
				properties.load(in);
			}
		} catch (IOException e) {
			// Unreadable counts as absent: every flag stays off.
		}
		return properties;
	}
}
