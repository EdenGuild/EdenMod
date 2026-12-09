package tel.eden.mod.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import net.fabricmc.loader.api.FabricLoader;
import tel.eden.mod.EdenLogger;
import tel.eden.mod.net.TlsPolicy;

/**
 * Downloads a newer EdenMod jar and swaps it in when the game closes.
 *
 * <p>The new jar is downloaded to {@code edenmod/} at the game root — outside the mods
 * folder, so Fabric never loads it a second time and causes a duplicate-mod crash. A JVM
 * shutdown hook then launches {@link UpdateApplier} as a small detached JVM (via
 * {@code javaw}/{@code java}, so no console window appears) that deletes the old jar and
 * copies the new one into the mods folder. On Windows the old jar is file-locked while
 * the game runs, so the helper retries until the game has fully exited; on Unix the swap
 * applies immediately and simply takes effect on the next launch.
 *
 * <p>Persistent files live in three places: {@code config/edenmod.json} (config,
 * idiomatic Fabric location), {@code mods/edenmod-<version>.jar} (the running jar),
 * and {@code edenmod/} at the game root (staged jars, attestation bundles, and cached
 * Fulcio intermediate certs).
 *
 * <p>The applier runs from a copy of the <em>current</em> jar (not the downloaded one):
 * a release older than this self-updater wouldn't contain {@link UpdateApplier}, and the
 * old jar can't be its own classpath because it must stay deletable.
 *
 * <p>Failure is non-destructive: the staged jar lives outside the Fabric scan path, and
 * the old jar is only removed once the swap actually runs, so a failed update never
 * leaves the mods folder with two EdenMod jars.
 */
public final class UpdateInstaller {
	private static final EdenLogger LOGGER = EdenLogger.get();
	private static final String MOD_ID = "edenmod";
	private static final int HTTP_OK = 200;
	private static final int HTTP_FORBIDDEN = 403;
	private static final int HTTP_NOT_FOUND = 404;
	private static final int HTTP_REQUEST_TIMEOUT = 408;
	private static final int HTTP_TOO_MANY_REQUESTS = 429;
	private static final int HTTP_SERVER_ERROR = 500;

	/**
	 * Where the attestation check asks. Tests point these at a local server; in the game they are GitHub's.
	 *
	 * @param attestationApi the attestations of a jar hash: this URL followed by the hex digest
	 * @param trustBundle GitHub's Fulcio instance, which lists the current intermediate certificates (PEM)
	 * @param tuf GitHub's TUF repository, which keeps every intermediate certificate GitHub has used; with a trailing slash
	 */
	record Endpoints(String attestationApi, String trustBundle, String tuf) {
		static final Endpoints GITHUB = new Endpoints("https://api.github.com/repos/EdenGuild/EdenMod/attestations/sha256:", "https://fulcio.githubapp.com/api/v2/trustBundle", "https://tuf-repo.github.com/");
	}

	private final HttpClient http;
	private final Endpoints endpoints;

	public UpdateInstaller() {
		this(TlsPolicy.newHttpClientBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build(), Endpoints.GITHUB);
	}

	UpdateInstaller(HttpClient http, Endpoints endpoints) {
		this.http = http;
		this.endpoints = endpoints;
	}

	/**
	 * What the boot attestation check concluded.
	 *
	 * <ul>
	 *   <li>{@code VERIFIED} — vouched for by an official attestation, or the check does not apply
	 *       (dev classpath, expired root).
	 *   <li>{@code TAMPERED} — GitHub answered and the jar is not vouched for: possibly tampered with.
	 *   <li>{@code INCONCLUSIVE} — the check could not be completed (GitHub unreachable, rate limited,
	 *       local I/O trouble). Says nothing about the jar; it is retried on the next launch.
	 * </ul>
	 *
	 * @param sha SHA-256 hex of the running jar, or {@code null} if it could not be hashed
	 * @param reason short human-readable cause for {@code TAMPERED}/{@code INCONCLUSIVE}, else {@code null}
	 */
	public record BootAttestation(Status status, String sha, String reason) {
		public enum Status {
			VERIFIED, TAMPERED, INCONCLUSIVE
		}

		static BootAttestation verified(String sha) {
			return new BootAttestation(Status.VERIFIED, sha, null);
		}

		static BootAttestation tampered(String sha, String reason) {
			return new BootAttestation(Status.TAMPERED, sha, reason);
		}

		static BootAttestation inconclusive(String sha, String reason) {
			return new BootAttestation(Status.INCONCLUSIVE, sha, reason);
		}
	}

	/** Longest reason we send to the bridge or show in game. */
	static final int MAX_REASON_LENGTH = 200;

	private static String shorten(String reason) {
		if (reason == null || reason.isBlank()) {
			return "unknown";
		}
		String flat = reason.replaceAll("\\s+", " ").trim();
		return flat.length() <= MAX_REASON_LENGTH ? flat : flat.substring(0, MAX_REASON_LENGTH - 1) + "…";
	}

	/** Outcome of a download-and-stage attempt. */
	public enum Result {
		/** Downloaded and staged; the swap will run when the game closes. */
		SCHEDULED,
		/** The mod isn't running from a jar (dev env) — can't self-apply. */
		NOT_INSTALLED_FROM_JAR,
		/** The download or staging failed. */
		FAILED,
		/** The jar downloaded successfully but its Sigstore attestation could not be verified. */
		VERIFICATION_FAILED
	}

