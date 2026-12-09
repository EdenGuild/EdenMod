package tel.eden.mod;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Reads the data files that sit next to a test. They live in a folder named after the test class, beside it:
 * {@code test/tel/eden/mod/net/WikiReplyTest.java} reads {@code test/tel/eden/mod/net/WikiReplyTest/page.json}.
 */
public final class TestResources {
	private TestResources() {
	}

	/** The UTF-8 text of {@code name} in the folder of {@code owner}'s test class. */
	public static String text(Class<?> owner, String name) {
		try (InputStream in = owner.getResourceAsStream(owner.getSimpleName() + "/" + name)) {
			if (in == null) {
				throw new IllegalStateException("missing test resource " + owner.getSimpleName() + "/" + name + " next to " + owner.getName());
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new IllegalStateException("cannot read test resource " + owner.getSimpleName() + "/" + name, e);
		}
	}
}
