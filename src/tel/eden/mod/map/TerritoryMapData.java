package tel.eden.mod.map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.resources.Identifier;

/**
 * Client-side territory map data model, spatial hit-testing grid, formatting
 * helpers, and direct Wynncraft/Athena API parsers (mirrors {@code EdenWeb/lib/wynn/territory-map.ts}).
 */
public final class TerritoryMapData {
	private TerritoryMapData() {
	}

	/** Eden's Wynncraft guild UUID (used to hide Eden's own tower estimates from non-members). */
	public static final String EDEN_GUILD_UUID = "221efb28-7f93-4d5d-b219-9ddf43f7418b";

	private static final int MAX_TERRITORIES = 2_000;
	private static final int MAX_LINKS = 64;
	private static final int MAX_RESOURCES = 16;
	private static final int MAX_NAME_LEN = 96;
	private static final int MAX_PREFIX_LEN = 16;
	private static final int MAX_UUID_LEN = 64;
	private static final Set<String> VALID_TIERS = Set.of("VERY_LOW", "LOW", "MEDIUM", "HIGH", "VERY_HIGH");

	/** World-space bounds of the bundled {@code wynncraft_map_overview.jpg} render. */
	public static final int MAP_X = -2560;
	public static final int MAP_Z = -6656;
	public static final int MAP_W = 4608;
	public static final int MAP_H = 6656;

	/** Freshly captured territories cannot be attacked for 10 minutes. */
	public static final long COOLDOWN_MS = 10L * 60L * 1000L;
	private static final int CITY_EMERALDS_BASE = 18_000;
	private static final int DOUBLE_MATERIAL_BASE = 7_200;

	public static final int[] AURA_SECONDS = {0, 24, 18, 12};
	public static final int[] VOLLEY_SECONDS = {0, 20, 15, 10};

	public enum ResourceType {
		EMERALD("Emeralds", "Emerald cities", "edenmod:textures/map/icons/emerald.png", 0x46C67E), ORE("Ore", "Ore", "edenmod:textures/map/icons/ore.png", 0xD6A0AA), WOOD("Wood", "Wood", "edenmod:textures/map/icons/wood.png", 0xC48648), FISH("Fish", "Fish", "edenmod:textures/map/icons/fish.png", 0x60AAD6), CROP("Crops", "Crops", "edenmod:textures/map/icons/crop.png", 0xE9C15E);

		private final String label;
		private final String menuLabel;
		private final Identifier icon;
		private final int rgb;

		ResourceType(String label, String menuLabel, String iconPath, int rgb) {
			this.label = label;
			this.menuLabel = menuLabel;
			this.icon = Identifier.parse(iconPath);
			this.rgb = rgb;
		}

		public String label() {
			return label;
		}

		public String menuLabel() {
			return menuLabel;
		}

		public Identifier icon() {
			return icon;
		}

		public int rgb() {
			return rgb;
		}

		public static ResourceType fromWire(String wire) {
			if (wire == null) {
				return null;
			}
			for (ResourceType t : values()) {
				if (t.name().equals(wire)) {
					return t;
				}
			}
			return null;
		}
	}

	public enum ColorMode {
		OWNERS("Guild colors", null), EMERALD("Emerald cities", ResourceType.EMERALD), ORE("Ore producers", ResourceType.ORE), WOOD("Wood producers", ResourceType.WOOD), FISH("Fish producers", ResourceType.FISH), CROP("Crops producers", ResourceType.CROP);

		private final String buttonLabel;
		private final ResourceType resource;

		ColorMode(String buttonLabel, ResourceType resource) {
			this.buttonLabel = buttonLabel;
			this.resource = resource;
		}

		public String buttonLabel() {
			return buttonLabel;
		}

		public ResourceType resource() {
			return resource;
		}
	}

	/** Territory defence / treasury tier levels, lowest first (mirrors Wynntils {@code GuildResourceValues}). */
	public enum TierLevel {
		VERY_LOW("Very Low", "V.Low", 1), LOW("Low", "Low", 2), MEDIUM("Medium", "Med", 3), HIGH("High", "High", 4), VERY_HIGH("Very High", "V.High", 5);

		private final String label;
		private final String shortLabel;
		private final int level;

		TierLevel(String label, String shortLabel, int level) {
			this.label = label;
			this.shortLabel = shortLabel;
			this.level = level;
		}

		public String label() {
			return label;
		}

		public String shortLabel() {
			return shortLabel;
		}

		public int level() {
			return level;
		}

		public static TierLevel fromWire(String wire) {
			if (wire == null) {
				return null;
			}
			for (TierLevel v : values()) {
				if (v.name().equals(wire)) {
					return v;
				}
			}
			return null;
		}
	}

	/** Comparison mode for territory defence/treasury filters. */
	public enum TierFilterMode {
		EXACT("", ""), HIGHER("+", " and higher"), LOWER("-", " and lower");

		private final String suffix;
		private final String descriptionSuffix;

		TierFilterMode(String suffix, String descriptionSuffix) {
			this.suffix = suffix;
			this.descriptionSuffix = descriptionSuffix;
		}

		public String suffix() {
			return suffix;
		}

		public String descriptionSuffix() {
			return descriptionSuffix;
		}
	}

	/** Immutable tier filter matching Wynntils' defense/treasury cycling filter behavior. */
	public record TierFilter(boolean enabled, TierLevel level, TierFilterMode mode) {
		public static final TierFilter OFF = new TierFilter(false, TierLevel.VERY_HIGH, TierFilterMode.EXACT);