	/** Download {@code info}'s jar and arrange the on-close swap. */
	public Result downloadAndStage(UpdateInfo info) {
		Path oldJar = currentJar();
		if (oldJar == null || oldJar.getParent() == null) {
			return Result.NOT_INSTALLED_FROM_JAR;
		}
		try {
			Path modsDir = oldJar.getParent();
			Path edenDir = FabricLoader.getInstance().getGameDir().resolve("edenmod");
			Files.createDirectories(edenDir);
			sweepStaleStaging(edenDir);
			Path staged = edenDir.resolve("edenmod-" + info.version() + ".jar");
			int maxAttempts = 3;
			for (int attempt = 1; attempt <= maxAttempts; attempt++) {
				try {
					download(info.jarUrl(), staged);
					break;
				} catch (IOException e) {
					Files.deleteIfExists(staged);
					if (attempt == maxAttempts)
						throw e;
					LOGGER.warn("Update download attempt {}/{} failed — retrying in 5s: {}", attempt, maxAttempts, e.getMessage());
					try {
						Thread.sleep(5_000L);
					} catch (InterruptedException ie) {
						Thread.currentThread().interrupt();
						return Result.FAILED;
					}
				}
			}
			if (!Files.isRegularFile(staged) || Files.size(staged) <= 0) {
				return Result.FAILED;
			}
			if (!verifyAttestation(staged, info.version(), edenDir.resolve("edenmod-" + info.version() + "-attestation.json"))) {
				Files.deleteIfExists(staged);
				return Result.VERIFICATION_FAILED;
			}
			LOGGER.info("Update edenmod-{}.jar staged; will apply when the game closes", info.version());
			// newJar goes into the mods folder root — that's where Fabric picks it up.
			Path newJar = modsDir.resolve("edenmod-" + info.version() + ".jar");
			// The swap helper runs from a copy of the current jar, which is guaranteed
			// to contain UpdateApplier and is neither the (deletable) old jar nor the
			// staged jar. It is left behind and swept on the next launch.
			Path helper = edenDir.resolve("edenmod-helper.jar");
			Files.copy(oldJar, helper, StandardCopyOption.REPLACE_EXISTING);
			Runtime.getRuntime().addShutdownHook(new Thread(() -> spawnSwapper(oldJar, staged, newJar, helper), "edenmod-apply"));
			return Result.SCHEDULED;
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Update download/stage failed", e);
			return Result.FAILED;
		}
	}

	/**
	 * Verifies the downloaded jar via a full Sigstore DSSE certificate-chain check.
	 *
	 * <ol>
	 *   <li>Compute SHA-256 of the jar.
	 *   <li>Pre-check whether the embedded Fulcio root has actually expired (local, not
	 *       attacker-inducible). If so, degrade to hash-only attestation — same trust level
	 *       as before Sigstore was added — and log a warning to update the mod. The 180-day
	 *       CI alarm ({@code checkFulcioCert}) and in-game warnings handle the expiry-soon
	 *       case; users retain full verification for the entire grace window.
	 *   <li>Fetch the GitHub attestation bundle for this hash. A missing/HTTP-error response
	 *       is a hard rejection regardless of mode.
	 *   <li>In full mode: validate the Sigstore DSSE bundle — cert chain → embedded root,
	 *       SAN URI, OIDC issuer, ECDSA signature over PAE(type, payload), subject hash.
	 *       Any failure is a hard reject — no fallback. Falling back on network-sourced
	 *       errors would allow an attacker to bypass the check by deliberately malforming
	 *       the attestation bundle.
	 * </ol>
	 *
	 * <p>On success the bundle JSON is written to {@code bundleSavePath} so it can be
	 * re-verified on every subsequent boot without a network call.
	 */
	private boolean verifyAttestation(Path jar, String version, Path bundleSavePath) {

		// 1. Hash the jar.
		String hex;
		try {
			hex = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
		} catch (Exception e) {
			LOGGER.warn("Failed to hash jar for attestation check", e);
			return false;
		}

		// 2. Pre-check embedded root expiry — local only, not attacker-inducible.
		boolean fullSigstore = !FulcioTrust.isRootExpired();
		if (!fullSigstore) {
			LOGGER.warn("Embedded Fulcio root cert has EXPIRED — falling back to hash-only attestation (update the mod!)");
		}

		// 3. Fetch the attestation bundles. A missing attestation is a hard rejection;
		// so is being unable to ask, because we won't install what we couldn't check.
		List<JsonObject> bundles;
		try {
			bundles = fetchAttestationBundles(hex, version);
		} catch (Unavailable e) {
			LOGGER.warn("Could not check the attestation for edenmod-{}.jar: {}", version, e.getMessage());
			return false;
		}
		if (bundles.isEmpty()) {
			LOGGER.warn("No attestation found for edenmod-{}.jar (sha256={})", version, hex);
			return false;
		}

		// 4a. Hash-only mode: attestation record exists — that's enough.
		if (!fullSigstore) {
			LOGGER.info("Hash-only attestation check passed for edenmod-{}.jar (sha256={})", version, hex);
			return true;
		}

		// 4b. Full Sigstore verification — hard reject on any failure, no fallback.
		try {
			JsonObject verified = verifyAnyBundle(bundles, hex, version, bundleSavePath.getParent());
			LOGGER.info("Attestation verified for edenmod-{}.jar (sha256={})", version, hex);
			saveBundle(verified, bundleSavePath);
			return true;
		} catch (Unavailable e) {
			LOGGER.warn("Could not complete the Sigstore check for edenmod-{}.jar: {}", version, e.getMessage());
			return false;
		} catch (SecurityException e) {
			LOGGER.warn("Sigstore verification FAILED for edenmod-{}.jar: {}", version, e.getMessage());
			return false;
		}
	}

	// ── Boot-time attestation ────────────────────────────────────────────────

