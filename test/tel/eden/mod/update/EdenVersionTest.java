package tel.eden.mod.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class EdenVersionTest {
	private static EdenVersion v(String text) {
		return EdenVersion.parse(text).orElseThrow(() -> new AssertionError("not a standard version: " + text));
	}

	@Test
	void standardVersionsAreAccepted() {
		for (String ok : List.of("1.7.0+26.4", "1.6.9+1.21.11", "0.0.0+1.0", "12.345.6789+26.10.12", "1.7.0-alpha.1+26.4", "1.7.0-beta.1+26.4", "1.7.0-rc.12+26.4", "1.7.0-beta.0+1.21.11")) {
			assertTrue(EdenVersion.parse(ok).isPresent(), ok);
			assertEquals(ok, v(ok).toString(), "toString gives the text back");
		}
	}

	@Test
	void everythingElseIsRefused() {
		for (String bad : List.of("", "1.7.0", "1.7", "1.7.0+26", "1.7.0+26.4.1.2", "1.7+26.4", "v1.7.0+26.4", "1.7.0-beta1+26.4", "1.7.0-beta+26.4", "1.7.0-beta.+26.4", "1.7.0-snapshot.1+26.4", "1.7.0-Beta.1+26.4", "1.7.0-beta.1.2+26.4", "1.07.0+26.4", "1.7.0+026.4", "1.7.0+26.04", "1.7.0+26.4-pre-3", "1.7.0+26.4 ", " 1.7.0+26.4", "1.7.0+26.4\n", "1.7.0+26.4§c", "1.7.0+x.y", "1234567890.1.1+26.4", "1.7.0-beta.1234567890+26.4", "1.7.0+26.4+1")) {
			assertTrue(EdenVersion.parse(bad).isEmpty(), "should be refused: [" + bad + "]");
		}
		assertTrue(EdenVersion.parse(null).isEmpty());
	}

	@Test
	void theMinecraftVersionIsKeptButDoesNotTakePartInOrdering() {
		assertEquals("26.4", v("1.7.0+26.4").minecraft());
		assertEquals("1.7.0", v("1.7.0+26.4").modVersion());
		assertEquals("1.7.0-beta.2", v("1.7.0-beta.2+26.4").modVersion());
		assertEquals(0, v("1.7.0+26.4").compareTo(v("1.7.0+1.21.11")));
	}

	@Test
	void aBuildNamedForAYearVersionRunsOnItsHotfixesAndPreReleases() {
		EdenVersion line = v("1.7.0+26.4");
		for (String ok : List.of("26.4", "26.4.1", "26.4.12", "26.4-pre-3", "26.4-rc-1", "26.4.1-pre-1", "26.4.1-rc-2")) {
			assertTrue(line.runsOn(ok), ok);
		}
		for (String bad : List.of("26.40", "26.5", "26.3", "26.3.1", "26.41.1", "26.4.x", "26.4.1.1", "1.21.11", "26", "")) {
			assertFalse(line.runsOn(bad), "[" + bad + "]");
		}
		assertTrue(line.runsOn(null), "an unknown running version is not held against the build");
	}

	@Test
	void aBuildNamedForAHotfixOrAnOldStyleVersionRunsOnExactlyThat() {
		EdenVersion hotfix = v("1.7.1+26.4.1");
		assertTrue(hotfix.runsOn("26.4.1"));
		assertTrue(hotfix.runsOn("26.4.1-pre-1"));
		assertFalse(hotfix.runsOn("26.4"));
		assertFalse(hotfix.runsOn("26.4.2"));
		// Before 26.x the third number was a content update, not a fix.
		EdenVersion old = v("1.6.9+1.21.11");
		assertTrue(old.runsOn("1.21.11"));
		assertFalse(old.runsOn("1.21.10"));
		assertFalse(old.runsOn("1.21.12"));
		assertFalse(v("1.6.9+1.21").runsOn("1.21.11"));
	}

	@Test
	void orderingIsSemver() {
		List<String> oldestFirst = List.of("0.9.9+1.21.11", "1.6.9+1.21.11", "1.6.10+1.21.11", "1.7.0-alpha.1+26.4", "1.7.0-alpha.2+26.4", "1.7.0-alpha.10+26.4", "1.7.0-beta.1+26.4", "1.7.0-beta.2+26.4", "1.7.0-rc.1+26.4", "1.7.0+26.4", "1.7.1+26.4", "1.10.0+26.4", "2.0.0+26.4");
		for (int i = 0; i < oldestFirst.size(); i++) {
			for (int j = 0; j < oldestFirst.size(); j++) {
				assertEquals(Integer.signum(Integer.compare(i, j)), Integer.signum(v(oldestFirst.get(i)).compareTo(v(oldestFirst.get(j)))), oldestFirst.get(i) + " vs " + oldestFirst.get(j));
			}
		}
	}

	@Test
	void preReleasesAreFlagged() {
		assertTrue(v("1.7.0-beta.1+26.4").isPreRelease());
		assertTrue(v("1.7.0-alpha.1+26.4").isPreRelease());
		assertTrue(v("1.7.0-rc.1+26.4").isPreRelease());
		assertFalse(v("1.7.0+26.4").isPreRelease());
	}

	/** build.gradle refuses versions with the same pattern; the two copies must not drift apart. */
	@Test
	void theBuildScriptUsesTheSamePattern() throws IOException {
		Path buildGradle = Path.of(System.getProperty("edenmod.srcDir")).getParent().resolve("build.gradle");
		Matcher m = Pattern.compile("def VERSION_PATTERN = '(.*)'").matcher(Files.readString(buildGradle));
		assertTrue(m.find(), "build.gradle defines VERSION_PATTERN");
		// A Groovy single-quoted string writes a backslash as two.
		assertEquals(EdenVersion.VERSION_PATTERN, m.group(1).replace("\\\\", "\\"));
	}
}