		public boolean matches(String tierWire) {
			if (!enabled) {
				return true;
			}
			TierLevel actual = TierLevel.fromWire(tierWire);
			if (actual == null) {
				return false;
			}
			return switch (mode) {
				case EXACT -> actual.level() == level.level();
				case HIGHER -> actual.level() >= level.level();
				case LOWER -> actual.level() <= level.level();
			};
		}

		public TierFilter cycle(boolean forward, boolean reset, boolean shiftDown, boolean ctrlDown) {
			if (reset) {
				return OFF;
			}
			TierFilterMode nextMode = shiftDown ? TierFilterMode.HIGHER : (ctrlDown ? TierFilterMode.LOWER : TierFilterMode.EXACT);
			TierLevel[] vals = TierLevel.values();
			int minIdx = nextMode == TierFilterMode.EXACT ? 0 : 1;
			int maxIdx = nextMode == TierFilterMode.EXACT ? vals.length - 1 : vals.length - 2;
			if (!enabled) {
				return new TierFilter(true, vals[forward ? minIdx : maxIdx], nextMode);
			}
			int idx = level.ordinal();
			if (mode != nextMode) {
				int nextIdx = forward ? (idx < minIdx || idx >= maxIdx ? minIdx : idx + 1) : (idx <= minIdx || idx > maxIdx ? maxIdx : idx - 1);
				return new TierFilter(true, vals[nextIdx], nextMode);
			}
			if (forward) {
				return idx >= maxIdx ? OFF : new TierFilter(true, vals[idx + 1], nextMode);
			}
			return idx <= minIdx ? OFF : new TierFilter(true, vals[idx - 1], nextMode);
		}

		public String buttonText(String prefix) {
			return !enabled ? prefix : prefix + ": " + level.shortLabel() + mode.suffix();
		}

		public String statusText() {
			return !enabled ? "Off" : level.label() + mode.descriptionSuffix();
		}
	}

	public record MapGuild(String uuid, String name, String prefix, String colorHex, int rgb, int legibleRgb) {
	}

	public record MapResource(int base, int generation, int stored, int limit) {
	}

	public record MapTerritory(String name, MapGuild guild, long acquiredMs, boolean hq, int minX, int minZ, int maxX, int maxZ, Map<ResourceType, MapResource> resources, List<String> links, String treasury, String defence, List<ResourceType> producedIcons) {
		public int centerX() {
			return (minX + maxX) / 2;
		}

		public int centerZ() {
			return (minZ + maxZ) / 2;
		}
	}

	public record TowerEstimate(boolean estimated, String unknownReason, int[] scoreRange, int dmgLv, int atkLv, int hpLv, int defLv, int auraLv, int volleyLv, int multiLv, int minionsLv, int dmgMin, int dmgMax, double attackSpeed, double health, double defencePct, double boost, String fit, int readings, Map<String, Integer> economyBonuses) {
	}

	public record TerritoryMapSnapshot(long updatedAtMs, boolean stale, List<MapTerritory> territories, Map<String, MapTerritory> byName, Map<String, TowerEstimate> towers) {
	}

	public record SeasonMeta(int number, long endsAtMs) {
	}

	public record SeasonStanding(String uuid, String name, String prefix, long rating) {
	}

	public record MapSeason(int number, long endsAtMs, List<SeasonStanding> standings) {
	}

	/** One 1:1 block map tile from Wynntils' static map manifest. */
	public record MapTileSpec(String name, String path, int x1, int z1, int x2, int z2, String md5) {
		public int width() {
			return x2 - x1 + 1;
		}

		public int height() {
			return z2 - z1 + 1;
		}
	}

	/** 0 = doesn't produce it, 1 = standard, 2 = double producer (or emerald city). */
	public static int productionLevel(MapTerritory t, ResourceType type) {
		MapResource res = t.resources().get(type);
		if (res == null) {
			return 0;
		}
		if (type == ResourceType.EMERALD) {
			return res.base() >= CITY_EMERALDS_BASE ? 2 : 0;
		}
		if (res.generation() <= 0) {
			return 0;
		}
		return res.base() >= DOUBLE_MATERIAL_BASE ? 2 : 1;
	}

	/** API base hourly generation for {@code type}, ignoring non-producing material placeholders ({@code generation <= 0}). */
	public static int baseProduction(MapTerritory t, ResourceType type) {
		if (t == null || type == null) {
			return 0;
		}
		MapResource res = t.resources().get(type);
		if (res == null) {
			return 0;
		}
		if (type == ResourceType.EMERALD) {
			return res.base() > 0 ? res.base() : res.generation();
		}
		if (res.generation() <= 0) {
			return 0;
		}
		return res.base() > 0 ? res.base() : res.generation();
	}

	public static long cooldownLeftMs(long acquiredMs, long nowMs) {
		if (acquiredMs <= 0L) {
			return 0L;
		}
		return Math.max(0L, acquiredMs + COOLDOWN_MS - nowMs);
	}

	/** {@code 514_000 -> "08:34"} (rounded up so {@code 00:00} never shows while locked). */
	public static String formatCountdown(long ms) {
		long seconds = Math.max(0L, (ms + 999L) / 1000L);
		return String.format(Locale.ROOT, "%02d:%02d", seconds / 60L, seconds % 60L);
	}

	/** {@code 123_456_000 -> "1d 10:17:36"}; under a day drops the day. */
	public static String formatHeld(long ms) {
		long s = Math.max(0L, ms / 1000L);
		long days = s / 86_400L;
		String clock = String.format(Locale.ROOT, "%02d:%02d:%02d", (s / 3600L) % 24L, (s / 60L) % 60L, s % 60L);
		return days > 0 ? days + "d " + clock : clock;
	}

