package tel.eden.mod.map;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.PlayerSkin;
import org.lwjgl.glfw.GLFW;
import tel.eden.mod.EdenModClient;
import tel.eden.mod.gui.EdenBackdrop;
import tel.eden.mod.map.TerritoryMapData.BestRouteInfo;
import tel.eden.mod.map.TerritoryMapData.ColorMode;
import tel.eden.mod.map.TerritoryMapData.MapGuild;
import tel.eden.mod.map.TerritoryMapData.MapResource;
import tel.eden.mod.map.TerritoryMapData.MapSeason;
import tel.eden.mod.map.TerritoryMapData.MapTerritory;
import tel.eden.mod.map.TerritoryMapData.QueueCostBreakdown;
import tel.eden.mod.map.TerritoryMapData.ResourceType;
import tel.eden.mod.map.TerritoryMapData.SeasonStanding;
import tel.eden.mod.map.TerritoryMapData.SpatialGrid;
import tel.eden.mod.map.TerritoryMapData.TerritoryMapSnapshot;
import tel.eden.mod.map.TerritoryMapData.TierFilter;
import tel.eden.mod.map.TerritoryMapData.TowerEstimate;
import tel.eden.mod.net.WarGoer;
import tel.eden.mod.net.WarQueuer;
import tel.eden.mod.util.PlayerSkinResolver;
import tel.eden.mod.war.AttackTimerMenu;
import tel.eden.mod.war.AttackTimerMenu.ActiveAttack;

/**
 * Interactive Wynncraft territory map screen modeled after EdenWeb's territory map
 * with Wynntils-style in-game shortcuts ({@code Shift+Right-Click} to manage,
 * {@code Middle-Click} for compass, and live player cursor).
 */
public final class TerritoryMapScreen extends Screen implements EdenBackdrop {
	static final Identifier HQ_ICON = Identifier.parse("edenmod:textures/map/icons/hq.png");
	static final float MIN_SCALE = 0.04f;
	static final float MAX_SCALE = 6.0f;
	private static final float DETAIL_ZOOM = 1.5f;
	private static final float DEFAULT_PLAYER_ZOOM = 0.75f;
	private static final float[] TAG_SCALES = {1.0f, 0.85f, 0.7f, 0.55f};
	static final double TAP_SLOP_PX = 6.0;
	private static final long DOUBLE_TAP_MS = 300L;
	private static final long POLL_INTERVAL_MS = 15_000L;

	static final int MAP_MARGIN = 14;
	static final int FRAME_THICKNESS = 4;
	static final int TOOLBAR_PAD = 6;
	static final int TOOLBAR_H = 24;
	private static final int INSPECT_W = 206;
	private static final int LEADERBOARD_ROWS = 25;
	static final int PANEL_BG = 0xE60B100D;
	static final int PANEL_BORDER = 0x26FFFFFF;
	static final int BRAND_GREEN = 0xFF46C67E;
	static final int GOLD_COLOR = 0xFFE9C15E;
	static final int ATTACK_RED = 0xFFFF5A5A;
	private static final int WAR_BORDER_GREEN = 0xFF44FF44;
	private static final int WAR_BORDER_RED = 0xFFFF5050;
	private static final int WAR_HEAD_SIZE = 10;
	private static final int WAR_HEAD_GAP = 2;
	private static final int WAR_MAX_GOING = 5;
	static final int ROUTE_COLOR = 0x990A100C;

	private enum LeaderboardTab {
		TERRITORIES, SEASON_SR
	}

	private record Edge(MapTerritory a, MapTerritory b) {
	}

	private record SearchOption(boolean isGuild, String key, String label, String detail) {
	}

	private record MapHeadBox(int x1, int y1, int x2, int y2, List<String> lines) {
		boolean contains(double x, double y) {
			return x >= x1 && x <= x2 && y >= y1 && y <= y2;
		}
	}

	private record AttackClickBox(int x1, int y1, int x2, int y2, ActiveAttack attack) {
		boolean contains(double x, double y) {
			return x >= x1 && x <= x2 && y >= y1 && y <= y2;
		}
	}

	@FunctionalInterface
	private interface ClickHandler {
		void onClick(int button, boolean shift, boolean ctrl);
	}

	private record ClickRect(int x1, int y1, int x2, int y2, boolean anyButton, ClickHandler handler) {
		ClickRect(int x1, int y1, int x2, int y2, Runnable action) {
			this(x1, y1, x2, y2, false, (button, shift, ctrl) -> action.run());
		}

		boolean contains(double x, double y) {
			return x >= x1 && x <= x2 && y >= y1 && y <= y2;
		}
	}

	private record TooltipSpec(int x, int y, String title, int titleColor, String currentLabel, int currentColor) {
	}

	private final Screen parent;
	private final EdenModClient mod;

	private TerritoryMapSnapshot snapshot;
	private SpatialGrid grid = new SpatialGrid(List.of());
	private List<Edge> edges = List.of();
	private int boundsMinX = TerritoryMapData.MAP_X;
	private int boundsMinZ = TerritoryMapData.MAP_Z;
	private int boundsMaxX = TerritoryMapData.MAP_X + TerritoryMapData.MAP_W;
	private int boundsMaxZ = TerritoryMapData.MAP_Z + TerritoryMapData.MAP_H;

	private float camX;
	private float camZ;
	private float camScale = 0.1f;
	private boolean fitted = false;
	private boolean saveCameraOnClose = false;

	private static boolean hasSavedCamera = false;
	private static float savedCenterX;
	private static float savedCenterZ;
	private static float savedScale;
	private static java.util.UUID savedCameraAccount;
	private static TierFilter defenseFilter = TierFilter.OFF;
	private static TierFilter treasuryFilter = TierFilter.OFF;

	/** Forget persisted map filters (e.g. on disconnect). */
	public static void resetSavedFilters() {
		defenseFilter = TierFilter.OFF;
		treasuryFilter = TierFilter.OFF;
	}

	// Smooth cubic-eased camera flight
	private boolean flying = false;
	private float flyFromCx;
	private float flyFromCz;
	private float flyFromScale;
	private float flyToCx;
	private float flyToCz;
	private float flyToScale;
	private long flyStartNs;
	private long flyDurationNs;

	private ColorMode colorMode = ColorMode.OWNERS;
	private boolean showRoutes = true;
	private boolean showIcons = true;
	private boolean colorMenuOpen = false;
	private int colorBtnX = 166;
	private TooltipSpec toolbarTooltip;

	private String selectedName;
	private String focusGuildUuid;
	private String hoveredName;

	private EditBox searchBox;
	private boolean searchOpen = false;
	private int searchActiveIndex = 0;
	private List<SearchOption> searchOptions = List.of();

	private int inspectScroll = 0;
	private int inspectMaxScroll = 0;
	private LeaderboardTab leaderboardTab = LeaderboardTab.TERRITORIES;
	private boolean leaderboardOpen = false;
	private int leaderboardScroll = 0;
	private int leaderboardMaxScroll = 0;
	private int lbLeft;
	private int lbTop;
	private int lbRight;
	private int lbBottom;
	private int refreshLeft;
	private int refreshTop;
	private int refreshRight;
	private int refreshBottom;
	private int toolbarBottomY;

	private boolean draggingMap = false;
	private boolean dragMoved = false;
	private double pressX;
	private double pressY;
	private double lastDragX;
	private double lastDragY;
	private long lastTapMs;
	private double lastTapX;
	private double lastTapY;

	private long lastPollMs = 0L;
	private Map<String, ActiveAttack> attacksByTerr = Map.of();
	private Map<String, MapTerritory> byNormalizedName = Map.of();
	private BestRouteInfo bestRouteInfo = BestRouteInfo.EMPTY;
	private final Map<String, QueueCostBreakdown> cachedQueueCosts = new HashMap<>();
	private List<String> inspectTooltipLines = null;
	private String bestRouteGuildKey = "";
	private TerritoryMapSnapshot bestRouteSnapshot = null;
	private int[] resourceCountsAll = new int[ResourceType.values().length];
	private int[] resourceCountsDouble = new int[ResourceType.values().length];
	private final List<ClickRect> uiClickTargets = new ArrayList<>();
	private final List<ClickRect> inspectClickTargets = new ArrayList<>();
	private final List<MapHeadBox> attackHeadBoxes = new ArrayList<>();
	private final List<AttackClickBox> attackClickBoxes = new ArrayList<>();

	public TerritoryMapScreen(Screen parent, EdenModClient mod) {
		super(Component.literal("Territory Map"));
		this.parent = parent;
		this.mod = mod;
	}

	@Override
	protected void init() {
		super.init();
		TerritoryMapTexture.getOrRequest();
		syncMovementKeyHolds();

		String prevQuery = searchBox != null ? searchBox.getValue() : "";
		searchBox = new EditBox(this.font, mapLeft() + 10, mapTop() + TOOLBAR_PAD + 4, 134, 16, Component.literal("Territory or guild tag"));
		searchBox.setBordered(false);
		searchBox.setMaxLength(64);
		searchBox.setTextColor(0xFFFFFFFF);
		searchBox.setHint(Component.literal("Territory or guild tag").withStyle(ChatFormatting.DARK_GRAY));
		searchBox.setValue(prevQuery);
		searchBox.setResponder(q -> {
			searchActiveIndex = 0;
			searchOpen = !q.isBlank();
			rebuildSearchOptions();
		});
		this.addWidget(searchBox);

		Minecraft mc = Minecraft.getInstance();
		if (mc != null && mc.player != null && savedCameraAccount != null && !savedCameraAccount.equals(mc.player.getUUID())) {
			hasSavedCamera = false;
			savedCameraAccount = null;
		}
		if (!fitted) {
			if (hasSavedCamera) {
				setCenter(savedCenterX, savedCenterZ, clamp(savedScale, MIN_SCALE, MAX_SCALE));
				fitted = true;
				saveCameraOnClose = true;
			} else if (centerOnPlayerImmediate()) {
				fitted = true;
				saveCameraOnClose = true;
			}
		}
		syncSnapshotFromClient();
		refreshBestRouteHops();
		refreshAttacks();
		if (!fitted) {
			if (snapshot != null && !snapshot.territories().isEmpty()) {
				fitAll(false);
			} else {
				flyToRect(boundsMinX, boundsMinZ, boundsMaxX, boundsMaxZ, MAX_SCALE, false);
			}
		}

		TerritoryMapService.noteMapUsed();
		long now = System.currentTimeMillis();
		if (now - lastPollMs >= 5_000L) {
			lastPollMs = now;
			TerritoryMapService.requestRefresh(false);
		}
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
		return Math.min(MAP_MARGIN, Math.max(0, (this.width - 80) / 2));
	}

	private int frameTop() {
		return Math.min(MAP_MARGIN, Math.max(0, (this.height - 80) / 2));
	}

	private int frameRight() {
		return this.width - frameLeft();
	}

	private int frameBottom() {
		return this.height - frameTop();
	}

	private int mapLeft() {
		return frameLeft() + FRAME_THICKNESS;
	}

	private int mapTop() {
		return frameTop() + FRAME_THICKNESS;
	}

	private int mapRight() {
		return frameRight() - FRAME_THICKNESS;
	}

