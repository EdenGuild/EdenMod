package tel.eden.mod.map;

import java.util.ArrayDeque;
import java.util.ArrayList;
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
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import tel.eden.mod.map.TerritoryMapData.MapTerritory;
import tel.eden.mod.map.TerritoryMapData.ResourceType;
import tel.eden.mod.map.TerritoryMapData.TerritoryMapSnapshot;
import tel.eden.mod.war.eco.TerritoryContainerScanner;
import tel.eden.mod.war.eco.TerritoryGuideController;
import tel.eden.mod.war.eco.TerritoryPreset.TerritoryLoadout;

/**
 * Pure container protocol state, lore parser, upgrade-cost table, and highlight
 * logic for {@link TerritoryManageMapScreen} (matches Wynntils' server protocol).
 */
public final class TerritoryManagementSession {
	public static final int CONTAINER_SLOTS = 45;
	public static final int ITEMS_PER_PAGE = 35;
	public static final int SLOT_LOADOUTS_OR_APPLY = 0;
	public static final int SLOT_PREV_PAGE = 9;
	public static final int SLOT_NEXT_PAGE = 27;
	public static final int SLOT_BACK = 36;

	public static final int APPLY_DISABLED_DAMAGE = 17;
	public static final int APPLY_UNCONFIRMED_DAMAGE = 19;
	public static final int APPLY_CONFIRMED_DAMAGE = 20;

	public static final long NORMAL_POLL_DELAY_TICKS = 5L;
	public static final long SELECTION_POLL_DELAY_TICKS = 20L;
	public static final long TIMEOUT_TICKS = 20L;

	// Wynntils palette
	public static final int COLOR_HQ = 0xFFFF9800;
	public static final int COLOR_DIRECT_HQ = 0xFFFFEB3B;
	public static final int COLOR_DISCONNECTED = 0xFFFF5252;
	public static final int COLOR_CONNECTED = 0xFF46C67E;
	public static final int COLOR_SELECTED = 0xFF55FF55;
	public static final int COLOR_PENDING = 0xFFFFD54F;

