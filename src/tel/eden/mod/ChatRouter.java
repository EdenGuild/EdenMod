package tel.eden.mod;

import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import tel.eden.mod.chat.AnnihilationParser;
import tel.eden.mod.chat.BankEvent;
import tel.eden.mod.chat.BankEventParser;
import tel.eden.mod.chat.CapturedMessage;
import tel.eden.mod.chat.ChatRelay;
import tel.eden.mod.chat.ChatReplyManager;
import tel.eden.mod.chat.DiscordChatFormatter;
import tel.eden.mod.chat.EconomyMessageFilter;
import tel.eden.mod.chat.GuildAnnounceParser;
import tel.eden.mod.chat.GuildChatParser;
import tel.eden.mod.chat.GuildEvent;
import tel.eden.mod.chat.GuildEventParser;
import tel.eden.mod.chat.GuildLevelUpParser;
import tel.eden.mod.chat.GuildReward;
import tel.eden.mod.chat.GuildRewardParser;
import tel.eden.mod.chat.LevelUp;
import tel.eden.mod.chat.LevelUpParser;
import tel.eden.mod.chat.OccurrenceSequencer;
import tel.eden.mod.chat.PlayerNameResolver;
import tel.eden.mod.chat.RaidCompletion;
import tel.eden.mod.chat.RaidCompletionParser;
import tel.eden.mod.chat.RaidPartyTracker;
import tel.eden.mod.chat.RaidReadyTracker;
import tel.eden.mod.chat.RankChange;
import tel.eden.mod.chat.RankChangeParser;
import tel.eden.mod.chat.ShoutParser;
import tel.eden.mod.chat.TerritoryDefendedEvent;
import tel.eden.mod.chat.TerritoryDefendedTracker;
import tel.eden.mod.item.DecodedItem;
import tel.eden.mod.item.ItemCardRenderer;
import tel.eden.mod.item.ItemStringDetector;
import tel.eden.mod.net.BridgeWebSocketClient;
import tel.eden.mod.war.AttackTimerMenu;
import tel.eden.mod.war.WarDPS;
import tel.eden.mod.war.WarTracker;

/**
 * Routes every incoming system-chat line: local trackers (raids, wars, Radiance, auto
 * {@code /stream}) first, then, while the bridge is up, the guild announcements it relays (raid
 * completions, bank, ranks, guild events, rewards, tomes, economy, Annihilation, territory
 * defenses, shouts, level-ups) and finally guild chat and shared item cards. Each relay keeps its
 * own cross-client dedup state here. Runs on the network thread.
 */
