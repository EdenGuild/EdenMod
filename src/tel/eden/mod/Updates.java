package tel.eden.mod;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import tel.eden.mod.chat.DiscordChatFormatter;
import tel.eden.mod.net.BridgeWebSocketClient;
import tel.eden.mod.update.UpdateChecker;
import tel.eden.mod.update.UpdateInfo;
import tel.eden.mod.update.UpdateInstaller;

/**
 * Mod updates and jar verification: the once-per-session update check, {@code /eden update},
 * the boot attestation and its one-time report to the bridge, and the notices they queue
 * until the player is in game.
 */
public final class Updates {
	private final EdenModClient mod;
	// GitHub update check: run on joining a world, at most once every RECHECK_INTERVAL_MS; the prompt
	// offers a one-click download (applied on game close) and a link to the release page.
	private static final long RECHECK_INTERVAL_MS = 6L * 60 * 60 * 1000;
	private final UpdateChecker updateChecker = new UpdateChecker();
	private final UpdateInstaller updateInstaller = new UpdateInstaller();
	private volatile UpdateInfo pendingUpdate;
	private volatile long lastUpdateCheckAt;
	private final java.util.concurrent.atomic.AtomicBoolean updateCheckRunning = new java.util.concurrent.atomic.AtomicBoolean();
	private volatile boolean updateStaged;
	private volatile boolean pendingUpdateNotification;
	// Set when the Fulcio root cert has actually expired; updates fall back to hash-only
	// and the player should update the mod as soon as possible.
	private volatile boolean pendingFulcioCertExpiredWarning;
	// Set when a mod update is available and the cert expires within 90 days; the 180-day
	// CI alarm gives plenty of runway, but we also warn in-game so players who auto-update
	// don't let the cert silently expire on versions that aren't built yet.
	private volatile boolean pendingFulcioCertExpiringSoonWarning;
	// The boot-time attestation outcome when it was not a clean pass: TAMPERED means GitHub has no
	// valid attestation for this jar (unofficial or tampered with), INCONCLUSIVE that the check could
	// not be completed (GitHub unreachable etc.). Null until the boot check has run, and after a pass.
	private volatile UpdateInstaller.BootAttestation bootAttestationProblem;
	// Guards the one-shot in-game notice for it.
	private volatile boolean bootAttestationNoticeShown;
	// Guards the one-shot report to the bridge (sent on first connect after the problem).
	private volatile boolean attestationFailureReported;

	Updates(EdenModClient mod) {
		this.mod = mod;
	}

	public tel.eden.mod.update.UpdateInfo getPendingUpdate() {
		return pendingUpdate;
	}

