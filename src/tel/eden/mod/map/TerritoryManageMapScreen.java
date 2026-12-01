package tel.eden.mod.map;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;
import tel.eden.mod.EdenModClient;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.gui.TerritoryMenuPanel;
import tel.eden.mod.gui.TerritoryUpgradeGuideOverlay;
import tel.eden.mod.map.TerritoryManagementSession.ApplyState;
import tel.eden.mod.map.TerritoryManagementSession.BonusHighlight;
import tel.eden.mod.map.TerritoryManagementSession.ConnectionType;
import tel.eden.mod.map.TerritoryManagementSession.InfoMode;
import tel.eden.mod.map.TerritoryManagementSession.ManagedTerritory;
import tel.eden.mod.map.TerritoryMapData.MapTerritory;
import tel.eden.mod.map.TerritoryMapData.ResourceType;
import tel.eden.mod.map.TerritoryMapData.TerritoryMapSnapshot;
import tel.eden.mod.map.TerritoryMapData.TierFilter;
import tel.eden.mod.war.eco.TerritoryGuideController;
import tel.eden.mod.war.eco.TerritoryGuideController.ActionType;
import tel.eden.mod.war.eco.TerritoryGuideController.GuideStep;

/**
 * Custom guild territory management map screen mirroring Wynntils' container protocol
 * ({@code <Guild>: Territories} and {@code Select Territories}) inside Eden Map's layout.
 */
public final class TerritoryManageMapScreen extends Screen {
	private static final String WYNNTILS_SCREEN_CLASS = "com.wynntils.screens.territorymanagement.TerritoryManagementScreen";
	private static final long SHIFT_BYPASS_WINDOW_MS = 1_500L;
	private static final float DETAIL_ZOOM = 1.35f;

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

	private static boolean hasSavedCamera = false;
	private static float savedCenterX;
	private static float savedCenterZ;
	private static float savedScale;
	private static java.util.UUID savedCameraAccount;
	private static TierFilter defenseFilter = TierFilter.OFF;
	private static TierFilter treasuryFilter = TierFilter.OFF;
	private static InfoMode infoMode = InfoMode.DEFENSE;
	private static long lastShiftClickMs = 0L;

	public static void noteShiftClick() {
		lastShiftClickMs = System.currentTimeMillis();
	}

	public static void resetSavedState() {
		hasSavedCamera = false;
		savedCameraAccount = null;
		defenseFilter = TierFilter.OFF;
		treasuryFilter = TierFilter.OFF;
		infoMode = InfoMode.DEFENSE;
		lastShiftClickMs = 0L;
	}

	/** Block Wynntils from replacing this screen while EdenMod's toggle is enabled. */
	public static boolean shouldCancelWynntilsScreen(Minecraft mc, Screen incoming) {
		if (incoming == null || mc == null || !(mc.screen instanceof TerritoryManageMapScreen)) {
			return false;
		}
		EdenModClient mod = EdenModClient.instance();
		if (mod == null || mod.config() == null || !mod.config().customTerritoryManagementScreen) {
			return false;
		}
		return WYNNTILS_SCREEN_CLASS.equals(incoming.getClass().getName());
	}

