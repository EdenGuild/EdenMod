package tel.eden.mod;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import tel.eden.mod.chat.DiscordChatFormatter;
import tel.eden.mod.net.BridgeWebSocketClient;
import tel.eden.mod.net.WikiReplyData;

/**
 * The {@code /eden wiki} lookup: request pacing, the newest-request-wins guard, and the
 * bridge's reply. Full members and travelers alike; state is per session.
 */
public final class WikiLookup {
	private final EdenModClient mod;
	private final java.util.concurrent.atomic.AtomicLong wikiRequestSeq = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong wikiPendingId = new java.util.concurrent.atomic.AtomicLong();
	private volatile long lastWikiQueryAtMs;
	private static final long WIKI_CLIENT_COOLDOWN_MS = 1000L;

	WikiLookup(EdenModClient mod) {
		this.mod = mod;
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildWikiCommand() {
		return ClientCommandManager.literal("wiki").executes(ctx -> {
			ctx.getSource().sendFeedback(DiscordChatFormatter.systemLine("Usage: /eden wiki <item or page name>", ChatFormatting.YELLOW));
			return 0;
		}).then(ClientCommandManager.argument("query", StringArgumentType.greedyString()).executes(ctx -> requestWiki(ctx.getSource(), StringArgumentType.getString(ctx, "query"))));
	}

	private int requestWiki(FabricClientCommandSource source, String rawQuery) {
		String query = rawQuery == null ? "" : rawQuery.trim();
		if (query.isEmpty()) {
			source.sendFeedback(DiscordChatFormatter.systemLine("Usage: /eden wiki <item or page name>", ChatFormatting.YELLOW));
			return 0;
		}
		if (query.length() > 200) {
			source.sendFeedback(DiscordChatFormatter.systemLine("Wiki query is too long (max 200 characters).", ChatFormatting.RED));
			return 0;
		}
		BridgeWebSocketClient current = mod.socket;
		if (current == null || !current.isConnected()) {
			source.sendFeedback(EdenModClient.notConnected());
			return 0;
		}
		long now = System.currentTimeMillis();
		if (now - lastWikiQueryAtMs < WIKI_CLIENT_COOLDOWN_MS) {
			source.sendFeedback(DiscordChatFormatter.systemLine("Wait a moment before searching the wiki again.", ChatFormatting.YELLOW));
			return 0;
		}
		long id = wikiRequestSeq.incrementAndGet();
		wikiPendingId.set(id);
		if (!current.sendWikiRequest(query, id)) {
			wikiPendingId.compareAndSet(id, 0);
			source.sendFeedback(current.isConnected() ? DiscordChatFormatter.systemLine("Wiki lookup requires member or traveler access.", ChatFormatting.RED) : EdenModClient.notConnected());
			return 0;
		}
		lastWikiQueryAtMs = now;
		mod.partyCommandExecutor.schedule(() -> {
			if (wikiPendingId.compareAndSet(id, 0)) {
				mod.display(() -> DiscordChatFormatter.systemLine("Wiki lookup timed out, try again later.", ChatFormatting.RED));
			}
		}, 10, TimeUnit.SECONDS);
		return 1;
	}

	void onWikiReply(WikiReplyData reply) {
		long rid = reply.requestId();
		if (rid > 0) {
			if (!wikiPendingId.compareAndSet(rid, 0)) {
				return;
			}
		} else {
			wikiPendingId.set(0);
		}
		mod.display(() -> DiscordChatFormatter.wikiReply(reply));
	}

	/** A world join drops the pending lookup, so its late reply is ignored. */
	void onWorldJoin() {
		wikiPendingId.set(0);
	}

	/** Void every pending lookup; called on disconnect. */
	void reset() {
		wikiRequestSeq.incrementAndGet();
		wikiPendingId.set(0);
	}
}