	/** The chat line for an update: an install prompt, or just a note when the release is for another Minecraft version. */
	private static Component updateNotice(UpdateInfo update) {
		String running = UpdateChecker.runningMinecraft();
		if (update.installableOn(running)) {
			return DiscordChatFormatter.updateAvailable(update.version(), update.pageUrl());
		}
		return DiscordChatFormatter.updateForOtherMinecraft(update.version(), update.minecraft(), running, update.pageUrl());
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildUpdateCommand() {
		return ClientCommandManager.literal("update").executes(ctx -> {
			updatePrompt(ctx.getSource());
			return 1;
		}).then(ClientCommandManager.literal("download").executes(ctx -> {
			updateDownload(ctx.getSource());
			return 1;
		}));
	}

	/** Show the update and verification notices queued before the player was in game. */
	void showUpdateNotices(Minecraft client) {
		if (pendingUpdateNotification && client.player != null) {
			pendingUpdateNotification = false;
			UpdateInfo update = pendingUpdate;
			if (update != null) {
				mod.display(() -> updateNotice(update));
			}
		}
		if (pendingFulcioCertExpiredWarning && client.player != null) {
			pendingFulcioCertExpiredWarning = false;
			mod.display(() -> Component.empty().append(Component.literal("[EdenMod] ").withStyle(ChatFormatting.RED)).append(Component.literal("CRITICAL: ").withStyle(Style.EMPTY.withColor(ChatFormatting.RED).withBold(true))).append(Component.literal("The update verification cert has expired — mod updates are no longer fully verified. " + "Please update EdenMod immediately!").withStyle(ChatFormatting.RED)));
		}
		if (pendingFulcioCertExpiringSoonWarning && client.player != null) {
			pendingFulcioCertExpiringSoonWarning = false;
			long d = UpdateChecker.fulcioCertDaysLeft();
			mod.display(() -> Component.literal("[EdenMod] WARNING: The update verification cert expires in " + d + " days — " + "run /eden update to upgrade EdenMod before Sigstore verification is lost.").withStyle(ChatFormatting.RED));
		}
		UpdateInstaller.BootAttestation problem = bootAttestationProblem;
		if (problem != null && !bootAttestationNoticeShown && client.player != null) {
			bootAttestationNoticeShown = true;
			mod.display(() -> bootAttestationNotice(problem));
		}
	}

	private static Component bootAttestationNotice(UpdateInstaller.BootAttestation problem) {
		Component prefix = Component.literal("[EdenMod] ").withStyle(ChatFormatting.RED);
		if (problem.status() == UpdateInstaller.BootAttestation.Status.INCONCLUSIVE) {
			return Component.empty().append(prefix).append(Component.literal("Could not verify this mod jar against the official EdenMod releases (" + problem.reason() + "). This is most likely a network problem and not a sign of tampering; it will be checked again next launch.").withStyle(ChatFormatting.YELLOW));
		}
		return Component.empty().append(prefix).append(Component.literal("WARNING: ").withStyle(Style.EMPTY.withColor(ChatFormatting.RED).withBold(true))).append(Component.literal("This mod jar could not be verified against any official EdenMod release — it may have been tampered with. Try restarting your game, then if the issue persists, reinstall EdenMod from the official releases. If it still remains, contact FadeDave.").withStyle(ChatFormatting.RED));
	}

	/** Verify this jar against the official releases off-thread; a failure is shown once in game. */
	void startBootVerify() {
		Thread bootVerify = new Thread(() -> {
			UpdateInstaller.BootAttestation result = updateInstaller.verifyBootAttestation();
			if (result.status() != UpdateInstaller.BootAttestation.Status.VERIFIED) {
				bootAttestationProblem = result;
			}
		}, "edenmod-boot-verify");
		bootVerify.setDaemon(true);
		bootVerify.start();
	}

	/**
	 * On joining a world: remind the player in chat of a known update, and check GitHub for a newer release unless that was
	 * done less than {@value #RECHECK_INTERVAL_MS} ms ago. So a player who relogs gets the notice every time, and one who
	 * stays logged in for days is checked again on their next login, not only on the first of the game session.
	 */
	void checkForUpdate() {
		if (pendingUpdate != null && !updateStaged) {
			pendingUpdateNotification = true;
		}
		long now = System.currentTimeMillis();
		if (now - lastUpdateCheckAt < RECHECK_INTERVAL_MS || !updateCheckRunning.compareAndSet(false, true)) {
			return;
		}
		lastUpdateCheckAt = now;
		Thread thread = new Thread(() -> {
			try {
				// Cert expiry is local — check it first, before any network call.
				long certDaysLeft = UpdateChecker.fulcioCertDaysLeft();
				boolean certExpired = certDaysLeft < 0;
				if (certExpired) {
					pendingFulcioCertExpiredWarning = true;
				}
				// A failed check looks the same as "nothing newer", so an update already known is kept.
				updateChecker.check().ifPresent(update -> {
					pendingUpdate = update;
					pendingUpdateNotification = !updateStaged;
					// Warn if the cert is about to expire but not yet expired — this update
					// will carry a fresh cert, so nudging the player to update now preserves
					// full Sigstore verification for the next update cycle.
					if (!certExpired && certDaysLeft < 90 && update.installableOn(UpdateChecker.runningMinecraft())) {
						pendingFulcioCertExpiringSoonWarning = true;
					}
				});
			} finally {
				updateCheckRunning.set(false);
			}
		}, "edenmod-update-check");
		thread.setDaemon(true);
		thread.start();
	}

	/** {@code /eden update}: show the prompt if one is pending, else re-check + report. */
	private void updatePrompt(FabricClientCommandSource source) {
		UpdateInfo cached = pendingUpdate;
		if (cached != null) {
			source.sendFeedback(updateNotice(cached));
			return;
		}
		source.sendFeedback(DiscordChatFormatter.systemLine("Checking for updates...", ChatFormatting.GREEN));
		Thread thread = new Thread(() -> {
			UpdateInfo update = updateChecker.check().orElse(null);
			if (update != null) {
				pendingUpdate = update;
				mod.display(() -> updateNotice(update));
			} else {
				String current = UpdateChecker.currentVersion();
				mod.display(() -> DiscordChatFormatter.systemLine("EdenMod is up to date" + (current == null ? "" : " (" + current + ")") + ".", ChatFormatting.GREEN));
			}
		}, "edenmod-update-check");
		thread.setDaemon(true);
		thread.start();
	}

	/** {@code /eden update download}: fetch the pending update; it applies on game close. */
	private void updateDownload(FabricClientCommandSource source) {
		UpdateInfo info = pendingUpdate;
		if (info == null) {
			source.sendFeedback(DiscordChatFormatter.systemLine("No update available. Run /eden update to check.", ChatFormatting.GOLD));
			return;
		}
		if (!info.installableOn(UpdateChecker.runningMinecraft())) {
			source.sendFeedback(DiscordChatFormatter.systemLine("EdenMod " + info.version() + " is for Minecraft " + info.minecraft() + " - since it is incompatible, it will not be installed.", ChatFormatting.GOLD));
			return;
		}
		if (updateStaged) {
			source.sendFeedback(DiscordChatFormatter.systemLine("Update already downloaded — it applies when you close the game.", ChatFormatting.GREEN));
			return;
		}
		source.sendFeedback(DiscordChatFormatter.systemLine("Downloading EdenMod " + info.version() + "...", ChatFormatting.GREEN));
		Thread thread = new Thread(() -> {
			UpdateInstaller.Result result = updateInstaller.downloadAndStage(info);
			switch (result) {
				case SCHEDULED -> {
					updateStaged = true;
					mod.display(() -> DiscordChatFormatter.systemLine("EdenMod " + info.version() + " downloaded — it applies when you close the game.", ChatFormatting.GREEN));
				}
				case NOT_INSTALLED_FROM_JAR -> mod.display(() -> DiscordChatFormatter.systemLine("Couldn't auto-update (not running from a jar). Use the link to download.", ChatFormatting.GOLD));
				case FAILED -> mod.display(() -> DiscordChatFormatter.systemLine("Update download failed. Try again in a moment. If the issue persist, update the mod manually.", ChatFormatting.RED));
				case VERIFICATION_FAILED -> mod.display(() -> DiscordChatFormatter.systemLine("EdenMod " + info.version() + " downloaded but could not be verified against the official release — try again later. If the issue persists, contact FadeDave.", ChatFormatting.RED));
			}
		}, "edenmod-update-download");
		thread.setDaemon(true);
		thread.start();
	}

	/** Report a tampered or inconclusive boot attestation to the bridge, once per session, on the first connect with a standing. */
	void reportAttestationFailure() {
		if (attestationFailureReported) {
			return;
		}
		UpdateInstaller.BootAttestation problem = bootAttestationProblem;
		if (problem != null && problem.sha() != null) {
			attestationFailureReported = true;
			BridgeWebSocketClient current = mod.socket;
			if (current != null) {
				current.sendAttestationFailure(problem.sha(), problem.status() == UpdateInstaller.BootAttestation.Status.INCONCLUSIVE ? "inconclusive" : "tampered", problem.reason());
			}
		}
	}
}