	private int mapBottom() {
		return frameBottom() - FRAME_THICKNESS;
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

	private boolean isInsideMapViewport(double mx, double my) {
		return mx >= mapLeft() && mx < mapRight() && my >= mapTop() && my < mapBottom();
	}

	@Override
	public void tick() {
		super.tick();
		syncSnapshotFromClient();
		refreshBestRouteHops();
		refreshAttacks();
		long now = System.currentTimeMillis();
		if (now - lastPollMs >= POLL_INTERVAL_MS) {
			lastPollMs = now;
			TerritoryMapService.requestRefresh(false);
		}
	}

	private void refreshAttacks() {
		if (mod != null && mod.isFullMember()) {
			Map<String, ActiveAttack> map = new HashMap<>();
			for (ActiveAttack atk : AttackTimerMenu.activeAttackOverlays()) {
				map.put(TerritoryMapData.normalizeTerritoryKey(atk.territory()), atk);
			}
			attacksByTerr = Map.copyOf(map);
		} else {
			attacksByTerr = Map.of();
		}
	}

	private ActiveAttack attackFor(MapTerritory t) {
		if (t == null || mod == null || !mod.isFullMember()) {
			return null;
		}
		return attacksByTerr.get(TerritoryMapData.normalizeTerritoryKey(t.name()));
	}

	private MapTerritory territoryForAttack(ActiveAttack atk) {
		if (snapshot == null || atk == null) {
			return null;
		}
		MapTerritory direct = snapshot.byName().get(atk.territory());
		if (direct != null) {
			return direct;
		}
		return byNormalizedName.get(TerritoryMapData.normalizeTerritoryKey(atk.territory()));
	}

	private void syncSnapshotFromClient() {
		TerritoryMapSnapshot latest = TerritoryMapService.snapshot();
		if (latest == snapshot || latest == null) {
			return;
		}
		boolean firstData = snapshot == null;
		snapshot = latest;
		grid = new SpatialGrid(latest.territories());

		Map<String, MapTerritory> normMap = new HashMap<>(latest.territories().size() * 2);
		for (MapTerritory t : latest.territories()) {
			normMap.put(TerritoryMapData.normalizeTerritoryKey(t.name()), t);
		}
		byNormalizedName = Map.copyOf(normMap);

		int[] allCounts = new int[ResourceType.values().length];
		int[] dblCounts = new int[ResourceType.values().length];
		for (MapTerritory t : latest.territories()) {
			for (ResourceType rt : ResourceType.values()) {
				int lvl = TerritoryMapData.productionLevel(t, rt);
				if (lvl > 0) {
					allCounts[rt.ordinal()]++;
				}
				if (lvl == 2) {
					dblCounts[rt.ordinal()]++;
				}
			}
		}
		resourceCountsAll = allCounts;
		resourceCountsDouble = dblCounts;

		List<Edge> builtEdges = new ArrayList<>();
		for (MapTerritory t : latest.territories()) {
			for (String link : t.links()) {
				MapTerritory other = latest.byName().get(link);
				if (other != null && t.name().compareTo(link) < 0) {
					builtEdges.add(new Edge(t, other));
				}
			}
		}
		edges = builtEdges;

		refreshBestRouteHops();
		if (!latest.territories().isEmpty()) {
			int minX = Integer.MAX_VALUE;
			int minZ = Integer.MAX_VALUE;
			int maxX = Integer.MIN_VALUE;
			int maxZ = Integer.MIN_VALUE;
			for (MapTerritory t : latest.territories()) {
				minX = Math.min(minX, t.minX());
				minZ = Math.min(minZ, t.minZ());
				maxX = Math.max(maxX, t.maxX());
				maxZ = Math.max(maxZ, t.maxZ());
			}
			boundsMinX = minX;
			boundsMinZ = minZ;
			boundsMaxX = maxX;
			boundsMaxZ = maxZ;
		}
		if (firstData && !fitted && !hasSavedCamera) {
			fitAll(false);
		}
		rebuildSearchOptions();
	}

	private void rebuildSearchOptions() {
		if (snapshot == null || searchBox == null) {
			searchOptions = List.of();
			return;
		}
		String q = searchBox.getValue().trim().toLowerCase(Locale.ROOT);
		if (q.isEmpty()) {
			searchOptions = List.of();
			return;
		}
		Map<String, Integer> guildCounts = new HashMap<>();
		Map<String, MapGuild> guildsByUuid = new HashMap<>();
		for (MapTerritory t : snapshot.territories()) {
			if (t.guild() != null) {
				guildCounts.merge(t.guild().uuid(), 1, Integer::sum);
				guildsByUuid.putIfAbsent(t.guild().uuid(), t.guild());
			}
		}
		record Scored(double score, SearchOption option) {
		}
		List<Scored> scored = new ArrayList<>();
		for (MapGuild g : guildsByUuid.values()) {
			int s = Math.min(matchScore(q, g.prefix()), matchScore(q, g.name()));
			if (s < 3) {
				int count = guildCounts.getOrDefault(g.uuid(), 0);
				scored.add(new Scored(s, new SearchOption(true, g.uuid(), "[" + g.prefix() + "] " + g.name(), count + (count == 1 ? " territory" : " territories"))));
			}
		}
		for (MapTerritory t : snapshot.territories()) {
			int s = matchScore(q, t.name());
			if (s < 3) {
				String detail = t.guild() != null ? "[" + t.guild().prefix() + "]" : "Unclaimed";
				scored.add(new Scored(s + 0.5, new SearchOption(false, t.name(), t.name(), detail)));
			}
		}
		scored.sort(Comparator.comparingDouble(Scored::score).thenComparing(a -> a.option().label()));
		List<SearchOption> out = new ArrayList<>(Math.min(8, scored.size()));
		for (int i = 0; i < Math.min(8, scored.size()); i++) {
			out.add(scored.get(i).option());
		}
		searchOptions = out;
		if (searchActiveIndex >= searchOptions.size()) {
			searchActiveIndex = 0;
		}
	}

	private static int matchScore(String q, String text) {
		if (text == null || text.isEmpty()) {
			return 3;
		}
		String lower = text.toLowerCase(Locale.ROOT);
		if (lower.equals(q)) {
			return 0;
		}
		if (lower.startsWith(q)) {
			return 1;
		}
		if (lower.contains(q)) {
			return 2;
		}
		return 3;
	}

	@Override
	public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		stepFlight();
		int ml = mapLeft();
		int mt = mapTop();
		int mr = mapRight();
		int mb = mapBottom();
		g.enableScissor(ml, mt, mr, mb);
		g.fill(ml, mt, mr, mb, 0xFF000000);

		long now = System.currentTimeMillis();
		List<MapTerritory> territories = snapshot != null ? snapshot.territories() : List.of();
		float fitScale = Math.min((mapWidth() - 96f) / Math.max(1, boundsMaxX - boundsMinX), (mapHeight() - 96f) / Math.max(1, boundsMaxZ - boundsMinZ));
		double viewLeft = camX + ml / camScale;
		double viewTop = camZ + mt / camScale;
		double viewRight = camX + mr / camScale;
		double viewBottom = camZ + mb / camScale;
		drawTerrainLayers(g, camX, camZ, camScale, fitScale, viewLeft, viewTop, viewRight, viewBottom);
		List<MapTerritory> visible = new ArrayList<>();
		for (MapTerritory t : territories) {
			if (t.minX() <= viewRight && t.maxX() >= viewLeft && t.minZ() <= viewBottom && t.maxZ() >= viewTop) {
				visible.add(t);
			}
		}

		// Trade routes
		if (showRoutes && !edges.isEmpty()) {
			for (Edge e : edges) {
				if (!matchesTierFilters(e.a()) || !matchesTierFilters(e.b())) {
					continue;
				}
				boolean aVis = e.a().minX() <= viewRight && e.a().maxX() >= viewLeft && e.a().minZ() <= viewBottom && e.a().maxZ() >= viewTop;
				boolean bVis = e.b().minX() <= viewRight && e.b().maxX() >= viewLeft && e.b().minZ() <= viewBottom && e.b().maxZ() >= viewTop;
				if (!aVis && !bVis) {
					continue;
				}
				float ax = (e.a().centerX() - camX) * camScale;
				float az = (e.a().centerZ() - camZ) * camScale;
				float bx = (e.b().centerX() - camX) * camScale;
				float bz = (e.b().centerZ() - camZ) * camScale;
				drawLine(g, ax, az, bx, bz, 1.4f, ROUTE_COLOR);
			}
		}

		// Member-only active attack lookup is refreshed once per tick in tick()

		// Territory boxes
		ResourceType resFilter = colorMode.resource();
		for (MapTerritory t : visible) {
			float sx = (t.minX() - camX) * camScale;
			float sy = (t.minZ() - camZ) * camScale;
			float sw = (t.maxX() - t.minX()) * camScale;
			float sh = (t.maxZ() - t.minZ()) * camScale;
			int x1 = Math.round(sx);
			int y1 = Math.round(sy);
			int x2 = Math.round(sx + sw);
			int y2 = Math.round(sy + sh);

			int level = resFilter == null ? 1 : TerritoryMapData.productionLevel(t, resFilter);
			if (!matchesTierFilters(t) || level == 0) {
				drawRectOutline(g, x1, y1, x2, y2, 1, 0x24FFFFFF);
				continue;
			}
			if (resFilter == null) {
				int rgb = t.guild() != null ? t.guild().rgb() : 0x1E2A22;
				int fill = TerritoryMapData.argb(rgb, 77);
				int stroke = TerritoryMapData.argb(rgb, t.guild() != null ? 242 : 179);
				g.fill(x1, y1, x2, y2, fill);
				drawRectOutline(g, x1, y1, x2, y2, 1, stroke);
			} else if (level == 2) {
				g.fill(x1, y1, x2, y2, TerritoryMapData.argb(resFilter.rgb(), 184));
				drawRectOutline(g, x1, y1, x2, y2, 2, 0xFFFFFFFF);
			} else {
				g.fill(x1, y1, x2, y2, TerritoryMapData.argb(resFilter.rgb(), 72));
				drawRectOutline(g, x1, y1, x2, y2, 1, TerritoryMapData.argb(resFilter.rgb(), 230));
			}
		}

		// Spotlight dimming for selected territory or focused guild
		MapTerritory selected = (snapshot != null && selectedName != null) ? snapshot.byName().get(selectedName) : null;
		boolean hasSpotlight = selected != null || focusGuildUuid != null;
		if (hasSpotlight) {
			for (MapTerritory t : visible) {
				boolean inSpot = selected != null ? t == selected : (t.guild() != null && focusGuildUuid.equals(t.guild().uuid()));
				int x1 = Math.round((t.minX() - camX) * camScale);
				int y1 = Math.round((t.minZ() - camZ) * camScale);
				int x2 = Math.round((t.maxX() - camX) * camScale);
				int y2 = Math.round((t.maxZ() - camZ) * camScale);
				if (!inSpot) {
					g.fill(x1, y1, x2, y2, 0x80000000);
				} else {
					drawRectOutline(g, x1, y1, x2, y2, selected != null ? 2 : 1, 0xFFFFFFFF);
				}
			}
		}

		MapTerritory hovered = (snapshot != null && hoveredName != null) ? snapshot.byName().get(hoveredName) : null;
		if (hovered != null && hovered != selected) {
			int x1 = Math.round((hovered.minX() - camX) * camScale);
			int y1 = Math.round((hovered.minZ() - camZ) * camScale);
			int x2 = Math.round((hovered.maxX() - camX) * camScale);
			int y2 = Math.round((hovered.maxZ() - camZ) * camScale);
			drawRectOutline(g, x1, y1, x2, y2, 1, 0xBFFFFFFF);
		}

		// Cooldowns, badges, and zoom-aware labels
		boolean detail = camScale >= fitScale * DETAIL_ZOOM;
		record OverviewLabel(MapTerritory t, long leftMs, float cx, float cy) {
		}
		List<OverviewLabel> overview = new ArrayList<>();
		attackHeadBoxes.clear();
		attackClickBoxes.clear();
		Minecraft mc = Minecraft.getInstance();

		for (MapTerritory t : visible) {
			long leftMs = TerritoryMapData.cooldownLeftMs(t.acquiredMs(), now);
			int level = resFilter == null ? 1 : TerritoryMapData.productionLevel(t, resFilter);
			if (!matchesTierFilters(t) || level == 0) {
				continue;
			}
			float sx = (t.minX() - camX) * camScale;
			float sy = (t.minZ() - camZ) * camScale;
			float sw = (t.maxX() - t.minX()) * camScale;
			float sh = (t.maxZ() - t.minZ()) * camScale;
			float cx = sx + sw / 2f;
			float cy = sy + sh / 2f;

			if (leftMs > 0L) {
				drawCooldown(g, sx, sy, sw, sh, leftMs);
			}
			if (resFilter != null && level == 2) {
				drawBadge(g, "2x", Math.round(sx + sw), Math.round(sy));
			}

			String tag = t.guild() != null ? t.guild().prefix() : "";
			if (!detail) {
				if (t.hq() || (!tag.isEmpty() && leftMs > 0L)) {
					overview.add(new OverviewLabel(t, leftMs, cx, cy));
				}
				continue;
			}

			ActiveAttack atk = (mod != null && mod.isFullMember()) ? attackFor(t) : null;
			boolean showWarHeads = atk != null && sw >= 26f && sh >= 26f && (atk.queuer() != null || !atk.going().isEmpty());

			int tagW = tag.isEmpty() ? 0 : this.font.width(tag);
			float tagScale = tag.isEmpty() ? 1.0f : chooseTagScale(tagW, sw, sh);
			if (!t.hq() && !showWarHeads && (tag.isEmpty() ? sh < 14f : tagScale <= 0f)) {
				continue;
			}
			int labelColor = t.guild() != null ? TerritoryMapData.argb(t.guild().legibleRgb(), 255) : 0xFFC5D0C8;
			int lineH = 10;
			boolean drawTag = !tag.isEmpty() && tagScale > 0f;
			float tagLineH = drawTag ? (9f * tagScale + 1f) : 0f;
			float room = sh - 4f - tagLineH;
			boolean showQueuer = showWarHeads && atk.queuer() != null;
			if (showQueuer) {
				room -= WAR_HEAD_SIZE + 3f;
			}
			boolean showGoers = showWarHeads && !atk.going().isEmpty();
			if (showGoers) {
				room -= WAR_HEAD_SIZE + 3f;
			}
			boolean showHq = t.hq();
			if (showHq) {
				room -= 12f;
			}
			boolean showTimer = leftMs > 0L && room >= lineH;
			if (showTimer) {
				room -= lineH;
			}
			List<ResourceType> icons = showIcons ? t.producedIcons() : List.of();
			int iconSize = 10;
			int iconRowW = icons.isEmpty() ? 0 : icons.size() * iconSize + (icons.size() - 1) * 2;
			boolean showIconRow = !icons.isEmpty() && iconRowW <= sw - 4f && room >= iconSize + 2f;
			if (showIconRow) {
				room -= iconSize + 2f;
			}
			boolean showName = !showTimer && room >= lineH && this.font.width(t.name()) <= sw - 6f;

			float totalH = (showHq ? 12f : 0f) + (showQueuer ? (WAR_HEAD_SIZE + 3f) : 0f) + tagLineH + (showGoers ? (WAR_HEAD_SIZE + 3f) : 0f) + ((showName ? 1 : 0) + (showTimer ? 1 : 0)) * lineH + (showIconRow ? iconSize + 2f : 0f);
			float y = cy - totalH / 2f;
			if (showHq) {
				g.blit(RenderPipelines.GUI_TEXTURED, HQ_ICON, Math.round(cx - 5), Math.round(y), 0f, 0f, 10, 10, 10, 10);
				y += 12f;
			}
			if (showQueuer) {
				WarQueuer queuer = atk.queuer();
				int qx = Math.round(cx) - WAR_HEAD_SIZE / 2;
				int qy = Math.round(y);
				PlayerSkin qSkin = PlayerSkinResolver.skinForId(mc, queuer.uuid(), queuer.name());
				g.fill(qx - 1, qy - 1, qx + WAR_HEAD_SIZE + 1, qy + WAR_HEAD_SIZE + 1, 0xCC0B100D);
				PlayerFaceRenderer.draw(g, qSkin, qx, qy, WAR_HEAD_SIZE);
				drawRectOutline(g, qx - 1, qy - 1, qx + WAR_HEAD_SIZE + 1, qy + WAR_HEAD_SIZE + 1, 1, queuer.inside() ? WAR_BORDER_GREEN : WAR_BORDER_RED);
				String qName = AttackTimerMenu.displayName(mc, queuer.uuid(), queuer.name());
				List<String> qTip = queuer.inside() ? List.of(qName + " (Queuer)", "Inside territory") : List.of(qName + " (Queuer)");
				attackHeadBoxes.add(new MapHeadBox(qx - 1, qy - 1, qx + WAR_HEAD_SIZE + 1, qy + WAR_HEAD_SIZE + 1, qTip));
				y += WAR_HEAD_SIZE + 3f;
			}
			if (drawTag) {
				drawCenteredShadowScaled(g, tag, cx, y, tagScale, labelColor);
				y += tagLineH;
			}
			if (showGoers) {
				List<WarGoer> goers = atk.going();
				int shown = Math.min(goers.size(), WAR_MAX_GOING);
				int overflowCount = Math.max(0, goers.size() - WAR_MAX_GOING);
				String overflow = overflowCount > 0 ? "+" + overflowCount : "";
				int overflowW = overflowCount > 0 ? (3 + this.font.width(overflow)) : 0;
				int rowW = shown * WAR_HEAD_SIZE + Math.max(0, shown - 1) * WAR_HEAD_GAP + overflowW;
				int rowX = Math.round(cx) - rowW / 2;
				int gy = Math.round(y + 1f);
				for (int i = 0; i < shown; i++) {
					WarGoer goer = goers.get(i);
					int gx = rowX + i * (WAR_HEAD_SIZE + WAR_HEAD_GAP);
					PlayerSkin gSkin = PlayerSkinResolver.skinForId(mc, goer.uuid(), goer.name());
					g.fill(gx - 1, gy - 1, gx + WAR_HEAD_SIZE + 1, gy + WAR_HEAD_SIZE + 1, 0xCC0B100D);
					PlayerFaceRenderer.draw(g, gSkin, gx, gy, WAR_HEAD_SIZE);
					drawRectOutline(g, gx - 1, gy - 1, gx + WAR_HEAD_SIZE + 1, gy + WAR_HEAD_SIZE + 1, 1, goer.inside() ? WAR_BORDER_GREEN : WAR_BORDER_RED);
					String gName = AttackTimerMenu.displayName(mc, goer.uuid(), goer.name());
					List<String> gTip = goer.inside() ? List.of(gName, "Inside territory") : List.of(gName);
					attackHeadBoxes.add(new MapHeadBox(gx - 1, gy - 1, gx + WAR_HEAD_SIZE + 1, gy + WAR_HEAD_SIZE + 1, gTip));
				}
				if (overflowCount > 0) {
					int ox = rowX + shown * WAR_HEAD_SIZE + Math.max(0, shown - 1) * WAR_HEAD_GAP + 3;
					int ow = this.font.width(overflow);
					g.fill(ox - 2, gy, ox + ow + 2, gy + WAR_HEAD_SIZE, 0xCC0B100D);
					g.drawString(this.font, overflow, ox, gy + 1, 0xFFFFFFFF, false);
					List<String> extra = new ArrayList<>();
					for (int i = WAR_MAX_GOING; i < goers.size(); i++) {
						WarGoer gExtra = goers.get(i);
						extra.add(AttackTimerMenu.displayName(mc, gExtra.uuid(), gExtra.name()) + (gExtra.inside() ? " (there)" : ""));
					}
					attackHeadBoxes.add(new MapHeadBox(ox - 2, gy, ox + ow + 2, gy + WAR_HEAD_SIZE, extra));
				}
				y += WAR_HEAD_SIZE + 3f;
			}
			if (showName) {
				drawCenteredShadow(g, t.name(), Math.round(cx), Math.round(y), labelColor);
				y += lineH;
			}
			if (showTimer) {
				drawCenteredShadow(g, TerritoryMapData.formatCountdown(leftMs), Math.round(cx), Math.round(y), 0xFFFFF4D6);
				y += lineH;
			}
			if (showIconRow) {
				float ix = cx - iconRowW / 2f;
				int iy = Math.round(y + 1);
				for (ResourceType rt : icons) {
					g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), Math.round(ix), iy, 0f, 0f, iconSize, iconSize, iconSize, iconSize);
					ix += iconSize + 2;
				}
			}
		}

		// Zoomed-out overview labels with overlap avoidance (HQs prioritized; HQ crowns always render)
		overview.sort((a, b) -> Boolean.compare(b.t().hq(), a.t().hq()));
		List<int[]> placed = new ArrayList<>();
		for (OverviewLabel item : overview) {
			String tag = item.t().guild() != null ? item.t().guild().prefix() : "";
			int half = Math.max(this.font.width(tag), item.leftMs() > 0L ? 28 : 16) / 2 + 2;
			int cx = Math.round(item.cx());
			int y = Math.round(item.t().hq() ? item.cy() + 2 : (item.leftMs() > 0L ? item.cy() - 8 : item.cy() - 4));
			int[] box = new int[]{cx - half, item.t().hq() ? Math.round(item.cy() - 12) : y - 2, cx + half, item.leftMs() > 0L ? y + 19 : y + 10};
			boolean collides = false;
			for (int[] other : placed) {
				if (box[0] <= other[2] && box[2] >= other[0] && box[1] <= other[3] && box[3] >= other[1]) {
					collides = true;
					break;
				}
			}
			if (collides) {
				if (item.t().hq()) {
					g.blit(RenderPipelines.GUI_TEXTURED, HQ_ICON, cx - 6, Math.round(item.cy() - 6), 0f, 0f, 12, 12, 12, 12);
				}
				continue;
			}
			placed.add(box);
			int labelColor = item.t().guild() != null ? TerritoryMapData.argb(item.t().guild().legibleRgb(), 255) : 0xFFC5D0C8;
			if (item.t().hq()) {
				g.blit(RenderPipelines.GUI_TEXTURED, HQ_ICON, cx - 6, Math.round(item.cy() - 12), 0f, 0f, 12, 12, 12, 12);
			}
			if (!tag.isEmpty()) {
				drawCenteredShadow(g, tag, cx, y, labelColor);
			}
			if (item.leftMs() > 0L) {
				drawCenteredShadow(g, TerritoryMapData.formatCountdown(item.leftMs()), cx, y + 10, 0xFFFFF4D6);
			}
		}

		// Member-only active WarBoard attack overlays (border & countdown at all zooms)
		if (mod != null && mod.isFullMember() && snapshot != null) {
			for (ActiveAttack atk : attacksByTerr.values()) {
				MapTerritory t = territoryForAttack(atk);
				if (t == null) {
					continue;
				}
				int x1 = Math.round((t.minX() - camX) * camScale);
				int y1 = Math.round((t.minZ() - camZ) * camScale);
				int x2 = Math.round((t.maxX() - camX) * camScale);
				int y2 = Math.round((t.maxZ() - camZ) * camScale);
				if (x2 < ml - 64 || x1 > mr + 64 || y2 < mt - 48 || y1 > mb + 48) {
					continue;
				}
				drawRectOutline(g, x1, y1, x2, y2, 2, ATTACK_RED);
				String attackLabel = atk.timeText().isEmpty() ? "⚔ Active" : "⚔ " + atk.timeText();
				drawCenteredShadow(g, attackLabel, (x1 + x2) / 2, Math.max(mt + 4, y1 - 11), ATTACK_RED);
				attackClickBoxes.add(new AttackClickBox(x1, y1, x2, y2, atk));
			}
		}

		renderPlayerCursor(g);

		// Chrome: toolbar, leaderboard, zoom buttons, status bar, inspect panel, hover card, dropdowns
		uiClickTargets.clear();
		inspectClickTargets.clear();
		inspectTooltipLines = null;
		renderToolbar(g, mouseX, mouseY, territories);
		renderLeaderboard(g, mouseX, mouseY, territories, now);
		renderZoomButtons(g, mouseX, mouseY);
		renderStatusFooter(g, mouseX, mouseY, now);

		if (selected != null) {
			renderInspectPanel(g, mouseX, mouseY, selected, now, attackFor(selected));
		}

		g.disableScissor();
		renderMapBorder(g);

		MapHeadBox hoveredHead = null;
		if (!isMouseOverChrome(mouseX, mouseY, selected != null)) {
			for (int i = attackHeadBoxes.size() - 1; i >= 0; i--) {
				if (attackHeadBoxes.get(i).contains(mouseX, mouseY)) {
					hoveredHead = attackHeadBoxes.get(i);
					break;
				}
			}
		}
		if (hoveredHead != null) {
			renderHeadTooltip(g, mouseX, mouseY, hoveredHead);
		} else if (inspectTooltipLines != null && !colorMenuOpen && !(searchOpen && !searchOptions.isEmpty())) {
			renderCostBreakdownTooltip(g, mouseX, mouseY, inspectTooltipLines);
		} else if (hovered != null && !isMouseOverChrome(mouseX, mouseY, selected != null)) {
			renderHoverCard(g, mouseX, mouseY, hovered, now, attackFor(hovered));
		}

		if (colorMenuOpen) {
			renderColorDropdown(g, mouseX, mouseY, territories);
		}
		if (searchOpen && !searchOptions.isEmpty()) {
			renderSearchDropdown(g, mouseX, mouseY);
		}
		if (toolbarTooltip != null && !colorMenuOpen && !(searchOpen && !searchOptions.isEmpty())) {
			renderFilterTooltip(g, toolbarTooltip);
		}

		updateHoverAt(mouseX, mouseY, selected != null);
	}

	private void renderMapBorder(GuiGraphics g) {
		drawFramedBorder(g, frameLeft(), frameTop(), frameRight(), frameBottom());
	}

	static void drawFramedBorder(GuiGraphics g, int fl, int ft, int fr, int fb) {
		drawRectOutline(g, fl, ft, fr, fb, 1, 0xFF060907);
		drawRectOutline(g, fl + 1, ft + 1, fr - 1, fb - 1, 2, 0xEE18211C);
		drawRectOutline(g, fl + 3, ft + 3, fr - 3, fb - 3, 1, 0x6646C67E);
	}

	static void drawTerrainLayers(GuiGraphics g, float camX, float camZ, float camScale, float fitScale, double viewLeft, double viewTop, double viewRight, double viewBottom) {
		Identifier baseTex = TerritoryMapTexture.getOrRequest();
		if (baseTex != null) {
			float sx = (TerritoryMapData.MAP_X - camX) * camScale;
			float sy = (TerritoryMapData.MAP_Z - camZ) * camScale;
			float sw = TerritoryMapData.MAP_W * camScale;
			float sh = TerritoryMapData.MAP_H * camScale;
			int texW = TerritoryMapTexture.width();
			int texH = TerritoryMapTexture.height();
			g.pose().pushMatrix();
			g.pose().translate(sx, sy);
			g.pose().scale(sw / texW, sh / texH);
			g.blit(RenderPipelines.GUI_TEXTURED, baseTex, 0, 0, 0.0f, 0.0f, texW, texH, texW, texH);
			g.pose().popMatrix();
		}
		if (camScale > Math.max(MIN_SCALE, fitScale) * 1.05f) {
			for (TerritoryMapTiles.ReadyTile tile : TerritoryMapTiles.visibleTiles(viewLeft, viewTop, viewRight, viewBottom)) {
				TerritoryMapData.MapTileSpec spec = tile.spec();
				float tx = (spec.x1() - camX) * camScale;
				float ty = (spec.z1() - camZ) * camScale;
				g.pose().pushMatrix();
				g.pose().translate(tx, ty);
				g.pose().scale(camScale, camScale);
				g.blit(RenderPipelines.GUI_TEXTURED, tile.textureId(), 0, 0, 0.0f, 0.0f, spec.width(), spec.height(), spec.width(), spec.height());
				g.pose().popMatrix();
			}
		}
	}

	private void renderPlayerCursor(GuiGraphics g) {
		drawPlayerCursor(g, camX, camZ, camScale, mapLeft(), mapTop(), mapRight(), mapBottom());
	}

	static float playerFacingAngleRad(float yawDeg) {
		return (float) Math.toRadians(yawDeg + 90.0);
	}

	static void drawPlayerCursor(GuiGraphics g, float camX, float camZ, float camScale, int ml, int mt, int mr, int mb) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}
		double px = mc.player.getX();
		double pz = mc.player.getZ();
		if (px < TerritoryMapData.MAP_X || px > TerritoryMapData.MAP_X + TerritoryMapData.MAP_W || pz < TerritoryMapData.MAP_Z || pz > TerritoryMapData.MAP_Z + TerritoryMapData.MAP_H) {
			return;
		}
		float sx = (float) ((px - camX) * camScale);
		float sz = (float) ((pz - camZ) * camScale);
		if (sx < ml - 24 || sx > mr + 24 || sz < mt - 24 || sz > mb + 24) {
			return;
		}
		int headSize = 16;
		int half = headSize / 2;
		int hx = Math.round(sx) - half;
		int hy = Math.round(sz) - half;

		PlayerSkin skin = PlayerSkinResolver.skinFor(mc, mc.player.getUUID(), mc.player.getName().getString());
		g.fill(hx - 2, hy - 2, hx + headSize + 2, hy + headSize + 2, 0xE60B100D);
		PlayerFaceRenderer.draw(g, skin, hx, hy, headSize);
		drawRectOutline(g, hx - 1, hy - 1, hx + headSize + 1, hy + headSize + 1, 1, 0xFFFFFFFF);

		// Directional facing arrowhead ahead of the skin icon
		float angle = playerFacingAngleRad(mc.player.getYRot());
		g.pose().pushMatrix();
		g.pose().translate(Math.round(sx), Math.round(sz));
		g.pose().rotate(angle);
		for (int dx = 0; dx <= 8; dx++) {
			int arrowHalf = Math.max(1, 6 - (dx * 6) / 8);
			g.fill(12 + dx, -arrowHalf, 13 + dx, arrowHalf, 0xFF000000);
		}
		for (int dx = 0; dx <= 6; dx++) {
			int arrowHalf = Math.max(1, 4 - (dx * 4) / 6);
			g.fill(13 + dx, -arrowHalf, 14 + dx, arrowHalf, 0xFFFFFFFF);
		}
		g.pose().popMatrix();
	}

	private boolean matchesTierFilters(MapTerritory t) {
		return defenseFilter.matches(t.defence()) && treasuryFilter.matches(t.treasury());
	}

	private void renderToolbar(GuiGraphics g, int mouseX, int mouseY, List<MapTerritory> territories) {
		toolbarTooltip = null;
		int x = mapLeft() + TOOLBAR_PAD;
		int y = mapTop() + TOOLBAR_PAD;
		toolbarBottomY = y + TOOLBAR_H;
		int chipW = 0;
		MapGuild focusedGuild = findFocusedGuild(territories);
		int focusedCount = 0;
		if (focusedGuild != null) {
			for (MapTerritory t : territories) {
				if (t.guild() != null && focusedGuild.uuid().equals(t.guild().uuid())) {
					focusedCount++;
				}
			}
			String chipText = "[" + focusedGuild.prefix() + "] " + focusedGuild.name() + " " + focusedCount;
			chipW = Math.min(180, this.font.width(chipText) + 28);
		}

		String colorLabel = colorMode.buttonLabel();
		String arrow = colorMenuOpen ? "\u25B2" : "\u25BC";
		String colorText = colorLabel + " " + arrow;
		int colorBtnW = Math.max(this.font.width(colorLabel + " \u25BC"), this.font.width(colorLabel + " \u25B2")) + 14;
		String defText = defenseFilter.buttonText("Def");
		int defBtnW = this.font.width(defText) + 12;
		String trsText = treasuryFilter.buttonText("Tres");
		int trsBtnW = this.font.width(trsText) + 12;
		int routesBtnW = this.font.width("Routes") + 14;
		int iconsBtnW = this.font.width("Icons") + 14;
		int fitBtnW = this.font.width("Fit") + 14;
		int meBtnW = this.font.width("Me") + 14;
		int rightChip = chipW > 0 ? (chipW + 5) : 0;
		int buttonsW = 4 + 6 + colorBtnW + 5 + defBtnW + 5 + trsBtnW + 5 + routesBtnW + 5 + iconsBtnW + 5 + fitBtnW + 5 + meBtnW + rightChip + 4;
		int availW = Math.max(220, mapWidth() - TOOLBAR_PAD * 2);
		int searchW = Math.max(84, Math.min(148, availW - buttonsW));
		int totalW = Math.min(mapWidth() - TOOLBAR_PAD * 2, buttonsW + searchW);

		g.fill(x, y, x + totalW, y + TOOLBAR_H, PANEL_BG);
		drawRectOutline(g, x, y, x + totalW, y + TOOLBAR_H, 1, PANEL_BORDER);

		// Search box container
		int sbX = x + 4;
		int sbY = y + 3;
		g.fill(sbX, sbY, sbX + searchW, sbY + 18, 0x14FFFFFF);
		drawRectOutline(g, sbX, sbY, sbX + searchW, sbY + 18, 1, 0x28FFFFFF);
		searchBox.setX(sbX + 5);
		searchBox.setY(sbY + 5);
		searchBox.setWidth(searchW - 10);
		searchBox.render(g, mouseX, mouseY, 0f);

		int bx = sbX + searchW + 6;
		colorBtnX = bx;
		bx = addToolbarButton(g, bx, y + 3, colorBtnW, 18, colorText, colorMode != ColorMode.OWNERS || colorMenuOpen, mouseX, mouseY, () -> {
			colorMenuOpen = !colorMenuOpen;
			searchOpen = false;
		});

		int defAccent = defenseFilter.enabled() ? TerritoryMapData.defenceColorRgb(defenseFilter.level().name()) : 0xFF60AAD6;
		if (mouseX >= bx && mouseX <= bx + defBtnW && mouseY >= y + 3 && mouseY <= y + 21) {
			int curColor = defenseFilter.enabled() ? defAccent : 0xFFB0B8B3;
			toolbarTooltip = new TooltipSpec(bx, toolbarBottomY + 4, "Cycle Territory Defense Filter", 0xFF60AAD6, defenseFilter.statusText(), curColor);
		}
		bx = addFilterToolbarButton(g, bx, y + 3, defBtnW, 18, defText, defenseFilter.enabled(), defAccent, mouseX, mouseY, (btn, shift, ctrl) -> defenseFilter = defenseFilter.cycle(btn == GLFW.GLFW_MOUSE_BUTTON_LEFT, btn == GLFW.GLFW_MOUSE_BUTTON_MIDDLE, shift, ctrl));

		int trsAccent = treasuryFilter.enabled() ? TerritoryMapData.treasuryColorRgb(treasuryFilter.level().name()) : GOLD_COLOR;
		if (mouseX >= bx && mouseX <= bx + trsBtnW && mouseY >= y + 3 && mouseY <= y + 21) {
			int curColor = treasuryFilter.enabled() ? trsAccent : 0xFFB0B8B3;
			toolbarTooltip = new TooltipSpec(bx, toolbarBottomY + 4, "Cycle Territory Treasury Filter", GOLD_COLOR, treasuryFilter.statusText(), curColor);
		}
		bx = addFilterToolbarButton(g, bx, y + 3, trsBtnW, 18, trsText, treasuryFilter.enabled(), trsAccent, mouseX, mouseY, (btn, shift, ctrl) -> treasuryFilter = treasuryFilter.cycle(btn == GLFW.GLFW_MOUSE_BUTTON_LEFT, btn == GLFW.GLFW_MOUSE_BUTTON_MIDDLE, shift, ctrl));

		bx = addToolbarButton(g, bx, y + 3, routesBtnW, 18, "Routes", showRoutes, mouseX, mouseY, () -> showRoutes = !showRoutes);
		bx = addToolbarButton(g, bx, y + 3, iconsBtnW, 18, "Icons", showIcons, mouseX, mouseY, () -> showIcons = !showIcons);
		bx = addToolbarButton(g, bx, y + 3, fitBtnW, 18, "Fit", false, mouseX, mouseY, () -> fitAll(true));
		bx = addToolbarButton(g, bx, y + 3, meBtnW, 18, "Me", false, mouseX, mouseY, this::centerOnPlayer);

		if (focusedGuild != null && bx + chipW <= x + totalW) {
			int cy = y + 3;
			g.fill(bx, cy, bx + chipW, cy + 18, 0x18FFFFFF);
			drawRectOutline(g, bx, cy, bx + chipW, cy + 18, 1, 0x40FFFFFF);
			g.fill(bx + 4, cy + 5, bx + 11, cy + 12, TerritoryMapData.argb(focusedGuild.rgb(), 255));
			String text = this.font.plainSubstrByWidth(focusedGuild.name() + " " + focusedCount, chipW - 28);
			g.drawString(this.font, text, bx + 14, cy + 5, TerritoryMapData.argb(focusedGuild.legibleRgb(), 255), false);
			int closeX = bx + chipW - 12;
			g.drawString(this.font, "x", closeX + 2, cy + 5, 0xFFB0B8B3, false);
			uiClickTargets.add(new ClickRect(bx, cy, bx + chipW, cy + 18, () -> focusGuildUuid = null));
		}
	}

	private int addToolbarButton(GuiGraphics g, int x, int y, int w, int h, String label, boolean active, int mouseX, int mouseY, Runnable onClick) {
		boolean hover = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
		int fillColor = hover ? 0x2EFFFFFF : (active ? 0x2B46C67E : 0x16FFFFFF);
		int borderColor = hover ? 0x66FFFFFF : (active ? 0x8C46C67E : 0x33FFFFFF);
		int textColor = active ? BRAND_GREEN : (hover ? 0xFFFFFFFF : 0xFFD0D8D3);
		g.fill(x, y, x + w, y + h, fillColor);
		drawRectOutline(g, x, y, x + w, y + h, 1, borderColor);
		g.drawString(this.font, label, x + 7, y + 5, textColor, false);
		uiClickTargets.add(new ClickRect(x, y, x + w, y + h, onClick));
		return x + w + 5;
	}

	private int addFilterToolbarButton(GuiGraphics g, int x, int y, int w, int h, String label, boolean active, int accentArgb, int mouseX, int mouseY, ClickHandler onClick) {
		boolean hover = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
		int fillColor = hover ? (active ? TerritoryMapData.argb(accentArgb, 0x3D) : 0x2EFFFFFF) : (active ? TerritoryMapData.argb(accentArgb, 0x2B) : 0x16FFFFFF);
		int borderColor = active ? TerritoryMapData.argb(accentArgb, 0x8C) : (hover ? 0x66FFFFFF : 0x33FFFFFF);
		int textColor = active ? accentArgb : (hover ? 0xFFFFFFFF : 0xFFD0D8D3);
		g.fill(x, y, x + w, y + h, fillColor);
		drawRectOutline(g, x, y, x + w, y + h, 1, borderColor);
		g.drawString(this.font, label, x + 6, y + 5, textColor, false);
		uiClickTargets.add(new ClickRect(x, y, x + w, y + h, true, onClick));
		return x + w + 5;
	}

	private void renderFilterTooltip(GuiGraphics g, TooltipSpec tip) {
		String l1 = tip.title();
		String l2 = "Left/Right click to cycle tier.";
		String l3 = "Hold SHIFT for higher, CTRL for lower.";
		String l4 = "Middle click to turn off.";
		String l5Prefix = "Current: ";
		int tipW = Math.max(Math.max(this.font.width(l1), this.font.width(l2)), Math.max(this.font.width(l3), Math.max(this.font.width(l4), this.font.width(l5Prefix + tip.currentLabel())))) + 14;
		tipW = Math.min(this.width - 16, tipW);
		int tipH = 64;
		int tx = Math.max(8, Math.min(tip.x(), this.width - tipW - 8));
		int ty = tip.y();
		g.fill(tx, ty, tx + tipW, ty + tipH, 0xF20B100D);
		drawRectOutline(g, tx, ty, tx + tipW, ty + tipH, 1, PANEL_BORDER);
		g.drawString(this.font, l1, tx + 7, ty + 6, tip.titleColor(), false);
		g.drawString(this.font, l2, tx + 7, ty + 18, 0xFFADB5B0, false);
		g.drawString(this.font, l3, tx + 7, ty + 29, 0xFFADB5B0, false);
		g.drawString(this.font, l4, tx + 7, ty + 40, 0xFFADB5B0, false);
		g.drawString(this.font, l5Prefix, tx + 7, ty + 51, 0xFFADB5B0, false);
		g.drawString(this.font, tip.currentLabel(), tx + 7 + this.font.width(l5Prefix), ty + 51, tip.currentColor(), false);
	}

	private void renderColorDropdown(GuiGraphics g, int mouseX, int mouseY, List<MapTerritory> territories) {
		int x = colorBtnX;
		int y = toolbarBottomY + 4;
		int w = 168;
		int rowH = 18;
		int h = 8 + ColorMode.values().length * rowH;
		g.fill(x, y, x + w, y + h, 0xF20B100D);
		drawRectOutline(g, x, y, x + w, y + h, 1, PANEL_BORDER);

		int ry = y + 4;
		for (ColorMode mode : ColorMode.values()) {
			boolean hover = mouseX >= x + 4 && mouseX <= x + w - 4 && mouseY >= ry && mouseY <= ry + rowH;
			if (hover) {
				g.fill(x + 4, ry, x + w - 4, ry + rowH, 0x18FFFFFF);
			}
			String name = mode == ColorMode.OWNERS ? "Guild colors" : mode.resource().menuLabel();
			String detail = "";
			int dotColor = BRAND_GREEN;
			if (mode == ColorMode.OWNERS) {
				detail = "Owners";
			} else {
				ResourceType rt = mode.resource();
				dotColor = TerritoryMapData.argb(rt.rgb(), 255);
				int all = resourceCountsAll[rt.ordinal()];
				int dbl = resourceCountsDouble[rt.ordinal()];
				detail = rt == ResourceType.EMERALD ? all + " · 2x" : all + (dbl > 0 ? " · " + dbl + " 2x" : "");
			}
			if (mode == ColorMode.OWNERS) {
				g.fill(x + 8, ry + 5, x + 16, ry + 13, BRAND_GREEN);
			} else {
				g.blit(RenderPipelines.GUI_TEXTURED, mode.resource().icon(), x + 7, ry + 4, 0f, 0f, 10, 10, 10, 10);
			}
			g.drawString(this.font, name, x + 22, ry + 5, colorMode == mode ? 0xFFFFFFFF : 0xFFB8C0BB, false);
			int dw = this.font.width(detail);
			g.drawString(this.font, detail, x + w - 14 - dw, ry + 5, 0xFF707A74, false);
			if (colorMode == mode) {
				g.fill(x + w - 9, ry + 7, x + w - 6, ry + 10, dotColor);
			}
			uiClickTargets.add(new ClickRect(x + 4, ry, x + w - 4, ry + rowH, () -> {
				colorMode = mode;
				colorMenuOpen = false;
			}));
			ry += rowH;
		}
	}

	private void renderSearchDropdown(GuiGraphics g, int mouseX, int mouseY) {
		int x = mapLeft() + TOOLBAR_PAD + 4;
		int y = toolbarBottomY + 4;
		int w = 220;
		int rowH = 18;
		int h = 6 + searchOptions.size() * rowH;
		g.fill(x, y, x + w, y + h, 0xF20B100D);
		drawRectOutline(g, x, y, x + w, y + h, 1, PANEL_BORDER);

		int ry = y + 3;
		for (int i = 0; i < searchOptions.size(); i++) {
			SearchOption opt = searchOptions.get(i);
			boolean active = i == searchActiveIndex || (mouseX >= x + 3 && mouseX <= x + w - 3 && mouseY >= ry && mouseY <= ry + rowH);
			if (active) {
				g.fill(x + 3, ry, x + w - 3, ry + rowH, 0x18FFFFFF);
			}
			int dw = this.font.width(opt.detail());
			String clipped = this.font.plainSubstrByWidth(opt.label(), w - dw - 18);
			g.drawString(this.font, clipped, x + 8, ry + 5, active ? 0xFFFFFFFF : 0xFFD0D6D2, false);
			g.drawString(this.font, opt.detail(), x + w - 7 - dw, ry + 5, 0xFF758079, false);
			uiClickTargets.add(new ClickRect(x + 3, ry, x + w - 3, ry + rowH, () -> chooseSearchOption(opt)));
			ry += rowH;
		}
	}

	private void renderZoomButtons(GuiGraphics g, int mouseX, int mouseY) {
		int x = mapRight() - 26;
		int y = mapBottom() - 48;
		int s = 20;
		g.fill(x, y, x + s, y + s * 2 + 1, PANEL_BG);
		drawRectOutline(g, x, y, x + s, y + s * 2 + 1, 1, PANEL_BORDER);
		boolean hoverIn = mouseX >= x && mouseX <= x + s && mouseY >= y && mouseY < y + s;
		boolean hoverOut = mouseX >= x && mouseX <= x + s && mouseY > y + s && mouseY <= y + s * 2 + 1;
		if (hoverIn) {
			g.fill(x + 1, y + 1, x + s - 1, y + s, 0x18FFFFFF);
		}
		if (hoverOut) {
			g.fill(x + 1, y + s + 1, x + s - 1, y + s * 2, 0x18FFFFFF);
		}
		g.fill(x + 1, y + s, x + s - 1, y + s + 1, PANEL_BORDER);
		drawCenteredShadow(g, "+", x + s / 2, y + 6, 0xFFE5ECE8);
		drawCenteredShadow(g, "-", x + s / 2, y + s + 6, 0xFFE5ECE8);
		uiClickTargets.add(new ClickRect(x, y, x + s, y + s, () -> zoomBy(1.6f)));
		uiClickTargets.add(new ClickRect(x, y + s + 1, x + s, y + s * 2 + 1, () -> zoomBy(1.0f / 1.6f)));
	}

	private void renderStatusFooter(GuiGraphics g, int mouseX, int mouseY, long now) {
		String err = TerritoryMapService.error();
		boolean hasErr = err != null && !err.isEmpty();
		boolean stale = snapshot != null && (snapshot.stale() || now - snapshot.updatedAtMs() > TerritoryMapService.STALE_AFTER_MS);
		int dot = (hasErr || stale) ? GOLD_COLOR : BRAND_GREEN;
		String msg;
		if (snapshot != null) {
			long age = Math.max(0L, now - snapshot.updatedAtMs());
			msg = (hasErr || stale ? "Delayed" : "Live") + " · updated " + TerritoryMapData.formatAgo(age) + " ago";
			if (hasErr) {
				msg += " (" + err + ")";
			}
		} else if (hasErr) {
			msg = err;
		} else {
			msg = "Loading…";
		}
		int x = mapLeft() + 8;
		int y = mapBottom() - 14;
		boolean refreshing = TerritoryMapService.isRefreshing();
		String btnText = refreshing ? "Refreshing…" : "Refresh";
		int btnW = this.font.width(btnText) + 10;
		int maxMsgW = Math.max(40, mapRight() - 36 - (x + 10) - btnW - 6);
		if (this.font.width(msg) > maxMsgW) {
			msg = this.font.plainSubstrByWidth(msg, Math.max(12, maxMsgW - 8)) + "…";
		}
		g.fill(x, y + 2, x + 5, y + 7, dot);
		g.drawString(this.font, msg, x + 10, y, 0xFFC0C8C3, true);

		int bx = x + 10 + this.font.width(msg) + 6;
		int by = y - 3;
		int bh = 14;
		refreshLeft = bx;
		refreshTop = by;
		refreshRight = bx + btnW;
		refreshBottom = by + bh;
		boolean hover = mouseX >= refreshLeft && mouseX <= refreshRight && mouseY >= refreshTop && mouseY <= refreshBottom;
		int fill = hover ? 0x2EFFFFFF : (refreshing ? 0x2446C67E : PANEL_BG);
		int border = hover ? 0x66FFFFFF : (refreshing ? 0x8C46C67E : PANEL_BORDER);
		int textCol = refreshing ? BRAND_GREEN : (hover ? 0xFFFFFFFF : 0xFFD0D8D3);
		g.fill(refreshLeft, refreshTop, refreshRight, refreshBottom, fill);
		drawRectOutline(g, refreshLeft, refreshTop, refreshRight, refreshBottom, 1, border);
		g.drawString(this.font, btnText, bx + 5, by + 3, textCol, false);
		uiClickTargets.add(new ClickRect(refreshLeft, refreshTop, refreshRight, refreshBottom, () -> TerritoryMapService.requestRefresh(true)));
	}

	private void renderLeaderboard(GuiGraphics g, int mouseX, int mouseY, List<MapTerritory> territories, long now) {
		Map<String, MapGuild> heldGuilds = new HashMap<>();
		Map<String, Integer> heldCounts = new HashMap<>();
		for (MapTerritory t : territories) {
			if (t.guild() == null) {
				continue;
			}
			heldGuilds.putIfAbsent(t.guild().uuid(), t.guild());
			heldCounts.merge(t.guild().uuid(), 1, Integer::sum);
		}

		MapSeason season = TerritoryMapService.season();
		String terrTabLabel = "Territories";
		String srTabLabel = season != null ? "Season " + season.number() + " SR" : "Season SR";
		int tab1W = this.font.width(terrTabLabel) + 12;
		int tab2W = this.font.width(srTabLabel) + 12;
		int toggleW = 18;
		int headerW = 6 + tab1W + 4 + tab2W + 4 + toggleW + 4;

		int x = mapLeft() + 6;
		int bottom = mapBottom() - 20;
		int headerH = 20;
		if (!leaderboardOpen) {
			int w = Math.min(headerW, Math.max(120, mapWidth() - 40));
			int y = bottom - headerH;
			lbLeft = x;
			lbTop = y;
			lbRight = x + w;
			lbBottom = bottom;
			leaderboardMaxScroll = 0;
			g.fill(x, y, x + w, bottom, PANEL_BG);
			drawRectOutline(g, x, y, x + w, bottom, 1, PANEL_BORDER);
			int tx = x + 3;
			tx = drawLeaderboardTabBtn(g, tx, y + 2, tab1W, 16, terrTabLabel, false, mouseX, mouseY, () -> {
				leaderboardTab = LeaderboardTab.TERRITORIES;
				leaderboardScroll = 0;
				leaderboardOpen = true;
			});
			drawLeaderboardTabBtn(g, tx, y + 2, tab2W, 16, srTabLabel, false, mouseX, mouseY, () -> {
				leaderboardTab = LeaderboardTab.SEASON_SR;
				leaderboardScroll = 0;
				leaderboardOpen = true;
			});
			int ax = x + w - toggleW;
			boolean hoverArrow = mouseX >= ax && mouseX <= x + w && mouseY >= y && mouseY <= bottom;
			drawCenteredShadow(g, "\u25B2", ax + toggleW / 2, y + 6, hoverArrow ? 0xFFFFFFFF : 0xFFB0B8B3);
			uiClickTargets.add(new ClickRect(ax, y, x + w, bottom, () -> leaderboardOpen = true));
			return;
		}

		record LbRow(String uuid, String prefix, String name, int rgb, long value, boolean clickable) {
		}
		List<LbRow> rows = new ArrayList<>();
		if (leaderboardTab == LeaderboardTab.SEASON_SR) {
			if (season != null) {
				for (SeasonStanding s : season.standings()) {
					MapGuild gld = heldGuilds.get(s.uuid());
					int rgb = gld != null ? gld.rgb() : TerritoryMapData.hashedRgb(s.name());
					rows.add(new LbRow(s.uuid(), s.prefix(), s.name(), rgb, s.rating(), gld != null));
				}
			}
		} else {
			List<Map.Entry<String, Integer>> sorted = new ArrayList<>(heldCounts.entrySet());
			sorted.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
			for (int i = 0; i < sorted.size() && i < LEADERBOARD_ROWS; i++) {
				String uuid = sorted.get(i).getKey();
				MapGuild gld = heldGuilds.get(uuid);
				rows.add(new LbRow(uuid, gld.prefix(), gld.name(), gld.rgb(), sorted.get(i).getValue(), true));
			}
		}

		int w = Math.min(230, Math.max(headerW, mapWidth() - 52));
		int rowH = 14;
		boolean showSeasonFooter = leaderboardTab == LeaderboardTab.SEASON_SR && season != null && season.endsAtMs() > now;
		int footerH = showSeasonFooter ? 15 : 0;
		int contentH = Math.max(22, rows.size() * rowH + 4);
		int maxListH = Math.max(56, Math.min(182, mapHeight() - 96 - headerH - footerH));
		int listH = Math.min(contentH, maxListH);
		int h = headerH + 1 + listH + footerH;
		int y = bottom - h;
		lbLeft = x;
		lbTop = y;
		lbRight = x + w;
		lbBottom = bottom;
		leaderboardMaxScroll = Math.max(0, contentH - listH);
		leaderboardScroll = Math.max(0, Math.min(leaderboardMaxScroll, leaderboardScroll));

		g.fill(x, y, x + w, bottom, 0xF00B100D);
		drawRectOutline(g, x, y, x + w, bottom, 1, PANEL_BORDER);
		int tx = x + 3;
		tx = drawLeaderboardTabBtn(g, tx, y + 2, tab1W, 16, terrTabLabel, leaderboardTab == LeaderboardTab.TERRITORIES, mouseX, mouseY, () -> {
			if (leaderboardTab == LeaderboardTab.TERRITORIES) {
				leaderboardOpen = false;
			} else {
				leaderboardTab = LeaderboardTab.TERRITORIES;
				leaderboardScroll = 0;
			}
		});
		drawLeaderboardTabBtn(g, tx, y + 2, tab2W, 16, srTabLabel, leaderboardTab == LeaderboardTab.SEASON_SR, mouseX, mouseY, () -> {
			if (leaderboardTab == LeaderboardTab.SEASON_SR) {
				leaderboardOpen = false;
			} else {
				leaderboardTab = LeaderboardTab.SEASON_SR;
				leaderboardScroll = 0;
			}
		});
		int ax = x + w - toggleW;
		boolean hoverArrow = mouseX >= ax && mouseX <= x + w && mouseY >= y && mouseY <= y + headerH;
		drawCenteredShadow(g, "\u25BC", ax + toggleW / 2, y + 6, hoverArrow ? 0xFFFFFFFF : 0xFFB0B8B3);
		uiClickTargets.add(new ClickRect(ax, y, x + w, y + headerH, () -> leaderboardOpen = false));
		g.fill(x + 1, y + headerH, x + w - 1, y + headerH + 1, PANEL_BORDER);

		int listTop = y + headerH + 1;
		int listBottom = listTop + listH;
		g.enableScissor(x + 1, listTop, x + w - 1, listBottom);
		if (rows.isEmpty()) {
			String emptyMsg = leaderboardTab == LeaderboardTab.SEASON_SR ? "Season standings unavailable" : "No territory data yet";
			g.drawString(this.font, emptyMsg, x + 8, listTop + 6, 0xFF758079, false);
		} else {
			int ry = listTop + 2 - leaderboardScroll;
			int leadColRight = x + w - 6;
			int valColRight = x + w - 42;
			for (int i = 0; i < rows.size(); i++) {
				LbRow row = rows.get(i);
				if (ry + rowH >= listTop && ry <= listBottom) {
					boolean hover = row.clickable() && mouseX >= x + 2 && mouseX <= x + w - 2 && mouseY >= Math.max(listTop, ry) && mouseY <= Math.min(listBottom, ry + rowH);
					if (TerritoryMapData.EDEN_GUILD_UUID.equals(row.uuid())) {
						g.fill(x + 2, ry, x + w - 2, ry + rowH, 0x1A46C67E);
					} else if (row.uuid().equals(focusGuildUuid)) {
						g.fill(x + 2, ry, x + w - 2, ry + rowH, 0x22FFFFFF);
					} else if (hover) {
						g.fill(x + 2, ry, x + w - 2, ry + rowH, 0x14FFFFFF);
					}

					String rankStr = String.valueOf(i + 1);
					int rw = this.font.width(rankStr);
					g.drawString(this.font, rankStr, x + 18 - rw, ry + 3, 0xFF707A74, false);
					g.fill(x + 22, ry + 3, x + 29, ry + 10, TerritoryMapData.argb(row.rgb(), 255));

					String valStr = leaderboardTab == LeaderboardTab.SEASON_SR ? TerritoryMapData.formatCompact(row.value()) : String.valueOf(row.value());
					int vw = this.font.width(valStr);
					g.drawString(this.font, valStr, valColRight - vw, ry + 3, 0xFFFFFFFF, false);

					if (i + 1 < rows.size()) {
						long diff = row.value() - rows.get(i + 1).value();
						String leadStr = diff == 0L ? "tied" : "+" + TerritoryMapData.formatCompact(diff);
						int lw = this.font.width(leadStr);
						g.drawString(this.font, leadStr, leadColRight - lw, ry + 3, BRAND_GREEN, false);
					}

					int textX = x + 33;
					int maxNameW = Math.max(20, valColRight - vw - 4 - textX);
					String prefixText = row.prefix().isEmpty() ? "" : row.prefix() + " ";
					int pw = this.font.width(prefixText);
					if (!prefixText.isEmpty() && pw < maxNameW) {
						g.drawString(this.font, prefixText, textX, ry + 3, 0xFF7E8782, false);
					}
					String nameText = this.font.plainSubstrByWidth(row.name(), Math.max(0, maxNameW - pw));
					g.drawString(this.font, nameText, textX + pw, ry + 3, 0xFFDCDCDC, false);

					if (row.clickable()) {
						String guildId = row.uuid();
						uiClickTargets.add(new ClickRect(x + 2, Math.max(listTop, ry), x + w - 2, Math.min(listBottom, ry + rowH), () -> {
							if (guildId.equals(focusGuildUuid)) {
								focusGuildUuid = null;
							} else {
								spotlightGuild(guildId);
							}
						}));
					}
				}
				ry += rowH;
			}
		}
		g.disableScissor();

		if (showSeasonFooter) {
			g.fill(x + 1, listBottom, x + w - 1, listBottom + 1, PANEL_BORDER);
			String ends = "Ends in " + TerritoryMapData.formatAgo(season.endsAtMs() - now);
			g.drawString(this.font, ends, x + 7, listBottom + 4, 0xFF707A74, false);
		}
	}

	private int drawLeaderboardTabBtn(GuiGraphics g, int x, int y, int w, int h, String label, boolean active, int mouseX, int mouseY, Runnable onClick) {
		boolean hover = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
		if (active) {
			g.fill(x, y, x + w, y + h, 0x1EFFFFFF);
			drawRectOutline(g, x, y, x + w, y + h, 1, 0x40FFFFFF);
		} else if (hover) {
			g.fill(x, y, x + w, y + h, 0x14FFFFFF);
		}
		g.drawString(this.font, label, x + 6, y + 4, active ? 0xFFFFFFFF : (hover ? 0xFFD8E0DB : 0xFF909A94), false);
		uiClickTargets.add(new ClickRect(x, y, x + w, y + h, onClick));
		return x + w + 4;
	}

	private void renderCostBreakdownTooltip(GuiGraphics g, int mouseX, int mouseY, List<String> lines) {
		int maxW = 0;
		for (String line : lines) {
			maxW = Math.max(maxW, this.font.width(line));
		}
		int w = maxW + 14;
		int h = 10 + lines.size() * 11;
		int left = mouseX - w - 12;
		if (left < 8) {
			left = mouseX + 12;
		}
		if (left + w > this.width - 8) {
			left = Math.max(8, this.width - w - 8);
		}
		int top = mouseY + 12;
		if (top + h > this.height - 8) {
			top = Math.max(8, this.height - h - 8);
		}
		g.fill(left, top, left + w, top + h, 0xEE0B100D);
		drawRectOutline(g, left, top, left + w, top + h, 1, PANEL_BORDER);
		int ry = top + 6;
		for (int i = 0; i < lines.size(); i++) {
			String line = lines.get(i);
			int color;
			if (i == 0) {
				color = 0xFFFFFFFF;
			} else if (line.startsWith("Total: ")) {
				color = BRAND_GREEN;
			} else if (line.startsWith("Base (")) {
				color = 0xFFE8ECE9;
			} else if (line.startsWith("  • ")) {
				color = GOLD_COLOR;
			} else {
				color = 0xFFB0B8B3;
			}
			g.drawString(this.font, line, left + 7, ry, color, false);
			ry += 11;
		}
	}

	private static List<String> buildCostBreakdownLines(QueueCostBreakdown b) {
		List<String> lines = new ArrayList<>();
		lines.add("Cost Breakdown");
		lines.add("Base (" + b.ownedTerritories() + " owned): " + TerritoryMapData.formatQueueCost((long) b.baseCost()));
		if (b.taxedTerritories().isEmpty()) {
			lines.add("Route tax: None (0 taxed hops)");
		} else {
			int taxedCount = b.taxedTerritories().size();
			double totalTaxPct = 100.0d * (1.0d - Math.pow(0.3d, taxedCount));
			lines.add("Route tax (" + taxedCount + " × 70%): " + String.format(Locale.US, "%.1f%%", totalTaxPct));
			int shown = Math.min(taxedCount, 8);
			for (int i = 0; i < shown; i++) {
				lines.add("  • " + b.taxedTerritories().get(i));
			}
			if (taxedCount > shown) {
				lines.add("  +" + (taxedCount - shown) + " more");
			}
		}
		lines.add("Total: " + TerritoryMapData.formatQueueCost(b.totalCost()));
		return lines;
	}

	private void renderHeadTooltip(GuiGraphics g, int mouseX, int mouseY, MapHeadBox box) {
		int maxW = 0;
		for (String line : box.lines()) {
			maxW = Math.max(maxW, this.font.width(line));
		}
		int w = maxW + 14;
		int h = 10 + box.lines().size() * 11;
		int left = mouseX + 12;
		int top = mouseY + 12;
		if (left + w > this.width - 8) {
			left = mouseX - w - 12;
		}
		if (top + h > this.height - 8) {
			top = Math.max(8, this.height - h - 8);
		}
		left = Math.max(8, left);
		g.fill(left, top, left + w, top + h, 0xEE0B100D);
		drawRectOutline(g, left, top, left + w, top + h, 1, PANEL_BORDER);
		int ry = top + 6;
		for (int i = 0; i < box.lines().size(); i++) {
			String line = box.lines().get(i);
			int color = i == 0 ? 0xFFFFFFFF : ("Inside territory".equals(line) || line.endsWith("(there)") ? WAR_BORDER_GREEN : 0xFFB0B8B3);
			g.drawString(this.font, line, left + 7, ry, color, false);
			ry += 11;
		}
	}

	private void renderHoverCard(GuiGraphics g, int mouseX, int mouseY, MapTerritory t, long now, ActiveAttack atk) {
		List<ResourceType> storageTypes = new ArrayList<>();
		for (ResourceType rt : ResourceType.values()) {
			if (t.resources().get(rt) != null) {
				storageTypes.add(rt);
			}
		}
		int storageRows = storageTypes.size();
		int cardW = storageRows > 0 ? 206 : 166;
		List<String[]> rows = buildStatRows(t, now, atk);
		int cardH = 34 + rows.size() * 12 + (storageRows > 0 ? 16 + storageRows * 12 : 0);
		int left = mouseX + 14;
		int top = mouseY + 14;
		if (left + cardW > this.width - 8) {
			left = mouseX - cardW - 14;
		}
		if (top + cardH > this.height - 8) {
			top = Math.max(8, this.height - cardH - 8);
		}
		left = Math.max(8, left);
		g.fill(left, top, left + cardW, top + cardH, 0xEE0B100D);
		drawRectOutline(g, left, top, left + cardW, top + cardH, 1, PANEL_BORDER);

		String title = this.font.plainSubstrByWidth(t.name(), cardW - (t.hq() ? 26 : 14));
		g.drawString(this.font, title, left + 7, top + 6, 0xFFFFFFFF, false);
		if (t.hq()) {
			g.blit(RenderPipelines.GUI_TEXTURED, HQ_ICON, left + cardW - 18, top + 5, 0f, 0f, 10, 10, 10, 10);
		}
		if (t.guild() != null) {
			String sub = this.font.plainSubstrByWidth(t.guild().name() + " [" + t.guild().prefix() + "]", cardW - 14);
			g.drawString(this.font, sub, left + 7, top + 17, TerritoryMapData.argb(t.guild().legibleRgb(), 255), false);
		} else {
			g.drawString(this.font, "Unclaimed", left + 7, top + 17, 0xFF8C948E, false);
		}

		int ry = top + 31;
		for (String[] row : rows) {
			g.drawString(this.font, row[0], left + 7, ry, 0xFF8C948E, false);
			int vw = this.font.width(row[1]);
			int color = Integer.parseInt(row[2]);
			g.drawString(this.font, row[1], left + cardW - 7 - vw, ry, color, false);
			ry += 12;
		}

		if (storageRows > 0) {
			g.fill(left + 7, ry + 1, left + cardW - 7, ry + 2, PANEL_BORDER);
			ry += 5;
			g.drawString(this.font, "STORAGE", left + 7, ry, 0xFF707A74, false);
			g.drawString(this.font, "PER HOUR", left + cardW - 7 - this.font.width("PER HOUR"), ry, 0xFF707A74, false);
			ry += 11;
			for (ResourceType rt : storageTypes) {
				drawResourceBarRow(g, rt, t.resources().get(rt), left + 7, ry, cardW - 14);
				ry += 12;
			}
		}
	}

	private void drawResourceBarRow(GuiGraphics g, ResourceType rt, MapResource mr, int x, int y, int innerW) {
		int resColor = TerritoryMapData.argb(rt.rgb(), 255);
		g.blit(RenderPipelines.GUI_TEXTURED, rt.icon(), x, y - 1, 0f, 0f, 10, 10, 10, 10);

		int rightEdge = x + innerW;
		int storageRight = rightEdge - 42;
		int barX = x + 14;
		int barW = Math.max(22, storageRight - 60 - barX);
		int barY = y + 2;
		g.fill(barX, barY, barX + barW, barY + 4, 0xFF232B26);
		float ratio = mr.limit() > 0 ? clamp((float) mr.stored() / (float) mr.limit(), 0f, 1f) : 0f;
		int fillW = mr.stored() > 0 ? Math.max(2, Math.round(barW * ratio)) : 0;
		if (fillW > 0) {
			g.fill(barX, barY, barX + fillW, barY + 4, resColor);
		}

		String storedStr = TerritoryMapData.formatCompact(mr.stored());
		String limitStr = "/" + TerritoryMapData.formatCompact(mr.limit());
		int limitW = this.font.width(limitStr);
		int storedW = this.font.width(storedStr);
		g.drawString(this.font, storedStr, storageRight - limitW - storedW, y, 0xFFE8ECE9, false);
		g.drawString(this.font, limitStr, storageRight - limitW, y, 0xFF707A74, false);

		String genStr = mr.generation() > 0 ? "+" + TerritoryMapData.formatCompact(mr.generation()) : "\u2014";
		int genColor = mr.generation() > 0 ? resColor : 0xFF555E59;
		g.drawString(this.font, genStr, rightEdge - this.font.width(genStr), y, genColor, false);
	}

	private void renderInspectPanel(GuiGraphics g, int mouseX, int mouseY, MapTerritory t, long now, ActiveAttack atk) {
		int x = mapRight() - INSPECT_W - 6;
		int y = toolbarBottomY + 6;
		int maxH = Math.max(110, mapBottom() - y - 54);
		int innerW = INSPECT_W - 16;

		// Build lines / sections so we know exact content height for scroll clamping
		List<Runnable> drawOps = new ArrayList<>();
		final int[] cy = {0};
		final int clipTop = y + 34;
		final int[] clipBottom = {y + maxH - 2};

		// Quick actions: Manage & Compass
		int btnY = cy[0];
		int halfW = (innerW - 6) / 2;
		drawOps.add(() -> {
			int ay = y + 36 + btnY - inspectScroll;
			drawPanelActionBtn(g, x + 8, ay, halfW, 16, clipTop, clipBottom[0], "Manage", mouseX, mouseY, () -> runManageCommand(t));
			drawPanelActionBtn(g, x + 8 + halfW + 6, ay, halfW, 16, clipTop, clipBottom[0], "Compass", mouseX, mouseY, () -> runCompassCommand(t.centerX(), t.centerZ()));
		});
		cy[0] += 22;

		for (String[] row : buildStatRows(t, now, atk)) {
			int ry = cy[0];
			boolean isCostRow = "Cost".equals(row[0]);
			drawOps.add(() -> {
				int dy = y + 36 + ry - inspectScroll;
				if (isCostRow) {
					int rowTop = Math.max(clipTop, dy - 1);
					int rowBottom = Math.min(clipBottom[0], dy + 10);
					if (rowTop < rowBottom && mouseX >= x + 6 && mouseX <= x + 8 + innerW + 2 && mouseY >= rowTop && mouseY <= rowBottom) {
						g.fill(x + 6, dy - 1, x + 8 + innerW + 2, dy + 10, 0x16FFFFFF);
						QueueCostBreakdown breakdown = queueCostBreakdownFor(t);
						if (breakdown != null) {
							inspectTooltipLines = buildCostBreakdownLines(breakdown);
						}
					}
				}
				g.drawString(this.font, row[0], x + 8, dy, 0xFF8C948E, false);
				int vw = this.font.width(row[1]);
				g.drawString(this.font, row[1], x + 8 + innerW - vw, dy, Integer.parseInt(row[2]), false);
			});
			cy[0] += 12;
		}

		// Member-only War Squad (Queuer + Going To heads & statuses)
		if (mod != null && mod.isFullMember() && atk != null) {
			Minecraft mc = Minecraft.getInstance();
			cy[0] += 6;
			int squadHdrY = cy[0];
			drawOps.add(() -> g.drawString(this.font, "WAR SQUAD", x + 8, y + 36 + squadHdrY - inspectScroll, 0xFF707A74, false));
			cy[0] += 12;
			if (atk.queuer() != null) {
				WarQueuer q = atk.queuer();
				String qName = AttackTimerMenu.displayName(mc, q.uuid(), q.name());
				int ry = cy[0];
				drawOps.add(() -> {
					int dy = y + 36 + ry - inspectScroll;
					PlayerSkin qSkin = PlayerSkinResolver.skinForId(mc, q.uuid(), q.name());
					PlayerFaceRenderer.draw(g, qSkin, x + 8, dy - 1, 10);
					drawRectOutline(g, x + 7, dy - 2, x + 19, dy + 10, 1, q.inside() ? WAR_BORDER_GREEN : WAR_BORDER_RED);
					g.drawString(this.font, this.font.plainSubstrByWidth(qName, innerW - 56), x + 22, dy, 0xFFFFFFFF, false);
					String badge = "Queuer";
					int bw = this.font.width(badge);
					g.drawString(this.font, badge, x + 8 + innerW - bw, dy, GOLD_COLOR, false);
				});
				cy[0] += 13;
			}
			for (WarGoer goer : atk.going()) {
				String gName = AttackTimerMenu.displayName(mc, goer.uuid(), goer.name());
				int ry = cy[0];
				drawOps.add(() -> {
					int dy = y + 36 + ry - inspectScroll;
					PlayerSkin gSkin = PlayerSkinResolver.skinForId(mc, goer.uuid(), goer.name());
					PlayerFaceRenderer.draw(g, gSkin, x + 8, dy - 1, 10);
					drawRectOutline(g, x + 7, dy - 2, x + 19, dy + 10, 1, goer.inside() ? WAR_BORDER_GREEN : WAR_BORDER_RED);
					g.drawString(this.font, this.font.plainSubstrByWidth(gName, innerW - 62), x + 22, dy, 0xFFD0D6D2, false);
					if (goer.inside()) {
						String stateLabel = "Inside";
						int sw = this.font.width(stateLabel);
						g.drawString(this.font, stateLabel, x + 8 + innerW - sw, dy, WAR_BORDER_GREEN, false);
					}
				});
				cy[0] += 13;
			}
			int hintY = cy[0];
			drawOps.add(() -> g.drawString(this.font, "Right-click territory to toggle Going", x + 8, y + 36 + hintY - inspectScroll, 0xFF707A74, false));
			cy[0] += 11;
		}

		// Resources section (EdenWeb-style bars + per hour)
		cy[0] += 6;
		int resHdrY = cy[0];
		drawOps.add(() -> {
			int dy = y + 36 + resHdrY - inspectScroll;
			g.drawString(this.font, "STORAGE", x + 8, dy, 0xFF707A74, false);
			g.drawString(this.font, "PER HOUR", x + 8 + innerW - this.font.width("PER HOUR"), dy, 0xFF707A74, false);
		});
		cy[0] += 12;
		for (ResourceType rt : ResourceType.values()) {
			MapResource mr = t.resources().get(rt);
			if (mr == null) {
				continue;
			}
			int ry = cy[0];
			drawOps.add(() -> drawResourceBarRow(g, rt, mr, x + 8, y + 36 + ry - inspectScroll, innerW));
			cy[0] += 12;
		}

		// Tower stats section (Eden's own towers are visible only to full guild members)
		boolean hideEdenTower = (mod == null || !mod.isFullMember()) && t.guild() != null && TerritoryMapData.EDEN_GUILD_UUID.equals(t.guild().uuid());
		TowerEstimate tower = (!hideEdenTower && snapshot != null) ? snapshot.towers().get(t.name()) : null;
		int activeLinks = 0;
		if (t.guild() != null && snapshot != null) {
			String ownerUuid = t.guild().uuid();
			for (String neighbor : t.links()) {
				MapTerritory nt = snapshot.byName().get(neighbor);
				if (nt != null && nt.guild() != null && ownerUuid.equals(nt.guild().uuid())) {
					activeLinks++;
				}
			}
		}
		final int activeRouteCount = activeLinks;
		if (tower != null) {
			cy[0] += 6;
			int tHdrY = cy[0];
			drawOps.add(() -> {
				int dy = y + 36 + tHdrY - inspectScroll;
				g.drawString(this.font, "TOWER STATS (" + activeRouteCount + ")", x + 8, dy, 0xFF707A74, false);
				if (tower.estimated()) {
					String fitLabel = switch (tower.fit()) {
						case "assumed" -> "Assumed max";
						case "good" -> "Close fit";
						case "rough" -> "Rough fit";
						default -> "Poor fit";
					};
					int fitColor = "good".equals(tower.fit()) ? BRAND_GREEN : ("poor".equals(tower.fit()) ? ATTACK_RED : GOLD_COLOR);
					int fw = this.font.width(fitLabel);
					g.drawString(this.font, fitLabel, x + 8 + innerW - fw, dy, fitColor, false);
				}
			});
			cy[0] += 12;
			if (!tower.estimated()) {
				String reason = tower.unknownReason();
				if (tower.scoreRange() != null) {
					reason += " Score " + tower.scoreRange()[0] + "-" + tower.scoreRange()[1] + ".";
				}
				for (net.minecraft.util.FormattedCharSequence seq : this.font.split(Component.literal(reason), innerW)) {
					int ry = cy[0];
					drawOps.add(() -> g.drawString(this.font, seq, x + 8, y + 36 + ry - inspectScroll, 0xFF909A94, false));
					cy[0] += 10;
				}
			} else {
				List<String[]> tRows = List.of(new String[]{"Damage", TerritoryMapData.formatCompact(tower.dmgMin()) + "-" + TerritoryMapData.formatCompact(tower.dmgMax()), "Lv " + tower.dmgLv()}, new String[]{"Attack spd", String.format(Locale.ROOT, "%.2f/s", tower.attackSpeed()), "Lv " + tower.atkLv()}, new String[]{"Health", TerritoryMapData.formatCompact(tower.health()), "Lv " + tower.hpLv()}, new String[]{"Defence", Math.round(tower.defencePct()) + "%", "Lv " + tower.defLv()}, new String[]{"Aura", tower.auraLv() > 0 ? "every " + TerritoryMapData.AURA_SECONDS[tower.auraLv()] + "s" : "Off", tower.auraLv() > 0 ? "Lv " + tower.auraLv() : ""}, new String[]{"Volley", tower.volleyLv() > 0 ? "every " + TerritoryMapData.VOLLEY_SECONDS[tower.volleyLv()] + "s" : "Off", tower.volleyLv() > 0 ? "Lv " + tower.volleyLv() : ""}, new String[]{"Multi-atk", tower.multiLv() > 0 ? "2 targets" : "Off", tower.multiLv() > 0 ? "Lv " + tower.multiLv() : ""});
				for (String[] tr : tRows) {
					int ry = cy[0];
					drawOps.add(() -> {
						int dy = y + 36 + ry - inspectScroll;
						g.drawString(this.font, tr[0], x + 8, dy, 0xFF8C948E, false);
						String combined = tr[2].isEmpty() ? tr[1] : tr[1] + " " + tr[2];
						int cw = this.font.width(combined);
						g.drawString(this.font, combined, x + 8 + innerW - cw, dy, "Off".equals(tr[1]) ? 0xFF606863 : 0xFFE8ECE9, false);
					});
					cy[0] += 11;
				}
				if (!tower.economyBonuses().isEmpty()) {
					cy[0] += 4;
					int eHdrY = cy[0];
					drawOps.add(() -> g.drawString(this.font, "ECONOMY BONUSES", x + 8, y + 36 + eHdrY - inspectScroll, 0xFF707A74, false));
					cy[0] += 11;
					for (Map.Entry<String, Integer> e : tower.economyBonuses().entrySet()) {
						int ry = cy[0];
						String lv = "Lv " + e.getValue();
						drawOps.add(() -> {
							int dy = y + 36 + ry - inspectScroll;
							g.drawString(this.font, e.getKey(), x + 8, dy, 0xFF8C948E, false);
							int lw = this.font.width(lv);
							g.drawString(this.font, lv, x + 8 + innerW - lw, dy, 0xFFB8C0BB, false);
						});
						cy[0] += 11;
					}
				}
			}
		}

		int panelH = Math.min(maxH, 42 + cy[0]);
		clipBottom[0] = y + panelH - 2;
		inspectMaxScroll = Math.max(0, 42 + cy[0] - panelH);
		inspectScroll = Math.max(0, Math.min(inspectMaxScroll, inspectScroll));

		g.fill(x, y, x + INSPECT_W, y + panelH, PANEL_BG);
		drawRectOutline(g, x, y, x + INSPECT_W, y + panelH, 1, PANEL_BORDER);

		// Header
		String title = this.font.plainSubstrByWidth(t.name(), innerW - (t.hq() ? 28 : 16));
		g.drawString(this.font, title, x + 8, y + 7, 0xFFFFFFFF, false);
		if (t.hq()) {
			g.blit(RenderPipelines.GUI_TEXTURED, HQ_ICON, x + INSPECT_W - 30, y + 6, 0f, 0f, 10, 10, 10, 10);
		}
		int closeX = x + INSPECT_W - 16;
		g.drawString(this.font, "x", closeX + 3, y + 7, 0xFFB0B8B3, false);
		inspectClickTargets.add(new ClickRect(closeX, y + 4, closeX + 12, y + 18, () -> {
			selectedName = null;
			inspectScroll = 0;
		}));

		if (t.guild() != null) {
			String sub = this.font.plainSubstrByWidth(t.guild().name() + " [" + t.guild().prefix() + "]", innerW);
			g.drawString(this.font, sub, x + 8, y + 19, TerritoryMapData.argb(t.guild().legibleRgb(), 255), false);
		} else {
			g.drawString(this.font, "Unclaimed", x + 8, y + 19, 0xFF8C948E, false);
		}
		g.fill(x + 8, y + 31, x + INSPECT_W - 8, y + 32, PANEL_BORDER);

		g.enableScissor(x + 1, clipTop, x + INSPECT_W - 1, clipBottom[0]);
		for (Runnable op : drawOps) {
			op.run();
		}
		g.disableScissor();
	}

	private void drawPanelActionBtn(GuiGraphics g, int x, int y, int w, int h, int clipTop, int clipBottom, String label, int mouseX, int mouseY, Runnable action) {
		boolean visibleBtn = y + h >= clipTop && y <= clipBottom;
		boolean hover = visibleBtn && mouseX >= x && mouseX <= x + w && mouseY >= Math.max(clipTop, y) && mouseY <= Math.min(clipBottom, y + h);
		g.fill(x, y, x + w, y + h, hover ? 0x26FFFFFF : 0x14FFFFFF);
		drawRectOutline(g, x, y, x + w, y + h, 1, PANEL_BORDER);
		drawCenteredShadow(g, label, x + w / 2, y + 4, hover ? 0xFFFFFFFF : 0xFFD8E0DB);
		if (visibleBtn) {
			inspectClickTargets.add(new ClickRect(x, Math.max(clipTop, y), x + w, Math.min(clipBottom, y + h), action));
		}
	}

	private void refreshBestRouteHops() {
		Minecraft mc = Minecraft.getInstance();
		UUID playerUuid = mc != null && mc.player != null ? mc.player.getUUID() : (mc != null && mc.getUser() != null ? mc.getUser().getProfileId() : null);
		if (playerUuid != null) {
			TerritoryMapService.requestPlayerGuild(playerUuid);
		}
		String gUuid = TerritoryMapService.playerGuildUuid();
		String gName = TerritoryMapService.playerGuildName();
		String key = gUuid + "|" + gName;
		if (snapshot != bestRouteSnapshot || !key.equals(bestRouteGuildKey)) {
			bestRouteSnapshot = snapshot;
			bestRouteGuildKey = key;
			bestRouteInfo = TerritoryMapData.computeBestRouteInfo(snapshot, gUuid, gName);
			cachedQueueCosts.clear();
		}
	}

	private QueueCostBreakdown queueCostBreakdownFor(MapTerritory t) {
		String key = TerritoryMapData.normalizeTerritoryKey(t.name());
		if (cachedQueueCosts.containsKey(key)) {
			return cachedQueueCosts.get(key);
		}
		QueueCostBreakdown breakdown = TerritoryMapData.computeBestRouteQueueCostBreakdown(bestRouteInfo, t);
		cachedQueueCosts.put(key, breakdown);
		return breakdown;
	}

	private List<String[]> buildStatRows(MapTerritory t, long now, ActiveAttack atk) {
		List<String[]> rows = new ArrayList<>();
		if (atk != null) {
			String timePart = atk.timeText().isEmpty() ? "Active" : atk.timeText();
			String info = timePart + (atk.queuerName().isEmpty() ? "" : " · " + atk.queuerName());
			rows.add(new String[]{"Our attack", info, String.valueOf(ATTACK_RED)});
		}
		String held = t.guild() != null && t.acquiredMs() > 0L ? TerritoryMapData.formatHeld(now - t.acquiredMs()) : "—";
		rows.add(new String[]{"Held", held, String.valueOf(0xFFE8ECE9)});

		long cd = TerritoryMapData.cooldownLeftMs(t.acquiredMs(), now);
		rows.add(new String[]{"Cooldown", cd > 0L ? TerritoryMapData.formatCountdown(cd) : "Ready", String.valueOf(cd > 0L ? GOLD_COLOR : BRAND_GREEN)});

		int bonus = TerritoryMapData.treasuryBonusPct(t.treasury());
		String trText = TerritoryMapData.formatTier(t.treasury()) + (bonus > 0 ? " +" + bonus + "%" : "");
		rows.add(new String[]{"Treasury", trText, String.valueOf(TerritoryMapData.treasuryColorRgb(t.treasury()))});

		rows.add(new String[]{"Defence", TerritoryMapData.formatTier(t.defence()), String.valueOf(TerritoryMapData.defenceColorRgb(t.defence()))});

		String queueTime = TerritoryMapData.formatQueueTime(bestRouteInfo.hops().get(TerritoryMapData.normalizeTerritoryKey(t.name())));
		if (queueTime != null) {
			rows.add(new String[]{"Attack", queueTime, String.valueOf(0xFF55FFFF)});
		}
		QueueCostBreakdown breakdown = queueCostBreakdownFor(t);
		String queueCost = breakdown != null ? TerritoryMapData.formatQueueCost(breakdown.totalCost()) : null;
		if (queueCost != null) {
			rows.add(new String[]{"Cost", queueCost, String.valueOf(BRAND_GREEN)});
		}
		return rows;
	}

	static void drawCooldown(GuiGraphics g, float sx, float sy, float sw, float sh, long leftMs) {
		int x = Math.round(sx);
		int y = Math.round(sy);
		int w = Math.max(1, Math.round(sw));
		int h = Math.max(1, Math.round(sh));
		g.fill(x, y, x + w, y + h, 0x3DE9C15E);
		drawRectOutline(g, x, y, x + w, y + h, 1, 0x8CE9C15E);

		float remaining = ((float) leftMs / (float) TerritoryMapData.COOLDOWN_MS) * (w + h);
		float mid = x + w / 2f;
		float[][] legs = new float[][]{{mid, y + h, x + w, y + h}, {x + w, y + h, x + w, y}, {x + w, y, mid, y}};
		for (float[] leg : legs) {
			if (remaining <= 0f) {
				break;
			}
			float len = (float) Math.hypot(leg[2] - leg[0], leg[3] - leg[1]);
			if (len <= 0f) {
				continue;
			}
			float t = Math.min(1f, remaining / len);
			float ex = leg[0] + (leg[2] - leg[0]) * t;
			float ey = leg[1] + (leg[3] - leg[1]) * t;
			drawLine(g, leg[0], leg[1], ex, ey, 2.0f, 0xFFFFE08A);
			drawLine(g, 2f * mid - leg[0], leg[1], 2f * mid - ex, ey, 2.0f, 0xFFFFE08A);
			remaining -= len;
		}
	}

	private void drawBadge(GuiGraphics g, String text, int right, int top) {
		int w = this.font.width(text) + 6;
		int x1 = right - w - 2;
		int y1 = top + 2;
		g.fill(x1, y1, x1 + w, y1 + 11, 0xFFFFFFFF);
		g.drawString(this.font, text, x1 + 3, y1 + 2, 0xFF0B100D, false);
	}

	private float chooseTagScale(int tagW, float sw, float sh) {
		if (tagW <= 0) {
			return 1.0f;
		}
		for (float s : TAG_SCALES) {
			if (tagW * s <= sw - 3f && 9f * s <= sh - 2f) {
				return s;
			}
		}
		return 0f;
	}

	private void drawCenteredShadowScaled(GuiGraphics g, String text, float cx, float y, float scale, int color) {
		if (scale >= 0.99f) {
			drawCenteredShadow(g, text, Math.round(cx), Math.round(y), color);
			return;
		}
		int w = this.font.width(text);
		g.pose().pushMatrix();
		g.pose().translate(cx, y);
		g.pose().scale(scale, scale);
		g.drawString(this.font, text, -w / 2, 0, color, true);
		g.pose().popMatrix();
	}

	private void drawCenteredShadow(GuiGraphics g, String text, int cx, int y, int color) {
		int w = this.font.width(text);
		g.drawString(this.font, text, cx - w / 2, y, color, true);
	}

	static void drawRectOutline(GuiGraphics g, int x1, int y1, int x2, int y2, int t, int color) {
		if (x2 <= x1 || y2 <= y1) {
			return;
		}
		g.fill(x1, y1, x2, y1 + t, color);
		g.fill(x1, y2 - t, x2, y2, color);
		g.fill(x1, y1 + t, x1 + t, y2 - t, color);
		g.fill(x2 - t, y1 + t, x2, y2 - t, color);
	}

	static void drawLine(GuiGraphics g, float x1, float y1, float x2, float y2, float thickness, int color) {
		float dx = x2 - x1;
		float dy = y2 - y1;
		float len = (float) Math.hypot(dx, dy);
		if (len < 0.5f) {
			return;
		}
		float angle = (float) Math.atan2(dy, dx);
		int halfT = Math.max(1, Math.round(thickness));
		g.pose().pushMatrix();
		g.pose().translate(x1, y1);
		g.pose().rotate(angle);
		g.fill(0, -halfT / 2, Math.round(len), Math.max(1, halfT - halfT / 2), color);
		g.pose().popMatrix();
	}

	// ---- Camera & Selection -------------------------------------------------

	private void fitAll(boolean animate) {
		if (animate) {
			saveCameraOnClose = true;
		}
		flyToRect(boundsMinX, boundsMinZ, boundsMaxX, boundsMaxZ, MAX_SCALE, animate);
		fitted = true;
	}

	private void centerOnPlayer() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}
		double px = mc.player.getX();
		double pz = mc.player.getZ();
		if (px < TerritoryMapData.MAP_X || px > TerritoryMapData.MAP_X + TerritoryMapData.MAP_W || pz < TerritoryMapData.MAP_Z || pz > TerritoryMapData.MAP_Z + TerritoryMapData.MAP_H) {
			return;
		}
		saveCameraOnClose = true;
		flyTo((float) px, (float) pz, Math.max(camScale, 1.0f), true, 350L);
	}

	private boolean centerOnPlayerImmediate() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return false;
		}
		double px = mc.player.getX();
		double pz = mc.player.getZ();
		if (px < TerritoryMapData.MAP_X || px > TerritoryMapData.MAP_X + TerritoryMapData.MAP_W || pz < TerritoryMapData.MAP_Z || pz > TerritoryMapData.MAP_Z + TerritoryMapData.MAP_H) {
			return false;
		}
		setCenter((float) px, (float) pz, DEFAULT_PLAYER_ZOOM);
		return true;
	}

	private void flyToRect(int minX, int minZ, int maxX, int maxZ, float maxScale, boolean animate) {
		if (this.width <= 0 || this.height <= 0) {
			return;
		}
		float pad = 48f;
		float rightReserved = selectedName != null ? (INSPECT_W + 20f) : 0f;
		float scaleX = (mapWidth() - rightReserved - pad * 2f) / Math.max(1, maxX - minX);
		float scaleZ = (mapHeight() - pad * 2f) / Math.max(1, maxZ - minZ);
		float scale = clamp(Math.min(scaleX, scaleZ), MIN_SCALE, maxScale);
		float cx = (minX + maxX) / 2f + rightReserved / 2f / scale;
		float cz = (minZ + maxZ) / 2f;
		flyTo(cx, cz, scale, animate, 420L);
	}

	private void zoomBy(float factor) {
		saveCameraOnClose = true;
		float cx = camX + viewCenterX() / camScale;
		float cz = camZ + viewCenterY() / camScale;
		flyTo(cx, cz, clamp(camScale * factor, MIN_SCALE, MAX_SCALE), true, 220L);
	}

	private void zoomAt(double screenX, double screenY, float factor) {
		saveCameraOnClose = true;
		float nextScale = clamp(camScale * factor, MIN_SCALE, MAX_SCALE);
		float wx = camX + (float) screenX / camScale;
		float wz = camZ + (float) screenY / camScale;
		setCenter(wx - (float) screenX / nextScale + viewCenterX() / nextScale, wz - (float) screenY / nextScale + viewCenterY() / nextScale, nextScale);
	}

	private void setCenter(float cx, float cz, float scale) {
		float x = clamp(cx, TerritoryMapData.MAP_X, TerritoryMapData.MAP_X + TerritoryMapData.MAP_W);
		float z = clamp(cz, TerritoryMapData.MAP_Z, TerritoryMapData.MAP_Z + TerritoryMapData.MAP_H);
		camScale = scale;
		camX = x - viewCenterX() / scale;
		camZ = z - viewCenterY() / scale;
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
		float p = Math.min(1f, (float) (System.nanoTime() - flyStartNs) / (float) flyDurationNs);
		float e = 1f - (float) Math.pow(1f - p, 3);
		float scale = flyFromScale * (float) Math.pow(flyToScale / flyFromScale, e);
		setCenter(flyFromCx + (flyToCx - flyFromCx) * e, flyFromCz + (flyToCz - flyFromCz) * e, scale);
		if (p >= 1f) {
			flying = false;
		}
	}

	private void selectTerritory(String name, boolean fly) {
		selectedName = name;
		inspectScroll = 0;
		focusGuildUuid = null;
		if (fly && name != null && snapshot != null) {
			MapTerritory t = snapshot.byName().get(name);
			if (t != null) {
				saveCameraOnClose = true;
				flyToRect(t.minX(), t.minZ(), t.maxX(), t.maxZ(), 2.2f, true);
			}
		}
	}

	private void spotlightGuild(String uuid) {
		selectedName = null;
		focusGuildUuid = uuid;
		if (snapshot == null || uuid == null) {
			return;
		}
		int minX = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		boolean any = false;
		for (MapTerritory t : snapshot.territories()) {
			if (t.guild() != null && uuid.equals(t.guild().uuid())) {
				minX = Math.min(minX, t.minX());
				minZ = Math.min(minZ, t.minZ());
				maxX = Math.max(maxX, t.maxX());
				maxZ = Math.max(maxZ, t.maxZ());
				any = true;
			}
		}
		if (any) {
			saveCameraOnClose = true;
			flyToRect(minX, minZ, maxX, maxZ, 2.2f, true);
		}
	}

	private void chooseSearchOption(SearchOption opt) {
		if (opt.isGuild()) {
			spotlightGuild(opt.key());
		} else {
			selectTerritory(opt.key(), true);
		}
		searchBox.setValue("");
		searchBox.setFocused(false);
		searchOpen = false;
	}

	private MapGuild findFocusedGuild(List<MapTerritory> territories) {
		if (focusGuildUuid == null) {
			return null;
		}
		for (MapTerritory t : territories) {
			if (t.guild() != null && focusGuildUuid.equals(t.guild().uuid())) {
				return t.guild();
			}
		}
		return null;
	}

	private void updateHoverAt(double mouseX, double mouseY, boolean hasInspect) {
		if (isMouseOverChrome(mouseX, mouseY, hasInspect)) {
			hoveredName = null;
			return;
		}
		MapTerritory t = grid.at(camX + mouseX / camScale, camZ + mouseY / camScale);
		hoveredName = t != null ? t.name() : null;
	}

	private boolean isMouseOverChrome(double mouseX, double mouseY, boolean hasInspect) {
		if (!isInsideMapViewport(mouseX, mouseY)) {
			return true;
		}
		if (mouseY <= toolbarBottomY + 4) {
			return true;
		}
		if (colorMenuOpen || (searchOpen && !searchOptions.isEmpty())) {
			return true;
		}
		if (mouseX >= lbLeft && mouseX <= lbRight && mouseY >= lbTop && mouseY <= lbBottom) {
			return true;
		}
		if (mouseX >= refreshLeft && mouseX <= refreshRight && mouseY >= refreshTop && mouseY <= refreshBottom) {
			return true;
		}
		if (mouseX >= mapRight() - 30 && mouseY >= mapBottom() - 52) {
			return true;
		}
		return hasInspect && mouseX >= mapRight() - INSPECT_W - 10 && mouseY >= toolbarBottomY + 4;
	}

	private void runManageCommand(MapTerritory t) {
		Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
		var conn = mc.getConnection();
		String safeName = t != null ? TerritoryMapData.sanitizeText(TerritoryManagementSession.cleanHoverName(t.name()), 96) : "";
		if (conn == null || safeName.isEmpty()) {
			return;
		}
		if (!TerritoryManageMapScreen.isWarActive()) {
			conn.sendCommand("gu territory " + safeName);
			TerritoryManageMapScreen.armExternalManageFallback(safeName, false);
		} else {
			TerritoryManageMapScreen.armExternalManageFallback(safeName, true);
		}
	}

	static void runCompassCommand(int worldX, int worldZ) {
		Minecraft mc = Minecraft.getInstance();
		var conn = mc.getConnection();
		if (conn != null) {
			conn.sendCommand("compass " + worldX + " " + worldZ);
			mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.EXPERIENCE_ORB_PICKUP, 1.25f));
			if (mc.player != null) {
				mc.player.displayClientMessage(Component.literal("Compass set to (" + worldX + ", " + worldZ + ")").withStyle(ChatFormatting.GREEN), false);
			}
		}
	}

	// ---- Input --------------------------------------------------------------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		double mx = event.x();
		double my = event.y();

		// Reverse order ensures floating dropdowns rendered last take precedence over underlying toolbar buttons.
		for (int i = uiClickTargets.size() - 1; i >= 0; i--) {
			ClickRect target = uiClickTargets.get(i);
			if (target.contains(mx, my)) {
				boolean handledButton = target.anyButton() ? (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT || event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT || event.button() == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) : event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT;
				if (handledButton) {
					playClickSound();
					target.handler().onClick(event.button(), event.hasShiftDown(), event.hasControlDown());
				}
				return true;
			}
		}
		for (int i = inspectClickTargets.size() - 1; i >= 0; i--) {
			ClickRect target = inspectClickTargets.get(i);
			if (target.contains(mx, my)) {
				if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
					playClickSound();
					target.handler().onClick(event.button(), event.hasShiftDown(), event.hasControlDown());
				}
				return true;
			}
		}
		if (searchBox != null && searchBox.isMouseOver(mx, my)) {
			colorMenuOpen = false;
			searchBox.setFocused(true);
			releaseMovementKeys();
			searchOpen = !searchBox.getValue().isBlank();
			return searchBox.mouseClicked(event, doubleClick);
		}
		if (searchBox != null) {
			searchBox.setFocused(false);
		}
		if (colorMenuOpen) {
			colorMenuOpen = false;
			return true;
		}
		if (searchOpen) {
			searchOpen = false;
			return true;
		}

		// Middle-click anywhere inside the map sets Wynncraft compass
		if (event.button() == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && isInsideMapViewport(mx, my)) {
			int wx = (int) Math.round(camX + mx / camScale);
			int wz = (int) Math.round(camZ + my / camScale);
			runCompassCommand(wx, wz);
			return true;
		}

		// Shift + Right-click on a territory opens /gu territory <name>
		if (event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT && event.hasShiftDown() && isInsideMapViewport(mx, my)) {
			MapTerritory t = grid.at(camX + mx / camScale, camZ + my / camScale);
			if (t != null) {
				runManageCommand(t);
				return true;
			}
		}

		// Plain Right-click on an attacked territory toggles Going To (members only, synced with AttackTimerMenu)
		if (event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT && !event.hasShiftDown() && !isMouseOverChrome(mx, my, selectedName != null) && mod != null && mod.isFullMember()) {
			MapTerritory t = grid.at(camX + mx / camScale, camZ + my / camScale);
			ActiveAttack atk = attackFor(t);
			if (atk == null) {
				for (int i = attackClickBoxes.size() - 1; i >= 0; i--) {
					if (attackClickBoxes.get(i).contains(mx, my)) {
						atk = attackClickBoxes.get(i).attack();
						break;
					}
				}
			}
			if (atk != null && AttackTimerMenu.toggleGoing(atk.territory())) {
				playClickSound();
				return true;
			}
		}

		if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT && !isMouseOverChrome(mx, my, selectedName != null)) {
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
			if (!dragMoved && Math.hypot(mx - pressX, my - pressY) > TAP_SLOP_PX) {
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
				double mx = event.x();
				double my = event.y();
				long now = System.currentTimeMillis();
				boolean isDouble = now - lastTapMs < DOUBLE_TAP_MS && Math.hypot(mx - lastTapX, my - lastTapY) < 24.0;
				lastTapMs = isDouble ? 0L : now;
				lastTapX = mx;
				lastTapY = my;
				if (isDouble) {
					saveCameraOnClose = true;
					float nextScale = clamp(camScale * 2f, MIN_SCALE, MAX_SCALE);
					float wx = camX + (float) mx / camScale;
					float wz = camZ + (float) my / camScale;
					flyTo(wx - (float) mx / nextScale + viewCenterX() / nextScale, wz - (float) my / nextScale + viewCenterY() / nextScale, nextScale, true, 260L);
				} else {
					MapTerritory t = grid.at(camX + mx / camScale, camZ + my / camScale);
					selectTerritory(t != null ? t.name() : null, false);
				}
			}
			return true;
		}
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double dx, double dy) {
		if (leaderboardOpen && mouseX >= lbLeft && mouseX <= lbRight && mouseY >= lbTop && mouseY <= lbBottom && leaderboardMaxScroll > 0) {
			leaderboardScroll = (int) Math.max(0, Math.min(leaderboardMaxScroll, leaderboardScroll - dy * 14.0));
			return true;
		}
		if (selectedName != null && mouseX >= mapRight() - INSPECT_W - 10 && mouseY >= toolbarBottomY + 4 && inspectMaxScroll > 0) {
			inspectScroll = (int) Math.max(0, Math.min(inspectMaxScroll, inspectScroll - dy * 16.0));
			return true;
		}
		if (!isInsideMapViewport(mouseX, mouseY)) {
			return false;
		}
		flying = false;
		zoomAt(mouseX, mouseY, (float) Math.exp(dy * 0.16));
		return true;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (searchBox != null && searchBox.isFocused()) {
			if (searchOpen && !searchOptions.isEmpty()) {
				if (event.key() == GLFW.GLFW_KEY_DOWN) {
					searchActiveIndex = (searchActiveIndex + 1) % searchOptions.size();
					return true;
				}
				if (event.key() == GLFW.GLFW_KEY_UP) {
					searchActiveIndex = (searchActiveIndex - 1 + searchOptions.size()) % searchOptions.size();
					return true;
				}
				if (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER) {
					chooseSearchOption(searchOptions.get(searchActiveIndex));
					return true;
				}
			}
			if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
				searchOpen = false;
				searchBox.setFocused(false);
				syncMovementKeyHolds();
				return true;
			}
			return searchBox.keyPressed(event);
		}

		// Tap-to-toggle on the territory map keybind when search box is unfocused
		if (mod != null && mod.openTerritoryMapKey() != null && mod.openTerritoryMapKey().matches(event)) {
			this.onClose();
			return true;
		}
		if (event.key() == GLFW.GLFW_KEY_EQUAL || event.key() == GLFW.GLFW_KEY_KP_ADD) {
			zoomBy(1.6f);
			return true;
		}
		if (event.key() == GLFW.GLFW_KEY_MINUS || event.key() == GLFW.GLFW_KEY_KP_SUBTRACT) {
			zoomBy(1.0f / 1.6f);
			return true;
		}
		if (event.key() == GLFW.GLFW_KEY_R) {
			TerritoryMapService.requestRefresh(true);
			return true;
		}
		if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
			if (colorMenuOpen) {
				colorMenuOpen = false;
				return true;
			}
			if (selectedName != null || focusGuildUuid != null) {
				selectedName = null;
				focusGuildUuid = null;
				return true;
			}
		}
		InputConstants.Key key = InputConstants.getKey(event);
		if (isMovementKey(key)) {
			KeyMapping.set(key, true);
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean keyReleased(KeyEvent event) {
		if (searchBox == null || !searchBox.isFocused()) {
			InputConstants.Key key = InputConstants.getKey(event);
			if (isMovementKey(key)) {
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

	@Override
	public void removed() {
		super.removed();
		syncMovementKeyHolds();
		if (saveCameraOnClose && this.width > 0 && this.height > 0 && camScale > 0f) {
			savedCenterX = clamp(flying ? flyToCx : (camX + viewCenterX() / camScale), TerritoryMapData.MAP_X, TerritoryMapData.MAP_X + TerritoryMapData.MAP_W);
			savedCenterZ = clamp(flying ? flyToCz : (camZ + viewCenterY() / camScale), TerritoryMapData.MAP_Z, TerritoryMapData.MAP_Z + TerritoryMapData.MAP_H);
			savedScale = clamp(flying ? flyToScale : camScale, MIN_SCALE, MAX_SCALE);
			Minecraft mc = Minecraft.getInstance();
			if (mc != null && mc.player != null) {
				savedCameraAccount = mc.player.getUUID();
			}
			hasSavedCamera = true;
		}
		TerritoryMapService.noteMapUsed();
		TerritoryMapTexture.scheduleRelease();
	}

	private static KeyMapping[] movementKeys(Options options) {
		return new KeyMapping[]{options.keyUp, options.keyDown, options.keyLeft, options.keyRight, options.keyJump, options.keyShift, options.keySprint};
	}

	static void syncMovementKeyHolds() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.options == null || mc.getWindow() == null) {
			return;
		}
		Window window = mc.getWindow();
		for (KeyMapping mapping : movementKeys(mc.options)) {
			InputConstants.Key key = KeyBindingHelper.getBoundKeyOf(mapping);
			if (key.getType() == InputConstants.Type.KEYSYM && key.getValue() != GLFW.GLFW_KEY_UNKNOWN) {
				KeyMapping.set(key, InputConstants.isKeyDown(window, key.getValue()));
			}
		}
	}

	static void releaseMovementKeys() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.options == null) {
			return;
		}
		for (KeyMapping mapping : movementKeys(mc.options)) {
			InputConstants.Key key = KeyBindingHelper.getBoundKeyOf(mapping);
			if (key != InputConstants.UNKNOWN) {
				KeyMapping.set(key, false);
			}
		}
	}

	static boolean isMovementKey(InputConstants.Key key) {
		if (key == null || key.getType() != InputConstants.Type.KEYSYM || key.getValue() == GLFW.GLFW_KEY_UNKNOWN) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.options == null) {
			return false;
		}
		for (KeyMapping mapping : movementKeys(mc.options)) {
			if (KeyBindingHelper.getBoundKeyOf(mapping).equals(key)) {
				return true;
			}
		}
		return false;
	}

	@Override
	public void onClose() {
		if (this.minecraft != null) {
			this.minecraft.setScreen(parent);
		}
	}

	static void playClickSound() {
		Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
	}

	static float clamp(float value, float min, float max) {
		return Math.min(max, Math.max(min, value));
	}
}
