package tel.eden.mod.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import tel.eden.mod.EdenLogger;
import tel.eden.mod.chat.PlayerNameResolver;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.guild.GuildLogEvent;
import tel.eden.mod.guild.GuildManageSnapshot;

/**
 * Raw-WebSocket client to the bridge backend.
 *
 * <p>Refuses to connect over non-TLS; proves the connection via a Mojang session
 * challenge/response (no bearer token); reconnects with exponential backoff while
 * running; forwards inbound
 * {@code discordMessage} events to a sink and sends captured guild chat outbound.
 */
public final class BridgeWebSocketClient {
	private static final EdenLogger LOGGER = EdenLogger.get();
	private static final int MAX_BACKOFF_SECONDS = 60;
	private static final int MAX_SESSION_VERIFY_RETRIES = 3;
	// The bridge's nonce: 16 random bytes, hex-encoded. Nothing else is worth answering.
	private static final Pattern SERVER_NONCE_PATTERN = Pattern.compile("[0-9a-fA-F]{32}");
	private static final String JOIN_ID_PREFIX = "eden-bridge-auth-v2:";
	private static final int JOIN_ID_CHARS = 40;
	/** Sent in {@code authResponse}: from 2 on, the Mojang join uses {@link #joinId}, not the raw nonce. */
	private static final int AUTH_VERSION = 2;
	/**
	 * Capability names this build understands. Declared to the server; never
	 * offered back. Kept as reusable feature-flag infrastructure even when
	 * empty — do not remove this mechanism just because no flag currently needs
	 * it (the last one, "guildLogSync", was retired once the server-side code
	 * that checked for it was removed).
	 */
	private static final java.util.Set<String> SUPPORTED_FEATURES = java.util.Set.of("traveler");

	/** Callbacks for inbound bridge events (delivered off the game thread). */
	public interface MessageSink {
		// Every display method takes an optional {@code color} ("RRGGBB", "" for none):
		// when set, the backend wants the whole rendered line painted in that colour, so
		// message colours can be retuned server-side without shipping a new mod.

		/**
		 * A relayed Discord message. {@code replyTo}/{@code replyExcerpt} are non-empty
		 * when the Discord message was a reply (the replied-to author and a short quote).
		 */
		default void onDiscordMessage(String author, String content, String replyTo, String replyExcerpt, String color) {
			onDiscordMessage(author, content, replyTo, replyExcerpt, color, null);
		}

		void onDiscordMessage(String author, String content, String replyTo, String replyExcerpt, String color, String messageId);

		/** A bridge user just logged in (presence notice). */
		void onLoginNotice(String username, String color);

		/** A bridge user fully disconnected (presence notice). */
		void onLogoutNotice(String username, String color);

		/** Response to a {@code /eden online} request: the connected bridge users. */
		void onOnlineList(java.util.List<String> users, String color);

		/**
		 * Response to {@code /eden aspects pending}: each member's pending aspects, or
		 * an {@code error} (e.g. not a Chief) when the request was refused.
		 */
		void onAspectsPending(java.util.List<PendingEntry> entries, String error, String color);

		/** Emerald counterpart of {@link #onAspectsPending} — real (not Liquid Emerald) units. */
		void onEmeraldsPending(java.util.List<PendingEntry> entries, String error, String color);

		/**
		 * Response to an {@code aspectGiveawayRequest}: the whole current member list (the
		 * screen filters it) plus the guild's current aspect stock, or an {@code error}
		 * (e.g. not a Chief) when the request was refused.
		 */
		void onAspectGiveaway(java.util.List<GiveawayCandidate> candidates, int storageAspects, String error, String color);

		/** Response to an in-game reward status query. */
		default void onRewardStatus(boolean aspectsBlocked, boolean emeraldsBlocked, boolean warpayBlocked, int pendingAspects, long pendingEmeralds, long pendingWarpay, String error, String color) {
		}

		/** Response to an in-game reward opt-out/in request. */
		default void onRewardOptOutReply(String rewardKind, boolean blocked, String error, String color) {
		}

		/**
		 * Response to a {@code rewardDeductRequest}: on success {@code error} is empty
		 * and target/kind/amount/remaining carry the display-unit values the backend
		 * applied. On failure only {@code error} is set — the reply carries no target,
		 * kind or amount, so the caller has to remember what it asked for.
		 */
		void onRewardDeductReply(String target, String rewardKind, int amount, int remaining, String error, String color);

		/**
		 * Response to a {@code giftLockAcquire}: {@code granted} says whether the caller
		 * may (continue to) drive the in-game gifting automation. A refusal carries
		 * {@code error}; when refused because another Chief already holds it, {@code
		 * holder} names them and {@code retryAfterSeconds} is an upper bound on how long
		 * until their hold's own inactivity timeout would free it.
		 */
		void onGiftLockReply(boolean granted, String error, String holder, int retryAfterSeconds);

		/** A raid party changed state ({@code open}/{@code join}/{@code full}/etc.). */
		void onPartyUpdate(String event, String actor, PartyInfo party, String color);

		/** Response to a {@code /eden party list} request: the open raid parties. */
		void onPartyList(java.util.List<PartyInfo> parties, String color);

		/** A short result line for a party action the player just took in-game. */
		void onPartyFeedback(String message, String color);

		/** Party configuration update (e.g. Festival Minigames toggle, Annihilation active). */
		default void onPartyConfig(boolean festivalEnabled, boolean annihilationActive) {
		}

		/** Feedback on game commands (e.g. cooldown). */
		void onGameFeedback(String message, String color);

		/**
		 * The bridge server rejected the connection. {@code code} is either the
		 * application-level error code from the server ({@code "version_rejected"},
		 * {@code "not_member"}) or {@code "http_<status>"} for a rejection at the
		 * HTTP handshake itself (e.g. a proxy or outage, not the mod's session).
		 */
		void onConnectionRejected(String code);

		/**
		 * A pill bridge line (Quick Reactions, {@code /eden cf}/{@code diceroll}, daily
		 * announcements): a pill labelled {@code label}, then {@code content}.
		 * {@code colorHex} is an optional {@code "RRGGBB"} override; empty means the
		 * default gold. {@code bold} makes a message that needs to stand out further
		 * than color alone (e.g. the storage-nearly-full warning). {@code own} is the
		 * bot's {@code self} flag: the line is about this player (their own event win).
		 */
		void onPillMessage(String label, String content, String colorHex, boolean bold, boolean own);

		/**
		 * Offline mail the bot held for this player ({@code mailDelivery}), sent when the
		 * player enters a world or when mail arrives while they're in one. Ids already
		 * shown this session can repeat; ack every id with {@link #sendMailAck} so the
		 * bot marks them delivered.
		 */
		void onMailDelivery(java.util.List<MailEntry> mails);

		/**
		 * Response to a {@code warCountsRequest}: per-member war counts over the last
		 * {@code days} days (backend-authoritative, same source as the Discord
		 * {@code /eden wars}). {@code requester} is this player's username so their
		 * own row can be highlighted/cached.
		 */
		void onWarCounts(int days, java.util.List<WarCountEntry> entries, String requester, String color);

		/** Response to an {@code allyActivityRequest}: allies ordered by inactivity. */
		void onAllyActivity(java.util.List<AllyActivityEntry> entries);

		/**
		 * The live war board changed: each attacked territory's scraped defence rating
		 * (from someone's {@code /guild attack} menu) and who is heading there. A full
		 * snapshot — replace, don't merge, the who's-going state.
		 */
		void onWarBoard(java.util.List<WarBoardEntry> entries);

		/** An online Eden member sent a 1-to-1 Radiance link request. */
		default void onRadianceRequest(String sender, int tier) {
		}

		/** A 1-to-1 Radiance link was established with {@code partner}. */
		default void onRadianceLinked(String partner, int partnerTier, boolean mutual) {
		}

		/** A 1-to-1 Radiance link with {@code partner} was disconnected. */
		default void onRadianceDisconnected(String partner, boolean initiatedBySelf) {
		}

		/** Current Radiance link status pushed on connect or status request. */
		default void onRadianceStatus(String state, String partner, int partnerTier) {
		}

		/** Feedback message for a Radiance command or expired/denied request. */
		default void onRadianceFeedback(boolean ok, String message) {
		}

		/** Your linked Radiance partner broadcasted a Radiance cast. */
		default void onRadianceCast(String sender, String senderUuid, int tier, long remainingMs, long timestamp) {
		}

		/** A raid party member or group peer reported an Athanatic Witness kill. */
		default void onWitnessKill(String sender, String senderUuid, long timestamp) {
		}

		/** A raid party member's Shaman Acolyte Blood Pool: {@code pct} of a {@code cap} of 80 to 160 in steps of 10. */
		default void onBloodPool(String sender, String senderUuid, int pct, int cap) {
		}

		/** A Light Tower guide's own position (or {@code guiding} false: they stopped), sent to this crystal holder only. */
		default void onLightGuide(String sender, String senderUuid, boolean guiding, double x, double y, double z) {
		}

		/** TCC Room 2 Labyrinth position from party member. */
		default void onTccMapPos(String sender, String senderUuid, double x, double y, double z, float yaw, boolean isWings) {
		}

		/** TCC Room 2 Golem defeated notice. */
		default void onTccGolemDefeated(String sender, String golemId) {
		}

		/** TCC Room 2 Exit reached notice. */
		default void onTccExitReached(String sender, String path, double x, double z) {
		}

		/** Long-event mission state snapshot (or error notice). */
		default void onLongEventState(LongEventState state, boolean hasSnapshot) {
		}

		/** Response to a {@code longEventRewardsRequest}. */
		default void onLongEventRewards(int pendingLe, String error) {
		}

		/**
		 * The Mojang session was verified ({@code authOk}); {@code linked} and
		 * {@code member} report this player's backend standing. Both true means full
		 * bridge access (begin the session); otherwise the socket stays open with no
		 * guild access and the mod should prompt the player (link / not in the guild).
		 * {@code guildRank} (e.g. "Chief") and {@code discordRank} (e.g. "Senate") are
		 * empty strings when not applicable.
		 */
		void onAuthStatus(boolean linked, boolean member, boolean traveler, String guildRank, String discordRank);

		/** A traveler-chat line from the game or Discord side. */
		default void onTravelerChat(String author, String content, String source, String tier, String color, String replyTo, String replyExcerpt, String messageId, String item) {
		}

		/** Promotion cycle leaderboard snapshot (current or archived cycle). */
		default void onCycleLeaderboard(CycleLeaderboardData.CycleSnapshot snapshot) {
		}

		/** Lifetime or custom-interval leaderboard snapshot with cycle podium finishes. */
		default void onLifetimeLeaderboard(CycleLeaderboardData.LifetimeSnapshot snapshot) {
		}

		/** Broadcast sent when a promotion cycle finishes and finalizes. */
		default void onCycleConcluded(CycleLeaderboardData.ConcludedCycleSummary summary) {
		}

