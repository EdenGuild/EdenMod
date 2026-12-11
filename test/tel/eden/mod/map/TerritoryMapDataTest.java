package tel.eden.mod.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tel.eden.mod.map.TerritoryMapData.MapResource;
import tel.eden.mod.map.TerritoryMapData.MapTerritory;
import tel.eden.mod.map.TerritoryMapData.ResourceType;
import tel.eden.mod.map.TerritoryMapData.SpatialGrid;
import tel.eden.mod.map.TerritoryMapData.TierFilter;
import tel.eden.mod.map.TerritoryMapData.TierFilterMode;
import tel.eden.mod.map.TerritoryMapData.TierLevel;
import tel.eden.mod.TestResources;

class TerritoryMapDataTest {
	@Test
	void parsesWynnTerritoryListWithAthenaColorsAndGuardsMalformedInput() {
		String wynnJson = TestResources.text(TerritoryMapDataTest.class, "wynn-territory-list.json");

		Map<String, String> colors = Map.of("uuid-eden", "#46c67e");
		List<MapTerritory> list = TerritoryMapData.parseWynnTerritoryList(wynnJson, colors);
		assertEquals(4, list.size());

		MapTerritory detlas = list.stream().filter(t -> "Detlas".equals(t.name())).findFirst().orElseThrow();
		assertEquals("EDN", detlas.guild().prefix());
		assertEquals("#46c67e", detlas.guild().colorHex());
		assertEquals(0x46C67E, detlas.guild().rgb());
		assertTrue(detlas.acquiredMs() > 0L);
		assertTrue(detlas.hq());
		assertEquals("HIGH", detlas.treasury());
		assertEquals("VERY_HIGH", detlas.defence());
		assertEquals(List.of("Detlas Trail", "Clean Link"), detlas.links());
		assertEquals(2, TerritoryMapData.productionLevel(detlas, ResourceType.EMERALD));
		assertEquals(2, TerritoryMapData.productionLevel(detlas, ResourceType.ORE));
		assertEquals(4, detlas.producedIcons().size());

		MapTerritory fallback = list.stream().filter(t -> "Fallback Guild Land".equals(t.name())).findFirst().orElseThrow();
		assertNull(fallback.guild().colorHex());
		assertEquals(TerritoryMapData.hashedRgb("Other Guild"), fallback.guild().rgb());
		assertEquals(0L, fallback.acquiredMs());
		assertNull(fallback.treasury());
		assertEquals("LOW", fallback.defence());

		MapTerritory unclaimed = list.stream().filter(t -> "Unclaimed Patch".equals(t.name())).findFirst().orElseThrow();
		assertNull(unclaimed.guild());

		MapTerritory sanitized = list.stream().filter(t -> "EvilTerritory".equals(t.name())).findFirst().orElse(null);
		assertTrue(sanitized != null);

		assertTrue(TerritoryMapData.parseWynnTerritoryList("not json", Map.of()).isEmpty());
	}

	@Test
	void parsesAthenaGuildColorsSafely() {
		String athenaJson = """
					{
					  "Detlas": {"guild": {"uuid": "uuid-1", "color": "#46C67E"}},
					  "Bad Hex": {"guild": {"uuid": "uuid-2", "color": "not-hex"}},
					  "Unclaimed": {"guild": null},
					  "Broken": "string"
					}
					""";
		Map<String, String> colors = TerritoryMapData.parseAthenaGuildColors(athenaJson);
		assertEquals(Map.of("uuid-1", "#46C67E"), colors);
		assertTrue(TerritoryMapData.parseAthenaGuildColors("[]").isEmpty());
	}

	@Test
	void spatialGridPicksSmallestOverlappingTerritory() {
		MapTerritory big = new MapTerritory("Big", null, 0L, false, 0, 0, 200, 200, Map.of(), List.of(), null, null, List.of());
		MapTerritory small = new MapTerritory("Small", null, 0L, false, 50, 50, 100, 100, Map.of(), List.of(), null, null, List.of());
		SpatialGrid grid = new SpatialGrid(List.of(big, small));

		assertEquals(small, grid.at(75, 75));
		assertEquals(big, grid.at(150, 150));
		assertNull(grid.at(300, 300));
	}

