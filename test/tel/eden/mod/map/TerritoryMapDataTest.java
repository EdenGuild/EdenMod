package tel.eden.mod.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

class TerritoryMapDataTest {
	@Test
	void parsesWynnTerritoryListWithAthenaColorsAndGuardsMalformedInput() {
		String wynnJson = """
					{
					  "Detlas": {
					    "guild": {
					      "uuid": "uuid-eden",
					      "name": "Eden",
					      "prefix": "EDN"
					    },
					    "acquired": "2026-12-01T07:51:01.697000Z",
					    "location": {"start": [400, -1650], "end": [550, -1500]},
					    "hq": true,
					    "resources": [
					      {"type": "EMERALD", "baseGeneration": 18000, "generation": 18000, "stored": 500, "limit": 3000},
					      {"type": "ORE", "baseGeneration": 7200, "generation": 7200, "stored": 100, "limit": 300}
					    ],
					    "links": ["Detlas Trail\\n", "Clean Link"],
					    "treasury": "HIGH",
					    "defences": "VERY_HIGH"
					  },
					  "Fallback Guild Land": {
					    "guild": {
					      "uuid": "uuid-other",
					      "name": "Other Guild",
					      "prefix": "OTH"
					    },
					    "acquired": "bad-timestamp",
					    "location": {"start": [100, 100], "end": [200, 200]},
					    "hq": false,
					    "resources": [],
					    "links": [],
					    "treasury": "INVALID_TIER",
					    "defences": "LOW"
					  },
					  "Unclaimed Patch": {
					    "guild": null,
					    "location": {"start": [300, 300], "end": [400, 400]}
					  },
					  "Broken Entry": {
					    "location": {"start": [1]}
					  },
					  "Evil\\nTerritory\\u0007": {
					    "location": {"start": [0, 0], "end": [10, 10]}
					  }
					}
					""";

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

		// Left click forward cycle: VERY_LOW -> LOW -> MEDIUM -> HIGH -> VERY_HIGH -> VERY_LOW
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
		assertEquals(TierLevel.VERY_LOW, filter.level());

		// Right click backward: VERY_LOW -> VERY_HIGH -> HIGH
		filter = filter.cycle(false, false, false, false);
		assertEquals(TierLevel.VERY_HIGH, filter.level());
		filter = filter.cycle(false, false, false, false);
		assertEquals(TierLevel.HIGH, filter.level());

		// Shift + Left click (HIGHER): limited to LOW -> MEDIUM -> HIGH -> LOW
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
		assertEquals(TierLevel.LOW, filter.level());

		// Ctrl + Left click (LOWER): matches <= level
		filter = TierFilter.OFF.cycle(true, false, false, true);
		assertEquals(TierFilterMode.LOWER, filter.mode());
		assertEquals(TierLevel.LOW, filter.level());
		assertEquals("Trs: Low-", filter.buttonText("Trs"));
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
}
