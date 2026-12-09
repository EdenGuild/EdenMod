package tel.eden.mod.update;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one version format of every EdenMod release: the mod version, a plus sign, and the Minecraft version it is built for.
 *
 * <pre>
 *   1.7.0+26.4              1.6.9+1.21.11            a release
 *   1.7.0-beta.1+26.4       1.7.0-rc.2+26.4          a pre-release (alpha, beta or rc, then a number)
 * </pre>
 *
 * Numbers have no leading zeros and at most nine digits. The build ({@code build.gradle}) refuses any other version, and
 * the update check ignores any release that is not named like this. The pattern below must be the same text as
 * {@code VERSION_PATTERN} in {@code build.gradle}; {@code EdenVersionTest} checks it.
 *
 * <p>Ordering is semver's, with the Minecraft version left out: {@code 1.7.0+26.4} and {@code 1.7.0+1.21.11} are the same
 * mod version. A pre-release is older than its release, and alpha &lt; beta &lt; rc.
 */
public record EdenVersion(int major, int minor, int patch, Stage stage, int stageNumber, String minecraft) implements Comparable<EdenVersion> {
	/** The pre-release stages, oldest first; {@link #RELEASE} is newest. */
	public enum Stage {
		ALPHA, BETA, RC, RELEASE
	}

	static final String VERSION_PATTERN = "^(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})(-(alpha|beta|rc)\\.(0|[1-9][0-9]{0,8}))?\\+((0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})(\\.(0|[1-9][0-9]{0,8}))?)$";
	private static final Pattern STANDARD = Pattern.compile(VERSION_PATTERN);

	/** The parsed version, or empty if {@code text} is not in the standard format. */
	public static Optional<EdenVersion> parse(String text) {
		if (text == null) {
			return Optional.empty();
		}
		Matcher m = STANDARD.matcher(text);
		if (!m.matches()) {
			return Optional.empty();
		}
		Stage stage = m.group(5) == null ? Stage.RELEASE : Stage.valueOf(m.group(5).toUpperCase(java.util.Locale.ROOT));
		int stageNumber = m.group(6) == null ? 0 : Integer.parseInt(m.group(6));
		return Optional.of(new EdenVersion(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), stage, stageNumber, m.group(7)));
	}

	public boolean isPreRelease() {
		return stage != Stage.RELEASE;
	}

	/** The version without the Minecraft part, as written in {@code mod_version}: {@code 1.7.0} or {@code 1.7.0-beta.1}. */
	public String modVersion() {
		return major + "." + minor + "." + patch + (isPreRelease() ? "-" + stage.name().toLowerCase(java.util.Locale.ROOT) + "." + stageNumber : "");
	}

	/** The first Minecraft version numbered by year ({@code 26.x}); its third number is a hotfix, not a content update. */
	private static final int YEAR_VERSIONING_START = 26;

	/**
	 * Whether a game running Minecraft {@code running} can load this build. A pre-release or release candidate counts as
	 * its release ({@code 26.4-pre-3} is {@code 26.4}).
	 *
	 * <p>A build named for {@code 26.4} also runs on its hotfixes ({@code 26.4.1}, {@code 26.4.2}, ...): from 26.1 on Mojang
	 * uses the third number for fixes only, and the mod's {@code fabric.mod.json} says {@code ~26.4}. Name a build for the
	 * hotfix itself ({@code +26.4.1}) to pin it to that one version. Before 26.x the third number was a content update
	 * ({@code 1.21.10} to {@code 1.21.11}), so those builds only run on the exact version they are named for.
	 */
	public boolean runsOn(String running) {
		if (running == null) {
			return true;
		}
		int dash = running.indexOf('-');
		String base = dash < 0 ? running : running.substring(0, dash);
		if (base.equals(minecraft)) {
			return true;
		}
		String[] parts = minecraft.split("\\.");
		return parts.length == 2 && Integer.parseInt(parts[0]) >= YEAR_VERSIONING_START && base.startsWith(minecraft + ".") && base.substring(minecraft.length() + 1).matches("[0-9]+");
	}

	@Override
	public int compareTo(EdenVersion other) {
		int c = Integer.compare(major, other.major);
		if (c == 0) {
			c = Integer.compare(minor, other.minor);
		}
		if (c == 0) {
			c = Integer.compare(patch, other.patch);
		}
		if (c == 0) {
			c = stage.compareTo(other.stage);
		}
		return c != 0 ? c : Integer.compare(stageNumber, other.stageNumber);
	}

	@Override
	public String toString() {
		return modVersion() + "+" + minecraft;
	}
}
