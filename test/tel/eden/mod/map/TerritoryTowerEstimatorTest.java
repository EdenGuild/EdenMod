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

		// Final-4s reading (>55s) should stay unknown
		TowerEstimate tooLate = TerritoryTowerEstimator.estimateTower(normal, Map.of("Norm", normal), List.of(new TowerObservation(56.5, res)));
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

	private static Map<ResourceType, MapResource> heldResources(double s, int oreUpkeep, int woodUpkeep, int fishUpkeep, int cropUpkeep, int limit) {
		Map<ResourceType, MapResource> res = new EnumMap<>(ResourceType.class);
		res.put(ResourceType.EMERALD, new MapResource(9000, 9000, (int) Math.floor((9000.0 * 4 * Math.floor(s / 4.0)) / 3600.0), 3000));
		res.put(ResourceType.ORE, new MapResource(3600, 0, (int) Math.floor(oreUpkeep * (60.0 - s) / 3600.0), limit));
		res.put(ResourceType.WOOD, new MapResource(3600, 0, (int) Math.floor(woodUpkeep * (60.0 - s) / 3600.0), limit));
		res.put(ResourceType.FISH, new MapResource(3600, 0, (int) Math.floor(fishUpkeep * (60.0 - s) / 3600.0), limit));
		res.put(ResourceType.CROP, new MapResource(3600, 0, (int) Math.floor(cropUpkeep * (60.0 - s) / 3600.0), limit));
		return res;
	}

	@Test
	void lateMinuteTenSecondDeltaEstimatesWithoutEarlyReadings() {
		Map<ResourceType, MapResource> r1 = heldResources(46.0, 12000, 8400, 4800, 15600, 300);
		Map<ResourceType, MapResource> r2 = heldResources(56.0, 12000, 8400, 4800, 15600, 300);
		MapTerritory t = new MapTerritory("Late", GUILD, 100L, false, 0, 0, 10, 10, r2, List.of(), "VERY_LOW", "MEDIUM", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Late", t), List.of(new TowerObservation(46.0, 1_046_000L, r1), new TowerObservation(56.0, 1_056_000L, r2)));
		assertTrue(est.estimated());
		assertEquals(8, est.dmgLv());
		assertEquals(7, est.hpLv());
		assertEquals(6, est.defLv());
		assertEquals(9, est.atkLv());
		assertEquals("rough", est.fit());
		assertEquals(2, est.readings());
	}

	@Test
	void multiSnapshotIntraMinuteSpanRecoversLowLevelsWithGoodFit() {
		int[] phases = {15, 25, 35, 45};
		List<TowerObservation> obs = new ArrayList<>();
		Map<ResourceType, MapResource> latestRes = null;
		for (int s : phases) {
			latestRes = heldResources(s, 300, 100, 100, 100, 300);
			obs.add(new TowerObservation(s, 1_000_000L + s * 1000L, latestRes));
		}
		MapTerritory t = new MapTerritory("Span", GUILD, 100L, false, 0, 0, 10, 10, latestRes, List.of(), "VERY_LOW", "VERY_LOW", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Span", t), obs);
		assertTrue(est.estimated());
		assertEquals(2, est.dmgLv());
		assertEquals(1, est.hpLv());
		assertEquals(1, est.defLv());
		assertEquals(1, est.atkLv());
		assertEquals("good", est.fit());
	}

	@Test
	void carryoverStorageIsCancelledByIntraMinuteDeltas() {
		Map<ResourceType, MapResource> r1 = heldResources(15.0, 8400, 4800, 4800, 8400, 1200);
		Map<ResourceType, MapResource> r2 = heldResources(45.0, 8400, 4800, 4800, 8400, 1200);
		for (ResourceType m : List.of(ResourceType.ORE, ResourceType.WOOD, ResourceType.FISH, ResourceType.CROP)) {
			MapResource m1 = r1.get(m);
			MapResource m2 = r2.get(m);
			r1.put(m, new MapResource(m1.base(), m1.generation(), m1.stored() + 200, m1.limit()));
			r2.put(m, new MapResource(m2.base(), m2.generation(), m2.stored() + 200, m2.limit()));
		}
		MapTerritory t = new MapTerritory("Carry", GUILD, 100L, false, 0, 0, 10, 10, r2, List.of(), "VERY_LOW", "MEDIUM", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Carry", t), List.of(new TowerObservation(15.0, 2_015_000L, r1), new TowerObservation(45.0, 2_045_000L, r2)));
		assertTrue(est.estimated());
		assertEquals(7, est.dmgLv());
		assertEquals(6, est.hpLv());
		assertEquals(6, est.defLv());
		assertEquals(7, est.atkLv());
	}

	@Test
	void crossMinuteSnapshotsAreNotPairedAsIntraMinuteDelta() {
		Map<ResourceType, MapResource> r1 = heldResources(56.0, 12000, 8400, 4800, 15600, 300);
		Map<ResourceType, MapResource> r2 = heldResources(57.0, 12000, 8400, 4800, 15600, 300);
		MapTerritory t = new MapTerritory("Wrap", GUILD, 100L, false, 0, 0, 10, 10, r2, List.of(), "VERY_LOW", "HIGH", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Wrap", t), List.of(new TowerObservation(56.0, 1_056_000L, r1), new TowerObservation(57.0, 1_126_000L, r2)));
		assertFalse(est.estimated());
	}

	@Test
	void starvedToZeroMaterialIsIgnoredWhileZeroToZeroStaysValid() {
		Map<ResourceType, MapResource> r1 = heldResources(20.0, 0, 1200, 1200, 1200, 300);
		Map<ResourceType, MapResource> r2 = heldResources(50.0, 0, 1200, 1200, 1200, 300);
		r1.put(ResourceType.FISH, new MapResource(3600, 0, 10, 300));
		r2.put(ResourceType.FISH, new MapResource(3600, 0, 0, 300));
		MapTerritory t = new MapTerritory("Starve", GUILD, 100L, false, 0, 0, 10, 10, r2, List.of(), "VERY_LOW", "LOW", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Starve", t), List.of(new TowerObservation(20.0, 3_020_000L, r1), new TowerObservation(50.0, 3_050_000L, r2)));
		assertTrue(est.estimated());
		assertEquals(0, est.dmgLv());
	}

	@Test
	void zeroUpgradeVeryLowPredictsAllZeroMidToLateMinute() {
		for (double s : new double[]{35.0, 42.0}) {
			Map<ResourceType, MapResource> r = heldResources(s, 0, 0, 0, 0, 300);
			MapTerritory t = new MapTerritory("Zero", GUILD, 100L, false, 0, 0, 10, 10, r, List.of(), "VERY_LOW", "VERY_LOW", List.of());
			TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Zero", t), List.of(new TowerObservation(s, r)));
			assertTrue(est.estimated());
			assertEquals(0, est.dmgLv());
			assertEquals(0, est.atkLv());
			assertEquals(0, est.hpLv());
			assertEquals(0, est.defLv());
		}
	}

	@Test
	void localEmeraldPhaseCorrectsProductionChunkStagger() {
		Map<ResourceType, MapResource> r = heldResources(10.0, 0, 0, 0, 0, 300);
		r.put(ResourceType.ORE, new MapResource(3600, 3600, (int) Math.floor((3600.0 * 4 * Math.floor(10.0 / 4.0)) / 3600.0), 300));
		MapTerritory t = new MapTerritory("Stagger", GUILD, 100L, false, 0, 0, 10, 10, r, List.of(), "VERY_LOW", "VERY_LOW", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Stagger", t), List.of(new TowerObservation(6.0, r)));
		assertTrue(est.estimated());
		assertEquals(0, est.dmgLv());
		assertEquals(0, est.atkLv());
		assertEquals(0, est.hpLv());
		assertEquals(0, est.defLv());
	}

	@Test
	void singleLateSnapshotAt48sInitializesImmediatelyAsRoughFit() {
		Map<ResourceType, MapResource> r = heldResources(48.0, 8400, 4800, 4800, 8400, 300);
		MapTerritory t = new MapTerritory("LateInit", GUILD, 100L, false, 0, 0, 10, 10, r, List.of(), "VERY_LOW", "HIGH", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("LateInit", t), List.of(new TowerObservation(48.0, r)));
		assertTrue(est.estimated());
		assertEquals("rough", est.fit());
		assertEquals(1, est.readings());
	}

	@Test
	void subChunkPhaseRefinementResolvesEntranceToCinfrasCollision() {
		Map<ResourceType, MapResource> r = new EnumMap<>(ResourceType.class);
		r.put(ResourceType.EMERALD, new MapResource(9000, 10800, 96, 3000));
		r.put(ResourceType.ORE, new MapResource(3600, 0, 23, 300));
		r.put(ResourceType.WOOD, new MapResource(3600, 4320, 55, 300));
		r.put(ResourceType.FISH, new MapResource(3600, 0, 17, 300));
		r.put(ResourceType.CROP, new MapResource(3600, 0, 14, 300));
		MapTerritory t = new MapTerritory("Entrance to Cinfras", GUILD, 100L, false, 0, 0, 10, 10, r, List.of(), "MEDIUM", "HIGH", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Entrance to Cinfras", t), List.of(new TowerObservation(36.0, r)));
		assertTrue(est.estimated());
		assertEquals(5, est.dmgLv());
		assertEquals(4, est.atkLv());
		assertEquals(5, est.hpLv());
		assertEquals(5, est.defLv());
		assertEquals(1, est.auraLv());
		assertEquals(3, est.volleyLv());
	}

	@Test
	void highTierAuraTieBreakerResolvesGelibordCollision() {
		Map<ResourceType, MapResource> r = new EnumMap<>(ResourceType.class);
		r.put(ResourceType.EMERALD, new MapResource(18000, 328319, 4198, 6000));
		r.put(ResourceType.ORE, new MapResource(3600, 0, 185, 1200));
		r.put(ResourceType.WOOD, new MapResource(3600, 4103, 104, 1200));
		r.put(ResourceType.FISH, new MapResource(3600, 0, 32, 1200));
		r.put(ResourceType.CROP, new MapResource(3600, 0, 156, 1200));
		MapTerritory t = new MapTerritory("Gelibord", GUILD, 100L, false, 0, 0, 10, 10, r, List.of(), "MEDIUM", "HIGH", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Gelibord", t), List.of(new TowerObservation(46.0, r)));
		assertTrue(est.estimated());
		assertEquals(9, est.dmgLv());
		assertEquals(6, est.atkLv());
		assertEquals(8, est.hpLv());
		assertEquals(7, est.defLv());
		assertEquals(3, est.auraLv());
		assertEquals(4, est.minionsLv());
	}

	@Test
	void volleyScoreAndScaledTieBreakerResolveLexdaleCollision() {
		double s = 22.0;
		double left = 60.0 - s;
		Map<ResourceType, MapResource> r = new EnumMap<>(ResourceType.class);
		r.put(ResourceType.EMERALD, new MapResource(9000, 9000, (int) Math.floor((9000.0 * 4 * Math.floor(s / 4.0)) / 3600.0), 3000));
		r.put(ResourceType.ORE, new MapResource(3600, 0, (int) Math.floor(500.0 * left / 3600.0), 2400));
		r.put(ResourceType.WOOD, new MapResource(3600, 43200, (int) Math.floor((600.0 * left + 43200.0 * s) / 3600.0), 2400));
		r.put(ResourceType.FISH, new MapResource(3600, 0, (int) Math.floor(300.0 * left / 3600.0), 2400));
		r.put(ResourceType.CROP, new MapResource(3600, 0, (int) Math.floor(1100.0 * left / 3600.0), 2400));
		MapTerritory t = new MapTerritory("Lexdale Penitentiary", GUILD, 100L, false, 0, 0, 10, 10, r, List.of(), "VERY_LOW", "MEDIUM", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Lexdale Penitentiary", t), List.of(new TowerObservation(s, r)));
		assertTrue(est.estimated());
		assertEquals(2, est.dmgLv());
		assertEquals(2, est.atkLv());
		assertEquals(3, est.hpLv());
		assertEquals(2, est.defLv());
		assertEquals(1, est.auraLv());
		assertEquals(1, est.volleyLv());
	}

	@Test
	void asyncPlusOneChunkFallbackResolvesTrollsChallengeCollision() {
		Map<ResourceType, MapResource> s24 = new EnumMap<>(ResourceType.class);
		s24.put(ResourceType.EMERALD, new MapResource(9000, 9720, 64, 3000));
		s24.put(ResourceType.ORE, new MapResource(3600, 3888, 35, 300));
		s24.put(ResourceType.WOOD, new MapResource(3600, 0, 5, 300));
		s24.put(ResourceType.FISH, new MapResource(3600, 0, 2, 300));
		s24.put(ResourceType.CROP, new MapResource(3600, 0, 10, 300));

		Map<ResourceType, MapResource> s36 = new EnumMap<>(ResourceType.class);
		s36.put(ResourceType.EMERALD, new MapResource(9000, 9720, 97, 3000));
		s36.put(ResourceType.ORE, new MapResource(3600, 3888, 42, 300));
		s36.put(ResourceType.WOOD, new MapResource(3600, 0, 4, 300));
		s36.put(ResourceType.FISH, new MapResource(3600, 0, 2, 300));
		s36.put(ResourceType.CROP, new MapResource(3600, 0, 7, 300));

		MapTerritory t = new MapTerritory("Troll's Challenge", GUILD, 100L, false, 0, 0, 10, 10, s36, List.of(), "MEDIUM", "MEDIUM", List.of());
		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Troll's Challenge", t), List.of(new TowerObservation(24.0, 1_024_000L, s24), new TowerObservation(36.0, 1_080_000L, s36)));
		assertTrue(est.estimated());
		assertEquals(2, est.dmgLv());
		assertEquals(2, est.atkLv());
		assertEquals(3, est.hpLv());
		assertEquals(2, est.defLv());
		assertEquals(1, est.auraLv());
		assertEquals(1, est.volleyLv());
	}

	@Test
	void scaledHighTierAuraTieBreakerResolvesAldoreiWaterfallsCollision() {
		Map<ResourceType, MapResource> r = new EnumMap<>(ResourceType.class);
		r.put(ResourceType.EMERALD, new MapResource(9000, 10259, 863, 3000));
		r.put(ResourceType.ORE, new MapResource(3600, 0, 48, 1200));
		r.put(ResourceType.WOOD, new MapResource(3600, 0, 36, 1200));
		r.put(ResourceType.FISH, new MapResource(3600, 0, 36, 1200));
		r.put(ResourceType.CROP, new MapResource(3600, 41039, 98, 1200));
		MapTerritory t = new MapTerritory("Aldorei Cliffside Waterfalls", GUILD, 100L, false, 0, 0, 10, 10, r, List.of(), "MEDIUM", "HIGH", List.of());

		TowerEstimate est = TerritoryTowerEstimator.estimateTower(t, Map.of("Aldorei Cliffside Waterfalls", t), List.of(new TowerObservation(6.0, r)));
		assertTrue(est.estimated());
		assertEquals(5, est.dmgLv());
		assertEquals(4, est.atkLv());
		assertEquals(5, est.hpLv());
		assertEquals(5, est.defLv());
		assertEquals(1, est.auraLv());
		assertEquals(3, est.volleyLv());
	}
}
