package tel.eden.mod.map;

import java.util.ArrayDeque;
import java.util.ArrayList;
import tel.eden.mod.util.ChatCompat;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import tel.eden.mod.chat.ChatText;
import tel.eden.mod.map.TerritoryMapData.MapResource;
import tel.eden.mod.map.TerritoryMapData.MapTerritory;
import tel.eden.mod.map.TerritoryMapData.ResourceType;
import tel.eden.mod.map.TerritoryMapData.TerritoryMapSnapshot;
import tel.eden.mod.war.WarDPS;
import tel.eden.mod.war.eco.TerritoryContainerScanner;
import tel.eden.mod.war.eco.TerritoryGuideController;
import tel.eden.mod.war.eco.TerritoryPreset.TerritoryLoadout;

/**
 * Container protocol state, Wynntils-matching item/lore parser, upgrade-cost table,
 * and color/connection calculations for {@link TerritoryManageMapScreen}.
 */
public final class TerritoryManagementSession {
	public static final int CONTAINER_SLOTS = 45;
	public static final int ITEMS_PER_PAGE = 35;
	public static final int SLOT_APPLY = 0;
	public static final int SLOT_PREV_PAGE = 9;
	public static final int SLOT_BACK = 18;
	public static final int SLOT_NEXT_PAGE = 27;
	public static final int SLOT_LOADOUTS = 36;

	public static final int APPLY_DISABLED_DAMAGE = 17;
	public static final int APPLY_UNCONFIRMED_DAMAGE = 19;
	public static final int APPLY_CONFIRMED_DAMAGE = 20;

	public static final long NORMAL_POLL_DELAY_TICKS = 5L;
	public static final long SELECTION_POLL_DELAY_TICKS = 20L;
	public static final long TIMEOUT_TICKS = 20L;
	private static final long PENDING_MANAGE_TIMEOUT_TICKS = 60L;

	// Wynntils palette
	public static final int COLOR_HQ = 0xFFFFAA00;
	public static final int COLOR_DIRECT_HQ = 0xFFFFFF55;
	public static final int COLOR_DISCONNECTED = 0xFFFF5555;
	public static final int COLOR_CONNECTED = 0xFF46C67E;
	public static final int COLOR_SELECTED = 0xFF55FF55;
	public static final int COLOR_PENDING = 0xFFFFFF55;
	public static final int COLOR_GRAY = 0xFFAAAAAA;

	public static final Set<String> DEFENSE_UPGRADES = Set.of("Damage", "Attack", "Health", "Defence", "Stronger Minions", "Tower Multi-Attacks", "Tower Aura", "Tower Volley");

	private static final float[] RATE_MODIFIERS = {1f, 4f / 3f, 2f, 4f};
	private static final float[] RESOURCE_MODIFIERS = {1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 3.5f, 4.0f};
	private static final float[] EMERALD_MODIFIERS = {1.0f, 1.35f, 2.0f, 4.0f};

	private static final Map<Integer, Character> COLOR_TO_CODE = new HashMap<>();
	static {
		for (ChatFormatting cf : ChatFormatting.values()) {
			if (ChatCompat.colorRgb(cf) != null) {
				COLOR_TO_CODE.put(ChatCompat.colorRgb(cf), ChatCompat.code(cf));
			}
		}
	}

