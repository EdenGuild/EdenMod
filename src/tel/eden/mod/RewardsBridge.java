package tel.eden.mod;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import tel.eden.mod.chat.DiscordChatFormatter;
import tel.eden.mod.chat.GuildRewardParser;
import tel.eden.mod.chat.RewardUnavailableParser;
import tel.eden.mod.guild.GuildLogSync;
import tel.eden.mod.net.BridgeWebSocketClient;
import tel.eden.mod.net.GiveawayCandidate;
import tel.eden.mod.net.PendingEntry;
import tel.eden.mod.reward.GuildRewards;

/**
 * The bridge side of guild rewards: pending aspects/emeralds and giveaway lists for the payout
 * screens, the player's opt-out status, Chief deductions and their replies, the gift lock, and
 * the {@code /eden} reward commands. The gifting automation itself is
 * {@link tel.eden.mod.reward.GuildRewards}.
 */
public final class RewardsBridge {
	private final EdenModClient mod;
	// The in-flight giftLockAcquire's result slot: onGiftLockReply completes it (from
	// the bridge's read thread), GuildRewards.GiftLockGateway.acquire() blocks on it
	// (from the reward worker thread). At most one acquire is ever outstanding —
	// GuildRewards drives all gifting from its own single-threaded worker — so a single
	// slot (not a per-request map) is enough; a stale reply arriving after a timeout
	// already gave up just completes a future nobody is waiting on any more.
	private final java.util.concurrent.atomic.AtomicReference<CompletableFuture<String>> pendingGiftLock = new java.util.concurrent.atomic.AtomicReference<>();
	// How long GiftLockGateway.acquire() waits for a giftLockReply before treating the
	// bridge as unreachable and failing closed.
	private static final long GIFT_LOCK_TIMEOUT_SECONDS = 8;
	// Latest aspects-owed list from the backend, read by PayoutScreen on the
	// render thread. Each reply replaces the whole list, so publishing an immutable
	// one through a volatile field keeps readers from ever seeing a half-applied
	// update. The generation counter lets the screen tell "no reply yet" apart from
	// "replied with an empty list".
	private volatile java.util.List<PendingEntry> knownPendingAspects = java.util.List.of();
	private volatile String pendingAspectsError;
	// Atomic rather than a volatile int: a lost increment between two concurrent
	// replies would leave a reader's cached generation matching the live one, and
	// it would sit on a stale list believing it was current.
	private final java.util.concurrent.atomic.AtomicInteger pendingAspectsGeneration = new java.util.concurrent.atomic.AtomicInteger();
	// Emerald counterpart of the pending-aspects trio above, same shape, read by the
	// same PayoutScreen when its mode toggle is on Emeralds.
	private volatile java.util.List<PendingEntry> knownPendingEmeralds = java.util.List.of();
	private volatile String pendingEmeraldsError;
	private final java.util.concurrent.atomic.AtomicInteger pendingEmeraldsGeneration = new java.util.concurrent.atomic.AtomicInteger();
	// Same shape as the pending-aspects trio above, for AspectGiveawayScreen's member list.
	private volatile java.util.List<GiveawayCandidate> knownGiveawayCandidates = java.util.List.of();
	private volatile int giveawayStorageAspects;
	private volatile String giveawayError;
	private final java.util.concurrent.atomic.AtomicInteger giveawayGeneration = new java.util.concurrent.atomic.AtomicInteger();
	private volatile boolean pendingRewardStatus;
	private volatile long rewardStatusRequestSeq;
	private volatile long userRewardStatusRequestSeq;
	private volatile boolean pendingRewardOptOut;
	private volatile boolean pendingRewardOptOutBlocked;
	private volatile long rewardOptOutRequestSeq;
	private volatile Boolean aspectsBlockedState;
	private volatile Boolean emeraldsBlockedState;
	private volatile Boolean warpayBlockedState;
	private volatile Boolean raffleBlockedState;
	// Deduct replies carry no request id, but every one the backend can attribute echoes
	// the target and kind, which is enough to claim the matching request by name. What
	// this queue is for is the requests that get no such reply at all: a dropped socket,
	// or a payload the backend couldn't parse (the one refusal with nothing to echo).
	// Those are handed back to the Chief to settle manually, never retried.
	private final java.util.concurrent.ConcurrentLinkedQueue<PendingDeduct> pendingDeducts = new java.util.concurrent.ConcurrentLinkedQueue<>();

