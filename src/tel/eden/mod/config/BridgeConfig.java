package tel.eden.mod.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;
import tel.eden.mod.EdenLogger;

/**
 * Persisted client configuration, stored at {@code config/edenmod.json}.
 *
 * <p>
 * Holds the backend base URL the mod talks to and the per-feature toggles.
 * No auth state is persisted here — identity is verified live via Mojang on
 * every /ws/v2 connection, and standing (linked/member/rank) is reported by the
 * backend in the {@code authOk} frame.
 */
public final class BridgeConfig {
	private static final EdenLogger LOGGER = EdenLogger.get();
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path PATH = resolveConfigPath();

	private static Path resolveConfigPath() {
		try {
			if (FabricLoader.getInstance() != null) {
				return FabricLoader.getInstance().getConfigDir().resolve("edenmod.json");
			}
		} catch (Throwable ignored) {
		}
		return Path.of("config", "edenmod.json");
	}

	/** The EdenBot backend URL, baked into the build. Never written to the config file. */
	public static final String DEFAULT_BACKEND_URL = "https://bridge.eden.tel/";

	/** Always {@link #DEFAULT_BACKEND_URL}; transient so it is never written to the config file. */
	public transient String backendBaseUrl = DEFAULT_BACKEND_URL;

	/** Whether the bridge should connect while on Wynncraft. */
	public boolean enabled = true;

	public enum LoginLogoutMode {
		ALL("All"), HIDE_MINE("Hide Mine"), HIDE_ALL("Hide All");

		private final String label;