	private static final Pattern MANAGE_TITLE_PATTERN = Pattern.compile("^.+: Territories$");
	private static final String SELECT_TITLE = "Select Territories";
	private static final Pattern INVISIBLE_CHARS_PATTERN = Pattern.compile("[\\p{Cf}\\p{Cc}\\p{Co}]");
	private static final Pattern NON_ASCII_NAME_PATTERN = Pattern.compile("[^\\x20-\\x7E]");
	private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
	private static final Pattern NAME_PREFIX_ALERT_PATTERN = Pattern.compile("^(?:\\[\\s*!\\s*\\]\\s*)+");
	private static final Pattern LAST_LINE_PATTERN = Pattern.compile("^(Left-Click to view territory|Click to Select|Click to Unselect)$");
	private static final Pattern GENERATOR_PATTERN = Pattern.compile("^\\s*(?:[\\u24b7\\u24b8\\u24bf\\u24c0✦]\\s+)?\\+([0-9]+)\\s+(Emeralds|Ore|Wood|Fish|Crops)\\s+per\\s+Hour\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern STORAGE_PATTERN = Pattern.compile("^\\s*(?:([\\u24b7\\u24b8\\u24bf\\u24c0])\\s+)?([0-9]+)\\s*/\\s*([0-9]+)\\s+stored\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern TREASURY_PATTERN = Pattern.compile("^\\s*(?:✦\\s+)?Treasury\\s+Bonus:\\s*([\\d.]+)%\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern STYLED_UPGRADE_PATTERN = Pattern.compile("^§d(?:§[0-9a-flmnor])*\\s*-\\s*(?:§[0-9a-flmnor])*\\s*(.+?)\\s*(?:§[0-9a-flmnor])*\\[Lv\\.\\s*(\\d+)\\]\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern UPGRADE_LINE_PATTERN = Pattern.compile("^\\s*-\\s*(.+?)\\s*\\[Lv\\.\\s*(\\d+)\\]\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern STYLED_ALERT_PATTERN = Pattern.compile("^§c(?:§[0-9a-flmnor])*\\s*-\\s*(?:§[0-9a-flmnor])*\\s*(.+?)\\s*$");
	private static final Pattern ALERT_LINE_PATTERN = Pattern.compile("^\\s*-\\s+(.+?)\\s*$");
	private static final Pattern DEFENCE_LINE_PATTERN = Pattern.compile("^\\s*Territory\\s+Defences?:\\s*(Very\\s+Low|Low|Medium|High|Very\\s+High)\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern PERSONAL_CAPTURE_PATTERN = Pattern.compile("^You have taken control of\\s+(.+?)(?:\\s+from\\s+\\[[^\\]]+\\])?[!.]*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern GUILD_CAPTURE_PATTERN = Pattern.compile("^\\[([A-Za-z0-9]{2,5})\\]\\s+(?:has taken control of|(?:has )?captured the territory)\\s+(.+?)[!.]*$", Pattern.CASE_INSENSITIVE);

	public enum InfoMode {
		DEFENSE("Defense Level"), PRODUCTION("Production Upgrades"), TREASURY("Treasury Bonus"), SEEKING("Seekings");

		private final String label;

		InfoMode(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	public enum ConnectionType {
		HEADQUARTERS("HQ Territory", COLOR_HQ), DIRECT_HQ("HQ Connection", COLOR_DIRECT_HQ), CONNECTED("Connected", COLOR_CONNECTED), DISCONNECTED("Unconnected", COLOR_DISCONNECTED);

		private final String label;
		private final int rgb;

		ConnectionType(String label, int rgb) {
			this.label = label;
			this.rgb = rgb;
		}

		public String label() {
			return label;
		}

		public int rgb() {
			return rgb;
		}
	}

	public enum ApplyState {
		NONE, DISABLED, UNCONFIRMED, CONFIRMED
	}

	/** Exact hourly upkeep costs across all 21 Wynncraft territory upgrades. */
	public enum UpgradeCost {
		DAMAGE("Damage", ResourceType.ORE, 0, 100, 300, 600, 1200, 2400, 4800, 8400, 12000, 15600, 19200, 22800), ATTACK("Attack", ResourceType.CROP, 0, 100, 300, 600, 1200, 2400, 4800, 8400, 12000, 15600, 19200, 22800), HEALTH("Health", ResourceType.WOOD, 0, 100, 300, 600, 1200, 2400, 4800, 8400, 12000, 15600, 19200, 22800), DEFENCE("Defence", ResourceType.FISH, 0, 100, 300, 600, 1200, 2400, 4800, 8400, 12000, 15600, 19200, 22800), STRONGER_MINIONS("Stronger Minions", ResourceType.WOOD, 0, 200, 400, 800, 1600), TOWER_MULTI_ATTACKS("Tower Multi-Attacks", ResourceType.FISH, 0, 4800), TOWER_AURA("Tower Aura", ResourceType.CROP, 0, 800, 1600, 3200), TOWER_VOLLEY("Tower Volley", ResourceType.ORE, 0, 200, 400, 800), GATHERING_EXPERIENCE("Gathering Experience", ResourceType.WOOD, 0, 600, 1300, 2000, 2700, 3400, 5500, 10000, 20000), MOB_EXPERIENCE("Mob Experience", ResourceType.FISH, 0, 600, 1200, 1800, 2400, 3000, 5000, 10000, 20000), MOB_DAMAGE("Mob Damage", ResourceType.CROP, 0, 600, 1200, 1800, 2400, 3000, 5000, 10000, 20000), PVP_DAMAGE("PvP Damage", ResourceType.ORE, 0, 600, 1200, 1800, 2400, 3000, 5000, 10000, 20000), XP_SEEKING("XP Seeking", ResourceType.EMERALD, 0, 100, 200, 400, 800, 1600, 3200, 6400, 9600, 12800), TOME_SEEKING("Tome Seeking", ResourceType.FISH, 0, 400, 3200, 6400), EMERALD_SEEKING("Emerald Seeking", ResourceType.WOOD, 0, 200, 800, 1600, 3200, 6400), LARGER_RESOURCE_STORAGE("Larger Resource Storage", ResourceType.EMERALD, 0, 400, 800, 2000, 5000, 16000, 48000), LARGER_EMERALD_STORAGE("Larger Emerald Storage", ResourceType.WOOD, 0, 200, 400, 1000, 2500, 8000, 24000), EFFICIENT_RESOURCES("Efficient Resources", ResourceType.EMERALD, 0, 6000, 12000, 24000, 48000, 96000, 192000), RESOURCE_RATE("Resource Rate", ResourceType.EMERALD, 0, 6000, 18000, 32000), EFFICIENT_EMERALDS("Efficient Emeralds", ResourceType.ORE, 0, 2000, 8000, 32000), EMERALD_RATE("Emerald Rate", ResourceType.CROP, 0, 2000, 8000, 32000);

		private static final Map<String, UpgradeCost> BY_NAME = new HashMap<>();
		static {
			for (UpgradeCost c : values()) {
				BY_NAME.put(c.canonicalName.toLowerCase(Locale.ROOT), c);
			}
		}

		private final String canonicalName;
		private final ResourceType resource;
		private final long[] costs;

		UpgradeCost(String canonicalName, ResourceType resource, long... costs) {
			this.canonicalName = canonicalName;
			this.resource = resource;
			this.costs = costs;
		}

		public ResourceType resource() {
			return resource;
		}

		public long costForLevel(int level) {
			if (level <= 0 || costs.length == 0) {
				return 0L;
			}
			return costs[Math.min(level, costs.length - 1)];
		}

		public static UpgradeCost fromName(String name) {
			if (name == null) {
				return null;
			}
			UpgradeCost direct = BY_NAME.get(name.trim().toLowerCase(Locale.ROOT));
			if (direct != null) {
				return direct;
			}
			String canonical = TerritoryContainerScanner.canonicalUpgradeName(name);
			return canonical != null ? BY_NAME.get(canonical.toLowerCase(Locale.ROOT)) : null;
		}
	}

	public record ManagedTerritory(int absSlot, String name, String shortName, String canonicalKey, boolean hq, boolean selected, String defenceTier, float treasuryBonusPct, boolean doubleEmeralds, boolean doubleResource, List<ResourceType> materialResources, List<Integer> defenseColors, List<Integer> productionColors, List<Integer> seekingColors, List<Integer> treasuryColors, Map<ResourceType, Integer> generators, Map<ResourceType, int[]> storage, Map<String, Integer> upgrades, List<String> alerts, List<String> rawLore, TerritoryLoadout loadout, ItemStack stack) {
	}

	@FunctionalInterface
	public interface SlotClicker {
		void clickSlot(int containerSlot);
	}

	private final boolean selectionMode;
	private final Map<Integer, ManagedTerritory> byAbsSlot = new LinkedHashMap<>();
	private final Map<String, ManagedTerritory> byKey = new LinkedHashMap<>();
	private final Set<String> pendingSelectionToggles = new LinkedHashSet<>();

	private boolean hasPrevPage = false;
	private boolean hasNextPage = false;
	private boolean hasReceivedServerData = false;
	private boolean hasReachedPageZero = false;
	private boolean rewindingToPageZero = false;
	private int maxPageLoaded = -1;
	private ApplyState applyState = ApplyState.NONE;
	private int currentPage = 0;
	private int requestedPage = -1;
	private int pageBeforeRequest = -1;
	private boolean initialLoadFinished = false;
	private int loadedItemsOnPage = 0;
	private long lastItemLoadedTick = Long.MAX_VALUE;
	private long nextRequestTick = 0L;
	private String pendingManageKey = null;
	private long pendingManageTick = Long.MAX_VALUE;
	private int inFlightClickAbsSlot = -1;
	private long lastClickTick = Long.MAX_VALUE;
	private long currentTick = 0L;

	private int dataVersion = 0;
	private int cachedTotalsVersion = -1;
	private final long[] cachedProd = new long[ResourceType.values().length];
	private final long[] cachedUse = new long[ResourceType.values().length];
	private final long[] cachedStoreCur = new long[ResourceType.values().length];
	private final long[] cachedStoreMax = new long[ResourceType.values().length];

	public TerritoryManagementSession(String rawTitle) {
		this.selectionMode = isSelectionTitle(rawTitle);
	}

	public static boolean isManagementTitle(String rawTitle) {
		if (rawTitle == null) {
			return false;
		}
		String stripped = stripFormatting(rawTitle).trim();
		return SELECT_TITLE.equals(stripped) || MANAGE_TITLE_PATTERN.matcher(stripped).matches();
	}

	public static boolean isSelectionTitle(String rawTitle) {
		if (rawTitle == null) {
			return false;
		}
		return SELECT_TITLE.equals(stripFormatting(rawTitle).trim());
	}

	public static boolean isTerritoryGridSlot(int slot) {
		return slot >= 0 && slot < CONTAINER_SLOTS && (slot % 9) >= 2;
	}

	public static int absoluteSlot(int page, int containerSlot) {
		return page * ITEMS_PER_PAGE + (containerSlot / 9) * 7 + (containerSlot % 9) - 2;
	}

	public static int relativeSlot(int page, int absSlot) {
		return absSlot + (absSlot / 7 + 1) * 2 - page * CONTAINER_SLOTS;
	}

	public static int pageOfAbsoluteSlot(int absSlot) {
		return Math.max(0, absSlot) / ITEMS_PER_PAGE;
	}

	public boolean isSelectionMode() {
		return selectionMode;
	}

	public boolean isInitialLoadFinished() {
		return initialLoadFinished;
	}

	public int currentPage() {
		return currentPage;
	}

	public ApplyState applyState() {
		return applyState;
	}

	public boolean hasPrevPage() {
		return hasPrevPage;
	}

	public boolean hasNextPage() {
		return hasNextPage;
	}

	public int dataVersion() {
		return dataVersion;
	}

	public boolean hasPendingManageAction() {
		return !selectionMode && (pendingManageKey != null || requestedPage != -1 || rewindingToPageZero);
	}

	static final long RECENT_CHANGE_TTL_MS = 30_000L;
	static final long RECENT_CAPTURE_TTL_MS = 120_000L;

	private record PendingUpgradeChange(Set<Integer> staleLevels, int toLevel, long updatedAtMs) {
	}

	private record RecentCapture(String name, long capturedAtMs) {
	}

	private static final Map<String, Map<String, PendingUpgradeChange>> RECENT_UPGRADE_CHANGES = new HashMap<>();
	private static final Map<String, Map<String, Integer>> LAST_SERVER_UPGRADES = new HashMap<>();
	private static final Map<String, RecentCapture> RECENT_CAPTURES = new LinkedHashMap<>();
	private static TerritoryLoadout pendingAppliedLoadout = null;

	/** Record an optimistic local upgrade level change so reopening Territories shows it before rescan finishes. */
	public static void recordUpgradeChange(String territory, String upgradeName, int fromLevel, int toLevel) {
		recordUpgradeChange(territory, upgradeName, fromLevel, toLevel, System.currentTimeMillis());
	}

	static void recordUpgradeChange(String territory, String upgradeName, int fromLevel, int toLevel, long now) {
		String key = normalizeKey(territory);
		if (key.isEmpty() || upgradeName == null || upgradeName.isBlank()) {
			return;
		}
		String canonical = TerritoryContainerScanner.canonicalUpgradeName(upgradeName);
		String upKey = canonical != null && !canonical.isBlank() ? canonical : upgradeName.trim();
		Map<String, PendingUpgradeChange> map = RECENT_UPGRADE_CHANGES.computeIfAbsent(key, ignored -> new HashMap<>());
		PendingUpgradeChange existing = map.get(upKey);
		int target = Math.max(0, toLevel);
		Set<Integer> stale = new HashSet<>();
		if (existing != null && now - existing.updatedAtMs() <= RECENT_CHANGE_TTL_MS) {
			stale.addAll(existing.staleLevels());
			stale.add(existing.toLevel());
		}
		stale.add(Math.max(0, fromLevel));
		stale.remove(target);
		if (stale.isEmpty()) {
			map.remove(upKey);
			if (map.isEmpty()) {
				RECENT_UPGRADE_CHANGES.remove(key);
			}
			return;
		}
		map.put(upKey, new PendingUpgradeChange(Set.copyOf(stale), target, now));
	}

	public static void setPendingAppliedLoadout(TerritoryLoadout loadout) {
		pendingAppliedLoadout = loadout;
	}

	public static TerritoryLoadout consumePendingAppliedLoadout() {
		TerritoryLoadout out = pendingAppliedLoadout;
		pendingAppliedLoadout = null;
		return out;
	}

	public static void clearPendingAppliedLoadout() {
		pendingAppliedLoadout = null;
	}

	public static void recordLoadoutApplication(Collection<String> territories, TerritoryLoadout loadout) {
		recordLoadoutApplication(territories, loadout, System.currentTimeMillis());
	}

	static void recordLoadoutApplication(Collection<String> territories, TerritoryLoadout loadout, long now) {
		if (territories == null || territories.isEmpty() || loadout == null) {
			return;
		}
		Map<String, Integer> targetUpgrades = toCanonicalUpgradeMap(loadout);
		for (String territory : territories) {
			String key = normalizeKey(territory);
			if (key.isEmpty()) {
				continue;
			}
			Map<String, Integer> prev = LAST_SERVER_UPGRADES.getOrDefault(key, Map.of());
			Map<String, PendingUpgradeChange> pending = RECENT_UPGRADE_CHANGES.getOrDefault(key, Map.of());
			Set<String> allKeys = new LinkedHashSet<>(prev.keySet());
			allKeys.addAll(pending.keySet());
			allKeys.addAll(targetUpgrades.keySet());
			for (String up : allKeys) {
				int fromLvl = prev.getOrDefault(up, 0);
				int toLvl = targetUpgrades.getOrDefault(up, 0);
				if (fromLvl != toLvl || pending.containsKey(up)) {
					recordUpgradeChange(territory, up, fromLvl, toLvl, now);
				}
			}
		}
	}

	private static Map<String, Integer> toCanonicalUpgradeMap(TerritoryLoadout loadout) {
		Map<String, Integer> map = new LinkedHashMap<>();
		if (loadout.damage() > 0) {
			map.put("Damage", loadout.damage());
		}
		if (loadout.attack() > 0) {
			map.put("Attack", loadout.attack());
		}
		if (loadout.health() > 0) {
			map.put("Health", loadout.health());
		}
		if (loadout.defence() > 0) {
			map.put("Defence", loadout.defence());
		}
		for (Map.Entry<String, Integer> e : loadout.bonuses().entrySet()) {
			int lvl = e.getValue() != null ? e.getValue() : 0;
			if (lvl <= 0) {
				continue;
			}
			String canonical = TerritoryContainerScanner.canonicalUpgradeName(e.getKey());
			map.put(canonical != null && !canonical.isBlank() ? canonical : e.getKey().trim(), lvl);
		}
		return map;
	}

	public static void clearRecentUpgradeChanges() {
		RECENT_UPGRADE_CHANGES.clear();
		LAST_SERVER_UPGRADES.clear();
		RECENT_CAPTURES.clear();
		pendingAppliedLoadout = null;
	}

	public static void clearRecentCaptures() {
		RECENT_CAPTURES.clear();
	}

	/** Track optimistic captures/losses from Wynncraft war announcement lines on the client thread. */
	public static void onChatCapture(String rawLine, String ownGuildTag, boolean isEdenMember) {
		onChatCapture(rawLine, ownGuildTag, isEdenMember, System.currentTimeMillis());
	}

	static void onChatCapture(String rawLine, String ownGuildTag, boolean isEdenMember, long now) {
		if (rawLine == null || rawLine.isBlank()) {
			return;
		}
		String clean = ChatText.normalize(WarDPS.clean(rawLine)).trim();
		if (clean.isEmpty() || clean.startsWith("[Guild") || clean.startsWith("[GUILD") || clean.startsWith("[Allies") || clean.startsWith("[ALLIES") || clean.startsWith("[Party") || clean.startsWith("[PARTY")) {
			return;
		}
		Matcher personal = PERSONAL_CAPTURE_PATTERN.matcher(clean);
		if (personal.matches()) {
			recordCapture(personal.group(1), now);
			return;
		}
		Matcher guild = GUILD_CAPTURE_PATTERN.matcher(clean);
		if (!guild.matches()) {
			return;
		}
		String tag = guild.group(1).trim();
		String terr = cleanHoverName(guild.group(2));
		String key = normalizeKey(terr);
		if (key.isEmpty()) {
			return;
		}
		boolean ours = (ownGuildTag != null && !ownGuildTag.isBlank() && tag.equalsIgnoreCase(ownGuildTag.trim())) || (isEdenMember && (tag.equalsIgnoreCase("EDN") || tag.equalsIgnoreCase("EDEN")));
		if (ours) {
			recordCapture(terr, now);
		} else {
			RECENT_CAPTURES.remove(key);
		}
	}

	private static void recordCapture(String rawTerritory, long now) {
		String clean = cleanHoverName(rawTerritory);
		String key = normalizeKey(clean);
		if (!key.isEmpty()) {
			RECENT_CAPTURES.put(key, new RecentCapture(TerritoryGuideController.canonicalTerritoryName(clean), now));
		}
	}

	/** Active optimistic captures mapped as {@code canonicalKey -> displayName}, pruning expired entries. */
	public static Map<String, String> recentCaptures(long now) {
		if (RECENT_CAPTURES.isEmpty()) {
			return Map.of();
		}
		RECENT_CAPTURES.values().removeIf(c -> now - c.capturedAtMs() > RECENT_CAPTURE_TTL_MS);
		if (RECENT_CAPTURES.isEmpty()) {
			return Map.of();
		}
		Map<String, String> out = new LinkedHashMap<>(RECENT_CAPTURES.size());
		for (Map.Entry<String, RecentCapture> e : RECENT_CAPTURES.entrySet()) {
			out.put(e.getKey(), e.getValue().name());
		}
		return Collections.unmodifiableMap(out);
	}

	/** Apply recent local upgrade edits onto a parsed territory, dropping entries once expired or superseded by server truth. */
	static ManagedTerritory applyRecentUpgradeChanges(ManagedTerritory base, long now) {
		if (base == null) {
			return null;
		}
		Map<String, PendingUpgradeChange> pending = RECENT_UPGRADE_CHANGES.get(base.canonicalKey());
		if (pending == null || pending.isEmpty()) {
			return base;
		}
		for (java.util.Iterator<Map.Entry<String, PendingUpgradeChange>> it = pending.entrySet().iterator(); it.hasNext();) {
			Map.Entry<String, PendingUpgradeChange> entry = it.next();
			PendingUpgradeChange change = entry.getValue();
			int serverLevel = base.upgrades().getOrDefault(entry.getKey(), 0);
			if (now - change.updatedAtMs() > RECENT_CHANGE_TTL_MS || serverLevel == change.toLevel() || !change.staleLevels().contains(serverLevel)) {
				it.remove();
			}
		}
		if (pending.isEmpty()) {
			RECENT_UPGRADE_CHANGES.remove(base.canonicalKey());
			return base;
		}
		Map<String, Integer> merged = new LinkedHashMap<>(base.upgrades());
		for (Map.Entry<String, PendingUpgradeChange> entry : pending.entrySet()) {
			int lvl = entry.getValue().toLevel();
			if (lvl > 0) {
				merged.put(entry.getKey(), lvl);
			} else {
				merged.remove(entry.getKey());
			}
		}
		TerritoryLoadout loadout = buildLoadout(merged);
		String defenceTier = (!merged.isEmpty() || !base.upgrades().isEmpty()) ? computeDefenseDifficulty(merged) : base.defenceTier();
		boolean doubleEmeralds = computeDoubleEmeralds(base.generators(), merged);
		boolean doubleResource = computeDoubleResource(base.generators(), merged);
		List<Integer> defenseColors = computeDefenseColors(defenceTier, merged);
		List<Integer> productionColors = computeProductionColors(doubleEmeralds, merged);
		List<Integer> seekingColors = computeSeekingColors(merged);
		return new ManagedTerritory(base.absSlot(), base.name(), base.shortName(), base.canonicalKey(), base.hq(), base.selected(), defenceTier, base.treasuryBonusPct(), doubleEmeralds, doubleResource, base.materialResources(), defenseColors, productionColors, seekingColors, base.treasuryColors(), base.generators(), base.storage(), Collections.unmodifiableMap(merged), base.alerts(), base.rawLore(), loadout, base.stack());
	}

	public Collection<ManagedTerritory> territories() {
		return Collections.unmodifiableCollection(byKey.values());
	}

	public ManagedTerritory byKey(String name) {
		if (name == null) {
			return null;
		}
		return byKey.get(normalizeKey(name));
	}

	public boolean isPendingToggle(String name) {
		return name != null && pendingSelectionToggles.contains(normalizeKey(name));
	}

	public Set<String> pendingSelectionKeys() {
		return Collections.unmodifiableSet(pendingSelectionToggles);
	}

	/** Apply a full container snapshot (45 chest slots + player inventory). */
	public void onContainerContent(List<ItemStack> items) {
		if (items == null) {
			return;
		}
		int limit = Math.min(CONTAINER_SLOTS, items.size());
		boolean anyNonEmpty = false;
		for (int i = 0; i < limit; i++) {
			ItemStack stack = items.get(i);
			if (stack != null && !stack.isEmpty()) {
				anyNonEmpty = true;
				break;
			}
		}
		if (!anyNonEmpty && !hasReceivedServerData) {
			return;
		}
		hasReceivedServerData = true;
		updateNavigationState(items);
		for (int i = 0; i < limit; i++) {
			handleSlot(i, items.get(i));
		}
		dataVersion++;
	}

	/** Apply a single container slot update. */
	public void onContainerSlot(int slot, ItemStack stack) {
		if (slot < 0 || slot >= CONTAINER_SLOTS) {
			return;
		}
		if (stack != null && !stack.isEmpty()) {
			hasReceivedServerData = true;
		}
		if (slot == SLOT_APPLY) {
			applyState = readApplyState(stack);
			dataVersion++;
			return;
		}
		if (slot == SLOT_PREV_PAGE) {
			onPrevPageFlagUpdated(matchesNavItem(stack, "previous page"));
			dataVersion++;
			return;
		}
		if (slot == SLOT_NEXT_PAGE) {
			onNextPageFlagUpdated(matchesNavItem(stack, "next page"));
			dataVersion++;
			return;
		}
		handleSlot(slot, stack);
	}

	/** Package-private test hook for simulating container pages without instantiating Minecraft {@link ItemStack}s. */
	void setNavigationForTesting(boolean prev, boolean next, ApplyState apply) {
		this.hasReceivedServerData = true;
		this.applyState = apply;
		onPrevPageFlagUpdated(prev);
		onNextPageFlagUpdated(next);
		if (!prev && !next && !byKey.isEmpty() && loadedItemsOnPage == 0) {
			this.initialLoadFinished = true;
		}
		this.dataVersion++;
	}

	/** Package-private test hook for feeding parsed territory slots directly in unit tests. */
	void ingestSlotForTesting(int containerSlot, String hoverName, List<String> loreLines, boolean selected) {
		if (!isTerritoryGridSlot(containerSlot)) {
			return;
		}
		if (hoverName == null) {
			handleParsedSlot(containerSlot, true, null);
		} else {
			hasReceivedServerData = true;
			int absSlot = absoluteSlot(currentPage, containerSlot);
			handleParsedSlot(containerSlot, false, parseTerritoryItem(absSlot, hoverName, loreLines, selected, null));
		}
	}

	private void updateNavigationState(List<ItemStack> items) {
		applyState = items.size() > SLOT_APPLY ? readApplyState(items.get(SLOT_APPLY)) : ApplyState.NONE;
		onPrevPageFlagUpdated(items.size() > SLOT_PREV_PAGE && matchesNavItem(items.get(SLOT_PREV_PAGE), "previous page"));
		onNextPageFlagUpdated(items.size() > SLOT_NEXT_PAGE && matchesNavItem(items.get(SLOT_NEXT_PAGE), "next page"));
	}

	private void onPrevPageFlagUpdated(boolean prev) {
		this.hasPrevPage = prev;
		if (!prev && currentPage == 0) {
			hasReachedPageZero = true;
			rewindingToPageZero = false;
		} else if (prev && currentPage == 0 && !rewindingToPageZero) {
			// Server opened on (or drifted to) Page 2+; rewind to Page 0 before overwriting slots.
			hasReachedPageZero = false;
			rewindingToPageZero = true;
			initialLoadFinished = false;
			long delay = selectionMode ? SELECTION_POLL_DELAY_TICKS : NORMAL_POLL_DELAY_TICKS;
			nextRequestTick = Math.max(nextRequestTick, currentTick + delay);
		}
	}

	private void onNextPageFlagUpdated(boolean next) {
		this.hasNextPage = next;
		if (next && !rewindingToPageZero && currentPage >= maxPageLoaded) {
			initialLoadFinished = false;
			long delay = selectionMode ? SELECTION_POLL_DELAY_TICKS : NORMAL_POLL_DELAY_TICKS;
			nextRequestTick = Math.max(nextRequestTick, currentTick + delay);
		}
	}

	private ApplyState readApplyState(ItemStack stack) {
		if (!selectionMode || stack == null || stack.isEmpty()) {
			return ApplyState.NONE;
		}
		return switch (stack.getDamageValue()) {
			case APPLY_CONFIRMED_DAMAGE -> ApplyState.CONFIRMED;
			case APPLY_UNCONFIRMED_DAMAGE -> ApplyState.UNCONFIRMED;
			case APPLY_DISABLED_DAMAGE -> ApplyState.DISABLED;
			default -> ApplyState.UNCONFIRMED;
		};
	}

	private static boolean matchesNavItem(ItemStack stack, String needle) {
		if (stack == null || stack.isEmpty()) {
			return false;
		}
		String name = stripFormatting(stack.getHoverName().getString()).toLowerCase(Locale.ROOT);
		return name.contains(needle);
	}

	private void handleSlot(int slot, ItemStack stack) {
		if (!isTerritoryGridSlot(slot)) {
			return;
		}
		if (stack == null || stack.isEmpty()) {
			handleParsedSlot(slot, true, null);
			return;
		}
		int absSlot = absoluteSlot(currentPage, slot);
		handleParsedSlot(slot, false, parseItemStack(absSlot, stack));
	}

	private void handleParsedSlot(int slot, boolean isEmpty, ManagedTerritory parsed) {
		loadedItemsOnPage++;
		int absSlot = absoluteSlot(currentPage, slot);
		if (absSlot == inFlightClickAbsSlot) {
			inFlightClickAbsSlot = -1;
			lastClickTick = Long.MAX_VALUE;
		}
		if (!rewindingToPageZero) {
			if (isEmpty) {
				if (!hasNextPage) {
					ManagedTerritory removed = byAbsSlot.remove(absSlot);
					if (removed != null && byKey.get(removed.canonicalKey()) == removed) {
						byKey.remove(removed.canonicalKey());
						dataVersion++;
					}
				}
			} else if (parsed != null) {
				if (!selectionMode) {
					LAST_SERVER_UPGRADES.put(parsed.canonicalKey(), parsed.upgrades());
				}
				parsed = applyRecentUpgradeChanges(parsed, System.currentTimeMillis());
				ManagedTerritory prevAtSlot = byAbsSlot.put(absSlot, parsed);
				if (prevAtSlot != null && !prevAtSlot.canonicalKey().equals(parsed.canonicalKey()) && byKey.get(prevAtSlot.canonicalKey()) == prevAtSlot) {
					byKey.remove(prevAtSlot.canonicalKey());
				}
				byKey.put(parsed.canonicalKey(), parsed);
				dataVersion++;
			}
		}
		lastItemLoadedTick = currentTick;
		if (loadedItemsOnPage >= ITEMS_PER_PAGE) {
			requestedPage = -1;
			pageBeforeRequest = -1;
			loadedItemsOnPage = 0;
			nextRequestTick = currentTick + (selectionMode ? SELECTION_POLL_DELAY_TICKS : NORMAL_POLL_DELAY_TICKS);
			lastItemLoadedTick = Long.MAX_VALUE;
			if (!rewindingToPageZero && hasReceivedServerData) {
				maxPageLoaded = Math.max(maxPageLoaded, currentPage);
				// Only ever finish here: paging back to an earlier page is not a new scan.
				if (hasReachedPageZero && !hasNextPage) {
					initialLoadFinished = true;
				}
			}
		}
	}

	/** Clear cached territory data and restart a clean scan from Page 0. */
	public void requestForceRefresh(List<ItemStack> currentItems) {
		byAbsSlot.clear();
		byKey.clear();
		pendingManageKey = null;
		pendingManageTick = Long.MAX_VALUE;
		inFlightClickAbsSlot = -1;
		lastClickTick = Long.MAX_VALUE;
		requestedPage = -1;
		pageBeforeRequest = -1;
		loadedItemsOnPage = 0;
		lastItemLoadedTick = Long.MAX_VALUE;
		nextRequestTick = 0L;
		maxPageLoaded = -1;
		initialLoadFinished = false;
		currentPage = 0;
		if (hasPrevPage) {
			hasReachedPageZero = false;
			rewindingToPageZero = true;
			dataVersion++;
			return;
		}
		hasReachedPageZero = true;
		rewindingToPageZero = false;
		dataVersion++;
		if (currentItems != null && !currentItems.isEmpty()) {
			onContainerContent(currentItems);
		}
	}

	/** Request clicking a managed territory by name (auto-pages if it lives on another page). */
	public void requestTerritoryClick(String territoryName, SlotClicker clicker) {
		ManagedTerritory target = byKey(territoryName);
		if (target == null) {
			return;
		}
		if (selectionMode) {
			String key = target.canonicalKey();
			if (!pendingSelectionToggles.add(key)) {
				pendingSelectionToggles.remove(key);
			}
			dataVersion++;
			tryStepAction(clicker);
			return;
		}
		pendingManageKey = target.canonicalKey();
		pendingManageTick = currentTick;
		int targetPage = pageOfAbsoluteSlot(target.absSlot());
		if (currentPage == targetPage && requestedPage == -1 && !rewindingToPageZero) {
			clicker.clickSlot(relativeSlot(currentPage, target.absSlot()));
			pendingManageKey = null;
			pendingManageTick = Long.MAX_VALUE;
			return;
		}
		if (requestedPage == -1 && !rewindingToPageZero) {
			requestedPage = targetPage;
			stepPageTowardTarget(clicker);
		}
	}

	/** Drive initial/background multi-page loading and queued clicks (call once per client tick). */
	public void tick(long tickCount, SlotClicker clicker) {
		this.currentTick = tickCount;
		if (lastItemLoadedTick != Long.MAX_VALUE && tickCount >= lastItemLoadedTick + TIMEOUT_TICKS) {
			if (requestedPage != -1 && loadedItemsOnPage == 0 && pageBeforeRequest >= 0) {
				// Page click received no response; restore prior page to avoid drifting out of sync with server.
				currentPage = pageBeforeRequest;
			} else if (hasReceivedServerData && !rewindingToPageZero) {
				maxPageLoaded = Math.max(maxPageLoaded, currentPage);
				if (hasReachedPageZero && !hasNextPage) {
					initialLoadFinished = true;
				}
			}
			requestedPage = -1;
			pageBeforeRequest = -1;
			loadedItemsOnPage = 0;
			nextRequestTick = tickCount;
			lastItemLoadedTick = Long.MAX_VALUE;
		}
		if (lastClickTick != Long.MAX_VALUE && tickCount >= lastClickTick + TIMEOUT_TICKS) {
			inFlightClickAbsSlot = -1;
			lastClickTick = Long.MAX_VALUE;
		}
		if (pendingManageKey != null && pendingManageTick != Long.MAX_VALUE && tickCount >= pendingManageTick + PENDING_MANAGE_TIMEOUT_TICKS) {
			pendingManageKey = null;
			pendingManageTick = Long.MAX_VALUE;
		}

		// Rewind to Page 0 first if Wynncraft opened the chest on Page 2+ so absSlot numbering stays 0-based.
		if (rewindingToPageZero && hasPrevPage) {
			if (tickCount < nextRequestTick) {
				return;
			}
			byAbsSlot.clear();
			byKey.clear();
			loadedItemsOnPage = 0;
			lastItemLoadedTick = tickCount;
			nextRequestTick = Long.MAX_VALUE;
			dataVersion++;
			clicker.clickSlot(SLOT_PREV_PAGE);
			return;
		}

		// Execute pending user action first so clicks never wait behind background polling.
		if (tryStepAction(clicker)) {
			return;
		}
		if (tickCount < nextRequestTick || initialLoadFinished || !hasReceivedServerData) {
			return;
		}
		if (!hasNextPage && !hasPrevPage) {
			if (loadedItemsOnPage == 0) {
				initialLoadFinished = true;
			}
			return;
		}
		if (requestedPage == -1 && hasNextPage) {
			requestedPage = currentPage + 1;
		}
		stepPageTowardTarget(clicker);
	}

	private boolean tryStepAction(SlotClicker clicker) {
		if (!selectionMode && pendingManageKey != null) {
			ManagedTerritory target = byKey.get(pendingManageKey);
			if (target == null) {
				pendingManageKey = null;
				pendingManageTick = Long.MAX_VALUE;
				return false;
			}
			int targetPage = pageOfAbsoluteSlot(target.absSlot());
			if (currentPage == targetPage) {
				if (requestedPage == -1) {
					pendingManageKey = null;
					pendingManageTick = Long.MAX_VALUE;
					clicker.clickSlot(relativeSlot(currentPage, target.absSlot()));
				}
				return true;
			}
			if (requestedPage == -1) {
				requestedPage = targetPage;
				stepPageTowardTarget(clicker);
			}
			return true;
		}
		if (selectionMode && initialLoadFinished && !pendingSelectionToggles.isEmpty()) {
			if (inFlightClickAbsSlot != -1) {
				return true;
			}
			// Prefer a queued territory already on the current page before paging away.
			ManagedTerritory candidate = null;
			for (String key : pendingSelectionToggles) {
				ManagedTerritory t = byKey.get(key);
				if (t == null) {
					continue;
				}
				if (pageOfAbsoluteSlot(t.absSlot()) == currentPage) {
					candidate = t;
					break;
				}
				if (candidate == null) {
					candidate = t;
				}
			}
			if (candidate == null) {
				pendingSelectionToggles.clear();
				return false;
			}
			int targetPage = pageOfAbsoluteSlot(candidate.absSlot());
			if (currentPage != targetPage) {
				if (requestedPage == -1) {
					requestedPage = targetPage;
					stepPageTowardTarget(clicker);
				}
				return true;
			}
			if (requestedPage == -1) {
				inFlightClickAbsSlot = candidate.absSlot();
				lastClickTick = currentTick;
				pendingSelectionToggles.remove(candidate.canonicalKey());
				dataVersion++;
				clicker.clickSlot(relativeSlot(currentPage, candidate.absSlot()));
			}
			return true;
		}
		return false;
	}

	private void stepPageTowardTarget(SlotClicker clicker) {
		if (requestedPage < 0 || requestedPage == currentPage) {
			return;
		}
		if (requestedPage > currentPage) {
			if (!hasNextPage) {
				requestedPage = -1;
				pageBeforeRequest = -1;
				initialLoadFinished = true;
				return;
			}
			pageBeforeRequest = currentPage;
			currentPage++;
			loadedItemsOnPage = 0;
			lastItemLoadedTick = currentTick;
			clicker.clickSlot(SLOT_NEXT_PAGE);
			return;
		}
		if (!hasPrevPage && currentPage == 0) {
			requestedPage = -1;
			pageBeforeRequest = -1;
			return;
		}
		pageBeforeRequest = currentPage;
		currentPage--;
		loadedItemsOnPage = 0;
		lastItemLoadedTick = currentTick;
		clicker.clickSlot(SLOT_PREV_PAGE);
	}

	/** Convert a Minecraft {@link Component} into a legacy §-coded string matching Wynntils' {@code StyledText}. */
	static String toLegacyStyled(Component component) {
		if (component == null) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		component.visitUnbounded(new FormattedText.StyledContentConsumer<Void>() {
			@Override
			public Optional<Void> accept(Style style, String text) {
				if (text == null || text.isEmpty()) {
					return Optional.empty();
				}
				TextColor tc = style.getColor();
				if (tc != null) {
					Character code = COLOR_TO_CODE.get(tc.getValue());
					if (code != null) {
						sb.append('\u00A7').append(code);
					}
				}
				if (style.isBold()) {
					sb.append("\u00A7l");
				}
				sb.append(text);
				return Optional.empty();
			}
		}, Style.EMPTY);
		return sb.toString();
	}

	public static ManagedTerritory parseItemStack(int absSlot, ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return null;
		}
		String hoverName = stack.getHoverName().getString();
		List<String> loreLines = new ArrayList<>();
		ItemLore itemLore = stack.get(DataComponents.LORE);
		if (itemLore != null) {
			for (Component c : itemLore.lines()) {
				loreLines.add(toLegacyStyled(c));
			}
		} else {
			loreLines.addAll(TerritoryContainerScanner.getLoreLines(stack));
		}
		boolean selected = stack.is(Items.GOLDEN_SHOVEL) && stack.getDamageValue() == 20;
		return parseTerritoryItem(absSlot, hoverName, loreLines, selected, stack);
	}

	/** Parse one server territory item matching Wynntils' {@code TerritoryAnnotator} and {@code TerritoryItem}. */
	public static ManagedTerritory parseTerritoryItem(int absSlot, String hoverName, List<String> rawLoreLines, boolean selectedByItem, ItemStack stack) {
		if (hoverName == null || hoverName.isBlank()) {
			return null;
		}
		if (rawLoreLines == null || rawLoreLines.isEmpty()) {
			return null;
		}
		String lastLine = null;
		for (int i = rawLoreLines.size() - 1; i >= 0; i--) {
			String s = stripFormatting(rawLoreLines.get(i)).trim();
			if (!s.isEmpty()) {
				lastLine = s;
				break;
			}
		}
		if (lastLine == null || !LAST_LINE_PATTERN.matcher(lastLine).matches()) {
			return null;
		}

		String cleanTitle = cleanHoverName(hoverName);
		boolean hq = cleanTitle.length() >= 4 && cleanTitle.substring(cleanTitle.length() - 4).equalsIgnoreCase("(HQ)");
		String name = hq ? cleanTitle.substring(0, cleanTitle.length() - 4).trim() : cleanTitle;
		if (name.isEmpty() || name.equalsIgnoreCase("Back") || name.contains("Page") || name.contains("Territory Loadouts")) {
			return null;
		}

		Map<ResourceType, Integer> generators = new EnumMap<>(ResourceType.class);
		Map<ResourceType, int[]> storage = new EnumMap<>(ResourceType.class);
		Map<String, Integer> upgrades = new LinkedHashMap<>();
		List<String> alerts = new ArrayList<>();
		List<String> strippedLore = new ArrayList<>();
		float treasuryPct = -1.0f;
		String explicitDefence = null;
		boolean selected = selectedByItem || "Click to Unselect".equals(lastLine);

		for (String rawLine : rawLoreLines) {
			String raw = normalizeWynnText(rawLine).trim();
			String line = stripFormatting(raw).trim();
			strippedLore.add(line);
			if (line.isEmpty()) {
				continue;
			}
			if (line.equalsIgnoreCase("Click to Unselect")) {
				selected = true;
			}
			Matcher gm = GENERATOR_PATTERN.matcher(line);
			if (gm.matches()) {
				int amount = parseIntSafe(gm.group(1), 0);
				ResourceType rt = resourceFromName(gm.group(2));
				if (rt != null) {
					generators.put(rt, amount);
				}
				continue;
			}
			Matcher sm = STORAGE_PATTERN.matcher(line);
			if (sm.matches()) {
				ResourceType rt = resourceFromSymbol(sm.group(1));
				int cur = parseIntSafe(sm.group(2), 0);
				int max = parseIntSafe(sm.group(3), 0);
				storage.put(rt, new int[]{cur, max});
				continue;
			}
			Matcher tm = TREASURY_PATTERN.matcher(line);
			if (tm.matches()) {
				try {
					treasuryPct = Float.parseFloat(tm.group(1));
				} catch (NumberFormatException ignored) {
				}
				continue;
			}
			Matcher dm = DEFENCE_LINE_PATTERN.matcher(line);
			if (dm.matches()) {
				explicitDefence = normalizeDefenceTier(dm.group(1));
				continue;
			}
			Matcher styledUp = STYLED_UPGRADE_PATTERN.matcher(raw);
			Matcher plainUp = UPGRADE_LINE_PATTERN.matcher(line);
			if (styledUp.matches() || plainUp.matches()) {
				Matcher um = styledUp.matches() ? styledUp : plainUp;
				String upName = um.group(1).trim();
				int lv = parseIntSafe(um.group(2), 0);
				String canonical = TerritoryContainerScanner.canonicalUpgradeName(upName);
				upgrades.put(canonical != null ? canonical : upName, lv);
				continue;
			}
			boolean hasFormatting = raw.indexOf('\u00A7') >= 0;
			if (hasFormatting) {
				Matcher styledAlert = STYLED_ALERT_PATTERN.matcher(raw);
				if (styledAlert.matches()) {
					alerts.add(stripFormatting(styledAlert.group(1)).trim());
				}
			} else {
				Matcher am = ALERT_LINE_PATTERN.matcher(line);
				if (am.matches()) {
					alerts.add(am.group(1).trim());
				}
			}
		}

		TerritoryLoadout loadout = buildLoadout(upgrades);
		String defenceTier = !upgrades.isEmpty() || explicitDefence == null ? computeDefenseDifficulty(upgrades) : explicitDefence;

		boolean doubleEmeralds = computeDoubleEmeralds(generators, upgrades);
		boolean doubleResource = computeDoubleResource(generators, upgrades);
		List<ResourceType> materialResources = computeMaterialResources(generators);
		List<Integer> defenseColors = computeDefenseColors(defenceTier, upgrades);
		List<Integer> productionColors = computeProductionColors(doubleEmeralds, upgrades);
		List<Integer> seekingColors = computeSeekingColors(upgrades);
		List<Integer> treasuryColors = List.of(computeTreasuryColor(treasuryPct));

		return new ManagedTerritory(absSlot, name, shortName(name), normalizeKey(name), hq, selected, defenceTier, treasuryPct, doubleEmeralds, doubleResource, materialResources, defenseColors, productionColors, seekingColors, treasuryColors, Collections.unmodifiableMap(generators), Collections.unmodifiableMap(storage), Collections.unmodifiableMap(upgrades), Collections.unmodifiableList(alerts), Collections.unmodifiableList(strippedLore), loadout, stack);
	}

	private static TerritoryLoadout buildLoadout(Map<String, Integer> upgrades) {
		int dmg = upgrades.getOrDefault("Damage", 0);
		int atk = upgrades.getOrDefault("Attack", 0);
		int hp = upgrades.getOrDefault("Health", 0);
		int def = upgrades.getOrDefault("Defence", 0);
		Map<String, Integer> bonuses = new LinkedHashMap<>();
		for (Map.Entry<String, Integer> e : upgrades.entrySet()) {
			String k = e.getKey();
			if (!k.equals("Damage") && !k.equals("Attack") && !k.equals("Health") && !k.equals("Defence")) {
				bonuses.put(k, e.getValue());
			}
		}
		return new TerritoryLoadout(dmg, atk, hp, def, bonuses);
	}

	/** Exact Wynntils {@code TerritoryItem.getDefenseDifficulty} formula. */
	public static String computeDefenseDifficulty(Map<String, Integer> upgrades) {
		if (upgrades == null) {
			return "VERY_LOW";
		}
		int total = upgrades.getOrDefault("Damage", 0) + upgrades.getOrDefault("Attack", 0) + upgrades.getOrDefault("Health", 0) + upgrades.getOrDefault("Defence", 0) + upgrades.getOrDefault("Tower Aura", 0) + upgrades.getOrDefault("Tower Volley", 0);
		if (upgrades.getOrDefault("Tower Aura", 0) == 0) {
			total -= 5;
		}
		if (upgrades.getOrDefault("Tower Volley", 0) == 0) {
			total -= 3;
		}
		if (total < -2) {
			return "VERY_LOW";
		}
		if (total < 11) {
			return "LOW";
		}
		if (total < 23) {
			return "MEDIUM";
		}
		if (total < 41) {
			return "HIGH";
		}
		return "VERY_HIGH";
	}

	public static int defenseDifficultyColor(String tier) {
		if (tier == null) {
			return 0xFFFFFFFF;
		}
		return switch (tier) {
			case "VERY_LOW" -> 0xFF00AA00;
			case "LOW" -> 0xFF55FF55;
			case "MEDIUM" -> 0xFFFFFF55;
			case "HIGH" -> 0xFFFF5555;
			case "VERY_HIGH" -> 0xFFAA0000;
			default -> 0xFFFFFFFF;
		};
	}

	public static int treasuryTierColor(String tier) {
		return TerritoryMapData.treasuryColorRgb(tier);
	}

	/** Fit resource icon row size in [6..10]px before hiding on tight territories. */
	public static int fitResourceIconSize(int iconCount, float availW, float availH) {
		if (iconCount <= 0 || availW < 6f || availH < 6f) {
			return 0;
		}
		for (int size = 10; size >= 6; size--) {
			int gap = size >= 8 ? 2 : 1;
			int rowW = iconCount * size + Math.max(0, iconCount - 1) * gap;
			if (size <= availH && rowW <= availW) {
				return size;
			}
		}
		return 0;
	}

	private static boolean computeDoubleEmeralds(Map<ResourceType, Integer> generators, Map<String, Integer> upgrades) {
		int effEm = Math.min(EMERALD_MODIFIERS.length - 1, Math.max(0, upgrades.getOrDefault("Efficient Emeralds", 0)));
		int emRate = Math.min(RATE_MODIFIERS.length - 1, Math.max(0, upgrades.getOrDefault("Emerald Rate", 0)));
		double expected = 9000.0 * EMERALD_MODIFIERS[effEm] * RATE_MODIFIERS[emRate];
		return generators.getOrDefault(ResourceType.EMERALD, 0) > expected * 1.5f;
	}

	private static boolean computeDoubleResource(Map<ResourceType, Integer> generators, Map<String, Integer> upgrades) {
		int primary = 0;
		for (Map.Entry<ResourceType, Integer> e : generators.entrySet()) {
			if (e.getKey() != ResourceType.EMERALD && e.getValue() != null && e.getValue() > primary) {
				primary = e.getValue();
			}
		}
		if (primary <= 0) {
			return false;
		}
		int effRes = Math.min(RESOURCE_MODIFIERS.length - 1, Math.max(0, upgrades.getOrDefault("Efficient Resources", 0)));
		int resRate = Math.min(RATE_MODIFIERS.length - 1, Math.max(0, upgrades.getOrDefault("Resource Rate", 0)));
		double expected = 3600.0 * RESOURCE_MODIFIERS[effRes] * RATE_MODIFIERS[resRate];
		return primary > expected * 1.5f;
	}

	private static List<ResourceType> computeMaterialResources(Map<ResourceType, Integer> generators) {
		List<ResourceType> list = new ArrayList<>();
		for (ResourceType rt : ResourceType.values()) {
			if (rt != ResourceType.EMERALD && generators.getOrDefault(rt, 0) > 0) {
				list.add(rt);
			}
		}
		return List.copyOf(list);
	}

	private static List<Integer> computeDefenseColors(String defenceTier, Map<String, Integer> upgrades) {
		List<Integer> list = new ArrayList<>(2);
		list.add(defenseDifficultyColor(defenceTier));
		if (upgrades.getOrDefault("Tower Multi-Attacks", 0) > 0) {
			list.add(hsvToArgb(0.5f, 0.8f, 0.9f, 255));
		}
		return List.copyOf(list);
	}

	private static List<Integer> computeProductionColors(boolean doubleEmeralds, Map<String, Integer> upgrades) {
		List<Integer> list = new ArrayList<>(2);
		int emeraldUp = upgrades.getOrDefault("Emerald Rate", 0) + upgrades.getOrDefault("Efficient Emeralds", 0);
		int resUp = upgrades.getOrDefault("Resource Rate", 0) + upgrades.getOrDefault("Efficient Resources", 0);
		if (doubleEmeralds || emeraldUp > 0) {
			list.add(hsvToArgb(1f / 3f, 0.8f, 0.9f, 255));
		}
		if (resUp > 6) {
			list.add(hsvToArgb(1f / 10f, 0.9f, 0.9f, 255));
		} else if (resUp == 6) {
			list.add(hsvToArgb(1f / 6f, 0.8f, 0.9f, 255));
		} else if (resUp > 0) {
			list.add(hsvToArgb(1f / 6f, 0.5f, 0.8f, 255));
		}
		if (list.isEmpty()) {
			list.add(hsvToArgb(0f, 0f, 0.6f, 255));
		}
		return List.copyOf(list);
	}

	private static List<Integer> computeSeekingColors(Map<String, Integer> upgrades) {
		List<Integer> list = new ArrayList<>(2);
		if (upgrades.getOrDefault("Tome Seeking", 0) > 0) {
			list.add(hsvToArgb(0.5f, 0.8f, 0.9f, 255));
		}
		if (upgrades.getOrDefault("Emerald Seeking", 0) > 0) {
			list.add(hsvToArgb(1f / 3f, 0.8f, 0.9f, 255));
		}
		if (list.isEmpty()) {
			list.add(hsvToArgb(0f, 0f, 0.6f, 255));
		}
		return List.copyOf(list);
	}

	private static int computeTreasuryColor(float treasuryBonus) {
		float tb = Math.max(0f, treasuryBonus);
		float h = Math.max(tb / 15f - 1f, 0f) * (-1f / 3f) + 5f / 6f;
		float s = Math.min(tb / 18.75f, 0.8f);
		float v = Math.min(tb / 15f, 1f) * 0.3f + 0.6f;
		return hsvToArgb(h, s, v, 255);
	}

	/** Convert HSV in Wynntils' {@code [0,1)} range (wrapping hue modulo 1) to ARGB. */
	public static int hsvToArgb(float h, float s, float v, int alpha) {
		float hue = h - (float) Math.floor(h);
		float sat = Math.max(0f, Math.min(1f, s));
		float val = Math.max(0f, Math.min(1f, v));
		float sector = hue * 6f;
		int i = ((int) Math.floor(sector)) % 6;
		float f = sector - (float) Math.floor(sector);
		int p = Math.round(val * (1f - sat) * 255f);
		int q = Math.round(val * (1f - sat * f) * 255f);
		int t = Math.round(val * (1f - sat * (1f - f)) * 255f);
		int bv = Math.round(val * 255f);
		int r;
		int g;
		int b;
		switch (i) {
			case 0 -> {
				r = bv;
				g = t;
				b = p;
			}
			case 1 -> {
				r = q;
				g = bv;
				b = p;
			}
			case 2 -> {
				r = p;
				g = bv;
				b = t;
			}
			case 3 -> {
				r = p;
				g = q;
				b = bv;
			}
			case 4 -> {
				r = t;
				g = p;
				b = bv;
			}
			default -> {
				r = bv;
				g = p;
				b = q;
			}
		}
		return ((alpha & 0xFF) << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
	}

	/** Replace Wynncraft custom-font spacer/PUA glyphs and smart apostrophes matching Wynntils {@code WynnUtils.normalizeBadString}. */
	public static String normalizeWynnText(String raw) {
		if (raw == null || raw.isEmpty()) {
			return "";
		}
		String s = raw.replace("\u00C0\u00C0\u00C0", " ").replace("\u00C0", "").replace("\u058E", "").replace('\u2019', '\'').replace('\u00A0', ' ');
		return INVISIBLE_CHARS_PATTERN.matcher(s).replaceAll("");
	}

	/** Strip formatting, Wynncraft spacer/PUA glyphs, non-ASCII markers, and leading {@code [!]} prefix while keeping server casing. */
	public static String cleanHoverName(String raw) {
		if (raw == null || raw.isEmpty()) {
			return "";
		}
		String stripped = normalizeWynnText(stripFormatting(raw));
		stripped = NON_ASCII_NAME_PATTERN.matcher(stripped).replaceAll("");
		stripped = NAME_PREFIX_ALERT_PATTERN.matcher(stripped.trim()).replaceFirst("");
		return MULTI_SPACE_PATTERN.matcher(stripped).replaceAll(" ").trim();
	}

	/** Exact Wynntils POI label abbreviation: first letter of each space-separated word. */
	public static String shortName(String name) {
		String clean = cleanHoverName(name);
		if (clean.length() >= 4 && clean.substring(clean.length() - 4).equalsIgnoreCase("(HQ)")) {
			clean = clean.substring(0, clean.length() - 4).trim();
		}
		if (clean.isEmpty()) {
			return "";
		}
		String[] parts = clean.split("\\s+");
		StringBuilder sb = new StringBuilder(parts.length);
		for (String part : parts) {
			if (!part.isEmpty()) {
				sb.append(part.charAt(0));
			}
		}
		return sb.toString();
	}

	/** Exact Wynntils {@code MapRenderer.getZoomRenderScaleFromLevel} scale curve. */
	public static float wynntilsZoomScale(float zoomLevel, double guiScale) {
		double clampedLevel = Math.max(1.0, Math.min(100.0, zoomLevel));
		double logGui = Math.log(Math.max(1.0, guiScale));
		double logMin = Math.log(0.2) - logGui;
		double logMax = Math.log(10.0) - logGui;
		return (float) Math.exp(logMin + (logMax - logMin) * (clampedLevel - 1.0) / 99.0);
	}

	/** Precomputed mode colors for a territory matching {@code ManageTerritoryPoi.renderAt}. */
	public static List<Integer> modeColors(ManagedTerritory t, InfoMode mode) {
		if (t == null) {
			return List.of(0xFFFFFFFF);
		}
		return switch (mode) {
			case DEFENSE -> t.defenseColors();
			case PRODUCTION -> t.productionColors();
			case SEEKING -> t.seekingColors();
			case TREASURY -> t.treasuryColors();
		};
	}

	public static String treasuryTier(float treasuryPct) {
		if (treasuryPct >= 30.0f) {
			return "VERY_HIGH";
		}
		if (treasuryPct >= 25.0f) {
			return "HIGH";
		}
		if (treasuryPct >= 20.0f) {
			return "MEDIUM";
		}
		if (treasuryPct >= 10.0f) {
			return "LOW";
		}
		return "VERY_LOW";
	}

	private static Map<String, Set<String>> buildTradeAdjacency(TerritoryMapSnapshot snapshot) {
		Map<String, Set<String>> adj = new HashMap<>();
		if (snapshot != null) {
			for (MapTerritory t : snapshot.territories()) {
				String key = normalizeKey(t.name());
				Set<String> links = adj.computeIfAbsent(key, ignored -> new HashSet<>());
				for (String target : t.links()) {
					String targetKey = normalizeKey(target);
					links.add(targetKey);
					adj.computeIfAbsent(targetKey, ignored -> new HashSet<>()).add(key);
				}
			}
		}
		return adj;
	}

	/** BFS from HQ over the trade-route graph constrained to managed territories. */
	public static Map<String, ConnectionType> computeConnections(Collection<ManagedTerritory> managed, TerritoryMapSnapshot snapshot, boolean initialLoadFinished) {
		if (managed == null || managed.isEmpty()) {
			return Map.of();
		}
		return computeConnections(managed, buildTradeAdjacency(snapshot), initialLoadFinished);
	}

	/** Compute shortest hop count from HQ along managed territories' trade routes (absent if unreachable). */
	public static Map<String, Integer> computeHqDistances(Collection<ManagedTerritory> managed, TerritoryMapSnapshot snapshot) {
		if (managed == null || managed.isEmpty()) {
			return Map.of();
		}
		return computeHqDistances(managed, buildTradeAdjacency(snapshot), true);
	}

	/** Compute shortest hop count from HQ across all trade routes regardless of ownership. */
	public static Map<String, Integer> computeUnconstrainedHqDistances(Collection<ManagedTerritory> managed, TerritoryMapSnapshot snapshot) {
		if (managed == null || managed.isEmpty()) {
			return Map.of();
		}
		return computeHqDistances(managed, buildTradeAdjacency(snapshot), false);
	}

	/** Shortest hop count from HQ if {@code poly} were connected through an adjacent owned territory. */
	public static Integer projectedTravelHops(MapTerritory poly, Map<String, Integer> ownedHqDistances) {
		if (poly == null || ownedHqDistances == null || ownedHqDistances.isEmpty()) {
			return null;
		}
		Integer best = null;
		for (String link : poly.links()) {
			Integer d = ownedHqDistances.get(normalizeKey(link));
			if (d != null && (best == null || d + 1 < best)) {
				best = d + 1;
			}
		}
		return best;
	}

	static Map<String, Integer> computeHqDistances(Collection<ManagedTerritory> managed, Map<String, Set<String>> tradeAdj) {
		return computeHqDistances(managed, tradeAdj, true);
	}

	static Map<String, Integer> computeHqDistances(Collection<ManagedTerritory> managed, Map<String, Set<String>> tradeAdj, boolean constrainToManaged) {
		Map<String, ManagedTerritory> byKeyMap = new HashMap<>();
		ManagedTerritory hq = null;
		for (ManagedTerritory t : managed) {
			byKeyMap.put(t.canonicalKey(), t);
			if (t.hq() && hq == null) {
				hq = t;
			}
		}
		if (hq == null) {
			return Map.of();
		}
		Map<String, Integer> dist = new HashMap<>();
		dist.put(hq.canonicalKey(), 0);
		ArrayDeque<String> queue = new ArrayDeque<>();
		queue.add(hq.canonicalKey());
		while (!queue.isEmpty()) {
			String cur = queue.poll();
			int nextDist = dist.get(cur) + 1;
			for (String next : tradeAdj.getOrDefault(cur, Set.of())) {
				if ((constrainToManaged && !byKeyMap.containsKey(next)) || dist.containsKey(next)) {
					continue;
				}
				dist.put(next, nextDist);
				queue.add(next);
			}
		}
		return dist;
	}

	public static String formatTravelTime(Integer hops) {
		return formatTravelTime(hops, null);
	}

	public static String formatTravelTime(Integer ownedHops, Integer unconstrainedHops) {
		if (ownedHops != null && ownedHops >= 0) {
			return ownedHops + ":00";
		}
		if (unconstrainedHops != null && unconstrainedHops >= 0) {
			return "No route (" + unconstrainedHops + ":00)";
		}
		return "No route";
	}

	static Map<String, ConnectionType> computeConnections(Collection<ManagedTerritory> managed, Map<String, Set<String>> tradeAdj) {
		return computeConnections(managed, tradeAdj, true);
	}

	static Map<String, ConnectionType> computeConnections(Collection<ManagedTerritory> managed, Map<String, Set<String>> tradeAdj, boolean initialLoadFinished) {
		Map<String, ManagedTerritory> byKeyMap = new LinkedHashMap<>();
		ManagedTerritory hq = null;
		for (ManagedTerritory t : managed) {
			byKeyMap.put(t.canonicalKey(), t);
			if (t.hq() && hq == null) {
				hq = t;
			}
		}
		Map<String, ConnectionType> result = new HashMap<>();
		if (hq == null) {
			ConnectionType fallback = initialLoadFinished ? ConnectionType.DISCONNECTED : ConnectionType.CONNECTED;
			for (ManagedTerritory t : managed) {
				result.put(t.canonicalKey(), fallback);
			}
			return result;
		}
		result.put(hq.canonicalKey(), ConnectionType.HEADQUARTERS);
		Set<String> hqLinks = tradeAdj.getOrDefault(hq.canonicalKey(), Set.of());
		ArrayDeque<String> queue = new ArrayDeque<>();
		queue.add(hq.canonicalKey());
		while (!queue.isEmpty()) {
			String cur = queue.poll();
			for (String next : tradeAdj.getOrDefault(cur, Set.of())) {
				if (!byKeyMap.containsKey(next) || result.containsKey(next)) {
					continue;
				}
				result.put(next, hqLinks.contains(next) ? ConnectionType.DIRECT_HQ : ConnectionType.CONNECTED);
				queue.add(next);
			}
		}
		for (ManagedTerritory t : managed) {
			result.putIfAbsent(t.canonicalKey(), ConnectionType.DISCONNECTED);
		}
		return result;
	}

	public ManagedTerritory hqTerritory() {
		for (ManagedTerritory t : byKey.values()) {
			if (t.hq()) {
				return t;
			}
		}
		return null;
	}

	public static long territoryUsage(ManagedTerritory t, ResourceType type) {
		if (t == null || type == null) {
			return 0L;
		}
		long sum = 0L;
		for (Map.Entry<String, Integer> e : t.upgrades().entrySet()) {
			UpgradeCost cost = UpgradeCost.fromName(e.getKey());
			if (cost != null && cost.resource() == type) {
				sum += cost.costForLevel(e.getValue());
			}
		}
		return sum;
	}

	/** Predicted steady-state hourly production for one territory accounting for base rates, efficiency, rate, and treasury. */
	public static long predictedTerritoryProduction(ManagedTerritory t, MapTerritory poly, ResourceType rt) {
		if (t == null || rt == null) {
			return 0L;
		}
		int base = TerritoryMapData.baseProduction(poly, rt);
		if (base <= 0 && t.generators().getOrDefault(rt, 0) > 0) {
			MapResource res = poly != null ? poly.resources().get(rt) : null;
			if (res != null && res.base() > 0) {
				base = res.base();
			} else if (rt == ResourceType.EMERALD) {
				base = t.doubleEmeralds() ? 18_000 : 9_000;
			} else {
				base = Math.min(t.generators().get(rt), t.doubleResource() ? 7_200 : 3_600);
			}
		}
		if (base <= 0) {
			return 0L;
		}
		double upgMult;
		if (rt == ResourceType.EMERALD) {
			int eff = Math.min(EMERALD_MODIFIERS.length - 1, Math.max(0, t.upgrades().getOrDefault("Efficient Emeralds", 0)));
			int rate = Math.min(RATE_MODIFIERS.length - 1, Math.max(0, t.upgrades().getOrDefault("Emerald Rate", 0)));
			upgMult = (double) EMERALD_MODIFIERS[eff] * RATE_MODIFIERS[rate];
		} else {
			int eff = Math.min(RESOURCE_MODIFIERS.length - 1, Math.max(0, t.upgrades().getOrDefault("Efficient Resources", 0)));
			int rate = Math.min(RATE_MODIFIERS.length - 1, Math.max(0, t.upgrades().getOrDefault("Resource Rate", 0)));
			upgMult = (double) RESOURCE_MODIFIERS[eff] * RATE_MODIFIERS[rate];
		}
		double treasuryMult = 1.0 + Math.max(0.0, t.treasuryBonusPct()) / 100.0;
		return Math.round(base * upgMult * treasuryMult);
	}

	private void ensureTotalsCached() {
		if (cachedTotalsVersion == dataVersion) {
			return;
		}
		cachedTotalsVersion = dataVersion;
		int len = ResourceType.values().length;
		for (int i = 0; i < len; i++) {
			cachedProd[i] = 0L;
			cachedUse[i] = 0L;
			cachedStoreCur[i] = 0L;
			cachedStoreMax[i] = 0L;
		}
		for (ManagedTerritory t : byKey.values()) {
			for (Map.Entry<ResourceType, Integer> e : t.generators().entrySet()) {
				if (e.getKey() != null && e.getValue() != null) {
					cachedProd[e.getKey().ordinal()] += e.getValue();
				}
			}
			for (Map.Entry<ResourceType, int[]> e : t.storage().entrySet()) {
				if (e.getKey() != null && e.getValue() != null) {
					cachedStoreCur[e.getKey().ordinal()] += e.getValue()[0];
					cachedStoreMax[e.getKey().ordinal()] += e.getValue()[1];
				}
			}
			for (Map.Entry<String, Integer> e : t.upgrades().entrySet()) {
				UpgradeCost cost = UpgradeCost.fromName(e.getKey());
				if (cost != null && cost.resource() != null) {
					cachedUse[cost.resource().ordinal()] += cost.costForLevel(e.getValue());
				}
			}
		}
	}

	public long overallProduction(ResourceType type) {
		ensureTotalsCached();
		return cachedProd[type.ordinal()];
	}

	public long overallUsage(ResourceType type) {
		ensureTotalsCached();
		return cachedUse[type.ordinal()];
	}

	public long[] overallStorage(ResourceType type) {
		ensureTotalsCached();
		int idx = type.ordinal();
		return new long[]{cachedStoreCur[idx], cachedStoreMax[idx]};
	}

	public Map<String, TerritoryLoadout> currentLoadouts() {
		Map<String, TerritoryLoadout> out = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		for (ManagedTerritory t : byKey.values()) {
			out.put(TerritoryGuideController.canonicalTerritoryName(t.name()), t.loadout());
		}
		return out;
	}

	public Set<String> liveSelectedNames() {
		if (!selectionMode) {
			return Set.of();
		}
		Set<String> out = new HashSet<>();
		for (ManagedTerritory t : byKey.values()) {
			boolean pending = pendingSelectionToggles.contains(t.canonicalKey());
			if (t.selected() && !pending) {
				out.add(TerritoryGuideController.canonicalTerritoryName(t.name()));
			}
		}
		return out;
	}

	public static String normalizeKey(String name) {
		if (name == null) {
			return "";
		}
		String stripped = cleanHoverName(name).replace('\u2019', '\'');
		if (stripped.length() >= 4 && stripped.substring(stripped.length() - 4).equalsIgnoreCase("(HQ)")) {
			stripped = stripped.substring(0, stripped.length() - 4).trim();
		}
		return TerritoryGuideController.canonicalTerritoryName(stripped).toLowerCase(Locale.ROOT);
	}

	private static String stripFormatting(String s) {
		String stripped = ChatFormatting.stripFormatting(s);
		return stripped != null ? stripped : s.replaceAll("\u00A7.", "");
	}

	private static ResourceType resourceFromName(String raw) {
		if (raw == null) {
			return null;
		}
		return switch (raw.toLowerCase(Locale.ROOT)) {
			case "emeralds", "emerald" -> ResourceType.EMERALD;
			case "ore" -> ResourceType.ORE;
			case "wood" -> ResourceType.WOOD;
			case "fish" -> ResourceType.FISH;
			case "crops", "crop" -> ResourceType.CROP;
			default -> null;
		};
	}

	private static ResourceType resourceFromSymbol(String sym) {
		if (sym == null || sym.isEmpty()) {
			return ResourceType.EMERALD;
		}
		return switch (sym) {
			case "\u24b7" -> ResourceType.ORE;
			case "\u24b8" -> ResourceType.WOOD;
			case "\u24c0" -> ResourceType.FISH;
			case "\u24bf" -> ResourceType.CROP;
			default -> ResourceType.EMERALD;
		};
	}

	private static String normalizeDefenceTier(String raw) {
		String clean = raw.trim().toUpperCase(Locale.ROOT).replace(' ', '_');
		return switch (clean) {
			case "VERY_LOW", "LOW", "MEDIUM", "HIGH", "VERY_HIGH" -> clean;
			default -> "VERY_LOW";
		};
	}

	private static int parseIntSafe(String raw, int fallback) {
		try {
			return Integer.parseInt(raw.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}
}