		/** Reply to an in-game {@code /eden wiki} lookup. */
		default void onWikiReply(WikiReplyData reply) {
		}

		/** Fired when the WebSocket closes or errors out before reconnecting. */
		default void onSocketDisconnected() {
		}
	}

	/**
	 * Proves the connecting player holds a live Minecraft session (the v2 Mojang
	 * handshake). Given a {@code serverId} it performs a Mojang {@code joinServer} for
	 * the current account and returns the IGN to report; the bridge then confirms that
	 * server-side via {@code hasJoined}. The access token goes only to Mojang, never to
	 * the bridge. The id is derived from the bridge's nonce ({@link #joinId}), never the
	 * nonce itself, so the bridge cannot choose what Mojang records.
	 */
	public interface SessionAuthenticator {
		/** Complete {@code joinServer} for {@code serverId}; return the IGN to report. */
		String joinServer(String serverId) throws Exception;
	}

	private final URI uri;
	private final String modVersion;
	private final MessageSink sink;
	private final SessionAuthenticator authenticator;
	private final HttpClient http = TlsPolicy.newHttpClientBuilder().build();
	private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "eden-bridge-ws");
		t.setDaemon(true);
		return t;
	});

	private volatile WebSocket socket;
	private volatile boolean authenticated = false;
	// Set from authOk and reset with `authenticated`; gates every outbound frame (OutboundPolicy).
	private volatile OutboundPolicy.Standing standing = OutboundPolicy.Standing.UNKNOWN;
	// Tail of the serialized outbound send queue — see enqueueSend().
	private CompletableFuture<?> sendChain = CompletableFuture.completedFuture(null);
	private volatile boolean running;
	private int backoffSeconds = 1;
	private boolean reconnectScheduled;
	private final AtomicBoolean authChallengeSeen = new AtomicBoolean(false);
	private volatile String pendingAuthUsername;
	private int sessionVerifyRetries = 0;

	private BridgeWebSocketClient(URI uri, String modVersion, MessageSink sink, SessionAuthenticator authenticator) {
		this.uri = uri;
		this.modVersion = modVersion;
		this.sink = sink;
		this.authenticator = authenticator;
	}

	/**
	 * Create a client for {@code backendBaseUrl} (an https:// URL). Connects to the
	 * Mojang-authenticated {@code /ws/v2} endpoint; the server verifies the Minecraft
	 * session and reports standing via {@link MessageSink#onAuthStatus} (on
	 * {@code authOk}). {@code authenticator} answers the server's session challenge.
	 *
	 * @throws IllegalArgumentException if the URL is not https (TLS is required)
	 */
	public static BridgeWebSocketClient create(String backendBaseUrl, String modVersion, MessageSink sink, SessionAuthenticator authenticator) {
		String base = backendBaseUrl.strip();
		if (!base.startsWith("https://")) {
			throw new IllegalArgumentException("bridge backend must be https (refusing non-TLS)");
		}
		String wss = "wss://" + base.substring("https://".length());
		if (wss.endsWith("/")) {
			wss = wss.substring(0, wss.length() - 1);
		}
		return new BridgeWebSocketClient(URI.create(wss + "/ws/v2"), modVersion, sink, authenticator);
	}

	/** Start connecting (and keep reconnecting until {@link #close()}). */
	public synchronized void start() {
		if (running) {
			return;
		}
		running = true;
		connect();
	}

	/** Stop the client and close the socket. */
	public synchronized void close() {
		running = false;
		WebSocket current = socket;
		socket = null;
		authenticated = false;
		standing = OutboundPolicy.Standing.UNKNOWN;
		if (current != null) {
			current.sendClose(WebSocket.NORMAL_CLOSURE, "client closing");
		}
		scheduler.shutdownNow();
	}

	/** Whether the WebSocket connection is currently active and authenticated. */
	public boolean isConnected() {
		return socket != null && authenticated;
	}

	/**
	 * Queue {@code text} to send on {@code ws}, serialized against every other send.
	 * {@code WebSocket.sendText} allows only one outstanding send at a time, but sends
	 * land here from several different threads (the gifting worker thread, the network
	 * thread relaying guild chat, the session-auth thread, ...) — without this, a race
	 * between two of them throws or silently drops whichever one loses, with no
	 * exception and no server-side trace, since the frame never actually goes out.
	 * Chaining instead of blocking keeps every caller non-blocking; {@code handle}
	 * swallows a prior failure so one bad send can't wedge every send after it.
	 */
	private synchronized boolean enqueueSend(WebSocket ws, JsonObject obj) {
		if (!OutboundPolicy.allowed(standing, get(obj, "type"))) {
			return false;
		}
		String text = obj.toString();
		sendChain = sendChain.handle((v, ex) -> null).thenCompose(ignored -> ws.sendText(text, true));
		return true;
	}

	/** Send one captured guild-chat line to the backend. */
	public void sendGuildChat(String username, String nickname, String message, int seq) {
		sendGuildChat(username, nickname, message, seq, null);
	}

	/** Send one captured guild-chat line to the backend, optionally referencing a replied-to Discord message. */
	public void sendGuildChat(String username, String nickname, String message, int seq, String replyToMessageId) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "wynnMessage");
		obj.addProperty("username", username);
		if (nickname != null && !nickname.isEmpty()) {
			obj.addProperty("nickname", nickname);
		}
		obj.addProperty("message", message);
		obj.addProperty("seq", seq);
		if (replyToMessageId != null && !replyToMessageId.isEmpty()) {
			obj.addProperty("replyToMessageId", replyToMessageId);
		}
		enqueueSend(current, obj);
	}

	/**
	 * Relay the guild's alliance list, read whole from the in-game Diplomacy menu. The
	 * backend replaces its stored list with this, so it is only ever sent for a menu the
	 * mod parsed in full.
	 *
	 * @return whether the message was queued on a connected socket
	 */
	public boolean sendGuildAlliances(java.util.List<String> guilds, java.util.List<String> guildTags) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "guildAlliances");
		// Names and tags travel as two arrays paired by position; the backend drops the tags
		// outright if the lengths disagree rather than mislabelling a guild.
		JsonArray names = new JsonArray();
		for (String guild : guilds) {
			names.add(guild);
		}
		JsonArray tags = new JsonArray();
		for (String tag : guildTags) {
			tags.add(tag);
		}
		obj.add("guilds", names);
		obj.add("tags", tags);
		return enqueueSend(current, obj);
	}

	/** Report one typed root Guild Manage snapshot — season/weekly/territory status, surfaced on "Eden Standings". */
	public void sendGuildManageStatus(GuildManageSnapshot snapshot) {
		WebSocket current = socket;
		if (current == null || snapshot == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "guildManageStatus");
		obj.addProperty("version", 1);
		if (snapshot.seasonNumber() != null) {
			obj.addProperty("seasonNumber", snapshot.seasonNumber());
		}
		if (snapshot.seasonEndsIn() != null) {
			obj.addProperty("seasonEndsIn", snapshot.seasonEndsIn());
		}
		if (snapshot.seasonRating() != null) {
			obj.addProperty("seasonRating", snapshot.seasonRating());
		}
		if (snapshot.seasonPosition() != null) {
			obj.addProperty("seasonPosition", snapshot.seasonPosition());
		}
		if (snapshot.weeklyCompleted() != null) {
			obj.addProperty("weeklyCompleted", snapshot.weeklyCompleted());
		}
		if (snapshot.weeklyGoal() != null) {
			obj.addProperty("weeklyGoal", snapshot.weeklyGoal());
		}
		if (snapshot.territoryCount() != null) {
			obj.addProperty("territoryCount", snapshot.territoryCount());
		}
		if (snapshot.srPerHour() != null) {
			obj.addProperty("srPerHour", snapshot.srPerHour());
		}
		enqueueSend(current, obj);
	}

	/**
	 * Report a raid completion. {@code extraPlayers} is a ranked shortlist of players seen
	 * around this client during the raid that the announcement did not name — candidates
	 * for the allied guild members Wynncraft omits. Only a client that was in the raid can
	 * observe them, so the backend deliberately keeps them out of its cross-client
	 * consensus (nobody else can corroborate what they never saw), verifies each against
	 * the alliance list, and uses the survivors only to complete the party for display.
	 */
	public void sendRaidCompletion(java.util.List<String> party, String raidName, int aspects, int emeralds, String guildExp, Integer seasonalRating, java.util.List<String> extraPlayers) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "raidCompletion");
		JsonArray members = new JsonArray();
		for (String member : party) {
			members.add(member);
		}
		obj.add("party", members);
		if (!extraPlayers.isEmpty()) {
			JsonArray extras = new JsonArray();
			for (String extra : extraPlayers) {
				extras.add(extra);
			}
			obj.add("extraPlayers", extras);
		}
		obj.addProperty("raidName", raidName);
		obj.addProperty("aspects", aspects);
		obj.addProperty("emeralds", emeralds);
		obj.addProperty("guildExp", guildExp);
		if (seasonalRating != null) {
			obj.addProperty("seasonalRating", seasonalRating);
		}
		enqueueSend(current, obj);
	}

	/** Send one parsed guild rank change to the backend. */
	public void sendRankChange(String target, String oldRank, String newRank, String setter) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "rankChange");
		obj.addProperty("target", target);
		obj.addProperty("oldRank", oldRank);
		obj.addProperty("newRank", newRank);
		obj.addProperty("setter", setter);
		enqueueSend(current, obj);
	}

	/** Tell the backend this player just started a bridge session (for login notices). */
	public void sendLogin() {
		sendType("login");
	}

	/** Ask the backend who is currently connected to the bridge. */
	public void sendOnlineRequest() {
		sendType("onlineRequest");
	}

	/** Ask the backend for each member's pending aspects (Chiefs only). */
	public void sendAspectsPendingRequest() {
		sendType("aspectsPendingRequest");
	}

	/** Ask the backend for each member's pending emeralds (Chiefs only). */
	public void sendEmeraldsPendingRequest() {
		sendType("emeraldsPendingRequest");
	}

	/** Ask the backend for caller's own pending rewards and opt-out status. */
	public void sendRewardStatusRequest() {
		sendType("rewardStatusRequest");
	}

	/** Ask the backend to toggle caller's opt-out status for aspects or emeralds. */
	public static JsonObject rewardOptOutPayload(String rewardKind, boolean blocked) {
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "rewardOptOutRequest");
		obj.addProperty("rewardKind", rewardKind);
		obj.addProperty("blocked", blocked);
		return obj;
	}

	/** Ask the backend to toggle caller's opt-out status for aspects or emeralds. */
	public boolean sendRewardOptOutRequest(String rewardKind, boolean blocked) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = rewardOptOutPayload(rewardKind, blocked);
		return enqueueSend(current, obj);
	}

	/** Ask the backend for the member list + aspect stock for the giveaway screen (Chiefs only). */
	public void sendAspectGiveawayRequest() {
		sendType("aspectGiveawayRequest");
	}

	/**
	 * Ask the backend to deduct {@code amount} pending rewards from {@code target}
	 * as a deliberate manual correction (Chiefs only; the backend authorises by this connection's
	 * verified guild rank, established at the {@code /ws/v2} handshake). The amount
	 * is in the same display units the Discord side shows, not internal sub-units.
	 * Returns false when the socket is down (mid-reconnect included), so the caller can
	 * offer the manual route instead of waiting for a reply that will never come.
	 */
	public boolean sendRewardDeductRequest(String rewardKind, String target, int amount, boolean manual) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "rewardDeductRequest");
		obj.addProperty("rewardKind", rewardKind);
		obj.addProperty("target", target);
		obj.addProperty("amount", amount);
		if (manual) {
			obj.addProperty("source", "manual");
		}
		return enqueueSend(current, obj);
	}

	/**
	 * Ask the backend for exclusive use of the in-game gifting automation (Chiefs
	 * only) — see {@link MessageSink#onGiftLockReply}. Also doubles as a renewal: a
	 * call from whoever already holds it just extends the hold rather than being
	 * refused as "already held". Returns false when the socket is down, so the
	 * caller can fail closed instead of waiting for a reply that will never come.
	 */
	public boolean sendGiftLockAcquire() {
		return sendTypeIfConnected("giftLockAcquire");
	}

	/**
	 * Tell the backend a gifting run has ended (success, failure, or interruption),
	 * releasing the lock if this player holds it. Best-effort and fire-and-forget:
	 * the lock also auto-expires server-side, so a socket that's already down here
	 * needs no special handling — that case is exactly what the expiry is for.
	 */
	public void sendGiftLockRelease() {
		sendType("giftLockRelease");
	}

	private boolean sendTypeIfConnected(String type) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", type);
		return enqueueSend(current, obj);
	}

	/** Open a new party in-game for the given label (raid name, Annihilation, or Festival). */
	public void sendPartyOpen(String raid, int maxSize, String note, int filled, boolean ally, String world, java.util.List<String> members) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "partyOpen");
		obj.addProperty("raid", raid);
		obj.addProperty("size", maxSize);
		if (note != null && !note.isBlank()) {
			obj.addProperty("note", note);
		}
		if (filled > 0) {
			obj.addProperty("filled", filled);
		}
		if (ally) {
			obj.addProperty("ally", true);
		}
		if (world != null && !world.isBlank()) {
			obj.addProperty("world", world);
		}
		if (members != null && !members.isEmpty()) {
			com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
			for (String m : members) {
				arr.add(m);
			}
			obj.add("members", arr);
		}
		enqueueSend(current, obj);
	}

	public void sendPartyOpen(String raid, int maxSize, String note, int filled, boolean ally, String world) {
		sendPartyOpen(raid, maxSize, note, filled, ally, world, java.util.List.of());
	}

	public void sendPartyOpen(String raid, int maxSize, String note, int filled) {
		sendPartyOpen(raid, maxSize, note, filled, false, "");
	}

	/** Join the open raid party with the given id. */
	public void sendPartyJoin(int id) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "partyJoin");
		obj.addProperty("id", id);
		enqueueSend(current, obj);
	}

	public void sendPartyAllyToggle(boolean ally) {
		sendPartyManage("ally", ally ? "true" : "false", ally ? 1 : 0, "");
	}

	/** Leave a raid party ({@code null} id = whichever party you are in). */
	public void sendPartyLeave(Integer id) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "partyLeave");
		if (id != null) {
			obj.addProperty("id", id);
		}
		enqueueSend(current, obj);
	}

	/** Ask the backend for the list of open raid parties. */
	public void sendPartyList() {
		sendType("partyList");
	}

	/** Manage an active raid party (note, filled, add, remove). */
	public void sendPartyManage(String action, String text, int value, String ign) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "partyManage");
		obj.addProperty("action", action);
		if (text != null && !text.isEmpty()) {
			obj.addProperty("text", text);
		}
		if (value > 0) {
			obj.addProperty("value", value);
		}
		if (ign != null && !ign.isEmpty()) {
			obj.addProperty("ign", ign);
		}
		enqueueSend(current, obj);
	}

	/** Send a traveler-chat line (members and travelers). */
	public boolean sendTravelerChat(String content, String replyToMessageId) {
		return sendTravelerChat(content, replyToMessageId, null, null);
	}

	/** Send a traveler-chat line with a shared item's rendered card (base64 PNG) and raw share string, both optional. */
	public boolean sendTravelerChat(String content, String replyToMessageId, String imageBase64, String itemShare) {
		WebSocket current = socket;
		JsonObject obj = travelerChatPayload(content, replyToMessageId);
		if (imageBase64 != null) {
			obj.addProperty("image", imageBase64);
		}
		if (itemShare != null) {
			obj.addProperty("item", itemShare);
		}
		return current != null && enqueueSend(current, obj);
	}

	/** Tell the backend whether to deliver traveler chat, which game lines to show, and whether to keep own login/streaks private. */
	public boolean sendTravelerPrefs(boolean chat, String games, boolean hideLogin) {
		WebSocket current = socket;
		return current != null && enqueueSend(current, travelerPrefsPayload(chat, games, hideLogin));
	}

	/** The {@code games} value for travelerPrefs: members choose guild/all/off, travelers all/off. */
	public static String gamesPref(boolean traveler, BridgeConfig.MemberGames memberGames, boolean travelerGames) {
		if (traveler) {
			return travelerGames ? "all" : "off";
		}
		return memberGames.name().toLowerCase(java.util.Locale.ROOT);
	}

	static JsonObject travelerChatPayload(String content, String replyToMessageId) {
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "travelerChat");
		obj.addProperty("content", content);
		if (replyToMessageId != null && !replyToMessageId.isEmpty()) {
			obj.addProperty("replyToMessageId", replyToMessageId);
		}
		return obj;
	}

	static JsonObject travelerPrefsPayload(boolean chat, String games, boolean hideLogin) {
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "travelerPrefs");
		obj.addProperty("chat", chat);
		obj.addProperty("games", games);
		obj.addProperty("hideLogin", hideLogin);
		return obj;
	}

	/** Ask the backend to flip a coin and announce who flipped it + the result. */
	public void sendCoinflip() {
		sendType("coinflip");
	}

	/** Ask the backend to roll a die and announce who rolled it + the result. */
	public void sendDiceroll() {
		sendType("diceroll");
	}

	// TCC Room 2 relays are scoped to the raid party each message carries. Every builder
	// returns null without a party and nothing is sent: a party-less message would give the
	// backend nobody to scope it to, and other raid groups must never see it.

	/**
	 * Broadcast this player's Blood Pool to their raid party. A negative {@code pct} (no
	 * pool) sends only the party, which keeps this player matchable as a recipient.
	 */
	public void sendBloodPool(int pct, int cap, java.util.List<String> partyMembers) {
		sendTcc(bloodPoolPayload(pct, cap, partyMembers));
	}

	static JsonObject bloodPoolPayload(int pct, int cap, java.util.List<String> partyMembers) {
		JsonArray party = partyArray(partyMembers);
		if (party == null) {
			return null;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "bloodPool");
		if (pct >= 0) {
			obj.addProperty("pct", pct);
			obj.addProperty("max", cap);
		}
		obj.add("party", party);
		return obj;
	}

	/** Claim (or drop) the Light Tower crystal holder role, so guides' positions reach this player. */
	public void sendLightHolder(boolean holding, java.util.List<String> partyMembers) {
		sendTcc(lightHolderPayload(holding, partyMembers));
	}

	static JsonObject lightHolderPayload(boolean holding, java.util.List<String> partyMembers) {
		JsonArray party = partyArray(partyMembers);
		if (party == null) {
			return null;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "lightHolder");
		obj.addProperty("active", holding);
		obj.add("party", party);
		return obj;
	}

	/** This Light Tower guide's own position, for the party's crystal holder. */
	public void sendLightGuide(double x, double y, double z, java.util.List<String> partyMembers) {
		sendTcc(lightGuidePayload(true, x, y, z, partyMembers));
	}

	/** This player stopped guiding. */
	public void sendLightGuideStop(java.util.List<String> partyMembers) {
		sendTcc(lightGuidePayload(false, 0, 0, 0, partyMembers));
	}

	static JsonObject lightGuidePayload(boolean guiding, double x, double y, double z, java.util.List<String> partyMembers) {
		JsonArray party = partyArray(partyMembers);
		if (party == null) {
			return null;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "lightGuide");
		obj.addProperty("active", guiding);
		if (guiding) {
			obj.addProperty("x", x);
			obj.addProperty("y", y);
			obj.addProperty("z", z);
		}
		obj.add("party", party);
		return obj;
	}

	/** Broadcast this player's TCC Room 2 Labyrinth position to their raid party. */
	public void sendTccMapPos(double x, double y, double z, float yaw, boolean isWings, java.util.List<String> partyMembers) {
		sendTcc(tccMapPosPayload(x, y, z, yaw, isWings, partyMembers));
	}

	static JsonObject tccMapPosPayload(double x, double y, double z, float yaw, boolean isWings, java.util.List<String> partyMembers) {
		JsonArray party = partyArray(partyMembers);
		if (party == null) {
			return null;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "tccMapPos");
		obj.addProperty("x", x);
		obj.addProperty("y", y);
		obj.addProperty("z", z);
		obj.addProperty("yaw", yaw);
		obj.addProperty("isWings", isWings);
		obj.add("party", party);
		return obj;
	}

	/** Broadcast a defeated TCC Room 2 golem to this raid party. */
	public void sendTccGolemDefeated(String golemId, java.util.List<String> partyMembers) {
		sendTcc(tccGolemDefeatedPayload(golemId, partyMembers));
	}

	static JsonObject tccGolemDefeatedPayload(String golemId, java.util.List<String> partyMembers) {
		JsonArray party = partyArray(partyMembers);
		if (party == null) {
			return null;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "tccGolemDefeated");
		obj.addProperty("golemId", golemId);
		obj.add("party", party);
		return obj;
	}

	/** Broadcast a reported TCC Room 2 exit to this raid party. */
	public void sendTccExitReached(String path, double x, double z, java.util.List<String> partyMembers) {
		sendTcc(tccExitReachedPayload(path, x, z, partyMembers));
	}

	static JsonObject tccExitReachedPayload(String path, double x, double z, java.util.List<String> partyMembers) {
		JsonArray party = partyArray(partyMembers);
		if (party == null) {
			return null;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "tccExitReached");
		obj.addProperty("path", path);
		obj.addProperty("x", x);
		obj.addProperty("z", z);
		obj.add("party", party);
		return obj;
	}

	private void sendTcc(JsonObject payload) {
		WebSocket current = socket;
		if (current == null || payload == null) {
			return;
		}
		enqueueSend(current, payload);
	}

	/** The raid party as a JSON array with blank names dropped, or null when no name is left. */
	private static JsonArray partyArray(java.util.List<String> partyMembers) {
		if (partyMembers == null) {
			return null;
		}
		JsonArray arr = new JsonArray();
		for (String member : partyMembers) {
			if (member != null && !member.isBlank()) {
				arr.add(member);
			}
		}
		return arr.size() > 0 ? arr : null;
	}

	/**
	 * Report a detected guild war: the territory and the players seen fighting in it
	 * (this client included). The backend merges reports from every attending client
	 * and attaches the party to the territory-capture embed; it never affects the
	 * authoritative war counts. Returns false when the socket is down (caller queues).
	 */
	public boolean sendWarAttended(String territory, java.util.List<String> members) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "warAttended");
		obj.addProperty("territory", territory);
		com.google.gson.JsonArray array = new com.google.gson.JsonArray();
		for (String member : members) {
			array.add(member);
		}
		obj.add("members", array);
		return enqueueSend(current, obj);
	}

	/**
	 * Report a detected territory defense victory against an enemy guild.
	 */
	public boolean sendTerritoryDefended(String territory, String attacker) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "territoryDefended");
		obj.addProperty("territory", territory);
		obj.addProperty("attacker", attacker);
		return enqueueSend(current, obj);
	}

	/**
	 * Report a territory's defence rating scraped from the {@code /guild attack} menu.
	 * The backend caches it and broadcasts it to every member's attack-timer HUD, so a
	 * member who never opened the menu still sees the freshest defence intel.
	 *
	 * @return whether the message was queued on a connected socket
	 */
	public boolean sendWarDefense(String territory, String defense) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "warDefense");
		obj.addProperty("territory", territory);
		obj.addProperty("defense", defense);
		return enqueueSend(current, obj);
	}

	/**
	 * Send a 1-to-1 Radiance link request to another online Eden member.
	 *
	 * @return whether the message was queued on a connected socket
	 */
	public boolean sendRadianceAdd(String target, int tier) {
		WebSocket current = socket;
		if (current == null || target == null || target.isBlank()) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "radianceAdd");
		obj.addProperty("target", target.trim());
		obj.addProperty("tier", tier);
		return enqueueSend(current, obj);
	}

	/**
	 * Respond to a pending Radiance link request.
	 *
	 * @return whether the message was queued on a connected socket
	 */
	public boolean sendRadianceRespond(String requester, boolean accept, int tier) {
		WebSocket current = socket;
		if (current == null || requester == null || requester.isBlank()) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "radianceRespond");
		obj.addProperty("requester", requester.trim());
		obj.addProperty("accept", accept);
		obj.addProperty("tier", tier);
		return enqueueSend(current, obj);
	}

	/**
	 * Disconnect from the current 1-to-1 Radiance partner.
	 *
	 * @return whether the message was queued on a connected socket
	 */
	public boolean sendRadianceDisconnect() {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "radianceDisconnect");
		return enqueueSend(current, obj);
	}

	/**
	 * Sync an updated Radiance aspect tier to EdenBot and any online partner.
	 *
	 * @return whether the message was queued on a connected socket
	 */
	public boolean sendRadianceTier(int tier) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "radianceTier");
		obj.addProperty("tier", tier);
		return enqueueSend(current, obj);
	}

	/**
	 * Request the current Radiance pairing status (and refresh our stored aspect tier).
	 *
	 * @return whether the message was queued on a connected socket
	 */
	public boolean sendRadianceStatusRequest(int tier) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "radianceStatusRequest");
		obj.addProperty("tier", tier);
		return enqueueSend(current, obj);
	}

	/**
	 * Relay a local Radiance cast to our linked Radiance partner.
	 *
	 * @return whether the message was queued on a connected socket
	 */
	public boolean sendRadianceCast(int tier, long remainingMs) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "radianceCast");
		obj.addProperty("tier", tier);
		obj.addProperty("remainingMs", remainingMs);
		return enqueueSend(current, obj);
	}

	/**
	 * Broadcast an Athanatic Witness kill to the raid party.
	 *
	 * @return whether the message was queued on a connected socket
	 */
	public boolean sendWitnessKill(java.util.List<String> partyMembers) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		return enqueueSend(current, witnessKillPayload(partyMembers));
	}

	/**
	 * Leave {@code to} an offline mail; the bot answers with a {@code mail} pill line.
	 *
	 * @return whether the message was queued on a connected socket
	 */
	public boolean sendMail(String to, String content) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "mailSend");
		obj.addProperty("to", to);
		obj.addProperty("content", content);
		return enqueueSend(current, obj);
	}

	/** Tell the bot these mails were shown, so it stops re-sending them. */
	public void sendMailAck(java.util.List<Long> ids) {
		WebSocket current = socket;
		if (current == null || ids.isEmpty()) {
			return;
		}
		enqueueSend(current, mailAckPayload(ids));
	}

	static JsonObject mailAckPayload(java.util.List<Long> ids) {
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "mailAck");
		com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
		ids.forEach(arr::add);
		obj.add("ids", arr);
		return obj;
	}

	static JsonObject witnessKillPayload(java.util.List<String> partyMembers) {
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "witnessKill");
		if (partyMembers != null && !partyMembers.isEmpty()) {
			com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
			for (String member : partyMembers) {
				if (member != null && !member.isBlank()) {
					arr.add(member.trim());
				}
			}
			obj.add("party", arr);
		}
		return obj;
	}

	/**
	 * Toggle this player's "heading to {@code territory}" marker (right-click on a timer
	 * row). One assignment per player: marking a new territory moves them, re-marking the
	 * current one clears it. The backend broadcasts the updated board to everyone.
	 * {@code remaining} is the timer's countdown in seconds, or null if unreadable; it
	 * tells the backend when the war is due so it can ignore an early "timer ended".
	 */
	public void sendWarGoing(String territory, Integer remaining) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "warGoing");
		obj.addProperty("territory", territory);
		if (remaining != null) {
			obj.addProperty("remaining", remaining);
		}
		enqueueSend(current, obj);
	}

	/**
	 * Report whether this player is currently inside a marked territory, so their head
	 * border shows green (inside) or red (en route) on every member's HUD.
	 */
	public void sendWarGoingInside(String territory, boolean inside) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "warGoingInside");
		if (territory != null && !territory.isBlank()) {
			obj.addProperty("territory", territory.trim());
		}
		obj.addProperty("inside", inside);
		enqueueSend(current, obj);
	}

	/**
	 * Report that this player queued an attack on {@code territory} in the attack GUI.
	 * {@code remaining} is the new timer's countdown in seconds, or null if unreadable.
	 */
	public void sendWarQueued(String territory, boolean inside, Integer remaining) {
		WebSocket current = socket;
		if (current == null || territory == null || territory.isBlank()) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "warQueued");
		obj.addProperty("territory", territory.trim());
		obj.addProperty("inside", inside);
		if (remaining != null) {
			obj.addProperty("remaining", remaining);
		}
		enqueueSend(current, obj);
	}

	/**
	 * Tell the backend a territory's attack timer has ended (no longer on the scoreboard),
	 * so it clears that territory's cached defence/conflict/who's-going and the next war on
	 * it starts fresh. {@code captured} marks an attack cancelled because another guild
	 * took the territory first, which the backend believes even before the war was due.
	 */
	public void sendWarTimerEnded(String territory, boolean captured) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "warTimerEnded");
		obj.addProperty("territory", territory);
		if (captured) {
			obj.addProperty("captured", true);
		}
		enqueueSend(current, obj);
	}

	/** Ask for the guild's per-member war counts over the last {@code days} days. */
	public void sendWarCountsRequest(int days) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "warCountsRequest");
		obj.addProperty("days", days);
		enqueueSend(current, obj);
	}

	/** Ask for the guild's current allies ordered by inactivity (same as Discord). */
	public void sendAllyActivityRequest() {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "allyActivityRequest");
		enqueueSend(current, obj);
	}

	/** Request a Wynncraft wiki lookup ({@code /eden wiki <query>}) via the backend index. */
	public boolean sendWikiRequest(String query, long requestId) {
		WebSocket current = socket;
		if (current == null || query == null || query.isBlank()) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "wikiRequest");
		obj.addProperty("query", query.trim());
		obj.addProperty("requestId", requestId);
		return enqueueSend(current, obj);
	}

	/** Build a {@code gambitReport} frame carrying the 4 daily gambits observed in Party Finder. */
	public static JsonObject gambitReportPayload(java.util.List<tel.eden.mod.raid.PartyFinderGambitScraper.GambitEntry> gambits) {
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "gambitReport");
		JsonArray array = new JsonArray();
		for (var gambit : gambits) {
			JsonObject item = new JsonObject();
			item.addProperty("name", gambit.name());
			item.addProperty("description", gambit.description());
			array.add(item);
		}
		obj.add("gambits", array);
		return obj;
	}

	/** Report the 4 daily gambits observed in Party Finder (sent by both members and travelers). */
	public boolean sendGambitReport(java.util.List<tel.eden.mod.raid.PartyFinderGambitScraper.GambitEntry> gambits) {
		WebSocket current = socket;
		if (current == null || !authenticated || gambits == null || gambits.size() != tel.eden.mod.raid.PartyFinderGambitScraper.EXPECTED_GAMBIT_COUNT) {
			return false;
		}
		return enqueueSend(current, gambitReportPayload(gambits));
	}

	/** Ask the backend for this player's current long-event mission state. */
	public void sendLongEventStateRequest() {
		sendType("longEventStateRequest");
	}

	/** Request a promotion-cycle leaderboard snapshot (null/blank means current cycle). */
	public boolean sendCycleLeaderboardRequest(String cycleCode) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "cycleLeaderboardRequest");
		if (cycleCode != null && !cycleCode.isBlank()) {
			obj.addProperty("cycleCode", cycleCode.trim());
		}
		return enqueueSend(current, obj);
	}

	/** Request lifetime (or custom day-interval) Raids/Wars leaderboards and cycle finishes. */
	public boolean sendLifetimeLeaderboardRequest(Double fromDays, Double toDays) {
		WebSocket current = socket;
		if (current == null) {
			return false;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "lifetimeLeaderboardRequest");
		if (fromDays != null) {
			obj.addProperty("fromDays", fromDays);
		}
		if (toDays != null) {
			obj.addProperty("toDays", toDays);
		}
		return enqueueSend(current, obj);
	}

	/** Ask the backend to reroll a long-event mission slot ({@code "daily"}, {@code "weekly"}, or {@code "repeatable"}). */
	public void sendLongEventReroll(String slot) {
		sendLongEventReroll(slot, false);
	}

	/** Ask the backend to reroll a long-event mission slot, optionally purchasing with trivia points. */
	public void sendLongEventReroll(String slot, boolean buy) {
		WebSocket current = socket;
		if (current == null || slot == null || slot.isEmpty()) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "longEventReroll");
		obj.addProperty("slot", slot);
		if (buy) {
			obj.addProperty("buy", true);
		}
		enqueueSend(current, obj);
	}

	/** Ask the backend for this player's pending event LE. */
	public void sendLongEventRewardsRequest() {
		sendType("longEventRewardsRequest");
	}

	/** Send a Murder Mystery solution guess, optionally spending a trivia point if on cooldown. */
	public void sendLongEventMysteryGuess(String guess, boolean useTrivia) {
		WebSocket current = socket;
		if (current == null || guess == null || guess.isBlank()) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "longEventMysteryGuess");
		obj.addProperty("guess", guess.trim());
		obj.addProperty("useTrivia", useTrivia);
		enqueueSend(current, obj);
	}

	/**
	 * Tell the server whether this client is active in a game world ({@code true})
	 * or dormant (in queue, hub, or AFK with no recent guild activity — {@code false}).
	 */
	public void sendPresence(boolean active) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "presence");
		obj.addProperty("active", active);
		enqueueSend(current, obj);
	}

	private void sendType(String type) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", type);
		enqueueSend(current, obj);
	}

	/** Send one parsed guild-bank deposit/withdrawal to the backend. */
	public void sendBankEvent(String action, String player, Integer quantity, String item, String charges, String accessTier, int seq) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "bankEvent");
		obj.addProperty("action", action);
		obj.addProperty("player", player);
		if (quantity != null) {
			obj.addProperty("quantity", quantity);
		}
		obj.addProperty("item", item);
		if (charges != null && !charges.isEmpty()) {
			obj.addProperty("charges", charges);
		}
		obj.addProperty("accessTier", accessTier);
		obj.addProperty("seq", seq);
		enqueueSend(current, obj);
	}

	/** Report an in-game Annihilation warning (seconds until it begins). */
	public void sendAnnihilation(int secondsUntil) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "annihilation");
		obj.addProperty("secondsUntil", secondsUntil);
		enqueueSend(current, obj);
	}

	/** Mirror a guild flavour announcement (weekly objective/boost) into bridge chat. */
	public void sendGuildAnnounce(String message) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "guildAnnounce");
		obj.addProperty("message", message);
		enqueueSend(current, obj);
	}

	/** Forward an economy chat line for the `/manage log economy` history. */
	public void sendGuildEconomy(String text, int seq) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "guildEconomy");
		obj.addProperty("text", text);
		obj.addProperty("seq", seq);
		enqueueSend(current, obj);
	}

	/** Send one parsed guild-management/alliance event to the backend. */
	public void sendGuildEvent(String kind, String actor, String subject) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "guildEvent");
		obj.addProperty("kind", kind);
		obj.addProperty("actor", actor);
		obj.addProperty("subject", subject);
		enqueueSend(current, obj);
	}

	/** Send one parsed guild reward handout to the backend. */
	public void sendGuildReward(String giver, String reward, String receiver, int seq) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "guildReward");
		obj.addProperty("giver", giver);
		obj.addProperty("reward", reward);
		obj.addProperty("receiver", receiver);
		obj.addProperty("seq", seq);
		enqueueSend(current, obj);
	}

	/** Report a Guild Tome found and added to the guild's reward pool. */
	public void sendGuildTomeFound(int seq) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "guildTomeFound");
		obj.addProperty("seq", seq);
		enqueueSend(current, obj);
	}

	/** Send a rendered shared-item card (base64 PNG) to be relayed as the sender. */
	public void sendItemCard(String username, String nickname, String imageBase64, String signature) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "itemCard");
		obj.addProperty("username", username);
		if (nickname != null && !nickname.isEmpty()) {
			obj.addProperty("nickname", nickname);
		}
		obj.addProperty("image", imageBase64);
		obj.addProperty("signature", signature);
		enqueueSend(current, obj);
	}

	/**
	 * Send a bounded, typed Guild Log snapshot for the (currently dormant) bank
	 * fallback path. Raw menu lore never leaves the client; raids intentionally
	 * remain local until their reconciliation rules are designed separately.
	 * Reward rows are still encoded below (the backend simply doesn't act on them
	 * — see WebSocketRelay._on_guild_log_snapshot) rather than filtered here, so
	 * this stays a faithful, general-purpose snapshot of what the mod actually saw.
	 */
	public void sendGuildLogSnapshot(String category, java.util.List<GuildLogEvent> events) {
		String source = switch (category) {
			case "General" -> "general";
			case "Public Bank" -> "publicBank";
			case "High Ranked Bank" -> "highRankedBank";
			default -> null;
		};
		if (source != null) {
			sendGuildLogSnapshot(source, false, events);
		}
	}

	/**
	 * Send one page of a whole-log walk (every filter, every page). Flagged {@code fullScan}
	 * so the backend takes only the raid rows' Seasonal Rating from it: such a page is not
	 * the newest rows of its filter, which is what the bank fallback's diffing assumes.
	 */
	public void sendGuildLogFullScanPage(String category, java.util.List<GuildLogEvent> events) {
		sendGuildLogSnapshot(sourceKey(category), true, events);
	}

	/** {@code "High Ranked Bank"} to {@code "highRankedBank"}: a filter's label as a wire key. */
	static String sourceKey(String category) {
		StringBuilder key = new StringBuilder();
		for (String word : category.trim().split("[^A-Za-z0-9]+")) {
			if (word.isEmpty()) {
				continue;
			}
			String lower = word.toLowerCase(java.util.Locale.ROOT);
			key.append(key.length() == 0 ? lower : Character.toUpperCase(lower.charAt(0)) + lower.substring(1));
		}
		return key.length() == 0 ? "unknown" : key.substring(0, Math.min(key.length(), 64));
	}

	private void sendGuildLogSnapshot(String source, boolean fullScan, java.util.List<GuildLogEvent> events) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonArray encoded = new JsonArray();
		for (GuildLogEvent event : events) {
			JsonObject entry = new JsonObject();
			if (event instanceof GuildLogEvent.Reward reward) {
				// Guild Log lore carries no hover data, so an unresolved name here is a
				// player never seen in chat and not currently colocated — better to omit
				// the reconciliation data point than send a raw nickname the backend can't
				// act on (it would fail the username lookup and silently no-op).
				java.util.Optional<String> giver = PlayerNameResolver.resolveKnown(reward.giver());
				java.util.Optional<String> receiver = PlayerNameResolver.resolveKnown(reward.receiver());
				if (giver.isEmpty() || receiver.isEmpty()) {
					continue;
				}
				entry.addProperty("kind", "reward");
				entry.addProperty("occurredAt", reward.occurredAt());
				entry.addProperty("giver", giver.get());
				entry.addProperty("receiver", receiver.get());
				entry.addProperty("reward", reward.kind());
				entry.addProperty("amount", reward.amount());
			} else if (event instanceof GuildLogEvent.Bank bank) {
				java.util.Optional<String> player = PlayerNameResolver.resolveKnown(bank.actor());
				if (player.isEmpty()) {
					continue;
				}
				entry.addProperty("kind", "bank");
				entry.addProperty("occurredAt", bank.occurredAt());
				entry.addProperty("player", player.get());
				entry.addProperty("action", bank.action());
				if (bank.quantity() != null) {
					entry.addProperty("quantity", bank.quantity());
				}
				entry.addProperty("item", bank.item());
				if (bank.charges() != null) {
					entry.addProperty("charges", bank.charges());
				}
				entry.addProperty("accessTier", bank.accessTier());
			} else if (event instanceof GuildLogEvent.Text text) {
				entry.addProperty("kind", "text");
				entry.addProperty("occurredAt", text.occurredAt());
				entry.addProperty("text", text.text());
			} else if (event instanceof GuildLogEvent.Raid raid) {
				entry.addProperty("kind", "raid");
				entry.addProperty("occurredAt", raid.occurredAt());
				JsonArray participants = new JsonArray();
				for (String participant : raid.participants()) {
					participants.add(PlayerNameResolver.canonicalize(participant));
				}
				entry.add("participants", participants);
				entry.addProperty("raid", raid.raid());
				if (raid.aspects() != null) {
					entry.addProperty("aspects", raid.aspects());
				}
				if (raid.emeralds() != null) {
					entry.addProperty("emeralds", raid.emeralds());
				}
				if (raid.guildExperienceMillions() != null) {
					entry.addProperty("guildExperienceMillions", raid.guildExperienceMillions());
				}
				if (raid.seasonalRating() != null) {
					entry.addProperty("seasonalRating", raid.seasonalRating());
				}
			} else {
				continue;
			}
			encoded.add(entry);
		}
		if (encoded.isEmpty()) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "guildLogSnapshot");
		obj.addProperty("version", 1);
		obj.addProperty("source", source);
		if (fullScan) {
			obj.addProperty("fullScan", true);
		}
		obj.add("events", encoded);
		enqueueSend(current, obj);
	}

	/** Report that the running jar failed its boot-time Sigstore attestation check. */
	public void sendAttestationFailure(String sha) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "attestationFailure");
		obj.addProperty("sha", sha);
		enqueueSend(current, obj);
	}

	/** Relay the guild's current reward storage (aspects/tomes/emeralds) for the live counter. */
	public void sendGuildStorage(int aspects, int tomes, long emeralds) {
		WebSocket current = socket;
		if (current == null) {
			return;
		}
		JsonObject obj = new JsonObject();
		obj.addProperty("type", "guildStorage");
		obj.addProperty("aspects", aspects);
		obj.addProperty("tomes", tomes);
		obj.addProperty("emeralds", emeralds);
		enqueueSend(current, obj);
	}

	private void connect() {
		if (!running) {
			return;
		}
		http.newWebSocketBuilder().header("X-Mod-Version", modVersion).connectTimeout(Duration.ofSeconds(10)).buildAsync(uri, new Listener()).whenComplete((ws, error) -> {
			// close() may have been called while the connection was in flight; if so,
			// discard the socket so the server doesn't see a ghost connection.
			if (!running) {
				if (ws != null) {
					ws.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown");
				}
				return;
			}
			if (error != null) {
				Throwable cause = error;
				while (cause.getCause() != null)
					cause = cause.getCause();
				// instanceof java.net.http.WebSocketHandshakeException fails in the Fabric
				// Knot classloader even when the class names match; use string comparison.
				if (cause.getClass().getName().equals("java.net.http.WebSocketHandshakeException")) {
					int status = -1;
					try {
						Object resp = cause.getClass().getMethod("getResponse").invoke(cause);
						status = (Integer) resp.getClass().getMethod("statusCode").invoke(resp);
					} catch (Exception ignored) {
					}
					LOGGER.warn("Bridge WebSocket rejected: HTTP {}", status);
					// 4xx = permanent rejection at the handshake itself; version/membership/
					// session errors are all sent as application-level messages instead, so
					// only proxy- or outage-level failures reach here.
					rejectConnection("http_" + status);
					return;
				}
				LOGGER.warn("Bridge WebSocket connect failed: {}", error.toString());
				scheduleReconnect(null);
			} else {
				LOGGER.info("Bridge WebSocket connected; awaiting session challenge");
				// The socket is open but not yet trusted: the server sends an
				// authChallenge, and only on authOk do we reset backoff and hand the
				// verified standing to onAuthStatus. See handlePayload.
			}
		});
	}

	private void scheduleReconnect(WebSocket disconnected) {
		synchronized (this) {
			// Ignore terminal callbacks from an older socket. Without this identity check, a
			// delayed onClose can clear a replacement connection that is already authenticating.
			if (disconnected != null && socket != disconnected) {
				return;
			}
			socket = null;
			authenticated = false;
			standing = OutboundPolicy.Standing.UNKNOWN;
			if (running && !reconnectScheduled) {
				reconnectScheduled = true;
				int delay = backoffSeconds;
				backoffSeconds = Math.min(backoffSeconds * 2, MAX_BACKOFF_SECONDS);
				scheduler.schedule(this::runScheduledReconnect, delay, TimeUnit.SECONDS);
			}
		}
		sink.onSocketDisconnected();
	}

	private void runScheduledReconnect() {
		synchronized (this) {
			reconnectScheduled = false;
			if (!running) {
				return;
			}
		}
		connect();
	}

	/** Permanently stop this client after a server rejection and release its executor. */
	private void rejectConnection(String code) {
		WebSocket current;
		synchronized (this) {
			running = false;
			current = socket;
			socket = null;
			authenticated = false;
			standing = OutboundPolicy.Standing.UNKNOWN;
			scheduler.shutdownNow();
		}
		if (current != null) {
			current.sendClose(WebSocket.NORMAL_CLOSURE, "connection rejected");
		}
		sink.onConnectionRejected(code);
	}

	private final class Listener implements WebSocket.Listener {
		private final StringBuilder buffer = new StringBuilder();

		@Override
		public void onOpen(WebSocket webSocket) {
			boolean accepted;
			synchronized (BridgeWebSocketClient.this) {
				accepted = running && (socket == null || socket == webSocket);
				if (accepted) {
					authChallengeSeen.set(false);
					pendingAuthUsername = null;
					socket = webSocket;
					authenticated = false;
					standing = OutboundPolicy.Standing.UNKNOWN;
				}
			}
			if (!accepted) {
				webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "stale connection");
				return;
			}
			webSocket.request(1);
		}

		@Override
		public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
			buffer.append(data);
			if (last) {
				String payload = buffer.toString();
				buffer.setLength(0);
				handlePayload(payload);
			}
			webSocket.request(1);
			return null;
		}

		@Override
		public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
			LOGGER.info("Bridge WebSocket closed ({}): {}", statusCode, reason);
			scheduleReconnect(webSocket);
			return null;
		}

		@Override
		public void onError(WebSocket webSocket, Throwable error) {
			LOGGER.warn("Bridge WebSocket error: {}", error.toString());
			scheduleReconnect(webSocket);
		}
	}

	private void handlePayload(String payload) {
		try {
			JsonObject obj = JsonParser.parseString(payload).getAsJsonObject();
			String inboundType = get(obj, "type");
			if (!OutboundPolicy.inboundAllowed(standing, inboundType)) {
				return;
			}
			switch (inboundType) {
				case "discordMessage" -> sink.onDiscordMessage(get(obj, "author"), get(obj, "content"), get(obj, "replyTo"), get(obj, "replyExcerpt"), get(obj, "color"), get(obj, "messageId"));
				case "travelerChat" -> sink.onTravelerChat(cap(get(obj, "author"), 64), cap(get(obj, "content"), 512), get(obj, "source"), get(obj, "tier"), get(obj, "color"), cap(get(obj, "replyTo"), 64), cap(get(obj, "replyExcerpt"), 256), get(obj, "messageId").matches("[0-9]{1,20}") ? get(obj, "messageId") : "", cap(get(obj, "item"), 2200));
				case "loginNotice" -> sink.onLoginNotice(get(obj, "username"), get(obj, "color"));
				case "logoutNotice" -> sink.onLogoutNotice(get(obj, "username"), get(obj, "color"));
				case "onlineList" -> sink.onOnlineList(getStringArray(obj, "users"), get(obj, "color"));
				case "aspectsPendingReply" -> sink.onAspectsPending(parsePendingEntries(obj, "aspects"), get(obj, "error"), get(obj, "color"));
				case "emeraldsPendingReply" -> sink.onEmeraldsPending(parsePendingEntries(obj, "emeralds"), get(obj, "error"), get(obj, "color"));
				case "aspectGiveawayReply" -> sink.onAspectGiveaway(parseGiveawayCandidates(obj), getInt(obj, "storageAspects", 0), get(obj, "error"), get(obj, "color"));
				case "rewardDeductReply" -> sink.onRewardDeductReply(get(obj, "target"), get(obj, "rewardKind"), getInt(obj, "amount", 0), getInt(obj, "remaining", 0), get(obj, "error"), get(obj, "color"));
				case "rewardStatusReply" -> sink.onRewardStatus(getBool(obj, "aspectsBlocked"), getBool(obj, "emeraldsBlocked"), getBool(obj, "warpayBlocked"), getInt(obj, "pendingAspects", 0), getLong(obj, "pendingEmeralds", 0L), getLong(obj, "pendingWarpay", 0L), get(obj, "error"), get(obj, "color"));
				case "rewardOptOutReply" -> sink.onRewardOptOutReply(get(obj, "rewardKind"), getBool(obj, "blocked"), get(obj, "error"), get(obj, "color"));
				case "giftLockReply" -> sink.onGiftLockReply(getBool(obj, "granted"), get(obj, "error"), get(obj, "holder"), getInt(obj, "retryAfterSeconds", 0));
				case "partyUpdate" -> sink.onPartyUpdate(get(obj, "event"), get(obj, "actor"), parseParty(obj), get(obj, "color"));
				case "partyListReply" -> {
					if (sink != null && obj.has("festivalEnabled")) {
						sink.onPartyConfig(getBool(obj, "festivalEnabled"), getBool(obj, "annihilationActive"));
					}
					sink.onPartyList(parsePartyList(obj), get(obj, "color"));
				}
				case "partyConfig" -> {
					if (sink != null) {
						sink.onPartyConfig(getBool(obj, "festivalEnabled"), getBool(obj, "annihilationActive"));
					}
				}
				case "partyFeedback" -> sink.onPartyFeedback(get(obj, "message"), get(obj, "color"));
				case "gameFeedback" -> sink.onGameFeedback(get(obj, "message"), get(obj, "color"));
				case "pillMessage" -> sink.onPillMessage(get(obj, "label"), get(obj, "content"), get(obj, "color"), getBool(obj, "bold"), getBool(obj, "self"));
				case "mailDelivery" -> sink.onMailDelivery(parseMail(obj));
				case "warCountsReply" -> sink.onWarCounts(getInt(obj, "days", 7), parseWarCounts(obj), get(obj, "requester"), get(obj, "color"));
				case "allyActivityReply" -> sink.onAllyActivity(parseAllyActivity(obj));
				case "warBoard" -> sink.onWarBoard(parseWarBoard(obj));
				case "radianceRequest" -> sink.onRadianceRequest(get(obj, "sender"), getInt(obj, "tier", 0));
				case "radianceLinked" -> sink.onRadianceLinked(get(obj, "partner"), getInt(obj, "partnerTier", 0), getBool(obj, "mutual"));
				case "radianceDisconnected" -> sink.onRadianceDisconnected(get(obj, "partner"), getBool(obj, "initiatedBySelf"));
				case "radianceStatus" -> sink.onRadianceStatus(get(obj, "state"), get(obj, "partner"), getInt(obj, "partnerTier", 0));
				case "radianceFeedback" -> sink.onRadianceFeedback(getBool(obj, "ok"), get(obj, "message"));
				case "radianceCast" -> sink.onRadianceCast(get(obj, "sender"), get(obj, "senderUuid"), getInt(obj, "tier", 0), getLong(obj, "remainingMs", 0L), getLong(obj, "timestamp", System.currentTimeMillis()));
				case "witnessKill" -> sink.onWitnessKill(get(obj, "sender"), get(obj, "senderUuid"), getLong(obj, "timestamp", System.currentTimeMillis()));
				case "bloodPool" -> sink.onBloodPool(get(obj, "sender"), get(obj, "senderUuid"), getInt(obj, "pct", -1), getInt(obj, "max", 0));
				case "lightGuide" -> sink.onLightGuide(get(obj, "sender"), get(obj, "senderUuid"), getBool(obj, "active"), getDouble(obj, "x", Double.NaN), getDouble(obj, "y", Double.NaN), getDouble(obj, "z", Double.NaN));
				case "tccMapPos" -> sink.onTccMapPos(get(obj, "sender"), get(obj, "senderUuid"), getDouble(obj, "x", 0.0), getDouble(obj, "y", 0.0), getDouble(obj, "z", 0.0), getFloat(obj, "yaw", 0.0f), getBool(obj, "isWings"));
				case "tccGolemDefeated" -> sink.onTccGolemDefeated(get(obj, "sender"), get(obj, "golemId"));
				case "tccExitReached" -> sink.onTccExitReached(get(obj, "sender"), get(obj, "path"), getDouble(obj, "x", 0.0), getDouble(obj, "z", 0.0));
				case "longEventState" -> {
					LongEventState state = parseLongEventState(obj);
					sink.onLongEventState(state, state.isSnapshot());
				}
				case "longEventRewards" -> sink.onLongEventRewards(getInt(obj, "pendingLe", 0), get(obj, "error"));
				case "cycleLeaderboardReply" -> sink.onCycleLeaderboard(parseCycleSnapshot(obj));
				case "lifetimeLeaderboardReply" -> sink.onLifetimeLeaderboard(parseLifetimeSnapshot(obj));
				case "cycleConcluded" -> sink.onCycleConcluded(parseConcludedCycleSummary(obj));
				case "wikiReply" -> sink.onWikiReply(parseWikiReply(obj));
				case "authChallenge" -> handleAuthChallenge(get(obj, "serverId"));
				case "authOk" -> {
					authenticated = true;
					// Session verified: reset backoff and hand the backend-reported
					// standing (linked/member/ranks) to the sink, which begins the session
					// on full access or prompts the player otherwise.
					boolean linked = getBool(obj, "linked");
					boolean member = getBool(obj, "member");
					boolean traveler = getBool(obj, "traveler");
					standing = OutboundPolicy.Standing.of(linked, member, traveler);
					String guildRank = cap(get(obj, "guildRank"), 64);
					String discordRank = cap(get(obj, "discordRank"), 64);
					LOGGER.info("Bridge session verified as {} (linked={} member={})", pendingAuthUsername != null ? pendingAuthUsername : "?", linked, member);
					sessionVerifyRetries = 0;
					backoffSeconds = 1;
					try {
						sink.onAuthStatus(linked, member, traveler, guildRank, discordRank);
					} catch (RuntimeException e) {
						LOGGER.warn("onAuthStatus callback failed", e);
					}
				}
				case "error" -> {
					String code = get(obj, "code");
					if (isTransientAuthError(code)) {
						// Retryable (Mojang hiccup, rate limit, slow handshake): keep
						// running so the imminent onClose schedules a backoff reconnect.
						LOGGER.warn("Bridge transient auth error: {} (will retry)", code);
					} else if ("session_unverified".equals(code) && sessionVerifyRetries < MAX_SESSION_VERIFY_RETRIES) {
						sessionVerifyRetries++;
						LOGGER.warn("Session verification failed for {} (attempt {}/{}): Mojang hasJoined returned nothing — retrying after reconnect", pendingAuthUsername != null ? pendingAuthUsername : "?", sessionVerifyRetries, MAX_SESSION_VERIFY_RETRIES);
						// Leave running=true so the imminent onClose schedules a reconnect.
					} else {
						LOGGER.warn("Bridge rejected connection: {}", code);
						rejectConnection(code);
					}
				}
				default -> {
					/* ignore unknown types */ }
			}
		} catch (RuntimeException e) {
			LOGGER.debug("Ignoring malformed inbound payload", e);
		}
	}

	/**
	 * Answer the server's session challenge on a background thread: perform the
	 * Mojang {@code joinServer} for {@code serverId}, then report the IGN so the
	 * bridge can confirm it via {@code hasJoined}. Runs off the read thread because
	 * {@code joinServer} does network I/O; failures just leave the connection
	 * unverified (the server times it out and closes).
	 */
	private void handleAuthChallenge(String serverNonce) {
		if (!isServerNonce(serverNonce)) {
			return;
		}
		if (!authChallengeSeen.compareAndSet(false, true)) {
			LOGGER.warn("Ignoring repeated authChallenge (one per connection)");
			return;
		}
		Thread thread = new Thread(() -> {
			WebSocket current = socket;
			if (current == null) {
				return;
			}
			try {
				String username = authenticator.joinServer(joinId(serverNonce));
				if (username == null || username.isEmpty()) {
					LOGGER.warn("Session authenticator returned no username; cannot verify");
					return;
				}
				pendingAuthUsername = username;
				JsonObject obj = new JsonObject();
				obj.addProperty("type", "authResponse");
				obj.addProperty("username", username);
				obj.addProperty("authVersion", AUTH_VERSION);
				// Capability self-declaration — a flat, static list of whatever this
				// jar was compiled with, regardless of what the server does with it —
				// rides on this, the very first message the mod ever sends, so the
				// server can log it in the same "Mod connected" line instead of a
				// separately-timed one from its own message. The server never
				// announces anything back; it alone decides which declared names it
				// actually trusts and acts on.
				JsonArray supported = new JsonArray();
				for (String feature : SUPPORTED_FEATURES) {
					supported.add(feature);
				}
				obj.add("supported", supported);
				enqueueSend(current, obj);
			} catch (Exception e) {
				LOGGER.warn("Mojang session join failed: {}", e.toString());
			}
		}, "eden-session-auth");
		thread.setDaemon(true);
		thread.start();
	}

	/** Whether {@code value} has the shape of a bridge nonce. */
	static boolean isServerNonce(String value) {
		return value != null && SERVER_NONCE_PATTERN.matcher(value).matches();
	}

	/**
	 * The {@code serverId} to join Mojang with for the bridge's {@code serverNonce}.
	 *
	 * <p>Mojang records a join under any string and cannot tell ours from a Minecraft
	 * server's login hash, so joining with a value the bridge chose would let a hostile
	 * bridge hand us another server's hash and have us approve a login to it as this
	 * player. A hash under our own prefix is something no other server will ever use, and
	 * no nonce can produce a chosen one. Cut to 40 hex characters, a vanilla hash's length.
	 * Must match {@code session_auth.join_id} on the bridge.
	 */
	static String joinId(String serverNonce) {
		try {
			byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest((JOIN_ID_PREFIX + serverNonce).getBytes(java.nio.charset.StandardCharsets.UTF_8));
			return java.util.HexFormat.of().formatHex(digest).substring(0, JOIN_ID_CHARS);
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 unavailable", e);
		}
	}

	/** Whether a server {@code error} code is retryable rather than a hard rejection. */
	private static boolean isTransientAuthError(String code) {
		return "session_auth_unavailable".equals(code) || "session_auth_timeout".equals(code) || "rate_limited".equals(code);
	}

	private static String cap(String s, int max) {
		return s.length() <= max ? s : s.substring(0, max);
	}

	private static String get(JsonObject obj, String key) {
		return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
	}

	private static boolean getBool(JsonObject obj, String key) {
		return getBool(obj, key, false);
	}

	private static boolean getBool(JsonObject obj, String key, boolean fallback) {
		try {
			return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsBoolean() : fallback;
		} catch (RuntimeException e) {
			return fallback;
		}
	}

	private static int getInt(JsonObject obj, String key, int fallback) {
		try {
			return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsInt() : fallback;
		} catch (RuntimeException e) {
			return fallback;
		}
	}

	private static long getLong(JsonObject obj, String key, long fallback) {
		try {
			return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsLong() : fallback;
		} catch (RuntimeException e) {
			return fallback;
		}
	}

	private static double getDouble(JsonObject obj, String key, double fallback) {
		try {
			return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsDouble() : fallback;
		} catch (RuntimeException e) {
			return fallback;
		}
	}

	private static float getFloat(JsonObject obj, String key, float fallback) {
		try {
			return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsFloat() : fallback;
		} catch (RuntimeException e) {
			return fallback;
		}
	}

	private static PartyInfo parseParty(JsonObject obj) {
		return new PartyInfo(getInt(obj, "id", 0), get(obj, "raid"), get(obj, "host"), getStringArray(obj, "members"), getInt(obj, "max", 4), get(obj, "note"), getStringArray(obj, "tags"), getBool(obj, "ally"), get(obj, "world"));
	}

	private static java.util.List<PartyInfo> parsePartyList(JsonObject obj) {
		java.util.List<PartyInfo> out = new java.util.ArrayList<>();
		if (obj.has("parties") && obj.get("parties").isJsonArray()) {
			for (var element : obj.get("parties").getAsJsonArray()) {
				if (element.isJsonObject()) {
					out.add(parseParty(element.getAsJsonObject()));
				}
			}
		}
		return out;
	}

	private static java.util.List<WarCountEntry> parseWarCounts(JsonObject obj) {
		java.util.List<WarCountEntry> out = new java.util.ArrayList<>();
		if (obj.has("members") && obj.get("members").isJsonArray()) {
			for (var element : obj.get("members").getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject member = element.getAsJsonObject();
					out.add(new WarCountEntry(get(member, "name"), getInt(member, "wars", 0)));
				}
			}
		}
		return out;
	}

	private static java.util.List<AllyActivityEntry> parseAllyActivity(JsonObject obj) {
		java.util.List<AllyActivityEntry> out = new java.util.ArrayList<>();
		if (obj.has("allies") && obj.get("allies").isJsonArray()) {
			for (var element : obj.get("allies").getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject ally = element.getAsJsonObject();
					String name = get(ally, "name");
					String tag = get(ally, "tag");
					double elapsed = ally.has("elapsedMinutes") && ally.get("elapsedMinutes").isJsonPrimitive() ? ally.get("elapsedMinutes").getAsDouble() : 0.0;
					String lastRaid = get(ally, "lastRaidName");
					out.add(new AllyActivityEntry(name, tag.isEmpty() ? null : tag, elapsed, lastRaid.isEmpty() ? null : lastRaid));
				}
			}
		}
		return out;
	}

	private static java.util.List<WarBoardEntry> parseWarBoard(JsonObject obj) {
		java.util.List<WarBoardEntry> out = new java.util.ArrayList<>();
		if (obj.has("territories") && obj.get("territories").isJsonArray()) {
			for (var element : obj.get("territories").getAsJsonArray()) {
				if (!element.isJsonObject()) {
					continue;
				}
				JsonObject entry = element.getAsJsonObject();
				java.util.List<WarGoer> going = new java.util.ArrayList<>();
				if (entry.has("going") && entry.get("going").isJsonArray()) {
					for (var goerElement : entry.get("going").getAsJsonArray()) {
						if (goerElement.isJsonObject()) {
							JsonObject goer = goerElement.getAsJsonObject();
							going.add(new WarGoer(get(goer, "name"), get(goer, "uuid"), getBool(goer, "inside")));
						}
					}
				}
				WarQueuer queuer = null;
				if (entry.has("queuer") && entry.get("queuer").isJsonObject()) {
					JsonObject q = entry.getAsJsonObject("queuer");
					queuer = new WarQueuer(get(q, "name"), get(q, "uuid"), getBool(q, "inside"));
				}
				out.add(new WarBoardEntry(get(entry, "territory"), get(entry, "defense"), getBool(entry, "conflict"), queuer, going));
			}
		}
		return out;
	}

	private static java.util.List<PendingEntry> parsePendingEntries(JsonObject obj, String amountKey) {
		java.util.List<PendingEntry> out = new java.util.ArrayList<>();
		if (obj.has("members") && obj.get("members").isJsonArray()) {
			for (var element : obj.get("members").getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject member = element.getAsJsonObject();
					out.add(new PendingEntry(get(member, "name"), getInt(member, amountKey, 0)));
				}
			}
		}
		return out;
	}

	static java.util.List<MailEntry> parseMail(JsonObject obj) {
		java.util.List<MailEntry> out = new java.util.ArrayList<>();
		if (obj.has("mails") && obj.get("mails").isJsonArray()) {
			for (var element : obj.get("mails").getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject mail = element.getAsJsonObject();
					long id = getLong(mail, "id", 0L);
					if (id > 0) {
						out.add(new MailEntry(id, get(mail, "from"), get(mail, "content"), getLong(mail, "sentAt", 0L)));
					}
				}
			}
		}
		return out;
	}

	private static java.util.List<GiveawayCandidate> parseGiveawayCandidates(JsonObject obj) {
		java.util.List<GiveawayCandidate> out = new java.util.ArrayList<>();
		if (obj.has("members") && obj.get("members").isJsonArray()) {
			for (var element : obj.get("members").getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject member = element.getAsJsonObject();
					out.add(new GiveawayCandidate(get(member, "name"), getLong(member, "contributedXp", 0L), get(member, "rank"), getLong(member, "lastSeenEpochMs", 0L), getBool(member, "blocked")));
				}
			}
		}
		return out;
	}

	private static java.util.List<String> getStringArray(JsonObject obj, String key) {
		java.util.List<String> out = new java.util.ArrayList<>();
		if (obj.has(key) && obj.get(key).isJsonArray()) {
			for (var element : obj.get(key).getAsJsonArray()) {
				if (!element.isJsonNull()) {
					out.add(element.getAsString());
				}
			}
		}
		return out;
	}

	static LongEventState parseLongEventState(JsonObject obj) {
		java.util.List<LongEventState.Slot> slots = new java.util.ArrayList<>();
		if (obj.has("slots") && obj.get("slots").isJsonArray()) {
			for (var element : obj.get("slots").getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject s = element.getAsJsonObject();
					slots.add(new LongEventState.Slot(get(s, "slot"), getLong(s, "resetAtMs", 0L), getInt(s, "missionId", 0), get(s, "tag"), get(s, "title"), getInt(s, "progress", 0), getInt(s, "target", 0), getInt(s, "rewardLe", 0), getBool(s, "completed"), getBool(s, "canReroll"), getBool(s, "canBuyReroll"), getLong(s, "rerollAtMs", 0L), get(s, "note"), get(s, "imageUrl"), getInt(s, "completions", 0), getInt(s, "maxCompletions", 0)));
				}
			}
		}
		java.util.List<LongEventState.Master> masters = new java.util.ArrayList<>();
		if (obj.has("masters") && obj.get("masters").isJsonArray()) {
			for (var element : obj.get("masters").getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject m = element.getAsJsonObject();
					masters.add(new LongEventState.Master(get(m, "kind"), get(m, "title"), getInt(m, "tier", 1), getInt(m, "tierCount", 1), getInt(m, "progress", 0), getInt(m, "target", 0), getInt(m, "rewardLe", 0), getInt(m, "earnedLe", 0), getBool(m, "completed")));
				}
			}
		}
		java.util.List<LongEventState.SpecialSlot> specialSlots = new java.util.ArrayList<>();
		if (obj.has("specialSlots") && obj.get("specialSlots").isJsonArray()) {
			for (var element : obj.get("specialSlots").getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject s = element.getAsJsonObject();
					java.util.List<LongEventState.ScavengerItem> items = new java.util.ArrayList<>();
					if (s.has("items") && s.get("items").isJsonArray()) {
						for (var itElem : s.get("items").getAsJsonArray()) {
							if (itElem.isJsonObject()) {
								JsonObject it = itElem.getAsJsonObject();
								items.add(new LongEventState.ScavengerItem(get(it, "title"), get(it, "difficulty"), getBool(it, "unlocked"), getLong(it, "unlockAtMs", 0L), get(it, "note"), get(it, "imageUrl")));
							}
						}
					}
					java.util.List<LongEventState.ClueEntry> clues = new java.util.ArrayList<>();
					if (s.has("clues") && s.get("clues").isJsonArray()) {
						for (var clElem : s.get("clues").getAsJsonArray()) {
							if (clElem.isJsonObject()) {
								JsonObject cl = clElem.getAsJsonObject();
								clues.add(new LongEventState.ClueEntry(get(cl, "note"), get(cl, "imageUrl")));
							}
						}
					}
					specialSlots.add(new LongEventState.SpecialSlot(getInt(s, "slotNum", 0), get(s, "kind"), get(s, "title"), getBool(s, "opened"), getBool(s, "completed"), getInt(s, "completions", 0), getLong(s, "unlockAtMs", 0L), getInt(s, "raidProgress", 0), getInt(s, "raidRequirement", 0), getLong(s, "expiresAtMs", 0L), getInt(s, "rewardLe", 0), get(s, "note"), get(s, "imageUrl"), items, clues, getInt(s, "clueRaidProgress", 0), getInt(s, "clueRaidTarget", 0), getBool(s, "clueUnlockedToday"), getLong(s, "nextClueAtMs", 0L), getLong(s, "nextGuessAtMs", 0L), getBool(s, "canGuessFree"), getBool(s, "canGuessTrivia"), get(s, "lastGuessStatus"), getBool(s, "hasClues", true)));
				}
			}
		}
		return new LongEventState(getBool(obj, "active"), getLong(obj, "endsAtMs", 0L), getInt(obj, "pendingLe", 0), getInt(obj, "rerollCost", 0), getInt(obj, "triviaPoints", 0), getBool(obj, "repeatSlot2Active"), get(obj, "error"), slots, masters, specialSlots);
	}

	private static Integer getOptionalInt(JsonObject obj, String key) {
		try {
			return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsInt() : null;
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static Double getOptionalDouble(JsonObject obj, String key) {
		try {
			return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsDouble() : null;
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static java.util.List<CycleLeaderboardData.LeaderboardEntry> parseLeaderboardEntries(JsonObject obj, String key) {
		java.util.List<CycleLeaderboardData.LeaderboardEntry> out = new java.util.ArrayList<>();
		if (obj.has(key) && obj.get(key).isJsonArray()) {
			for (var element : obj.get(key).getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject row = element.getAsJsonObject();
					out.add(new CycleLeaderboardData.LeaderboardEntry(get(row, "uuid"), get(row, "name"), getInt(row, "count", 0), getInt(row, "rank", 0), getOptionalInt(row, "delta")));
				}
			}
		}
		return CycleLeaderboardData.rankEntries(out);
	}

	private static java.util.List<CycleLeaderboardData.PodiumEntry> parsePodiumEntries(JsonObject obj, String key) {
		java.util.List<CycleLeaderboardData.PodiumEntry> out = new java.util.ArrayList<>();
		if (obj.has(key) && obj.get(key).isJsonArray()) {
			for (var element : obj.get(key).getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject row = element.getAsJsonObject();
					out.add(new CycleLeaderboardData.PodiumEntry(get(row, "uuid"), get(row, "name"), getInt(row, "first", 0), getInt(row, "second", 0), getInt(row, "third", 0)));
				}
			}
		}
		return java.util.List.copyOf(out);
	}

	private static java.util.List<CycleLeaderboardData.RaffleWinner> parseRaffleWinners(JsonObject obj) {
		java.util.List<CycleLeaderboardData.RaffleWinner> out = new java.util.ArrayList<>();
		if (obj.has("raffleWinners") && obj.get("raffleWinners").isJsonArray()) {
			for (var element : obj.get("raffleWinners").getAsJsonArray()) {
				if (element.isJsonObject() && out.size() < 3) {
					JsonObject row = element.getAsJsonObject();
					out.add(new CycleLeaderboardData.RaffleWinner(get(row, "name"), getInt(row, "tickets", 0), getInt(row, "raids", 0)));
				}
			}
		}
		return java.util.List.copyOf(out);
	}

	static CycleLeaderboardData.CycleSnapshot parseCycleSnapshot(JsonObject obj) {
		String error = obj.has("error") && !obj.get("error").isJsonNull() ? get(obj, "error") : "";
		if (!error.isEmpty()) {
			return CycleLeaderboardData.CycleSnapshot.error(error);
		}
		return new CycleLeaderboardData.CycleSnapshot(get(obj, "cycleCode"), getStringArray(obj, "cycles"), parseLeaderboardEntries(obj, "raids"), parseLeaderboardEntries(obj, "wars"), parseRaffleWinners(obj), getInt(obj, "totalRaids", 0), getInt(obj, "totalWars", 0), getInt(obj, "totalTickets", 0), getLong(obj, "endedAtMs", 0L), getBool(obj, "finalized"), "");
	}

	static CycleLeaderboardData.LifetimeSnapshot parseLifetimeSnapshot(JsonObject obj) {
		String error = obj.has("error") && !obj.get("error").isJsonNull() ? get(obj, "error") : "";
		if (!error.isEmpty()) {
			return CycleLeaderboardData.LifetimeSnapshot.error(error);
		}
		return new CycleLeaderboardData.LifetimeSnapshot(getBool(obj, "hasInterval"), getOptionalDouble(obj, "fromDays"), getOptionalDouble(obj, "toDays"), parseLeaderboardEntries(obj, "raids"), parseLeaderboardEntries(obj, "wars"), parsePodiumEntries(obj, "raidFinishes"), parsePodiumEntries(obj, "warFinishes"), "");
	}

	static CycleLeaderboardData.ConcludedCycleSummary parseConcludedCycleSummary(JsonObject obj) {
		return new CycleLeaderboardData.ConcludedCycleSummary(get(obj, "cycleCode"), parseLeaderboardEntries(obj, "topRaids"), parseLeaderboardEntries(obj, "topWars"), parseRaffleWinners(obj), getInt(obj, "totalRaids", 0), getInt(obj, "totalWars", 0), getInt(obj, "totalTickets", 0));
	}

	static WikiReplyData parseWikiReply(JsonObject obj) {
		java.util.List<WikiReplyData.WikiField> fields = new java.util.ArrayList<>();
		if (obj.has("fields") && obj.get("fields").isJsonArray()) {
			for (var element : obj.get("fields").getAsJsonArray()) {
				if (element.isJsonObject()) {
					JsonObject f = element.getAsJsonObject();
					String name = get(f, "name");
					String value = get(f, "value");
					if (!name.isEmpty() && !value.isEmpty()) {
						fields.add(new WikiReplyData.WikiField(name, value));
					}
				}
			}
		}
		java.util.List<WikiReplyData.WikiChoice> choices = new java.util.ArrayList<>();
		if (obj.has("choices") && obj.get("choices").isJsonArray()) {
			for (var element : obj.get("choices").getAsJsonArray()) {
				if (element.isJsonObject() && choices.size() < 8) {
					JsonObject c = element.getAsJsonObject();
					String title = get(c, "title");
					if (!title.isEmpty()) {
						choices.add(new WikiReplyData.WikiChoice(title, get(c, "url"), get(c, "snippet")));
					}
				}
			}
		}
		java.util.List<java.util.List<WikiReplyData.CardSpan>> card = new java.util.ArrayList<>();
		if (obj.has("card") && obj.get("card").isJsonArray()) {
			for (var lineEl : obj.get("card").getAsJsonArray()) {
				if (!lineEl.isJsonArray()) {
					continue;
				}
				java.util.List<WikiReplyData.CardSpan> spans = new java.util.ArrayList<>();
				for (var spanEl : lineEl.getAsJsonArray()) {
					if (spanEl.isJsonObject()) {
						JsonObject s = spanEl.getAsJsonObject();
						String text = get(s, "t");
						if (!text.isEmpty()) {
							boolean bold = s.has("b") && s.get("b").isJsonPrimitive() && s.get("b").getAsBoolean();
							spans.add(new WikiReplyData.CardSpan(text, get(s, "c"), bold));
						}
					}
				}
				card.add(spans);
			}
		}
		return new WikiReplyData(getLong(obj, "requestId", 0L), get(obj, "status"), get(obj, "query"), get(obj, "title"), get(obj, "url"), get(obj, "lore"), get(obj, "description"), get(obj, "obtaining"), get(obj, "location"), fields, choices, get(obj, "error"), card);
	}
}