public final class ChatRouter {
	private final EdenModClient mod;
	private final ChatRelay chatRelay = new ChatRelay();
	private final ChatRelay raidRelay = new ChatRelay();
	private final ChatRelay rankRelay = new ChatRelay();
	private final ChatRelay guildEventRelay = new ChatRelay();
	private final ChatRelay guildAnnounceRelay = new ChatRelay();
	private final ChatRelay levelUpRelay = new ChatRelay();
	private final ChatRelay guildLevelUpRelay = new ChatRelay();
	private final ChatRelay shoutRelay = new ChatRelay();
	private final ChatRelay annihilationRelay = new ChatRelay();
	private final ChatRelay itemCardRelay = new ChatRelay();
	final TerritoryDefendedTracker territoryDefendedTracker = new TerritoryDefendedTracker();
	private final ChatRelay territoryDefendedRelay = new ChatRelay();
	// Single-shot suppression of the shout-composition preview, armed by the compose prompt.
	private long shoutPreviewSuppressUntil;
	// Decoding (Wynntils reflection) + image rendering run off the game thread.
	final ExecutorService itemCardExecutor = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "edenmod-item-card");
		t.setDaemon(true);
		return t;
	});
	// Deterministic per-occurrence index so rapid identical bank events stay distinct.
	// Short window: only the current burst counts, so stale earlier deposits can't
	// make different clients assign divergent seqs (which duplicated Discord posts).
	private final OccurrenceSequencer bankSeq = new OccurrenceSequencer(10_000L);
	// Rewards are gifted in long runs (one line per item, ~600ms apart), so use a
	// wider window than bank events to keep a whole run's seqs monotonic for counting.
	// Reward ticker packets are authoritative individual handouts. Unlike bank lines,
	// never coalesce two that arrive within 200 ms: rapid legitimate gifts must both count.
	private final OccurrenceSequencer rewardSeq = new OccurrenceSequencer(60_000L, false);
	// Matches EdenBot's 60s claim window, so two finds within a minute stay distinct.
	private final OccurrenceSequencer tomeFoundSeq = new OccurrenceSequencer(60_000L);
	// Guild-chat occurrence index: lets the backend distinguish a line legitimately
	// repeated (e.g. "d" then "d") from the same line relayed by multiple online
	// members' clients, which is clock-/arrival-skew independent (order, not time).
	private final OccurrenceSequencer chatSeq = new OccurrenceSequencer(15_000L);
	// Matches EdenBot's 60s ClaimRelay window (_RAID_DEDUP_WINDOW) so genuine repeats within a minute are not dropped.
	private final OccurrenceSequencer economySeq = new OccurrenceSequencer(60_000L);
	// Suppress a shout preview for this long after the compose prompt (bounds the rare
	// cancel-before-preview case); the single-shot consume is the real guard.
	private static final long SHOUT_PREVIEW_WINDOW_MS = 5_000L;

	ChatRouter(EdenModClient mod) {
		this.mod = mod;
	}

	/**
	 * Run Wynncraft's {@code /stream} for the auto-stream option.
	 *
	 * <p>Must be called on the client thread, where the connection is owned.
	 */
	private static void sendStreamCommand() {
		var connection = Minecraft.getInstance().getConnection();
		if (connection != null) {
			connection.sendCommand("stream");
		}
	}

	/** Called from the chat-capture mixin for every non-overlay system-chat component. */
	public void handleSystemChat(Component message) {
		PlayerNameResolver.observeMessage(message);
		mod.rewards.handleRewardFeedback(message);
		mod.guildAllyManager.onSystemChat(message.getString());
		// A real chat line breaks any in-progress Discord emblem block, so the next
		// relayed Discord message starts with a fresh shield (like guild chat).
		DiscordChatFormatter.onServerChatLine();
		if (mod.onWynncraft) {
			RaidReadyTracker.onSystemChat(message);
			tel.eden.mod.raid.WitnessCooldownTracker.onChatMessage(message);
			// War chat cues (start countdown → attendance capture; end → HUD summary)
			// work even while the bridge socket is down. Keep these deferred until after
			// this packet handler returns, alongside the rest of the client-tick state.
			String warLine = message.getString();
			Minecraft.getInstance().execute(() -> {
				WarTracker.onChat(warLine);
				if (!mod.isObserver()) {
					WarDPS.onChat(warLine);
					tel.eden.mod.war.radiance.RadianceTracker.onChat(warLine);
					tel.eden.mod.war.TerritoryLossTracker.onChat(warLine);
					tel.eden.mod.war.WarStartPingTracker.onChat(warLine, mod.config);
					AttackTimerMenu.onChat(warLine);
					tel.eden.mod.map.TerritoryManagementSession.onChatCapture(warLine, tel.eden.mod.map.TerritoryManageMapScreen.lastKnownGuildPrefix(), mod.isFullMember());
				}
			});
			// Auto /stream sits above the socket guard on purpose: it is a local
			// convenience and has nothing to do with the bridge, so it keeps working
			// while the backend is down or the player is unlinked.
			if (mod.config.autoStream && warLine.contains("Welcome to Wynncraft")) {
				Minecraft.getInstance().execute(ChatRouter::sendStreamCommand);
			}
		}
		// Entering a Wynncraft game world always sends this greeting. Use it for
		// immediate active-state detection and to keep /guild log out of class selection.
		if (mod.onWynncraft && message.getString().contains("Welcome to Wynncraft!")) {
			mod.enteredWynnGameWorld = true;
			// /class returns to a new world without a Fabric connection-JOIN event. Treat
			// its welcome exactly like a fresh query lifecycle: WynnExtras/Wynntils can
			// leave a packet-only character-selection container behind, and GuildLogSync
			// needs a new bounded startup-recovery window for it.
			mod.guildLogSync.onWorldJoin();
			territoryDefendedTracker.clear();
			tel.eden.mod.raid.WitnessCooldownTracker.reset();
			tel.eden.mod.raid.WatchedBeamTracker.reset();
			tel.eden.mod.raid.BloodPoolTracker.reset();
			tel.eden.mod.war.WarStartPingTracker.reset();
			mod.setInGameWorld(true);
		}
		BridgeWebSocketClient current = mod.socket;
		if (!mod.onWynncraft || current == null) {
			return;
		}
		if (message.getString().contains("Welcome to Wynncraft!")) {
			return;
		}
		// Guild raid completions are aqua announcements (not player chat); handle
		// them first so they are tracked rather than mistaken for guild chat.
		Optional<RaidCompletion> raid = RaidCompletionParser.parse(message);
		if (raid.isPresent()) {
			relayRaid(current, raid.get(), "parsed");
			return;
		}
		// Guild bank deposits/withdrawals — also announcements, not player chat. A
		// per-occurrence seq keeps rapid identical deposits from being deduped away.
		Optional<BankEvent> bank = BankEventParser.parse(message);
		if (bank.isPresent()) {
			BankEvent line = bank.get();
			String signature = line.action() + "|" + line.player() + "|" + line.quantity() + "|" + line.item() + "|" + line.accessTier();
			current.sendBankEvent(line.action(), line.player(), line.quantity(), line.item(), line.charges(), line.accessTier(), bankSeq.next(signature));
			return;
		}
		// Guild rank changes (promotions/demotions) — announcements, not chat.
		Optional<RankChange> rank = RankChangeParser.parse(message);
		if (rank.isPresent()) {
			RankChange line = rank.get();
			if (rankRelay.shouldSend(new CapturedMessage(line.target(), line.newRank(), line.oldRank() + ">" + line.newRank()))) {
				current.sendRankChange(line.target(), line.oldRank(), line.newRank(), line.setter());
			}
			return;
		}
		// Guild membership + alliance announcements (joins, invites, kicks, alliances).
		Optional<GuildEvent> guildEvent = GuildEventParser.parse(message);
		if (guildEvent.isPresent()) {
			GuildEvent line = guildEvent.get();
			if (guildEventRelay.shouldSend(new CapturedMessage(line.subject(), line.actor(), line.kind()))) {
				current.sendGuildEvent(line.kind(), line.actor(), line.subject());
			}
			return;
		}
		// Guild reward handouts (aspects/tomes/emeralds granted to a member). A
		// per-occurrence seq keeps a run of identical handouts distinct so the bot
		// can count them, while collapsing the same handout seen by other clients.
		Optional<GuildReward> reward = GuildRewardParser.parse(message);
		if (reward.isPresent()) {
			GuildReward line = reward.get();
			String signature = line.giver() + "|" + line.reward() + "|" + line.receiver();
			current.sendGuildReward(line.giver(), line.reward(), line.receiver(), rewardSeq.next(signature));
			return;
		}
		// A Guild Tome dropping into the reward pool, posted to the rewards log.
		if (tel.eden.mod.chat.GuildTomeFoundParser.matches(message)) {
			current.sendGuildTomeFound(tomeFoundSeq.next("guildTomeFound"));
			return;
		}
		// Territory economy/management announcements — tracked directly from chat for /manage log economy.
		if (EconomyMessageFilter.isEconomyMessage(message)) {
			EconomyMessageFilter.parseForRelay(message).ifPresent(text -> current.sendGuildEconomy(text, economySeq.next(text)));
			return;
		}
		// Annihilation world-event warning (the only advance timing signal we get).
		java.util.OptionalInt anni = AnnihilationParser.parse(message);
		if (anni.isPresent()) {
			mod.parties.markAnnihilationActive();
			int seconds = anni.getAsInt();
			if (annihilationRelay.shouldSend(new CapturedMessage("annihilation", null, String.valueOf(seconds)))) {
				current.sendAnnihilation(seconds);
			}
			return;
		}
		// Territory defense victory against an enemy attacking guild.
		Optional<TerritoryDefendedEvent> defended = territoryDefendedTracker.onChat(message);
		if (defended.isPresent()) {
			TerritoryDefendedEvent ev = defended.get();
			if (territoryDefendedRelay.shouldSend(new CapturedMessage(ev.attacker(), null, ev.territory()))) {
				current.sendTerritoryDefended(ev.territory(), ev.attacker());
				EdenModClient.LOGGER.info("Territory defended: {} against {}", ev.territory(), ev.attacker());
			}
			return;
		}
		// The compose prompt precedes a live "<name> shouts: ..." preview of an as-yet-unsent
		// shout; arm a short single-shot so that preview isn't relayed. (Handles the prompt and
		// preview arriving as separate messages or one bundled component — the check runs first.)
		if (ShoutParser.isComposePrompt(message)) {
			shoutPreviewSuppressUntil = System.currentTimeMillis() + SHOUT_PREVIEW_WINDOW_MS;
		}
		// Guild shouts, mirrored into the bridge chat channel.
		Optional<String> shout = ShoutParser.parse(message);
		if (shout.isPresent()) {
			if (System.currentTimeMillis() < shoutPreviewSuppressUntil) {
				shoutPreviewSuppressUntil = 0L; // consume: this is the preview, not a sent shout
				return;
			}
			String text = shout.get();
			if (shoutRelay.shouldSend(new CapturedMessage("shout", null, text))) {
				current.sendGuildAnnounce(text);
			}
			return;
		}
		// Level-up announcements, relayed to the bridge chat ONLY for Eden members
		// (the member list is fetched from the API on join and refreshed periodically).
		Optional<LevelUp> levelUp = LevelUpParser.parse(message);
		if (levelUp.isPresent()) {
			LevelUp lu = levelUp.get();
			mod.guildRewards.ensureFresh(EdenModClient.playerName());
			if (mod.guildRewards.isMember(lu.name()) && levelUpRelay.shouldSend(new CapturedMessage(lu.name(), null, lu.detail()))) {
				current.sendGuildAnnounce(lu.name() + " reached " + lu.detail() + "!");
			}
			return;
		}
		// Guild flavour announcements (weekly objective done, boosting) mirrored
		// into the Discord bridge chat only when the actor resolves to a real IGN.
		if (GuildAnnounceParser.parse(message).isPresent()) {
			GuildAnnounceParser.parseForRelay(message).ifPresent(text -> {
				if (guildAnnounceRelay.shouldSend(new CapturedMessage("announce", null, text))) {
					current.sendGuildAnnounce(text);
				}
			});
			return;
		}
		// Guild level-up banner ("Eden is now level N  +<reward>"), relayed verbatim
		// into the bridge chat since the reward tail differs at every level.
		Optional<String> guildLevel = GuildLevelUpParser.parse(message);
		if (guildLevel.isPresent()) {
			String text = guildLevel.get();
			if (guildLevelUpRelay.shouldSend(new CapturedMessage("guildlevel", null, text))) {
				current.sendGuildAnnounce(text);
			}
			return;
		}
		if (!GuildChatParser.looksLikeGuildChat(message)) {
			return;
		}
		// A shared Wynncraft item string (rendered to a card) may ride alongside or
		// instead of normal guild-chat text; handle it before the text relay.
		maybeRelayItemCard(current, message);
		Optional<CapturedMessage> captured = GuildChatParser.parse(message);
		if (captured.isPresent() && mod.config.warAttackTimers && !mod.isObserver()) {
			// Fold any "<territory> defense is <rating>" report (e.g. Wynntils') into the
			// attack-timer HUD as fresher intel than the scraped advancement value. Marshal
			// onto the client thread — the HUD reads chatDefenses on the render thread, and
			// this runs on the netty network thread.
			String username = captured.get().username();
			String body = captured.get().message();
			Minecraft.getInstance().execute(() -> AttackTimerMenu.intakeChat(username, body));
		}
		if (captured.isPresent() && chatRelay.shouldSend(captured.get())) {
			CapturedMessage line = captured.get();
			// 0-based: a first occurrence is seq 0, which matches what an old mod (no
			// seq field) defaults to on the backend, so mixed mod versions still dedup.
			int seq = chatSeq.next(line.username() + "|" + line.message()) - 1;
			String replyToId = ChatReplyManager.consumePendingReply(line.username(), line.message());
			current.sendGuildChat(line.username(), line.nickname(), line.message(), seq, replyToId);
		}
	}

	/** Send a parsed raid completion (local-dedup guarded), logging the outcome. */
	private void relayRaid(BridgeWebSocketClient current, RaidCompletion line, String how) {
		boolean sent = raidRelay.shouldSend(new CapturedMessage(line.raidName(), null, String.join(",", line.party())));
		// Allies are omitted from the announcement, so a short party means this was an
		// allied raid; who else was present fills in the rest. Only for a raid this
		// player was actually in — the tally is of players around us, so attaching it to
		// another group's completion would name whoever we happened to be standing near.
		boolean ownRaid = isOwnRaid(line.party());
		java.util.List<String> extras = ownRaid ? RaidPartyTracker.extraPlayers(line.party()) : java.util.List.of();
		EdenModClient.LOGGER.info("Raid {}: {} party={} extras={} aspects={} emeralds={} sr={} -> {}", how, line.raidName(), line.party(), extras, line.aspects(), line.emeralds(), line.seasonalRating(), sent ? "sent" : "deduped");
		if (sent) {
			current.sendRaidCompletion(line.party(), line.raidName(), line.aspects(), line.emeralds(), line.guildExp(), line.seasonalRating(), extras);
		}
		// One raid, one tally — dropped even when the send was deduped, or a completion
		// arriving within the retention window would inherit this raid's players.
		if (ownRaid) {
			RaidPartyTracker.reset();
			RaidReadyTracker.reset();
		}
	}

	/** Whether the local player is named in a raid completion's party. */
	private boolean isOwnRaid(java.util.List<String> party) {
		String self = EdenModClient.playerName();
		if (self == null || self.isBlank()) {
			return false;
		}
		for (String member : party) {
			if (self.equalsIgnoreCase(member)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * If this guild-chat line carries a shared Wynncraft item string, decode it (via
	 * Wynntils), render a card, and relay it to the bridge as the sender — off-thread.
	 * No-op unless enabled, Wynntils is installed, and a sender can be resolved.
	 */
	private void maybeRelayItemCard(BridgeWebSocketClient current, Component message) {
		if (!isItemDecoderAvailable()) {
			return;
		}
		Optional<ItemStringDetector.Detected> detected = ItemStringDetector.detect(message.getString());
		Optional<CapturedMessage> sender = GuildChatParser.parseSender(message);
		if (detected.isEmpty() || sender.isEmpty()) {
			return;
		}
		ItemStringDetector.Detected item = detected.get();
		CapturedMessage who = sender.get();
		// Local dedup: each system-chat line is delivered twice (netty + render thread).
		if (!itemCardRelay.shouldSend(new CapturedMessage(who.username(), null, item.itemString()))) {
			return;
		}
		itemCardExecutor.submit(() -> renderAndSendItemCard(current, who, item));
	}

	private void renderAndSendItemCard(BridgeWebSocketClient current, CapturedMessage who, ItemStringDetector.Detected item) {
		try {
			Optional<DecodedItem> decoded = decodeSharedItem(item.itemString(), item.craftedName());
			if (decoded.isEmpty()) {
				return;
			}
			DecodedItem card = decoded.get();
			String image = Base64.getEncoder().encodeToString(ItemCardRenderer.render(card));
			String overall = card.hasOverall() ? String.format(Locale.ROOT, "%.2f", card.overallPercent()) : "";
			current.sendItemCard(who.username(), who.nickname(), image, card.name() + "|" + overall);
		} catch (Exception e) {
			EdenModClient.LOGGER.warn("Failed to render/relay shared item card", e);
		}
	}

	boolean isItemDecoderAvailable() {
		try {
			Class<?> decoder = Class.forName("tel.eden.mod.item.WynntilsItemDecoder");
			Object available = decoder.getMethod("isAvailable").invoke(null);
			return available instanceof Boolean b && b;
		} catch (Throwable t) {
			EdenModClient.LOGGER.warn("Shared-item decoder unavailable", t);
			return false;
		}
	}

	@SuppressWarnings("unchecked")
	Optional<DecodedItem> decodeSharedItem(String itemString, String craftedName) {
		try {
			Class<?> decoder = Class.forName("tel.eden.mod.item.WynntilsItemDecoder");
			Object decoded = decoder.getMethod("decode", String.class, String.class).invoke(null, itemString, craftedName);
			return decoded instanceof Optional<?> optional ? (Optional<DecodedItem>) optional : Optional.empty();
		} catch (Throwable t) {
			EdenModClient.LOGGER.warn("Shared-item decoder failed to load", t);
			return Optional.empty();
		}
	}
}