	/** {@code 11_520_000 -> "3h 12m"} or {@code "<1m"} / {@code "15s"}. */
	public static String formatAgo(long ms) {
		long seconds = Math.max(0L, ms / 1000L);
		if (seconds < 60L) {
			return seconds + "s";
		}
		long minutes = seconds / 60L;
		long days = minutes / 1440L;
		long hours = (minutes / 60L) % 24L;
		if (days > 0) {
			return days + "d " + hours + "h";
		}
		if (hours > 0) {
			return hours + "h " + (minutes % 60L) + "m";
		}
		return minutes + "m";
	}

	public static String formatCompact(double value) {
		double abs = Math.abs(value);
		if (abs >= 1_000_000.0) {
			String s = String.format(Locale.ROOT, "%.1f", value / 1_000_000.0);
			return (s.endsWith(".0") ? s.substring(0, s.length() - 2) : s) + "M";
		}
		if (abs >= 1_000.0) {
			String s = String.format(Locale.ROOT, "%.1f", value / 1_000.0);
			return (s.endsWith(".0") ? s.substring(0, s.length() - 2) : s) + "k";
		}
		return String.format(Locale.ROOT, "%,d", Math.round(value));
	}

	public static String formatTier(String tier) {
		if (tier == null || tier.isEmpty()) {
			return "—";
		}
		return switch (tier) {
			case "VERY_LOW" -> "Very Low";
			case "LOW" -> "Low";
			case "MEDIUM" -> "Medium";
			case "HIGH" -> "High";
			case "VERY_HIGH" -> "Very High";
			default -> tier;
		};
	}

	public static int treasuryBonusPct(String tier) {
		if (tier == null) {
			return 0;
		}
		return switch (tier) {
			case "LOW" -> 10;
			case "MEDIUM" -> 20;
			case "HIGH" -> 25;
			case "VERY_HIGH" -> 30;
			default -> 0;
		};
	}

	public static int defenceColorRgb(String tier) {
		if (tier == null) {
			return 0xFFE5E7EB;
		}
		return switch (tier) {
			case "VERY_LOW" -> 0xFF7BD88F;
			case "LOW" -> 0xFFB9D86B;
			case "MEDIUM" -> 0xFFE9C15E;
			case "HIGH" -> 0xFFF0905D;
			case "VERY_HIGH" -> 0xFFEF5F5F;
			default -> 0xFFE5E7EB;
		};
	}

	/** Exact Wynntils {@code GuildResourceValues} treasury tier color. */
	public static int treasuryColorRgb(String tier) {
		if (tier == null) {
			return 0xFFFFFFFF;
		}
		return switch (tier) {
			case "VERY_LOW" -> 0xFF00AA00;
			case "LOW" -> 0xFF55FF55;
			case "MEDIUM" -> 0xFFFFFF55;
			case "HIGH" -> 0xFFFF5555;
			case "VERY_HIGH" -> 0xFF55FFFF;
			default -> 0xFFFFFFFF;
		};
	}