	/**
	 * Verifies the currently-running jar against its persisted attestation bundle.
	 *
	 * <p>Called once on every boot so the mod stays verified regardless of how it was
	 * installed — Modrinth, manual GitHub download, or the built-in auto-updater all
	 * produce identical JARs (same SHA-256) as long as nobody has tampered with them.
	 * The attestation is permanently anchored to the JAR hash on GitHub's servers, so
	 * once saved it can be re-checked entirely offline on subsequent boots.
	 *
	 * <p>Flow:
	 * <ol>
	 *   <li>Hash the running jar.
	 *   <li>Sweep stale attestation files left from older versions.
	 *   <li>If the bundle file exists, re-verify locally (no network for the bundle;
	 *       the bundled Fulcio intermediates are used, and GitHub's trust bundle is asked
	 *       only if the signer's issuer is not among them).
	 *   <li>If not, fetch the bundle from GitHub by hash, verify, and save it.
	 * </ol>
	 *
	 * <p>Never throws. {@link BootAttestation.Status#TAMPERED} only when GitHub answered and the jar
	 * is not vouched for; {@link BootAttestation.Status#INCONCLUSIVE} when the check could not be
	 * completed (nothing is saved, so the next launch asks again).
	 */
	public BootAttestation verifyBootAttestation() {
		Path jar = currentJar();
		if (jar == null) {
			LOGGER.debug("Not running from a jar — skipping boot attestation check");
			return BootAttestation.verified(null);
		}
		String version = UpdateChecker.currentVersion();
		if (version == null) {
			return BootAttestation.verified(null);
		}

		String hex;
		try {
			hex = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
		} catch (Exception e) {
			LOGGER.warn("Boot attestation: failed to hash edenmod-{}.jar", version, e);
			return BootAttestation.inconclusive(null, "could not read the jar: " + e);
		}

		Path edenDir = FabricLoader.getInstance().getGameDir().resolve("edenmod");
		try {
			Files.createDirectories(edenDir);
		} catch (IOException e) {
			LOGGER.warn("Boot attestation: could not create edenmod dir", e);
			return BootAttestation.inconclusive(hex, "could not create the edenmod directory: " + e);
		}
		sweepOldAttestations(edenDir, version);

		Path bundlePath = edenDir.resolve("edenmod-" + version + "-attestation.json");
		if (!Files.isRegularFile(bundlePath)) {
			// No saved bundle yet — fetch from GitHub (network). Retry a few times, because a
			// connection hiccup says nothing about the jar.
			int maxAttempts = 3;
			String lastReason = "unknown";
			for (int attempt = 1; attempt <= maxAttempts; attempt++) {
				try {
					if (fetchVerifyAndSaveBundle(bundlePath, hex, version)) {
						return BootAttestation.verified(hex);
					}
					return BootAttestation.tampered(hex, "GitHub has no valid attestation for this jar");
				} catch (Unavailable e) {
					lastReason = e.getMessage();
					LOGGER.info("Boot attestation attempt {}/{} inconclusive: {}", attempt, maxAttempts, lastReason);
				}
				if (attempt < maxAttempts) {
					try {
						Thread.sleep(5_000L);
					} catch (InterruptedException ie) {
						Thread.currentThread().interrupt();
						return BootAttestation.verified(hex);
					}
				}
			}
			// Still no answer: GitHub or the network is out of reach. Not evidence against the jar,
			// so it is reported as inconclusive rather than tampered. Nothing is saved, so the next
			// launch tries again.
			LOGGER.warn("Boot attestation INCONCLUSIVE for edenmod-{}.jar: {} — will retry next launch", version, lastReason);
			return BootAttestation.inconclusive(hex, shorten(lastReason));
		}

		// Bundle already on disk — verify locally; the network is only touched if the signing
		// certificate's issuer is not among the known GitHub Fulcio intermediates.
		if (FulcioTrust.isRootExpired()) {
			LOGGER.warn("Fulcio root expired — skipping boot attestation check");
			return BootAttestation.verified(hex);
		}
		try {
			JsonObject bundle = JsonParser.parseString(Files.readString(bundlePath, StandardCharsets.UTF_8)).getAsJsonObject();
			verifyAnyBundle(List.of(bundle), hex, version, edenDir);
			LOGGER.info("Boot attestation verified for edenmod-{}.jar (sha256={})", version, hex);
			return BootAttestation.verified(hex);
		} catch (Unavailable e) {
			LOGGER.warn("Boot attestation INCONCLUSIVE for edenmod-{}.jar: {} — will retry next launch", version, e.getMessage());
			return BootAttestation.inconclusive(hex, shorten(e.getMessage()));
		} catch (Exception e) {
			LOGGER.warn("Boot attestation FAILED for edenmod-{}.jar: {}", version, e.getMessage());
			return BootAttestation.tampered(hex, shorten(e.getMessage()));
		}
	}

	/**
	 * Fetch the attestation bundles from GitHub by hash, verify one, and save it.
	 *
	 * @return {@code true} when verified (or the Fulcio root has expired, which degrades the
	 *     check to nothing); {@code false} when GitHub answered and the jar is not vouched for
	 * @throws Unavailable when the question could not be answered at all (network, rate limit,
	 *     GitHub outage) — the caller must not treat that as a verdict on the jar
	 */
	boolean fetchVerifyAndSaveBundle(Path bundlePath, String hex, String version) throws Unavailable {
		if (FulcioTrust.isRootExpired()) {
			LOGGER.warn("Fulcio root expired — skipping attestation fetch for edenmod-{}.jar", version);
			return true;
		}
		LOGGER.info("No attestation bundle for edenmod-{}.jar — fetching from GitHub (sha256={})...", version, hex);
		List<JsonObject> bundles = fetchAttestationBundles(hex, version);
		if (bundles.isEmpty()) {
			LOGGER.warn("No GitHub attestation found for edenmod-{}.jar (sha256={}) — jar may not be an official release", version, hex);
			return false;
		}
		try {
			JsonObject verified = verifyAnyBundle(bundles, hex, version, bundlePath.getParent());
			LOGGER.info("Boot attestation verified for edenmod-{}.jar (sha256={})", version, hex);
			saveBundle(verified, bundlePath);
			return true;
		} catch (SecurityException e) {
			LOGGER.warn("Boot attestation FAILED for edenmod-{}.jar: {}", version, e.getMessage());
			return false;
		}
	}

