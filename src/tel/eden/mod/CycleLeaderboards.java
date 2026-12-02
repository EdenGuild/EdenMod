package tel.eden.mod;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import tel.eden.mod.chat.DiscordChatFormatter;
import tel.eden.mod.net.BridgeWebSocketClient;

/**
 * Promotion-cycle and lifetime leaderboards: the {@code /eden cycle} command, the requests
 * behind {@link tel.eden.mod.gui.PromotionCycleScreen}, and the bridge's replies to them.
 *
 * <p>Full members only. Everything here is per session and dropped by {@link #reset()} on disconnect.
 */
public final class CycleLeaderboards {
	private final EdenModClient mod;
	private final ScheduledExecutorService scheduler;
	private volatile tel.eden.mod.net.CycleLeaderboardData.CycleSnapshot knownCycleLeaderboard;
	private volatile String cycleLeaderboardError = "";
	private volatile long cycleLeaderboardErrorAtMs;
	private final java.util.concurrent.atomic.AtomicInteger cycleLeaderboardGeneration = new java.util.concurrent.atomic.AtomicInteger();
	private volatile tel.eden.mod.net.CycleLeaderboardData.LifetimeSnapshot knownLifetimeLeaderboard;
	private volatile String lifetimeLeaderboardError = "";
	private volatile long lifetimeLeaderboardErrorAtMs;
	private final java.util.concurrent.atomic.AtomicInteger lifetimeLeaderboardGeneration = new java.util.concurrent.atomic.AtomicInteger();
	private final java.util.Map<String, tel.eden.mod.net.CycleLeaderboardData.ConcludedCycleSummary> concludedCyclesByCode = new java.util.concurrent.ConcurrentHashMap<>();

	private volatile String pendingCyclePrintCode;
	private volatile String pendingCycleGuiCode;
	private volatile LifetimeFilter pendingLifetimeFilter;
	private static final long LEADERBOARD_TIMEOUT_SECONDS = 15L;
	private final java.util.concurrent.atomic.AtomicLong cycleGuiSeq = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong cycleGuiPendingId = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong cyclePrintSeq = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong cyclePrintPendingId = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong lifetimeRequestSeq = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong lifetimeRequestPendingId = new java.util.concurrent.atomic.AtomicLong();
	private final Object cycleSendLock = new Object();
	private volatile long lastCycleQueryAtMs;
	private volatile long lastLifetimeQueryAtMs;

	CycleLeaderboards(EdenModClient mod, ScheduledExecutorService scheduler) {
		this.mod = mod;
		this.scheduler = scheduler;
	}

	/** Latest promotion-cycle leaderboard snapshot, or {@code null} before first reply. */
	public tel.eden.mod.net.CycleLeaderboardData.CycleSnapshot knownCycleLeaderboard() {
		return knownCycleLeaderboard;
	}

	/** Last cycle leaderboard error while no snapshot is loaded or within 30s, else {@code ""}. */
	public String recentCycleLeaderboardError() {
		if (cycleLeaderboardError.isEmpty()) {
			return "";
		}
		return (knownCycleLeaderboard == null || System.currentTimeMillis() - cycleLeaderboardErrorAtMs < 30_000L) ? cycleLeaderboardError : "";
	}

	/** Bumped on every cycle leaderboard snapshot or error update. */
	public int cycleLeaderboardGeneration() {
		return cycleLeaderboardGeneration.get();
	}

	/** Latest lifetime/interval leaderboard snapshot, or {@code null} before first reply. */
	public tel.eden.mod.net.CycleLeaderboardData.LifetimeSnapshot knownLifetimeLeaderboard() {
		return knownLifetimeLeaderboard;
	}

	/** Last lifetime leaderboard error while no snapshot is loaded or within 30s, else {@code ""}. */
	public String recentLifetimeLeaderboardError() {
		if (lifetimeLeaderboardError.isEmpty()) {
			return "";
		}
		return (knownLifetimeLeaderboard == null || System.currentTimeMillis() - lifetimeLeaderboardErrorAtMs < 30_000L) ? lifetimeLeaderboardError : "";
	}

	/** Bumped on every lifetime leaderboard snapshot or error update. */
	public int lifetimeLeaderboardGeneration() {
		return lifetimeLeaderboardGeneration.get();
	}