	@Test
	void cooldownColorAndProductionHelpers() {
		long now = 1_000_000L;
		assertEquals(TerritoryMapData.COOLDOWN_MS, TerritoryMapData.cooldownLeftMs(now, now));
		assertEquals(0L, TerritoryMapData.cooldownLeftMs(now - TerritoryMapData.COOLDOWN_MS, now));
		assertEquals("08:34", TerritoryMapData.formatCountdown(514_000L));
		assertEquals("1d 10:17:36", TerritoryMapData.formatHeld(123_456_000L));
		assertEquals(0x969696, TerritoryMapData.legibleRgb(0x000000) & 0xFFFFFF); // lum lifted to ~150
		assertEquals(0xFFFFFF, TerritoryMapData.legibleRgb(0xFFFFFF));

		MapTerritory city = new MapTerritory("City", null, 0L, false, 0, 0, 10, 10, Map.of(ResourceType.EMERALD, new MapResource(18000, 18000, 0, 3000), ResourceType.WOOD, new MapResource(3600, 3600, 0, 300)), List.of(), null, null, List.of());
		assertEquals(2, TerritoryMapData.productionLevel(city, ResourceType.EMERALD));
		assertEquals(1, TerritoryMapData.productionLevel(city, ResourceType.WOOD));
	}

	@Test
	void tierFiltersCycleAndMatchLikeWynntils() {
		TierFilter filter = TierFilter.OFF;
		assertTrue(filter.matches("VERY_LOW"));
		assertTrue(filter.matches(null));
		assertEquals("Def", filter.buttonText("Def"));
		assertEquals("Off", filter.statusText());

		// Left click forward cycle: OFF -> VERY_LOW -> LOW -> MEDIUM -> HIGH -> VERY_HIGH -> OFF
		filter = filter.cycle(true, false, false, false);
		assertEquals(TierLevel.VERY_LOW, filter.level());
		assertEquals(TierFilterMode.EXACT, filter.mode());
		assertTrue(filter.matches("VERY_LOW"));
		assertEquals(false, filter.matches("LOW"));
		assertEquals(false, filter.matches(null));

		filter = filter.cycle(true, false, false, false);
		assertEquals(TierLevel.LOW, filter.level());
		filter = filter.cycle(true, false, false, false);
		assertEquals(TierLevel.MEDIUM, filter.level());
		filter = filter.cycle(true, false, false, false);
		assertEquals(TierLevel.HIGH, filter.level());
		filter = filter.cycle(true, false, false, false);
		assertEquals(TierLevel.VERY_HIGH, filter.level());
		filter = filter.cycle(true, false, false, false);
		assertEquals(TierFilter.OFF, filter);

		// Right click backward: OFF -> VERY_HIGH -> HIGH, and VERY_LOW -> OFF
		filter = filter.cycle(false, false, false, false);
		assertEquals(TierLevel.VERY_HIGH, filter.level());
		filter = filter.cycle(false, false, false, false);
		assertEquals(TierLevel.HIGH, filter.level());
		TierFilter vlow = new TierFilter(true, TierLevel.VERY_LOW, TierFilterMode.EXACT);
		assertEquals(TierFilter.OFF, vlow.cycle(false, false, false, false));

		// Shift + Left click (HIGHER): OFF -> LOW -> MEDIUM -> HIGH -> OFF
		filter = TierFilter.OFF.cycle(true, false, true, false);
		assertEquals(TierFilterMode.HIGHER, filter.mode());
		assertEquals(TierLevel.LOW, filter.level());
		assertEquals("Def: Low+", filter.buttonText("Def"));
		filter = filter.cycle(true, false, true, false);
		assertEquals(TierLevel.MEDIUM, filter.level());
		assertEquals("Medium and higher", filter.statusText());
		assertEquals(false, filter.matches("VERY_LOW"));
		assertEquals(false, filter.matches("LOW"));
		assertTrue(filter.matches("MEDIUM"));
		assertTrue(filter.matches("HIGH"));
		assertTrue(filter.matches("VERY_HIGH"));
		filter = filter.cycle(true, false, true, false);
		assertEquals(TierLevel.HIGH, filter.level());
		filter = filter.cycle(true, false, true, false);
		assertEquals(TierFilter.OFF, filter);

		// Shift + Right click backward from OFF: OFF -> HIGH -> MEDIUM -> LOW -> OFF
		filter = TierFilter.OFF.cycle(false, false, true, false);
		assertEquals(TierLevel.HIGH, filter.level());
		filter = filter.cycle(false, false, true, false);
		assertEquals(TierLevel.MEDIUM, filter.level());
		filter = filter.cycle(false, false, true, false);
		assertEquals(TierLevel.LOW, filter.level());
		filter = filter.cycle(false, false, true, false);
		assertEquals(TierFilter.OFF, filter);

		// Ctrl + Left click (LOWER): matches <= level
		filter = TierFilter.OFF.cycle(true, false, false, true);
		assertEquals(TierFilterMode.LOWER, filter.mode());
		assertEquals(TierLevel.LOW, filter.level());
		assertEquals("Tres: Low-", filter.buttonText("Tres"));
		assertEquals("Low and lower", filter.statusText());
		assertTrue(filter.matches("VERY_LOW"));
		assertTrue(filter.matches("LOW"));
		assertEquals(false, filter.matches("MEDIUM"));

		// Middle click resets OFF
		assertEquals(TierFilter.OFF, filter.cycle(true, true, false, false));
	}