	private static final Pattern MANAGE_TITLE_PATTERN = Pattern.compile("^.+: Territories$");
	private static final String SELECT_TITLE = "Select Territories";
	private static final Pattern NAME_PREFIX_ALERT_PATTERN = Pattern.compile("^\\[!\\]\\s*");
	private static final Pattern GENERATOR_PATTERN = Pattern.compile("^\\s*(?:[\\u24b7\\u24b8\\u24bf\\u24c0✦]\\s+)?\\+([0-9]+)\\s+(Emeralds|Ore|Wood|Fish|Crops)\\s+per\\s+Hour\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern STORAGE_PATTERN = Pattern.compile("^\\s*(?:([\\u24b7\\u24b8\\u24bf\\u24c0])\\s+)?([0-9]+)\\s*/\\s*([0-9]+)\\s+stored\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern TREASURY_PATTERN = Pattern.compile("^\\s*(?:✦\\s+)?Treasury\\s+Bonus:\\s*([\\d.]+)%\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern UPGRADE_LINE_PATTERN = Pattern.compile("^\\s*-\\s*(.+?)\\s*\\[Lv\\.\\s*(\\d+)\\]\\s*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern ALERT_LINE_PATTERN = Pattern.compile("^\\s*-\\s+(.+?)\\s*$");
	private static final Pattern DEFENCE_LINE_PATTERN = Pattern.compile("^\\s*Territory\\s+Defences?:\\s*(Very\\s+Low|Low|Medium|High|Very\\s+High)\\s*$", Pattern.CASE_INSENSITIVE);

	public enum InfoMode {
		DEFENSE("Defense"), PRODUCTION("Production"), TREASURY("Treasury"), SEEKING("Seeking");

		private final String label;

		InfoMode(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}

		public InfoMode step(boolean forward) {
			InfoMode[] vals = values();
			int idx = (ordinal() + (forward ? 1 : vals.length - 1)) % vals.length;
			return vals[idx];
		}
	}

	public enum ConnectionType {
		HEADQUARTERS("Headquarters", COLOR_HQ), DIRECT_HQ("HQ Link", COLOR_DIRECT_HQ), CONNECTED("Connected", COLOR_CONNECTED), DISCONNECTED("No Route", COLOR_DISCONNECTED);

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

	public enum BonusHighlight {
		MULTI_ATTACK("Tower Multi-Attacks", "Multi-Attack", "MA", 0xFF55FFFF), EMERALD_SEEKING("Emerald Seeking", "Emerald Seek", "ES", 0xFF55FF55), TOME_SEEKING("Tome Seeking", "Tome Seek", "TS", 0xFF5555FF), MOB_EXPERIENCE("Mob Experience", "Mob XP", "MX", 0xFFFFFF55), MOB_DAMAGE("Mob Damage", "Mob Dmg", "MD", 0xFFFF5555), GATHERING_EXPERIENCE("Gathering Experience", "Gather XP", "GX", 0xFFFF55FF);

		private final String canonicalUpgrade;
		private final String shortName;
		private final String code;
		private final int rgb;

		BonusHighlight(String canonicalUpgrade, String shortName, String code, int rgb) {
			this.canonicalUpgrade = canonicalUpgrade;
			this.shortName = shortName;
			this.code = code;
			this.rgb = rgb;
		}

		public String canonicalUpgrade() {
			return canonicalUpgrade;
		}

		public String shortName() {
			return shortName;
		}

		public String code() {
			return code;
		}

		public int rgb() {
			return rgb;
		}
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

	public record ManagedTerritory(int absSlot, String name, String canonicalKey, boolean hq, boolean selected, String defenceTier, float treasuryBonusPct, Map<ResourceType, Integer> generators, Map<ResourceType, int[]> storage, Map<String, Integer> upgrades, List<String> alerts, List<String> rawLore, TerritoryLoadout loadout, ItemStack stack) {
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
	private int maxPageLoaded = -1;
	private ApplyState applyState = ApplyState.NONE;
	private int currentPage = 0;
	private int requestedPage = -1;
	private boolean initialLoadFinished = false;
	private int loadedItemsOnPage = 0;
	private long lastItemLoadedTick = Long.MAX_VALUE;
	private long nextRequestTick = 0L;
	private String pendingManageKey = null;
	private int inFlightClickAbsSlot = -1;
	private long lastClickTick = Long.MAX_VALUE;
	private long currentTick = 0L;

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
	}

	/** Apply a single container slot update. */
	public void onContainerSlot(int slot, ItemStack stack) {
		if (slot < 0 || slot >= CONTAINER_SLOTS) {
			return;
		}
		if (stack != null && !stack.isEmpty()) {
			hasReceivedServerData = true;
		}
		if (slot == SLOT_LOADOUTS_OR_APPLY) {
			applyState = readApplyState(stack);
			return;
		}
		if (slot == SLOT_PREV_PAGE) {
			hasPrevPage = matchesNavItem(stack, "previous page");
			return;
		}
		if (slot == SLOT_NEXT_PAGE) {
			boolean next = matchesNavItem(stack, "next page");
			hasNextPage = next;
			if (next && currentPage >= maxPageLoaded) {
				initialLoadFinished = false;
				long delay = selectionMode ? SELECTION_POLL_DELAY_TICKS : NORMAL_POLL_DELAY_TICKS;
				nextRequestTick = Math.max(nextRequestTick, currentTick + delay);
			}
			return;
		}
		handleSlot(slot, stack);
	}

	/** Package-private test hook for simulating container pages without instantiating Minecraft {@link ItemStack}s. */
	void setNavigationForTesting(boolean prev, boolean next, ApplyState apply) {
		this.hasReceivedServerData = true;
		this.hasPrevPage = prev;
		this.hasNextPage = next;
		this.applyState = apply;
		if (next && currentPage >= maxPageLoaded) {
			this.initialLoadFinished = false;
			long delay = selectionMode ? SELECTION_POLL_DELAY_TICKS : NORMAL_POLL_DELAY_TICKS;
			this.nextRequestTick = Math.max(this.nextRequestTick, this.currentTick + delay);
		} else if (!prev && !next && !byKey.isEmpty()) {
			this.initialLoadFinished = true;
		}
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
		applyState = items.size() > SLOT_LOADOUTS_OR_APPLY ? readApplyState(items.get(SLOT_LOADOUTS_OR_APPLY)) : ApplyState.NONE;
		hasPrevPage = items.size() > SLOT_PREV_PAGE && matchesNavItem(items.get(SLOT_PREV_PAGE), "previous page");
		hasNextPage = items.size() > SLOT_NEXT_PAGE && matchesNavItem(items.get(SLOT_NEXT_PAGE), "next page");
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
		if (isEmpty) {
			ManagedTerritory removed = byAbsSlot.remove(absSlot);
			if (removed != null) {
				byKey.remove(removed.canonicalKey());
			}
		} else if (parsed != null) {
			ManagedTerritory prevAtSlot = byAbsSlot.put(absSlot, parsed);
			if (prevAtSlot != null && !prevAtSlot.canonicalKey().equals(parsed.canonicalKey())) {
				byKey.remove(prevAtSlot.canonicalKey());
			}
			byKey.put(parsed.canonicalKey(), parsed);
		}
		lastItemLoadedTick = currentTick;
		if (loadedItemsOnPage >= ITEMS_PER_PAGE) {
			maxPageLoaded = Math.max(maxPageLoaded, currentPage);
			requestedPage = -1;
			loadedItemsOnPage = 0;
			nextRequestTick = currentTick + (selectionMode ? SELECTION_POLL_DELAY_TICKS : NORMAL_POLL_DELAY_TICKS);
			lastItemLoadedTick = Long.MAX_VALUE;
			if (hasReceivedServerData) {
				initialLoadFinished = !hasNextPage;
			}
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
			tryStepAction(clicker);
			return;
		}
		pendingManageKey = target.canonicalKey();
		int targetPage = pageOfAbsoluteSlot(target.absSlot());
		if (currentPage == targetPage && requestedPage == -1) {
			clicker.clickSlot(relativeSlot(currentPage, target.absSlot()));
			pendingManageKey = null;
			return;
		}
		if (requestedPage == -1) {
			requestedPage = targetPage;
			stepPageTowardTarget(clicker);
		}
	}

	/** Drive initial/background multi-page loading and queued clicks (call once per client tick). */
	public void tick(long tickCount, SlotClicker clicker) {
		this.currentTick = tickCount;
		if (lastItemLoadedTick != Long.MAX_VALUE && tickCount >= lastItemLoadedTick + TIMEOUT_TICKS) {
			if (hasReceivedServerData) {
				maxPageLoaded = Math.max(maxPageLoaded, currentPage);
				if (!hasNextPage) {
					initialLoadFinished = true;
				}
			}
			requestedPage = -1;
			loadedItemsOnPage = 0;
			nextRequestTick = tickCount;
			lastItemLoadedTick = Long.MAX_VALUE;
		}
		if (lastClickTick != Long.MAX_VALUE && tickCount >= lastClickTick + TIMEOUT_TICKS) {
			inFlightClickAbsSlot = -1;
			lastClickTick = Long.MAX_VALUE;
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
				return false;
			}
			int targetPage = pageOfAbsoluteSlot(target.absSlot());
			if (currentPage == targetPage) {
				if (requestedPage == -1) {
					pendingManageKey = null;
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
				initialLoadFinished = true;
				return;
			}
			currentPage++;
			loadedItemsOnPage = 0;
			lastItemLoadedTick = currentTick;
			clicker.clickSlot(SLOT_NEXT_PAGE);
			return;
		}
		if (!hasPrevPage && currentPage == 0) {
			requestedPage = -1;
			return;
		}
		currentPage--;
		loadedItemsOnPage = 0;
		lastItemLoadedTick = currentTick;
		clicker.clickSlot(SLOT_PREV_PAGE);
	}

	public static ManagedTerritory parseItemStack(int absSlot, ItemStack stack) {
		String hoverName = stack.getHoverName().getString();
		List<String> loreLines = new ArrayList<>();
		ItemLore itemLore = stack.get(DataComponents.LORE);
		if (itemLore != null) {
			for (Component c : itemLore.lines()) {
				loreLines.add(c.getString());
			}
		} else {
			loreLines.addAll(TerritoryContainerScanner.getLoreLines(stack));
		}
		boolean selected = TerritoryContainerScanner.isTerritorySelected(stack);
		return parseTerritoryItem(absSlot, hoverName, loreLines, selected, stack);
	}

	/** Parse one server territory item from its hover name and lore lines (testable off-client). */
	public static ManagedTerritory parseTerritoryItem(int absSlot, String hoverName, List<String> rawLoreLines, boolean selectedByItem, ItemStack stack) {
		if (hoverName == null || hoverName.isBlank()) {
			return null;
		}
		String cleanTitle = NAME_PREFIX_ALERT_PATTERN.matcher(stripFormatting(hoverName).trim()).replaceFirst("").trim();
		boolean hq = cleanTitle.endsWith("(HQ)");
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
		boolean selected = selectedByItem;

		for (String rawLine : rawLoreLines != null ? rawLoreLines : List.<String>of()) {
			String line = stripFormatting(rawLine).trim();
			strippedLore.add(line);
			if (line.isEmpty()) {
				continue;
			}
			if (line.contains("Click to Unselect") || line.contains("Click to unselect")) {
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
			Matcher um = UPGRADE_LINE_PATTERN.matcher(line);
			if (um.matches()) {
				String upName = um.group(1).trim();
				int lv = parseIntSafe(um.group(2), 0);
				String canonical = TerritoryContainerScanner.canonicalUpgradeName(upName);
				upgrades.put(canonical != null ? canonical : upName, lv);
				continue;
			}
			Matcher am = ALERT_LINE_PATTERN.matcher(line);
			if (am.matches()) {
				alerts.add(am.group(1).trim());
			}
		}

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
		TerritoryLoadout loadout = new TerritoryLoadout(dmg, atk, hp, def, bonuses);
		String defenceTier = explicitDefence != null ? explicitDefence : estimateDefenceTier(upgrades, alerts);
		return new ManagedTerritory(absSlot, name, normalizeKey(name), hq, selected, defenceTier, treasuryPct, Collections.unmodifiableMap(generators), Collections.unmodifiableMap(storage), Collections.unmodifiableMap(upgrades), Collections.unmodifiableList(alerts), Collections.unmodifiableList(strippedLore), loadout, stack);
	}

	private static String estimateDefenceTier(Map<String, Integer> upgrades, List<String> alerts) {
		int score = upgrades.getOrDefault("Damage", 0) + upgrades.getOrDefault("Attack", 0) + upgrades.getOrDefault("Health", 0) + upgrades.getOrDefault("Defence", 0);
		score += upgrades.getOrDefault("Tower Aura", 0) * 2;
		score += upgrades.getOrDefault("Tower Volley", 0) * 2;
		score += upgrades.getOrDefault("Tower Multi-Attacks", 0) * 5;
		score += upgrades.getOrDefault("Stronger Minions", 0);
		if (score >= 40) {
			return "VERY_HIGH";
		}
		if (score >= 28) {
			return "HIGH";
		}
		if (score >= 16) {
			return "MEDIUM";
		}
		if (score >= 6 || !upgrades.isEmpty() || alerts.stream().noneMatch(a -> a.toLowerCase(Locale.ROOT).contains("low"))) {
			return score >= 6 ? "LOW" : "VERY_LOW";
		}
		return "VERY_LOW";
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

	/** BFS from HQ over the trade-route graph constrained to managed territories. */
	public static Map<String, ConnectionType> computeConnections(Collection<ManagedTerritory> managed, TerritoryMapSnapshot snapshot) {
		if (managed == null || managed.isEmpty()) {
			return Map.of();
		}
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
		return computeConnections(managed, adj);
	}

	static Map<String, ConnectionType> computeConnections(Collection<ManagedTerritory> managed, Map<String, Set<String>> tradeAdj) {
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
			for (ManagedTerritory t : managed) {
				result.put(t.canonicalKey(), ConnectionType.CONNECTED);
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

	public static List<BonusHighlight> bonusHighlights(ManagedTerritory t) {
		if (t == null || t.upgrades().isEmpty()) {
			return List.of();
		}
		List<BonusHighlight> list = new ArrayList<>();
		for (BonusHighlight bh : BonusHighlight.values()) {
			if (t.upgrades().getOrDefault(bh.canonicalUpgrade(), 0) > 0) {
				list.add(bh);
			}
		}
		return list;
	}

	public int borderColor(ManagedTerritory t, ConnectionType conn) {
		if (selectionMode) {
			if (isPendingToggle(t.name())) {
				return COLOR_PENDING;
			}
			if (t.selected()) {
				return COLOR_SELECTED;
			}
		}
		return (conn != null ? conn : ConnectionType.CONNECTED).rgb();
	}

	/** Vivid, mode-aware border colors for a territory rectangle (1+ entries for dual/multi borders). */
	public static List<Integer> modeBorderColors(ManagedTerritory t, InfoMode mode, ConnectionType conn, boolean selectionMode, boolean pendingToggle) {
		if (selectionMode) {
			if (pendingToggle) {
				return List.of(0xFFFFE044);
			}
			if (t.selected()) {
				return List.of(0xFF3CFF5A);
			}
		}
		if (conn == ConnectionType.DISCONNECTED) {
			return List.of(0xFFFF2A2A);
		}
		if (t.hq() || conn == ConnectionType.HEADQUARTERS) {
			return List.of(0xFFFFAA00);
		}
		return switch (mode) {
			case DEFENSE -> {
				int tierColor = vividTierColor(t.defenceTier());
				if (t.upgrades().getOrDefault("Tower Multi-Attacks", 0) > 0) {
					yield List.of(tierColor, 0xFF00F0FF);
				}
				yield List.of(tierColor);
			}
			case PRODUCTION -> {
				List<Integer> colors = new ArrayList<>();
				for (ResourceType rt : ResourceType.values()) {
					if (rt != ResourceType.EMERALD && t.generators().getOrDefault(rt, 0) > 0) {
						colors.add(vividResourceColor(rt));
					}
				}
				if (colors.isEmpty()) {
					colors.add(0xFF3CFF8F);
				}
				yield colors;
			}
			case TREASURY -> {
				String tresTier = t.treasuryBonusPct() >= 0f ? treasuryTier(t.treasuryBonusPct()) : "VERY_LOW";
				yield List.of("VERY_HIGH".equals(tresTier) ? 0xFF00F5FF : vividTierColor(tresTier));
			}
			case SEEKING -> {
				List<BonusHighlight> bonuses = bonusHighlights(t);
				if (bonuses.isEmpty()) {
					yield List.of(0xFF8C948E);
				}
				List<Integer> colors = new ArrayList<>(bonuses.size());
				for (BonusHighlight bh : bonuses) {
					colors.add(bh.rgb());
				}
				yield colors;
			}
		};
	}

	private static int vividTierColor(String tier) {
		if (tier == null) {
			return 0xFF4CFF6A;
		}
		return switch (tier) {
			case "VERY_LOW" -> 0xFF4CFF6A;
			case "LOW" -> 0xFFB8FF4D;
			case "MEDIUM" -> 0xFFFFDD33;
			case "HIGH" -> 0xFFFF7A29;
			case "VERY_HIGH" -> 0xFFFF3B3B;
			default -> 0xFFE5E7EB;
		};
	}

	private static int vividResourceColor(ResourceType rt) {
		return switch (rt) {
			case EMERALD -> 0xFF3CFF8F;
			case ORE -> 0xFFFF9EB5;
			case WOOD -> 0xFFE89848;
			case FISH -> 0xFF4CC9FF;
			case CROP -> 0xFFFFDF4D;
		};
	}

	/** Compact abbreviation matching Wynntils' map labels ("Ragni Outskirts" -> "RO", "Detlas" -> "Det"). */
	public static String abbreviateName(String name) {
		if (name == null || name.isBlank()) {
			return "";
		}
		String[] parts = name.trim().split("\\s+");
		if (parts.length <= 1) {
			return name.length() <= 3 ? name : name.substring(0, 3);
		}
		StringBuilder sb = new StringBuilder(parts.length);
		for (String part : parts) {
			if (!part.isEmpty()) {
				sb.append(part.charAt(0));
			}
		}
		return sb.toString();
	}

	public ManagedTerritory hqTerritory() {
		for (ManagedTerritory t : byKey.values()) {
			if (t.hq()) {
				return t;
			}
		}
		return null;
	}

	public int alertTerritoryCount() {
		int count = 0;
		for (ManagedTerritory t : byKey.values()) {
			if (!t.alerts().isEmpty()) {
				count++;
			}
		}
		return count;
	}

	public int disconnectedCount(Map<String, ConnectionType> conns) {
		int count = 0;
		for (ManagedTerritory t : byKey.values()) {
			if (conns.get(t.canonicalKey()) == ConnectionType.DISCONNECTED) {
				count++;
			}
		}
		return count;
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

	public long overallProduction(ResourceType type) {
		long sum = 0L;
		for (ManagedTerritory t : byKey.values()) {
			sum += t.generators().getOrDefault(type, 0);
		}
		return sum;
	}

	public long overallUsage(ResourceType type) {
		long sum = 0L;
		for (ManagedTerritory t : byKey.values()) {
			sum += territoryUsage(t, type);
		}
		return sum;
	}

	public long[] overallStorage(ResourceType type) {
		long cur = 0L;
		long max = 0L;
		for (ManagedTerritory t : byKey.values()) {
			int[] s = t.storage().get(type);
			if (s != null) {
				cur += s[0];
				max += s[1];
			}
		}
		return new long[]{cur, max};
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
		String stripped = stripFormatting(name).trim();
		if (stripped.endsWith("(HQ)")) {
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
