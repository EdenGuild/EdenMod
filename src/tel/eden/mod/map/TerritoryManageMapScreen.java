package tel.eden.mod.map;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.LerpingBossEvent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;
import tel.eden.mod.EdenModClient;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.gui.EdenBackdrop;
import tel.eden.mod.gui.TerritoryMenuPanel;
import tel.eden.mod.gui.TerritoryUpgradeGuideOverlay;
import tel.eden.mod.map.TerritoryManagementSession.ApplyState;
import tel.eden.mod.map.TerritoryManagementSession.ConnectionType;
import tel.eden.mod.map.TerritoryManagementSession.InfoMode;
import tel.eden.mod.map.TerritoryManagementSession.ManagedTerritory;
import tel.eden.mod.map.TerritoryMapData.MapTerritory;
import tel.eden.mod.map.TerritoryMapData.ResourceType;
import tel.eden.mod.map.TerritoryMapData.TerritoryMapSnapshot;
import tel.eden.mod.mixin.BossHealthOverlayAccessor;
import tel.eden.mod.war.AttackTimerMenu;
import tel.eden.mod.war.AttackTimerMenu.ActiveAttack;
import tel.eden.mod.war.WarDPS;
import tel.eden.mod.war.eco.TerritoryContainerScanner;
import tel.eden.mod.war.eco.TerritoryGuideController;
import tel.eden.mod.war.eco.TerritoryGuideController.ActionType;
import tel.eden.mod.war.eco.TerritoryGuideController.GuideStep;
import tel.eden.mod.war.eco.TerritoryPreset;

/**
 * Custom guild territory management map screen mirroring Wynntils' scheme, HQ startup,
 * lore parser, colors, and in-menu Manage fallback on top of Eden Map.
 */
public final class TerritoryManageMapScreen extends Screen implements EdenBackdrop {
	private static final String WYNNTILS_SCREEN_CLASS = "com.wynntils.screens.territorymanagement.TerritoryManagementScreen";
	private static final long SHIFT_BYPASS_WINDOW_MS = 1_500L;
	private static final long COMMAND_FALLBACK_DELAY_TICKS = 12L;
	private static final long BACK_REDIRECT_TIMEOUT_MS = 4_000L;
	private static final long SESSION_NULL_GRACE_MS = 2_500L;
	private static final long EXT_MANAGE_DELAY_MS = 750L;
	private static final long EXT_MANAGE_TIMEOUT_MS = 6_000L;
	private static final int COMPASS_INVENTORY_SLOT = 43;
	private static final int GUILD_MANAGEMENT_SLOT = 26;
	private static final int TERRITORY_MANAGEMENT_SLOT = 14;

	// Wynntils AbstractMapScreen bounds & zoom constants
	private static final int WYNNTILS_MIN_X = -2400;
	private static final int WYNNTILS_MAX_X = 1650;
	private static final int WYNNTILS_MIN_Z = -6600;
	private static final int WYNNTILS_MAX_Z = -150;
	private static final float WYNNTILS_WORLD_CENTER_X = -360f;
	private static final float WYNNTILS_WORLD_CENTER_Z = -3000f;
	private static final float WYNNTILS_DEFAULT_ZOOM_LEVEL = 60f;
	private static final float WYNNTILS_WORLD_ZOOM_LEVEL = 20f;
	private static final float START_ZOOM_DIVISOR = 3.0f;

	@FunctionalInterface
	private interface ClickHandler {
		void onClick(int button, boolean shift, boolean ctrl);
	}

	private record ClickRect(int x1, int y1, int x2, int y2, boolean anyButton, ClickHandler handler) {
		ClickRect(int x1, int y1, int x2, int y2, Runnable action) {
			this(x1, y1, x2, y2, false, (b, s, c) -> action.run());
		}

		boolean contains(double x, double y) {
			return x >= x1 && x <= x2 && y >= y1 && y <= y2;
		}
	}

	private record RenderPair(ManagedTerritory managed, MapTerritory poly) {
	}

	private record ManagedEdge(MapTerritory a, MapTerritory b) {
	}

	private record ToolbarTip(int x, int y, String label, String hotkey) {
	}

	private static InfoMode infoMode = InfoMode.DEFENSE;
	private static boolean showOutputPanel = true;
	private static boolean outputCollapsed = false;
	private static boolean predictedOutputCollapsed = false;
	private static boolean presetBarCollapsed = false;
	private static boolean showAttacks = true;
	private static long lastShiftClickMs = 0L;
	private static boolean shiftBypassSessionActive = false;
	private static long shiftBypassClosedAtMs = 0L;
	private static boolean customScreenSessionActive = false;
	private static long sessionClosedAtMs = 0L;
	private static long backRedirectDeadlineMs = 0L;
	private static int backRedirectLastContainerId = -1;
	private static String lastKnownHqKey = null;
	private static String lastKnownGuildPrefix = null;

	// Pending fallback when opening a territory's Manage menu from TerritoryMapScreen
	private static String pendingExtTarget = null;
	private static long pendingExtTriggerAtMs = 0L;
	private static long pendingExtDeadlineMs = 0L;
	private static boolean pendingExtSentMenuOpen = false;
	private static boolean pendingExtClickedGuildSlot = false;
	private static boolean pendingExtClickedTerrSlot = false;
	private static boolean returnToTerritoryMapActive = false;
	private static long returnToTerritoryMapClosedAtMs = 0L;
	private static long returnToTerritoryMapBackDeadlineMs = 0L;

	public static void noteShiftClick() {
		lastShiftClickMs = System.currentTimeMillis();
	}

	public static String lastKnownGuildPrefix() {
		return lastKnownGuildPrefix;
	}

	public static void resetSavedState() {
		infoMode = InfoMode.DEFENSE;
		showOutputPanel = true;
		outputCollapsed = false;
		predictedOutputCollapsed = false;
		showAttacks = true;
		lastShiftClickMs = 0L;
		lastKnownHqKey = null;
		lastKnownGuildPrefix = null;
		TerritoryManagementSession.clearRecentUpgradeChanges();
		clearShiftBypassState();
		clearBackRedirectState();
		clearExternalManageFallback();
		clearReturnToTerritoryMapState();
	}

	private static void clearReturnToTerritoryMapState() {
		returnToTerritoryMapActive = false;
		returnToTerritoryMapClosedAtMs = 0L;
		returnToTerritoryMapBackDeadlineMs = 0L;
	}

	private static void clearShiftBypassState() {
		shiftBypassSessionActive = false;
		shiftBypassClosedAtMs = 0L;
	}

	private static void clearBackRedirectState() {
		customScreenSessionActive = false;
		sessionClosedAtMs = 0L;
		backRedirectDeadlineMs = 0L;
		backRedirectLastContainerId = -1;
	}

	static boolean isBackSlotName(String clean) {
		if (clean == null || clean.isBlank()) {
			return false;
		}
		String lower = clean.trim().toLowerCase(Locale.ROOT);
		return lower.equals("back") || lower.equals("go back") || lower.startsWith("back ") || lower.startsWith("return");
	}

	/** Track shift-bypass resets on Guild Manage and Back button clicks inside custom-screen submenus. */
	public static void onContainerSlotClicked(AbstractContainerMenu menu, Slot slot, ClickType clickType) {
		Minecraft mc = Minecraft.getInstance();
		if (menu != null && slot != null && TerritoryContainerScanner.isContainerSlot(menu, slot) && slot.index == TERRITORY_MANAGEMENT_SLOT && slotContains(menu, TERRITORY_MANAGEMENT_SLOT, "territories")) {
			String screenTitle = mc != null ? strippedTitleOf(mc.screen) : "";
			if (!TerritoryManagementSession.isManagementTitle(screenTitle)) {
				onManageMenuTerritoryClick(clickType == ClickType.QUICK_MOVE || isShiftKeyDown(mc));
			}
		}
		long now = System.currentTimeMillis();
		if (sessionClosedAtMs > 0L && now - sessionClosedAtMs > SESSION_NULL_GRACE_MS && now > backRedirectDeadlineMs) {
			clearBackRedirectState();
		}
		if (returnToTerritoryMapClosedAtMs > 0L && now - returnToTerritoryMapClosedAtMs > SESSION_NULL_GRACE_MS && now > returnToTerritoryMapBackDeadlineMs) {
			clearReturnToTerritoryMapState();
		}
		if (menu == null || slot == null || !slot.hasItem() || !TerritoryContainerScanner.isContainerSlot(menu, slot)) {
			return;
		}
		// Never boomerang back into Territories when clicking Back inside <Guild>: Manage itself.
		if (slotContains(menu, TERRITORY_MANAGEMENT_SLOT, "territories")) {
			return;
		}
		String clean = TerritoryManagementSession.cleanHoverName(slot.getItem().getHoverName().getString());
		if (isBackSlotName(clean)) {
			if (customScreenSessionActive) {
				backRedirectDeadlineMs = now + BACK_REDIRECT_TIMEOUT_MS;
				backRedirectLastContainerId = -1;
			}
			if (returnToTerritoryMapActive && (pendingExtTarget == null || !pendingExtSentMenuOpen)) {
				returnToTerritoryMapBackDeadlineMs = now + BACK_REDIRECT_TIMEOUT_MS;
			}
		}
	}

	/** Preserve the session across brief null-screen packet transitions while expiring stale sessions. */
	public static void onScreenChanged(Screen incoming) {
		onScreenTransition(incoming instanceof TerritoryManageMapScreen, incoming instanceof AbstractContainerScreen<?>, incoming == null, System.currentTimeMillis());
	}

	static void onScreenTransition(boolean isManageScreen, boolean isContainerScreen, boolean isNullScreen, long now) {
		if (returnToTerritoryMapActive) {
			if (isContainerScreen) {
				if (returnToTerritoryMapClosedAtMs > 0L && now - returnToTerritoryMapClosedAtMs > SESSION_NULL_GRACE_MS) {
					clearReturnToTerritoryMapState();
				} else {
					returnToTerritoryMapClosedAtMs = 0L;
				}
			} else if (isNullScreen) {
				if (returnToTerritoryMapClosedAtMs == 0L) {
					returnToTerritoryMapClosedAtMs = now;
				}
			} else if (isManageScreen) {
				if (pendingExtTarget == null || !pendingExtSentMenuOpen) {
					clearReturnToTerritoryMapState();
				}
				returnToTerritoryMapClosedAtMs = 0L;
			} else if (pendingExtTarget == null) {
				clearReturnToTerritoryMapState();
			}
		}
		if (shiftBypassSessionActive) {
			if (isContainerScreen) {
				if (shiftBypassClosedAtMs > 0L && now - shiftBypassClosedAtMs > SESSION_NULL_GRACE_MS) {
					clearShiftBypassState();
				} else {
					shiftBypassClosedAtMs = 0L;
				}
			} else if (isNullScreen) {
				if (shiftBypassClosedAtMs == 0L) {
					shiftBypassClosedAtMs = now;
				}
			} else {
				clearShiftBypassState();
			}
		}
		if (isManageScreen) {
			if (pendingExtTarget == null) {
				customScreenSessionActive = true;
			}
			sessionClosedAtMs = 0L;
			return;
		}
		if (isContainerScreen) {
			if (sessionClosedAtMs > 0L && now - sessionClosedAtMs > SESSION_NULL_GRACE_MS && now > backRedirectDeadlineMs) {
				clearBackRedirectState();
			} else {
				sessionClosedAtMs = 0L;
			}
			return;
		}
		if (isNullScreen) {
			if (customScreenSessionActive && sessionClosedAtMs == 0L) {
				sessionClosedAtMs = now;
			}
			return;
		}
		if (now > backRedirectDeadlineMs) {
			clearBackRedirectState();
		}
	}

	/** Auto-click Territories (slot 14) on Guild Manage so Back returns to this screen like Wynntils. */
	public static void onBackRedirectContainerContent(Minecraft mc, int containerId, List<ItemStack> items) {
		if ((backRedirectDeadlineMs == 0L && returnToTerritoryMapBackDeadlineMs == 0L) || items == null) {
			return;
		}
		if (TERRITORY_MANAGEMENT_SLOT < items.size() && handleBackRedirectSlot(mc, containerId, TERRITORY_MANAGEMENT_SLOT, items.get(TERRITORY_MANAGEMENT_SLOT))) {
			return;
		}
		if (GUILD_MANAGEMENT_SLOT < items.size()) {
			handleBackRedirectSlot(mc, containerId, GUILD_MANAGEMENT_SLOT, items.get(GUILD_MANAGEMENT_SLOT));
		}
	}

	/** Also handle delayed per-slot container updates so Back redirect works even if SetContent arrives empty. */
	public static void onBackRedirectContainerSlot(Minecraft mc, int containerId, int slot, ItemStack stack) {
		if (slot == TERRITORY_MANAGEMENT_SLOT || slot == GUILD_MANAGEMENT_SLOT) {
			handleBackRedirectSlot(mc, containerId, slot, stack);
		}
	}

	private static boolean handleBackRedirectSlot(Minecraft mc, int containerId, int slot, ItemStack stack) {
		if ((backRedirectDeadlineMs == 0L && returnToTerritoryMapBackDeadlineMs == 0L) || mc == null || mc.player == null || mc.gameMode == null) {
			return false;
		}
		long now = System.currentTimeMillis();
		if (returnToTerritoryMapBackDeadlineMs > 0L) {
			if (now > returnToTerritoryMapBackDeadlineMs) {
				returnToTerritoryMapBackDeadlineMs = 0L;
			} else if ((slot == TERRITORY_MANAGEMENT_SLOT && stackContains(stack, "territories")) || (slot == GUILD_MANAGEMENT_SLOT && stackContains(stack, "guild"))) {
				EdenModClient mod = EdenModClient.instance();
				if (mod != null && !mod.isObserver()) {
					clearReturnToTerritoryMapState();
					clearExternalManageFallback();
					clearBackRedirectState();
					closeServerContainerSilently(mc, containerId);
					mc.setScreen(new TerritoryMapScreen(null, mod));
					return true;
				}
			}
		}
		if (backRedirectDeadlineMs == 0L) {
			return false;
		}
		if (now > backRedirectDeadlineMs) {
			backRedirectDeadlineMs = 0L;
			backRedirectLastContainerId = -1;
			return false;
		}
		if (containerId == backRedirectLastContainerId) {
			return false;
		}
		if (mc.screen instanceof AbstractContainerScreen<?> cs && strippedTitleOf(cs).contains("Loadouts")) {
			return false;
		}
		if (slot == TERRITORY_MANAGEMENT_SLOT && stackContains(stack, "territories")) {
			backRedirectLastContainerId = containerId;
			backRedirectDeadlineMs = 0L;
			mc.gameMode.handleInventoryMouseClick(containerId, TERRITORY_MANAGEMENT_SLOT, 0, ClickType.PICKUP, mc.player);
			return true;
		}
		if (slot == GUILD_MANAGEMENT_SLOT && stackContains(stack, "guild")) {
			backRedirectLastContainerId = containerId;
			mc.gameMode.handleInventoryMouseClick(containerId, GUILD_MANAGEMENT_SLOT, 0, ClickType.PICKUP, mc.player);
			return true;
		}
		return false;
	}