	/** The attestation could not be checked for a reason that says nothing about the jar. */
	static final class Unavailable extends Exception {
		Unavailable(String message) {
			super(message);
		}
	}

	/**
	 * Asks GitHub for the attestations of a jar hash.
	 *
	 * @return the bundles, empty when GitHub has none for this hash (a definitive answer)
	 * @throws Unavailable on network errors, rate limiting, GitHub 5xx or an unreadable reply
	 */
	List<JsonObject> fetchAttestationBundles(String hex, String version) throws Unavailable {
		HttpResponse<String> resp;
		try {
			resp = http.send(HttpRequest.newBuilder(URI.create(endpoints.attestationApi() + hex)).header("Accept", "application/vnd.github+json").header("X-GitHub-Api-Version", "2022-11-28").header("User-Agent", "EdenMod-updater").timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new Unavailable("interrupted");
		} catch (IOException | RuntimeException e) {
			throw new Unavailable("attestation fetch failed: " + e);
		}
		int code = resp.statusCode();
		if (code == HTTP_NOT_FOUND) {
			return List.of();
		}
		if (code != HTTP_OK) {
			boolean transientStatus = code == HTTP_FORBIDDEN || code == HTTP_REQUEST_TIMEOUT || code == HTTP_TOO_MANY_REQUESTS || code >= HTTP_SERVER_ERROR;
			if (transientStatus) {
				throw new Unavailable("attestation API returned HTTP " + code + " for edenmod-" + version + ".jar");
			}
			LOGGER.warn("Attestation API returned HTTP {} for edenmod-{}.jar", code, version);
			return List.of();
		}
		try {
			JsonObject body = JsonParser.parseString(resp.body()).getAsJsonObject();
			JsonArray attestations = body.has("attestations") ? body.getAsJsonArray("attestations") : null;
			List<JsonObject> bundles = new ArrayList<>();
			if (attestations != null) {
				for (var el : attestations) {
					JsonObject bundle = el.getAsJsonObject().getAsJsonObject("bundle");
					if (bundle != null) {
						bundles.add(bundle);
					}
				}
			}
			return bundles;
		} catch (RuntimeException e) {
			throw new Unavailable("unreadable attestation API reply: " + e);
		}
	}

	/**
	 * Verifies the first bundle that checks out.
	 *
	 * @return the verified bundle
	 * @throws SecurityException when every bundle was checked and none vouches for the jar
	 * @throws Unavailable when nothing verified and a check was cut short by the network
	 */
	JsonObject verifyAnyBundle(List<JsonObject> bundles, String hex, String version, Path edenDir) throws Unavailable {
		Unavailable unavailable = null;
		SecurityException rejected = null;
		for (JsonObject bundle : bundles) {
			try {
				verifyBundle(bundle, hex, version, edenDir);
				return bundle;
			} catch (Unavailable e) {
				unavailable = e;
			} catch (SecurityException e) {
				rejected = e;
			}
		}
		if (unavailable != null) {
			throw unavailable;
		}
		throw rejected != null ? rejected : new SecurityException("no attestation bundle to verify");
	}

	/**
	 * Verifies one bundle. The certificates to chain the signer to the root come from, in order of cost: what this install
	 * already knows (an earlier run's cache, the bundle itself), GitHub's current Fulcio trust bundle, and GitHub's TUF
	 * repository, which keeps every intermediate GitHub has ever used. The last is what a release signed before a rotation
	 * needs: its attestation is permanent and names the intermediate of its day. The network is only asked when the
	 * cheaper source has not been enough, and what a verification needed is cached for the next run.
	 */
	private void verifyBundle(JsonObject bundle, String hex, String version, Path edenDir) throws Unavailable {
		List<X509Certificate> pool = localIntermediates(edenDir, bundle);
		Unavailable cutShort = null;
		for (int step = 0; step <= 2; step++) {
			if (step > 0) {
				// A source that cannot be reached does not end the search: the next one may hold the certificate.
				try {
					if (step == 1) {
						LOGGER.info("Signing certificate's issuer is not known here — asking {}", endpoints.trustBundle());
						pool.addAll(fetchTrustBundleCerts());
					} else {
						LOGGER.info("Still not found — asking GitHub's TUF repository ({}) for the intermediate history", endpoints.tuf());
						pool.addAll(fetchTrustedRootCerts());
					}
				} catch (Unavailable e) {
					LOGGER.info("Could not ask: {}", e.getMessage());
					cutShort = e;
					continue;
				}
			}
			try {
				List<X509Certificate> chain = verifySigstoreBundle(bundle, hex, version, pool);
				if (step > 0) {
					cacheIntermediates(edenDir, chain);
				}
				return;
			} catch (IssuerNotFoundException e) {
				if (step == 2) {
					// GitHub's TUF repository answered and has no such issuer: it holds every intermediate, so
					// whether the trust bundle could be reached before it does not matter.
					throw e;
				}
			} catch (SecurityException e) {
				throw e;
			} catch (Exception e) {
				throw new SecurityException("malformed attestation bundle: " + e, e);
			}
		}
		// Only the last source, the TUF repository, being out of reach gets here: the question stays open.
		throw cutShort != null ? cutShort : new Unavailable("no source of Fulcio intermediates could be asked");
	}

	/** Remove attestation JSON files in {@code edenDir} that belong to older versions. */
	private static void sweepOldAttestations(Path edenDir, String currentVersion) {
		String keep = "edenmod-" + currentVersion + "-attestation.json";
		try (java.util.stream.Stream<Path> files = Files.list(edenDir)) {
			files.filter(p -> {
				String n = p.getFileName().toString();
				return n.startsWith("edenmod-") && n.endsWith("-attestation.json") && !n.equals(keep);
			}).forEach(p -> {
				try {
					Files.deleteIfExists(p);
					LOGGER.debug("Removed stale attestation: {}", p.getFileName());
				} catch (IOException ignored) {
				}
			});
		} catch (IOException e) {
			LOGGER.debug("Could not sweep old attestations in {}", edenDir, e);
		}
	}

	private static void saveBundle(JsonObject bundle, Path path) {
		try {
			Files.writeString(path, bundle.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
		} catch (IOException e) {
			LOGGER.warn("Failed to save attestation bundle to {}", path, e);
		}
	}

	// ── Intermediate cert resolution ─────────────────────────────────────────

	/** Longest issuer chain we will follow below the root: leaf → l2 → l1 → root is 2. */
	private static final int MAX_CHAIN_DEPTH = 4;
	private static final String INTERMEDIATES_CACHE = "fulcio_intermediates.pem";
	private static final int MAX_CACHED_INTERMEDIATES = 32;
	private static final String TRUSTED_ROOT_TARGET = "trusted_root.json";
	private static final int TUF_METADATA_MAX_BYTES = 1 << 20;
	private static final int TRUSTED_ROOT_MAX_BYTES = 1 << 20;

	/** The signing certificate could not be chained to the Fulcio root with the certs at hand. */
	static final class IssuerNotFoundException extends SecurityException {
		IssuerNotFoundException(String message) {
			super(message);
		}
	}

	/**
	 * The Fulcio intermediates this install knows without asking the network: what an earlier verification cached, and
	 * anything the bundle carries itself.
	 *
	 * <p>None of these is trusted on its own. The chain builder only uses a certificate whose signature chains up to the
	 * committed root.
	 */
	private static List<X509Certificate> localIntermediates(Path edenDir, JsonObject bundle) {
		List<X509Certificate> pool = new ArrayList<>();
		try {
			Path cache = edenDir.resolve(INTERMEDIATES_CACHE);
			if (Files.isRegularFile(cache)) {
				pool.addAll(parsePemCerts(Files.readString(cache, StandardCharsets.US_ASCII)));
			}
		} catch (Exception e) {
			LOGGER.debug("Cached Fulcio intermediates unreadable ({})", e.getMessage());
		}
		pool.addAll(certsInBundleChain(bundle));
		return pool;
	}

	/** Certificates after the leaf in a v0.2 bundle's {@code x509CertificateChain}; empty otherwise. */
	private static List<X509Certificate> certsInBundleChain(JsonObject bundle) {
		List<X509Certificate> out = new ArrayList<>();
		try {
			JsonObject verMat = bundle.getAsJsonObject("verificationMaterial");
			if (verMat == null || !verMat.has("x509CertificateChain")) {
				return out;
			}
			JsonArray certs = verMat.getAsJsonObject("x509CertificateChain").getAsJsonArray("certificates");
			CertificateFactory cf = CertificateFactory.getInstance("X.509");
			for (int i = 1; certs != null && i < certs.size(); i++) {
				out.add(parseRawBytes(certs.get(i).getAsJsonObject().get("rawBytes").getAsString(), cf));
			}
		} catch (Exception e) {
			LOGGER.debug("Bundle certificate chain unreadable ({})", e.getMessage());
		}
		return out;
	}

	/**
	 * Fetches the certificates GitHub's Fulcio currently publishes (a single request).
	 * The caller only ever uses the ones that chain to the committed root.
	 *
	 * @throws Unavailable when the list could not be had
	 */
	List<X509Certificate> fetchTrustBundleCerts() throws Unavailable {
		try {
			HttpResponse<String> resp = http.send(HttpRequest.newBuilder(URI.create(endpoints.trustBundle())).header("Accept", "application/json").header("User-Agent", "EdenMod-updater").timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString());
			if (resp.statusCode() != HTTP_OK) {
				throw new Unavailable("Fulcio trust bundle API returned HTTP " + resp.statusCode());
			}
			JsonArray chains = JsonParser.parseString(resp.body()).getAsJsonObject().getAsJsonArray("chains");
			List<X509Certificate> out = new ArrayList<>();
			CertificateFactory cf = CertificateFactory.getInstance("X.509");
			if (chains != null) {
				for (var chainEl : chains) {
					JsonArray certs = chainEl.getAsJsonObject().getAsJsonArray("certificates");
					for (int i = 0; certs != null && i < certs.size(); i++) {
						try {
							out.add(parsePemCert(certs.get(i).getAsString(), cf));
						} catch (Exception e) {
							LOGGER.debug("Skipping unparseable certificate in trust bundle: {}", e.getMessage());
						}
					}
				}
			}
			return out;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new Unavailable("interrupted");
		} catch (IOException | RuntimeException | java.security.cert.CertificateException e) {
			throw new Unavailable("Fulcio trust bundle fetch failed: " + e);
		}
	}

	/**
	 * Fetches every certificate in GitHub's trusted root, which lists all Fulcio intermediates GitHub has used (about 40 KB
	 * in four small requests: timestamp, snapshot and targets metadata, then the trusted root itself).
	 *
	 * <p>The TUF signatures on that metadata are not checked, because nothing here depends on them: the file is only a
	 * source of certificates, and a certificate is used only if its signature chains to the committed root. Its hash is
	 * checked against the one the metadata names, which catches a truncated or mismatched download.
	 *
	 * @throws Unavailable when the repository cannot be read
	 */
	List<X509Certificate> fetchTrustedRootCerts() throws Unavailable {
		try {
			int snapshot = tufMetaVersion(getText(endpoints.tuf() + "timestamp.json", TUF_METADATA_MAX_BYTES), "snapshot.json");
			int targets = tufMetaVersion(getText(endpoints.tuf() + snapshot + ".snapshot.json", TUF_METADATA_MAX_BYTES), "targets.json");
			String sha256 = tufTargetSha256(getText(endpoints.tuf() + targets + ".targets.json", TUF_METADATA_MAX_BYTES), TRUSTED_ROOT_TARGET);
			String root = getText(endpoints.tuf() + "targets/" + sha256 + "." + TRUSTED_ROOT_TARGET, TRUSTED_ROOT_MAX_BYTES);
			String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(root.getBytes(StandardCharsets.UTF_8)));
			if (!actual.equals(sha256)) {
				throw new Unavailable("GitHub's trusted root does not match the hash its TUF metadata names");
			}
			return trustedRootCerts(root);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new Unavailable("interrupted");
		} catch (IOException | RuntimeException | java.security.GeneralSecurityException e) {
			throw new Unavailable("GitHub TUF repository fetch failed: " + e);
		}
	}

	private String getText(String url, int maxBytes) throws IOException, InterruptedException, Unavailable {
		HttpResponse<InputStream> resp = http.send(HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "EdenMod-updater").timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
		try (InputStream in = resp.body()) {
			if (resp.statusCode() != HTTP_OK) {
				throw new Unavailable(url + " returned HTTP " + resp.statusCode());
			}
			byte[] bytes = in.readNBytes(maxBytes + 1);
			if (bytes.length > maxBytes) {
				throw new Unavailable(url + " is larger than expected");
			}
			return new String(bytes, StandardCharsets.UTF_8);
		}
	}

	/** The version of {@code file} that a TUF timestamp or snapshot metadata document points at. */
	static int tufMetaVersion(String json, String file) {
		return JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("signed").getAsJsonObject("meta").getAsJsonObject(file).get("version").getAsInt();
	}

	/** The SHA-256 a TUF targets document gives for {@code target}. */
	static String tufTargetSha256(String json, String target) {
		String sha = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("signed").getAsJsonObject("targets").getAsJsonObject(target).getAsJsonObject("hashes").get("sha256").getAsString();
		if (!sha.matches("[0-9a-f]{64}")) {
			throw new IllegalArgumentException("not a SHA-256: " + sha);
		}
		return sha;
	}

	/** Every certificate of every certificate authority in a Sigstore trusted root. */
	static List<X509Certificate> trustedRootCerts(String json) throws java.security.cert.CertificateException {
		List<X509Certificate> out = new ArrayList<>();
		CertificateFactory cf = CertificateFactory.getInstance("X.509");
		JsonArray authorities = JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("certificateAuthorities");
		for (int i = 0; authorities != null && i < authorities.size(); i++) {
			JsonObject chain = authorities.get(i).getAsJsonObject().getAsJsonObject("certChain");
			JsonArray certs = chain == null ? null : chain.getAsJsonArray("certificates");
			for (int j = 0; certs != null && j < certs.size(); j++) {
				out.add((X509Certificate) cf.generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(certs.get(j).getAsJsonObject().get("rawBytes").getAsString()))));
			}
		}
		return out;
	}

	/** Remembers the intermediates a verification had to ask the network for, so the next one needs no request. */
	private static void cacheIntermediates(Path edenDir, List<X509Certificate> chain) {
		try {
			java.util.Set<X509Certificate> keep = new java.util.LinkedHashSet<>();
			Path cache = edenDir.resolve(INTERMEDIATES_CACHE);
			if (Files.isRegularFile(cache)) {
				keep.addAll(parsePemCerts(Files.readString(cache, StandardCharsets.US_ASCII)));
			}
			keep.addAll(chain);
			StringBuilder pem = new StringBuilder();
			// Past the cap the oldest go, so what a verification just needed is never the one dropped.
			for (X509Certificate cert : keep.stream().skip(Math.max(0, keep.size() - MAX_CACHED_INTERMEDIATES)).toList()) {
				pem.append("-----BEGIN CERTIFICATE-----\n").append(Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(cert.getEncoded())).append("\n-----END CERTIFICATE-----\n");
			}
			Files.writeString(cache, pem.toString(), StandardCharsets.US_ASCII, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
			// The pre-1.6.9 cache held one fixed [l2, l1] pair that went stale on every rotation.
			Files.deleteIfExists(edenDir.resolve("fulcio_inter.b64"));
			Files.deleteIfExists(edenDir.resolve("fulcio_inter2.b64"));
		} catch (Exception e) {
			LOGGER.debug("Could not cache Fulcio intermediates: {}", e.getMessage());
		}
	}

	static List<X509Certificate> parsePemCerts(String pem) throws java.security.cert.CertificateException {
		List<X509Certificate> out = new ArrayList<>();
		CertificateFactory cf = CertificateFactory.getInstance("X.509");
		for (var cert : cf.generateCertificates(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)))) {
			out.add((X509Certificate) cert);
		}
		return out;
	}

	private static X509Certificate parsePemCert(String pem, CertificateFactory cf) throws Exception {
		return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
	}

	private static X509Certificate parseRawBytes(String base64, CertificateFactory cf) throws Exception {
		return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(base64)));
	}

	// ── Sigstore DSSE verification ────────────────────────────────────────────

	/**
	 * Verifies a bundle against the committed root, using {@code intermediates} as an
	 * untrusted pool to build the chain from.
	 *
	 * @return the intermediates the leaf chains through, leaf-first, root excluded
	 * @throws IssuerNotFoundException when the pool has no path from the leaf to the root
	 */
	static List<X509Certificate> verifySigstoreBundle(JsonObject bundle, String expectedSha256, String version, Collection<X509Certificate> intermediates) throws Exception {
		JsonObject envelope = bundle.getAsJsonObject("dsseEnvelope");
		if (envelope == null)
			throw new IllegalArgumentException("bundle missing dsseEnvelope");

		String payloadType = envelope.get("payloadType").getAsString();
		byte[] payloadBytes = Base64.getDecoder().decode(envelope.get("payload").getAsString());
		JsonArray sigs = envelope.getAsJsonArray("signatures");
		if (sigs == null || sigs.isEmpty())
			throw new IllegalArgumentException("bundle dsseEnvelope has no signatures");
		byte[] sigBytes = Base64.getDecoder().decode(sigs.get(0).getAsJsonObject().get("sig").getAsString());

		// Extract the leaf cert from the bundle.
		X509Certificate leaf = extractLeafCert(bundle);

		// Validate at signing time — the Fulcio leaf is short-lived (10 minutes to a year,
		// depending on the signer) and long expired by the time anyone verifies it, so the
		// current time can't be used.
		Date signingTime = leaf.getNotBefore();
		leaf.checkValidity(signingTime);

		// Find the chain leaf → … → root among the pool. GitHub rotates its intermediates
		// (l2 yearly, l1 on its own schedule) and signs leaves with either level, so the issuer
		// is looked up by signature rather than assumed to be the newest certificate: an
		// attestation made under an old intermediate has to keep verifying after the rotation.
		//
		// Direct verify() instead of PKIX CertPathValidator: PKIX compares X500Principal
		// objects byte-for-byte (raw DER), and different ASN.1 string encodings of the same DN
		// produce a false "name chaining" failure even when the chain is cryptographically valid.
		List<X509Certificate> path = new ArrayList<>();
		if (!extendChain(leaf, intermediates, signingTime, path, 0))
			throw new IssuerNotFoundException("no chain from the signing cert (issuer " + leaf.getIssuerX500Principal() + ") to the GitHub Fulcio root");
		FulcioTrust.ROOT.checkValidity(signingTime);

		// Verify the leaf cert's identity claims.
		verifyCertClaims(leaf);

		// Verify the DSSE signature: ECDSA over PAE(payloadType, payload).
		verifyDsseSignature(buildPAE(payloadType, payloadBytes), sigBytes, leaf);

		// Verify the in-toto subject hash matches the jar we downloaded.
		verifySubjectHash(payloadBytes, expectedSha256, version);
		return path;
	}

	/**
	 * Depth-first search for an issuer chain from {@code cert} to the committed root through
	 * {@code pool}, appending the intermediates it passes to {@code path}. Every link is a
	 * checked signature, so the pool can be untrusted. Each intermediate must be a CA allowed
	 * to sign certificates, and valid at {@code at}.
	 */
	private static boolean extendChain(X509Certificate cert, Collection<X509Certificate> pool, Date at, List<X509Certificate> path, int depth) {
		if (isSignedBy(cert, FulcioTrust.ROOT)) {
			return true;
		}
		if (depth >= MAX_CHAIN_DEPTH) {
			return false;
		}
		for (X509Certificate ca : pool) {
			if (ca.equals(cert) || path.contains(ca) || !isUsableCa(ca, at) || !isSignedBy(cert, ca)) {
				continue;
			}
			path.add(ca);
			if (extendChain(ca, pool, at, path, depth + 1)) {
				return true;
			}
			path.remove(path.size() - 1);
		}
		return false;
	}

	private static boolean isSignedBy(X509Certificate cert, X509Certificate issuer) {
		try {
			cert.verify(issuer.getPublicKey());
			return true;
		} catch (Exception e) {
			return false;
		}
	}

	private static boolean isUsableCa(X509Certificate ca, Date at) {
		if (ca.getBasicConstraints() < 0) {
			return false;
		}
		boolean[] keyUsage = ca.getKeyUsage();
		if (keyUsage != null && !keyUsage[5]) {
			return false;
		}
		try {
			ca.checkValidity(at);
			return true;
		} catch (Exception e) {
			return false;
		}
	}

	/** Extracts the signing leaf cert from a Sigstore bundle (both v0.2 and v0.3 formats). */
	private static X509Certificate extractLeafCert(JsonObject bundle) throws Exception {
		CertificateFactory cf = CertificateFactory.getInstance("X.509");
		JsonObject verMat = bundle.getAsJsonObject("verificationMaterial");
		if (verMat == null)
			throw new IllegalArgumentException("bundle missing verificationMaterial");
		if (verMat.has("certificate")) {
			// v0.3+ format: single leaf cert under "certificate".
			byte[] der = Base64.getDecoder().decode(verMat.getAsJsonObject("certificate").get("rawBytes").getAsString());
			return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der));
		}
		if (verMat.has("x509CertificateChain")) {
			// v0.2 format: leaf is certificates[0], chain is leaf-first.
			JsonArray certs = verMat.getAsJsonObject("x509CertificateChain").getAsJsonArray("certificates");
			if (certs == null || certs.isEmpty())
				throw new IllegalArgumentException("x509CertificateChain is empty");
			byte[] der = Base64.getDecoder().decode(certs.get(0).getAsJsonObject().get("rawBytes").getAsString());
			return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der));
		}
		throw new IllegalArgumentException("no leaf certificate in verificationMaterial");
	}

	private static void verifyCertClaims(X509Certificate leaf) throws Exception {
		// SAN URI must identify an entity authorised to produce official EdenMod releases.
		// Two signers are recognised:
		//   1. GitHub Actions workflow  — SAN contains "EdenGuild/EdenMod" (the repo path)
		//   2. GitHub release service  — SAN is "https://dotcom.releases.github.com"
		//      (GitHub's own service that signs artifacts when a Release is published)
		// In both cases the attestation API endpoint is scoped to EdenGuild/EdenMod, so
		// repository provenance is already enforced before we reach this check.
		Collection<List<?>> sans = leaf.getSubjectAlternativeNames();
		if (sans == null)
			throw new SecurityException("signing cert has no SubjectAlternativeNames");
		boolean sanFound = false;
		for (List<?> san : sans) {
			if (san.size() >= 2 && (Integer) san.get(0) == 6 && san.get(1) instanceof String uri) {
				String lower = uri.toLowerCase(Locale.ROOT);
				if (lower.contains("edenguild/edenmod") || lower.contains("dotcom.releases.github.com")) {
					sanFound = true;
					break;
				}
			}
		}
		if (!sanFound) {
			StringBuilder found = new StringBuilder();
			for (List<?> san : sans) {
				if (found.length() > 0)
					found.append(", ");
				found.append("type=").append(san.size() >= 1 ? san.get(0) : "?").append(" val=").append(san.size() >= 2 ? san.get(1) : "?");
			}
			throw new SecurityException("signing cert SAN is not a recognised EdenMod signer [" + found + "]");
		}

		// Defence-in-depth: OIDC issuer extension (OID 1.3.6.1.4.1.57264.1.1), when
		// present, must indicate GitHub Actions. Release-service certs omit this extension.
		byte[] issuerExt = leaf.getExtensionValue("1.3.6.1.4.1.57264.1.1");
		if (issuerExt != null && !new String(issuerExt, StandardCharsets.UTF_8).contains("token.actions.githubusercontent.com")) {
			throw new SecurityException("signing cert OIDC issuer is not GitHub Actions");
		}
	}

	/**
	 * DSSE Pre-Authentication Encoding:
	 * {@code PAE(type, body) = "DSSEv1" SP LEN(type) SP type SP LEN(body) SP body}.
	 */
	private static byte[] buildPAE(String payloadType, byte[] payloadBytes) {
		byte[] typeBytes = payloadType.getBytes(StandardCharsets.UTF_8);
		byte[] prefix = ("DSSEv1 " + typeBytes.length + " ").getBytes(StandardCharsets.UTF_8);
		byte[] infix = (" " + payloadBytes.length + " ").getBytes(StandardCharsets.UTF_8);
		byte[] out = new byte[prefix.length + typeBytes.length + infix.length + payloadBytes.length];
		int pos = 0;
		System.arraycopy(prefix, 0, out, pos, prefix.length);
		pos += prefix.length;
		System.arraycopy(typeBytes, 0, out, pos, typeBytes.length);
		pos += typeBytes.length;
		System.arraycopy(infix, 0, out, pos, infix.length);
		pos += infix.length;
		System.arraycopy(payloadBytes, 0, out, pos, payloadBytes.length);
		return out;
	}

	private static void verifyDsseSignature(byte[] pae, byte[] sig, X509Certificate leaf) throws Exception {
		if (!(leaf.getPublicKey() instanceof ECPublicKey ecKey)) {
			throw new SecurityException("unexpected key type in signing cert: " + leaf.getPublicKey().getAlgorithm());
		}
		// Select hash algorithm from key curve size (P-256 → SHA-256, P-384 → SHA-384).
		int fieldSize = ecKey.getParams().getCurve().getField().getFieldSize();
		String algorithm = fieldSize <= 256 ? "SHA256withECDSA" : "SHA384withECDSA";
		Signature verifier = Signature.getInstance(algorithm);
		verifier.initVerify(ecKey);
		verifier.update(pae);
		if (!verifier.verify(sig))
			throw new SecurityException("DSSE signature verification failed");
	}

	private static void verifySubjectHash(byte[] payloadBytes, String expectedHex, String version) {
		JsonObject stmt = JsonParser.parseString(new String(payloadBytes, StandardCharsets.UTF_8)).getAsJsonObject();
		if (stmt.has("subject") && stmt.get("subject").isJsonArray()) {
			for (var el : stmt.getAsJsonArray("subject")) {
				JsonObject digest = el.getAsJsonObject().getAsJsonObject("digest");
				if (digest != null && expectedHex.equalsIgnoreCase(digest.has("sha256") ? digest.get("sha256").getAsString() : "")) {
					return;
				}
			}
		}
		throw new SecurityException("attestation subject hash does not match edenmod-" + version + ".jar (expected sha256=" + expectedHex + ")");
	}

	// ── Download / install helpers ────────────────────────────────────────────

	private void download(String url, Path target) throws IOException {
		try {
			HttpResponse<Path> resp = http.send(HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "EdenMod-updater").timeout(Duration.ofMinutes(2)).GET().build(), HttpResponse.BodyHandlers.ofFile(target, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING));
			if (resp.statusCode() != HTTP_OK) {
				throw new IOException("download returned HTTP " + resp.statusCode());
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("download interrupted", e);
		}
	}

	private static Path currentJar() {
		try {
			return FabricLoader.getInstance().getModContainer(MOD_ID).flatMap(c -> c.getOrigin().getPaths().stream().findFirst()).filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")).filter(Files::isRegularFile).orElse(null);
		} catch (RuntimeException e) {
			// Some origins (nested jars/dev classpath) don't expose a single path.
			return null;
		}
	}

	/** Launch the detached {@link UpdateApplier} JVM (runs after this JVM exits). */
	private void spawnSwapper(Path oldJar, Path staged, Path newJar, Path helper) {
		try {
			ProcessBuilder pb = new ProcessBuilder(javaExecutable(), "-cp", helper.toString(), "tel.eden.mod.update.UpdateApplier", oldJar.toString(), staged.toString(), newJar.toString());
			pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
			pb.redirectError(ProcessBuilder.Redirect.DISCARD);
			pb.start();
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Failed to launch the update applier", e);
		}
	}

	private static String javaExecutable() {
		Path bin = Path.of(System.getProperty("java.home", ""), "bin");
		boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
		if (windows) {
			Path javaw = bin.resolve("javaw.exe");
			if (Files.isRegularFile(javaw))
				return javaw.toString();
			Path java = bin.resolve("java.exe");
			return Files.isRegularFile(java) ? java.toString() : "javaw";
		}
		Path java = bin.resolve("java");
		return Files.isRegularFile(java) ? java.toString() : "java";
	}

	/** Best-effort removal of jars staged in {@code edenDir} by an already-applied update. */
	private static void sweepStaleStaging(Path edenDir) {
		try (java.util.stream.Stream<Path> files = Files.list(edenDir)) {
			files.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				} catch (IOException e) {
					// Possibly still locked by an in-flight applier; leave it.
				}
			});
		} catch (IOException e) {
			LOGGER.debug("Could not sweep stale update staging", e);
		}
	}
}