	@Test
	void dropsTerritoriesWithOutOfRangeCoordinates() {
		String json = """
					{
					  "Absurd": {
					    "location": {"start": [-10000000, -10000000], "end": [10000000, 10000000]}
					  },
					  "Detlas": {
					    "location": {"start": [400, -1650], "end": [520, -1520]}
					  }
					}
					""";
		List<MapTerritory> list = TerritoryMapData.parseWynnTerritoryList(json, Map.of());
		assertEquals(1, list.size());
		assertEquals("Detlas", list.get(0).name());
	}

	@Test
	void formatsCompactNumbersWithoutRedundantDecimalZero() {
		assertEquals("400k", TerritoryMapData.formatCompact(400_000));
		assertEquals("9k", TerritoryMapData.formatCompact(9_000));
		assertEquals("16.8k", TerritoryMapData.formatCompact(16_800));
		assertEquals("11.5M", TerritoryMapData.formatCompact(11_500_000));
		assertEquals("1M", TerritoryMapData.formatCompact(1_000_000));
		assertEquals("93", TerritoryMapData.formatCompact(93));
	}

	@Test
	void parsesCurrentSeasonAndStandingsInRankOrder() {
		String seasonsJson = """
					{
					  "32": {"endDate": "2026-09-01T00:00:00Z"},
					  "33": {"endDate": "2026-12-13T05:01:00Z"},
					  "34": {"endDate": "2026-01-01T00:00:00Z"}
					}
					""";
		long now = 1796120000000L; // 2026-12-01
		TerritoryMapData.SeasonMeta meta = TerritoryMapData.parseCurrentSeason(seasonsJson, now);
		assertNotNull(meta);
		assertEquals(33, meta.number());

		String boardJson = """
					{
					  "10": {"uuid": "u10", "name": "GuildTen", "prefix": "TEN", "score": 1000},
					  "1": {"uuid": "u1", "name": "Eden", "prefix": "EDN", "score": 11522968},
					  "2": {"uuid": "u2", "name": "Sequoia", "prefix": "SEQ", "score": 8217471},
					  "bad": {"uuid": "u3", "name": "Bad", "prefix": "BAD", "score": 100}
					}
					""";
		List<TerritoryMapData.SeasonStanding> standings = TerritoryMapData.parseSeasonStandings(boardJson, 25);
		assertEquals(3, standings.size());
		assertEquals("EDN", standings.get(0).prefix());
		assertEquals(11_522_968L, standings.get(0).rating());
		assertEquals("SEQ", standings.get(1).prefix());
		assertEquals("TEN", standings.get(2).prefix());
	}

