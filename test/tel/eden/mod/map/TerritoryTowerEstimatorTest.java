package tel.eden.mod.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tel.eden.mod.map.TerritoryMapData.MapGuild;
import tel.eden.mod.map.TerritoryMapData.MapResource;
import tel.eden.mod.map.TerritoryMapData.MapTerritory;
import tel.eden.mod.map.TerritoryMapData.ResourceType;
import tel.eden.mod.map.TerritoryMapData.TowerEstimate;
import tel.eden.mod.map.TerritoryTowerEstimator.TowerObservation;

class TerritoryTowerEstimatorTest {
	private static final MapGuild GUILD = new MapGuild("g1", "Test Guild", "TST", "#46c67e", 0x46C67E, 0x46C67E);

	@Test
	void resourcePhaseEstimatesGlobalTickOffsetFromEmeraldStores() {
		List<MapTerritory> list = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			Map<ResourceType, MapResource> res = new EnumMap<>(ResourceType.class);
			// At phase = 12s, 9000/h emeralds produces 30 emeralds; materials are flat (0 upkeep, 0 gen)
			res.put(ResourceType.EMERALD, new MapResource(9000, 9000, 30, 3000));
			res.put(ResourceType.ORE, new MapResource(3600, 0, 0, 300));
			res.put(ResourceType.WOOD, new MapResource(3600, 0, 0, 300));
			res.put(ResourceType.FISH, new MapResource(3600, 0, 0, 300));
			res.put(ResourceType.CROP, new MapResource(3600, 0, 0, 300));
			list.add(new MapTerritory("T" + i, GUILD, 1000L, false, i * 10, 0, i * 10 + 5, 5, res, List.of(), "VERY_LOW", "VERY_LOW", List.of()));
		}

		Double phase = TerritoryTowerEstimator.resourcePhase(list);
		assertNotNull(phase);
		assertTrue(phase >= 11.5 && phase <= 16.0, "Expected phase near 12s, got " + phase);

		// Fewer than 5 samples is insufficient
		assertNull(TerritoryTowerEstimator.resourcePhase(list.subList(0, 3)));
	}

	@Test
	void estimatesUnknownHqAndEarlyMinuteObservations() {
		MapTerritory unclaimed = new MapTerritory("Unclaimed", null, 0L, false, 0, 0, 10, 10, Map.of(), List.of(), null, "LOW", List.of());
		assertFalse(TerritoryTowerEstimator.estimateTower(unclaimed, Map.of("Unclaimed", unclaimed), List.of()).estimated());

		MapTerritory noDef = new MapTerritory("NoDef", GUILD, 100L, false, 0, 0, 10, 10, Map.of(), List.of(), "LOW", null, List.of());
		assertFalse(TerritoryTowerEstimator.estimateTower(noDef, Map.of("NoDef", noDef), List.of()).estimated());

		// HQ gets assumed maxed + link & 3-hop boost
		MapTerritory hq = new MapTerritory("HQ", GUILD, 100L, true, 0, 0, 10, 10, Map.of(), List.of("Adj"), "LOW", "VERY_HIGH", List.of());
		MapTerritory adj = new MapTerritory("Adj", GUILD, 100L, false, 10, 0, 20, 10, Map.of(), List.of("HQ", "Hop2"), "LOW", "LOW", List.of());
		MapTerritory hop2 = new MapTerritory("Hop2", GUILD, 100L, false, 20, 0, 30, 10, Map.of(), List.of("Adj"), "LOW", "LOW", List.of());
		Map<String, MapTerritory> byName = Map.of("HQ", hq, "Adj", adj, "Hop2", hop2);

		TowerEstimate hqEst = TerritoryTowerEstimator.estimateTower(hq, byName, List.of());
		assertTrue(hqEst.estimated());
		assertEquals("assumed", hqEst.fit());
		assertEquals(11, hqEst.dmgLv());
		assertEquals(3, hqEst.auraLv());
		// 1 direct link (+30% -> 1.3), 2 owned within 3 hops (1.5 + 0.5 = 2.0) => boost = 2.6
		assertEquals(2.6, hqEst.boost(), 1e-6);

		// Normal territory with storage Lv1 for both resources (600) and emeralds (6000 -> +200 wood upkeep/h)
		// Upgrades: dmg=2 (300 ore), hp=1 (100+200=300 wood), def=1 (100 fish), atk=1 (100 crop) => score 5 (VERY_LOW)
		Map<ResourceType, MapResource> res = new EnumMap<>(ResourceType.class);
		res.put(ResourceType.EMERALD, new MapResource(9000, 9000, 25, 6000));
		res.put(ResourceType.ORE, new MapResource(3600, 0, 4, 600));
		res.put(ResourceType.WOOD, new MapResource(3600, 0, 4, 600));
		res.put(ResourceType.FISH, new MapResource(3600, 0, 1, 600));
		res.put(ResourceType.CROP, new MapResource(3600, 0, 1, 600));
		MapTerritory normal = new MapTerritory("Norm", GUILD, 100L, false, 0, 0, 10, 10, res, List.of(), "VERY_LOW", "VERY_LOW", List.of());

		// Late-only reading (>45s) should stay unknown
		TowerEstimate tooLate = TerritoryTowerEstimator.estimateTower(normal, Map.of("Norm", normal), List.of(new TowerObservation(48.0, res)));
		assertFalse(tooLate.estimated());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(normal, Map.of("Norm", normal), List.of(new TowerObservation(10.0, res)));
		assertTrue(est.estimated());
		assertEquals(2, est.dmgLv());
		assertEquals(1, est.hpLv());
		assertEquals(1, est.defLv());
		assertEquals(1, est.atkLv());
		assertEquals(1, est.economyBonuses().get("Larger Resource Storage"));
		assertEquals(1, est.economyBonuses().get("Larger Emerald Storage"));
	}
}