	RewardsBridge(EdenModClient mod) {
		this.mod = mod;
	}

	/** A deduct request sent to the backend and still waiting for its reply. */
	private record PendingDeduct(String rewardKind, String target, int displayUnits) {
	}

	/** Members owed aspects, highest first, as of the last backend reply. */
	public java.util.List<PendingEntry> knownPendingAspects() {
		return knownPendingAspects;
	}

	/** Members owed emeralds, highest first, as of the last backend reply. */
	public java.util.List<PendingEntry> knownPendingEmeralds() {
		return knownPendingEmeralds;
	}

	/** The error from the last aspects-pending reply, or {@code null} if it succeeded. */
	public String pendingAspectsError() {
		return pendingAspectsError;
	}

	/** Emerald counterpart of {@link #pendingAspectsError()}. */
	public String pendingEmeraldsError() {
		return pendingEmeraldsError;
	}

	/**
	 * Bumped on every aspects-pending reply; 0 means none has arrived yet.
	 *
	 * <p>Readers must sample this <em>before</em> reading the list, mirroring the
	 * write order below: sampling it afterwards can pair an old list with a new
	 * generation, and the reader then never notices it missed a reply.
	 */
	public int pendingAspectsGeneration() {
		return pendingAspectsGeneration.get();
	}

	/** Emerald counterpart of {@link #pendingAspectsGeneration()}. */
	public int pendingEmeraldsGeneration() {
		return pendingEmeraldsGeneration.get();
	}

	/** The current guild members for the aspect-giveaway screen, as of the last reply. */
	public java.util.List<GiveawayCandidate> knownGiveawayCandidates() {
		return knownGiveawayCandidates;
	}

	/** The guild's aspect stock as of the last giveaway reply. */
	public int giveawayStorageAspects() {
		return giveawayStorageAspects;
	}

	/** The error from the last giveaway reply, or {@code null} if it succeeded. */
	public String giveawayError() {
		return giveawayError;
	}

