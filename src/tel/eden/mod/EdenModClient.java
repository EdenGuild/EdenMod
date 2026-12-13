package tel.eden.mod;

import java.util.UUID;
import tel.eden.mod.auth.AuthFlow;
import tel.eden.mod.chat.DiscordChatFormatter;
import tel.eden.mod.chat.EmoteRegistry;
import tel.eden.mod.chat.ChatDecorators;
import tel.eden.mod.chat.PlayerNameResolver;
import tel.eden.mod.chat.ChatReplyManager;
import tel.eden.mod.chat.RaidPartyTracker;
import tel.eden.mod.chat.RaidReadyTracker;
import tel.eden.mod.party.PartyHealthTracker;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.guild.GuildAllyManager;
import tel.eden.mod.guild.GuildLogSync;
import tel.eden.mod.guild.GuildMenuScraper;
import tel.eden.mod.guild.GuildRewardStorageSnapshot;
import tel.eden.mod.guild.BackgroundContainerSession;
import tel.eden.mod.gui.BridgeConfigScreen;
import tel.eden.mod.item.DecodedItem;
import tel.eden.mod.item.ItemCardRenderer;
import tel.eden.mod.item.ItemStringDetector;
import tel.eden.mod.item.WynntilsItemDecoder;
import tel.eden.mod.net.AllyActivityEntry;
import tel.eden.mod.net.BridgeWebSocketClient;
import tel.eden.mod.net.PartyInfo;
import tel.eden.mod.net.GiveawayCandidate;
import tel.eden.mod.net.MailEntry;
import tel.eden.mod.net.PendingEntry;
import tel.eden.mod.net.WarBoardEntry;
import tel.eden.mod.net.WarCountEntry;
import tel.eden.mod.net.WikiReplyData;
import tel.eden.mod.reward.GuildRewards;
import tel.eden.mod.util.Wynncraft;
import tel.eden.mod.war.AllianceMenuScraper;
import tel.eden.mod.war.AttackMenuScraper;
import tel.eden.mod.war.AttackTimerMenu;
import tel.eden.mod.war.ScoreboardCapture;
import tel.eden.mod.war.BeaconManager;
import tel.eden.mod.war.TerritoryData;
import tel.eden.mod.war.TerritoryMenuKeybind;
import tel.eden.mod.war.TerritoryOutlineRenderer;
import tel.eden.mod.war.WarDPS;
import tel.eden.mod.war.WarHud;
import tel.eden.mod.war.WarTracker;
import tel.eden.mod.util.WynntilsChatBridge;
import com.mojang.authlib.minecraft.MinecraftSessionService;
import com.mojang.authlib.yggdrasil.YggdrasilAuthenticationService;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import org.lwjgl.glfw.GLFW;
import tel.eden.mod.EdenLogger;

/**
 * Client entrypoint: wires server gating, the chat-capture relay, the WebSocket
 * client, the keybind, and the re-auth timer together.
 */
public final class EdenModClient implements ClientModInitializer {
	public static final EdenLogger LOGGER = EdenLogger.get();
	private static final String MOD_VERSION = FabricLoader.getInstance().getModContainer("edenmod").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown");

	static EdenModClient instance;

