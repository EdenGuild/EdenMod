package tel.eden.mod.update;

/**
 * A newer EdenMod release: its version, the jar download URL and the release page. The Minecraft version it is built
 * for is part of the version ({@code 1.7.0+26.4}), see {@link EdenVersion}.
 */
public record UpdateInfo(String version, String jarUrl, String pageUrl) {
	/** The Minecraft version this release is built for, e.g. {@code "26.4"}. */
	public String minecraft() {
		return EdenVersion.parse(version).map(EdenVersion::minecraft).orElse("?");
	}

	/** Whether this release can be installed on the given Minecraft version, see {@link EdenVersion#runsOn}. */
	public boolean installableOn(String runningMinecraft) {
		return EdenVersion.parse(version).filter(v -> v.runsOn(runningMinecraft)).isPresent();
	}

	/** A short status for the title and menu screens. */
	public String statusText(String runningMinecraft) {
		return installableOn(runningMinecraft) ? "Update Available: " + version : version + " is out for Minecraft " + minecraft();
	}
}