	/** Bumped on every giveaway reply; 0 means none has arrived yet. */
	public int giveawayGeneration() {
		return giveawayGeneration.get();
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildAspectsCommand() {
		return ClientCommandManager.literal("aspects").requires(mod.guildOnly).then(ClientCommandManager.literal("pending").executes(ctx -> {
			requestAspectsPending(ctx.getSource());
			return 1;
		})).then(ClientCommandManager.literal("optout").executes(ctx -> toggleRewardOptOut("aspects", true)).then(ClientCommandManager.argument("enabled", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(ctx -> toggleRewardOptOut("aspects", com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "enabled"))))).then(ClientCommandManager.literal("optin").executes(ctx -> toggleRewardOptOut("aspects", false))).then(ClientCommandManager.literal("status").executes(ctx -> queryRewardStatus()));
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildEmeraldsCommand() {
		return ClientCommandManager.literal("emeralds").requires(mod.guildOnly).then(ClientCommandManager.literal("optout").executes(ctx -> toggleRewardOptOut("emeralds", true)).then(ClientCommandManager.argument("enabled", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(ctx -> toggleRewardOptOut("emeralds", com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "enabled"))))).then(ClientCommandManager.literal("optin").executes(ctx -> toggleRewardOptOut("emeralds", false))).then(ClientCommandManager.literal("status").executes(ctx -> queryRewardStatus()));
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildWarpayCommand() {
		return ClientCommandManager.literal("warpay").requires(mod.guildOnly).executes(ctx -> queryRewardStatus()).then(ClientCommandManager.literal("optout").executes(ctx -> toggleRewardOptOut("warpay", true)).then(ClientCommandManager.argument("enabled", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(ctx -> toggleRewardOptOut("warpay", com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "enabled"))))).then(ClientCommandManager.literal("optin").executes(ctx -> toggleRewardOptOut("warpay", false))).then(ClientCommandManager.literal("status").executes(ctx -> queryRewardStatus()));
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildRaffleCommand() {
		return ClientCommandManager.literal("raffle").requires(mod.guildOnly).executes(ctx -> queryRewardStatus()).then(ClientCommandManager.literal("optout").executes(ctx -> toggleRewardOptOut("raffle", true)).then(ClientCommandManager.argument("enabled", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(ctx -> toggleRewardOptOut("raffle", com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "enabled"))))).then(ClientCommandManager.literal("optin").executes(ctx -> toggleRewardOptOut("raffle", false))).then(ClientCommandManager.literal("status").executes(ctx -> queryRewardStatus()));
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildRewardsCommand() {
		return ClientCommandManager.literal("rewards").requires(mod.guildOnly).executes(ctx -> queryRewardStatus()).then(ClientCommandManager.literal("status").executes(ctx -> queryRewardStatus()));
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildLogScanCommand() {
		return ClientCommandManager.literal("logscan").requires(mod.guildOnly).executes(ctx -> scanLog(ctx.getSource()));
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildDumpCommand() {
		return ClientCommandManager.literal("dump").requires(mod.guildOnly).then(ClientCommandManager.argument("member", StringArgumentType.word()).suggests(mod::suggestMembers).executes(ctx -> dumpEmeralds(ctx.getSource(), StringArgumentType.getString(ctx, "member"))));
	}

	/** The gift lock, held through the bridge for the length of a gift run. */
	GuildRewards.GiftLockGateway giftLockGateway() {
		return new GuildRewards.GiftLockGateway() {
			@Override
			public String acquire() {
				BridgeWebSocketClient current = mod.socket;
				if (current == null) {
					return "not connected to the bridge";
				}
				CompletableFuture<String> future = new CompletableFuture<>();
				pendingGiftLock.set(future);
				if (!current.sendGiftLockAcquire()) {
					pendingGiftLock.compareAndSet(future, null);
					return "not connected to the bridge";
				}
				try {
					return future.get(GIFT_LOCK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
				} catch (Exception e) {
					pendingGiftLock.compareAndSet(future, null);
					return "no response from the bridge";
				}
			}

			@Override
			public void release() {
				BridgeWebSocketClient current = mod.socket;
				if (current != null) {
					current.sendGiftLockRelease();
				}
			}
		};
	}

	/** Cached opt-out state for aspects ({@code null} when not yet loaded). */
	public Boolean aspectsBlocked() {
		return aspectsBlockedState;
	}

	/** Cached opt-out state for emeralds ({@code null} when not yet loaded). */
	public Boolean emeraldsBlocked() {
		return emeraldsBlockedState;
	}

	/** Cached opt-out state for warpay ({@code null} when not yet loaded). */
	public Boolean warpayBlocked() {
		return warpayBlockedState;
	}

	/** Cached opt-out state for the promotion-cycle raid raffle ({@code null} when not yet loaded). */
	public Boolean raffleBlocked() {
		return raffleBlockedState;
	}

	/** Refresh reward opt-out flags quietly in the background (used when opening the Members panel). */
	public void requestStatusSilent() {
		queryRewardStatus(true);
	}

	/** Toggle a reward/raffle opt-out flag from UI controls, printing normal chat confirmation on reply. */
	public int setRewardOptOut(String kind, boolean blocked) {
		return toggleRewardOptOut(kind, blocked);
	}

	int queryRewardStatus() {
		return queryRewardStatus(false);
	}

	int queryRewardStatus(boolean silent) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null || !current.isConnected()) {
			if (!silent) {
				mod.displayDirect(() -> Component.literal("[Eden] Failed to fetch reward status").withStyle(ChatFormatting.RED));
			}
			return 0;
		}
		long seq = ++rewardStatusRequestSeq;
		pendingRewardStatus = true;
		if (!silent) {
			userRewardStatusRequestSeq = seq;
		}
		current.sendRewardStatusRequest();
		if (!silent) {
			java.util.concurrent.CompletableFuture.delayedExecutor(4, java.util.concurrent.TimeUnit.SECONDS).execute(() -> {
				Minecraft client = Minecraft.getInstance();
				if (client != null) {
					client.execute(() -> {
						if (rewardStatusRequestSeq == seq && pendingRewardStatus) {
							pendingRewardStatus = false;
							mod.displayDirect(() -> Component.literal("[Eden] Failed to fetch reward status").withStyle(ChatFormatting.RED));
						}
					});
				}
			});
		}
		return 1;
	}

	private int toggleRewardOptOut(String kind, boolean blocked) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null || !current.isConnected()) {
			String warning = blocked ? "Failed to opt out of rewards" : "Failed to opt in to rewards";
			mod.displayDirect(() -> Component.literal("[Eden] " + warning).withStyle(ChatFormatting.RED));
			return 0;
		}
		Boolean known = blockedStateFor(kind);
		if (known != null && known == blocked) {
			String verb = blocked ? "opted out of" : "opted in to";
			String source = optOutSourceText(kind);
			mod.displayDirect(() -> Component.literal("[Eden] You are already " + verb + " " + kind + " from " + source).withStyle(ChatFormatting.YELLOW));
			return 0;
		}
		long seq = ++rewardOptOutRequestSeq;
		pendingRewardOptOut = true;
		pendingRewardOptOutBlocked = blocked;
		if (!current.sendRewardOptOutRequest(kind, blocked)) {
			pendingRewardOptOut = false;
			String warning = blocked ? "Failed to opt out of rewards" : "Failed to opt in to rewards";
			mod.displayDirect(() -> Component.literal("[Eden] " + warning).withStyle(ChatFormatting.RED));
			return 0;
		}
		java.util.concurrent.CompletableFuture.delayedExecutor(4, java.util.concurrent.TimeUnit.SECONDS).execute(() -> {
			Minecraft client = Minecraft.getInstance();
			if (client != null) {
				client.execute(() -> {
					if (rewardOptOutRequestSeq == seq && pendingRewardOptOut) {
						pendingRewardOptOut = false;
						String warning = blocked ? "Failed to opt out of rewards" : "Failed to opt in to rewards";
						mod.displayDirect(() -> Component.literal("[Eden] " + warning).withStyle(ChatFormatting.RED));
					}
				});
			}
		});
		return 1;
	}

	private void requestAspectsPending(FabricClientCommandSource source) {
		// Warm the rank cache so the payout table can show ranks straight away; the
		// screen itself issues the backend request from its init().
		mod.guildRewards.ensureFresh(EdenModClient.playerName());
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> mc.setScreen(new tel.eden.mod.gui.PayoutScreen(mc.screen, mod)));
	}

	/** Build {@code /eden gift <member> <aspect|emerald|tome> <amount>} (Chiefs only). */
	LiteralArgumentBuilder<FabricClientCommandSource> buildGiftCommand() {
		return ClientCommandManager.literal("gift").requires(mod.guildOnly).then(ClientCommandManager.argument("member", StringArgumentType.word()).suggests(mod::suggestMembers).then(giftTypeArg("aspect", GuildRewards.RewardType.ASPECT)).then(giftTypeArg("emerald", GuildRewards.RewardType.EMERALD)).then(giftTypeArg("tome", GuildRewards.RewardType.TOME)));
	}

	private LiteralArgumentBuilder<FabricClientCommandSource> giftTypeArg(String literal, GuildRewards.RewardType type) {
		return ClientCommandManager.literal(literal).then(ClientCommandManager.argument("amount", IntegerArgumentType.integer(1)).executes(ctx -> giftReward(ctx.getSource(), StringArgumentType.getString(ctx, "member"), type, IntegerArgumentType.getInteger(ctx, "amount"))));
	}

	/** Build {@code /eden deduct <aspects|emeralds> <member> <amount>} (Chiefs only). */
	LiteralArgumentBuilder<FabricClientCommandSource> buildDeductCommand() {
		return ClientCommandManager.literal("deduct").requires(mod.guildOnly).then(deductKindArg("aspects")).then(deductKindArg("emeralds"));
	}

	private LiteralArgumentBuilder<FabricClientCommandSource> deductKindArg(String kind) {
		// The bound matches the backend's own validation, so an out-of-range amount is
		// rejected by the command parser instead of making a doomed round trip.
		return ClientCommandManager.literal(kind).then(ClientCommandManager.argument("member", StringArgumentType.word()).suggests(mod::suggestMembers).then(ClientCommandManager.argument("amount", IntegerArgumentType.integer(1, 100_000)).executes(ctx -> deductReward(ctx.getSource(), kind, StringArgumentType.getString(ctx, "member"), IntegerArgumentType.getInteger(ctx, "amount")))));
	}

	private int deductReward(FabricClientCommandSource source, String rewardKind, String member, int amount) {
		mod.guildRewards.ensureFresh(EdenModClient.playerName());
		// Courtesy check only — the backend authorises by the linked account either way.
		// Skipped while the member list is still loading, so a cold rank cache can't refuse a
		// Chief; the unknown-member case is likewise left to the backend, whose view of
		// the guild is fresher than the cached member list.
		if (!mod.guildRewards.memberNames().isEmpty() && !mod.guildRewards.isChief()) {
			source.sendFeedback(Component.literal("Only guild Chiefs can deduct pending rewards.").withStyle(ChatFormatting.RED));
			return 0;
		}
		if (mod.socket == null) {
			source.sendFeedback(EdenModClient.notConnected());
			return 0;
		}
		sendDeduct(rewardKind, member, amount);
		return 1;
	}

	private int giftReward(FabricClientCommandSource source, String member, GuildRewards.RewardType type, int amount) {
		if (!ensureRewardsReady(source)) {
			return 0;
		}
		showGiftProgress(type.name().charAt(0) + type.name().substring(1).toLowerCase(java.util.Locale.ROOT) + " Gift");
		mod.guildRewards.gift(member, type, amount);
		return 1;
	}

	private int dumpEmeralds(FabricClientCommandSource source, String member) {
		if (!ensureRewardsReady(source)) {
			return 0;
		}
		showGiftProgress("Emerald Dump");
		mod.guildRewards.dumpEmeralds(member);
		return 1;
	}

	/**
	 * {@code /eden logscan}: a Chief or Owner reads the General Guild Log (five pages)
	 * and uploads it, behind a blocking progress screen with a Cancel button. Stops by
	 * itself after 90 seconds or when cancelled.
	 */
	private int scanLog(FabricClientCommandSource source) {
		if (!ensureRewardsReady(source)) {
			return 0;
		}
		if (!mod.guildRewards.isChief()) {
			source.sendFeedback(Component.literal("Only Chiefs and Owners can scan the Guild Log.").withStyle(net.minecraft.ChatFormatting.RED));
			return 0;
		}
		if (mod.socket == null) {
			source.sendFeedback(Component.literal("Not connected to the bridge, so there is nowhere to upload the log to.").withStyle(net.minecraft.ChatFormatting.RED));
			return 0;
		}
		if (mod.guildRewards.isGiftInProgress() || mod.guildLogSync.isBusy()) {
			source.sendFeedback(Component.literal("The Guild Log is already being read — try again in a moment.").withStyle(net.minecraft.ChatFormatting.YELLOW));
			return 0;
		}
		Minecraft mc = Minecraft.getInstance();
		tel.eden.mod.gui.GiftProgressScreen progress = new tel.eden.mod.gui.GiftProgressScreen("Guild Log Scan", mod.guildLogSync::requestCancel);
		showProgressScreen(progress);
		long started = System.currentTimeMillis();
		mod.guildLogSync.scanWholeLog(progress::onProgress).whenComplete((rows, error) -> {
			boolean cancelled = Integer.valueOf(GuildLogSync.CANCELLED).equals(rows) || mod.guildLogSync.isCancelRequested();
			progress.onDone();
			mc.execute(() -> {
				if (cancelled) {
					source.sendFeedback(Component.literal("Guild Log scan cancelled.").withStyle(net.minecraft.ChatFormatting.YELLOW));
				} else if (error != null) {
					EdenModClient.LOGGER.warn("Guild log scan failed after {}ms", System.currentTimeMillis() - started, error);
					source.sendFeedback(Component.literal("Guild Log scan failed: " + error.getMessage()).withStyle(net.minecraft.ChatFormatting.RED));
				} else if (rows > 0) {
					source.sendFeedback(Component.literal("Guild Log scan finished: " + rows + " rows uploaded in " + Math.round((System.currentTimeMillis() - started) / 1000.0) + "s.").withStyle(net.minecraft.ChatFormatting.GREEN));
				} else {
					source.sendFeedback(Component.literal("Guild Log scan did not run: the log could not be opened.").withStyle(net.minecraft.ChatFormatting.RED));
				}
			});
		});
		return 1;
	}

	/** Show the blocking gift-progress screen and attach it as the run's listener, before submitting the run. */
	private void showGiftProgress(String title) {
		tel.eden.mod.gui.GiftProgressScreen progress = new tel.eden.mod.gui.GiftProgressScreen(title, mod.guildRewards);
		mod.guildRewards.setProgressListener(progress);
		showProgressScreen(progress);
	}

	private void showProgressScreen(tel.eden.mod.gui.GiftProgressScreen progress) {
		Minecraft mc = Minecraft.getInstance();
		// Deferred, not immediate: this runs from inside chat command dispatch, which
		// itself is inside ChatScreen's own send-and-close handling — a same-tick
		// setScreen() here loses the race against that close and gets silently
		// overwritten back to null (see requestAspectsPending for the same pattern).
		// isDone() guards the (unlikely but possible) case of an extremely fast run
		// already finishing before this deferred call runs — see GiftProgressScreen's
		// own isDone() doc for why that would otherwise leave the screen stuck open.
		mc.execute(() -> {
			if (!progress.isDone()) {
				mc.setScreen(progress);
			}
		});
	}

	/** Send one deliberate manual deduction request, falling back to chat guidance when offline. */
	private void sendDeduct(String rewardKind, String target, int displayUnits) {
		BridgeWebSocketClient current = mod.socket;
		PendingDeduct entry = new PendingDeduct(rewardKind, target, displayUnits);
		// Queue before sending: the reply arrives on the websocket thread and would
		// otherwise be able to overtake the bookkeeping for its own request.
		pendingDeducts.add(entry);
		// A live client whose socket is mid-reconnect drops the send silently, so an
		// unsent request must not be left outstanding — it would be answered by some
		// later request's reply.
		if (current == null || !current.sendRewardDeductRequest(rewardKind, target, displayUnits, true)) {
			pendingDeducts.remove(entry);
			mod.displayDirect(() -> DiscordChatFormatter.systemLine("Not connected to the bridge — deduct " + target + "'s " + displayUnits + " pending " + rewardKind + " by hand:", ChatFormatting.RED));
			mod.displayDirect(() -> GuildRewards.manageResetFallbackLine(rewardKind, target, displayUnits));
			return;
		}
		// Announce the request, not just its answer: a reply can be slow, refused, or
		// never come at all, and without this line those cases are indistinguishable
		// from the deduction never having been attempted.
		mod.displayDirect(() -> DiscordChatFormatter.systemLine("Sent deduction of " + displayUnits + " " + rewardKind + " for " + target + "...", ChatFormatting.GOLD));
	}

	/**
	 * Remove the outstanding request a successful reply answers, if still queued.
	 * Returns whether one was found — only a manual /rewardDeduct ever queues an
	 * entry (see sendDeduct), so this doubles as "was this reply to a manual request".
	 */
	private boolean claimPendingDeduct(String target, String rewardKind) {
		for (PendingDeduct entry : pendingDeducts) {
			if (entry.target().equalsIgnoreCase(target) && entry.rewardKind().equals(rewardKind)) {
				pendingDeducts.remove(entry);
				return true;
			}
		}
		return false;
	}

	/** Gate the reward commands to Wynncraft and ensure the member list is loaded. */
	private boolean ensureRewardsReady(FabricClientCommandSource source) {
		if (!mod.onWynncraft) {
			source.sendFeedback(Component.literal("Guild rewards are only available on Wynncraft.").withStyle(net.minecraft.ChatFormatting.RED));
			return false;
		}
		mod.guildRewards.ensureFresh(EdenModClient.playerName());
		if (mod.guildRewards.memberNames().isEmpty()) {
			if (mod.guildRewards.lastRefreshFailed()) {
				source.sendFeedback(Component.literal("Couldn't load guild data: Wynncraft's API isn't responding. Rewards are paused until it does — try again in a minute.").withStyle(net.minecraft.ChatFormatting.RED));
			} else {
				source.sendFeedback(Component.literal("Fetching guild data — try again in a moment.").withStyle(net.minecraft.ChatFormatting.YELLOW));
			}
			return false;
		}
		return true;
	}

	/**
	 * Hand every deduct still awaiting a reply back to the Chief, naming each one and
	 * what became of it ({@code reason} completes "<player>'s N aspects ..."). Retrying
	 * isn't safe — the backend may well have applied a request whose reply went missing
	 * — so an unanswered deduct is always settled by hand.
	 */
	void handBackOutstandingDeducts(String reason) {
		for (PendingDeduct stale = pendingDeducts.poll(); stale != null; stale = pendingDeducts.poll()) {
			PendingDeduct entry = stale;
			mod.displayDirect(() -> DiscordChatFormatter.systemLine(entry.target() + "'s " + entry.displayUnits() + " " + entry.rewardKind() + " " + reason + " — check and reset if needed:", ChatFormatting.RED));
			mod.displayDirect(() -> GuildRewards.manageResetFallbackLine(entry.rewardKind(), entry.target(), entry.displayUnits()));
		}
	}

	/**
	 * Feed reward success/rejection packets into the gift driver. Called for both normal
	 * system chat and overlay/ticker packets, independently of bridge connectivity.
	 */
	public void handleRewardFeedback(Component message) {
		if (!mod.onWynncraft) {
			return;
		}
		if (RewardUnavailableParser.matches(message)) {
			mod.guildRewards.onRewardUnavailable();
			return;
		}
		if (RewardUnavailableParser.isOutOfStock(message)) {
			mod.guildRewards.onRewardOutOfStock();
			return;
		}
		GuildRewardParser.parse(message).ifPresent(mod.guildRewards::onConfirmedReward);
	}

	void onAspectsPending(java.util.List<PendingEntry> entries, String error, String color) {
		// Rendered by PayoutScreen rather than chat; sort here so every
		// reader sees the biggest debts first.
		java.util.List<PendingEntry> sorted = new ArrayList<>(entries);
		sorted.sort(java.util.Comparator.comparingInt(PendingEntry::amount).reversed());
		// Generation last: it is the reader's signal that the other two
		// fields are the ones belonging to this reply.
		knownPendingAspects = java.util.List.copyOf(sorted);
		pendingAspectsError = (error == null || error.isEmpty()) ? null : error;
		pendingAspectsGeneration.incrementAndGet();
	}

	void onEmeraldsPending(java.util.List<PendingEntry> entries, String error, String color) {
		java.util.List<PendingEntry> sorted = new ArrayList<>(entries);
		sorted.sort(java.util.Comparator.comparingInt(PendingEntry::amount).reversed());
		knownPendingEmeralds = java.util.List.copyOf(sorted);
		pendingEmeraldsError = (error == null || error.isEmpty()) ? null : error;
		pendingEmeraldsGeneration.incrementAndGet();
	}

	void onAspectGiveaway(java.util.List<GiveawayCandidate> candidates, int storageAspects, String error, String color) {
		// Generation last, same reasoning as onAspectsPending above.
		knownGiveawayCandidates = java.util.List.copyOf(candidates);
		giveawayStorageAspects = storageAspects;
		giveawayError = (error == null || error.isEmpty()) ? null : error;
		giveawayGeneration.incrementAndGet();
	}

	void onRewardStatus(boolean aspectsBlocked, boolean emeraldsBlocked, boolean warpayBlocked, boolean raffleBlocked, int pendingAspects, long pendingEmeralds, long pendingWarpay, String error, String color) {
		pendingRewardStatus = false;
		boolean wasUserRequest = (userRewardStatusRequestSeq == rewardStatusRequestSeq);
		if (error != null && !error.isEmpty()) {
			if (wasUserRequest) {
				mod.displayDirect(() -> Component.literal("[Eden] Failed to fetch reward status").withStyle(ChatFormatting.RED));
			}
			return;
		}
		aspectsBlockedState = aspectsBlocked;
		emeraldsBlockedState = emeraldsBlocked;
		warpayBlockedState = warpayBlocked;
		raffleBlockedState = raffleBlocked;
		if (!wasUserRequest) {
			return;
		}
		long le = pendingEmeralds / 4096;
		long warpayLe = pendingWarpay / 4096;
		mod.displayDirect(() -> Component.literal("[Eden] Rewards Status:\n").withStyle(ChatFormatting.GOLD).append(Component.literal(" • Aspects: ").withStyle(ChatFormatting.GRAY)).append(Component.literal(aspectsBlocked ? "Opted Out" : "Opted In").withStyle(aspectsBlocked ? ChatFormatting.RED : ChatFormatting.GREEN)).append(Component.literal(" (" + pendingAspects + " pending)\n").withStyle(ChatFormatting.YELLOW)).append(Component.literal(" • Emeralds: ").withStyle(ChatFormatting.GRAY)).append(Component.literal(emeraldsBlocked ? "Opted Out" : "Opted In").withStyle(emeraldsBlocked ? ChatFormatting.RED : ChatFormatting.GREEN)).append(Component.literal(" (" + le + " LE pending)\n").withStyle(ChatFormatting.YELLOW)).append(Component.literal(" • Warpay: ").withStyle(ChatFormatting.GRAY)).append(Component.literal(warpayBlocked ? "Opted Out" : "Opted In").withStyle(warpayBlocked ? ChatFormatting.RED : ChatFormatting.GREEN)).append(Component.literal(" (" + warpayLe + " LE pending)\n").withStyle(ChatFormatting.YELLOW)).append(Component.literal(" • Raffle: ").withStyle(ChatFormatting.GRAY)).append(Component.literal(raffleBlocked ? "Opted Out" : "Opted In").withStyle(raffleBlocked ? ChatFormatting.RED : ChatFormatting.GREEN)));
	}

	void onRewardOptOutReply(String rewardKind, boolean blocked, String error, String color) {
		pendingRewardOptOut = false;
		if (error != null && !error.isEmpty()) {
			if (error.contains("already")) {
				mod.displayColoredDirect(color != null && !color.isEmpty() ? color : "FFFF55", () -> Component.literal("[Eden] " + error).withStyle(ChatFormatting.YELLOW));
				return;
			}
			boolean wasOptOut = blocked || pendingRewardOptOutBlocked;
			String warning = wasOptOut ? "Failed to opt out of rewards" : "Failed to opt in to rewards";
			mod.displayDirect(() -> Component.literal("[Eden] " + warning).withStyle(ChatFormatting.RED));
			return;
		}
		if ("aspects".equalsIgnoreCase(rewardKind)) {
			aspectsBlockedState = blocked;
		} else if ("emeralds".equalsIgnoreCase(rewardKind)) {
			emeraldsBlockedState = blocked;
		} else if ("warpay".equalsIgnoreCase(rewardKind)) {
			warpayBlockedState = blocked;
		} else if ("raffle".equalsIgnoreCase(rewardKind)) {
			raffleBlockedState = blocked;
		}
		String verb = blocked ? "opted out of" : "opted in to";
		String source = optOutSourceText(rewardKind);
		mod.displayDirect(() -> Component.literal("[Eden] You are now " + verb + " " + rewardKind + " from " + source).withStyle(blocked ? ChatFormatting.RED : ChatFormatting.GREEN));
	}

	void onRewardDeductReply(String target, String rewardKind, int amount, int remaining, String error, String color) {
		if (error != null && !error.isEmpty()) {
			mod.displayColoredDirect(color, () -> DiscordChatFormatter.systemLine("Couldn't deduct pending rewards: " + error, ChatFormatting.RED));
			if (!target.isEmpty()) {
				// The refusal echoes what was attempted, so the request it
				// answers is known outright — no need to infer it from the queue.
				claimPendingDeduct(target, rewardKind);
				mod.displayDirect(() -> GuildRewards.manageResetFallbackLine(rewardKind, target, amount));
			} else {
				// The one refusal that can't echo anything: the backend couldn't
				// parse the request, so it has no target to name and we can't
				// tell which one it was. That means a bug in what this mod sends,
				// so treat the whole batch as unsettled rather than guess.
				handBackOutstandingDeducts("were not deducted");
			}
			return;
		}
		// Claim by target rather than by position: a reply that goes missing
		// then costs one stale entry instead of shifting every later reply onto
		// the wrong player. Only a manual /rewardDeduct queues an entry here, so
		// this also tells us whether to confirm in chat: an automatic payout
		// already gets one summary line from the batch itself, so a
		// "Confirmed ... remaining" line per member on top of that is just noise.
		boolean wasManualRequest = claimPendingDeduct(target, rewardKind);
		if (wasManualRequest) {
			mod.displayColoredDirect(color, () -> DiscordChatFormatter.systemLine("Confirmed " + amount + " " + rewardKind + " deduction for " + target + " — " + remaining + " remaining.", ChatFormatting.GREEN));
		}
	}

	void onGiftLockReply(boolean granted, String error, String holder, int retryAfterSeconds) {
		// Completes whatever GiftLockGateway.acquire() call is currently
		// blocked waiting on it; a reply arriving after that call already
		// timed out just completes a future nobody reads any more.
		CompletableFuture<String> future = pendingGiftLock.getAndSet(null);
		if (future != null) {
			future.complete(granted ? null : (error == null || error.isEmpty() ? "denied" : error));
		}
	}

	/** Forget the opt-out flags the bridge reported; they are re-read on the next connect. */
	void clearOptOutState() {
		aspectsBlockedState = null;
		emeraldsBlockedState = null;
		warpayBlockedState = null;
		raffleBlockedState = null;
	}

	private Boolean blockedStateFor(String kind) {
		if ("aspects".equalsIgnoreCase(kind)) {
			return aspectsBlockedState;
		}
		if ("emeralds".equalsIgnoreCase(kind)) {
			return emeraldsBlockedState;
		}
		if ("warpay".equalsIgnoreCase(kind)) {
			return warpayBlockedState;
		}
		if ("raffle".equalsIgnoreCase(kind)) {
			return raffleBlockedState;
		}
		return null;
	}

	private static String optOutSourceText(String kind) {
		if ("warpay".equalsIgnoreCase(kind)) {
			return "guild wars.";
		}
		if ("raffle".equalsIgnoreCase(kind)) {
			return "the promotion-cycle raid raffle.";
		}
		return "guild raids.";
	}
}