	/** Return a replacement management screen when enabled (unless bypassed via Shift). */
	public static Screen interceptScreen(Minecraft mc, Screen incoming) {
		EdenModClient mod = EdenModClient.instance();
		if (mod == null || mod.config() == null || !mod.config().customTerritoryManagementScreen) {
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
		if (consumeShiftBypass(mc)) {
			return null;
		}
		return new TerritoryManageMapScreen(cs.getMenu(), title, mod);
	}

	private static boolean consumeShiftBypass(Minecraft mc) {
		boolean shiftedClick = System.currentTimeMillis() - lastShiftClickMs <= SHIFT_BYPASS_WINDOW_MS;
		lastShiftClickMs = 0L;
		Window win = mc != null ? mc.getWindow() : null;
		boolean keyHeld = win != null && (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT_SHIFT) || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_RIGHT_SHIFT));
		return shiftedClick || keyHeld;
	}

	private final AbstractContainerMenu menu;
	private final String strippedTitle;
	private final EdenModClient mod;
	private final TerritoryManagementSession session;

	private TerritoryMapSnapshot snapshot;
	private final Map<String, MapTerritory> polyByKey = new HashMap<>();
	private Map<String, ConnectionType> cachedConnections = Map.of();
	private int cachedConnTerrCount = -1;
	private TerritoryMapSnapshot cachedConnSnapshot = null;

	private float camX;
	private float camZ;
	private float camScale = 0.1f;
	private boolean fitted = false;
	private boolean saveCameraOnClose = false;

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
	private boolean economyOpen = false;
	private boolean appliedConfirmed = false;
	private long tickCounter = 0L;
	private String hoveredKey = null;

	private EditBox searchBox;
	private final List<ClickRect> uiClickTargets = new ArrayList<>();
	private int econLeft;
	private int econTop;
	private int econRight;
	private int econBottom;
	private int legendLeft;
	private int legendTop;
	private int legendRight;
	private int legendBottom;
	private int toolbarBottomY;
	private int actionBtnX = -1;
	private int actionBtnY = -1;
	private int actionBtnW = 0;
	private int actionBtnH = 0;
	private int tipX = -1;
	private int tipY = -1;
	private String tipTitle = null;
	private int tipTitleColor = 0xFFFFFFFF;
	private String tipStatus = null;
	private int tipStatusColor = 0xFFFFFFFF;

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
		if (menu != null) {
			this.session.onContainerContent(menu.getItems());
		}
		if (TerritoryMapService.snapshot() == null) {
			TerritoryMapService.requestRefresh(false);
		}
	}

	public void onContainerContent(int containerId, List<ItemStack> items) {
		if (menu == null || containerId != menu.containerId) {
			return;
		}
		session.onContainerContent(items);
		invalidateConnections();
		tryInitialFit();
	}

	public void onContainerSlot(int containerId, int slot, ItemStack stack) {
		if (menu == null || containerId != menu.containerId) {
			return;
		}
		session.onContainerSlot(slot, stack);
		invalidateConnections();
		tryInitialFit();
	}

	private void invalidateConnections() {
		cachedConnTerrCount = -1;
	}

	@Override
	protected void init() {
		super.init();
		TerritoryMapScreen.syncMovementKeyHolds();
		syncSnapshot();

		if (this.searchBox == null) {
			this.searchBox = new EditBox(this.font, mapLeft() + 10, mapTop() + 10, 120, 14, Component.literal("Search territories"));
			this.searchBox.setBordered(false);
			this.searchBox.setMaxLength(48);
			this.searchBox.setHint(Component.literal("Filter territory...").withStyle(ChatFormatting.DARK_GRAY));
		}
		this.addWidget(this.searchBox);
		tryInitialFit();
	}

	@Override
	public void tick() {
		super.tick();
		tickCounter++;
		syncSnapshot();
		session.tick(tickCounter, this::clickSlot);
		tryInitialFit();

		if (searchBox != null && searchBox.isFocused()) {
			TerritoryMapScreen.releaseMovementKeys();
		} else {
			TerritoryMapScreen.syncMovementKeyHolds();
		}
		TerritoryMapService.noteMapUsed();
	}

	private void syncSnapshot() {
		TerritoryMapSnapshot latest = TerritoryMapService.snapshot();
		if (latest != null && latest != snapshot) {
			snapshot = latest;
			polyByKey.clear();
			for (MapTerritory t : latest.territories()) {
				polyByKey.put(TerritoryManagementSession.normalizeKey(t.name()), t);
			}
			invalidateConnections();
		}
	}

	private Map<String, ConnectionType> connections() {
		int size = session.territories().size();
		if (cachedConnTerrCount == size && cachedConnSnapshot == snapshot && !cachedConnections.isEmpty()) {
			return cachedConnections;
		}
		cachedConnections = TerritoryManagementSession.computeConnections(session.territories(), snapshot);
		cachedConnTerrCount = size;
		cachedConnSnapshot = snapshot;
		return cachedConnections;
	}

	private void tryInitialFit() {
		if (fitted || this.width <= 0 || this.height <= 0 || polyByKey.isEmpty()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		java.util.UUID account = mc.player != null ? mc.player.getUUID() : null;
		if (hasSavedCamera && account != null && account.equals(savedCameraAccount)) {
			setCenter(savedCenterX, savedCenterZ, TerritoryMapScreen.clamp(savedScale, TerritoryMapScreen.MIN_SCALE, TerritoryMapScreen.MAX_SCALE));
			fitted = true;
			saveCameraOnClose = true;
			return;
		}
		if (!session.isInitialLoadFinished() && session.territories().isEmpty()) {
			return;
		}
		// Focus HQ if known once initial load completes (or fit all loaded territories).
		fitGuildTerritories(false);
	}

	private void fitGuildTerritories(boolean animate) {
		if (animate) {
			saveCameraOnClose = true;
		}
		int minX = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		MapTerritory hqPoly = null;
		for (ManagedTerritory mt : session.territories()) {
			MapTerritory poly = polyByKey.get(mt.canonicalKey());
			if (poly == null) {
				continue;
			}
			if (mt.hq()) {
				hqPoly = poly;
			}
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
		float cx = hqPoly != null ? hqPoly.centerX() : (minX + maxX) / 2f;
		float cz = hqPoly != null ? hqPoly.centerZ() : (minZ + maxZ) / 2f;
		flyTo(cx, cz, fitScale, animate, 380L);
		fitted = true;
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

		String searchFilter = searchBox != null ? searchBox.getValue().trim().toLowerCase(Locale.ROOT) : "";
		List<RenderPair> pairs = new ArrayList<>();
		for (ManagedTerritory mtItem : session.territories()) {
			MapTerritory poly = polyByKey.get(mtItem.canonicalKey());
			if (poly != null) {
				pairs.add(new RenderPair(mtItem, poly));
			}
		}

		// Trade routes only between managed territories
		if (showRoutes && !pairs.isEmpty()) {
			Map<String, RenderPair> pairMap = new HashMap<>(pairs.size() * 2);
			for (RenderPair p : pairs) {
				pairMap.put(p.managed().canonicalKey(), p);
			}
			for (RenderPair p : pairs) {
				for (String linkName : p.poly().links()) {
					String otherKey = TerritoryManagementSession.normalizeKey(linkName);
					if (p.managed().canonicalKey().compareTo(otherKey) >= 0) {
						continue;
					}
					RenderPair other = pairMap.get(otherKey);
					if (other == null) {
						continue;
					}
					float ax = (p.poly().centerX() - camX) * camScale;
					float az = (p.poly().centerZ() - camZ) * camScale;
					float bx = (other.poly().centerX() - camX) * camScale;
					float bz = (other.poly().centerZ() - camZ) * camScale;
					TerritoryMapScreen.drawLine(g, ax, az, bx, bz, 1.4f, TerritoryMapScreen.ROUTE_COLOR);
				}
			}
		}

		Map<String, ConnectionType> conns = connections();
		BridgeConfig cfg = mod != null ? mod.config() : null;
		boolean presetsOn = cfg != null && cfg.presetsEnabled();
		GuideStep step = presetsOn ? TerritoryGuideController.evaluate(session.currentLoadouts(), session.liveSelectedNames(), strippedTitle, session.isSelectionMode()) : GuideStep.NONE;
		List<String> guideTargets = (step.action() == ActionType.SELECT_TERRITORIES || step.action() == ActionType.OPEN_TERRITORY) ? step.targetTerritories() : List.of();

		RenderPair hoveredPair = null;
		boolean detail = camScale >= Math.max(fitScale, TerritoryMapScreen.MIN_SCALE) * DETAIL_ZOOM;
		for (RenderPair pair : pairs) {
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

			boolean matches = matchesFilters(terr, poly, searchFilter);
			int borderColor = session.borderColor(terr, conns.get(terr.canonicalKey()));
			if (!matches) {
				TerritoryMapScreen.drawRectOutline(g, x1, y1, x2, y2, 1, 0x24FFFFFF);
				continue;
			}

			List<BonusHighlight> bonuses = TerritoryManagementSession.bonusHighlights(terr);
			if (!bonuses.isEmpty()) {
				drawStripedFill(g, x1, y1, x2, y2, bonuses);
			} else {
				g.fill(x1, y1, x2, y2, TerritoryMapData.argb(borderColor, 72));
			}

			boolean isHovered = terr.canonicalKey().equals(hoveredKey);
			int thickness = (terr.hq() || isHovered || (session.isSelectionMode() && (terr.selected() || session.isPendingToggle(terr.name())))) ? 2 : 1;
			TerritoryMapScreen.drawRectOutline(g, x1, y1, x2, y2, thickness, isHovered ? 0xFFFFFFFF : borderColor);

			if (!guideTargets.isEmpty() && matchesGuideTarget(guideTargets, terr.name())) {
				TerritoryUpgradeGuideOverlay.renderTargetPulse(g, x1, y1, Math.max(4, x2 - x1), Math.max(4, y2 - y1));
			}

			drawTerritoryLabel(g, terr, poly, sx, sy, sw, sh, detail, borderColor);
		}

		TerritoryMapScreen.drawPlayerCursor(g, camX, camZ, camScale, ml, mt, mr, mb);

		uiClickTargets.clear();
		renderToolbar(g, mouseX, mouseY, presetsOn, step);
		renderEconomyPanel(g, mouseX, mouseY);
		if (cfg == null || cfg.territoryManagementLegend) {
			renderLegend(g, mouseX, mouseY, pairs, conns);
		}
		if (!session.isInitialLoadFinished()) {
			String loadMsg = "Loading territories (page " + (session.currentPage() + 1) + ")...";
			int lw = this.font.width(loadMsg) + 12;
			int lx = (ml + mr - lw) / 2;
			int ly = toolbarBottomY + 6;
			g.fill(lx, ly, lx + lw, ly + 16, TerritoryMapScreen.PANEL_BG);
			TerritoryMapScreen.drawRectOutline(g, lx, ly, lx + lw, ly + 16, 1, TerritoryMapScreen.PANEL_BORDER);
			g.drawString(this.font, loadMsg, lx + 6, ly + 4, 0xFFE9C15E, false);
		}

		g.disableScissor();
		TerritoryMapScreen.drawFramedBorder(g, frameLeft(), frameTop(), frameRight(), frameBottom());

		if (presetsOn) {
			TerritoryMenuPanel.renderHudBar(this, g, mouseX, mouseY, step);
		}

		hoveredPair = findPairAtScreen(mouseX, mouseY, pairs);
		hoveredKey = hoveredPair != null && !isMouseOverChrome(mouseX, mouseY, presetsOn) ? hoveredPair.managed().canonicalKey() : null;
		if (hoveredKey != null) {
			renderHoverTooltip(g, mouseX, mouseY, hoveredPair.managed(), hoveredPair.poly(), conns.get(hoveredKey));
		} else if (tipTitle != null) {
			renderToolbarTooltip(g);
		}
	}

	private void drawStripedFill(GuiGraphics g, int x1, int y1, int x2, int y2, List<BonusHighlight> bonuses) {
		int n = bonuses.size();
		int totalW = Math.max(1, x2 - x1);
		for (int i = 0; i < n; i++) {
			int sx1 = x1 + (totalW * i) / n;
			int sx2 = i == n - 1 ? x2 : x1 + (totalW * (i + 1)) / n;
			if (sx2 > sx1) {
				g.fill(sx1, y1, sx2, y2, TerritoryMapData.argb(bonuses.get(i).rgb(), 110));
			}
		}
	}

	private void drawTerritoryLabel(GuiGraphics g, ManagedTerritory terr, MapTerritory poly, float sx, float sy, float sw, float sh, boolean detail, int borderColor) {
		float cx = sx + sw / 2f;
		float cy = sy + sh / 2f;
		if (terr.hq() && sw >= 10f && sh >= 10f) {
			int hqY = detail && sh >= 26f ? Math.round(sy + 2) : Math.round(cy - 5);
			g.blit(RenderPipelines.GUI_TEXTURED, TerritoryMapScreen.HQ_ICON, Math.round(cx - 5), hqY, 0f, 0f, 10, 10, 10, 10);
		}
		if (!detail && !terr.hq() && (!session.isSelectionMode() || (!terr.selected() && !session.isPendingToggle(terr.name())))) {
			return;
		}
		String primary = null;
		int primaryColor = borderColor;
		switch (infoMode) {
			case DEFENSE -> {
				primary = shortTier(terr.defenceTier());
				primaryColor = TerritoryMapData.defenceColorRgb(terr.defenceTier());
			}
			case PRODUCTION -> {
				List<ResourceType> icons = poly.producedIcons();
				if (!icons.isEmpty() && icons.size() * 11 <= sw - 2f && sh >= 12f) {
					int rowW = icons.size() * 10 + (icons.size() - 1) * 2;
					float ix = cx - rowW / 2f;
					int iy = Math.round(cy - 5);
					for (ResourceType rt : icons) {
						g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), Math.round(ix), iy, 0f, 0f, 10, 10, 10, 10);
						ix += 12;
					}
					return;
				}
				int em = terr.generators().getOrDefault(ResourceType.EMERALD, 0);
				if (em > 0) {
					primary = "+" + TerritoryMapData.formatCompact(em);
					primaryColor = TerritoryMapData.argb(ResourceType.EMERALD.rgb(), 255);
				}
			}
			case TREASURY -> {
				if (terr.treasuryBonusPct() >= 0f) {
					primary = String.format(Locale.ROOT, "%.0f%%", terr.treasuryBonusPct());
					primaryColor = TerritoryMapData.treasuryColorRgb(TerritoryManagementSession.treasuryTier(terr.treasuryBonusPct()));
				}
			}
			case SEEKING -> {
				List<BonusHighlight> bonuses = TerritoryManagementSession.bonusHighlights(terr);
				if (!bonuses.isEmpty()) {
					StringBuilder sb = new StringBuilder();
					for (BonusHighlight bh : bonuses) {
						if (!sb.isEmpty()) {
							sb.append(' ');
						}
						sb.append(bh.code()).append(terr.upgrades().getOrDefault(bh.canonicalUpgrade(), 0));
					}
					primary = sb.toString();
					primaryColor = bonuses.get(0).rgb();
				}
			}
		}

		if (session.isSelectionMode() && (terr.selected() || session.isPendingToggle(terr.name()))) {
			String mark = session.isPendingToggle(terr.name()) ? "\u2026" : "\u2714";
			int markColor = session.isPendingToggle(terr.name()) ? TerritoryManagementSession.COLOR_PENDING : TerritoryManagementSession.COLOR_SELECTED;
			if (sw >= 12f && sh >= 12f) {
				g.drawString(this.font, mark, Math.round(sx + sw - 9), Math.round(sy + 2), markColor, true);
			}
		}
		if (primary != null && !primary.isEmpty()) {
			int w = this.font.width(primary);
			if (w <= sw - 3f && sh >= 12f) {
				int ty = Math.round(terr.hq() && sh >= 26f ? cy + 1 : cy - 4);
				g.drawString(this.font, primary, Math.round(cx - w / 2f), ty, primaryColor, true);
			}
		}
	}

	private boolean matchesFilters(ManagedTerritory terr, MapTerritory poly, String searchFilter) {
		String defTier = terr.defenceTier() != null ? terr.defenceTier() : poly.defence();
		if (!defenseFilter.matches(defTier)) {
			return false;
		}
		String tresTier = terr.treasuryBonusPct() >= 0f ? TerritoryManagementSession.treasuryTier(terr.treasuryBonusPct()) : poly.treasury();
		if (!treasuryFilter.matches(tresTier)) {
			return false;
		}
		if (!searchFilter.isEmpty() && !terr.name().toLowerCase(Locale.ROOT).contains(searchFilter)) {
			return false;
		}
		return true;
	}

	private void renderToolbar(GuiGraphics g, int mouseX, int mouseY, boolean presetsOn, GuideStep step) {
		tipTitle = null;
		int x = mapLeft() + TerritoryMapScreen.TOOLBAR_PAD;
		int y = presetsOn ? Math.max(mapTop() + TerritoryMapScreen.TOOLBAR_PAD, 32) : mapTop() + TerritoryMapScreen.TOOLBAR_PAD;
		toolbarBottomY = y + TerritoryMapScreen.TOOLBAR_H;

		String infoLabel = "Info: " + infoMode.label();
		String defLabel = defenseFilter.buttonText("Def");
		String tresLabel = treasuryFilter.buttonText("Tres");
		boolean legendOn = mod == null || mod.config() == null || mod.config().territoryManagementLegend;
		String actionLabel = session.isSelectionMode() ? applyButtonLabel() : "Loadouts";

		int backW = this.font.width("Back") + 14;
		int infoW = this.font.width(infoLabel) + 12;
		int defW = this.font.width(defLabel) + 12;
		int tresW = this.font.width(tresLabel) + 12;
		int routesW = this.font.width("Routes") + 12;
		int legendW = this.font.width("Legend") + 12;
		int fitW = this.font.width("Fit") + 12;
		int actionW = this.font.width(actionLabel) + 14;

		int fixedW = 4 + backW + 5 + 6 + infoW + 5 + defW + 5 + tresW + 5 + routesW + 5 + legendW + 5 + fitW + 5 + actionW + 4;
		int availW = Math.max(260, mapWidth() - TerritoryMapScreen.TOOLBAR_PAD * 2);
		int searchW = Math.max(70, Math.min(130, availW - fixedW));
		int totalW = Math.min(mapWidth() - TerritoryMapScreen.TOOLBAR_PAD * 2, fixedW + searchW);

		g.fill(x, y, x + totalW, y + TerritoryMapScreen.TOOLBAR_H, TerritoryMapScreen.PANEL_BG);
		TerritoryMapScreen.drawRectOutline(g, x, y, x + totalW, y + TerritoryMapScreen.TOOLBAR_H, 1, TerritoryMapScreen.PANEL_BORDER);

		int bx = x + 4;
		int by = y + 3;
		bx = addButton(g, bx, by, backW, 18, "Back", false, 0xFFEF5F5F, mouseX, mouseY, (btn, s, c) -> clickBack());

		g.fill(bx, by, bx + searchW, by + 18, 0x14FFFFFF);
		TerritoryMapScreen.drawRectOutline(g, bx, by, bx + searchW, by + 18, 1, 0x28FFFFFF);
		searchBox.setX(bx + 4);
		searchBox.setY(by + 5);
		searchBox.setWidth(searchW - 8);
		searchBox.render(g, mouseX, mouseY, 0f);
		bx += searchW + 5;

		bx = addButton(g, bx, by, infoW, 18, infoLabel, true, 0xFF60AAD6, mouseX, mouseY, (btn, s, c) -> infoMode = infoMode.step(btn != GLFW.GLFW_MOUSE_BUTTON_RIGHT));

		int defAccent = defenseFilter.enabled() ? TerritoryMapData.defenceColorRgb(defenseFilter.level().name()) : 0xFF60AAD6;
		if (mouseX >= bx && mouseX <= bx + defW && mouseY >= by && mouseY <= by + 18) {
			setTooltip(bx, toolbarBottomY + 4, "Defense Filter", 0xFF60AAD6, defenseFilter.statusText(), defenseFilter.enabled() ? defAccent : 0xFFB0B8B3);
		}
		bx = addButton(g, bx, by, defW, 18, defLabel, defenseFilter.enabled(), defAccent, mouseX, mouseY, (btn, s, c) -> defenseFilter = defenseFilter.cycle(btn == GLFW.GLFW_MOUSE_BUTTON_LEFT, btn == GLFW.GLFW_MOUSE_BUTTON_MIDDLE, s, c));

		int tresAccent = treasuryFilter.enabled() ? TerritoryMapData.treasuryColorRgb(treasuryFilter.level().name()) : TerritoryMapScreen.GOLD_COLOR;
		if (mouseX >= bx && mouseX <= bx + tresW && mouseY >= by && mouseY <= by + 18) {
			setTooltip(bx, toolbarBottomY + 4, "Treasury Filter", TerritoryMapScreen.GOLD_COLOR, treasuryFilter.statusText(), treasuryFilter.enabled() ? tresAccent : 0xFFB0B8B3);
		}
		bx = addButton(g, bx, by, tresW, 18, tresLabel, treasuryFilter.enabled(), tresAccent, mouseX, mouseY, (btn, s, c) -> treasuryFilter = treasuryFilter.cycle(btn == GLFW.GLFW_MOUSE_BUTTON_LEFT, btn == GLFW.GLFW_MOUSE_BUTTON_MIDDLE, s, c));

		bx = addButton(g, bx, by, routesW, 18, "Routes", showRoutes, TerritoryMapScreen.BRAND_GREEN, mouseX, mouseY, (btn, s, c) -> showRoutes = !showRoutes);
		bx = addButton(g, bx, by, legendW, 18, "Legend", legendOn, TerritoryMapScreen.BRAND_GREEN, mouseX, mouseY, (btn, s, c) -> {
			if (mod != null && mod.config() != null) {
				mod.config().territoryManagementLegend = !mod.config().territoryManagementLegend;
				mod.config().save();
			}
		});
		bx = addButton(g, bx, by, fitW, 18, "Fit", false, TerritoryMapScreen.BRAND_GREEN, mouseX, mouseY, (btn, s, c) -> fitGuildTerritories(true));

		actionBtnX = bx;
		actionBtnY = by;
		actionBtnW = actionW;
		actionBtnH = 18;
		int actionColor = session.isSelectionMode() ? applyAccentColor() : TerritoryMapScreen.GOLD_COLOR;
		boolean actionActive = !session.isSelectionMode() || session.applyState() != ApplyState.DISABLED;
		addButton(g, bx, by, actionW, 18, actionLabel, actionActive, actionColor, mouseX, mouseY, (btn, s, c) -> clickPrimaryAction());

		if (step.action() == ActionType.CLICK_LOADOUTS_BUTTON || step.action() == ActionType.DOUBLE_CLICK_APPLY_BUTTON) {
			TerritoryUpgradeGuideOverlay.renderTargetPulse(g, actionBtnX, actionBtnY, actionBtnW, actionBtnH);
			if (step.action() == ActionType.DOUBLE_CLICK_APPLY_BUTTON) {
				String msg = "\u00A7aConfirm Selection \u2714";
				g.drawString(this.font, msg, Math.min(actionBtnX, mapRight() - this.font.width(msg) - 4), toolbarBottomY + 4, 0xFF55FF55, true);
			}
		}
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

	private int addButton(GuiGraphics g, int x, int y, int w, int h, String label, boolean active, int accent, int mouseX, int mouseY, ClickHandler handler) {
		boolean hover = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
		int fillColor = hover ? (active ? TerritoryMapData.argb(accent, 0x3D) : 0x2EFFFFFF) : (active ? TerritoryMapData.argb(accent, 0x2B) : 0x16FFFFFF);
		int borderColor = active ? TerritoryMapData.argb(accent, 0x8C) : (hover ? 0x66FFFFFF : 0x33FFFFFF);
		int textColor = active ? accent : (hover ? 0xFFFFFFFF : 0xFFD0D8D3);
		g.fill(x, y, x + w, y + h, fillColor);
		TerritoryMapScreen.drawRectOutline(g, x, y, x + w, y + h, 1, borderColor);
		g.drawString(this.font, label, x + 6, y + 5, textColor, false);
		uiClickTargets.add(new ClickRect(x, y, x + w, y + h, true, handler));
		return x + w + 5;
	}

	private void renderEconomyPanel(GuiGraphics g, int mouseX, int mouseY) {
		int x = mapLeft() + 6;
		int bottom = mapBottom() - 6;
		if (!economyOpen) {
			long netEm = session.overallProduction(ResourceType.EMERALD) - session.overallUsage(ResourceType.EMERALD);
			String label = "Economy (" + session.territories().size() + ") " + (netEm >= 0 ? "+" : "") + TerritoryMapData.formatCompact(netEm) + " E/h \u25B2";
			int w = Math.min(mapWidth() - 12, this.font.width(label) + 12);
			int h = 18;
			int y = bottom - h;
			econLeft = x;
			econTop = y;
			econRight = x + w;
			econBottom = bottom;
			boolean hover = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= bottom;
			g.fill(x, y, x + w, bottom, hover ? 0xF0151E19 : 0xEB0B100D);
			TerritoryMapScreen.drawRectOutline(g, x, y, x + w, bottom, 1, hover ? 0x55FFFFFF : TerritoryMapScreen.PANEL_BORDER);
			g.drawString(this.font, label, x + 6, y + 5, 0xFFE8ECE9, false);
			uiClickTargets.add(new ClickRect(x, y, x + w, bottom, () -> economyOpen = true));
			return;
		}

		int w = Math.min(258, mapWidth() - 12);
		int headerH = 18;
		int rowH = 14;
		int h = headerH + 6 + ResourceType.values().length * rowH + 14;
		int y = bottom - h;
		econLeft = x;
		econTop = y;
		econRight = x + w;
		econBottom = bottom;

		g.fill(x, y, x + w, bottom, 0xF00B100D);
		TerritoryMapScreen.drawRectOutline(g, x, y, x + w, bottom, 1, TerritoryMapScreen.PANEL_BORDER);
		String title = "Guild Economy (" + session.territories().size() + " terr)";
		g.drawString(this.font, title, x + 7, y + 5, 0xFFE8ECE9, false);
		String collapse = "\u25BC";
		boolean hHover = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + headerH;
		g.drawString(this.font, collapse, x + w - 13, y + 5, hHover ? 0xFFFFFFFF : 0xFFB0B8B3, false);
		uiClickTargets.add(new ClickRect(x, y, x + w, y + headerH, () -> economyOpen = false));
		g.fill(x + 1, y + headerH, x + w - 1, y + headerH + 1, TerritoryMapScreen.PANEL_BORDER);

		int ry = y + headerH + 4;
		g.drawString(this.font, "STORAGE", x + 7, ry, 0xFF707A74, false);
		g.drawString(this.font, "PROD / USE", x + w - 7 - this.font.width("PROD / USE"), ry, 0xFF707A74, false);
		ry += 11;
		for (ResourceType rt : ResourceType.values()) {
			long prod = session.overallProduction(rt);
			long use = session.overallUsage(rt);
			long[] st = session.overallStorage(rt);
			int resColor = TerritoryMapData.argb(rt.rgb(), 255);
			g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), x + 7, ry - 1, 0f, 0f, 10, 10, 10, 10);

			int barX = x + 20;
			int barW = 46;
			g.fill(barX, ry + 2, barX + barW, ry + 6, 0xFF232B26);
			float ratio = st[1] > 0 ? TerritoryMapScreen.clamp((float) st[0] / (float) st[1], 0f, 1f) : 0f;
			int fillW = st[0] > 0 ? Math.max(2, Math.round(barW * ratio)) : 0;
			if (fillW > 0) {
				g.fill(barX, ry + 2, barX + fillW, ry + 6, resColor);
			}
			String storeText = TerritoryMapData.formatCompact(st[0]) + "/" + TerritoryMapData.formatCompact(st[1]);
			g.drawString(this.font, storeText, barX + barW + 5, ry, 0xFFD0D8D3, false);

			String rateText = "+" + TerritoryMapData.formatCompact(prod) + " / -" + TerritoryMapData.formatCompact(use);
			int rateColor = prod >= use ? TerritoryMapScreen.BRAND_GREEN : TerritoryMapScreen.ATTACK_RED;
			g.drawString(this.font, rateText, x + w - 7 - this.font.width(rateText), ry, rateColor, false);
			ry += rowH;
		}
	}

	private void renderLegend(GuiGraphics g, int mouseX, int mouseY, List<RenderPair> pairs, Map<String, ConnectionType> conns) {
		int[] connCounts = new int[ConnectionType.values().length];
		int[] bonusCounts = new int[BonusHighlight.values().length];
		for (RenderPair pair : pairs) {
			ConnectionType ct = conns.getOrDefault(pair.managed().canonicalKey(), ConnectionType.CONNECTED);
			connCounts[ct.ordinal()]++;
			for (BonusHighlight bh : TerritoryManagementSession.bonusHighlights(pair.managed())) {
				bonusCounts[bh.ordinal()]++;
			}
		}

		List<Object[]> entries = new ArrayList<>();
		for (ConnectionType ct : ConnectionType.values()) {
			if (connCounts[ct.ordinal()] > 0) {
				entries.add(new Object[]{ct.rgb(), ct.label(), connCounts[ct.ordinal()]});
			}
		}
		for (BonusHighlight bh : BonusHighlight.values()) {
			if (bonusCounts[bh.ordinal()] > 0) {
				entries.add(new Object[]{bh.rgb(), bh.shortName(), bonusCounts[bh.ordinal()]});
			}
		}
		if (entries.isEmpty()) {
			return;
		}

		int w = 132;
		int rowH = 11;
		int h = 18 + entries.size() * rowH;
		int x = mapRight() - w - 6;
		int y = toolbarBottomY + 6;
		legendLeft = x;
		legendTop = y;
		legendRight = x + w;
		legendBottom = y + h;

		g.fill(x, y, x + w, y + h, 0xDF0B100D);
		TerritoryMapScreen.drawRectOutline(g, x, y, x + w, y + h, 1, TerritoryMapScreen.PANEL_BORDER);
		g.drawString(this.font, "Highlight Legend", x + 6, y + 4, 0xFFB0B8B3, false);

		int ry = y + 15;
		for (Object[] entry : entries) {
			int col = (Integer) entry[0];
			String name = (String) entry[1];
			String cnt = String.valueOf(entry[2]);
			g.fill(x + 6, ry + 1, x + 13, ry + 8, col);
			g.drawString(this.font, name, x + 17, ry, 0xFFE8ECE9, false);
			g.drawString(this.font, cnt, x + w - 6 - this.font.width(cnt), ry, 0xFF8C948E, false);
			ry += rowH;
		}
	}

	private void renderHoverTooltip(GuiGraphics g, int mouseX, int mouseY, ManagedTerritory terr, MapTerritory poly, ConnectionType conn) {
		List<ResourceType> resList = new ArrayList<>();
		for (ResourceType rt : ResourceType.values()) {
			if (terr.storage().containsKey(rt) || terr.generators().containsKey(rt)) {
				resList.add(rt);
			}
		}
		List<Map.Entry<String, Integer>> upEntries = new ArrayList<>(terr.upgrades().entrySet());
		int maxUpgrades = Math.min(8, upEntries.size());
		int alertRows = Math.min(3, terr.alerts().size());

		int cardW = 214;
		int cardH = 56 + (resList.isEmpty() ? 0 : 14 + resList.size() * 12) + (maxUpgrades > 0 ? 14 + maxUpgrades * 11 : 0) + (alertRows > 0 ? 14 + alertRows * 11 : 0) + 14;
		int left = mouseX + 14;
		int top = mouseY + 14;
		if (left + cardW > this.width - 8) {
			left = mouseX - cardW - 14;
		}
		if (top + cardH > this.height - 8) {
			top = Math.max(8, this.height - cardH - 8);
		}
		left = Math.max(8, left);

		g.fill(left, top, left + cardW, top + cardH, 0xF00B100D);
		TerritoryMapScreen.drawRectOutline(g, left, top, left + cardW, top + cardH, 1, TerritoryMapScreen.PANEL_BORDER);

		String title = this.font.plainSubstrByWidth(terr.name(), cardW - (terr.hq() ? 26 : 14));
		g.drawString(this.font, title, left + 7, top + 6, 0xFFFFFFFF, false);
		if (terr.hq()) {
			g.blit(RenderPipelines.GUI_TEXTURED, TerritoryMapScreen.HQ_ICON, left + cardW - 18, top + 5, 0f, 0f, 10, 10, 10, 10);
		}
		ConnectionType ct = conn != null ? conn : ConnectionType.CONNECTED;
		g.drawString(this.font, ct.label(), left + 7, top + 17, ct.rgb(), false);

		int ry = top + 30;
		g.drawString(this.font, "Defence", left + 7, ry, 0xFF8C948E, false);
		String defVal = TerritoryMapData.formatTier(terr.defenceTier());
		g.drawString(this.font, defVal, left + cardW - 7 - this.font.width(defVal), ry, TerritoryMapData.defenceColorRgb(terr.defenceTier()), false);
		ry += 11;

		g.drawString(this.font, "Treasury", left + 7, ry, 0xFF8C948E, false);
		String tresVal = terr.treasuryBonusPct() >= 0f ? String.format(Locale.ROOT, "%.1f%%", terr.treasuryBonusPct()) : "\u2014";
		int tresCol = terr.treasuryBonusPct() >= 0f ? TerritoryMapData.treasuryColorRgb(TerritoryManagementSession.treasuryTier(terr.treasuryBonusPct())) : 0xFF8C948E;
		g.drawString(this.font, tresVal, left + cardW - 7 - this.font.width(tresVal), ry, tresCol, false);
		ry += 13;

		if (!resList.isEmpty()) {
			g.fill(left + 7, ry, left + cardW - 7, ry + 1, TerritoryMapScreen.PANEL_BORDER);
			ry += 4;
			g.drawString(this.font, "STORAGE", left + 7, ry, 0xFF707A74, false);
			g.drawString(this.font, "PER HOUR", left + cardW - 7 - this.font.width("PER HOUR"), ry, 0xFF707A74, false);
			ry += 10;
			int innerW = cardW - 14;
			for (ResourceType rt : resList) {
				int[] st = terr.storage().getOrDefault(rt, new int[]{0, 0});
				int gen = terr.generators().getOrDefault(rt, 0);
				int resColor = TerritoryMapData.argb(rt.rgb(), 255);
				g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), left + 7, ry - 1, 0f, 0f, 10, 10, 10, 10);
				int rightEdge = left + 7 + innerW;
				int storageRight = rightEdge - 42;
				int barX = left + 21;
				int barW = Math.max(22, storageRight - 58 - barX);
				g.fill(barX, ry + 2, barX + barW, ry + 6, 0xFF232B26);
				float ratio = st[1] > 0 ? TerritoryMapScreen.clamp((float) st[0] / (float) st[1], 0f, 1f) : 0f;
				int fillW = st[0] > 0 ? Math.max(2, Math.round(barW * ratio)) : 0;
				if (fillW > 0) {
					g.fill(barX, ry + 2, barX + fillW, ry + 6, resColor);
				}
				String sStr = TerritoryMapData.formatCompact(st[0]);
				String mStr = "/" + TerritoryMapData.formatCompact(st[1]);
				g.drawString(this.font, sStr, storageRight - this.font.width(mStr) - this.font.width(sStr), ry, 0xFFE8ECE9, false);
				g.drawString(this.font, mStr, storageRight - this.font.width(mStr), ry, 0xFF707A74, false);
				String gStr = gen > 0 ? "+" + TerritoryMapData.formatCompact(gen) : "\u2014";
				g.drawString(this.font, gStr, rightEdge - this.font.width(gStr), ry, gen > 0 ? resColor : 0xFF555E59, false);
				ry += 12;
			}
		}

		if (maxUpgrades > 0) {
			g.fill(left + 7, ry, left + cardW - 7, ry + 1, TerritoryMapScreen.PANEL_BORDER);
			ry += 4;
			g.drawString(this.font, "UPGRADES", left + 7, ry, 0xFF707A74, false);
			ry += 10;
			for (int i = 0; i < maxUpgrades; i++) {
				Map.Entry<String, Integer> e = upEntries.get(i);
				g.drawString(this.font, this.font.plainSubstrByWidth(e.getKey(), cardW - 44), left + 7, ry, 0xFFD0D8D3, false);
				String lv = "Lv." + e.getValue();
				g.drawString(this.font, lv, left + cardW - 7 - this.font.width(lv), ry, 0xFFE9C15E, false);
				ry += 11;
			}
		}

		if (alertRows > 0) {
			g.fill(left + 7, ry, left + cardW - 7, ry + 1, TerritoryMapScreen.PANEL_BORDER);
			ry += 4;
			g.drawString(this.font, "ALERTS", left + 7, ry, 0xFFFF5A5A, false);
			ry += 10;
			for (int i = 0; i < alertRows; i++) {
				g.drawString(this.font, this.font.plainSubstrByWidth("! " + terr.alerts().get(i), cardW - 14), left + 7, ry, 0xFFFF8A8A, false);
				ry += 11;
			}
		}

		String hint = session.isSelectionMode() ? "Left-click: Toggle | Mid-click: Compass" : "Left-click: Manage | Mid-click: Compass";
		g.drawString(this.font, hint, left + 7, top + cardH - 12, 0xFF707A74, false);
	}

	private void setTooltip(int x, int y, String title, int titleColor, String status, int statusColor) {
		this.tipX = x;
		this.tipY = y;
		this.tipTitle = title;
		this.tipTitleColor = titleColor;
		this.tipStatus = status;
		this.tipStatusColor = statusColor;
	}

	private void renderToolbarTooltip(GuiGraphics g) {
		String l2 = "Left/Right click to cycle tier.";
		String l3 = "Hold SHIFT higher, CTRL lower, Mid off.";
		String l4 = "Current: ";
		int w = Math.max(Math.max(this.font.width(tipTitle), this.font.width(l2)), Math.max(this.font.width(l3), this.font.width(l4 + tipStatus))) + 14;
		int h = 52;
		int x = Math.max(8, Math.min(tipX, this.width - w - 8));
		g.fill(x, tipY, x + w, tipY + h, 0xF20B100D);
		TerritoryMapScreen.drawRectOutline(g, x, tipY, x + w, tipY + h, 1, TerritoryMapScreen.PANEL_BORDER);
		g.drawString(this.font, tipTitle, x + 7, tipY + 6, tipTitleColor, false);
		g.drawString(this.font, l2, x + 7, tipY + 17, 0xFFADB5B0, false);
		g.drawString(this.font, l3, x + 7, tipY + 28, 0xFFADB5B0, false);
		g.drawString(this.font, l4, x + 7, tipY + 39, 0xFFADB5B0, false);
		g.drawString(this.font, tipStatus, x + 7 + this.font.width(l4), tipY + 39, tipStatusColor, false);
	}

	private void clickBack() {
		if (session.isSelectionMode()) {
			TerritoryGuideController.clearPendingBatch();
		}
		saveCameraNow();
		clickSlot(TerritoryManagementSession.SLOT_BACK);
	}

	private void clickPrimaryAction() {
		if (session.isSelectionMode()) {
			if (session.applyState() == ApplyState.CONFIRMED) {
				appliedConfirmed = true;
				TerritoryGuideController.commitPendingBatch();
			}
			clickSlot(TerritoryManagementSession.SLOT_LOADOUTS_OR_APPLY);
			return;
		}
		saveCameraNow();
		clickSlot(TerritoryManagementSession.SLOT_LOADOUTS_OR_APPLY);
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
		if (presetsOn && (mouseY <= 30 || TerritoryMenuPanel.isDropdownOpen())) {
			return true;
		}
		if (mouseY >= toolbarBottomY - TerritoryMapScreen.TOOLBAR_H && mouseY <= toolbarBottomY) {
			return true;
		}
		if (mouseX >= econLeft && mouseX <= econRight && mouseY >= econTop && mouseY <= econBottom) {
			return true;
		}
		if ((mod == null || mod.config() == null || mod.config().territoryManagementLegend) && mouseX >= legendLeft && mouseX <= legendRight && mouseY >= legendTop && mouseY <= legendBottom) {
			return true;
		}
		return false;
	}

	private RenderPair findPairAtScreen(double screenX, double screenY, List<RenderPair> pairs) {
		if (!isInsideMapViewport(screenX, screenY)) {
			return null;
		}
		double wx = camX + screenX / camScale;
		double wz = camZ + screenY / camScale;
		for (RenderPair pair : pairs) {
			MapTerritory p = pair.poly();
			if (wx >= p.minX() && wx <= p.maxX() && wz >= p.minZ() && wz <= p.maxZ()) {
				return pair;
			}
		}
		return null;
	}

	private List<RenderPair> currentPairs() {
		List<RenderPair> list = new ArrayList<>();
		for (ManagedTerritory mt : session.territories()) {
			MapTerritory poly = polyByKey.get(mt.canonicalKey());
			if (poly != null) {
				list.add(new RenderPair(mt, poly));
			}
		}
		return list;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		double mx = event.x();
		double my = event.y();

		BridgeConfig cfg = mod != null ? mod.config() : null;
		if (cfg != null && cfg.presetsEnabled()) {
			if (!TerritoryMenuPanel.handleMouseClick(this, mx, my, event.button(), session.currentLoadouts())) {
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
			RenderPair hit = findPairAtScreen(mx, my, currentPairs());
			if (hit != null) {
				TerritoryMapScreen.runCompassCommand(hit.poly().centerX(), hit.poly().centerZ());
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
				saveCameraOnClose = true;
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
				RenderPair hit = findPairAtScreen(event.x(), event.y(), currentPairs());
				if (hit != null) {
					TerritoryMapScreen.playClickSound();
					saveCameraNow();
					if (!session.isSelectionMode()) {
						TerritoryGuideController.setLastSelectedTerritory(hit.managed().name());
					}
					session.requestTerritoryClick(hit.managed().name(), this::clickSlot);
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
		saveCameraOnClose = true;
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
		if (event.key() == GLFW.GLFW_KEY_EQUAL || event.key() == GLFW.GLFW_KEY_KP_ADD) {
			zoomBy(1.6f);
			return true;
		}
		if (event.key() == GLFW.GLFW_KEY_MINUS || event.key() == GLFW.GLFW_KEY_KP_SUBTRACT) {
			zoomBy(1.0f / 1.6f);
			return true;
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
		String q = searchBox != null ? searchBox.getValue().trim().toLowerCase(Locale.ROOT) : "";
		if (q.isEmpty()) {
			return;
		}
		List<RenderPair> matches = new ArrayList<>();
		for (RenderPair p : currentPairs()) {
			if (p.managed().name().toLowerCase(Locale.ROOT).contains(q)) {
				matches.add(p);
			}
		}
		matches.sort(Comparator.comparingInt(p -> p.managed().name().length()));
		if (!matches.isEmpty()) {
			MapTerritory poly = matches.get(0).poly();
			flyToRect(poly.minX(), poly.minZ(), poly.maxX(), poly.maxZ(), 2.4f, true);
		}
	}

	private void zoomBy(float factor) {
		saveCameraOnClose = true;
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

	private void saveCameraNow() {
		if (this.width <= 0 || this.height <= 0 || camScale <= 0f) {
			return;
		}
		savedCenterX = TerritoryMapScreen.clamp(flying ? flyToCx : (camX + viewCenterX() / camScale), TerritoryMapData.MAP_X, TerritoryMapData.MAP_X + TerritoryMapData.MAP_W);
		savedCenterZ = TerritoryMapScreen.clamp(flying ? flyToCz : (camZ + viewCenterY() / camScale), TerritoryMapData.MAP_Z, TerritoryMapData.MAP_Z + TerritoryMapData.MAP_H);
		savedScale = TerritoryMapScreen.clamp(flying ? flyToScale : camScale, TerritoryMapScreen.MIN_SCALE, TerritoryMapScreen.MAX_SCALE);
		Minecraft mc = Minecraft.getInstance();
		if (mc != null && mc.player != null) {
			savedCameraAccount = mc.player.getUUID();
		}
		hasSavedCamera = true;
		saveCameraOnClose = true;
	}

	@Override
	public void onClose() {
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
		if (saveCameraOnClose) {
			saveCameraNow();
		}
		if (session.isSelectionMode() && !appliedConfirmed) {
			TerritoryGuideController.clearPendingBatch();
		}
		TerritoryMapService.noteMapUsed();
		TerritoryMapTexture.scheduleRelease();
	}

	private static boolean matchesGuideTarget(List<String> targets, String name) {
		String clean = TerritoryGuideController.canonicalTerritoryName(name);
		for (String t : targets) {
			if (clean.equalsIgnoreCase(TerritoryGuideController.canonicalTerritoryName(t))) {
				return true;
			}
		}
		return false;
	}

	private static String shortTier(String tier) {
		if (tier == null) {
			return "";
		}
		return switch (tier) {
			case "VERY_LOW" -> "V.Low";
			case "LOW" -> "Low";
			case "MEDIUM" -> "Med";
			case "HIGH" -> "High";
			case "VERY_HIGH" -> "V.High";
			default -> "";
		};
	}
}