	/** Check whether a guild war tower boss bar is active even if WarDPS HUD is disabled. */
	static boolean isWarActive() {
		if (WarDPS.isInWar()) {
			return true;
		}
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null || mc.gui == null || mc.gui.getBossOverlay() == null) {
				return false;
			}
			Map<?, LerpingBossEvent> events = ((BossHealthOverlayAccessor) mc.gui.getBossOverlay()).edenmod$events();
			if (events == null || events.isEmpty()) {
				return false;
			}
			for (LerpingBossEvent event : events.values()) {
				String clean = ChatFormatting.stripFormatting(event.getName().getString());
				if (clean != null && clean.contains("Tower")) {
					return true;
				}
			}
		} catch (Throwable ignored) {
		}
		return false;
	}

	/** Arm fallback to find & open {@code targetName} via the guild container menu if {@code /gu territory} fails. */
	static void armExternalManageFallback(String targetName, boolean immediate) {
		if (targetName == null || targetName.isBlank()) {
			return;
		}
		clearBackRedirectState();
		long now = System.currentTimeMillis();
		returnToTerritoryMapActive = true;
		returnToTerritoryMapClosedAtMs = 0L;
		returnToTerritoryMapBackDeadlineMs = 0L;
		pendingExtTarget = targetName;
		pendingExtTriggerAtMs = now + (immediate ? 0L : EXT_MANAGE_DELAY_MS);
		pendingExtDeadlineMs = now + EXT_MANAGE_TIMEOUT_MS;
		pendingExtSentMenuOpen = false;
		pendingExtClickedGuildSlot = false;
		pendingExtClickedTerrSlot = false;
	}

	static void clearExternalManageFallback() {
		pendingExtTarget = null;
		pendingExtSentMenuOpen = false;
		pendingExtClickedGuildSlot = false;
		pendingExtClickedTerrSlot = false;
	}

	/** Drive external Manage menu fallback from client ticks while waiting for guild/territory screens. */
	public static void tickExternalManageFallback(Minecraft mc) {
		if (pendingExtTarget == null) {
			return;
		}
		long now = System.currentTimeMillis();
		if (now > pendingExtDeadlineMs || mc == null || mc.player == null || mc.getConnection() == null) {
			clearExternalManageFallback();
			return;
		}
		if (mc.screen instanceof TerritoryManageMapScreen scr) {
			scr.tryConsumeExternalManageTarget(pendingExtTarget);
			return;
		}
		if (mc.screen instanceof AbstractContainerScreen<?> cs) {
			String title = strippedTitleOf(cs);
			if (title.endsWith(": Manage")) {
				if (slotContains(cs.getMenu(), TERRITORY_MANAGEMENT_SLOT, "territories")) {
					if (!pendingExtClickedTerrSlot && mc.gameMode != null) {
						pendingExtClickedTerrSlot = true;
						mc.gameMode.handleInventoryMouseClick(cs.getMenu().containerId, TERRITORY_MANAGEMENT_SLOT, 0, ClickType.PICKUP, mc.player);
					}
				} else {
					// Specific <Territory>: Manage screen opened cleanly.
					clearExternalManageFallback();
				}
			} else if (slotContains(cs.getMenu(), GUILD_MANAGEMENT_SLOT, "guild") && !pendingExtClickedGuildSlot && mc.gameMode != null) {
				pendingExtClickedGuildSlot = true;
				mc.gameMode.handleInventoryMouseClick(cs.getMenu().containerId, GUILD_MANAGEMENT_SLOT, 0, ClickType.PICKUP, mc.player);
			}
			return;
		}
		if (now >= pendingExtTriggerAtMs && !pendingExtSentMenuOpen) {
			pendingExtSentMenuOpen = true;
			if (!isWarActive()) {
				mc.getConnection().sendCommand("guild manage");
			} else if (mc.gameMode != null && mc.player.inventoryMenu != null) {
				mc.gameMode.handleInventoryMouseClick(mc.player.inventoryMenu.containerId, COMPASS_INVENTORY_SLOT, 0, ClickType.PICKUP, mc.player);
			}
		}
	}

	private static String strippedTitleOf(Screen screen) {
		if (screen == null || screen.getTitle() == null) {
			return "";
		}
		String stripped = ChatFormatting.stripFormatting(screen.getTitle().getString());
		return stripped != null ? stripped.trim() : "";
	}

	private static boolean slotContains(AbstractContainerMenu menu, int slot, String needle) {
		return menu != null && itemsContain(menu.getItems(), slot, needle);
	}

	private static boolean itemsContain(List<ItemStack> items, int slot, String needle) {
		return items != null && slot >= 0 && slot < items.size() && stackContains(items.get(slot), needle);
	}

	private static boolean stackContains(ItemStack st, String needle) {
		if (st == null || st.isEmpty()) {
			return false;
		}
		String clean = TerritoryManagementSession.cleanHoverName(st.getHoverName().getString());
		return !clean.isEmpty() && clean.toLowerCase(Locale.ROOT).contains(needle);
	}

	/** Block Wynntils from replacing this screen while EdenMod's toggle is enabled. */
	public static boolean shouldCancelWynntilsScreen(Minecraft mc, Screen incoming) {
		if (incoming == null || mc == null || !(mc.screen instanceof TerritoryManageMapScreen)) {
			return false;
		}
		EdenModClient mod = EdenModClient.instance();
		if (mod == null || mod.isObserver() || mod.config() == null || !mod.config().customTerritoryManagementScreen) {
			return false;
		}
		return WYNNTILS_SCREEN_CLASS.equals(incoming.getClass().getName());
	}

	private static void closeServerContainerSilently(Minecraft mc, int containerId) {
		if (mc == null || mc.player == null) {
			return;
		}
		if (containerId > 0 && mc.getConnection() != null) {
			mc.getConnection().send(new ServerboundContainerClosePacket(containerId));
		}
		mc.player.containerMenu = mc.player.inventoryMenu;
	}

	static boolean shouldReturnToTerritoryMap(long now) {
		if (!returnToTerritoryMapActive) {
			return false;
		}
		if (returnToTerritoryMapClosedAtMs > 0L && now - returnToTerritoryMapClosedAtMs > SESSION_NULL_GRACE_MS) {
			clearReturnToTerritoryMapState();
			return false;
		}
		return pendingExtTarget == null || !pendingExtSentMenuOpen;
	}

	/** Return a replacement management screen when enabled (unless bypassed via Shift). */
	public static Screen interceptScreen(Minecraft mc, Screen incoming) {
		EdenModClient mod = EdenModClient.instance();
		if (mod == null || mod.isObserver() || mod.config() == null) {
			return null;
		}
		if (!(incoming instanceof AbstractContainerScreen<?> cs)) {
			return null;
		}
		Component title = cs.getTitle();
		String raw = title != null ? title.getString() : "";
		if (!TerritoryManagementSession.isManagementTitle(raw)) {
			return null;
		}
		long now = System.currentTimeMillis();
		if (shouldReturnToTerritoryMap(now)) {
			clearReturnToTerritoryMapState();
			clearExternalManageFallback();
			clearBackRedirectState();
			closeServerContainerSilently(mc, cs.getMenu().containerId);
			return new TerritoryMapScreen(null, mod);
		}
		if (!mod.config().customTerritoryManagementScreen) {
			return null;
		}
		if (shouldBypassManagementScreen(consumeShiftBypass(mc), now)) {
			return null;
		}
		customScreenSessionActive = pendingExtTarget == null;
		sessionClosedAtMs = 0L;
		backRedirectDeadlineMs = 0L;
		backRedirectLastContainerId = -1;
		return new TerritoryManageMapScreen(cs.getMenu(), title, mod);
	}

	static boolean shouldBypassManagementScreen(boolean shiftBypassTriggered, long now) {
		if (shiftBypassSessionActive) {
			if (shiftBypassClosedAtMs > 0L && now - shiftBypassClosedAtMs > SESSION_NULL_GRACE_MS) {
				clearShiftBypassState();
			} else {
				return true;
			}
		}
		if (shiftBypassTriggered) {
			shiftBypassSessionActive = true;
			shiftBypassClosedAtMs = 0L;
			clearBackRedirectState();
			return true;
		}
		return false;
	}

	static boolean isBackRedirectArmedForTesting() {
		return customScreenSessionActive || backRedirectDeadlineMs > 0L;
	}

	static boolean isShiftBypassActiveForTesting() {
		return shiftBypassSessionActive;
	}

	static boolean isReturnToTerritoryMapActiveForTesting() {
		return returnToTerritoryMapActive;
	}

	static void onManageMenuTerritoryClick(boolean shiftClick) {
		clearReturnToTerritoryMapState();
		if (!shiftClick) {
			clearShiftBypassState();
			lastShiftClickMs = 0L;
		}
	}

	private static boolean isShiftKeyDown(Minecraft mc) {
		Window win = mc != null ? mc.getWindow() : null;
		return win != null && (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT_SHIFT) || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_RIGHT_SHIFT));
	}

	private static boolean consumeShiftBypass(Minecraft mc) {
		boolean shiftedClick = System.currentTimeMillis() - lastShiftClickMs <= SHIFT_BYPASS_WINDOW_MS;
		lastShiftClickMs = 0L;
		return shiftedClick || isShiftKeyDown(mc);
	}

	private final AbstractContainerMenu menu;
	private final String strippedTitle;
	private final EdenModClient mod;
	private final TerritoryManagementSession session;

	private TerritoryMapSnapshot snapshot;
	private final Map<String, MapTerritory> polyByKey = new HashMap<>();

	// Event-driven render caches (rebuilt only when session dataVersion, snapshot, or guide state changes)
	private int cachedDataVersion = -1;
	private TerritoryMapSnapshot cachedRenderSnapshot = null;
	private boolean cachedInitialLoadFinished = false;
	private List<RenderPair> cachedPairs = List.of();
	private List<ManagedEdge> cachedEdges = List.of();
	private Map<String, ConnectionType> cachedConnections = Map.of();
	private Map<String, Integer> cachedHqDistances = Map.of();
	private Map<String, Integer> cachedUnconstrainedHqDistances = Map.of();
	private Map<String, ActiveAttack> attacksByKey = Map.of();
	private final long[] cachedPredictedProd = new long[ResourceType.values().length];

	private int cachedGuideVersion = -1;
	private TerritoryPreset cachedGuidePreset = null;
	private GuideStep cachedGuideStep = GuideStep.NONE;
	private Set<String> cachedGuideTargetKeys = Set.of();

	private float camX;
	private float camZ;
	private float camScale = 0.5f;
	private boolean fitted = false;
	private boolean centeredOnHq = false;
	private boolean userMovedCamera = false;

	private boolean flying = false;
	private float flyFromCx;
	private float flyFromCz;
	private float flyFromScale;
	private float flyToCx;
	private float flyToCz;
	private float flyToScale;
	private long flyStartNs;
	private long flyDurationNs;

	private boolean showRoutes = true;
	private boolean filterAlertsOnly = false;
	private boolean appliedConfirmed = false;
	private long tickCounter = 0L;
	private String hoveredKey = null;
	private ToolbarTip hoveredToolbarTip = null;
	private String pendingCommandFallbackName = null;
	private long pendingCommandFallbackTick = Long.MAX_VALUE;

	private EditBox searchBox;
	private final List<ClickRect> uiClickTargets = new ArrayList<>();
	private int outLeft;
	private int outTop;
	private int outRight;
	private int outBottom;
	private int toolbarLeftX;
	private int toolbarTopY;
	private int toolbarW;
	private int toolbarBottomY;
	private int presetBarX;
	private int presetBarY;
	private int presetBarW;
	private int presetBarH;
	private int panelsTopY;
	private int actionBtnX = -1;
	private int actionBtnY = -1;
	private int actionBtnW = 0;
	private int actionBtnH = 0;

	private boolean draggingMap = false;
	private boolean dragMoved = false;
	private double pressX;
	private double pressY;
	private double lastDragX;
	private double lastDragY;

	public TerritoryManageMapScreen(AbstractContainerMenu menu, Component title, EdenModClient mod) {
		super(title != null ? title : Component.literal("Territories"));
		this.menu = menu;
		String raw = title != null ? title.getString() : "";
		String stripped = ChatFormatting.stripFormatting(raw);
		this.strippedTitle = stripped != null ? stripped.trim() : raw;
		this.mod = mod;
		this.session = new TerritoryManagementSession(this.strippedTitle);
		if (menu != null && hasAnyContainerItem(menu.getItems())) {
			this.session.onContainerContent(menu.getItems());
		}
		if (TerritoryMapService.snapshot() == null) {
			TerritoryMapService.requestRefresh(false);
		}
	}

	private static boolean hasAnyContainerItem(List<ItemStack> items) {
		if (items == null) {
			return false;
		}
		int limit = Math.min(TerritoryManagementSession.CONTAINER_SLOTS, items.size());
		for (int i = 0; i < limit; i++) {
			ItemStack st = items.get(i);
			if (st != null && !st.isEmpty()) {
				return true;
			}
		}
		return false;
	}

	public void onContainerContent(int containerId, List<ItemStack> items) {
		if (menu == null || containerId != menu.containerId) {
			return;
		}
		session.onContainerContent(items);
		tryInitialCamera();
	}

	public void onContainerSlot(int containerId, int slot, ItemStack stack) {
		if (menu == null || containerId != menu.containerId) {
			return;
		}
		session.onContainerSlot(slot, stack);
		// No cache rebuild here: a page arrives as dozens of slot packets, and render() rebuilds once.
		tryInitialCamera();
	}

	private void tryConsumeExternalManageTarget(String target) {
		if (session.byKey(target) != null) {
			clearExternalManageFallback();
			clearBackRedirectState();
			session.requestTerritoryClick(target, this::clickSlot);
		} else if (session.isInitialLoadFinished()) {
			clearExternalManageFallback();
		}
	}

	@Override
	protected void init() {
		super.init();
		TerritoryMapTexture.getOrRequest();
		TerritoryMapScreen.syncMovementKeyHolds();
		syncSnapshot();
		refreshAttacks();

		if (this.searchBox == null) {
			this.searchBox = new EditBox(this.font, mapLeft() + 10, mapTop() + 10, 120, 14, Component.literal("Search territories"));
			this.searchBox.setBordered(false);
			this.searchBox.setMaxLength(48);
			this.searchBox.setHint(Component.literal("Filter territory...").withStyle(ChatFormatting.DARK_GRAY));
		}
		this.addWidget(this.searchBox);
		ensureRenderCache();
		tryInitialCamera();
	}

	@Override
	public void tick() {
		super.tick();
		tickCounter++;
		syncSnapshot();
		refreshAttacks();
		session.tick(tickCounter, this::clickSlot);
		ensureRenderCache();
		tryInitialCamera();
		refreshGuideStep();

		if (pendingCommandFallbackName != null && tickCounter >= pendingCommandFallbackTick) {
			String fallback = pendingCommandFallbackName;
			pendingCommandFallbackName = null;
			pendingCommandFallbackTick = Long.MAX_VALUE;
			session.requestTerritoryClick(fallback, this::clickSlot);
		}
		if (pendingExtTarget != null) {
			tryConsumeExternalManageTarget(pendingExtTarget);
		}

		if (searchBox != null && searchBox.isFocused()) {
			TerritoryMapScreen.releaseMovementKeys();
		} else {
			TerritoryMapScreen.syncMovementKeyHolds();
		}
		TerritoryMapService.noteMapUsed();
	}

	private void refreshAttacks() {
		boolean includeWarBoard = mod != null && mod.isFullMember();
		List<ActiveAttack> list = AttackTimerMenu.activeAttackOverlays(includeWarBoard);
		if (list.isEmpty()) {
			attacksByKey = Map.of();
			return;
		}
		Map<String, ActiveAttack> map = new HashMap<>(list.size() * 2);
		for (ActiveAttack atk : list) {
			map.put(TerritoryManagementSession.normalizeKey(atk.territory()), atk);
		}
		attacksByKey = Map.copyOf(map);
	}

	private MapTerritory findAttackPoly(ActiveAttack atk) {
		return atk != null ? findPolyByName(atk.territory()) : null;
	}

	private MapTerritory findPolyByName(String name) {
		if (name == null || name.isBlank()) {
			return null;
		}
		String norm = TerritoryManagementSession.normalizeKey(name);
		MapTerritory direct = polyByKey.get(norm);
		if (direct != null) {
			return direct;
		}
		return polyByKey.get(name.trim().toLowerCase(Locale.ROOT));
	}

	private void syncSnapshot() {
		TerritoryMapSnapshot latest = TerritoryMapService.snapshot();
		if (latest != null && latest != snapshot) {
			snapshot = latest;
			polyByKey.clear();
			for (MapTerritory t : latest.territories()) {
				polyByKey.put(TerritoryManagementSession.normalizeKey(t.name()), t);
				polyByKey.put(t.name().trim().toLowerCase(Locale.ROOT), t);
			}
		}
	}

	private MapTerritory findPoly(ManagedTerritory mt) {
		if (mt == null) {
			return null;
		}
		MapTerritory poly = polyByKey.get(mt.canonicalKey());
		if (poly != null) {
			return poly;
		}
		return polyByKey.get(mt.name().trim().toLowerCase(Locale.ROOT));
	}

	private void ensureRenderCache() {
		int ver = session.dataVersion();
		boolean finished = session.isInitialLoadFinished();
		if (ver == cachedDataVersion && snapshot == cachedRenderSnapshot && finished == cachedInitialLoadFinished) {
			return;
		}
		cachedDataVersion = ver;
		cachedRenderSnapshot = snapshot;
		cachedInitialLoadFinished = finished;

		List<RenderPair> pairs = new ArrayList<>(session.territories().size());
		Map<String, RenderPair> pairByKey = new HashMap<>(session.territories().size() * 2);
		for (ManagedTerritory mt : session.territories()) {
			MapTerritory poly = findPoly(mt);
			if (poly != null) {
				RenderPair p = new RenderPair(mt, poly);
				pairs.add(p);
				pairByKey.put(mt.canonicalKey(), p);
			}
		}
		cachedPairs = List.copyOf(pairs);
		String fallbackPrefix = null;
		String hqPrefix = null;
		for (RenderPair p : pairs) {
			if (p.poly().guild() != null && p.poly().guild().prefix() != null && !p.poly().guild().prefix().isBlank()) {
				String prefix = p.poly().guild().prefix();
				if (fallbackPrefix == null) {
					fallbackPrefix = prefix;
				}
				if (p.managed().hq()) {
					hqPrefix = prefix;
					break;
				}
			}
		}
		if (hqPrefix != null || fallbackPrefix != null) {
			lastKnownGuildPrefix = hqPrefix != null ? hqPrefix : fallbackPrefix;
		}

		List<ManagedEdge> edges = new ArrayList<>();
		for (RenderPair p : pairs) {
			String keyA = p.managed().canonicalKey();
			for (String linkName : p.poly().links()) {
				String keyB = TerritoryManagementSession.normalizeKey(linkName);
				if (keyA.compareTo(keyB) >= 0) {
					continue;
				}
				RenderPair other = pairByKey.get(keyB);
				if (other != null) {
					edges.add(new ManagedEdge(p.poly(), other.poly()));
				}
			}
		}
		cachedEdges = List.copyOf(edges);
		cachedConnections = TerritoryManagementSession.computeConnections(session.territories(), snapshot, finished);
		cachedHqDistances = TerritoryManagementSession.computeHqDistances(session.territories(), snapshot);
		cachedUnconstrainedHqDistances = TerritoryManagementSession.computeUnconstrainedHqDistances(session.territories(), snapshot);
		for (int i = 0; i < cachedPredictedProd.length; i++) {
			cachedPredictedProd[i] = 0L;
		}
		for (ManagedTerritory mt : session.territories()) {
			MapTerritory poly = findPoly(mt);
			for (ResourceType rt : ResourceType.values()) {
				cachedPredictedProd[rt.ordinal()] += TerritoryManagementSession.predictedTerritoryProduction(mt, poly, rt);
			}
		}
	}

	private void refreshGuideStep() {
		if (!arePresetsActive()) {
			cachedGuideStep = GuideStep.NONE;
			cachedGuideTargetKeys = Set.of();
			return;
		}
		int ver = session.dataVersion();
		TerritoryPreset preset = TerritoryGuideController.activePreset();
		if (ver == cachedGuideVersion && preset == cachedGuidePreset) {
			return;
		}
		cachedGuideVersion = ver;
		cachedGuidePreset = preset;
		cachedGuideStep = TerritoryGuideController.evaluate(session.currentLoadouts(), session.liveSelectedNames(), strippedTitle, session.isSelectionMode());
		List<String> targets = (cachedGuideStep.action() == ActionType.SELECT_TERRITORIES || cachedGuideStep.action() == ActionType.OPEN_TERRITORY) ? cachedGuideStep.targetTerritories() : List.of();
		if (targets.isEmpty()) {
			cachedGuideTargetKeys = Set.of();
		} else {
			Set<String> keys = new HashSet<>(targets.size() * 2);
			for (String t : targets) {
				keys.add(TerritoryManagementSession.normalizeKey(t));
			}
			cachedGuideTargetKeys = Set.copyOf(keys);
		}
	}

	private static float defaultHqScale(Minecraft mc) {
		double guiScale = (mc != null && mc.getWindow() != null) ? mc.getWindow().getGuiScale() : 2.0;
		return TerritoryMapScreen.clamp(TerritoryManagementSession.wynntilsZoomScale(WYNNTILS_DEFAULT_ZOOM_LEVEL, guiScale) / START_ZOOM_DIVISOR, TerritoryMapScreen.MIN_SCALE, TerritoryMapScreen.MAX_SCALE);
	}

	/** Center fresh opens on Guild HQ (3x zoomed out from Wynntils default) without remembering prior cameras. */
	private void tryInitialCamera() {
		if (this.width <= 0 || this.height <= 0 || userMovedCamera || centeredOnHq) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (polyByKey.isEmpty()) {
			if (!fitted) {
				setFallbackStartCamera(mc);
				fitted = true;
			}
			return;
		}
		float hqScale = defaultHqScale(mc);
		ManagedTerritory liveHq = session.hqTerritory();
		MapTerritory hqPoly = findPoly(liveHq);
		if (hqPoly != null) {
			lastKnownHqKey = liveHq.canonicalKey();
			setCenter(hqPoly.centerX(), hqPoly.centerZ(), hqScale);
			fitted = true;
			centeredOnHq = true;
			return;
		}
		MapTerritory cachedHq = lastKnownHqKey != null ? polyByKey.get(lastKnownHqKey) : null;
		if (cachedHq != null) {
			setCenter(cachedHq.centerX(), cachedHq.centerZ(), hqScale);
			fitted = true;
			if (session.isInitialLoadFinished()) {
				centeredOnHq = true;
			}
			return;
		}
		if (session.isInitialLoadFinished()) {
			if (!fitted) {
				setFallbackStartCamera(mc);
			}
			centeredOnHq = true;
			fitted = true;
			return;
		}
		if (!fitted) {
			setFallbackStartCamera(mc);
			fitted = true;
		}
	}

	private void setFallbackStartCamera(Minecraft mc) {
		double guiScale = (mc != null && mc.getWindow() != null) ? mc.getWindow().getGuiScale() : 2.0;
		if (mc != null && mc.player != null) {
			int px = (int) Math.floor(mc.player.getX());
			int pz = (int) Math.floor(mc.player.getZ());
			if (px >= WYNNTILS_MIN_X && px <= WYNNTILS_MAX_X && pz >= WYNNTILS_MIN_Z && pz <= WYNNTILS_MAX_Z) {
				setCenter((float) mc.player.getX(), (float) mc.player.getZ(), defaultHqScale(mc));
				return;
			}
		}
		float worldScale = TerritoryMapScreen.clamp(TerritoryManagementSession.wynntilsZoomScale(WYNNTILS_WORLD_ZOOM_LEVEL, guiScale), TerritoryMapScreen.MIN_SCALE, TerritoryMapScreen.MAX_SCALE);
		setCenter(WYNNTILS_WORLD_CENTER_X, WYNNTILS_WORLD_CENTER_Z, worldScale);
	}

	private void centerOnHq(boolean animate) {
		MapTerritory hqPoly = findPoly(session.hqTerritory());
		if (hqPoly != null) {
			flyTo(hqPoly.centerX(), hqPoly.centerZ(), defaultHqScale(Minecraft.getInstance()), animate, 320L);
			centeredOnHq = true;
			fitted = true;
		} else {
			fitGuildTerritories(animate);
		}
	}

	private void fitGuildTerritories(boolean animate) {
		int minX = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (RenderPair p : cachedPairs) {
			MapTerritory poly = p.poly();
			minX = Math.min(minX, poly.minX());
			minZ = Math.min(minZ, poly.minZ());
			maxX = Math.max(maxX, poly.maxX());
			maxZ = Math.max(maxZ, poly.maxZ());
		}
		if (minX > maxX) {
			flyToRect(TerritoryMapData.MAP_X, TerritoryMapData.MAP_Z, TerritoryMapData.MAP_X + TerritoryMapData.MAP_W, TerritoryMapData.MAP_Z + TerritoryMapData.MAP_H, TerritoryMapScreen.MAX_SCALE, animate);
			return;
		}
		float fitScale = TerritoryMapScreen.clamp(Math.min((mapWidth() - 96f) / Math.max(1, maxX - minX), (mapHeight() - 96f) / Math.max(1, maxZ - minZ)), TerritoryMapScreen.MIN_SCALE, TerritoryMapScreen.MAX_SCALE);
		flyTo((minX + maxX) / 2f, (minZ + maxZ) / 2f, fitScale, animate, 380L);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		// Leave gameplay visible around the framed map border.
	}

	private int frameLeft() {
		return Math.min(TerritoryMapScreen.MAP_MARGIN, Math.max(0, (this.width - 80) / 2));
	}

	private int frameTop() {
		return Math.min(TerritoryMapScreen.MAP_MARGIN, Math.max(0, (this.height - 80) / 2));
	}

	private int frameRight() {
		return this.width - frameLeft();
	}

	private int frameBottom() {
		return this.height - frameTop();
	}

	private int mapLeft() {
		return frameLeft() + TerritoryMapScreen.FRAME_THICKNESS;
	}

	private int mapTop() {
		return frameTop() + TerritoryMapScreen.FRAME_THICKNESS;
	}

	private int mapRight() {
		return frameRight() - TerritoryMapScreen.FRAME_THICKNESS;
	}

	private int mapBottom() {
		return frameBottom() - TerritoryMapScreen.FRAME_THICKNESS;
	}

	private int mapWidth() {
		return Math.max(1, mapRight() - mapLeft());
	}

	private int mapHeight() {
		return Math.max(1, mapBottom() - mapTop());
	}

	private float viewCenterX() {
		return (mapLeft() + mapRight()) / 2f;
	}

	private float viewCenterY() {
		return (mapTop() + mapBottom()) / 2f;
	}

	@Override
	public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		stepFlight();
		syncSnapshot();
		ensureRenderCache();

		boolean presetsOn = arePresetsActive();
		boolean showPresetBar = presetsOn && !presetBarCollapsed;
		if (presetsOn) {
			if (session.dataVersion() != cachedGuideVersion || TerritoryGuideController.activePreset() != cachedGuidePreset) {
				refreshGuideStep();
			}
		} else if (!cachedGuideTargetKeys.isEmpty() || cachedGuideStep != GuideStep.NONE) {
			cachedGuideStep = GuideStep.NONE;
			cachedGuideTargetKeys = Set.of();
			cachedGuideVersion = -1;
		}

		int ml = mapLeft();
		int mt = mapTop();
		int mr = mapRight();
		int mb = mapBottom();
		g.enableScissor(ml, mt, mr, mb);
		g.fill(ml, mt, mr, mb, 0xFF000000);

		float fitScale = Math.min((mapWidth() - 96f) / Math.max(1, TerritoryMapData.MAP_W), (mapHeight() - 96f) / Math.max(1, TerritoryMapData.MAP_H));
		double viewLeft = camX + ml / camScale;
		double viewTop = camZ + mt / camScale;
		double viewRight = camX + mr / camScale;
		double viewBottom = camZ + mb / camScale;
		TerritoryMapScreen.drawTerrainLayers(g, camX, camZ, camScale, fitScale, viewLeft, viewTop, viewRight, viewBottom);

		// Trade routes between managed territories (exact Wynntils DARK_GRAY 1px)
		if (showRoutes && !cachedEdges.isEmpty()) {
			for (ManagedEdge edge : cachedEdges) {
				boolean aVis = edge.a().minX() <= viewRight && edge.a().maxX() >= viewLeft && edge.a().minZ() <= viewBottom && edge.a().maxZ() >= viewTop;
				boolean bVis = edge.b().minX() <= viewRight && edge.b().maxX() >= viewLeft && edge.b().minZ() <= viewBottom && edge.b().maxZ() >= viewTop;
				if (!aVis && !bVis) {
					continue;
				}
				float ax = (edge.a().centerX() - camX) * camScale;
				float az = (edge.a().centerZ() - camZ) * camScale;
				float bx = (edge.b().centerX() - camX) * camScale;
				float bz = (edge.b().centerZ() - camZ) * camScale;
				TerritoryMapScreen.drawLine(g, ax, az, bx, bz, 1.0f, 0xFF555555);
			}
		}

		long now = System.currentTimeMillis();
		String searchFilter = currentSearchFilter();
		boolean showResIcons = camScale >= 0.14f;
		RenderPair hoveredDrawPair = null;

		// Pass 1: territory fills, borders, cooldown rings, and upgrade guide pulses
		for (RenderPair pair : cachedPairs) {
			ManagedTerritory terr = pair.managed();
			MapTerritory poly = pair.poly();
			if (poly.minX() > viewRight || poly.maxX() < viewLeft || poly.minZ() > viewBottom || poly.maxZ() < viewTop) {
				continue;
			}
			float sx = (poly.minX() - camX) * camScale;
			float sy = (poly.minZ() - camZ) * camScale;
			float sw = (poly.maxX() - poly.minX()) * camScale;
			float sh = (poly.maxZ() - poly.minZ()) * camScale;
			int x1 = Math.round(sx);
			int y1 = Math.round(sy);
			int x2 = Math.round(sx + sw);
			int y2 = Math.round(sy + sh);

			if (!matchesTerritoryFilter(terr, searchFilter, filterAlertsOnly)) {
				TerritoryMapScreen.drawRectOutline(g, x1, y1, x2, y2, 1, 0x24FFFFFF);
				continue;
			}

			List<Integer> colors = TerritoryManagementSession.modeColors(terr, infoMode);
			ConnectionType conn = cachedConnections.get(terr.canonicalKey());

			// Wynntils fill: alpha 80 (equal horizontal bands if multi-color)
			drawWynntilsFill(g, x1, y1, x2, y2, colors);

			// Wynntils border: unconnected -> solid red, otherwise mode colors matching fill bands
			if (conn == ConnectionType.DISCONNECTED) {
				TerritoryMapScreen.drawRectOutline(g, x1, y1, x2, y2, 2, TerritoryManagementSession.COLOR_DISCONNECTED);
			} else {
				drawMultiColorBorder(g, x1, y1, x2, y2, 2, colors);
			}

			long cdMs = TerritoryMapData.cooldownLeftMs(poly.acquiredMs(), now);
			if (cdMs > 0L) {
				TerritoryMapScreen.drawCooldown(g, sx, sy, sw, sh, cdMs);
			}
		}

		// Pass 1.5: crisp preset guide highlight frames above all territory fills/borders
		if (presetsOn && !cachedGuideTargetKeys.isEmpty()) {
			for (RenderPair pair : cachedPairs) {
				ManagedTerritory terr = pair.managed();
				if (!cachedGuideTargetKeys.contains(terr.canonicalKey())) {
					continue;
				}
				MapTerritory poly = pair.poly();
				if (poly.minX() > viewRight || poly.maxX() < viewLeft || poly.minZ() > viewBottom || poly.maxZ() < viewTop) {
					continue;
				}
				if (!matchesTerritoryFilter(terr, searchFilter, filterAlertsOnly)) {
					continue;
				}
				int x1 = Math.round((poly.minX() - camX) * camScale);
				int y1 = Math.round((poly.minZ() - camZ) * camScale);
				int x2 = Math.round((poly.maxX() - camX) * camScale);
				int y2 = Math.round((poly.maxZ() - camZ) * camScale);
				TerritoryUpgradeGuideOverlay.renderTargetPulse(g, x1, y1, Math.max(4, x2 - x1), Math.max(4, y2 - y1));
			}
		}

		// Pass 2: territory content (abbreviations, HQ star, icons, cooldown text) above neighbor borders
		for (RenderPair pair : cachedPairs) {
			ManagedTerritory terr = pair.managed();
			MapTerritory poly = pair.poly();
			if (poly.minX() > viewRight || poly.maxX() < viewLeft || poly.minZ() > viewBottom || poly.maxZ() < viewTop) {
				continue;
			}
			if (!matchesTerritoryFilter(terr, searchFilter, filterAlertsOnly)) {
				continue;
			}
			float sx = (poly.minX() - camX) * camScale;
			float sy = (poly.minZ() - camZ) * camScale;
			float sw = (poly.maxX() - poly.minX()) * camScale;
			float sh = (poly.maxZ() - poly.minZ()) * camScale;
			int primaryColor = TerritoryManagementSession.modeColors(terr, infoMode).get(0);
			long cdMs = TerritoryMapData.cooldownLeftMs(poly.acquiredMs(), now);
			drawManageTerritoryContent(g, terr, sx, sy, sw, sh, primaryColor, showResIcons, cdMs);
			if (terr.canonicalKey().equals(hoveredKey)) {
				hoveredDrawPair = pair;
			}
		}

		// Render full unclipped hovered territory label on top of neighbors
		if (hoveredDrawPair != null) {
			MapTerritory hp = hoveredDrawPair.poly();
			float hx = (hp.minX() - camX) * camScale + ((hp.maxX() - hp.minX()) * camScale) / 2f;
			float hy = (hp.minZ() - camZ) * camScale + 2f;
			String hName = hoveredDrawPair.managed().name();
			g.drawString(this.font, hName, Math.round(hx - this.font.width(hName) / 2f), Math.round(hy), 0xFFFFFFFF, true);
		}

		Map<String, String> capturedByKey = TerritoryManagementSession.recentCaptures(now);
		MapTerritory hoveredUnownedOverlay = null;
		ActiveAttack hoveredUnownedAttack = null;
		boolean hoveredUnownedCaptured = false;
		int hoveredOverlayColor = 0xFFFFFFFF;
		boolean canHoverOverlay = hoveredDrawPair == null && isInsideMapViewport(mouseX, mouseY) && !isMouseOverChrome(mouseX, mouseY, showPresetBar);
		double hoverWorldX = canHoverOverlay ? (camX + mouseX / camScale) : 0.0;
		double hoverWorldZ = canHoverOverlay ? (camZ + mouseY / camScale) : 0.0;

		// Active attack overlays (toggleable via toolbar Attacks button)
		if (showAttacks && !attacksByKey.isEmpty() && snapshot != null) {
			for (ActiveAttack atk : attacksByKey.values()) {
				String atkKey = TerritoryManagementSession.normalizeKey(atk.territory());
				boolean unowned = session.byKey(atkKey) == null;
				if (unowned && capturedByKey.containsKey(atkKey)) {
					continue;
				}
				MapTerritory poly = findAttackPoly(atk);
				if (poly == null || poly.minX() > viewRight || poly.maxX() < viewLeft || poly.minZ() > viewBottom || poly.maxZ() < viewTop) {
					continue;
				}
				float sx = (poly.minX() - camX) * camScale;
				float sy = (poly.minZ() - camZ) * camScale;
				float sw = (poly.maxX() - poly.minX()) * camScale;
				float sh = (poly.maxZ() - poly.minZ()) * camScale;
				int x1 = Math.round(sx);
				int y1 = Math.round(sy);
				int x2 = Math.round(sx + sw);
				int y2 = Math.round(sy + sh);
				if (unowned) {
					g.fill(x1, y1, x2, y2, TerritoryMapData.argb(TerritoryMapScreen.ATTACK_RED, 45));
					drawUnownedPolyContent(g, poly, sx, sy, sw, sh, 0xFFFFAAAA, showResIcons);
					if (canHoverOverlay && hoverWorldX >= poly.minX() && hoverWorldX <= poly.maxX() && hoverWorldZ >= poly.minZ() && hoverWorldZ <= poly.maxZ()) {
						hoveredUnownedOverlay = poly;
						hoveredUnownedAttack = atk;
						hoveredUnownedCaptured = false;
						hoveredOverlayColor = 0xFFFFCCCC;
					}
				}
				TerritoryMapScreen.drawRectOutline(g, x1, y1, x2, y2, 2, TerritoryMapScreen.ATTACK_RED);
				String attackLabel = atk.timeText().isEmpty() ? "\u2694 Active" : "\u2694 " + atk.timeText();
				g.drawString(this.font, attackLabel, (x1 + x2 - this.font.width(attackLabel)) / 2, Math.max(mt + 4, y1 - 11), TerritoryMapScreen.ATTACK_RED, true);
			}
		}

		// Optimistically captured territories (awaiting Guild Manage server refresh)
		if (!capturedByKey.isEmpty() && snapshot != null) {
			for (Map.Entry<String, String> cap : capturedByKey.entrySet()) {
				if (session.byKey(cap.getKey()) != null) {
					continue;
				}
				MapTerritory poly = polyByKey.get(cap.getKey());
				if (poly == null) {
					poly = findPolyByName(cap.getValue());
				}
				if (poly == null || poly.minX() > viewRight || poly.maxX() < viewLeft || poly.minZ() > viewBottom || poly.maxZ() < viewTop) {
					continue;
				}
				float sx = (poly.minX() - camX) * camScale;
				float sy = (poly.minZ() - camZ) * camScale;
				float sw = (poly.maxX() - poly.minX()) * camScale;
				float sh = (poly.maxZ() - poly.minZ()) * camScale;
				int x1 = Math.round(sx);
				int y1 = Math.round(sy);
				int x2 = Math.round(sx + sw);
				int y2 = Math.round(sy + sh);
				g.fill(x1, y1, x2, y2, TerritoryMapData.argb(TerritoryManagementSession.COLOR_CONNECTED, 65));
				drawUnownedPolyContent(g, poly, sx, sy, sw, sh, 0xFF55FF55, showResIcons);
				TerritoryMapScreen.drawRectOutline(g, x1, y1, x2, y2, 2, TerritoryManagementSession.COLOR_SELECTED);
				String capLabel = "Captured";
				g.drawString(this.font, capLabel, (x1 + x2 - this.font.width(capLabel)) / 2, Math.max(mt + 4, y1 - 11), TerritoryManagementSession.COLOR_SELECTED, true);
				if (canHoverOverlay && hoverWorldX >= poly.minX() && hoverWorldX <= poly.maxX() && hoverWorldZ >= poly.minZ() && hoverWorldZ <= poly.maxZ()) {
					hoveredUnownedOverlay = poly;
					hoveredUnownedAttack = null;
					hoveredUnownedCaptured = true;
					hoveredOverlayColor = 0xFFCCFFCC;
				}
			}
		}

		if (hoveredUnownedOverlay != null) {
			float hx = (hoveredUnownedOverlay.minX() - camX) * camScale + ((hoveredUnownedOverlay.maxX() - hoveredUnownedOverlay.minX()) * camScale) / 2f;
			float hy = (hoveredUnownedOverlay.minZ() - camZ) * camScale + 2f;
			String hName = hoveredUnownedOverlay.name();
			g.drawString(this.font, hName, Math.round(hx - this.font.width(hName) / 2f), Math.round(hy), hoveredOverlayColor, true);
		}

		TerritoryMapScreen.drawPlayerCursor(g, camX, camZ, camScale, ml, mt, mr, mb);

		uiClickTargets.clear();
		renderToolbar(g, mouseX, mouseY, presetsOn, cachedGuideStep);
		renderZoomButtons(g, mouseX, mouseY);
		RenderPair hoveredPair = findPairAtScreen(mouseX, mouseY);
		hoveredKey = hoveredPair != null && !isMouseOverChrome(mouseX, mouseY, showPresetBar) ? hoveredPair.managed().canonicalKey() : null;

		if (showOutputPanel) {
			renderGuildOutputPanel(g, mouseX, mouseY);
		}
		if (hoveredKey != null) {
			renderRightTerritoryInfoPanel(g, hoveredPair.managed(), hoveredPair.poly(), now);
		} else if (hoveredUnownedOverlay != null) {
			renderRightUnownedTerritoryPanel(g, hoveredUnownedOverlay, hoveredUnownedAttack, hoveredUnownedCaptured);
		}

		if (!TerritoryMapTexture.isReady()) {
			renderCenteredLoadingBadge(g, "Loading map...", ml, mt, mr, mb);
		} else if (snapshot == null) {
			TerritoryMapService.requestRefresh(false);
			renderCenteredLoadingBadge(g, "Loading territory map data...", ml, mt, mr, mb);
		}

		if (!session.isInitialLoadFinished()) {
			String loadMsg = "Loading territories (page " + (session.currentPage() + 1) + ")...";
			int lw = this.font.width(loadMsg) + 12;
			int lx = (ml + mr - lw) / 2;
			int ly = panelsTopY;
			g.fill(lx, ly, lx + lw, ly + 16, TerritoryMapScreen.PANEL_BG);
			TerritoryMapScreen.drawRectOutline(g, lx, ly, lx + lw, ly + 16, 1, TerritoryMapScreen.PANEL_BORDER);
			g.drawString(this.font, loadMsg, lx + 6, ly + 4, 0xFFE9C15E, false);
		}

		g.disableScissor();
		TerritoryMapScreen.drawFramedBorder(g, frameLeft(), frameTop(), frameRight(), frameBottom());

		if (showPresetBar) {
			TerritoryMenuPanel.renderDockedBar(this, g, presetBarX, presetBarY, presetBarW, mouseX, mouseY, cachedGuideStep, !cachedGuideTargetKeys.isEmpty());
		}
		if (hoveredToolbarTip != null) {
			renderToolbarTooltip(g, hoveredToolbarTip, ml, mt, mr, mb);
		}
	}

	private void renderCenteredLoadingBadge(GuiGraphics g, String msg, int ml, int mt, int mr, int mb) {
		int lw = this.font.width(msg) + 14;
		int lx = (ml + mr - lw) / 2;
		int ly = (mt + mb - 18) / 2;
		g.fill(lx, ly, lx + lw, ly + 18, TerritoryMapScreen.PANEL_BG);
		TerritoryMapScreen.drawRectOutline(g, lx, ly, lx + lw, ly + 18, 1, TerritoryMapScreen.PANEL_BORDER);
		g.drawString(this.font, msg, lx + 7, ly + 5, 0xFFE9C15E, false);
	}

	private String currentSearchFilter() {
		return searchBox != null ? searchBox.getValue().trim().toLowerCase(Locale.ROOT) : "";
	}

	static boolean matchesTerritoryFilter(ManagedTerritory terr, String searchFilter, boolean alertsOnly) {
		if (terr == null) {
			return false;
		}
		if (alertsOnly && terr.alerts().isEmpty()) {
			return false;
		}
		return searchFilter == null || searchFilter.isEmpty() || matchesSearch(terr, searchFilter);
	}

	private static boolean matchesSearch(ManagedTerritory terr, String searchFilter) {
		return terr.name().toLowerCase(Locale.ROOT).contains(searchFilter) || terr.shortName().toLowerCase(Locale.ROOT).contains(searchFilter);
	}

	private static void drawWynntilsFill(GuiGraphics g, int x1, int y1, int x2, int y2, List<Integer> colors) {
		if (x2 <= x1 || y2 <= y1 || colors.isEmpty()) {
			return;
		}
		int n = colors.size();
		if (n == 1) {
			g.fill(x1, y1, x2, y2, TerritoryMapData.argb(colors.get(0), 80));
			return;
		}
		int totalW = x2 - x1;
		for (int i = 0; i < n; i++) {
			int sx1 = x1 + (totalW * i) / n;
			int sx2 = i == n - 1 ? x2 : x1 + (totalW * (i + 1)) / n;
			if (sx2 > sx1) {
				g.fill(sx1, y1, sx2, y2, TerritoryMapData.argb(colors.get(i), 80));
			}
		}
	}

	private static void drawMultiColorBorder(GuiGraphics g, int x1, int y1, int x2, int y2, int t, List<Integer> colors) {
		if (x2 <= x1 || y2 <= y1 || colors.isEmpty()) {
			return;
		}
		if (colors.size() == 1) {
			TerritoryMapScreen.drawRectOutline(g, x1, y1, x2, y2, t, colors.get(0));
			return;
		}
		int n = colors.size();
		int w = x2 - x1;
		for (int i = 0; i < n; i++) {
			int color = colors.get(i);
			int sx1 = x1 + (w * i) / n;
			int sx2 = i == n - 1 ? x2 : x1 + (w * (i + 1)) / n;
			if (sx2 > sx1) {
				g.fill(sx1, y1, sx2, y1 + t, color);
				g.fill(sx1, y2 - t, sx2, y2, color);
			}
		}
		if (y2 - t > y1 + t) {
			g.fill(x1, y1 + t, x1 + t, y2 - t, colors.get(0));
			g.fill(x2 - t, y1 + t, x2, y2 - t, colors.get(n - 1));
		}
	}

	private void drawManageTerritoryContent(GuiGraphics g, ManagedTerritory terr, float sx, float sy, float sw, float sh, int primaryColor, boolean showResIcons, long cdMs) {
		float cx = sx + sw / 2f;
		float cy = sy + sh / 2f;
		boolean pending = session.isPendingToggle(terr.name());
		boolean sel = terr.selected();

		// Center icon / checkmark / short initials (exact ManageTerritoryPoi priority)
		if ((pending && !sel) || (!pending && sel)) {
			if (sw >= 8f && sh >= 8f) {
				TerritoryUpgradeGuideOverlay.renderGreenCheckmark(g, Math.round(cx), Math.round(cy));
			}
		} else if (pending && sel) {
			if (sw >= 8f && sh >= 8f) {
				TerritoryUpgradeGuideOverlay.renderPixelCheckmark(g, Math.round(cx), Math.round(cy), 0xFFFFEA66, 0xFFE6B82E, 0xFFB88814);
			}
		} else if (terr.hq()) {
			if (sw >= 10f && sh >= 10f) {
				g.blit(RenderPipelines.GUI_TEXTURED, TerritoryMapScreen.HQ_ICON, Math.round(cx - 5), Math.round(cy - 5), 0f, 0f, 10, 10, 10, 10);
			}
		} else if (sw >= 8f && sh >= 8f) {
			String shortName = terr.shortName();
			if (!shortName.isEmpty()) {
				int w = this.font.width(shortName);
				g.drawString(this.font, shortName, Math.round(cx - w / 2f), Math.round(cy - 4f), primaryColor, true);
			}
		}

		// Resource icons below center when zoomed in, scaling down cleanly in tighter boxes before hiding
		if (showResIcons && sh >= 16f) {
			List<ResourceType> mat = terr.materialResources();
			boolean dblRes = terr.doubleResource();
			boolean dblEm = terr.doubleEmeralds();
			int cap = mat.size() <= 2 && dblRes ? 2 : 1;
			List<ResourceType> icons = new ArrayList<>(mat.size() * cap + (dblEm ? 1 : 0));
			for (ResourceType rt : mat) {
				for (int c = 0; c < cap; c++) {
					icons.add(rt);
				}
			}
			if (dblEm) {
				icons.add(ResourceType.EMERALD);
			}
			float iconYOffset = (sel || pending || terr.hq()) ? 7f : 4f;
			float bottomLimit = cdMs > 0L ? sy + sh - 11f : sy + sh - 2f;
			drawResourceIconRow(g, icons, cx, cy, sw, iconYOffset, bottomLimit);
		}

		if (cdMs > 0L && sw >= 24f && sh >= 14f) {
			String cd = TerritoryMapData.formatCountdown(cdMs);
			g.drawString(this.font, cd, Math.round(cx - this.font.width(cd) / 2f), Math.round(sy + sh - 10f), 0xFFFFF4D6, true);
		}
	}

	private void drawUnownedPolyContent(GuiGraphics g, MapTerritory poly, float sx, float sy, float sw, float sh, int nameColor, boolean showResIcons) {
		float cx = sx + sw / 2f;
		float cy = sy + sh / 2f;
		if (sw >= 8f && sh >= 8f) {
			String shortName = TerritoryManagementSession.shortName(poly.name());
			if (!shortName.isEmpty()) {
				int w = this.font.width(shortName);
				g.drawString(this.font, shortName, Math.round(cx - w / 2f), Math.round(cy - 4f), nameColor, true);
			}
		}
		if (showResIcons && sh >= 16f) {
			drawPolyProductionIcons(g, poly, cx, cy, sw, sh, 4f, sy + sh - 2f);
		}
	}

	private static void drawPolyProductionIcons(GuiGraphics g, MapTerritory poly, float cx, float cy, float sw, float sh, float iconYOffset, float bottomLimit) {
		List<ResourceType> icons = new ArrayList<>();
		for (ResourceType rt : ResourceType.values()) {
			if (rt != ResourceType.EMERALD) {
				int lvl = TerritoryMapData.productionLevel(poly, rt);
				for (int i = 0; i < lvl; i++) {
					icons.add(rt);
				}
			}
		}
		if (TerritoryMapData.productionLevel(poly, ResourceType.EMERALD) > 0) {
			icons.add(ResourceType.EMERALD);
		}
		drawResourceIconRow(g, icons, cx, cy, sw, iconYOffset, bottomLimit);
	}

	private static void drawResourceIconRow(GuiGraphics g, List<ResourceType> icons, float cx, float cy, float sw, float iconYOffset, float bottomLimit) {
		int iconCount = icons.size();
		if (iconCount <= 0) {
			return;
		}
		int iconSize = TerritoryManagementSession.fitResourceIconSize(iconCount, sw - 4f, bottomLimit - (cy + iconYOffset));
		if (iconSize <= 0) {
			return;
		}
		int gap = iconSize >= 8 ? 2 : 1;
		int rowW = iconCount * iconSize + Math.max(0, iconCount - 1) * gap;
		int iy = Math.round(cy + iconYOffset);
		float ix = cx - rowW / 2f;
		for (ResourceType rt : icons) {
			g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), Math.round(ix), iy, 0f, 0f, iconSize, iconSize, iconSize, iconSize);
			ix += iconSize + gap;
		}
	}

	private boolean canUsePresets() {
		return mod != null && !mod.isObserver() && mod.config() != null;
	}

	private boolean arePresetsActive() {
		return canUsePresets() && mod.config().presetsEnabled();
	}

	private void togglePresets() {
		BridgeConfig cfg = mod != null ? mod.config() : null;
		if (cfg == null) {
			return;
		}
		cfg.territoryMenuSuite = !cfg.territoryMenuSuite;
		cfg.save();
		if (!cfg.territoryMenuSuite) {
			TerritoryMenuPanel.closeDropdown();
		}
		cachedGuideVersion = -1;
	}

	private void focusGuideTargets() {
		if (cachedGuideTargetKeys.isEmpty()) {
			return;
		}
		int minX = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (RenderPair p : cachedPairs) {
			if (!cachedGuideTargetKeys.contains(p.managed().canonicalKey())) {
				continue;
			}
			MapTerritory poly = p.poly();
			minX = Math.min(minX, poly.minX());
			minZ = Math.min(minZ, poly.minZ());
			maxX = Math.max(maxX, poly.maxX());
			maxZ = Math.max(maxZ, poly.maxZ());
		}
		if (minX <= maxX) {
			userMovedCamera = true;
			flyToRect(minX, minZ, maxX, maxZ, 1.5f, true);
		}
	}

	record ToolbarLayout(int[] groupX, int[] groupRow, int rows, int widestRowWidth) {
	}

	static ToolbarLayout layoutToolbarRows(int[] groupWidths, int gap, int maxInnerWidth) {
		int n = groupWidths.length;
		int[] groupX = new int[n];
		int[] groupRow = new int[n];
		int curX = 0;
		int row = 0;
		int widest = 0;
		for (int i = 0; i < n; i++) {
			int w = groupWidths[i];
			if (curX > 0 && curX + w > maxInnerWidth) {
				widest = Math.max(widest, curX - gap);
				row++;
				curX = 0;
			}
			groupX[i] = curX;
			groupRow[i] = row;
			curX += w + gap;
		}
		if (curX > 0) {
			widest = Math.max(widest, curX - gap);
		}
		return new ToolbarLayout(groupX, groupRow, Math.max(1, row + 1), Math.min(maxInnerWidth, widest));
	}

	private void renderToolbar(GuiGraphics g, int mouseX, int mouseY, boolean presetsOn, GuideStep step) {
		hoveredToolbarTip = null;
		int x = mapLeft() + TerritoryMapScreen.TOOLBAR_PAD;
		int y = mapTop() + TerritoryMapScreen.TOOLBAR_PAD;
		int gap = 3;

		boolean showPresetsToggle = canUsePresets();
		boolean showSkip = presetsOn && step != null && step.action() != ActionType.NONE && step.action() != ActionType.ALL_COMPLETE;
		String actionLabel = session.isSelectionMode() ? applyButtonLabel() : "Loadouts";

		int backW = this.font.width("Back") + 12;
		int alertsW = this.font.width("Alerts") + 12;
		int modeDefW = this.font.width("Def") + 10;
		int modeProdW = this.font.width("Prod") + 10;
		int modeTresW = this.font.width("Tres") + 10;
		int modeSeekW = this.font.width("Seek") + 10;
		int modesW = modeDefW + 2 + modeProdW + 2 + modeTresW + 2 + modeSeekW;
		int outW = this.font.width("Output") + 12;
		int routesW = this.font.width("Routes") + 12;
		int attacksW = this.font.width("Attacks") + 12;
		int hqW = this.font.width("HQ") + 12;
		int fitW = this.font.width("Fit") + 12;
		int refreshW = this.font.width("Refresh") + 12;
		int presetsW = showPresetsToggle ? (this.font.width("Presets") + 12) : 0;
		int presetCollapseW = (showPresetsToggle && presetsOn) ? 14 : 0;
		int presetsGroupW = showPresetsToggle ? (presetsW + (presetCollapseW > 0 ? 2 + presetCollapseW : 0)) : 0;
		int actionW = this.font.width(actionLabel) + 12;

		int maxToolbarW = Math.max(200, mapWidth() - TerritoryMapScreen.TOOLBAR_PAD * 2);
		int maxInnerW = Math.max(192, maxToolbarW - 8);
		int nonSearchFixed = backW + alertsW + modesW + outW + routesW + attacksW + hqW + fitW + refreshW + (showPresetsToggle ? presetsGroupW : 0) + actionW;
		int groupCount = showPresetsToggle ? 12 : 11;
		int singleRowSearchW = maxInnerW - nonSearchFixed - gap * (groupCount - 1);
		int searchW = singleRowSearchW >= 60 ? Math.min(130, singleRowSearchW) : Math.max(54, Math.min(130, maxInnerW - backW - alertsW - gap * 2));

		int[] groupWidths = showPresetsToggle ? new int[]{backW, searchW, alertsW, modesW, outW, routesW, attacksW, hqW, fitW, refreshW, presetsGroupW, actionW} : new int[]{backW, searchW, alertsW, modesW, outW, routesW, attacksW, hqW, fitW, refreshW, actionW};
		ToolbarLayout layout = layoutToolbarRows(groupWidths, gap, maxInnerW);

		int toolbarH = 3 + layout.rows() * 18 + (layout.rows() - 1) * 3 + 3;
		int totalW = Math.min(maxToolbarW, layout.widestRowWidth() + 8);
		toolbarLeftX = x;
		toolbarTopY = y;
		toolbarW = totalW;
		toolbarBottomY = y + toolbarH;

		presetBarX = x;
		presetBarY = toolbarBottomY + 4;
		presetBarW = Math.min(maxToolbarW, Math.max(totalW, Math.min(maxToolbarW, 560)));
		presetBarH = TerritoryMenuPanel.dockedBarHeight(presetBarW, showSkip);
		panelsTopY = (presetsOn && !presetBarCollapsed) ? (presetBarY + presetBarH + 6) : (toolbarBottomY + 6);

		g.fill(x, y, x + totalW, toolbarBottomY, TerritoryMapScreen.PANEL_BG);
		TerritoryMapScreen.drawRectOutline(g, x, y, x + totalW, toolbarBottomY, 1, TerritoryMapScreen.PANEL_BORDER);

		int idx = 0;
		addButton(g, x + 4 + layout.groupX()[idx], y + 3 + layout.groupRow()[idx++] * 21, backW, 18, "Back", false, 0xFFEF5F5F, mouseX, mouseY, "Back to Guild Manage", "Backspace", (btn, s, c) -> clickBack());

		int searchX = x + 4 + layout.groupX()[idx];
		int searchY = y + 3 + layout.groupRow()[idx++] * 21;
		g.fill(searchX, searchY, searchX + searchW, searchY + 18, 0x14FFFFFF);
		TerritoryMapScreen.drawRectOutline(g, searchX, searchY, searchX + searchW, searchY + 18, 1, 0x28FFFFFF);
		boolean hasQuery = searchBox != null && !searchBox.getValue().isEmpty();
		searchBox.setX(searchX + 4);
		searchBox.setY(searchY + 5);
		searchBox.setWidth(hasQuery ? Math.max(20, searchW - 22) : Math.max(20, searchW - 8));
		searchBox.render(g, mouseX, mouseY, 0f);
		if (hasQuery) {
			int cx1 = searchX + searchW - 14;
			int cx2 = searchX + searchW - 1;
			boolean cHover = mouseX >= cx1 && mouseX <= cx2 && mouseY >= searchY + 1 && mouseY <= searchY + 17;
			g.drawString(this.font, "x", cx1 + 3, searchY + 5, cHover ? 0xFFFFFFFF : 0xFF9AA39D, false);
			uiClickTargets.add(new ClickRect(cx1, searchY + 1, cx2, searchY + 17, () -> {
				searchBox.setValue("");
				searchBox.setFocused(false);
			}));
		}

		addButton(g, x + 4 + layout.groupX()[idx], y + 3 + layout.groupRow()[idx++] * 21, alertsW, 18, "Alerts", filterAlertsOnly, TerritoryMapScreen.ATTACK_RED, mouseX, mouseY, "Filter Alert Territories", null, (btn, s, c) -> filterAlertsOnly = !filterAlertsOnly);

		int mx = x + 4 + layout.groupX()[idx];
		int my = y + 3 + layout.groupRow()[idx++] * 21;
		addModePill(g, mx, my, modeDefW, "Def", InfoMode.DEFENSE, mouseX, mouseY, "Defense Level", "1");
		mx += modeDefW + 2;
		addModePill(g, mx, my, modeProdW, "Prod", InfoMode.PRODUCTION, mouseX, mouseY, "Production Upgrades", "2");
		mx += modeProdW + 2;
		addModePill(g, mx, my, modeTresW, "Tres", InfoMode.TREASURY, mouseX, mouseY, "Treasury Bonus", "3");
		mx += modeTresW + 2;
		addModePill(g, mx, my, modeSeekW, "Seek", InfoMode.SEEKING, mouseX, mouseY, "Seekings", "4");

		addButton(g, x + 4 + layout.groupX()[idx], y + 3 + layout.groupRow()[idx++] * 21, outW, 18, "Output", showOutputPanel, TerritoryMapScreen.BRAND_GREEN, mouseX, mouseY, "Toggle Guild Output", "O", (btn, s, c) -> showOutputPanel = !showOutputPanel);
		addButton(g, x + 4 + layout.groupX()[idx], y + 3 + layout.groupRow()[idx++] * 21, routesW, 18, "Routes", showRoutes, TerritoryMapScreen.BRAND_GREEN, mouseX, mouseY, "Toggle Trade Routes", "T", (btn, s, c) -> showRoutes = !showRoutes);
		addButton(g, x + 4 + layout.groupX()[idx], y + 3 + layout.groupRow()[idx++] * 21, attacksW, 18, "Attacks", showAttacks, TerritoryMapScreen.ATTACK_RED, mouseX, mouseY, "Toggle Active Attacks", null, (btn, s, c) -> showAttacks = !showAttacks);
		addButton(g, x + 4 + layout.groupX()[idx], y + 3 + layout.groupRow()[idx++] * 21, hqW, 18, "HQ", false, TerritoryManagementSession.COLOR_HQ, mouseX, mouseY, "Center on HQ", "H", (btn, s, c) -> {
			userMovedCamera = true;
			centerOnHq(true);
		});
		addButton(g, x + 4 + layout.groupX()[idx], y + 3 + layout.groupRow()[idx++] * 21, fitW, 18, "Fit", false, TerritoryMapScreen.BRAND_GREEN, mouseX, mouseY, "Fit Guild Territories", "F", (btn, s, c) -> {
			userMovedCamera = true;
			fitGuildTerritories(true);
		});
		addButton(g, x + 4 + layout.groupX()[idx], y + 3 + layout.groupRow()[idx++] * 21, refreshW, 18, "Refresh", false, 0xFF60AAD6, mouseX, mouseY, "Force Refresh", "R", (btn, s, c) -> forceRefresh());
		if (showPresetsToggle) {
			int px = x + 4 + layout.groupX()[idx];
			int py = y + 3 + layout.groupRow()[idx++] * 21;
			addButton(g, px, py, presetsW, 18, "Presets", presetsOn, TerritoryMapScreen.BRAND_GREEN, mouseX, mouseY, "Toggle Territory Presets", "P", (btn, s, c) -> togglePresets());
			if (presetsOn) {
				addButton(g, px + presetsW + 2, py, presetCollapseW, 18, presetBarCollapsed ? "\u25BC" : "\u25B2", !presetBarCollapsed, TerritoryMapScreen.BRAND_GREEN, mouseX, mouseY, presetBarCollapsed ? "Expand Preset Bar" : "Collapse Preset Bar", null, (btn, s, c) -> {
					presetBarCollapsed = !presetBarCollapsed;
					if (presetBarCollapsed) {
						TerritoryMenuPanel.closeDropdown();
					}
				});
			}
		}

		actionBtnX = x + 4 + layout.groupX()[idx];
		actionBtnY = y + 3 + layout.groupRow()[idx] * 21;
		actionBtnW = actionW;
		actionBtnH = 18;
		int actionColor = session.isSelectionMode() ? applyAccentColor() : TerritoryMapScreen.GOLD_COLOR;
		boolean actionActive = !session.isSelectionMode() || session.applyState() != ApplyState.DISABLED;
		addButton(g, actionBtnX, actionBtnY, actionW, 18, actionLabel, actionActive, actionColor, mouseX, mouseY, null, null, (btn, s, c) -> clickPrimaryAction());

		if (presetsOn && (step.action() == ActionType.CLICK_LOADOUTS_BUTTON || step.action() == ActionType.DOUBLE_CLICK_APPLY_BUTTON)) {
			TerritoryUpgradeGuideOverlay.renderTargetPulse(g, actionBtnX, actionBtnY, actionBtnW, actionBtnH);
			if (step.action() == ActionType.DOUBLE_CLICK_APPLY_BUTTON) {
				String msg = "\u00A7aConfirm Selection \u2714";
				g.drawString(this.font, msg, Math.min(actionBtnX, mapRight() - this.font.width(msg) - 4), panelsTopY, 0xFF55FF55, true);
			}
		}
	}

	private int addModePill(GuiGraphics g, int x, int y, int w, String label, InfoMode targetMode, int mouseX, int mouseY, String tipLabel, String hotkey) {
		return addButton(g, x, y, w, 18, label, infoMode == targetMode, 0xFF60AAD6, mouseX, mouseY, tipLabel, hotkey, (btn, s, c) -> infoMode = targetMode) - 3;
	}

	private String applyButtonLabel() {
		return switch (session.applyState()) {
			case CONFIRMED -> "Confirm \u2714";
			case UNCONFIRMED -> "Apply";
			case DISABLED -> "Apply (-)";
			default -> "Apply";
		};
	}

	private int applyAccentColor() {
		return switch (session.applyState()) {
			case CONFIRMED -> TerritoryManagementSession.COLOR_SELECTED;
			case UNCONFIRMED -> TerritoryMapScreen.GOLD_COLOR;
			default -> 0xFF8C948E;
		};
	}

	private int addButton(GuiGraphics g, int x, int y, int w, int h, String label, boolean active, int accent, int mouseX, int mouseY, String tipLabel, String hotkey, ClickHandler handler) {
		boolean hover = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
		int fillColor = hover ? (active ? TerritoryMapData.argb(accent, 0x3D) : 0x2EFFFFFF) : (active ? TerritoryMapData.argb(accent, 0x2B) : 0x16FFFFFF);
		int borderColor = active ? TerritoryMapData.argb(accent, 0x8C) : (hover ? 0x66FFFFFF : 0x33FFFFFF);
		int textColor = active ? accent : (hover ? 0xFFFFFFFF : 0xFFD0D8D3);
		g.fill(x, y, x + w, y + h, fillColor);
		TerritoryMapScreen.drawRectOutline(g, x, y, x + w, y + h, 1, borderColor);
		g.drawString(this.font, label, x + 6, y + 5, textColor, false);
		uiClickTargets.add(new ClickRect(x, y, x + w, y + h, true, handler));
		if (hover && tipLabel != null) {
			hoveredToolbarTip = new ToolbarTip(x, toolbarBottomY + 4, tipLabel, hotkey);
		}
		return x + w + 5;
	}

	private void renderToolbarTooltip(GuiGraphics g, ToolbarTip tip, int ml, int mt, int mr, int mb) {
		String keyText = tip.hotkey() != null ? " [" + tip.hotkey() + "]" : "";
		int tipW = this.font.width(tip.label()) + this.font.width(keyText) + 12;
		int tipH = 16;
		int tx = Math.max(ml + 4, Math.min(tip.x(), mr - tipW - 4));
		int ty = Math.max(mt + 4, Math.min(tip.y(), mb - tipH - 4));
		g.fill(tx, ty, tx + tipW, ty + tipH, 0xF20B100D);
		TerritoryMapScreen.drawRectOutline(g, tx, ty, tx + tipW, ty + tipH, 1, TerritoryMapScreen.PANEL_BORDER);
		g.drawString(this.font, tip.label(), tx + 6, ty + 4, 0xFFE5ECE8, false);
		if (!keyText.isEmpty()) {
			g.drawString(this.font, keyText, tx + 6 + this.font.width(tip.label()), ty + 4, 0xFFE9C15E, false);
		}
	}

	private void renderZoomButtons(GuiGraphics g, int mouseX, int mouseY) {
		int x = mapRight() - 26;
		int y = mapBottom() - 48;
		int s = 20;
		g.fill(x, y, x + s, y + s * 2 + 1, TerritoryMapScreen.PANEL_BG);
		TerritoryMapScreen.drawRectOutline(g, x, y, x + s, y + s * 2 + 1, 1, TerritoryMapScreen.PANEL_BORDER);
		boolean hoverIn = mouseX >= x && mouseX <= x + s && mouseY >= y && mouseY < y + s;
		boolean hoverOut = mouseX >= x && mouseX <= x + s && mouseY > y + s && mouseY <= y + s * 2 + 1;
		if (hoverIn) {
			g.fill(x + 1, y + 1, x + s - 1, y + s, 0x18FFFFFF);
			hoveredToolbarTip = new ToolbarTip(x - 60, y - 20, "Zoom In", "+");
		}
		if (hoverOut) {
			g.fill(x + 1, y + s + 1, x + s - 1, y + s * 2, 0x18FFFFFF);
			hoveredToolbarTip = new ToolbarTip(x - 68, y - 20, "Zoom Out", "-");
		}
		g.fill(x + 1, y + s, x + s - 1, y + s + 1, TerritoryMapScreen.PANEL_BORDER);
		g.drawString(this.font, "+", x + s / 2 - this.font.width("+") / 2, y + 6, 0xFFE5ECE8, true);
		g.drawString(this.font, "-", x + s / 2 - this.font.width("-") / 2, y + s + 6, 0xFFE5ECE8, true);
		uiClickTargets.add(new ClickRect(x, y, x + s, y + s, () -> zoomBy(1.6f)));
		uiClickTargets.add(new ClickRect(x, y + s + 1, x + s, y + s * 2 + 1, () -> zoomBy(1.0f / 1.6f)));
	}

	/** Left fixed "Guild Output" panel matching Wynntils' GuildOverallProductionWidget with Eden's resource icons. */
	private void renderGuildOutputPanel(GuiGraphics g, int mouseX, int mouseY) {
		int x = mapLeft() + 6;
		int y = panelsTopY;
		if (y + 18 > mapBottom() - 6) {
			outLeft = 0;
			outTop = 0;
			outRight = 0;
			outBottom = 0;
			return;
		}
		int w = Math.min(232, Math.max(150, Math.min(mapWidth() - 12, mapWidth() / 3)));
		int lineH = 10;
		int headerH = 18;
		int expandedH = 20 + 12 + 5 * 21 + 4 + 12 + 5 * 11 + 8;
		if (y + expandedH > mapBottom() - 6) {
			expandedH = Math.max(headerH, mapBottom() - 6 - y);
		}
		int h = outputCollapsed ? headerH : expandedH;
		outLeft = x;
		outTop = y;
		outRight = x + w;
		outBottom = y + h;

		g.fill(x, y, x + w, y + h, 0xE80B100D);
		TerritoryMapScreen.drawRectOutline(g, x, y, x + w, y + h, 1, TerritoryMapScreen.PANEL_BORDER);
		boolean headerHover = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + headerH;
		if (headerHover) {
			g.fill(x + 1, y + 1, x + w - 1, y + headerH, 0x18FFFFFF);
		}

		g.drawString(this.font, "\u00A7lGuild Output", x + 7, y + 5, 0xFFFFFFFF, false);
		String toggleStr = outputCollapsed ? "[+]" : "[-]";
		int toggleW = this.font.width(toggleStr);
		g.drawString(this.font, toggleStr, x + w - 7 - toggleW, y + 5, headerHover ? 0xFFFFFFFF : 0xFF8C948E, false);
		String countStr = session.territories().size() + " terrs";
		g.drawString(this.font, countStr, x + w - 12 - toggleW - this.font.width(countStr), y + 5, 0xFF8C948E, false);
		uiClickTargets.add(new ClickRect(x, y, x + w, y + headerH, () -> outputCollapsed = !outputCollapsed));
		if (!outputCollapsed && h > headerH + 14) {
			g.fill(x + 1, y + headerH - 1, x + w - 1, y + headerH, 0x22FFFFFF);

			int bodyLimit = y + h - 4;
			int ry = y + 20;
			if (ry + 9 <= bodyLimit) {
				g.drawString(this.font, "Total resource output", x + 7, ry, TerritoryManagementSession.COLOR_GRAY, false);
			}
			ry += 12;

			for (ResourceType rt : ResourceType.values()) {
				if (ry + lineH * 2 > bodyLimit) {
					break;
				}
				long prod = session.overallProduction(rt);
				long[] st = session.overallStorage(rt);
				int resCol = wynnResourceColor(rt);
				g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), x + 7, ry, 0f, 0f, 10, 10, 10, 10);
				g.drawString(this.font, "+" + prod + " " + rt.label() + " per Hour", x + 20, ry + 1, resCol, false);
				ry += lineH;
				g.drawString(this.font, st[0] + "/" + st[1] + " in storage", x + 20, ry, resCol, false);
				ry += lineH + 1;
			}

			ry += 4;
			if (ry + 10 <= bodyLimit) {
				g.drawString(this.font, "Overall Cost (per hour):", x + 7, ry, TerritoryManagementSession.COLOR_GRAY, false);
				ry += 12;
				for (ResourceType rt : ResourceType.values()) {
					if (ry + 10 > bodyLimit) {
						break;
					}
					drawOutputCostRow(g, rt, x, ry, session.overallProduction(rt), session.overallUsage(rt));
					ry += 11;
				}
			}
		}

		renderPredictedGuildOutputPanel(g, mouseX, mouseY, x, y + h + 4, w);
	}

	private void renderPredictedGuildOutputPanel(GuiGraphics g, int mouseX, int mouseY, int x, int y, int w) {
		int headerH = 18;
		if (y + headerH > mapBottom() - 6) {
			return;
		}
		int expandedH = 20 + 12 + 5 * 11 + 4 + 12 + 5 * 11 + 6;
		int maxH = Math.max(headerH, mapBottom() - 6 - y);
		int h = predictedOutputCollapsed ? headerH : Math.min(expandedH, maxH);
		outBottom = y + h;

		g.fill(x, y, x + w, y + h, 0xE80B100D);
		TerritoryMapScreen.drawRectOutline(g, x, y, x + w, y + h, 1, TerritoryMapScreen.PANEL_BORDER);
		boolean headerHover = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + headerH;
		if (headerHover) {
			g.fill(x + 1, y + 1, x + w - 1, y + headerH, 0x18FFFFFF);
		}

		g.drawString(this.font, "\u00A7lPredicted Output", x + 7, y + 5, 0xFFFFFFFF, false);
		String toggleStr = predictedOutputCollapsed ? "[+]" : "[-]";
		int toggleW = this.font.width(toggleStr);
		g.drawString(this.font, toggleStr, x + w - 7 - toggleW, y + 5, headerHover ? 0xFFFFFFFF : 0xFF8C948E, false);
		uiClickTargets.add(new ClickRect(x, y, x + w, y + headerH, () -> predictedOutputCollapsed = !predictedOutputCollapsed));
		if (predictedOutputCollapsed || h <= headerH + 14) {
			return;
		}
		g.fill(x + 1, y + headerH - 1, x + w - 1, y + headerH, 0x22FFFFFF);

		int bodyLimit = y + h - 4;
		int ry = y + 20;
		g.drawString(this.font, "Predicted resource output", x + 7, ry, TerritoryManagementSession.COLOR_GRAY, false);
		ry += 12;

		for (ResourceType rt : ResourceType.values()) {
			if (ry + 10 > bodyLimit) {
				return;
			}
			long prod = cachedPredictedProd[rt.ordinal()];
			g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), x + 7, ry - 1, 0f, 0f, 10, 10, 10, 10);
			g.drawString(this.font, "+" + prod + " " + rt.label() + " per Hour", x + 20, ry, wynnResourceColor(rt), false);
			ry += 11;
		}

		ry += 4;
		if (ry + 10 > bodyLimit) {
			return;
		}
		g.drawString(this.font, "Predicted Cost (per hour):", x + 7, ry, TerritoryManagementSession.COLOR_GRAY, false);
		ry += 12;
		for (ResourceType rt : ResourceType.values()) {
			if (ry + 10 > bodyLimit) {
				return;
			}
			drawOutputCostRow(g, rt, x, ry, cachedPredictedProd[rt.ordinal()], session.overallUsage(rt));
			ry += 11;
		}
	}

	private void drawOutputCostRow(GuiGraphics g, ResourceType rt, int x, int ry, long prod, long use) {
		int resCol = wynnResourceColor(rt);
		g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), x + 7, ry - 1, 0f, 0f, 10, 10, 10, 10);
		String pctStr = prod > 0L ? String.format(Locale.ROOT, "%.1f%%", (double) use / prod * 100.0) : "--";
		String costText = String.format(Locale.ROOT, "%.1fk %s (%s)", use / 1000.0, rt.label(), pctStr);
		g.drawString(this.font, costText, x + 20, ry, resCol, false);
		long delta = prod - use;
		String deltaStr = String.format(Locale.ROOT, " [%s%.1fk]", delta >= 0 ? "+" : "", delta / 1000.0);
		int deltaCol = delta >= 0 ? 0xFF5555FF : 0xFFFF5555;
		g.drawString(this.font, deltaStr, x + 20 + this.font.width(costText), ry, deltaCol, false);
	}

	/** Right fixed hovered territory info panel matching Wynntils' TerritoryManagementScreen.renderTerritoryTooltip. */
	private void renderRightTerritoryInfoPanel(GuiGraphics g, ManagedTerritory terr, MapTerritory poly, long now) {
		List<ResourceType> resList = new ArrayList<>(5);
		int resRows = 0;
		for (ResourceType rt : ResourceType.values()) {
			boolean hasGen = terr.generators().getOrDefault(rt, 0) != 0;
			boolean hasStore = terr.storage().containsKey(rt);
			if (hasGen || hasStore) {
				resList.add(rt);
				resRows += (hasGen ? 1 : 0) + (hasStore ? 1 : 0);
			}
		}

		List<Map.Entry<String, Integer>> defEntries = new ArrayList<>();
		List<Map.Entry<String, Integer>> bonusEntries = new ArrayList<>();
		for (Map.Entry<String, Integer> e : terr.upgrades().entrySet()) {
			if (e.getValue() == null || e.getValue() <= 0) {
				continue;
			}
			if (TerritoryManagementSession.DEFENSE_UPGRADES.contains(e.getKey())) {
				defEntries.add(e);
			} else {
				bonusEntries.add(e);
			}
		}

		long cdMs = TerritoryMapData.cooldownLeftMs(poly.acquiredMs(), now);
		boolean hasTreasury = terr.treasuryBonusPct() > 0f;
		boolean hasAlerts = !terr.alerts().isEmpty();

		int cardW = Math.min(Math.max(160, mapWidth() - 12), Math.max(224, Math.min(Math.max(224, mapWidth() / 2), this.font.width(terr.name()) + (terr.hq() ? 26 : 16))));
		int bodyH = 12 + resRows * 10 + (resRows > 0 ? 6 : 0) + 32 + (cdMs > 0L ? 10 : 0) + (hasTreasury ? 16 : 0) + (defEntries.isEmpty() ? 0 : 16 + defEntries.size() * 10) + (bonusEntries.isEmpty() ? 0 : 16 + bonusEntries.size() * 10) + (hasAlerts ? 16 + terr.alerts().size() * 10 : 0);
		int nameH = 20;
		int totalH = bodyH + nameH + 4;

		int left = Math.max(mapLeft() + 6, mapRight() - cardW - 6);
		int bottomCap = Math.max(panelsTopY + nameH + 34, mapBottom() - 54);
		int top = panelsTopY;
		if (top + totalH > bottomCap) {
			top = Math.max(panelsTopY, bottomCap - totalH);
		}
		int maxBodyH = Math.max(28, bottomCap - top - nameH - 4);
		bodyH = Math.min(bodyH, maxBodyH);
		int bodyLimit = top + bodyH - 4;

		g.fill(left, top, left + cardW, top + bodyH, 0xF00B100D);
		TerritoryMapScreen.drawRectOutline(g, left, top, left + cardW, top + bodyH, 1, TerritoryMapScreen.PANEL_BORDER);

		int ry = top + 7;
		for (ResourceType rt : resList) {
			int col = wynnResourceColor(rt);
			int gen = terr.generators().getOrDefault(rt, 0);
			int[] st = terr.storage().get(rt);
			boolean iconDrawn = false;
			if (gen != 0 && ry + 10 <= bodyLimit) {
				g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), left + 7, ry - 1, 0f, 0f, 10, 10, 10, 10);
				iconDrawn = true;
				g.drawString(this.font, "+" + gen + " " + rt.label() + " per Hour", left + 20, ry, col, false);
				ry += 10;
			}
			if (st != null && ry + 10 <= bodyLimit) {
				if (!iconDrawn) {
					g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), left + 7, ry - 1, 0f, 0f, 10, 10, 10, 10);
				}
				g.drawString(this.font, st[0] + "/" + st[1] + " " + rt.label() + " stored", left + 20, ry, col, false);
				ry += 10;
			}
		}
		if (resRows > 0) {
			ry += 6;
		}

		if (ry + 10 <= bodyLimit) {
			String defPrefix = "Territory Defences: ";
			String defVal = TerritoryMapData.formatTier(terr.defenceTier());
			g.drawString(this.font, defPrefix, left + 7, ry, TerritoryManagementSession.COLOR_GRAY, false);
			g.drawString(this.font, defVal, left + 7 + this.font.width(defPrefix), ry, TerritoryManagementSession.defenseDifficultyColor(terr.defenceTier()), false);
			ry += 10;
		}

		if (ry + 10 <= bodyLimit) {
			String heldPrefix = "Time Held: ";
			String heldVal = poly.acquiredMs() > 0L ? TerritoryMapData.formatHeld(now - poly.acquiredMs()) : "-";
			int heldCol = poly.acquiredMs() > 0L ? 0xFF55FF55 : TerritoryManagementSession.COLOR_GRAY;
			g.drawString(this.font, heldPrefix, left + 7, ry, TerritoryManagementSession.COLOR_GRAY, false);
			g.drawString(this.font, heldVal, left + 7 + this.font.width(heldPrefix), ry, heldCol, false);
			ry += 10;
		}

		if (cdMs > 0L && ry + 10 <= bodyLimit) {
			String cdPrefix = "Cooldown: ";
			g.drawString(this.font, cdPrefix, left + 7, ry, TerritoryManagementSession.COLOR_GRAY, false);
			g.drawString(this.font, TerritoryMapData.formatCountdown(cdMs), left + 7 + this.font.width(cdPrefix), ry, 0xFFE9C15E, false);
			ry += 10;
		}

		if (ry + 10 <= bodyLimit) {
			Integer hqHops = cachedHqDistances.get(terr.canonicalKey());
			Integer fastHops = hqHops == null ? cachedUnconstrainedHqDistances.get(terr.canonicalKey()) : null;
			drawTravelRow(g, left, ry, hqHops, fastHops);
			ry += 12;
		}

		if (hasTreasury && ry + 14 <= bodyLimit) {
			ry += 4;
			String tPre = "✦ Treasury Bonus: ";
			String tNum = String.format(Locale.ROOT, "%.1f%%", terr.treasuryBonusPct());
			String tTier = TerritoryManagementSession.treasuryTier(terr.treasuryBonusPct());
			int x1 = left + 7;
			g.drawString(this.font, tPre, x1, ry, 0xFFFF55FF, false);
			x1 += this.font.width(tPre);
			g.drawString(this.font, tNum, x1, ry, 0xFFFFFFFF, false);
			x1 += this.font.width(tNum);
			g.drawString(this.font, " (", x1, ry, TerritoryManagementSession.COLOR_GRAY, false);
			x1 += this.font.width(" (");
			g.drawString(this.font, TerritoryMapData.formatTier(tTier), x1, ry, TerritoryManagementSession.treasuryTierColor(tTier), false);
			x1 += this.font.width(TerritoryMapData.formatTier(tTier));
			g.drawString(this.font, ")", x1, ry, TerritoryManagementSession.COLOR_GRAY, false);
			ry += 12;
		}

		if (!defEntries.isEmpty() && ry + 14 <= bodyLimit) {
			ry += 4;
			g.drawString(this.font, "Defenses:", left + 7, ry, 0xFFFF55FF, false);
			ry += 10;
			ry = drawUpgradeLines(g, left, cardW, ry, bodyLimit, defEntries);
		}
		if (!bonusEntries.isEmpty() && ry + 14 <= bodyLimit) {
			ry += 4;
			g.drawString(this.font, "Bonuses:", left + 7, ry, 0xFFFF55FF, false);
			ry += 10;
			ry = drawUpgradeLines(g, left, cardW, ry, bodyLimit, bonusEntries);
		}
		if (hasAlerts && ry + 14 <= bodyLimit) {
			ry += 4;
			g.drawString(this.font, "Alerts:", left + 7, ry, 0xFFFF5555, false);
			ry += 10;
			for (String alert : terr.alerts()) {
				if (ry + 10 > bodyLimit) {
					break;
				}
				g.drawString(this.font, this.font.plainSubstrByWidth("- " + alert, cardW - 14), left + 7, ry, 0xFFFF5555, false);
				ry += 10;
			}
		}

		drawBottomNameBox(g, left, top + bodyH + 2, cardW, nameH, terr.name(), terr.hq());
	}

	private void renderRightUnownedTerritoryPanel(GuiGraphics g, MapTerritory poly, ActiveAttack atk, boolean captured) {
		List<ResourceType> resList = new ArrayList<>(5);
		int[] gens = new int[ResourceType.values().length];
		for (ResourceType rt : ResourceType.values()) {
			int gen = TerritoryMapData.baseProduction(poly, rt);
			gens[rt.ordinal()] = gen;
			if (gen > 0) {
				resList.add(rt);
			}
		}

		int resRows = resList.size();
		int cardW = Math.min(Math.max(160, mapWidth() - 12), Math.max(224, Math.min(Math.max(224, mapWidth() / 2), this.font.width(poly.name()) + 16)));
		int bodyH = 12 + resRows * 10 + (resRows > 0 ? 6 : 0) + 22;
		int nameH = 20;
		int totalH = bodyH + nameH + 4;

		int left = Math.max(mapLeft() + 6, mapRight() - cardW - 6);
		int bottomCap = Math.max(panelsTopY + nameH + 34, mapBottom() - 54);
		int top = panelsTopY;
		if (top + totalH > bottomCap) {
			top = Math.max(panelsTopY, bottomCap - totalH);
		}
		bodyH = Math.min(bodyH, Math.max(28, bottomCap - top - nameH - 4));
		int bodyLimit = top + bodyH - 4;

		g.fill(left, top, left + cardW, top + bodyH, 0xF00B100D);
		TerritoryMapScreen.drawRectOutline(g, left, top, left + cardW, top + bodyH, 1, TerritoryMapScreen.PANEL_BORDER);

		int ry = top + 7;
		for (ResourceType rt : resList) {
			if (ry + 10 > bodyLimit) {
				break;
			}
			g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), left + 7, ry - 1, 0f, 0f, 10, 10, 10, 10);
			g.drawString(this.font, "+" + gens[rt.ordinal()] + " " + rt.label() + " per Hour", left + 20, ry, wynnResourceColor(rt), false);
			ry += 10;
		}
		if (resRows > 0) {
			ry += 6;
		}

		if (ry + 10 <= bodyLimit) {
			String statusPrefix = "Status: ";
			String statusVal = captured ? "Captured (click to manage)" : ("\u2694 " + (atk != null && !atk.timeText().isEmpty() ? atk.timeText() : "Under Attack"));
			int statusCol = captured ? TerritoryManagementSession.COLOR_SELECTED : TerritoryMapScreen.ATTACK_RED;
			g.drawString(this.font, statusPrefix, left + 7, ry, TerritoryManagementSession.COLOR_GRAY, false);
			g.drawString(this.font, statusVal, left + 7 + this.font.width(statusPrefix), ry, statusCol, false);
			ry += 10;
		}

		if (ry + 10 <= bodyLimit) {
			Integer projHops = TerritoryManagementSession.projectedTravelHops(poly, cachedHqDistances);
			Integer fastHops = projHops == null ? cachedUnconstrainedHqDistances.get(TerritoryManagementSession.normalizeKey(poly.name())) : null;
			drawTravelRow(g, left, ry, projHops, fastHops);
		}

		drawBottomNameBox(g, left, top + bodyH + 2, cardW, nameH, poly.name(), false);
	}

	private void drawTravelRow(GuiGraphics g, int left, int ry, Integer ownedHops, Integer unconstrainedHops) {
		String travelPrefix = "Travel: ";
		String travelVal = TerritoryManagementSession.formatTravelTime(ownedHops, unconstrainedHops);
		int travelCol = ownedHops == null ? TerritoryManagementSession.COLOR_DISCONNECTED : (ownedHops == 0 ? TerritoryManagementSession.COLOR_HQ : 0xFF55FFFF);
		g.drawString(this.font, travelPrefix, left + 7, ry, TerritoryManagementSession.COLOR_GRAY, false);
		g.drawString(this.font, travelVal, left + 7 + this.font.width(travelPrefix), ry, travelCol, false);
	}

	private void drawBottomNameBox(GuiGraphics g, int left, int nameTop, int cardW, int nameH, String name, boolean hq) {
		g.fill(left, nameTop, left + cardW, nameTop + nameH, 0xF5111814);
		TerritoryMapScreen.drawRectOutline(g, left, nameTop, left + cardW, nameTop + nameH, 1, TerritoryMapScreen.PANEL_BORDER);
		if (hq) {
			g.blit(RenderPipelines.GUI_TEXTURED, TerritoryMapScreen.HQ_ICON, left + cardW - 16, nameTop + 5, 0f, 0f, 10, 10, 10, 10);
		}
		g.drawString(this.font, name, left + 7, nameTop + 6, 0xFFFFFFFF, true);
	}

	private int drawUpgradeLines(GuiGraphics g, int left, int cardW, int ry, int bodyLimit, List<Map.Entry<String, Integer>> entries) {
		for (Map.Entry<String, Integer> e : entries) {
			if (ry + 10 > bodyLimit) {
				break;
			}
			String lv = " [Lv. " + e.getValue() + "]";
			String name = this.font.plainSubstrByWidth("- " + e.getKey(), cardW - 16 - this.font.width(lv));
			g.drawString(this.font, name, left + 7, ry, TerritoryManagementSession.COLOR_GRAY, false);
			g.drawString(this.font, lv, left + 7 + this.font.width(name), ry, 0xFF555555, false);
			ry += 10;
		}
		return ry;
	}

	private static int wynnResourceColor(ResourceType rt) {
		return switch (rt) {
			case EMERALD -> 0xFF55FF55;
			case ORE -> 0xFFFFFFFF;
			case WOOD -> 0xFFFFAA00;
			case FISH -> 0xFF55FFFF;
			case CROP -> 0xFFFFFF55;
		};
	}

	private void clickBack() {
		if (session.isSelectionMode()) {
			TerritoryManagementSession.clearPendingAppliedLoadout();
			TerritoryGuideController.clearPendingBatch();
		}
		clearBackRedirectState();
		clearExternalManageFallback();
		clickSlot(TerritoryManagementSession.SLOT_BACK);
	}

	private void clickPrimaryAction() {
		if (session.isSelectionMode()) {
			if (session.applyState() == ApplyState.CONFIRMED) {
				appliedConfirmed = true;
				TerritoryPreset.TerritoryLoadout loadout = TerritoryManagementSession.consumePendingAppliedLoadout();
				if (loadout == null) {
					loadout = TerritoryGuideController.pendingBatchLoadout();
				}
				if (loadout != null) {
					TerritoryManagementSession.recordLoadoutApplication(session.liveSelectedNames(), loadout);
				}
				TerritoryGuideController.commitPendingBatch();
			}
			clickSlot(TerritoryManagementSession.SLOT_APPLY);
			return;
		}
		clickSlot(TerritoryManagementSession.SLOT_LOADOUTS);
	}

	private void clickSlot(int containerSlot) {
		Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
		if (mc.player == null || mc.gameMode == null || menu == null) {
			return;
		}
		mc.gameMode.handleInventoryMouseClick(menu.containerId, containerSlot, 0, ClickType.PICKUP, mc.player);
	}

	private boolean isInsideMapViewport(double mx, double my) {
		return mx >= mapLeft() && mx <= mapRight() && my >= mapTop() && my <= mapBottom();
	}

	private boolean isMouseOverChrome(double mouseX, double mouseY, boolean presetsOn) {
		if (presetsOn && (TerritoryMenuPanel.isDropdownOpen() || (mouseX >= presetBarX && mouseX <= presetBarX + presetBarW && mouseY >= presetBarY && mouseY <= presetBarY + presetBarH))) {
			return true;
		}
		if (mouseX >= toolbarLeftX && mouseX <= toolbarLeftX + toolbarW && mouseY >= toolbarTopY && mouseY <= toolbarBottomY) {
			return true;
		}
		if (showOutputPanel && mouseX >= outLeft && mouseX <= outRight && mouseY >= outTop && mouseY <= outBottom) {
			return true;
		}
		if (mouseX >= mapRight() - 30 && mouseY >= mapBottom() - 52) {
			return true;
		}
		return false;
	}

	private RenderPair findPairAtScreen(double screenX, double screenY) {
		if (!isInsideMapViewport(screenX, screenY)) {
			return null;
		}
		double wx = camX + screenX / camScale;
		double wz = camZ + screenY / camScale;
		String searchFilter = currentSearchFilter();
		for (RenderPair pair : cachedPairs) {
			if (!matchesTerritoryFilter(pair.managed(), searchFilter, filterAlertsOnly)) {
				continue;
			}
			MapTerritory p = pair.poly();
			if (wx >= p.minX() && wx <= p.maxX() && wz >= p.minZ() && wz <= p.maxZ()) {
				return pair;
			}
		}
		return null;
	}

	private void forceRefresh() {
		TerritoryManagementSession.clearRecentUpgradeChanges();
		pendingCommandFallbackName = null;
		pendingCommandFallbackTick = Long.MAX_VALUE;
		session.requestForceRefresh(menu != null ? menu.getItems() : null);
		TerritoryMapService.requestRefresh(true);
		cachedDataVersion = -1;
		cachedGuideVersion = -1;
	}

	private void activateTerritory(RenderPair hit) {
		if (!session.isSelectionMode() && (pendingCommandFallbackName != null || session.hasPendingManageAction())) {
			return;
		}
		TerritoryMapScreen.playClickSound();
		String name = hit.managed().name();
		if (!session.isSelectionMode()) {
			TerritoryGuideController.setLastSelectedTerritory(name);
			Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
			var conn = mc != null ? mc.getConnection() : null;
			if (conn != null && !isWarActive()) {
				String safeName = TerritoryMapData.sanitizeText(TerritoryManagementSession.cleanHoverName(name), 96);
				if (!safeName.isEmpty()) {
					conn.sendCommand("guild territory " + safeName);
					pendingCommandFallbackName = name;
					pendingCommandFallbackTick = tickCounter + COMMAND_FALLBACK_DELAY_TICKS;
					return;
				}
			}
		}
		session.requestTerritoryClick(name, this::clickSlot);
	}

	private MapTerritory findCapturedPolyAtScreen(double screenX, double screenY) {
		if (session.isSelectionMode() || snapshot == null || !isInsideMapViewport(screenX, screenY) || isMouseOverChrome(screenX, screenY, arePresetsActive() && !presetBarCollapsed)) {
			return null;
		}
		Map<String, String> captured = TerritoryManagementSession.recentCaptures(System.currentTimeMillis());
		if (captured.isEmpty()) {
			return null;
		}
		double wx = camX + screenX / camScale;
		double wz = camZ + screenY / camScale;
		for (Map.Entry<String, String> entry : captured.entrySet()) {
			if (session.byKey(entry.getKey()) != null) {
				continue;
			}
			MapTerritory p = polyByKey.get(entry.getKey());
			if (p == null) {
				p = findPolyByName(entry.getValue());
			}
			if (p != null && wx >= p.minX() && wx <= p.maxX() && wz >= p.minZ() && wz <= p.maxZ()) {
				return p;
			}
		}
		return null;
	}

	private void activateCapturedTerritory(MapTerritory poly) {
		if (poly == null || session.isSelectionMode() || pendingCommandFallbackName != null || session.hasPendingManageAction()) {
			return;
		}
		TerritoryMapScreen.playClickSound();
		String name = poly.name();
		TerritoryGuideController.setLastSelectedTerritory(name);
		Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
		var conn = mc != null ? mc.getConnection() : null;
		if (conn != null && !isWarActive()) {
			String safeName = TerritoryMapData.sanitizeText(TerritoryManagementSession.cleanHoverName(name), 96);
			if (!safeName.isEmpty()) {
				conn.sendCommand("guild territory " + safeName);
			}
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		double mx = event.x();
		double my = event.y();

		if (arePresetsActive() && !presetBarCollapsed) {
			if (!TerritoryMenuPanel.handleDockedMouseClick(this, presetBarX, presetBarY, presetBarW, mx, my, event.button(), session.currentLoadouts(), this::focusGuideTargets)) {
				cachedGuideVersion = -1;
				return true;
			}
		}

		for (int i = uiClickTargets.size() - 1; i >= 0; i--) {
			ClickRect target = uiClickTargets.get(i);
			if (target.contains(mx, my) && (target.anyButton() || event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT)) {
				TerritoryMapScreen.playClickSound();
				target.handler().onClick(event.button(), event.hasShiftDown(), event.hasControlDown());
				return true;
			}
		}

		if (searchBox != null && searchBox.isMouseOver(mx, my)) {
			searchBox.setFocused(true);
			return searchBox.mouseClicked(event, doubleClick);
		}
		if (searchBox != null) {
			searchBox.setFocused(false);
		}

		if (event.button() == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && isInsideMapViewport(mx, my)) {
			RenderPair hit = findPairAtScreen(mx, my);
			if (hit != null) {
				TerritoryMapScreen.runCompassCommand(hit.poly().centerX(), hit.poly().centerZ());
				return true;
			}
		}

		// Right-click opens/toggles territory directly (exact Wynntils TerritoryManagementScreen behavior)
		if (event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT && isInsideMapViewport(mx, my)) {
			RenderPair hit = findPairAtScreen(mx, my);
			if (hit != null) {
				activateTerritory(hit);
				return true;
			}
			MapTerritory capHit = findCapturedPolyAtScreen(mx, my);
			if (capHit != null) {
				activateCapturedTerritory(capHit);
				return true;
			}
		}

		if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT && isInsideMapViewport(mx, my)) {
			flying = false;
			draggingMap = true;
			dragMoved = false;
			pressX = mx;
			pressY = my;
			lastDragX = mx;
			lastDragY = my;
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (draggingMap && event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
			double mx = event.x();
			double my = event.y();
			if (!dragMoved && Math.hypot(mx - pressX, my - pressY) > TerritoryMapScreen.TAP_SLOP_PX) {
				dragMoved = true;
			}
			if (dragMoved) {
				userMovedCamera = true;
				float cx = camX + viewCenterX() / camScale - (float) (mx - lastDragX) / camScale;
				float cz = camZ + viewCenterY() / camScale - (float) (my - lastDragY) / camScale;
				setCenter(cx, cz, camScale);
			}
			lastDragX = mx;
			lastDragY = my;
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (draggingMap && event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
			draggingMap = false;
			if (!dragMoved) {
				RenderPair hit = findPairAtScreen(event.x(), event.y());
				if (hit != null) {
					activateTerritory(hit);
				} else {
					MapTerritory capHit = findCapturedPolyAtScreen(event.x(), event.y());
					if (capHit != null) {
						activateCapturedTerritory(capHit);
					}
				}
			}
			return true;
		}
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double dx, double dy) {
		if (!isInsideMapViewport(mouseX, mouseY)) {
			return false;
		}
		flying = false;
		userMovedCamera = true;
		float nextScale = TerritoryMapScreen.clamp(camScale * (float) Math.exp(dy * 0.16), TerritoryMapScreen.MIN_SCALE, TerritoryMapScreen.MAX_SCALE);
		float wx = camX + (float) mouseX / camScale;
		float wz = camZ + (float) mouseY / camScale;
		setCenter(wx - (float) mouseX / nextScale + viewCenterX() / nextScale, wz - (float) mouseY / nextScale + viewCenterY() / nextScale, nextScale);
		return true;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (searchBox != null && searchBox.isFocused()) {
			if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
				searchBox.setFocused(false);
				return true;
			}
			if (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER) {
				flyToFirstSearchMatch();
				searchBox.setFocused(false);
				return true;
			}
			return searchBox.keyPressed(event);
		}
		switch (event.key()) {
			case GLFW.GLFW_KEY_1 -> {
				infoMode = InfoMode.DEFENSE;
				return true;
			}
			case GLFW.GLFW_KEY_2 -> {
				infoMode = InfoMode.PRODUCTION;
				return true;
			}
			case GLFW.GLFW_KEY_3 -> {
				infoMode = InfoMode.TREASURY;
				return true;
			}
			case GLFW.GLFW_KEY_4 -> {
				infoMode = InfoMode.SEEKING;
				return true;
			}
			case GLFW.GLFW_KEY_BACKSPACE -> {
				clickBack();
				return true;
			}
			case GLFW.GLFW_KEY_O -> {
				showOutputPanel = !showOutputPanel;
				return true;
			}
			case GLFW.GLFW_KEY_T -> {
				showRoutes = !showRoutes;
				return true;
			}
			case GLFW.GLFW_KEY_H -> {
				userMovedCamera = true;
				centerOnHq(true);
				return true;
			}
			case GLFW.GLFW_KEY_F -> {
				userMovedCamera = true;
				fitGuildTerritories(true);
				return true;
			}
			case GLFW.GLFW_KEY_R -> {
				forceRefresh();
				return true;
			}
			case GLFW.GLFW_KEY_P -> {
				if (canUsePresets()) {
					togglePresets();
					return true;
				}
			}
			case GLFW.GLFW_KEY_EQUAL, GLFW.GLFW_KEY_KP_ADD -> {
				zoomBy(1.6f);
				return true;
			}
			case GLFW.GLFW_KEY_MINUS, GLFW.GLFW_KEY_KP_SUBTRACT -> {
				zoomBy(1.0f / 1.6f);
				return true;
			}
			default -> {
			}
		}
		InputConstants.Key key = InputConstants.getKey(event);
		if (TerritoryMapScreen.isMovementKey(key)) {
			KeyMapping.set(key, true);
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean keyReleased(KeyEvent event) {
		if (searchBox == null || !searchBox.isFocused()) {
			InputConstants.Key key = InputConstants.getKey(event);
			if (TerritoryMapScreen.isMovementKey(key)) {
				KeyMapping.set(key, false);
				return true;
			}
		}
		return super.keyReleased(event);
	}

	@Override
	public boolean charTyped(CharacterEvent event) {
		if (searchBox != null && searchBox.isFocused()) {
			return searchBox.charTyped(event);
		}
		return super.charTyped(event);
	}

	private void flyToFirstSearchMatch() {
		String q = currentSearchFilter();
		if (q.isEmpty()) {
			return;
		}
		List<RenderPair> matches = new ArrayList<>();
		for (RenderPair p : cachedPairs) {
			if (matchesTerritoryFilter(p.managed(), q, filterAlertsOnly)) {
				matches.add(p);
			}
		}
		matches.sort(Comparator.comparingInt(p -> p.managed().name().length()));
		if (!matches.isEmpty()) {
			userMovedCamera = true;
			MapTerritory poly = matches.get(0).poly();
			flyToRect(poly.minX(), poly.minZ(), poly.maxX(), poly.maxZ(), 2.4f, true);
		}
	}

	private void zoomBy(float factor) {
		userMovedCamera = true;
		float cx = camX + viewCenterX() / camScale;
		float cz = camZ + viewCenterY() / camScale;
		flyTo(cx, cz, TerritoryMapScreen.clamp(camScale * factor, TerritoryMapScreen.MIN_SCALE, TerritoryMapScreen.MAX_SCALE), true, 220L);
	}

	private void setCenter(float cx, float cz, float scale) {
		float x = TerritoryMapScreen.clamp(cx, TerritoryMapData.MAP_X, TerritoryMapData.MAP_X + TerritoryMapData.MAP_W);
		float z = TerritoryMapScreen.clamp(cz, TerritoryMapData.MAP_Z, TerritoryMapData.MAP_Z + TerritoryMapData.MAP_H);
		camScale = scale;
		camX = x - viewCenterX() / scale;
		camZ = z - viewCenterY() / scale;
	}

	private void flyToRect(int minX, int minZ, int maxX, int maxZ, float maxScale, boolean animate) {
		if (this.width <= 0 || this.height <= 0) {
			return;
		}
		float scaleX = (mapWidth() - 96f) / Math.max(1, maxX - minX);
		float scaleZ = (mapHeight() - 96f) / Math.max(1, maxZ - minZ);
		float scale = TerritoryMapScreen.clamp(Math.min(scaleX, scaleZ), TerritoryMapScreen.MIN_SCALE, maxScale);
		flyTo((minX + maxX) / 2f, (minZ + maxZ) / 2f, scale, animate, 380L);
	}

	private void flyTo(float cx, float cz, float scale, boolean animate, long durationMs) {
		if (!animate) {
			flying = false;
			setCenter(cx, cz, scale);
			return;
		}
		flyFromCx = camX + viewCenterX() / camScale;
		flyFromCz = camZ + viewCenterY() / camScale;
		flyFromScale = camScale;
		flyToCx = cx;
		flyToCz = cz;
		flyToScale = scale;
		flyStartNs = System.nanoTime();
		flyDurationNs = durationMs * 1_000_000L;
		flying = true;
	}

	private void stepFlight() {
		if (!flying) {
			return;
		}
		float raw = (float) (System.nanoTime() - flyStartNs) / Math.max(1f, flyDurationNs);
		if (raw >= 1f) {
			flying = false;
			setCenter(flyToCx, flyToCz, flyToScale);
			return;
		}
		float eased = 1f - (float) Math.pow(1.0 - raw, 3.0);
		setCenter(flyFromCx + (flyToCx - flyFromCx) * eased, flyFromCz + (flyToCz - flyFromCz) * eased, flyFromScale + (flyToScale - flyFromScale) * eased);
	}

	@Override
	public void onClose() {
		clearBackRedirectState();
		clearExternalManageFallback();
		Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
		if (mc.player != null && menu != null && mc.player.containerMenu == menu) {
			mc.player.closeContainer();
		} else {
			super.onClose();
		}
	}

	@Override
	public void removed() {
		super.removed();
		TerritoryMapScreen.syncMovementKeyHolds();
		TerritoryMenuPanel.closeDropdown();
		if (session.isSelectionMode() && !appliedConfirmed) {
			TerritoryGuideController.clearPendingBatch();
		}
		TerritoryMapService.noteMapUsed();
		TerritoryMapTexture.scheduleRelease();
	}
}
