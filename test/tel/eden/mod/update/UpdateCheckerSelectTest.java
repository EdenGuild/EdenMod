package tel.eden.mod.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tel.eden.mod.update.UpdateChecker.Release;

/** Which release the update check offers, and whether the player may install it. */
class UpdateCheckerSelectTest {
	private static Release release(String version, boolean githubPrerelease) {
		return new Release(version, githubPrerelease, "https://example.invalid/" + version + ".jar", "https://example.invalid/" + version);
	}

	private static Optional<UpdateInfo> select(List<Release> releases, String current, String running) {
		return UpdateChecker.select(releases, current, running, false);
	}

	@Test
	void aNewerReleaseForAnotherMinecraftVersionIsReportedButNotInstallable() {
		Optional<UpdateInfo> update = select(List.of(release("1.7.0+26.4", false), release("1.6.9+1.21.11", false)), "1.6.9+1.21.11", "1.21.11");
		assertEquals("1.7.0+26.4", update.orElseThrow().version());
		assertFalse(update.get().installableOn("1.21.11"));
		assertEquals("26.4", update.get().minecraft());
	}

	@Test
	void theNewestReleaseForThisMinecraftVersionIsOfferedOverANewerOneForAnother() {
		List<Release> releases = List.of(release("1.7.0+26.4", false), release("1.6.10+1.21.11", false), release("1.6.9+1.21.11", false));
		UpdateInfo update = select(releases, "1.6.9+1.21.11", "1.21.11").orElseThrow();
		assertEquals("1.6.10+1.21.11", update.version());
		assertTrue(update.installableOn("1.21.11"));
	}

	@Test
	void aReleaseForThisMinecraftVersionIsInstallable() {
		UpdateInfo update = select(List.of(release("1.7.1+26.4", false)), "1.7.0+26.4", "26.4").orElseThrow();
		assertTrue(update.installableOn("26.4"));
	}

	@Test
	void aReleaseForThisMinecraftLineIsInstallableOnItsHotfix() {
		UpdateInfo update = select(List.of(release("1.7.1+26.4", false)), "1.7.0+26.4", "26.4.1").orElseThrow();
		assertTrue(update.installableOn("26.4.1"));
	}

	@Test
	void nothingNewerMeansNoUpdate() {
		assertTrue(select(List.of(release("1.6.9+1.21.11", false), release("1.6.8+1.21.11", false)), "1.6.9+1.21.11", "1.21.11").isEmpty());
		assertTrue(select(List.of(release("1.6.9+1.21.11", false)), "1.7.0+26.4", "26.4").isEmpty());
	}

	@Test
	void aSameVersionReleaseForAnotherMinecraftVersionIsNotAnUpdate() {
		// 1.7.0 exists for 26.4 and for 1.21.11: the 1.21.11 player on 1.7.0+1.21.11 is not told about 1.7.0+26.4.
		List<Release> releases = List.of(release("1.7.0+26.4", false), release("1.7.0+1.21.11", false));
		assertTrue(select(releases, "1.7.0+1.21.11", "1.21.11").isEmpty());
	}

	@Test
	void preReleasesAreNotOffered() {
		assertTrue(select(List.of(release("1.7.0-beta.1+26.4", true)), "1.6.9+26.4", "26.4").isEmpty());
		// Even when GitHub does not flag it, the name says it is one.
		assertTrue(select(List.of(release("1.7.0-beta.1+26.4", false)), "1.6.9+26.4", "26.4").isEmpty());
	}

	@Test
	void aJarBuiltToOfferPreReleasesOffersThemWithTheNewestFirst() {
		List<Release> releases = List.of(release("1.7.0-beta.1+26.4", true), release("1.7.0-rc.1+26.4", true), release("1.6.9+26.4", false));
		assertEquals("1.7.0-rc.1+26.4", UpdateChecker.select(releases, "1.6.8+26.4", "26.4", true).orElseThrow().version());
		// A final release outranks its own pre-releases, and a pre-release is not offered over what is installed.
		assertEquals("1.7.0+26.4", UpdateChecker.select(List.of(release("1.7.0-rc.1+26.4", true), release("1.7.0+26.4", false)), "1.6.8+26.4", "26.4", true).orElseThrow().version());
		assertTrue(UpdateChecker.select(List.of(release("1.7.0-beta.1+26.4", true)), "1.7.0-beta.2+26.4", "26.4", true).isEmpty());
		// Still only the standard format, and still only releases that run on this Minecraft are installable.
		assertTrue(UpdateChecker.select(List.of(release("1.7.0-beta1+26.4", true)), "1.6.8+26.4", "26.4", true).isEmpty());
		assertFalse(UpdateChecker.select(List.of(release("1.7.0-beta.1+26.4", true)), "1.6.8+1.21.11", "1.21.11", true).orElseThrow().installableOn("1.21.11"));
	}

	@Test
	void releasesNotNamedInTheStandardFormatAreIgnored() {
		for (String name : List.of("1.7.0", "1.7.0-beta1", "v1.7.0+26.4", "1.7.0+26.4 §cFree rank", "latest", "")) {
			assertTrue(select(List.of(release(name, false)), "1.6.9+1.21.11", "1.21.11").isEmpty(), "[" + name + "]");
		}
	}

	@Test
	void aJarWithoutAStandardVersionGetsNoUpdates() {
		// A development build has no version to compare, and must not make the check throw.
		assertTrue(select(List.of(release("1.7.0+26.4", false)), "dev", "26.4").isEmpty());
		assertTrue(select(List.of(release("1.7.0+26.4", false)), null, "26.4").isEmpty());
	}

	@Test
	void versionsOrderLikeSemverAndTheMinecraftPartIsIgnored() {
		assertEquals(0, compare("1.7.0+26.4", "1.7.0+1.21.11"));
		assertTrue(compare("1.7.1+26.4", "1.7.0+1.21.11") > 0);
		assertTrue(compare("1.6.9+1.21.11", "1.6.10+1.21.11") < 0);
		assertTrue(compare("1.7.0-beta.1+26.4", "1.7.0+26.4") < 0, "a pre-release is older than its release");
		assertTrue(compare("1.7.0-rc.1+26.4", "1.7.0-beta.9+26.4") > 0);
		assertTrue(compare("1.7.0-beta.10+26.4", "1.7.0-beta.2+26.4") > 0);
	}

	private static int compare(String a, String b) {
		return EdenVersion.parse(a).orElseThrow().compareTo(EdenVersion.parse(b).orElseThrow());
	}
}