		LoginLogoutMode(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	/** Legacy toggle kept only to migrate older configs into {@link #loginLogoutMode}. */
	@Deprecated
	public Boolean announceSelfPresence = null;

	/**
	 * Whether messages relayed from Discord by other members are shown in your
	 * in-game client chat. On by default.
	 */
	public boolean discordBridgeMessages = true;

	/**
	 * Visibility of login/logout and streak notices:
	 * ALL: broadcast own login/logout and streaks, and display others'.
	 * HIDE_MINE: keep own login/logout and streaks quiet, and display others'.
	 * HIDE_ALL: keep own login/logout and streaks quiet, and hide others'.
	 */
	public LoginLogoutMode loginLogoutMode = LoginLogoutMode.ALL;

	/** Play a short chime when Eden mail arrives. On by default. */
	public boolean mailSound = true;

	/** Show traveler chat (non-guild players and members talking together). On by default. */
	public boolean travelerChat = true;

	public enum MemberGames {
		GUILD, ALL, OFF
	}

	/** Members: which game lines to show: guild games only (default), all, or none. */
	public MemberGames memberGames = MemberGames.GUILD;

	/** Travelers: show game lines at all ("all") or none ("off"). On by default. */
	public boolean travelerGames = true;

	/**
	 * Whether open/full raid parties are auto-announced in chat with a clickable
	 * {@code [JOIN #id]} feed. When false, parties are only shown on demand via
	 * {@code /eden party list}. Toggle with {@code /eden party announce on|off}.
	 */
	public boolean partyAnnounce = true;

	/**
	 * Whether other members' event announcements (Weekly, Master) are displayed in chat.
	 * When false, only your own event completions are shown. On by default.
	 */
	public boolean eventAnnouncements = true;

	public enum GameDisplayMode {
		ALL("Shown (All)"), NONE("Hidden (All)"), REACTIONS("Show Only Reactions");

		private final String name;

		GameDisplayMode(String name) {
			this.name = name;
		}

		@Override
		public String toString() {
			return name;
		}
	}

	@Deprecated
	public Boolean showGameMessages = null;

	public GameDisplayMode gameDisplayMode = GameDisplayMode.ALL;

	/**
	 * How much of the screen (as a percentage) an image preview can occupy.
	 * Range 1-100, default 40.
	 */
	public int imagePreviewSize = 40;

	// ---- Territory / war suite (all client-side; no effect off Wynncraft) --------

	/** HUD list of upcoming territory attacks (scoreboard timers + defense ratings). */
	public boolean warAttackTimers = true;

	/**
	 * Max attack-timer rows shown before the rest collapse into a "+N more" footer (the
	 * soonest are kept). A full-scale war can queue 30-40+ territories. Range 1-50.
	 */
	public int warAttackTimerMaxRows = 14;

	/** Green in-world beacon marking the soonest upcoming territory attack. */
	public boolean warGreenBeacon = true;

	/** Replace Wynncraft/Wynntils' guild territory management chest menu with Eden's map screen. */
	public boolean customTerritoryManagementScreen = true;

	// ---- Dropped item scaling ---------------------------------------------------

	public static final float GROUND_ITEM_MIN_SCALE = 0.1f;
	public static final float GROUND_ITEM_MAX_SCALE = 10.0f;

	/** Master toggle for client-only dropped-item rescaling. */
	public boolean groundItemVisibility = false;

	/** Ordered filter rules for dropped items. The first matching rule supplies the scale. */
	public List<GroundItemVisibilityRule> groundItemVisibilityRules = new ArrayList<>();

	public static final class GroundItemVisibilityRule {
		/** Case-insensitive substring filter against the dropped item's visible name. */
		public String nameContains = "";
		/** Render-only dropped-item scale multiplier. Range 0.1-10.0; 1.0 means unchanged. */
		public float size = 1.0f;

		// nameContains in normalised form. The renderer needs it for every dropped item every
		// frame, so it is recomputed only when the field is reassigned (compared by reference).
		private transient String normalizedSource;
		private transient String normalizedName = "";

		public GroundItemVisibilityRule() {
		}

		public GroundItemVisibilityRule(String nameContains, float size) {
			this.nameContains = nameContains;
			this.size = size;
		}

		public String normalizedNameContains() {
			if (nameContains != normalizedSource) {
				normalizedSource = nameContains;
				normalizedName = normalizeGroundItemName(nameContains);
			}
			return normalizedName;
		}

		public void sanitize() {
			nameContains = sanitizeGroundItemName(nameContains);
			if (!Float.isFinite(size)) {
				size = 1.0f;
			}
			size = Math.max(GROUND_ITEM_MIN_SCALE, Math.min(GROUND_ITEM_MAX_SCALE, size));
		}
	}

	/** War info overlay: tower EHP, team DPS, and estimated time remaining. */
	public boolean warDpsHud = true;

	/** HUD chip showing your rolling 7-day war count (from the backend). */
	public boolean warWeeklyCountHud = false;

	/** Bell when the in-war battle countdown starts (the 25s line). Off by default. */
	public boolean warBattleStartBell = false;

	/**
	 * Attack timer bell: ring when a timer for the territory you're standing in is at this
	 * many seconds or less (0 = Off, up to 120s). Off by default.
	 */
	public int warAttackTimerBellSeconds = 0;

	/** Client-to-client Radiance Tracker for Paladins/Knights in guild wars. Off by default. */
	public boolean radianceTracker = false;

	/** Self Paladin aspect tier for Radiance (0 = Base/None, 1 = T1, 2 = T2, 3 = T3). */
	public int radianceSelfTier = 0;

	/** Group sync key for sharing Radiance with teammates. Only syncs when 2+ members share the key. */
	public String radianceGroupKey = "";

	/** Only show/track Radiance while actively in a guild war. */
	public boolean radianceRequireWar = true;

	/** Play an audio pling when the Radiance timer hits zero (cast prompt). */
	public boolean radiancePing = true;

	/** Volume of the audio ping. Range 0.1 - 2.0. */
	public float radiancePingVolume = 1.5f;

	/** Pitch of the audio ping. Range 0.5 - 2.0. */
	public float radiancePingPitch = 1.0f;

	/** How many seconds the "CAST RADIANCE" text stays on screen. */
	public double radianceCastPromptSeconds = 2.0;

	/** How many seconds before the previous Radiance expires to alert the next cast (default 1.25s grace period). */
	public double radianceAdvanceNoticeSeconds = 1.25;

	/** Hide territory economy announcements (upgrades, bonuses, tax, borders, loadouts) from chat. */
	public boolean hideEconomyMessages = false;

	public static final List<String> DEFAULT_TERRITORY_LOSS_BLACKLIST = List.of("Timeworn Arch", "Pine Pillar Forest", "Evergreen Outbreak", "Burning Farm", "Waterfall Cave", "Paper Trail", "Big Mushroom Cave", "Collapsed Bridge", "Mycelial Expanse", "Dodegar's Forge", "Unicorn Trail", "Guardian of the Forest", "Heavenly Ingress", "Luminous Plateau", "Primal Fen", "Field of Life", "Path to Light", "Otherworldly Monolith", "Azure Frontier", "Nexus of Light");

	/** Play an anvil falling sound when a territory is taken by an opposing guild. Off by default. */
	public boolean territoryLossSound = false;

	/** Master toggle for the territory loss blacklist. When disabled, sounds play for all territories. */
	public boolean territoryLossBlacklistEnabled = true;

	/** Territories excluded from playing the territory loss sound when captured. */
	public List<String> territoryLossBlacklist = new ArrayList<>(DEFAULT_TERRITORY_LOSS_BLACKLIST);

	// ---- Territory Preset Helper (Wynntils Add-on) ----
	/** Master toggle for the Territory Preset Helper Wynntils add-on. On by default. */
	public boolean territoryMenuSuite = true;

	/**
	 * Last standing the backend reported: true = guild member. Null (older configs) counts as a
	 * member so presets do not vanish for members before their first connect after updating.
	 */
	public Boolean wasMember = null;

	/** Preset UI is for guild members only; wasMember is refreshed on every authOk, so it also covers an outage. */
	public boolean presetsEnabled() {
		return territoryMenuSuite && (wasMember == null || wasMember);
	}

	/** Active territory preset encoded Base64 or JSON string, or empty. */
	public String territoryActivePreset = "";

	/** Storage of saved territory presets: name -> encoded string or JSON. */
	public Map<String, String> territorySavedPresets = new java.util.LinkedHashMap<>();

	/**
	 * Run {@code /stream} automatically on entering a Wynncraft world. Off by default:
	 * it changes what the server shows you, so it should be an opt-in.
	 */
	public boolean autoStream = false;

	/** Make guild shouts clickable to pre-fill {@code /msg <shouter>}. */
	public boolean shoutsClickable = true;

	/**
	 * Add a "Click to say Congratulations!" button to milestone broadcasts. Off by
	 * default; when on, clicking DMs the player {@link #congratsMessage}.
	 */
	public boolean clickToCongratulate = false;

	/** Message sent by the click-to-congratulate button. */
	public String congratsMessage = "Congrats!";

	/**
	 * Custom textures for crafted consumables (food/potions/scrolls), avomod2-style. The
	 * models/textures ship under {@code assets/edenmod/{items,models,textures}} (ported from
	 * avomod2), so this is on by default.
	 */
	public boolean customItemTextures = true;

	/**
	 * Draw a short stat label ("MR", "SD", "+ATK") over crafted consumables in slots, so a
	 * bank page can be read at a glance. Independent of {@link #customItemTextures} — the
	 * two share the same rule match, but either can be shown without the other.
	 */
	public boolean consumableLabels = true;

	/** Label text scale; 1.0 is the same size as the stack-count number. */
	public float consumableLabelScale = 0.75f;

	/** Label offset from the slot's top-left corner, in (unscaled) pixels. */
	public int consumableLabelOffsetX = 0;

	public int consumableLabelOffsetY = 0;

	/** Radial emote wheel (hold the keybind) for playing Wynncraft {@code /emote} animations. */
	public boolean emoteWheelEnabled = true;

	/** The emote-wheel favorites, one per slot (empty string = unused slot). */
	public List<String> emoteWheelFavorites = new ArrayList<>();

	/** Pages of emote-wheel favorites (each page is a list of up to 8 emote names). */
	public List<List<String>> emoteWheelPages = new ArrayList<>();

	/** The active page index for the emote wheel (0-based). */
	public int emoteWheelActivePage = 0;

	/** Emotes detected as unlocked from Wynncraft's emotes menu (for the favorites picker). */
	public List<String> emoteUnlocked = new ArrayList<>();

	/** Permanently discovered hidden features. */
	public List<String> unlockedSecrets = new ArrayList<>();

	public static final String SECRET_BABY_PLAYERS = "baby_players";

	/** Whether players are rendered at the unlocked baby-player size. */
	public boolean babyPlayers = false;

	/** Unique party member outline highlights in raids/dungeons (requires Wynntils). */
	public boolean partyHighlightEnabled = true;

	/** Dynamic overhead health bars for party members in raids and dungeons. */
	public boolean partyHealthBarEnabled = true;

	/** Overhead health bar size scale percentage (range 50-200, default 100). */
	public int partyHealthBarScale = 100;

	/**
	 * Distance-based overhead health bar size boost percentage starting at 20 blocks
	 * (range 0-200, default 0 = off). Farther players have their health bars enlarged
	 * so they stay clearly legible across raid rooms and arenas.
	 */
	public int partyHealthBarDistanceScale = 0;

	/** Show your own overhead health bar in third-person view (F5). */
	public boolean partyHealthBarShowSelf = true;

	/** Send a sound when party members ready up, and alert if waiting for you. */
	public boolean raidReadyPing = true;

	/** Delay in seconds before alerting that teammates are waiting (range 10-300, default 60). */
	public int raidReadyReminderSeconds = 60;

	/** Require shift-clicking to ready up in the raid menu if fewer than the minimum gambits are selected. */
	public boolean raidGambitSafety = true;

	/** Minimum number of gambits required to ready up normally (range 0-3, default 1). */
	public int raidGambitMinimum = 1;

	/** Live minimap HUD for The Canyon Colossus Room 2 Labyrinth. */
	public boolean tccLabyrinthMap = true;

	/** Audio ping when an exit in TCC Room 2 Labyrinth is discovered/confirmed. */
	public boolean tccExitPing = true;

	/** Disallow readying up in the raid menu if the raid is not a guild raid. */
	public boolean requireGuildRaid = false;

	/** Witness cooldown HUD timer for Orphion's Nexus of Light Room 2. */
	public boolean witnessCooldownTracker = true;

	/** TNA obelisk phase: 1, 2, countdown and MOVE alert from the Interceptor's gaze sounds. */
	public boolean watchedBeamHelper = true;

	/** Raid HUD panel sharing each party Acolyte's Blood Pool. */
	public boolean bloodPoolTracker = true;

	/** Light Tower: tells the crystal holder (HUD and sound) whether they stand in the Purifying Light. */
	public boolean lightTowerHelper = true;

	/** Light Tower holder: a ring at the position a guide shares of themselves. */
	public boolean lightTowerRing = true;

	/** Light Tower holder: a beam and name at the position a guide shares of themselves. */
	public boolean lightTowerBeam = true;

	/** Custom palette for the 10 party slots. Defaults to PartyHighlightManager.DEFAULT_PALETTE. */
	public List<Integer> partyColors = new ArrayList<>(tel.eden.mod.party.PartyHighlightManager.DEFAULT_PALETTE);

	/**
	 * Saved HUD element positions as {@code name -> [xFraction, yFraction]} (0-1 of
	 * the screen). Absent elements fall back to their built-in default anchor.
	 */
	public Map<String, float[]> hudPositions = new HashMap<>();

	/**
	 * Saved HUD element scales as {@code name -> factor} (1.0 = default size). Absent
	 * elements render at 1.0.
	 */
	public Map<String, Float> hudScales = new HashMap<>();

	/** Client-side aliases that rewrite typed server commands before they are sent. */
	public List<CommandAlias> commandAliases = new ArrayList<>();

	/** Client-side bindings that run commands from keyboard or mouse input. */
	public List<CommandKeybind> commandKeybinds = new ArrayList<>();

	/** Favorited chat emotes shown by the right-click picker when the star filter is enabled. */
	public List<String> favoriteEmotes = new ArrayList<>();

	public enum ChatEmoteToolsMode {
		UI("UI"), AUTO("Auto"), UI_AND_AUTO("UI & Auto"), NONE("None");

		private final String label;

		ChatEmoteToolsMode(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	/** Legacy toggle kept only to migrate older configs into {@link #chatEmoteToolsMode}. */
	@Deprecated
	public Boolean chatEmoteUiEnabled = null;

	/** Which chat emote tools are enabled: inline/picker UI, autocomplete, both, or none. */
	public ChatEmoteToolsMode chatEmoteToolsMode = ChatEmoteToolsMode.UI_AND_AUTO;

	/**
	 * Whether the emote-picker keybind may open chat directly from gameplay when no
	 * other screen is open. When disabled, the binding only works while chat is
	 * already focused.
	 */
	public boolean emotePickerOpenFromGameplay = true;

	/** Visible emote-picker columns in the chat overlay. */
	public int emotePickerColumns = 5;

	/** Visible emote-picker rows in the chat overlay before scrolling. */
	public int emotePickerRows = 4;

	/** Whether chat emote autocomplete should only suggest favorited emotes. */
	public boolean autocompleteFavoriteEmotes = false;

	public enum EmotePickerOpenMode {
		CURSOR("Cursor"), CENTER("Center"), CUSTOM("Custom");

		private final String label;

		EmotePickerOpenMode(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	/** Where the chat emote picker should open when triggered. */
	public EmotePickerOpenMode emotePickerOpenMode = EmotePickerOpenMode.CURSOR;

	/** Saved custom top-left X position for the chat emote picker. */
	public int emotePickerCustomX = -1;

	/** Saved custom top-left Y position for the chat emote picker. */
	public int emotePickerCustomY = -1;

	public static final class CommandAlias {
		public String alias = "";
		public String command = "";

		public CommandAlias() {
		}

		public CommandAlias(String alias, String command) {
			this.alias = alias;
			this.command = command;
		}
	}

	public static final class CommandKeybind {
		public String input = "";
		public String command = "";

		public CommandKeybind() {
		}

		public CommandKeybind(String input, String command) {
			this.input = input;
			this.command = command;
		}
	}

	static void migrateLegacyFields(BridgeConfig config) {
		if (config.showGameMessages != null) {
			config.gameDisplayMode = config.showGameMessages ? GameDisplayMode.ALL : GameDisplayMode.NONE;
			config.showGameMessages = null;
		}
		if (config.announceSelfPresence != null) {
			config.loginLogoutMode = config.announceSelfPresence ? LoginLogoutMode.ALL : LoginLogoutMode.HIDE_MINE;
			config.announceSelfPresence = null;
		}
		if (config.loginLogoutMode == null) {
			config.loginLogoutMode = LoginLogoutMode.ALL;
		}
		if (config.memberGames == null) {
			config.memberGames = MemberGames.GUILD;
		}
	}

	/** Load the config from disk, or return defaults (and write them) if absent. */
	public static BridgeConfig load() {
		if (Files.isRegularFile(PATH)) {
			try {
				String json = Files.readString(PATH, StandardCharsets.UTF_8);
				BridgeConfig config = GSON.fromJson(json, BridgeConfig.class);
				if (config != null) {
					migrateLegacyFields(config);
					if (config.commandAliases == null) {
						config.commandAliases = new ArrayList<>();
					}
					if (config.commandKeybinds == null) {
						config.commandKeybinds = new ArrayList<>();
					}
					if (config.favoriteEmotes == null) {
						config.favoriteEmotes = new ArrayList<>();
					}
					if (config.congratsMessage == null) {
						config.congratsMessage = "Congrats!";
					}
					if (config.hudPositions == null) {
						config.hudPositions = new HashMap<>();
					}
					if (config.hudScales == null) {
						config.hudScales = new HashMap<>();
					}
					if (config.partyColors == null || config.partyColors.isEmpty()) {
						config.partyColors = new ArrayList<>(tel.eden.mod.party.PartyHighlightManager.DEFAULT_PALETTE);
					}
					if (config.emoteWheelFavorites == null) {
						config.emoteWheelFavorites = new ArrayList<>();
					}
					if (config.emoteWheelPages == null) {
						config.emoteWheelPages = new ArrayList<>();
					}
					if (config.emoteWheelPages.isEmpty()) {
						if (!config.emoteWheelFavorites.isEmpty()) {
							config.emoteWheelPages.add(new ArrayList<>(config.emoteWheelFavorites));
						} else {
							config.emoteWheelPages.add(new ArrayList<>());
						}
					}
					if (config.emoteWheelActivePage < 0 || config.emoteWheelActivePage >= config.emoteWheelPages.size()) {
						config.emoteWheelActivePage = 0;
					}
					config.emoteWheelFavorites = new ArrayList<>(config.emoteWheelPages.get(config.emoteWheelActivePage));
					if (config.emoteUnlocked == null) {
						config.emoteUnlocked = new ArrayList<>();
					}
					if (config.unlockedSecrets == null) {
						config.unlockedSecrets = new ArrayList<>();
					}
					if (config.chatEmoteUiEnabled != null) {
						config.chatEmoteToolsMode = config.chatEmoteUiEnabled ? ChatEmoteToolsMode.UI_AND_AUTO : ChatEmoteToolsMode.NONE;
						config.chatEmoteUiEnabled = null;
					}
					if (config.chatEmoteToolsMode == null) {
						config.chatEmoteToolsMode = ChatEmoteToolsMode.UI_AND_AUTO;
					}
					if (config.emotePickerOpenMode == null) {
						config.emotePickerOpenMode = EmotePickerOpenMode.CURSOR;
					}
					if (config.groundItemVisibilityRules == null) {
						config.groundItemVisibilityRules = new ArrayList<>();
					}
					config.groundItemVisibilityRules.removeIf(rule -> rule == null);
					for (GroundItemVisibilityRule rule : config.groundItemVisibilityRules) {
						rule.sanitize();
					}
					config.emotePickerColumns = Math.max(1, Math.min(10, config.emotePickerColumns));
					config.emotePickerRows = Math.max(1, Math.min(10, config.emotePickerRows));
					config.warAttackTimerMaxRows = Math.max(1, Math.min(50, config.warAttackTimerMaxRows));
					config.warAttackTimerBellSeconds = Math.max(0, Math.min(120, config.warAttackTimerBellSeconds));
					config.imagePreviewSize = Math.max(1, Math.min(100, config.imagePreviewSize));
					// The label scale divides the draw position, so a hand-edited 0 would put
					// the text at an infinite coordinate; the offsets are bounded to keep a
					// typo from parking a label off-screen with no GUI control to undo it.
					config.consumableLabelScale = Math.max(0.25f, Math.min(2.0f, config.consumableLabelScale));
					config.consumableLabelOffsetX = Math.max(-64, Math.min(64, config.consumableLabelOffsetX));
					config.consumableLabelOffsetY = Math.max(-64, Math.min(64, config.consumableLabelOffsetY));
					config.partyHealthBarScale = Math.max(50, Math.min(200, config.partyHealthBarScale));
					config.partyHealthBarDistanceScale = Math.max(0, Math.min(200, config.partyHealthBarDistanceScale));
					config.raidReadyReminderSeconds = Math.max(10, Math.min(300, config.raidReadyReminderSeconds));
					config.raidGambitMinimum = Math.max(0, Math.min(3, config.raidGambitMinimum));
					if (config.territoryLossBlacklist == null) {
						config.territoryLossBlacklist = new ArrayList<>(DEFAULT_TERRITORY_LOSS_BLACKLIST);
					}
					config.territoryLossBlacklist.removeIf(t -> t == null || t.isBlank());
					if (config.radianceGroupKey == null) {
						config.radianceGroupKey = "";
					}
					config.radianceSelfTier = Math.max(0, Math.min(3, config.radianceSelfTier));
					config.radiancePingVolume = Math.max(0.1f, Math.min(2.0f, config.radiancePingVolume));
					config.radiancePingPitch = Math.max(0.5f, Math.min(2.0f, config.radiancePingPitch));
					config.radianceCastPromptSeconds = Math.max(0.5, Math.min(10.0, config.radianceCastPromptSeconds));
					if (Double.isNaN(config.radianceAdvanceNoticeSeconds) || Double.isInfinite(config.radianceAdvanceNoticeSeconds)) {
						config.radianceAdvanceNoticeSeconds = 1.25;
					} else {
						config.radianceAdvanceNoticeSeconds = Math.max(0.0, Math.min(3.0, Math.round(config.radianceAdvanceNoticeSeconds * 4.0) / 4.0));
					}
					if (config.territorySavedPresets == null) {
						config.territorySavedPresets = new java.util.LinkedHashMap<>();
					}
					return config;
				}
			} catch (IOException | RuntimeException e) {
				LOGGER.warn("Failed to read edenmod config; using defaults", e);
			}
		}
		BridgeConfig fresh = new BridgeConfig();
		fresh.save();
		return fresh;
	}

	public boolean isSecretUnlocked(String id) {
		return unlockedSecrets.contains(id);
	}

	/** Remember a discovery once; subsequent activations do not rewrite the config. */
	public void unlockSecret(String id) {
		if (!unlockedSecrets.contains(id)) {
			unlockedSecrets.add(id);
			save();
		}
	}

	/** Persist this config to disk. */
	public synchronized void save() {
		try {
			if (emoteWheelPages != null && !emoteWheelPages.isEmpty()) {
				if (emoteWheelActivePage >= 0 && emoteWheelActivePage < emoteWheelPages.size()) {
					emoteWheelFavorites = new ArrayList<>(emoteWheelPages.get(emoteWheelActivePage));
				}
			}
			Files.createDirectories(PATH.getParent());
			Files.writeString(PATH, GSON.toJson(this), StandardCharsets.UTF_8);
		} catch (IOException e) {
			LOGGER.warn("Failed to write edenmod config", e);
		}
	}

	// Precompiled: String.replaceAll compiles its pattern on every call, and this runs per dropped item per frame.
	private static final Pattern WHITESPACE_RUNS = Pattern.compile("\\s+");

	public static String sanitizeGroundItemName(String value) {
		if (value == null) {
			return "";
		}
		String trimmed = value.trim();
		// Item names rarely contain whitespace runs, so skip the regex unless one is present.
		return hasWhitespaceRun(trimmed) ? WHITESPACE_RUNS.matcher(trimmed).replaceAll(" ") : trimmed;
	}

	/** True if collapsing {@code \s+} to one space would change the text. */
	private static boolean hasWhitespaceRun(String text) {
		boolean previousWasSpace = false;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == ' ') {
				if (previousWasSpace) {
					return true;
				}
				previousWasSpace = true;
			} else if (c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r') {
				return true;
			} else {
				previousWasSpace = false;
			}
		}
		return false;
	}

	public static String normalizeGroundItemName(String value) {
		if (value == null) {
			return "";
		}
		return sanitizeGroundItemName(value).toLowerCase(Locale.ROOT);
	}
}