	@Test
	void parsesOverworldTileManifestAndRejectsInvalidEntries() {
		String json = """
					[
					  {"name": "Main 4-2", "path": "Reference/maps/map-main-4-2.png", "x1": -1024, "z1": -3072, "x2": 1023, "z2": -2049, "md5": "79ca79cdb1d645e8f498fd192c112233"},
					  {"name": "Realm of Light", "path": "Reference/maps/map-realm-of-light.png", "x1": -1536, "z1": -6656, "x2": -513, "z2": -5633, "md5": "357a5b04fa1d2ad9c804b3a6e1112233"},
					  {"name": "Kingdom of Sand 1", "path": "Reference/maps/map-kingdom-of-sand-1.png", "x1": 1536, "z1": -2048, "x2": 2559, "z2": -1537, "md5": "0457cb28d5f9f65fd679ef0383112233"},
					  {"name": "Main 1-1", "path": "Reference/maps/../secret.png", "x1": -2560, "z1": -6144, "x2": -1025, "z2": -5121, "md5": "7a95ae2adc362a2de2ab87c9e0112233"},
					  {"name": "Main 1-2", "path": "Reference/maps/map-main-1-2.png", "x1": -1024, "z1": -6144, "x2": 1023, "z2": -5121, "md5": "not-an-md5"},
					  {"name": "Main 1-3", "path": "Reference/maps/map-main-1-3.png", "x1": -1000, "z1": -1000, "x2": 9000, "z2": 1000, "md5": "e4916b87ff5a876121cb18e4fe112233"}
					]
					""";
		List<TerritoryMapData.MapTileSpec> tiles = TerritoryMapData.parseTileManifest(json);
		assertEquals(2, tiles.size());
		assertEquals("Main 4-2", tiles.get(0).name());
		assertEquals(2048, tiles.get(0).width());
		assertEquals(1024, tiles.get(0).height());
		assertEquals("Realm of Light", tiles.get(1).name());
	}

	@Test
	void detailTilesSkipViewportExceedingCap() {
		List<TerritoryMapData.MapTileSpec> specs = new java.util.ArrayList<>();
		for (int i = 0; i < TerritoryMapTiles.MAX_VISIBLE_FOR_DETAIL + 1; i++) {
			specs.add(new TerritoryMapData.MapTileSpec("Tile-" + i, "Reference/maps/t-" + i + ".png", i * 100, 0, i * 100 + 99, 99, "0123456789abcdef0123456789abcdef"));
		}
		assertEquals(TerritoryMapTiles.MAX_VISIBLE_FOR_DETAIL, TerritoryMapTiles.filterIntersectingForDetail(specs, 0, 0, 1199, 99).size());
		assertTrue(TerritoryMapTiles.filterIntersectingForDetail(specs, 0, 0, 1299, 99).isEmpty());
	}

	@Test
	void normalizesTerritoryKeysAcrossApostrophesAndCase() {
		assertEquals("ragni's outskirts", TerritoryMapData.normalizeTerritoryKey("  Ragni\u2019s Outskirts "));
		assertEquals("detlas", TerritoryMapData.normalizeTerritoryKey("Detlas"));
		assertEquals("", TerritoryMapData.normalizeTerritoryKey(null));
	}

	@Test
	void computeBestRouteHopsIgnoresIntermediateOwnershipAndHandlesMissingHq() {
		TerritoryMapData.MapGuild eden = new TerritoryMapData.MapGuild("uuid-eden", "Eden", "EDN", "#46c67e", 0x46C67E, 0x46C67E);
		TerritoryMapData.MapGuild other = new TerritoryMapData.MapGuild("uuid-other", "Other", "OTH", null, 0xFFFFFF, 0xFFFFFF);
		MapTerritory hq = new MapTerritory("Detlas", eden, 0L, true, 0, 0, 10, 10, Map.of(), List.of("Bridge"), null, null, List.of());
		MapTerritory bridge = new MapTerritory("Bridge", other, 0L, false, 10, 0, 20, 10, Map.of(), List.of("Detlas", "Goal"), null, null, List.of());
		MapTerritory unclaimed = new MapTerritory("Goal", null, 0L, false, 20, 0, 30, 10, Map.of(), List.of("Bridge"), null, null, List.of());
		MapTerritory island = new MapTerritory("Island", other, 0L, false, 40, 0, 50, 10, Map.of(), List.of(), null, null, List.of());
		TerritoryMapData.TerritoryMapSnapshot snap = new TerritoryMapData.TerritoryMapSnapshot(1_000L, false, List.of(hq, bridge, unclaimed, island), Map.of(), Map.of());

		Map<String, Integer> hops = TerritoryMapData.computeBestRouteHops(snap, "uuid-eden", "Eden");
		assertEquals(0, hops.get("detlas"));
		assertEquals(1, hops.get("bridge"));
		assertEquals(2, hops.get("goal"));
		assertNull(hops.get("island"));
		assertNull(TerritoryMapData.formatQueueTime(hops.get("detlas")));
		assertEquals("2:00", TerritoryMapData.formatQueueTime(hops.get("bridge")));
		assertEquals("3:00", TerritoryMapData.formatQueueTime(hops.get("goal")));
		assertNull(TerritoryMapData.formatQueueTime(hops.get("island")));

		assertTrue(TerritoryMapData.computeBestRouteHops(snap, "uuid-other", "Other").isEmpty());
		assertTrue(TerritoryMapData.computeBestRouteHops(snap, "", "").isEmpty());
	}