	private record LifetimeFilter(Double fromDays, Double toDays) {
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildCycleCommand() {
		return ClientCommandManager.literal("cycle").requires(source -> mod.isFullMember()).executes(ctx -> openCycleGui(null)).then(ClientCommandManager.literal("view").executes(ctx -> openCycleGui(null)).then(ClientCommandManager.argument("cycle", StringArgumentType.word()).executes(ctx -> openCycleGui(StringArgumentType.getString(ctx, "cycle"))))).then(ClientCommandManager.literal("print").executes(ctx -> printCycleSummary(ctx.getSource(), null)).then(ClientCommandManager.argument("cycle", StringArgumentType.word()).executes(ctx -> printCycleSummary(ctx.getSource(), StringArgumentType.getString(ctx, "cycle")))));
	}

	private int openCycleGui(String cycleCode) {
		if (!mod.isFullMember()) {
			return 0;
		}
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> mc.setScreen(new tel.eden.mod.gui.PromotionCycleScreen(mc.screen, mod, cycleCode)));
		return 1;
	}

	private int printCycleSummary(FabricClientCommandSource source, String cycleCode) {
		if (!mod.isFullMember()) {
			return 0;
		}
		String trimmed = (cycleCode != null && !cycleCode.isBlank()) ? cycleCode.trim() : "";
		tel.eden.mod.net.CycleLeaderboardData.ConcludedCycleSummary cached = !trimmed.isEmpty() ? concludedCyclesByCode.get(trimmed) : null;
		if (cached != null) {
			source.sendFeedback(DiscordChatFormatter.formatCyclePrint(cached));
			return 1;
		}
		tel.eden.mod.net.CycleLeaderboardData.CycleSnapshot snap = knownCycleLeaderboard;
		if (tel.eden.mod.net.CycleLeaderboardData.isHistoricalCycle(snap, trimmed)) {
			source.sendFeedback(DiscordChatFormatter.formatCyclePrint(tel.eden.mod.net.CycleLeaderboardData.summaryFromSnapshot(snap)));
			return 1;
		}
		requestCycleLeaderboard(trimmed, true);
		return 1;
	}

	/** Request promotion cycle leaderboard data (current if null/blank), debounced safely above server throttle. */
	public void requestCycleLeaderboard(String cycleCode) {
		requestCycleLeaderboard(cycleCode, false);
	}

	private void requestCycleLeaderboard(String cycleCode, boolean forPrint) {
		String target = (cycleCode != null && !cycleCode.isBlank()) ? cycleCode.trim() : "";
		long seq = forPrint ? cyclePrintSeq.incrementAndGet() : cycleGuiSeq.incrementAndGet();
		if (forPrint) {
			pendingCyclePrintCode = target;
		} else {
			pendingCycleGuiCode = target;
		}
		BridgeWebSocketClient current = mod.socket();
		if (!mod.isFullMember() || current == null || !current.isConnected()) {
			failCycleLeaderboardRequest(forPrint);
			return;
		}
		long delayMs = knownCycleLeaderboard == null && lastCycleQueryAtMs == 0L ? 0L : Math.max(0L, (lastCycleQueryAtMs + 950L) - System.currentTimeMillis());
		if (delayMs == 0L) {
			dispatchCycleLeaderboardRequest(target, seq, forPrint);
			return;
		}
		scheduleCycleLeaderboardDispatch(target, seq, forPrint, delayMs);
	}

	private void scheduleCycleLeaderboardDispatch(String cycleCode, long seq, boolean forPrint, long delayMs) {
		scheduler.schedule(() -> {
			long latest = forPrint ? cyclePrintSeq.get() : cycleGuiSeq.get();
			if (latest == seq) {
				dispatchCycleLeaderboardRequest(cycleCode, seq, forPrint);
			}
		}, delayMs, TimeUnit.MILLISECONDS);
	}

