package tel.eden.mod;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import tel.eden.mod.chat.DiscordChatFormatter;
import tel.eden.mod.guild.GuildAllyManager;
import tel.eden.mod.net.AllyActivityEntry;
import tel.eden.mod.net.BridgeWebSocketClient;
import tel.eden.mod.net.WarBoardEntry;
import tel.eden.mod.net.WarCountEntry;
import tel.eden.mod.war.AttackTimerMenu;
import tel.eden.mod.war.WarTracker;

/**
 * The bridge side of guild wars: attendance reports (queued while disconnected), war counts
 * for {@code /eden wars} and the weekly HUD chip, the shared war board, and the
 * {@code /eden ally} view.
 */
public final class WarBridge {
	private final EdenModClient mod;
	private final java.util.concurrent.atomic.AtomicLong allyViewRequestId = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong allyViewPendingId = new java.util.concurrent.atomic.AtomicLong();
	/** Suppresses chat output for the next warCountsReply (background chip refresh). */
	private volatile boolean suppressNextWarCountsDisplay;
	private final java.util.concurrent.ConcurrentLinkedQueue<PendingWarReport> pendingWarReports = new java.util.concurrent.ConcurrentLinkedQueue<>();
	private long lastWeeklyWarsRefresh;

	WarBridge(EdenModClient mod) {
		this.mod = mod;
	}

	/** Detected wars not yet delivered because the socket was down; flushed on tick. */
	private record PendingWarReport(String territory, List<String> members) {
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildWarsCommand() {
		return ClientCommandManager.literal("wars").requires(mod.guildOnly).executes(ctx -> {
			requestWarCounts(ctx.getSource(), 7);
			return 1;
		}).then(ClientCommandManager.argument("days", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 365)).executes(ctx -> {
			requestWarCounts(ctx.getSource(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "days"));
			return 1;
		}));
	}

	/** Send a detected war's attendance now, or queue it until the socket is back. */
	void relayWarAttended(String territory, List<String> members) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null || !current.sendWarAttended(territory, members)) {
			pendingWarReports.add(new PendingWarReport(territory, members));
		} else {
			EdenModClient.LOGGER.info("War attended: {} ({} members)", territory, members.size());
		}
	}

	/** Flush war reports queued while disconnected and keep the weekly war-count chip fresh. */
	void onConnectedWarTick(BridgeWebSocketClient current) {
		// Flush war reports that were detected while disconnected.
		PendingWarReport pending;
		while ((pending = pendingWarReports.poll()) != null) {
			if (!current.sendWarAttended(pending.territory(), pending.members())) {
				pendingWarReports.add(pending);
				break;
			}
		}
		// Keep the weekly war-count chip fresh without spamming chat.
		if (mod.config.warWeeklyCountHud && System.currentTimeMillis() - lastWeeklyWarsRefresh > 10 * 60 * 1000L) {
			lastWeeklyWarsRefresh = System.currentTimeMillis();
			suppressNextWarCountsDisplay = true;
			current.sendWarCountsRequest(7);
		}
	}

	/** In-game {@code /eden wars}: backend-authoritative counts (matches Discord). */
	private void requestWarCounts(FabricClientCommandSource source, int days) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null) {
			source.sendFeedback(EdenModClient.notConnected());
			return;
		}
		current.sendWarCountsRequest(days);
	}

	/** Build {@code /eden ally (view | add <name> | remove <name>)}. */
	LiteralArgumentBuilder<FabricClientCommandSource> buildAllyCommand() {
		return ClientCommandManager.literal("ally").requires(mod.guildOnly).executes(ctx -> {
			requestAllyView(ctx.getSource());
			return 1;
		}).then(ClientCommandManager.literal("view").executes(ctx -> {
			requestAllyView(ctx.getSource());
			return 1;
		})).then(ClientCommandManager.literal("add").then(ClientCommandManager.argument("name", StringArgumentType.greedyString()).executes(ctx -> {
			if (!mod.isChiefOwnerOrStrategist()) {
				ctx.getSource().sendFeedback(Component.literal(tel.eden.mod.guild.GuildAllyManager.PERMISSION_ERROR).withStyle(ChatFormatting.RED));
				return 0;
			}
			mod.guildAllyManager.addAlly(StringArgumentType.getString(ctx, "name"));
			return 1;
		}))).then(ClientCommandManager.literal("remove").then(ClientCommandManager.argument("name", StringArgumentType.greedyString()).executes(ctx -> {
			if (!mod.isChiefOwnerOrStrategist()) {
				ctx.getSource().sendFeedback(Component.literal(tel.eden.mod.guild.GuildAllyManager.PERMISSION_ERROR).withStyle(ChatFormatting.RED));
				return 0;
			}
			mod.guildAllyManager.removeAlly(StringArgumentType.getString(ctx, "name"));
			return 1;
		})));
	}

	private void requestAllyView(FabricClientCommandSource source) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null) {
			source.sendFeedback(DiscordChatFormatter.systemLine("Unable to fetch ally info, try again later.", ChatFormatting.RED));
			return;
		}
		long id = allyViewRequestId.incrementAndGet();
		allyViewPendingId.set(id);
		current.sendAllyActivityRequest();
		mod.partyCommandExecutor.schedule(() -> {
			if (allyViewPendingId.compareAndSet(id, 0)) {
				mod.display(() -> DiscordChatFormatter.systemLine("Unable to fetch ally info, try again later.", ChatFormatting.RED));
			}
		}, 5, TimeUnit.SECONDS);
	}

	void onWarCounts(int days, java.util.List<WarCountEntry> entries, String requester, String color) {
		// Cache the player's own 7-day count for the HUD chip regardless of
		// who triggered the request.
		if (days == 7 && !requester.isEmpty()) {
			int own = entries.stream().filter(e -> e.name().equalsIgnoreCase(requester)).mapToInt(WarCountEntry::wars).findFirst().orElse(0);
			WarTracker.setWeeklyWars(own);
		}
		if (suppressNextWarCountsDisplay) {
			suppressNextWarCountsDisplay = false;
			return;
		}
		mod.displayColored(color, () -> DiscordChatFormatter.warCounts(days, entries, requester));
	}

	void onWarBoard(java.util.List<WarBoardEntry> entries) {
		// Marshal onto the client thread: the attack-timer maps are otherwise
		// only touched there (render + the menu scraper), so this keeps all
		// access single-threaded (this callback runs on the websocket thread).
		Minecraft.getInstance().execute(() -> AttackTimerMenu.updateBoard(entries));
	}

	void onAllyActivity(java.util.List<AllyActivityEntry> entries) {
		allyViewPendingId.set(0);
		boolean canManage = mod.isChiefOwnerOrStrategist();
		mod.display(() -> DiscordChatFormatter.allyActivity(entries, canManage));
	}
}