	@Test
	void computesBestRouteQueueCostWithTaxAndExclusions() {
		assertEquals(0, TerritoryMapData.baseAttackCost(0));
		assertEquals(200, TerritoryMapData.baseAttackCost(1));
		assertEquals(800, TerritoryMapData.baseAttackCost(2));
		assertEquals(2_000, TerritoryMapData.baseAttackCost(3));
		assertEquals(4_000, TerritoryMapData.baseAttackCost(4));
		assertEquals(4_000, TerritoryMapData.baseAttackCost(10));

		TerritoryMapData.MapGuild eden = new TerritoryMapData.MapGuild("uuid-eden", "Eden", "EDN", "#46c67e", 0x46C67E, 0x46C67E);
		TerritoryMapData.MapGuild third = new TerritoryMapData.MapGuild("uuid-third", "Third", "THD", null, 0xFFFFFF, 0xFFFFFF);
		TerritoryMapData.MapGuild targetGuild = new TerritoryMapData.MapGuild("uuid-target", "Target", "TGT", null, 0xFFFFFF, 0xFFFFFF);

		// Eden owns 4 territories (HQ + OwnAdj + OwnMid + Extra), so base cost = 4000.
		// Fastest routes:
		// - HQ -> AdjTarget (1 hop): 0 intermediates -> 4000
		// - HQ -> ThirdMid -> Goal (2 hops via 1 third-party intermediate): 4000 / 0.3 = 13333
		// - HQ -> OwnMid -> GoalViaOwn (2 hops via own intermediate): 4000 (own intermediate excluded)
		// - HQ -> TargetMid -> TargetDeep (2 hops via target's own territory): 4000 (target guild excluded)
		// - HQ -> FreeMid -> GoalViaFree (2 hops via unclaimed intermediate): 4000 (unclaimed not taxed)
		// - HQ -> ThirdA -> ThirdB -> MultiGoal (3 hops via 2 third-party) vs HQ -> OwnMid -> ThirdB -> MultiGoal: plain BFS picks first shortest-hop path regardless of tax -> 4000 / 0.09 = 44444
		MapTerritory hq = new MapTerritory("HQ", eden, 0L, true, 0, 0, 10, 10, Map.of(), List.of("AdjTarget", "ThirdMid", "ThirdA", "OwnMid", "TargetMid", "FreeMid"), null, null, List.of());
		MapTerritory extra = new MapTerritory("Extra", eden, 0L, false, 0, 0, 10, 10, Map.of(), List.of(), null, null, List.of());
		MapTerritory ownAdj = new MapTerritory("OwnAdj", eden, 0L, false, 0, 0, 10, 10, Map.of(), List.of("HQ"), null, null, List.of());
		MapTerritory adjTarget = new MapTerritory("AdjTarget", targetGuild, 0L, false, 0, 0, 10, 10, Map.of(), List.of("HQ"), null, null, List.of());
		MapTerritory thirdMid = new MapTerritory("ThirdMid", third, 0L, false, 0, 0, 10, 10, Map.of(), List.of("HQ", "Goal"), null, null, List.of());
		MapTerritory goal = new MapTerritory("Goal", targetGuild, 0L, false, 0, 0, 10, 10, Map.of(), List.of("ThirdMid"), null, null, List.of());
		MapTerritory ownMid = new MapTerritory("OwnMid", eden, 0L, false, 0, 0, 10, 10, Map.of(), List.of("HQ", "GoalViaOwn", "ThirdB"), null, null, List.of());
		MapTerritory goalViaOwn = new MapTerritory("GoalViaOwn", targetGuild, 0L, false, 0, 0, 10, 10, Map.of(), List.of("OwnMid"), null, null, List.of());
		MapTerritory targetMid = new MapTerritory("TargetMid", targetGuild, 0L, false, 0, 0, 10, 10, Map.of(), List.of("HQ", "TargetDeep"), null, null, List.of());
		MapTerritory targetDeep = new MapTerritory("TargetDeep", targetGuild, 0L, false, 0, 0, 10, 10, Map.of(), List.of("TargetMid"), null, null, List.of());
		MapTerritory freeMid = new MapTerritory("FreeMid", null, 0L, false, 0, 0, 10, 10, Map.of(), List.of("HQ", "GoalViaFree"), null, null, List.of());
		MapTerritory goalViaFree = new MapTerritory("GoalViaFree", targetGuild, 0L, false, 0, 0, 10, 10, Map.of(), List.of("FreeMid"), null, null, List.of());
		MapTerritory thirdA = new MapTerritory("ThirdA", third, 0L, false, 0, 0, 10, 10, Map.of(), List.of("HQ", "ThirdB"), null, null, List.of());
		MapTerritory thirdB = new MapTerritory("ThirdB", third, 0L, false, 0, 0, 10, 10, Map.of(), List.of("ThirdA", "OwnMid", "MultiGoal"), null, null, List.of());
		MapTerritory multiGoal = new MapTerritory("MultiGoal", targetGuild, 0L, false, 0, 0, 10, 10, Map.of(), List.of("ThirdB"), null, null, List.of());

		TerritoryMapData.TerritoryMapSnapshot snap = new TerritoryMapData.TerritoryMapSnapshot(1_000L, false, List.of(hq, extra, ownAdj, adjTarget, thirdMid, goal, ownMid, goalViaOwn, targetMid, targetDeep, freeMid, goalViaFree, thirdA, thirdB, multiGoal), Map.of(), Map.of());
		TerritoryMapData.BestRouteInfo info = TerritoryMapData.computeBestRouteInfo(snap, "uuid-eden", "Eden");
		assertEquals(4, info.ownedCount());

		assertNull(TerritoryMapData.computeBestRouteQueueCost(info, hq));
		assertNull(TerritoryMapData.computeBestRouteQueueCost(info, ownAdj));
		assertNull(TerritoryMapData.computeBestRouteQueueCost(info, extra));
		assertEquals(4_000L, TerritoryMapData.computeBestRouteQueueCost(info, adjTarget));
		assertEquals(13_333L, TerritoryMapData.computeBestRouteQueueCost(info, goal));
		assertEquals(4_000L, TerritoryMapData.computeBestRouteQueueCost(info, goalViaOwn));
		assertEquals(4_000L, TerritoryMapData.computeBestRouteQueueCost(info, targetDeep));
		assertEquals(4_000L, TerritoryMapData.computeBestRouteQueueCost(info, goalViaFree));
		assertEquals(44_444L, TerritoryMapData.computeBestRouteQueueCost(info, multiGoal));

		assertEquals("13,333 Emeralds", TerritoryMapData.formatQueueCost(13_333L));
		assertEquals("Free", TerritoryMapData.formatQueueCost(0L));
		assertNull(TerritoryMapData.formatQueueCost(null));

		TerritoryMapData.QueueCostBreakdown goalBd = TerritoryMapData.computeBestRouteQueueCostBreakdown(info, goal);
		assertNotNull(goalBd);
		assertEquals(13_333L, goalBd.totalCost());
		assertEquals(4_000, goalBd.baseCost());
		assertEquals(4, goalBd.ownedTerritories());
		assertEquals(2, goalBd.hops());
		assertEquals(List.of("ThirdMid [THD]"), goalBd.taxedTerritories());

		TerritoryMapData.QueueCostBreakdown multiBd = TerritoryMapData.computeBestRouteQueueCostBreakdown(info, multiGoal);
		assertNotNull(multiBd);
		assertEquals(List.of("ThirdA [THD]", "ThirdB [THD]"), multiBd.taxedTerritories());

		TerritoryMapData.QueueCostBreakdown adjBd = TerritoryMapData.computeBestRouteQueueCostBreakdown(info, adjTarget);
		assertNotNull(adjBd);
		assertTrue(adjBd.taxedTerritories().isEmpty());
	}
}