	private void dispatchCycleLeaderboardRequest(String cycleCode, long seq, boolean forPrint) {
		BridgeWebSocketClient current = mod.socket();
		if (!mod.isFullMember() || current == null || !current.isConnected()) {
			long latest = forPrint ? cyclePrintSeq.get() : cycleGuiSeq.get();
			if (latest == seq) {
				failCycleLeaderboardRequest(forPrint);
			}
			return;
		}
		long remainingCooldownMs;
		synchronized (cycleSendLock) {
			long now = System.currentTimeMillis();
			remainingCooldownMs = (lastCycleQueryAtMs + 950L) - now;
			if (remainingCooldownMs <= 0L) {
				lastCycleQueryAtMs = now;
			}
		}
		if (remainingCooldownMs > 0L) {
			scheduleCycleLeaderboardDispatch(cycleCode, seq, forPrint, remainingCooldownMs);
			return;
		}
		java.util.concurrent.atomic.AtomicLong pendingSlot = forPrint ? cyclePrintPendingId : cycleGuiPendingId;
		pendingSlot.set(seq);
		if (!forPrint) {
			cycleLeaderboardError = "";
			cycleLeaderboardErrorAtMs = 0L;
		}
		if (!current.sendCycleLeaderboardRequest(cycleCode)) {
			if (pendingSlot.compareAndSet(seq, 0)) {
				failCycleLeaderboardRequest(forPrint);
			}
			return;
		}
		scheduler.schedule(() -> {
			if (pendingSlot.compareAndSet(seq, 0)) {
				failCycleLeaderboardRequest(forPrint);
			}
		}, LEADERBOARD_TIMEOUT_SECONDS, TimeUnit.SECONDS);
	}

	private void failCycleLeaderboardRequest(boolean forPrint) {
		if (forPrint) {
			cyclePrintPendingId.set(0);
			if (pendingCyclePrintCode != null) {
				pendingCyclePrintCode = null;
				mod.display(() -> DiscordChatFormatter.systemLine("Failed to fetch cycle leaderboard", ChatFormatting.RED));
			}
			return;
		}
		cycleGuiPendingId.set(0);
		pendingCycleGuiCode = null;
		cycleLeaderboardError = "Failed to fetch cycle leaderboard";
		cycleLeaderboardErrorAtMs = System.currentTimeMillis();
		cycleLeaderboardGeneration.incrementAndGet();
	}

	/** Request lifetime or interval Raids/Wars leaderboards, debounced safely above server throttle. */
	public void requestLifetimeLeaderboard(Double fromDays, Double toDays) {
		long seq = lifetimeRequestSeq.incrementAndGet();
		pendingLifetimeFilter = new LifetimeFilter(fromDays, toDays);
		BridgeWebSocketClient current = mod.socket();
		if (!mod.isFullMember() || current == null || !current.isConnected()) {
			failLifetimeLeaderboardRequest();
			return;
		}
		long delayMs = knownLifetimeLeaderboard == null ? 0L : Math.max(0L, (lastLifetimeQueryAtMs + 950L) - System.currentTimeMillis());
		if (delayMs == 0L) {
			dispatchLifetimeLeaderboardRequest(fromDays, toDays, seq);
			return;
		}
		scheduler.schedule(() -> {
			if (lifetimeRequestSeq.get() == seq) {
				dispatchLifetimeLeaderboardRequest(fromDays, toDays, seq);
			}
		}, delayMs, TimeUnit.MILLISECONDS);
	}

	private void dispatchLifetimeLeaderboardRequest(Double fromDays, Double toDays, long seq) {
		BridgeWebSocketClient current = mod.socket();
		if (!mod.isFullMember() || current == null || !current.isConnected()) {
			if (lifetimeRequestSeq.get() == seq) {
				failLifetimeLeaderboardRequest();
			}
			return;
		}
		lifetimeRequestPendingId.set(seq);
		lastLifetimeQueryAtMs = System.currentTimeMillis();
		lifetimeLeaderboardError = "";
		lifetimeLeaderboardErrorAtMs = 0L;
		if (!current.sendLifetimeLeaderboardRequest(fromDays, toDays)) {
			if (lifetimeRequestPendingId.compareAndSet(seq, 0)) {
				failLifetimeLeaderboardRequest();
			}
			return;
		}
		scheduler.schedule(() -> {
			if (lifetimeRequestPendingId.compareAndSet(seq, 0)) {
				failLifetimeLeaderboardRequest();
			}
		}, LEADERBOARD_TIMEOUT_SECONDS, TimeUnit.SECONDS);
	}

	private void failLifetimeLeaderboardRequest() {
		lifetimeRequestPendingId.set(0);
		pendingLifetimeFilter = null;
		lifetimeLeaderboardError = "Failed to fetch leaderboard stats";
		lifetimeLeaderboardErrorAtMs = System.currentTimeMillis();
		lifetimeLeaderboardGeneration.incrementAndGet();
	}