	BridgeConfig config;
	final ScheduledExecutorService partyCommandExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "edenmod-party-cmd");
		t.setDaemon(true);
		return t;
	});
	// Invalidates delayed party commands when the client changes server/world, so invites
	// queued for one session can never be delivered to the next connection.
	private final CommandShortcuts commandShortcuts = new CommandShortcuts(this);
	private final WikiLookup wiki = new WikiLookup(this);
	private final MailInbox mail = new MailInbox(this);
	private final Updates updates = new Updates(this);
	private final RadianceLink radiance = new RadianceLink(this);
	final RewardsBridge rewards = new RewardsBridge(this);
	private final WarBridge wars = new WarBridge(this);
	final Parties parties = new Parties(this);
	private final RaidPeerRelay raidPeers = new RaidPeerRelay(this);
	private final ChatRouter chatRouter = new ChatRouter(this);
	private final CycleLeaderboards cycleLeaderboards = new CycleLeaderboards(this, partyCommandExecutor);
	private final BackgroundContainerSession backgroundContainers = new BackgroundContainerSession();
	final GuildRewards guildRewards = new GuildRewards(backgroundContainers);
	final GuildLogSync guildLogSync = new GuildLogSync(backgroundContainers);
	final GuildAllyManager guildAllyManager = new GuildAllyManager(backgroundContainers);
	private KeyMapping openConfigKey;
	private KeyMapping createPartyKey;
	private KeyMapping openEmotePickerKey;
	private KeyMapping openTerritoryMapKey;
	BridgeWebSocketClient socket;

	public BridgeWebSocketClient socket() {
		return socket;
	}

	/** Command aliases and keybinds. */
	public CommandShortcuts commandShortcuts() {
		return commandShortcuts;
	}

	/** Promotion-cycle and lifetime leaderboards. */
	/** Mod update checks, downloads and jar verification. */
	public Updates updates() {
		return updates;
	}

	/** Guild rewards: pending payouts, opt-outs, deductions and the gift lock. */
	public RewardsBridge rewards() {
		return rewards;
	}

	/** Raid parties: the party finder, in-game parties and Annihilation. */
	public Parties parties() {
		return parties;
	}

	/** Routes incoming system chat to the bridge and the local trackers. */
	public ChatRouter chatRouter() {
		return chatRouter;
	}

	public CycleLeaderboards cycleLeaderboards() {
		return cycleLeaderboards;
	}

	/** This player's backend standing, learned live from {@code authOk} (never stored). */
	public enum BridgeStatus {
		/** Not connected/verified yet this session (or off Wynncraft). */
		UNKNOWN,
		/** Linked and a guild member — full bridge access. */
		FULL,
		/** Verified but not linked — the player is prompted to link. */
		NOT_LINKED,
		/** Linked but not a guild member — the bridge stays inactive. */
		NOT_MEMBER,
		/** Linked, not in the guild, holds a traveler role — a restricted feature set. */
		TRAVELER
	}

	volatile BridgeStatus bridgeStatus = BridgeStatus.UNKNOWN;
	/** In-game guild rank (e.g. "Chief"), set on full access, cleared on disconnect. */
	private volatile String liveGuildRank = "";
	/** Discord rank (e.g. "Senate"), set on full access, cleared on disconnect. */
	private volatile String liveDiscordRank = "";

	/** This player's live bridge standing, for the config screen. */
	public BridgeStatus bridgeStatus() {
		return bridgeStatus;
	}

	public boolean isTraveler() {
		return bridgeStatus == BridgeStatus.TRAVELER;
	}

	public boolean isFullMember() {
		return bridgeStatus == BridgeStatus.FULL;
	}

	/** Observers are players who are neither verified full members nor verified travelers. */
	public static boolean isObserverStatus(BridgeStatus status) {
		return status != BridgeStatus.FULL && status != BridgeStatus.TRAVELER;
	}

	public boolean isObserver() {
		return isObserverStatus(bridgeStatus);
	}

	/** Guild-only commands are hidden from travelers; an unverified player keeps them, as before. */
	final java.util.function.Predicate<FabricClientCommandSource> guildOnly = source -> !isTraveler();
	/** Member-only commands (events/cycle leaderboards) are hidden from travelers AND observers. */

	/** In-game guild rank last reported by the backend, or empty if unknown. */
	public String liveGuildRank() {
		return liveGuildRank;
	}

	/** Discord rank last reported by the backend, or empty if unknown. */
	public String liveDiscordRank() {
		return liveDiscordRank;
	}

	boolean onWynncraft;

	public boolean onWynncraft() {
		return onWynncraft;
	}
	private volatile boolean pendingCenteredEmotePicker;
	// Non-null when the bridge rejected our connection; holds the error code
	// ("version_rejected", "not_member", "http_401", etc.) so onClientTick can
	// show the right message once the player is loaded.
	private volatile String pendingConnectionCode;

	// Set on game join, sent once the bridge connects, cleared on send/disconnect, so
	// a "logged in" notice fires per game session (not on every WS reconnect).
	private volatile boolean loginPending;
	// True when the player is confirmed to be in a Wynncraft game world (or class
	// selection screen). False while in queue, on the title screen, or AFK-queued.
	// Set by welcome-message detection and a periodic tab-list check; cleared on disconnect.
	private volatile boolean inGameWorld = false;
	// /class selection has a Wynncraft tab list too, but commands such as /guild log are
	// unavailable until the selected class has entered an actual game world.
	volatile boolean enteredWynnGameWorld;
	// Tick counters for the periodic tab check and presence heartbeat.
	private int tabCheckTick = 0;
	private int presenceTick = 0;
	private int storageCheckTick = 0;
	private static final int TAB_CHECK_INTERVAL_TICKS = 60; // 3 s at 20 tps
	private static final int PRESENCE_INTERVAL_TICKS = 600; // 30 s at 20 tps
	private static final int STORAGE_CHECK_INTERVAL_TICKS = 10; // 0.5 s at 20 tps
	// Paused pending Wynncraft moderator confirmation of what's allowed for
	// unattended background menu reads — GuildLogSync.tick()'s autonomous periodic
	// pass opens /guild manage and /guild log invisibly with no player action behind it.
	// GiftProgressScreen-protected reads (the pre-gift baseline and post-gift
	// confirmation, both Chief-triggered and screen-blocked for their whole
	// duration) are a separate mechanism and are unaffected by this flag. Also
	// gated on isChief() below — the backend only trusts/acts on a Chief's own
	// report anyway (no more consensus from any member), so a non-Chief running
	// this scan would just be wasted background container work.
	private static final boolean BACKGROUND_SYNC_ENABLED = false;
	// Last {aspects, tomes, emeralds} relayed, so an unchanged read isn't re-sent.
	private volatile long[] lastStorageSent = null;

	/** The live mod instance (used by the chat-capture mixin). */
	public static EdenModClient instance() {
		return instance;
	}

	public BridgeConfig config() {
		return config;
	}

	public void requestCenteredEmotePicker() {
		pendingCenteredEmotePicker = true;
	}

	public boolean consumeCenteredEmotePickerRequest() {
		boolean pending = pendingCenteredEmotePicker;
		pendingCenteredEmotePicker = false;
		return pending;
	}

	public boolean matchesOpenEmotePickerMouse(net.minecraft.client.input.MouseButtonEvent event) {
		return openEmotePickerKey.matchesMouse(event);
	}

	public boolean isOpenEmotePickerMouseBound() {
		return openEmotePickerKey.saveString().startsWith("key.mouse.");
	}

	public boolean matchesOpenEmotePickerKey(net.minecraft.client.input.KeyEvent event) {
		return openEmotePickerKey.matches(event);
	}

	/**
	 * If the picker shares chat's gameplay keybind, vanilla opens chat before the chat
	 * screen can inspect the triggering press. Detect that held key during chat init
	 * so the picker still opens without requiring a second press.
	 */
	public boolean shouldOpenEmotePickerOnChatOpen() {
		Minecraft mc = Minecraft.getInstance();
		if (!shouldAllowGameplayEmotePickerOpen() || isOpenEmotePickerMouseBound() || mc.options == null) {
			return false;
		}
		return edenmod$matchesGameplayChatKeybind(mc.options.keyChat) || edenmod$matchesGameplayChatKeybind(mc.options.keyCommand);
	}

	/** Queue the emote picker for the next chat screen, opening chat if needed. */
	public void openCenteredEmotePicker() {
		Minecraft mc = Minecraft.getInstance();
		requestCenteredEmotePicker();
		mc.execute(() -> {
			if (!(mc.screen instanceof ChatScreen)) {
				mc.setScreen(new ChatScreen("", false));
			}
		});
	}

	private volatile String currentWynnWorld = "";

	public String currentWynnWorld() {
		return currentWynnWorld;
	}

	private boolean shouldAllowGameplayEmotePickerOpen() {
		if (!config.emotePickerOpenFromGameplay) {
			return false;
		}
		return switch (config.chatEmoteToolsMode) {
			case UI, UI_AND_AUTO -> true;
			case AUTO, NONE -> false;
		};
	}

	private boolean shouldOpenEmotePickerFromGameplay(Minecraft client) {
		return shouldAllowGameplayEmotePickerOpen() && client.screen == null;
	}

	private boolean edenmod$matchesGameplayChatKeybind(KeyMapping vanillaKey) {
		return openEmotePickerKey.saveString().equals(vanillaKey.saveString()) && openEmotePickerKey.isDown();
	}

	/** The guild reward helper (rank lookups + gifting). */
	public GuildRewards guildRewards() {
		return guildRewards;
	}

	/** The Guild Log/Manage sync session, whose report methods a foreground scraper reuses. */
	public GuildLogSync guildLogSync() {
		return guildLogSync;
	}

	public GuildAllyManager guildAllyManager() {
		return guildAllyManager;
	}

	/**
	 * Whether the player is a Chief, Owner, or Strategist according to the bridge or Wynncraft.
	 * If rank has not yet been fetched/verified, defaults to true so legitimate Strategists
	 * are not locked out; the in-game diplomacy menu validates permissions definitively.
	 */
	public boolean isChiefOwnerOrStrategist() {
		if (liveGuildRank != null && !liveGuildRank.isBlank()) {
			return liveGuildRank.equalsIgnoreCase("owner") || liveGuildRank.equalsIgnoreCase("chief") || liveGuildRank.equalsIgnoreCase("strategist");
		}
		if (guildRewards.hasKnownRank()) {
			return guildRewards.isChiefOwnerOrStrategist();
		}
		guildRewards.ensureFresh(playerName());
		return true;
	}

	public void onWorldRespawn() {
		enteredWynnGameWorld = true;
		guildLogSync.onWorldJoin();
		tel.eden.mod.war.eco.TerritoryGuideController.reset();
		tel.eden.mod.raid.tcc.TccLabyrinthTracker.reset();
		tel.eden.mod.raid.WitnessCooldownTracker.reset();
		tel.eden.mod.raid.WatchedBeamTracker.reset();
		tel.eden.mod.war.WarStartPingTracker.reset();
	}

	/** Packet hooks for the invisible guild-log query (mirrors Wynntils' query path). */
	public boolean onGuildLogOpenScreen(ClientboundOpenScreenPacket packet) {
		return guildLogSync.onOpenScreen(packet);
	}

	public boolean onGuildLogContent(int containerId, int stateId, List<net.minecraft.world.item.ItemStack> items) {
		return guildLogSync.onContainerContent(containerId, stateId, items);
	}

	public boolean onGuildLogSlot(int containerId, int stateId, int slot, net.minecraft.world.item.ItemStack item) {
		return guildLogSync.onContainerSlot(containerId, stateId, slot, item);
	}

	public void onGuildLogContainerClosed(int containerId) {
		guildLogSync.onContainerClosed(containerId);
	}

	/** Suppress only the packet sound produced by Eden-owned hidden menu clicks. */
	public boolean shouldMuteBackgroundMenuClick(SoundEvent sound, SoundSource source) {
		return backgroundContainers.shouldMuteMenuClick(sound, source);
	}

	@Override
	public void onInitializeClient() {
		instance = this;
		config = BridgeConfig.load();
		if (config.territoryActivePreset != null && !config.territoryActivePreset.isBlank()) {
			try {
				tel.eden.mod.war.eco.TerritoryGuideController.setActivePreset(tel.eden.mod.war.eco.TerritoryPresetCodec.parse(config.territoryActivePreset));
			} catch (Exception ignored) {
			}
		}
		commandShortcuts.refreshCommandKeybinds();

		// Relay the guild's live reward storage to the backend counter: the exact value
		// after a gift run, and (in onClientTick) whenever a Chief opens the menu.
		guildRewards.setStorageReporter(this::relayStorage);
		// The in-game full-storage nudge now lives server-side as a chat warning
		// (storage_fullness_alert_tick), so this only needs to forward the counts.
		guildLogSync.setStorageReporter(storage -> relayStorage(storage.aspects(), storage.tomes(), storage.emeralds()));
		guildLogSync.setManageReporter(snapshot -> {
			BridgeWebSocketClient current = socket;
			if (current != null) {
				current.sendGuildManageStatus(snapshot);
			}
		});
		// The bounded Guild Log menu supplies reconciliation evidence only. Its typed
		// reward/bank rows are sent without raw lore; immediate chat/ticker reporting
		// remains the live path until production reconciliation proves itself.
		guildLogSync.setReporter((category, entries) -> {
			BridgeWebSocketClient current = socket;
			if (current == null) {
				return;
			}
			current.sendGuildLogSnapshot(category, entries.stream().map(tel.eden.mod.guild.GuildLogEventParser::parse).flatMap(Optional::stream).toList());
		});
		guildLogSync.setFullScanReporter((category, page, entries) -> {
			BridgeWebSocketClient current = socket;
			if (current == null) {
				return;
			}
			java.util.List<tel.eden.mod.guild.GuildLogEvent> events = GuildLogSync.isTextCategory(category) ? entries.stream().map(GuildLogSync::textEvent).toList() : entries.stream().map(tel.eden.mod.guild.GuildLogEventParser::parse).flatMap(Optional::stream).toList();
			current.sendGuildLogFullScanPage(category, events);
		});
		tel.eden.mod.chat.PlayerNameResolver.setMemberNames(guildRewards::memberNames);
		guildRewards.setPostGiftReconciler(guildLogSync::requestSoon);
		guildRewards.setPreRunNicknameReader(() -> {
			try {
				guildLogSync.readCharacterInfo().get(10, TimeUnit.SECONDS);
			} catch (Exception e) {
				LOGGER.warn("Character info read before the gift run failed", e);
			}
		});
		guildRewards.setPostRunLogScanDue(() -> {
			boolean recent = guildLogSync.scannedWithin(GuildLogSync.AUTO_SCAN_COOLDOWN_MS);
			if (recent) {
				LOGGER.info("Guild log full scan: skipped after the gift run, one finished within the last 5 minutes");
			}
			return !recent;
		});
		guildRewards.setPostRunLogScan(progress -> {
			long started = System.currentTimeMillis();
			try {
				return guildLogSync.scanWholeLog(progress).get(2, TimeUnit.MINUTES);
			} catch (Exception e) {
				LOGGER.warn("Guild log full scan after gift run failed after {}ms", System.currentTimeMillis() - started, e);
				return -1;
			}
		});
		guildRewards.setPreGiftEvidenceSupplier(() -> {
			try {
				return guildLogSync.reconcileNow().get(20, TimeUnit.SECONDS);
			} catch (Exception e) {
				throw new IllegalStateException("Guild Log baseline unavailable", e);
			}
		});
		guildRewards.setPostGiftEvidenceSupplier(() -> {
			try {
				// GuildLogSync itself retries internally for up to 20s (Wynncraft's log
				// can lag behind a just-completed payout) — this outer bound just needs
				// margin over that plus per-attempt scan overhead, not to race it.
				return guildLogSync.reconcileAfterBaseline().get(45, TimeUnit.SECONDS);
			} catch (Exception e) {
				throw new IllegalStateException("Guild Log reconciliation unavailable", e);
			}
		});
		guildRewards.setRewardDeductSender((rewardKind, target, amount) -> {
			BridgeWebSocketClient current = socket;
			if (current != null) {
				current.sendRewardDeductRequest(rewardKind, target, amount, false);
			}
		});
		// Exclusive use of the gifting automation, coordinated through the bridge so two
		// Chiefs' mods can never drive the guild-manage menu at the same time.
		guildRewards.setGiftLockGateway(rewards.giftLockGateway());

		KeyMapping.Category edenCategory = new KeyMapping.Category(net.minecraft.resources.Identifier.parse("edenmod"));
		openConfigKey = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.edenmod.open_config", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, edenCategory));
		createPartyKey = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.edenmod.open_menu", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_L, edenCategory));
		openEmotePickerKey = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.edenmod.open_emote_picker", InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, edenCategory));
		openTerritoryMapKey = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.edenmod.open_territory_map", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_J, edenCategory));
		TerritoryMenuKeybind.register(edenCategory);
		TerritoryOutlineRenderer.register(edenCategory);
		tel.eden.mod.render.IrisCompat.register();
		tel.eden.mod.render.Gammabright.register(edenCategory);
		tel.eden.mod.emote.EmoteWheel.register(edenCategory);
		tel.eden.mod.raid.tcc.TccLabyrinthTracker.registerKeybind(edenCategory);
		tel.eden.mod.raid.LightTowerGuide.registerKeybind(edenCategory);
		WarTracker.setReporter(wars::relayWarAttended);
		tel.eden.mod.map.TerritoryMapService.warmOnLaunch();

		// War-suite 2D HUD overlays, drawn only while on Wynncraft.
		HudRenderCallback.EVENT.register((graphics, tickCounter) -> {
			if (onWynncraft) {
				if (!isObserver()) {
					WarHud.render(config, graphics);
				}
				tel.eden.mod.raid.tcc.TccLabyrinthMapHud.render(config, graphics);
				tel.eden.mod.raid.WitnessCooldownTracker.render(config, graphics);
				tel.eden.mod.raid.BloodPoolTracker.render(config, graphics);
				tel.eden.mod.raid.LightTowerHelper.render(config, graphics);
				tel.eden.mod.raid.WatchedBeamTracker.render(config, graphics);
			}
		});
		// War-suite territory outlines, added to the per-frame gizmo collector during
		// entity rendering.
		WorldRenderEvents.AFTER_ENTITIES.register(context -> {
			if (onWynncraft) {
				if (!isObserver()) {
					BeaconManager.render(config);
				}
				tel.eden.mod.raid.LightTowerHelper.renderWorld(config);
				TerritoryOutlineRenderer.render();
			}
		});

		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
			enteredWynnGameWorld = false;
			guildLogSync.onWorldJoin();
			parties.cancelQueuedCommands();
			loginPending = true;
			// Fresh connection: drop the packet-captured scoreboard and this world's timer
			// tracking. The war board itself survives a world swap (the bridge socket stays
			// open and keeps it current); disconnect() clears it fully.
			ScoreboardCapture.reset();
			// Not RaidPartyTracker: leaving a raid instance is a server swap that lands up to
			// ~70s before the guild completion line, and wiping the tally here sent that
			// completion with no allies. It is consumed on completion and cleared on disconnect.
			rewards.clearOptOutState();
			AllianceMenuScraper.reset();
			GuildMenuScraper.reset();
			UUID accountUuid = client.player != null ? client.player.getUUID() : (client.getUser() != null ? client.getUser().getProfileId() : null);
			AttackTimerMenu.onWorldJoin(accountUuid);
			tel.eden.mod.raid.tcc.TccLabyrinthTracker.reset();
			tel.eden.mod.raid.WitnessCooldownTracker.reset();
			tel.eden.mod.raid.WatchedBeamTracker.reset();
			tel.eden.mod.raid.BloodPoolTracker.reset();
			tel.eden.mod.raid.BloodPoolTracker.forgetBar();
			tel.eden.mod.raid.LightTowerHelper.reset();
			tel.eden.mod.raid.LightTowerGuide.reset();
			tel.eden.mod.raid.PartyFinderGambitScraper.reset();
			tel.eden.mod.war.WarStartPingTracker.reset();
			tel.eden.mod.war.radiance.RadianceTracker.onJoin();
			tel.eden.mod.war.eco.TerritoryGuideController.reset();
			guildAllyManager.requestCancel();
			wiki.onWorldJoin();
			// Connect if applicable; the backend reports link/membership standing via
			// authOk (handleAuthStatus), which drives any "please link" prompt.
			evaluateGating(client);
			updates.checkForUpdate();
			if (onWynncraft) {
				tel.eden.mod.map.TerritoryMapService.requestRefresh(false);
				if (accountUuid != null) {
					tel.eden.mod.map.TerritoryMapService.requestPlayerGuild(accountUuid);
				}
				guildRewards.ensureFresh(playerName());
			}
		});
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> disconnect());
		ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) -> {
			dispatcher.register(ClientCommandManager.literal("eden").executes(ctx -> openOverviewGui(ctx.getSource())).then(ClientCommandManager.literal("config").executes(ctx -> {
				Minecraft mc = Minecraft.getInstance();
				mc.execute(() -> mc.setScreen(BridgeConfigScreen.create(mc.screen, EdenModClient.instance())));
				return 1;
			})).then(ClientCommandManager.literal("online").requires(guildOnly).executes(ctx -> {
				requestOnline(ctx.getSource());
				return 1;
			})).then(mail.buildMailCommand()).then(rewards.buildAspectsCommand()).then(rewards.buildEmeraldsCommand()).then(rewards.buildWarpayCommand()).then(rewards.buildRaffleCommand()).then(rewards.buildRewardsCommand()).then(ClientCommandManager.literal("cf").executes(ctx -> {
				requestCoinflip(ctx.getSource());
				return 1;
			})).then(ClientCommandManager.literal("diceroll").executes(ctx -> {
				requestDiceroll(ctx.getSource());
				return 1;
			})).then(ClientCommandManager.literal("tc").then(ClientCommandManager.argument("message", StringArgumentType.greedyString()).executes(ctx -> sendTravelerChat(ctx.getSource(), StringArgumentType.getString(ctx, "message"))))).then(ClientCommandManager.literal("emojis").executes(ctx -> {
				showEmojis(ctx.getSource());
				return 1;
			})).then(parties.buildPartyCommand()).then(parties.buildAnnihilationCommand()).then(commandShortcuts.buildCommandCommand()).then(ClientCommandManager.literal("reply").requires(guildOnly).then(ClientCommandManager.argument("messageId", StringArgumentType.word()).executes(ctx -> handleReplyCommand(StringArgumentType.getString(ctx, "messageId"))))).then(ClientCommandManager.literal("treply").then(ClientCommandManager.argument("messageId", StringArgumentType.word()).executes(ctx -> handleTravelerReplyCommand(StringArgumentType.getString(ctx, "messageId"))))).then(updates.buildUpdateCommand()).then(rewards.buildGiftCommand()).then(rewards.buildDeductCommand()).then(wars.buildAllyCommand()).then(radiance.buildRadianceCommand()).then(cycleLeaderboards.buildCycleCommand()).then(wiki.buildWikiCommand()).then(ClientCommandManager.literal("map").executes(ctx -> {
				if (!onWynncraft) {
					ctx.getSource().sendFeedback(Component.literal("You must be on Wynncraft to open the territory map.").withStyle(net.minecraft.ChatFormatting.RED));
					return 0;
				}
				Minecraft.getInstance().execute(this::openTerritoryMapGui);
				return 1;
			})).then(rewards.buildLogScanCommand()).then(rewards.buildDumpCommand()).then(wars.buildWarsCommand()).then(ClientCommandManager.literal("congratulate").then(ClientCommandManager.argument("name", StringArgumentType.word()).executes(ctx -> {
				congratulate(ctx.getSource(), StringArgumentType.getString(ctx, "name"));
				return 1;
			}))).then(ClientCommandManager.literal("debug").executes(ctx -> {
				for (String line : AttackTimerMenu.debugSidebarLines()) {
					ctx.getSource().sendFeedback(Component.literal("[debug] " + line).withStyle(ChatFormatting.AQUA));
				}
				for (String line : RaidPartyTracker.debugState()) {
					ctx.getSource().sendFeedback(Component.literal("[debug] " + line).withStyle(ChatFormatting.AQUA));
				}
				for (String line : RaidReadyTracker.debugState()) {
					ctx.getSource().sendFeedback(Component.literal("[debug] " + line).withStyle(ChatFormatting.AQUA));
				}
				for (String line : PartyHealthTracker.debugState()) {
					ctx.getSource().sendFeedback(Component.literal("[debug] " + line).withStyle(ChatFormatting.GREEN));
				}
				return 1;
			})).then(ClientCommandManager.literal("help").executes(ctx -> {
				showHelp(ctx.getSource());
				return 1;
			})));
			dispatcher.register(ClientCommandManager.literal("e").then(ClientCommandManager.argument("message", StringArgumentType.greedyString()).executes(ctx -> sendTravelerChat(ctx.getSource(), StringArgumentType.getString(ctx, "message")))));
		});

		updates.startBootVerify();

		LOGGER.info("EdenMod initialised");
	}

	private void onClientTick(Minecraft client) {
		tel.eden.mod.render.Gammabright.onTick(client);
		if (onWynncraft) {
			TerritoryData.onTick();
			TerritoryMenuKeybind.onTick(client);
			TerritoryOutlineRenderer.onTick(client);
			if (!isObserver()) {
				WarDPS.onTick(config);
			}
			WarTracker.onTick();
			if (!isObserver()) {
				tel.eden.mod.war.radiance.RadianceTracker.onClientTick(config, client);
			}
			RaidPartyTracker.onTick();
			RaidReadyTracker.onClientTick();
			tel.eden.mod.raid.tcc.TccLabyrinthTracker.tick(config, socket);
			tel.eden.mod.raid.BloodPoolTracker.tick(config, socket);
			tel.eden.mod.raid.LightTowerHelper.tick(config, socket);
			tel.eden.mod.raid.LightTowerGuide.tick(config, socket);
			tel.eden.mod.raid.WatchedBeamTracker.tick();
			PartyHealthTracker.tick();
			AttackMenuScraper.onTick(client);
			AllianceMenuScraper.onTick(client);
			GuildMenuScraper.onTick(client);
			tel.eden.mod.raid.PartyFinderGambitScraper.onTick(client);
			tel.eden.mod.chat.CharacterInfoNickname.onTick(client);
			if (!isObserver()) {
				AttackTimerMenu.onTick(socket);
			}
			tel.eden.mod.emote.EmoteWheel.onTick(client);
			tel.eden.mod.emote.UnlockedEmoteDetector.onTick(client);
			tel.eden.mod.map.TerritoryMapService.tickBackground();
			if (!isObserver()) {
				tel.eden.mod.map.TerritoryManageMapScreen.tickExternalManageFallback(client);
			}
			BridgeWebSocketClient current = socket;
			if (current != null) {
				wars.onConnectedWarTick(current);
			}
		}
		tel.eden.mod.map.TerritoryMapTexture.tickRelease();
		while (openConfigKey.consumeClick()) {
			client.setScreen(BridgeConfigScreen.create(client.screen, this));
		}
		while (createPartyKey.consumeClick()) {
			if (onWynncraft) {
				openMenuGui();
			} else {
				display(() -> Component.literal("You must be on Wynncraft to open the Eden menu.").withStyle(net.minecraft.ChatFormatting.RED));
			}
		}
		while (openEmotePickerKey.consumeClick()) {
			// ChatScreenMixin handles picker input while chat is already open. Only the
			// gameplay-entry path goes through this tick hook, keeping the hot path to one
			// cheap screen/config check and preventing stale queued clicks from replaying.
			if (shouldOpenEmotePickerFromGameplay(client)) {
				openCenteredEmotePicker();
			}
		}
		while (openTerritoryMapKey.consumeClick()) {
			if (onWynncraft) {
				openTerritoryMapGui();
			} else {
				display(() -> Component.literal("You must be on Wynncraft to open the territory map.").withStyle(net.minecraft.ChatFormatting.RED));
			}
		}
		commandShortcuts.pollCommandKeybinds(client);
		updates.showUpdateNotices(client);

		String connCode = pendingConnectionCode;
		if (connCode != null && client.player != null) {
			pendingConnectionCode = null;
			switch (connCode) {
				case "version_rejected" -> display(() -> Component.literal("[EdenMod] This mod version is no longer accepted by the bridge — use /eden update to upgrade.").withStyle(ChatFormatting.RED));
				case "session_unverified" -> display(() -> Component.literal("[EdenMod] Couldn't verify your Minecraft session — make sure you're logged into the account you linked, then rejoin.").withStyle(ChatFormatting.RED));
				case "http_401" -> {
					Component btn = openConfigButton();
					display(() -> DiscordChatFormatter.tokenExpired(btn));
				}
				default -> display(() -> Component.literal("[EdenMod] Could not connect to the bridge. Try re-linking via /eden config.").withStyle(ChatFormatting.RED));
			}
		}
		// Tab check every 3 seconds: Wynncraft populates the tab list with "Global [XX]"
		// column headers when the player is in a game world or class selection screen,
		// and sends nothing in the queue. This drives the dormant/active state directly.
		if (onWynncraft && ++tabCheckTick >= TAB_CHECK_INTERVAL_TICKS) {
			tabCheckTick = 0;
			setInGameWorld(checkWynncraftTabActive(client));
		}
		// Presence heartbeat every 30 seconds: keeps the server's state fresh even if
		// an intermediate sendPresence call was dropped.
		if (++presenceTick >= PRESENCE_INTERVAL_TICKS) {
			presenceTick = 0;
			BridgeWebSocketClient current = socket;
			if (current != null && onWynncraft) {
				current.sendPresence(inGameWorld);
			}
		}
		// Passive guild-storage read: while a Chief has the rewards menu open (and no
		// gift run is driving it), snapshot aspects/tomes/emeralds and relay on change,
		// so the Discord counter stays live without the mod ever auto-opening a menu.
		if (onWynncraft && ++storageCheckTick >= STORAGE_CHECK_INTERVAL_TICKS) {
			storageCheckTick = 0;
			if (socket != null && !guildRewards.isGiftInProgress()) {
				long[] counts = guildRewards.readAllCounts();
				if (counts != null) {
					relayStorage((int) counts[0], (int) counts[1], counts[2]);
				}
			}
		}
		guildLogSync.tick(BACKGROUND_SYNC_ENABLED && onWynncraft && enteredWynnGameWorld && !guildRewards.isGiftInProgress() && guildRewards.isChief());
	}

	/** Relay a guild reward-storage snapshot over the bridge, skipping unchanged values. */
	private void relayStorage(int aspects, int tomes, long emeralds) {
		long[] snapshot = {aspects, tomes, emeralds};
		if (java.util.Arrays.equals(snapshot, lastStorageSent)) {
			return;
		}
		BridgeWebSocketClient current = socket;
		if (current == null) {
			return;
		}
		lastStorageSent = snapshot;
		current.sendGuildStorage(aspects, tomes, emeralds);
	}

	/** Re-evaluate server gating + connection state after a (re)connect. */
	public void evaluateGating(Minecraft client) {
		var server = client.getCurrentServer();
		boolean integrated = client.getSingleplayerServer() != null;
		onWynncraft = !integrated && server != null && Wynncraft.isWynncraft(server.ip);
		// No local link check: connect whenever enabled on Wynncraft. The backend
		// verifies the Minecraft session and reports standing (link/membership) via
		// authOk, keeping unlinked/non-member players connected as observers.
		if (onWynncraft && config.enabled) {
			connect();
		} else {
			disconnect();
		}
	}

	private synchronized void connect() {
		// The v2 endpoint authenticates the live Minecraft session on every
		// connection, so the socket no longer depends on a JWT and never needs
		// rebuilding: if one already exists, it is current.
		if (socket != null) {
			return;
		}
		try {
			socket = BridgeWebSocketClient.create(BridgeConfig.DEFAULT_BACKEND_URL, MOD_VERSION, new BridgeWebSocketClient.MessageSink() {
				@Override
				public void onDiscordMessage(String author, String content, String replyTo, String replyExcerpt, String color, String messageId) {
					if (!config.discordBridgeMessages) {
						return;
					}
					displayColored(color, () -> DiscordChatFormatter.format(author, content, replyTo, replyExcerpt, messageId));
				}

				@Override
				public void onTravelerChat(String author, String content, String source, String tier, String color, String replyTo, String replyExcerpt, String messageId, String item) {
					if (!config.travelerChat) {
						return;
					}
					displayColored(color, () -> {
						// Decoded on the client thread, like Wynntils does for server chat.
						Optional<WynntilsItemDecoder.Hover> hover = item.isEmpty() ? Optional.empty() : WynntilsItemDecoder.hover(item);
						String label = hover.map(WynntilsItemDecoder.Hover::label).orElse(null);
						Style style = hover.map(h -> Style.EMPTY.withColor(h.rgb()).withUnderlined(true).withHoverEvent(new HoverEvent.ShowItem(h.stack()))).orElse(null);
						return DiscordChatFormatter.travelerChat(author, content, replyTo, replyExcerpt, messageId, tier, "discord".equals(source), label, style);
					});
				}

				@Override
				public void onLoginNotice(String username, String color) {
					if (config.loginLogoutMode == BridgeConfig.LoginLogoutMode.HIDE_ALL) {
						return;
					}
					displayColored(color, () -> DiscordChatFormatter.loginNotice(username));
				}

				@Override
				public void onLogoutNotice(String username, String color) {
					if (config.loginLogoutMode == BridgeConfig.LoginLogoutMode.HIDE_ALL) {
						return;
					}
					displayColored(color, () -> DiscordChatFormatter.logoutNotice(username));
				}

				@Override
				public void onOnlineList(java.util.List<String> users, String color) {
					displayColored(color, () -> DiscordChatFormatter.onlineList(users));
				}

				@Override
				public void onAspectsPending(java.util.List<PendingEntry> entries, String error, String color) {
					rewards.onAspectsPending(entries, error, color);
				}

				@Override
				public void onEmeraldsPending(java.util.List<PendingEntry> entries, String error, String color) {
					rewards.onEmeraldsPending(entries, error, color);
				}

				@Override
				public void onAspectGiveaway(java.util.List<GiveawayCandidate> candidates, int storageAspects, String error, String color) {
					rewards.onAspectGiveaway(candidates, storageAspects, error, color);
				}

				@Override
				public void onRewardStatus(boolean aspectsBlocked, boolean emeraldsBlocked, boolean warpayBlocked, boolean raffleBlocked, int pendingAspects, long pendingEmeralds, long pendingWarpay, String error, String color) {
					rewards.onRewardStatus(aspectsBlocked, emeraldsBlocked, warpayBlocked, raffleBlocked, pendingAspects, pendingEmeralds, pendingWarpay, error, color);
				}

				@Override
				public void onRewardOptOutReply(String rewardKind, boolean blocked, String error, String color) {
					rewards.onRewardOptOutReply(rewardKind, blocked, error, color);
				}

				@Override
				public void onRewardDeductReply(String target, String rewardKind, int amount, int remaining, String error, String color) {
					rewards.onRewardDeductReply(target, rewardKind, amount, remaining, error, color);
				}

				@Override
				public void onGiftLockReply(boolean granted, String error, String holder, int retryAfterSeconds) {
					rewards.onGiftLockReply(granted, error, holder, retryAfterSeconds);
				}

				@Override
				public void onPartyUpdate(String event, String actor, PartyInfo party, String color) {
					parties.onPartyUpdate(event, actor, party, color);
				}

				@Override
				public void onPartyConfig(boolean festivalEnabled, boolean annihilationActive) {
					parties.onPartyConfig(festivalEnabled, annihilationActive);
				}

				@Override
				public void onPartyList(java.util.List<PartyInfo> parties, String color) {
					EdenModClient.this.parties.onPartyList(parties, color);
				}

				@Override
				public void onPartyFeedback(String message, String color) {
					parties.onPartyFeedback(message, color);
				}

				@Override
				public void onWarCounts(int days, java.util.List<WarCountEntry> entries, String requester, String color) {
					wars.onWarCounts(days, entries, requester, color);
				}

				@Override
				public void onWarBoard(java.util.List<WarBoardEntry> entries) {
					wars.onWarBoard(entries);
				}

				@Override
				public void onRadianceRequest(String sender, int tier) {
					radiance.onRadianceRequest(sender, tier);
				}

				@Override
				public void onRadianceLinked(String partner, int partnerTier, boolean mutual) {
					radiance.onRadianceLinked(partner, partnerTier, mutual);
				}

				@Override
				public void onRadianceDisconnected(String partner, boolean initiatedBySelf) {
					radiance.onRadianceDisconnected(partner, initiatedBySelf);
				}

				@Override
				public void onRadianceStatus(String state, String partner, int partnerTier) {
					radiance.onRadianceStatus(state, partner, partnerTier);
				}

				@Override
				public void onRadianceFeedback(boolean ok, String message) {
					radiance.onRadianceFeedback(ok, message);
				}

				@Override
				public void onRadianceCast(String sender, String senderUuid, int tier, long remainingMs, long timestamp) {
					radiance.onRadianceCast(sender, senderUuid, tier, remainingMs, timestamp);
				}

				@Override
				public void onTccMapPos(String sender, String senderUuid, double x, double y, double z, float yaw, boolean isWings) {
					raidPeers.onTccMapPos(sender, senderUuid, x, y, z, yaw, isWings);
				}

				@Override
				public void onTccGolemDefeated(String sender, String golemId) {
					raidPeers.onTccGolemDefeated(sender, golemId);
				}

				@Override
				public void onTccExitReached(String sender, String path, double x, double z) {
					raidPeers.onTccExitReached(sender, path, x, z);
				}

				@Override
				public void onBloodPool(String sender, String senderUuid, int pct, int cap) {
					raidPeers.onBloodPool(sender, senderUuid, pct, cap);
				}

				@Override
				public void onLightGuide(String sender, String senderUuid, boolean guiding, double x, double y, double z) {
					raidPeers.onLightGuide(sender, senderUuid, guiding, x, y, z);
				}

				@Override
				public void onWitnessKill(String sender, String senderUuid, long timestamp) {
					raidPeers.onWitnessKill(sender, senderUuid, timestamp);
				}

				@Override
				public void onConnectionRejected(String code) {
					pendingConnectionCode = code;
					Minecraft.getInstance().execute(() -> {
						socket = null;
						tel.eden.mod.war.radiance.RadianceTracker.onServerDisconnected();
					});
				}

				@Override
				public void onSocketDisconnected() {
					Minecraft.getInstance().execute(tel.eden.mod.war.radiance.RadianceTracker::onServerDisconnected);
				}

				@Override
				public void onPillMessage(String label, String content, String colorHex, boolean bold, boolean own) {
					if (GAMES_PILL_LABEL.equals(label) && config.gameDisplayMode != BridgeConfig.GameDisplayMode.ALL) {
						// React Only still shows your own coinflip/diceroll result; every
						// other "eden"-labelled message (streaks, gambit resets, reward
						// summaries, other players' rolls, ...) stays hidden.
						boolean ownRoll = config.gameDisplayMode == BridgeConfig.GameDisplayMode.REACTIONS && isOwnGameResult(content);
						if (!ownRoll) {
							return;
						}
					}
					if ("reactions".equals(label) && config.gameDisplayMode == BridgeConfig.GameDisplayMode.NONE) {
						return;
					}
					if ("streak".equals(label) && !shouldDisplayStreakPill(config.loginLogoutMode, own)) {
						return;
					}
					Integer colorRgb = null;
					if (colorHex != null && !colorHex.isEmpty()) {
						try {
							colorRgb = Integer.parseInt(colorHex, 16);
						} catch (NumberFormatException ignored) {
							// malformed color: fall back to the default gold pill
						}
					}
					Integer finalColorRgb = colorRgb;
					display(() -> DiscordChatFormatter.pill(label, content, finalColorRgb, bold));
				}

				@Override
				public void onMailDelivery(java.util.List<MailEntry> mails) {
					mail.onMailDelivery(mails);
				}

				@Override
				public void onGameFeedback(String message, String color) {
					displayColored(color, () -> DiscordChatFormatter.systemLine(message, net.minecraft.ChatFormatting.GOLD));
				}

				@Override
				public void onAllyActivity(java.util.List<AllyActivityEntry> entries) {
					wars.onAllyActivity(entries);
				}

				@Override
				public void onWikiReply(WikiReplyData reply) {
					wiki.onWikiReply(reply);
				}

				@Override
				public void onCycleLeaderboard(tel.eden.mod.net.CycleLeaderboardData.CycleSnapshot snapshot) {
					cycleLeaderboards.onCycleLeaderboard(snapshot);
				}

				@Override
				public void onLifetimeLeaderboard(tel.eden.mod.net.CycleLeaderboardData.LifetimeSnapshot snapshot) {
					cycleLeaderboards.onLifetimeLeaderboard(snapshot);
				}

				@Override
				public void onCycleConcluded(tel.eden.mod.net.CycleLeaderboardData.ConcludedCycleSummary summary) {
					cycleLeaderboards.onCycleConcluded(summary);
				}

				@Override
				public void onAuthStatus(boolean linked, boolean member, boolean traveler, String guildRank, String discordRank) {
					handleAuthStatus(linked, member, traveler, guildRank, discordRank);
				}
			}, EdenModClient::authenticateSession);
			socket.start();
		} catch (IllegalArgumentException e) {
			LOGGER.warn("Not connecting: {}", e.getMessage());
			socket = null;
		}
	}

	/**
	 * Answer a v2 session challenge: run Mojang's {@code joinServer} for the current
	 * account against the {@code serverId} it is given (derived from the server's nonce,
	 * see {@code BridgeWebSocketClient.joinId}) and return the IGN to
	 * report. The access token is sent only to Mojang. The bridge then verifies the
	 * join via {@code hasJoined} — so a patched mod cannot fake this, and a copied
	 * token is useless to anyone not logged into this Minecraft account.
	 */
	private static String authenticateSession(String serverId) throws Exception {
		Minecraft mc = Minecraft.getInstance();
		User user = mc.getUser();
		MinecraftSessionService sessionService = new YggdrasilAuthenticationService(mc.getProxy()).createMinecraftSessionService();
		sessionService.joinServer(user.getProfileId(), user.getAccessToken(), serverId);
		return user.getName();
	}

	/** A clickable "[B]" button (or whatever key is bound) that opens the config screen. */
	private Component openConfigButton() {
		String keyName = openConfigKey.getTranslatedKeyMessage().getString();
		Style style = Style.EMPTY.withColor(ChatFormatting.AQUA).withUnderlined(true).withClickEvent(new ClickEvent.RunCommand("/eden config")).withHoverEvent(new HoverEvent.ShowText(Component.literal("Open EdenMod settings")));
		return Component.literal("[" + keyName + "]").setStyle(style);
	}

	private void requestOnline(FabricClientCommandSource source) {
		BridgeWebSocketClient current = socket;
		if (current == null) {
			source.sendFeedback(notConnected());
			return;
		}
		current.sendOnlineRequest();
	}

	/** One-shot congratulate: DM the configured message if the button is unclaimed. */
	private void congratulate(FabricClientCommandSource source, String name) {
		if (!ChatDecorators.consumePending(name)) {
			source.sendFeedback(DiscordChatFormatter.systemLine(name + " has nothing to be congratulated for!", ChatFormatting.GOLD));
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.getConnection() != null) {
			mc.getConnection().sendCommand("msg " + name + " " + config.congratsMessage);
		}
	}

	private void requestCoinflip(FabricClientCommandSource source) {
		BridgeWebSocketClient current = socket;
		if (current == null) {
			source.sendFeedback(notConnected());
			return;
		}
		current.sendCoinflip();
	}

	private void requestDiceroll(FabricClientCommandSource source) {
		BridgeWebSocketClient current = socket;
		if (current == null) {
			source.sendFeedback(notConnected());
			return;
		}
		current.sendDiceroll();
	}

	CompletableFuture<Suggestions> suggestMembers(CommandContext<FabricClientCommandSource> context, SuggestionsBuilder builder) {
		String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
		for (String name : guildRewards.memberNames()) {
			if (name.toLowerCase(Locale.ROOT).startsWith(remaining)) {
				builder.suggest(name);
			}
		}
		return builder.buildFuture();
	}

	public static String playerName() {
		return Minecraft.getInstance().player != null ? Minecraft.getInstance().player.getGameProfile().name() : null;
	}

	/**
	 * Whether an "eden"-pill message looks like a coinflip/diceroll result mentioning
	 * the local player, so React Only mode can carve out "your own rolls" from the
	 * rest of that label (streaks, gambit resets, reward summaries, other players'
	 * rolls). Matches the stable wording {@code games.py}'s ordinary (non-secret)
	 * results always use; a handful of rare jackpot outcomes with fully custom
	 * wording won't match, same as any other message this mode still hides.
	 */
	private static boolean isOwnGameResult(String content) {
		boolean looksLikeRoll = content.contains("flipped a coin") || content.contains("rolled a");
		if (!looksLikeRoll) {
			return false;
		}
		String name = playerName();
		return name != null && content.contains(name);
	}

	private int openOverviewGui(FabricClientCommandSource source) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(this::openMenuGui);
		return 1;
	}

	private void openMenuGui() {
		Minecraft mc = Minecraft.getInstance();
		mc.setScreen(new tel.eden.mod.gui.EdenMenuScreen());
	}

	public KeyMapping openTerritoryMapKey() {
		return openTerritoryMapKey;
	}

	public void openTerritoryMapGui() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.screen instanceof tel.eden.mod.map.TerritoryMapScreen) {
			mc.setScreen(null);
			return;
		}
		mc.setScreen(new tel.eden.mod.map.TerritoryMapScreen(mc.screen, this));
	}

	/** Observe the player's /class aliases before their server command is sent. */
	public void onOutgoingCommand(String commandLine) {
		String normalized = CommandShortcuts.normalizeCommandInput(commandLine);
		if (normalized == null) {
			return;
		}
		String command = normalized.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
		if (command.equals("class") || command.equals("char") || command.equals("characters")) {
			onCharacterSelection();
		}
	}

	/** Wynncraft's character-selection action bar is present with or without Wynntils. */
	public void handleWynncraftActionBar(Component actionBar) {
		if (!onWynncraft || actionBar == null) {
			return;
		}
		String text = actionBar.getString();
		if (text.contains("Left-Click to play") && text.contains("Right-Click to switch")) {
			onCharacterSelection();
		}
	}

	private void onCharacterSelection() {
		// A class change can change our nickname; forget the old one so it is learned afresh.
		tel.eden.mod.chat.PlayerNameResolver.forgetAliasesFor(playerName());
		enteredWynnGameWorld = false;
		guildLogSync.onWorldTransition();
		setInGameWorld(false);
	}

	// The pill label the bridge games (cf/diceroll/8ball) ride on; hidden by config toggle.
	private static final String GAMES_PILL_LABEL = "eden";

	private int sendTravelerChat(FabricClientCommandSource source, String message) {
		BridgeWebSocketClient current = socket;
		Optional<ItemStringDetector.Detected> item = ItemStringDetector.detect(message);
		if (current != null && item.isPresent()) {
			if (!chatRouter.isItemDecoderAvailable()) {
				source.sendFeedback(Component.literal("Sharing items in traveler chat needs Wynntils.").withStyle(ChatFormatting.RED));
				return 0;
			}
			// Taken now, on the client thread, before the chat screen clears it.
			String replyId = ChatReplyManager.takeTravelerReply();
			chatRouter.itemCardExecutor.submit(() -> sendTravelerItem(current, message, item.get(), replyId));
			return 1;
		}
		if (current == null || !current.sendTravelerChat(message, ChatReplyManager.takeTravelerReply())) {
			source.sendFeedback(notConnected());
			return 0;
		}
		return 1;
	}

	/**
	 * The bot drops private-use characters, so a raw share string never reaches traveler chat.
	 * Swap it for {@code [Item Name]} and send the rendered card with the line instead.
	 */
	private void sendTravelerItem(BridgeWebSocketClient current, String message, ItemStringDetector.Detected item, String replyId) {
		try {
			Optional<DecodedItem> decoded = chatRouter.decodeSharedItem(item.itemString(), item.craftedName());
			if (decoded.isEmpty()) {
				displayDirect(() -> Component.literal("Couldn't read that shared item.").withStyle(ChatFormatting.RED));
				return;
			}
			DecodedItem card = decoded.get();
			String image = Base64.getEncoder().encodeToString(ItemCardRenderer.render(card));
			String text = ItemStringDetector.replace(message, item, "[" + card.name() + "]");
			if (!current.sendTravelerChat(text, replyId, image, item.encoded())) {
				displayDirect(EdenModClient::notConnected);
			}
		} catch (Exception e) {
			LOGGER.warn("Failed to render/send traveler item card", e);
		}
	}

	static Component notConnected() {
		return Component.literal("Not connected to the Eden bridge.").withStyle(net.minecraft.ChatFormatting.RED);
	}

	/** Open the chat emote picker, centered in the chat screen. */
	private int showEmojis(FabricClientCommandSource source) {
		java.util.List<String> codes = EmoteRegistry.shortcodes();
		if (codes.isEmpty()) {
			source.sendFeedback(DiscordChatFormatter.systemLine("No chat emojis are loaded.", ChatFormatting.YELLOW));
			return 1;
		}
		openCenteredEmotePicker();
		return 1;
	}

	private int handleReplyCommand(String messageId) {
		ChatReplyManager.setActiveReply(messageId);
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			if (!(mc.screen instanceof net.minecraft.client.gui.screens.ChatScreen)) {
				mc.setScreen(new net.minecraft.client.gui.screens.ChatScreen("/g ", false));
			} else {
				ChatReplyManager.ensureGuildPrefix();
			}
		});
		return 1;
	}

	private int handleTravelerReplyCommand(String messageId) {
		ChatReplyManager.setActiveTravelerReply(messageId);
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			if (!(mc.screen instanceof net.minecraft.client.gui.screens.ChatScreen)) {
				mc.setScreen(new net.minecraft.client.gui.screens.ChatScreen("/e ", false));
			} else {
				ChatReplyManager.ensureGuildPrefix();
			}
		});
		return 1;
	}

	private record HelpEntry(String command, String description) {
	}

	private static final java.util.Set<String> GUILD_ONLY_COMMANDS = java.util.Set.of("online", "wars", "cycle", "aspects", "emeralds", "warpay", "raffle", "rewards", "gift", "dump", "deduct", "ally", "radiance", "reply", "logscan");

	private static final List<HelpEntry> HELP_ENTRIES = List.of(new HelpEntry("/eden config", "open the config screen"), new HelpEntry("/eden online", "who's connected to the bridge"), new HelpEntry("/eden mail <player> <message>", "leave a member a message for their next login"), new HelpEntry("/eden mail open", "read your unread mail"), new HelpEntry("/eden cf", "flip a coin"), new HelpEntry("/eden diceroll", "roll a die"), new HelpEntry("/eden tc <message>", "chat with travelers and members (alias /e)"), new HelpEntry("/eden wars [days]", "guild war counts (same as Discord)"), new HelpEntry("/eden emojis", "open the chat emote picker"), new HelpEntry("/eden cycle", "open the promotion cycle leaderboard"), new HelpEntry("/eden wiki <query>", "look up a Wynncraft wiki page"), new HelpEntry("/eden party", "list open parties (click to join)"), new HelpEntry("/eden party create <raid> [note]", "open a raid party"), new HelpEntry("/eden party join <id>", "join a party"), new HelpEntry("/eden party leave [id]", "leave your party"), new HelpEntry("/eden party disband", "disband your hosted party"), new HelpEntry("/eden anni <size> [note]", "open an Annihilation party (2-10)"), new HelpEntry("/eden command alias", "open the command alias editor"), new HelpEntry("/eden command keybind", "open the command keybind editor"), new HelpEntry("/eden update", "check for a pending update"), new HelpEntry("/eden update download", "download the update now (applies on exit)"), new HelpEntry("/eden aspects pending", "members' pending aspects — Chiefs only"), new HelpEntry("/eden gift <member> <aspect|emerald|tome> <amount>", "gift guild rewards — Chiefs only"), new HelpEntry("/eden dump <member>", "gift all guild-bank emeralds to a member — Chiefs only"), new HelpEntry("/eden deduct <aspects|emeralds> <member> <amount>", "deduct a payout from pending rewards — Chiefs only"), new HelpEntry("/eden ally view", "view guild ally activity (most inactive to active)"), new HelpEntry("/eden ally add <name>", "add a guild ally — Strategist+ only"), new HelpEntry("/eden ally remove <name>", "remove a guild ally — Strategist+ only"), new HelpEntry("/eden radiance add <ign>", "send a 1-to-1 Radiance link request"), new HelpEntry("/eden radiance disconnect", "unlink from your Radiance partner"), new HelpEntry("/eden radiance view", "view Radiance link status and settings"), new HelpEntry("/eden rewards", "check your pending aspects/emeralds/warpay and opt-out status"), new HelpEntry("/eden aspects optout [true|false]", "opt out of or into receiving aspects"), new HelpEntry("/eden emeralds optout [true|false]", "opt out of or into receiving emeralds"), new HelpEntry("/eden warpay optout [true|false]", "opt out of or into receiving warpay"), new HelpEntry("/eden raffle optout [true|false]", "opt out of or into the promotion-cycle raid raffle"), new HelpEntry("/eden help", "this help screen"));

	/** Print the in-game command list client-side. */
	private void showHelp(FabricClientCommandSource source) {
		MutableComponent help = Component.literal("EdenMod — in-game commands:").withStyle(net.minecraft.ChatFormatting.GREEN);
		for (HelpEntry entry : HELP_ENTRIES) {
			String cmd = entry.command().split(" ")[1];
			if (("cycle".equals(cmd) && !isFullMember()) || (isTraveler() && GUILD_ONLY_COMMANDS.contains(cmd))) {
				continue;
			}
			help.append(helpLine(entry.command(), entry.description()));
		}
		help.append(Component.literal("\nPress ").withStyle(ChatFormatting.DARK_GRAY)).append(openConfigButton()).append(Component.literal(" to open the bridge config screen.").withStyle(ChatFormatting.DARK_GRAY));
		source.sendFeedback(help);
	}

	private static MutableComponent helpLine(String command, String description) {
		return Component.empty().append(Component.literal("\n  " + command).withStyle(net.minecraft.ChatFormatting.AQUA)).append(Component.literal(" — " + description).withStyle(net.minecraft.ChatFormatting.GRAY));
	}

	/** Immediately send presence and reconnect the socket if the world state changed. */
	void setInGameWorld(boolean active) {
		if (inGameWorld == active)
			return;
		inGameWorld = active;
		BridgeWebSocketClient current = socket;
		if (current != null && onWynncraft) {
			current.sendPresence(active);
		}
	}

	/** Returns true when the Wynncraft tab list is visible (game world or /class screen). */
	private boolean checkWynncraftTabActive(Minecraft mc) {
		net.minecraft.client.multiplayer.ClientPacketListener conn = mc.getConnection();
		if (conn == null) {
			currentWynnWorld = "";
			return false;
		}
		for (net.minecraft.client.multiplayer.PlayerInfo info : conn.getOnlinePlayers()) {
			net.minecraft.network.chat.Component name = info.getTabListDisplayName();
			if (name != null) {
				String str = name.getString();
				if (str.contains("Global [") || str.contains("Island Info")) {
					if (str.contains("Global [")) {
						int start = str.indexOf("Global [") + 8;
						int end = str.indexOf(']', start);
						if (end > start) {
							currentWynnWorld = str.substring(start, end).trim();
						}
					}
					return true;
				}
			}
		}
		currentWynnWorld = "";
		return false;
	}

	/**
	 * Apply the backend's {@code authOk} standing. Full access (linked and a member)
	 * begins the session; otherwise the socket stays open with no guild access and the
	 * player is prompted once per standing change. Runs off the game thread.
	 */
	private void handleAuthStatus(boolean linked, boolean member, boolean traveler, String guildRank, String discordRank) {
		BridgeStatus previous = bridgeStatus;
		if (config.wasMember == null || config.wasMember != member) {
			config.wasMember = member;
			// Saved on the game thread: serializing here could race with config edits and
			// throw before the standing below is applied.
			Minecraft.getInstance().execute(config::save);
		}
		if (linked && member) {
			bridgeStatus = BridgeStatus.FULL;
			liveGuildRank = guildRank;
			liveDiscordRank = discordRank;
			onBridgeConnected();
		} else if (!linked) {
			bridgeStatus = BridgeStatus.NOT_LINKED;
			if (previous != BridgeStatus.NOT_LINKED) {
				display(() -> DiscordChatFormatter.linkReminder(openConfigButton()));
			}
			updates.reportAttestationFailure();
		} else if (traveler) {
			bridgeStatus = BridgeStatus.TRAVELER;
			if (previous != BridgeStatus.TRAVELER) {
				display(() -> DiscordChatFormatter.systemLine("Connected as an Eden Traveler — guild features are hidden.", ChatFormatting.GREEN));
			}
			onTravelerConnected();
		} else {
			bridgeStatus = BridgeStatus.NOT_MEMBER;
			if (previous != BridgeStatus.NOT_MEMBER) {
				display(() -> DiscordChatFormatter.systemLine("You're not in the Eden guild — the bridge is inactive.", ChatFormatting.YELLOW));
			}
			updates.reportAttestationFailure();
		}
	}

	/** Whether an incoming {@code streak} pill should be shown in local chat for the user's mode. */
	public static boolean shouldDisplayStreakPill(BridgeConfig.LoginLogoutMode mode, boolean own) {
		return own || mode != BridgeConfig.LoginLogoutMode.HIDE_ALL;
	}

	/** On full access, begin this session: sync prefs first, then hand back deducts and announce login once. */
	private void onBridgeConnected() {
		rewards.handBackOutstandingDeducts("were not confirmed deducted before the bridge dropped");
		updates.reportAttestationFailure();
		// Sync before login/presence so the server knows whether own login/streaks are hidden.
		syncTravelerPrefs(config);
		if (loginPending) {
			loginPending = false;
			BridgeWebSocketClient current = socket;
			if (current != null) {
				// Only broadcast our own login when the player hasn't opted out; the
				// backend pairs the logout to this, so skipping it keeps both quiet.
				// Presence is always sent — it drives the online/dormant state, not a
				// chat notice.
				if (config.loginLogoutMode == BridgeConfig.LoginLogoutMode.ALL) {
					current.sendLogin();
				}
				current.sendPresence(inGameWorld); // send whatever state we already detected
			}
		}
		BridgeWebSocketClient connectedSocket = socket;
		if (connectedSocket != null) {
			connectedSocket.sendRadianceStatusRequest(config.radianceSelfTier);
		}
		rewards.queryRewardStatus(true);
	}

	/** A traveler gets presence and its chat/games preferences only — nothing guild-related. */
	private void onTravelerConnected() {
		updates.reportAttestationFailure();
		if (loginPending) {
			loginPending = false;
			BridgeWebSocketClient current = socket;
			if (current != null) {
				current.sendPresence(inGameWorld);
			}
		}
		syncTravelerPrefs(config);
	}

	public static void syncTravelerPrefs(BridgeConfig config) {
		if (config == null || instance == null) {
			return;
		}
		BridgeWebSocketClient current = instance.socket;
		if (current != null) {
			boolean hideLogin = !instance.isTraveler() && config.loginLogoutMode != BridgeConfig.LoginLogoutMode.ALL;
			current.sendTravelerPrefs(config.travelerChat, BridgeWebSocketClient.gamesPref(instance.isTraveler(), config.memberGames, config.travelerGames), hideLogin);
		}
	}

	private synchronized void disconnect() {
		parties.cancelQueuedCommands();
		mail.reset();
		onWynncraft = false;
		loginPending = false;
		currentWynnWorld = "";
		bridgeStatus = BridgeStatus.UNKNOWN;
		liveGuildRank = "";
		liveDiscordRank = "";
		inGameWorld = false;
		enteredWynnGameWorld = false;
		tabCheckTick = 0;
		presenceTick = 0;
		pendingConnectionCode = null;
		// Drop the captured scoreboard + war-board state so nothing carries into the next
		// connection (stale timers/defence/heads).
		ScoreboardCapture.reset();
		rewards.clearOptOutState();
		AttackTimerMenu.onDisconnect();
		// Likewise the raid tally: it holds players from the session that just ended, and
		// after an account switch could attribute them to another guild's raid.
		RaidPartyTracker.reset();
		RaidPartyTracker.forgetObservedParty();
		RaidReadyTracker.reset();
		PartyHealthTracker.reset();
		ChatReplyManager.reset();
		tel.eden.mod.raid.tcc.TccLabyrinthTracker.reset();
		tel.eden.mod.util.PlayerSkinResolver.reset();
		tel.eden.mod.raid.WitnessCooldownTracker.reset();
		tel.eden.mod.raid.WatchedBeamTracker.reset();
		tel.eden.mod.raid.BloodPoolTracker.reset();
		tel.eden.mod.raid.LightTowerHelper.reset();
		tel.eden.mod.raid.LightTowerGuide.reset();
		tel.eden.mod.raid.PartyFinderGambitScraper.reset();
		tel.eden.mod.war.WarStartPingTracker.reset();
		tel.eden.mod.war.radiance.RadianceTracker.onDisconnect();
		tel.eden.mod.war.eco.TerritoryGuideController.reset();
		guildAllyManager.requestCancel();
		chatRouter.territoryDefendedTracker.clear();
		tel.eden.mod.map.TerritoryMapService.stopBackground();
		tel.eden.mod.map.TerritoryMapScreen.resetSavedFilters();
		tel.eden.mod.map.TerritoryManageMapScreen.resetSavedState();
		Minecraft.getInstance().execute(tel.eden.mod.map.TerritoryMapTexture::releaseNow);
		cycleLeaderboards.reset();
		wiki.reset();
		tel.eden.mod.chat.ImagePreviewManager.clear();
		// Before the socket goes: an outstanding deduct must not outlive the session that
		// made it, or it resurfaces at the next connect naming a player from another
		// server — or, after an account switch, another guild.
		rewards.handBackOutstandingDeducts("were not confirmed deducted before the bridge dropped");
		if (socket != null) {
			socket.close();
			socket = null;
		}
	}

	/**
	 * Build and show a client-side chat line on the game thread. The component is
	 * built inside {@code execute} because the formatter touches the font/text
	 * splitter, which must run on the client thread (not the WebSocket thread).
	 */
	void display(java.util.function.Supplier<Component> builder) {
		display(builder, true);
	}

	/**
	 * Show a line that must not be routed through the Wynntils tab bridge. That bridge
	 * reports success as soon as tabs are enabled, but whether the line is ever rendered
	 * is up to the tab filters — one that matches nothing is dropped silently. Fine for
	 * ordinary bridge chatter; not for reward bookkeeping, where a swallowed line is
	 * indistinguishable from the deduction never having been attempted.
	 */
	void displayDirect(java.util.function.Supplier<Component> builder) {
		display(builder, false);
	}

	void display(java.util.function.Supplier<Component> builder, boolean viaChatTab) {
		Minecraft client = Minecraft.getInstance();
		client.execute(() -> {
			if (client.player != null) {
				Component component = builder.get();
				if (component != null && (!viaChatTab || !WynntilsChatBridge.sendToTab(component))) {
					client.player.displayClientMessage(component, false);
				}
			}
		});
	}

	/**
	 * Display a bridge line, honouring an optional backend colour override: when the
	 * backend attaches a {@code "RRGGBB"} colour to the message, the whole rendered line
	 * is painted in it; otherwise the line keeps its built-in colours. This lets the
	 * backend retune any message's colour without a mod update.
	 */
	void displayColored(String colorHex, java.util.function.Supplier<Component> builder) {
		displayColored(colorHex, builder, true);
	}

	/** {@link #displayColored} for a line that must bypass the Wynntils tab bridge. */
	void displayColoredDirect(String colorHex, java.util.function.Supplier<Component> builder) {
		displayColored(colorHex, builder, false);
	}

	void displayColored(String colorHex, java.util.function.Supplier<Component> builder, boolean viaChatTab) {
		Integer rgb = parseHexColor(colorHex);
		if (rgb == null) {
			display(builder, viaChatTab);
			return;
		}
		int color = rgb;
		display(() -> recolor(builder.get(), color), viaChatTab);
	}

	/** Parse a {@code "RRGGBB"} hex colour, or {@code null} if empty/malformed. */
	private static Integer parseHexColor(String hex) {
		if (hex == null || hex.isEmpty()) {
			return null;
		}
		try {
			return Integer.parseInt(hex, 16);
		} catch (NumberFormatException ignored) {
			return null;
		}
	}

	/** Deep-copy a component, forcing every span to {@code rgb} (fonts/events preserved). */
	private static Component recolor(Component c, int rgb) {
		net.minecraft.network.chat.MutableComponent out = net.minecraft.network.chat.MutableComponent.create(c.getContents());
		out.setStyle(c.getStyle().withColor(rgb));
		for (Component sibling : c.getSiblings()) {
			out.append(recolor(sibling, rgb));
		}
		return out;
	}

	/**
	 * Start the browser link flow. On success the account link is recorded on the
	 * backend (no token is stored locally); we then re-handshake so the bridge re-reads
	 * our now-linked standing — /ws/v2 authenticates the live Minecraft session.
	 */
	public void startLinkFlow(Runnable onDone) {
		new AuthFlow().begin(BridgeConfig.DEFAULT_BACKEND_URL, new AuthFlow.Callback() {
			@Override
			public void onSuccess() {
				Minecraft.getInstance().execute(() -> {
					// An existing observer connection won't upgrade itself; a fresh
					// handshake makes the backend re-read the now-linked standing.
					reconnectBridge();
					display(DiscordChatFormatter::linkSuccess);
					onDone.run();
				});
			}

			@Override
			public void onError(String messageText) {
				LOGGER.warn("Link error: {}", messageText);
				Minecraft.getInstance().execute(onDone);
			}
		});
	}

	/** Drop any current bridge socket and re-evaluate, forcing a fresh /ws/v2 handshake. */
	private synchronized void reconnectBridge() {
		if (socket != null) {
			socket.close();
			socket = null;
		}
		evaluateGating(Minecraft.getInstance());
	}
}