	public static Integer parseHexRgb(String value) {
		if (value == null) {
			return null;
		}
		String s = value.trim();
		if (s.length() != 7 || s.charAt(0) != '#') {
			return null;
		}
		try {
			return Integer.parseInt(s.substring(1), 16) & 0xFFFFFF;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** Stable fallback hue for a guild with no registered color (matches EdenWeb). */
	public static int hashedRgb(String seed) {
		int hash = 0;
		for (int i = 0; i < seed.length(); i++) {
			hash = hash * 31 + seed.charAt(i);
		}
		double h = Math.abs(hash % 360) / 60.0;
		double s = 0.55;
		double l = 0.55;
		double c = (1.0 - Math.abs(2.0 * l - 1.0)) * s;
		double x = c * (1.0 - Math.abs((h % 2.0) - 1.0));
		double m = l - c / 2.0;
		double r;
		double g;
		double b;
		if (h < 1.0) {
			r = c;
			g = x;
			b = 0;
		} else if (h < 2.0) {
			r = x;
			g = c;
			b = 0;
		} else if (h < 3.0) {
			r = 0;
			g = c;
			b = x;
		} else if (h < 4.0) {
			r = 0;
			g = x;
			b = c;
		} else if (h < 5.0) {
			r = x;
			g = 0;
			b = c;
		} else {
			r = c;
			g = 0;
			b = x;
		}
		int ri = (int) Math.round((r + m) * 255.0);
		int gi = (int) Math.round((g + m) * 255.0);
		int bi = (int) Math.round((b + m) * 255.0);
		return ((ri & 0xFF) << 16) | ((gi & 0xFF) << 8) | (bi & 0xFF);
	}

	/** Lighten dark colors toward white to clear a perceived-luminance floor of 150. */
	public static int legibleRgb(int rgb) {
		int r = (rgb >> 16) & 0xFF;
		int g = (rgb >> 8) & 0xFF;
		int b = rgb & 0xFF;
		double lum = 0.299 * r + 0.587 * g + 0.114 * b;
		if (lum >= 150.0) {
			return rgb & 0xFFFFFF;
		}
		double t = (150.0 - lum) / (255.0 - lum);
		int lr = (int) Math.round(r + (255 - r) * t);
		int lg = (int) Math.round(g + (255 - g) * t);
		int lb = (int) Math.round(b + (255 - b) * t);
		return ((lr & 0xFF) << 16) | ((lg & 0xFF) << 8) | (lb & 0xFF);
	}

	public static int argb(int rgb, int alpha) {
		return ((alpha & 0xFF) << 24) | (rgb & 0xFFFFFF);
	}

	/** Uniform-grid spatial index for O(1) point hit-testing on territory rectangles. */
	public static final class SpatialGrid {
		private final int cellSize;
		private final Map<Integer, List<MapTerritory>> cells = new HashMap<>();

		public SpatialGrid(List<MapTerritory> items) {
			this(items, 128);
		}

		public SpatialGrid(List<MapTerritory> items, int cellSize) {
			this.cellSize = cellSize;
			for (MapTerritory t : items) {
				int cx0 = Math.floorDiv(t.minX(), cellSize);
				int cx1 = Math.floorDiv(t.maxX(), cellSize);
				int cz0 = Math.floorDiv(t.minZ(), cellSize);
				int cz1 = Math.floorDiv(t.maxZ(), cellSize);
				for (int cx = cx0; cx <= cx1; cx++) {
					for (int cz = cz0; cz <= cz1; cz++) {
						cells.computeIfAbsent(key(cx, cz), k -> new ArrayList<>()).add(t);
					}
				}
			}
		}

		public MapTerritory at(double x, double z) {
			int cx = (int) Math.floor(x / cellSize);
			int cz = (int) Math.floor(z / cellSize);
			List<MapTerritory> bucket = cells.get(key(cx, cz));
			if (bucket == null) {
				return null;
			}
			MapTerritory best = null;
			long bestArea = Long.MAX_VALUE;
			for (MapTerritory t : bucket) {
				if (x < t.minX() || x > t.maxX() || z < t.minZ() || z > t.maxZ()) {
					continue;
				}
				long area = (long) (t.maxX() - t.minX()) * (long) (t.maxZ() - t.minZ());
				if (area < bestArea) {
					best = t;
					bestArea = area;
				}
			}
			return best;
		}

		private static int key(int cx, int cz) {
			return (cx + 512) * 1024 + (cz + 512);
		}
	}

	/** Parse Wynncraft's {@code /v3/guild/list/territory} JSON object with optional Athena guild colors. */
	public static List<MapTerritory> parseWynnTerritoryList(String json, Map<String, String> guildColors) {
		if (json == null || json.isBlank()) {
			return List.of();
		}
		JsonObject root;
		try {
			JsonElement parsed = JsonParser.parseString(json);
			if (!parsed.isJsonObject()) {
				return List.of();
			}
			root = parsed.getAsJsonObject();
		} catch (JsonParseException | IllegalStateException e) {
			return List.of();
		}

		List<MapTerritory> territories = new ArrayList<>();
		for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
			if (territories.size() >= MAX_TERRITORIES) {
				break;
			}
			String name = sanitizeText(entry.getKey(), MAX_NAME_LEN);
			if (name.isEmpty() || !entry.getValue().isJsonObject()) {
				continue;
			}
			JsonObject tObj = entry.getValue().getAsJsonObject();

			int[] bounds = parseLocationBounds(tObj);
			if (bounds == null) {
				continue;
			}

			MapGuild guild = parseGuild(tObj, guildColors);
			long acquired = parseIsoInstantMs(getString(tObj, "acquired", ""));
			boolean hq = getBool(tObj, "hq");

			Map<ResourceType, MapResource> resources = new EnumMap<>(ResourceType.class);
			if (tObj.has("resources") && tObj.get("resources").isJsonArray()) {
				JsonArray resArr = tObj.getAsJsonArray("resources");
				int cap = Math.min(resArr.size(), MAX_RESOURCES);
				for (int i = 0; i < cap; i++) {
					JsonElement rel = resArr.get(i);
					if (!rel.isJsonObject()) {
						continue;
					}
					JsonObject rObj = rel.getAsJsonObject();
					ResourceType type = ResourceType.fromWire(getString(rObj, "type", null));
					if (type == null) {
						continue;
					}
					resources.put(type, new MapResource(getInt(rObj, "baseGeneration", 0), getInt(rObj, "generation", 0), getInt(rObj, "stored", 0), getInt(rObj, "limit", 0)));
				}
			}

			List<String> links = new ArrayList<>();
			if (tObj.has("links") && tObj.get("links").isJsonArray()) {
				JsonArray linkArr = tObj.getAsJsonArray("links");
				int cap = Math.min(linkArr.size(), MAX_LINKS);
				for (int i = 0; i < cap; i++) {
					JsonElement linkEl = linkArr.get(i);
					if (linkEl.isJsonPrimitive() && linkEl.getAsJsonPrimitive().isString()) {
						String link = sanitizeText(linkEl.getAsString(), MAX_NAME_LEN);
						if (!link.isEmpty()) {
							links.add(link);
						}
					}
				}
			}

			String treasury = validTier(getString(tObj, "treasury", null));
			String defence = validTier(getString(tObj, "defences", null));
			MapTerritory base = new MapTerritory(name, guild, acquired, hq, bounds[0], bounds[1], bounds[2], bounds[3], Collections.unmodifiableMap(resources), Collections.unmodifiableList(links), treasury, defence, List.of());

			List<ResourceType> produced = new ArrayList<>();
			for (ResourceType rt : ResourceType.values()) {
				int lvl = productionLevel(base, rt);
				for (int i = 0; i < lvl; i++) {
					produced.add(rt);
				}
			}
			territories.add(new MapTerritory(name, guild, acquired, hq, bounds[0], bounds[1], bounds[2], bounds[3], base.resources(), base.links(), treasury, defence, Collections.unmodifiableList(produced)));
		}
		return Collections.unmodifiableList(territories);
	}

	/** Parse Athena's {@code /cache/get/territoryList} JSON into an immutable guild UUID -> {@code #rrggbb} map. */
	public static Map<String, String> parseAthenaGuildColors(String json) {
		if (json == null || json.isBlank()) {
			return Map.of();
		}
		JsonObject root;
		try {
			JsonElement parsed = JsonParser.parseString(json);
			if (!parsed.isJsonObject()) {
				return Map.of();
			}
			root = parsed.getAsJsonObject();
		} catch (JsonParseException | IllegalStateException e) {
			return Map.of();
		}

		Map<String, String> colors = new HashMap<>();
		int seen = 0;
		for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
			if (seen++ >= MAX_TERRITORIES) {
				break;
			}
			if (!entry.getValue().isJsonObject()) {
				continue;
			}
			JsonObject tObj = entry.getValue().getAsJsonObject();
			if (!tObj.has("guild") || !tObj.get("guild").isJsonObject()) {
				continue;
			}
			JsonObject gObj = tObj.getAsJsonObject("guild");
			String uuid = sanitizeText(getString(gObj, "uuid", ""), MAX_UUID_LEN);
			String color = getString(gObj, "color", null);
			if (!uuid.isEmpty() && parseHexRgb(color) != null) {
				colors.put(uuid, color.trim());
			}
		}
		return Collections.unmodifiableMap(colors);
	}