	/** The bridge's reply to a cycle leaderboard request (or an error). */
	void onCycleLeaderboard(tel.eden.mod.net.CycleLeaderboardData.CycleSnapshot snapshot) {
		if (!mod.isFullMember()) {
			return;
		}
		if (snapshot.error() != null && !snapshot.error().isEmpty()) {
			cycleGuiPendingId.set(0);
			cyclePrintPendingId.set(0);
			pendingCycleGuiCode = null;
			String err = snapshot.error();
			cycleLeaderboardError = err;
			cycleLeaderboardErrorAtMs = System.currentTimeMillis();
			cycleLeaderboardGeneration.incrementAndGet();
			if (pendingCyclePrintCode != null) {
				pendingCyclePrintCode = null;
				mod.display(() -> DiscordChatFormatter.systemLine(err, ChatFormatting.RED));
			}
			return;
		}
		String printTarget = pendingCyclePrintCode;
		if (printTarget != null && tel.eden.mod.net.CycleLeaderboardData.matchesRequestedCycle(snapshot, printTarget)) {
			pendingCyclePrintCode = null;
			cyclePrintPendingId.set(0);
			tel.eden.mod.net.CycleLeaderboardData.ConcludedCycleSummary derived = tel.eden.mod.net.CycleLeaderboardData.summaryFromSnapshot(snapshot);
			mod.display(() -> DiscordChatFormatter.formatCyclePrint(derived));
		}
		String guiTarget = pendingCycleGuiCode;
		if (guiTarget == null && cycleGuiPendingId.get() == 0 && knownCycleLeaderboard != null) {
			return;
		}
		if (guiTarget != null && !tel.eden.mod.net.CycleLeaderboardData.matchesRequestedCycle(snapshot, guiTarget)) {
			return;
		}
		cycleGuiPendingId.set(0);
		pendingCycleGuiCode = null;
		cycleLeaderboardError = "";
		cycleLeaderboardErrorAtMs = 0L;
		knownCycleLeaderboard = snapshot;
		cycleLeaderboardGeneration.incrementAndGet();
	}

	/** The bridge's reply to a lifetime/interval leaderboard request (or an error). */
	void onLifetimeLeaderboard(tel.eden.mod.net.CycleLeaderboardData.LifetimeSnapshot snapshot) {
		if (!mod.isFullMember()) {
			return;
		}
		if (snapshot.error() != null && !snapshot.error().isEmpty()) {
			lifetimeRequestPendingId.set(0);
			pendingLifetimeFilter = null;
			lifetimeLeaderboardError = snapshot.error();
			lifetimeLeaderboardErrorAtMs = System.currentTimeMillis();
			lifetimeLeaderboardGeneration.incrementAndGet();
			return;
		}
		LifetimeFilter expected = pendingLifetimeFilter;
		if (expected != null && !tel.eden.mod.net.CycleLeaderboardData.matchesRequestedInterval(snapshot, expected.fromDays(), expected.toDays())) {
			return;
		}
		lifetimeRequestPendingId.set(0);
		pendingLifetimeFilter = null;
		lifetimeLeaderboardError = "";
		lifetimeLeaderboardErrorAtMs = 0L;
		knownLifetimeLeaderboard = snapshot;
		lifetimeLeaderboardGeneration.incrementAndGet();
	}

	/** A promotion cycle just ended: cache its summary for {@code /eden cycle print}. */
	void onCycleConcluded(tel.eden.mod.net.CycleLeaderboardData.ConcludedCycleSummary summary) {
		if (!mod.isFullMember()) {
			return;
		}
		if (summary.cycleCode() != null && !summary.cycleCode().isEmpty()) {
			concludedCyclesByCode.put(summary.cycleCode(), summary);
		}
		mod.display(() -> DiscordChatFormatter.cycleConcluded(summary.cycleCode()));
	}

	/** Drop the session's leaderboards and void every pending request; called on disconnect. */
	void reset() {
		cycleGuiSeq.incrementAndGet();
		cycleGuiPendingId.set(0);
		cyclePrintSeq.incrementAndGet();
		cyclePrintPendingId.set(0);
		lifetimeRequestSeq.incrementAndGet();
		lifetimeRequestPendingId.set(0);
		knownCycleLeaderboard = null;
		cycleLeaderboardGeneration.set(0);
		cycleLeaderboardError = "";
		cycleLeaderboardErrorAtMs = 0L;
		knownLifetimeLeaderboard = null;
		lifetimeLeaderboardGeneration.set(0);
		lifetimeLeaderboardError = "";
		lifetimeLeaderboardErrorAtMs = 0L;
		concludedCyclesByCode.clear();
		pendingCyclePrintCode = null;
		pendingCycleGuiCode = null;
		pendingLifetimeFilter = null;
		lastCycleQueryAtMs = 0L;
		lastLifetimeQueryAtMs = 0L;
	}
}