	/** Pick the current (or latest) guild season from Wynncraft's {@code /v3/guild/seasons} JSON. */
	public static SeasonMeta parseCurrentSeason(String seasonsJson, long nowMs) {
		if (seasonsJson == null || seasonsJson.isBlank()) {
			return null;
		}
		JsonObject root;
		try {
			JsonElement parsed = JsonParser.parseString(seasonsJson);
			if (!parsed.isJsonObject()) {
				return null;
			}
			root = parsed.getAsJsonObject();
		} catch (JsonParseException | IllegalStateException e) {
			return null;
		}

		record Candidate(int num, long endsAtMs) {
		}
		List<Candidate> candidates = new ArrayList<>();
		for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
			int num;
			try {
				num = Integer.parseInt(entry.getKey().trim());
			} catch (NumberFormatException e) {
				continue;
			}
			if (num < 0 || !entry.getValue().isJsonObject()) {
				continue;
			}
			long endsAtMs = parseIsoInstantMs(getString(entry.getValue().getAsJsonObject(), "endDate", ""));
			candidates.add(new Candidate(num, endsAtMs));
		}
		if (candidates.isEmpty()) {
			return null;
		}
		candidates.sort((a, b) -> Integer.compare(b.num(), a.num()));
		for (Candidate c : candidates) {
			if (c.endsAtMs() <= 0L || c.endsAtMs() > nowMs) {
				return new SeasonMeta(c.num(), c.endsAtMs());
			}
		}
		Candidate fallback = candidates.get(0);
		return new SeasonMeta(fallback.num(), fallback.endsAtMs());
	}

	/** Parse ranked standings from Wynncraft's {@code /v3/leaderboards/guildSeason<N>} JSON. */
	public static List<SeasonStanding> parseSeasonStandings(String leaderboardJson, int maxRows) {
		if (leaderboardJson == null || leaderboardJson.isBlank() || maxRows <= 0) {
			return List.of();
		}
		JsonObject root;
		try {
			JsonElement parsed = JsonParser.parseString(leaderboardJson);
			if (!parsed.isJsonObject()) {
				return List.of();
			}
			root = parsed.getAsJsonObject();
		} catch (JsonParseException | IllegalStateException e) {
			return List.of();
		}

		record RankedRow(int rank, SeasonStanding standing) {
		}
		List<RankedRow> rows = new ArrayList<>();
		int cap = Math.min(maxRows, 100);
		for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
			int rank;
			try {
				rank = Integer.parseInt(entry.getKey().trim());
			} catch (NumberFormatException e) {
				continue;
			}
			if (rank <= 0 || !entry.getValue().isJsonObject()) {
				continue;
			}
			JsonObject obj = entry.getValue().getAsJsonObject();
			String uuid = sanitizeText(getString(obj, "uuid", ""), MAX_UUID_LEN);
			String name = sanitizeText(getString(obj, "name", ""), MAX_NAME_LEN);
			String prefix = sanitizeText(getString(obj, "prefix", ""), MAX_PREFIX_LEN);
			Double score = obj.has("score") ? finiteDouble(obj.get("score")) : null;
			if (uuid.isEmpty() || name.isEmpty() || score == null || score < 0.0) {
				continue;
			}
			rows.add(new RankedRow(rank, new SeasonStanding(uuid, name, prefix, Math.round(score))));
		}
		rows.sort((a, b) -> Integer.compare(a.rank(), b.rank()));
		List<SeasonStanding> out = new ArrayList<>(Math.min(cap, rows.size()));
		for (int i = 0; i < rows.size() && out.size() < cap; i++) {
			out.add(rows.get(i).standing());
		}
		return Collections.unmodifiableList(out);
	}

	/**
	 * Parse Wynntils' {@code Reference/maps.json} manifest, filtering strictly to
	 * overworld territory tiles ({@code Main *} and {@code Realm of Light}).
	 */
	public static List<MapTileSpec> parseTileManifest(String json) {
		if (json == null || json.isBlank()) {
			return List.of();
		}
		JsonArray arr;
		try {
			JsonElement parsed = JsonParser.parseString(json);
			if (!parsed.isJsonArray()) {
				return List.of();
			}
			arr = parsed.getAsJsonArray();
		} catch (JsonParseException | IllegalStateException e) {
			return List.of();
		}

		List<MapTileSpec> out = new ArrayList<>();
		for (JsonElement el : arr) {
			if (out.size() >= 64) {
				break;
			}
			if (!el.isJsonObject()) {
				continue;
			}
			JsonObject obj = el.getAsJsonObject();
			String name = sanitizeText(getString(obj, "name", ""), MAX_NAME_LEN);
			if (!name.startsWith("Main ") && !"Realm of Light".equals(name)) {
				continue;
			}
			String path = getString(obj, "path", "").trim();
			if (!isValidTilePath(path)) {
				continue;
			}
			String md5 = getString(obj, "md5", "").trim().toLowerCase(Locale.ROOT);
			if (!isValidMd5Hex(md5)) {
				continue;
			}
			Double dx1 = finiteDouble(obj.get("x1"));
			Double dz1 = finiteDouble(obj.get("z1"));
			Double dx2 = finiteDouble(obj.get("x2"));
			Double dz2 = finiteDouble(obj.get("z2"));
			if (dx1 == null || dz1 == null || dx2 == null || dz2 == null) {
				continue;
			}
			int x1 = (int) Math.round(dx1);
			int z1 = (int) Math.round(dz1);
			int x2 = (int) Math.round(dx2);
			int z2 = (int) Math.round(dz2);
			int w = x2 - x1 + 1;
			int h = z2 - z1 + 1;
			if (x1 < -100_000 || x2 > 100_000 || z1 < -100_000 || z2 > 100_000 || w < 1 || w > 4096 || h < 1 || h > 4096) {
				continue;
			}
			out.add(new MapTileSpec(name, path, x1, z1, x2, z2, md5));
		}
		return Collections.unmodifiableList(out);
	}

	private static boolean isValidMd5Hex(String s) {
		if (s.length() != 32) {
			return false;
		}
		for (int i = 0; i < 32; i++) {
			char c = s.charAt(i);
			if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
				return false;
			}
		}
		return true;
	}

	private static boolean isValidTilePath(String path) {
		if (!path.startsWith("Reference/maps/") || !path.endsWith(".png") || path.contains("..") || path.length() > 128) {
			return false;
		}
		for (int i = 0; i < path.length(); i++) {
			char c = path.charAt(i);
			boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '/' || c == '-';
			if (!ok) {
				return false;
			}
		}
		return true;
	}

	private static MapGuild parseGuild(JsonObject tObj, Map<String, String> guildColors) {
		if (!tObj.has("guild") || !tObj.get("guild").isJsonObject()) {
			return null;
		}
		JsonObject gObj = tObj.getAsJsonObject("guild");
		String uuid = sanitizeText(getString(gObj, "uuid", ""), MAX_UUID_LEN);
		if (uuid.isEmpty()) {
			return null;
		}
		String gName = sanitizeText(getString(gObj, "name", ""), MAX_NAME_LEN);
		if (gName.isEmpty()) {
			gName = "Unknown guild";
		}
		String prefix = sanitizeText(getString(gObj, "prefix", ""), MAX_PREFIX_LEN);
		String rawColor = guildColors != null ? guildColors.get(uuid) : null;
		Integer parsed = parseHexRgb(rawColor);
		String colorHex = parsed != null ? rawColor.trim() : null;
		int rgb = parsed != null ? parsed : hashedRgb(gName);
		return new MapGuild(uuid, gName, prefix, colorHex, rgb, legibleRgb(rgb));
	}

	private static int[] parseLocationBounds(JsonObject tObj) {
		if (!tObj.has("location") || !tObj.get("location").isJsonObject()) {
			return null;
		}
		JsonObject loc = tObj.getAsJsonObject("location");
		double[] start = parsePoint(loc, "start");
		double[] end = parsePoint(loc, "end");
		if (start == null || end == null) {
			return null;
		}
		int minX = (int) Math.round(Math.min(start[0], end[0]));
		int minZ = (int) Math.round(Math.min(start[1], end[1]));
		int maxX = (int) Math.round(Math.max(start[0], end[0]));
		int maxZ = (int) Math.round(Math.max(start[1], end[1]));
		if (minX < -100_000 || maxX > 100_000 || minZ < -100_000 || maxZ > 100_000) {
			return null;
		}
		return new int[]{minX, minZ, maxX, maxZ};
	}

	private static double[] parsePoint(JsonObject obj, String key) {
		if (!obj.has(key) || !obj.get(key).isJsonArray()) {
			return null;
		}
		JsonArray arr = obj.getAsJsonArray(key);
		if (arr.size() < 2) {
			return null;
		}
		Double x = finiteDouble(arr.get(0));
		Double z = finiteDouble(arr.get(1));
		if (x == null || z == null) {
			return null;
		}
		return new double[]{x, z};
	}

	private static Double finiteDouble(JsonElement el) {
		if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
			return null;
		}
		try {
			double v = el.getAsDouble();
			return Double.isFinite(v) ? v : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static long parseIsoInstantMs(String iso) {
		if (iso == null || iso.isEmpty()) {
			return 0L;
		}
		try {
			return Instant.parse(iso.trim()).toEpochMilli();
		} catch (DateTimeParseException | ArithmeticException e) {
			return 0L;
		}
	}

	private static String validTier(String raw) {
		return raw != null && VALID_TIERS.contains(raw) ? raw : null;
	}

	/** Strip control characters and trim/truncate untrusted API strings before display or commands. */
	static String sanitizeText(String raw, int maxLen) {
		if (raw == null || raw.isEmpty() || maxLen <= 0) {
			return "";
		}
		StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
		for (int i = 0; i < raw.length() && sb.length() < maxLen; i++) {
			char ch = raw.charAt(i);
			if (ch >= 0x20 && ch != 0x7F) {
				sb.append(ch);
			}
		}
		return sb.toString().trim();
	}

	/** Normalize territory names across scoreboard vs Wynncraft API (apostrophes/case/whitespace). */
	public static String normalizeTerritoryKey(String name) {
		if (name == null) {
			return "";
		}
		return name.replace('\u2019', '\'').replace('\u2018', '\'').replace('\u02bc', '\'').trim().toLowerCase(Locale.ROOT);
	}

	/** Returns true if {@code guild} matches the given non-blank guild UUID or name. */
	public static boolean isGuildMatch(MapGuild guild, String guildUuid, String guildName) {
		if (guild == null) {
			return false;
		}
		String targetUuid = guildUuid != null ? guildUuid.trim() : "";
		String targetName = guildName != null ? guildName.trim() : "";
		boolean uuidMatch = !targetUuid.isEmpty() && targetUuid.equalsIgnoreCase(guild.uuid());
		boolean nameMatch = !targetName.isEmpty() && targetName.equalsIgnoreCase(guild.name());
		return uuidMatch || nameMatch;
	}

	/** Base emerald cost to queue an attack based on territories currently owned by the guild. */
	public static int baseAttackCost(int ownedTerritories) {
		if (ownedTerritories <= 0) {
			return 0;
		}
		return switch (ownedTerritories) {
			case 1 -> 200;
			case 2 -> 800;
			case 3 -> 2_000;
			default -> 4_000;
		};
	}

	/** Precomputed shortest-route graph and HQ hop distances for a guild on one snapshot. */
	public record BestRouteInfo(Map<String, Integer> hops, Map<String, Set<String>> adj, Map<String, MapTerritory> byKey, int ownedCount, String guildUuid, String guildName) {
		public static final BestRouteInfo EMPTY = new BestRouteInfo(Map.of(), Map.of(), Map.of(), 0, "", "");
	}

	/**
	 * Shortest hop count from the given guild's HQ to every reachable territory across the full
	 * trade-route graph (ignoring intermediate territory ownership). Returns an empty map if the
	 * guild has no detected HQ on the map.
	 */
	public static Map<String, Integer> computeBestRouteHops(TerritoryMapSnapshot snapshot, String guildUuid, String guildName) {
		return computeBestRouteInfo(snapshot, guildUuid, guildName).hops();
	}

	/**
	 * Precompute HQ hop distances, trade-route adjacency, normalized territory index, and owned
	 * territory count for a guild on {@code snapshot}.
	 */
	public static BestRouteInfo computeBestRouteInfo(TerritoryMapSnapshot snapshot, String guildUuid, String guildName) {
		if (snapshot == null || snapshot.territories().isEmpty()) {
			return BestRouteInfo.EMPTY;
		}
		String targetUuid = guildUuid != null ? guildUuid.trim() : "";
		String targetName = guildName != null ? guildName.trim() : "";
		if (targetUuid.isEmpty() && targetName.isEmpty()) {
			return BestRouteInfo.EMPTY;
		}
		MapTerritory hq = null;
		int ownedCount = 0;
		Map<String, MapTerritory> byKey = new HashMap<>(snapshot.territories().size() * 2);
		Map<String, Set<String>> adj = new HashMap<>(snapshot.territories().size() * 2);
		for (MapTerritory t : snapshot.territories()) {
			String key = normalizeTerritoryKey(t.name());
			byKey.put(key, t);
			if (isGuildMatch(t.guild(), targetUuid, targetName)) {
				ownedCount++;
				if (t.hq() && hq == null) {
					hq = t;
				}
			}
			Set<String> links = adj.computeIfAbsent(key, ignored -> new LinkedHashSet<>());
			for (String target : t.links()) {
				String targetKey = normalizeTerritoryKey(target);
				links.add(targetKey);
				adj.computeIfAbsent(targetKey, ignored -> new LinkedHashSet<>()).add(key);
			}
		}
		if (hq == null) {
			return BestRouteInfo.EMPTY;
		}
		String hqKey = normalizeTerritoryKey(hq.name());
		Map<String, Integer> dist = new HashMap<>(snapshot.territories().size() * 2);
		dist.put(hqKey, 0);
		ArrayDeque<String> queue = new ArrayDeque<>();
		queue.add(hqKey);
		while (!queue.isEmpty()) {
			String cur = queue.poll();
			int nextDist = dist.get(cur) + 1;
			for (String next : adj.getOrDefault(cur, Set.of())) {
				if (!dist.containsKey(next)) {
					dist.put(next, nextDist);
					queue.add(next);
				}
			}
		}
		return new BestRouteInfo(Collections.unmodifiableMap(dist), Collections.unmodifiableMap(adj), Collections.unmodifiableMap(byKey), ownedCount, targetUuid, targetName);
	}

	/** Breakdown of attack queue cost along the fastest (and least-taxed) route from HQ. */
	public record QueueCostBreakdown(long totalCost, int baseCost, int ownedTerritories, int hops, List<String> taxedTerritories) {
	}

	/**
	 * Compute the attack queue cost in emeralds along the shortest-hop route from the guild's HQ to
	 * {@code target} (breaking ties by fewest taxed intermediates, assuming 70% tax per third-party
	 * intermediate territory and excluding territories owned by your guild or the target guild).
	 */
	public static Long computeBestRouteQueueCost(BestRouteInfo routeInfo, MapTerritory target) {
		QueueCostBreakdown breakdown = computeBestRouteQueueCostBreakdown(routeInfo, target);
		return breakdown != null ? breakdown.totalCost() : null;
	}

	/**
	 * Compute the attack queue cost ({@code baseCost * 1.7^minTaxed}) and breakdown (base cost +
	 * ordered taxed intermediate territories) along the least-taxed shortest-hop path from HQ to
	 * {@code target}.
	 */
	public static QueueCostBreakdown computeBestRouteQueueCostBreakdown(BestRouteInfo routeInfo, MapTerritory target) {
		if (routeInfo == null || target == null || routeInfo.hops().isEmpty()) {
			return null;
		}
		if (isGuildMatch(target.guild(), routeInfo.guildUuid(), routeInfo.guildName())) {
			return null;
		}
		String targetKey = normalizeTerritoryKey(target.name());
		Integer targetHops = routeInfo.hops().get(targetKey);
		if (targetHops == null || targetHops <= 0) {
			return null;
		}
		int baseCost = baseAttackCost(routeInfo.ownedCount());
		if (baseCost <= 0 || targetHops == 1) {
			return new QueueCostBreakdown(baseCost, baseCost, routeInfo.ownedCount(), targetHops, List.of());
		}
		Map<String, Integer> currentLayer = Map.of(targetKey, 0);
		Map<String, String> nextTowardTarget = new HashMap<>();
		int minTaxed = Integer.MAX_VALUE;
		String bestFirstHop = null;
		for (int hop = targetHops; hop >= 1 && !currentLayer.isEmpty(); hop--) {
			Map<String, Integer> nextLayer = new HashMap<>();
			for (Map.Entry<String, Integer> entry : currentLayer.entrySet()) {
				String node = entry.getKey();
				int taxSoFar = entry.getValue();
				for (String prevKey : routeInfo.adj().getOrDefault(node, Set.of())) {
					Integer prevHop = routeInfo.hops().get(prevKey);
					if (prevHop == null || prevHop != hop - 1) {
						continue;
					}
					if (prevHop == 0) {
						if (taxSoFar < minTaxed) {
							minTaxed = taxSoFar;
							bestFirstHop = node;
						}
						continue;
					}
					MapTerritory mid = routeInfo.byKey().get(prevKey);
					int stepTax = isTaxedIntermediate(mid, target, routeInfo.guildUuid(), routeInfo.guildName()) ? 1 : 0;
					int candidate = taxSoFar + stepTax;
					Integer existing = nextLayer.get(prevKey);
					if (existing == null || candidate < existing) {
						nextLayer.put(prevKey, candidate);
						nextTowardTarget.put(prevKey, node);
					}
				}
			}
			currentLayer = nextLayer;
		}
		if (minTaxed == Integer.MAX_VALUE) {
			return null;
		}
		List<String> taxedTerritories = new ArrayList<>();
		String cur = bestFirstHop;
		for (int step = 0; step < targetHops && cur != null && !cur.equals(targetKey); step++) {
			MapTerritory mid = routeInfo.byKey().get(cur);
			if (isTaxedIntermediate(mid, target, routeInfo.guildUuid(), routeInfo.guildName())) {
				String prefix = mid.guild().prefix();
				taxedTerritories.add(prefix != null && !prefix.isEmpty() ? mid.name() + " [" + prefix + "]" : mid.name());
			}
			cur = nextTowardTarget.get(cur);
		}
		long totalCost = Math.round(baseCost * Math.pow(1.7d, minTaxed));
		return new QueueCostBreakdown(totalCost, baseCost, routeInfo.ownedCount(), targetHops, List.copyOf(taxedTerritories));
	}

	private static boolean isTaxedIntermediate(MapTerritory mid, MapTerritory target, String ownUuid, String ownName) {
		if (mid == null || mid.guild() == null) {
			return false;
		}
		if (isGuildMatch(mid.guild(), ownUuid, ownName)) {
			return false;
		}
		return target.guild() == null || !isGuildMatch(mid.guild(), target.guild().uuid(), target.guild().name());
	}

	/** Format attack queue emerald cost as {@code "<cost> Emeralds"} (or {@code "Free"}). */
	public static String formatQueueCost(Long emeralds) {
		if (emeralds == null) {
			return null;
		}
		if (emeralds <= 0L) {
			return "Free";
		}
		return String.format(Locale.US, "%,d Emeralds", emeralds);
	}

	/**
	 * Format attack queue time from HQ hop count (2:00 for 1 hop, 3:00 for 2 hops, etc.),
	 * or null when on the player's own HQ ({@code hops <= 0}) or unreachable.
	 */
	public static String formatQueueTime(Integer hops) {
		if (hops == null || hops <= 0) {
			return null;
		}
		return (hops + 1) + ":00";
	}

	private static String getString(JsonObject obj, String key, String fallback) {
		if (obj.has(key) && obj.get(key).isJsonPrimitive() && obj.get(key).getAsJsonPrimitive().isString()) {
			return obj.get(key).getAsString();
		}
		return fallback;
	}

	private static int getInt(JsonObject obj, String key, int fallback) {
		if (obj.has(key) && obj.get(key).isJsonPrimitive() && obj.get(key).getAsJsonPrimitive().isNumber()) {
			try {
				double v = obj.get(key).getAsDouble();
				return Double.isFinite(v) ? (int) Math.round(v) : fallback;
			} catch (NumberFormatException ignored) {
			}
		}
		return fallback;
	}

	private static boolean getBool(JsonObject obj, String key) {
		return obj.has(key) && obj.get(key).isJsonPrimitive() && obj.get(key).getAsJsonPrimitive().isBoolean() && obj.get(key).getAsBoolean();
	}
}
