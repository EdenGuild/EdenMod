package tel.eden.mod.map;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tel.eden.mod.map.TerritoryMapData.MapResource;
import tel.eden.mod.map.TerritoryMapData.MapTerritory;
import tel.eden.mod.map.TerritoryMapData.ResourceType;
import tel.eden.mod.map.TerritoryMapData.TowerEstimate;

/**
 * Client-side tower upgrade estimation from Wynncraft's public territory list
 * (ports {@code EdenWeb/lib/wynn/tower.ts}).
 */
public final class TerritoryTowerEstimator {
	private TerritoryTowerEstimator() {
	}

	public record TowerObservation(double phase, long capturedAtMs, Map<ResourceType, MapResource> resources) {
		public TowerObservation(double phase, Map<ResourceType, MapResource> resources) {
			this(phase, 0L, resources);
		}
	}

	private static final ResourceType[] MATERIALS = {ResourceType.ORE, ResourceType.WOOD, ResourceType.FISH, ResourceType.CROP};
	private static final int[] UPGRADE_COST = {0, 100, 300, 600, 1200, 2400, 4800, 8400, 12000, 15600, 19200, 22800};

	private static final int[] DMG_PCT = {0, 40, 80, 120, 160, 200, 240, 280, 320, 360, 400, 440};
	private static final int[] ATK_PCT = {0, 50, 100, 150, 220, 300, 400, 500, 620, 660, 740, 840};
	private static final int[] HP_PCT = {0, 50, 100, 150, 220, 300, 400, 520, 640, 760, 880, 1000};
	private static final int[] DEF_PCT = {0, 300, 450, 525, 600, 650, 690, 720, 740, 760, 780, 800};

	private static final int[][] TOWER_BONUS_COST = {{0, 200, 400, 800}, // ORE: volley
			{0, 200, 400, 800, 1600}, // WOOD: stronger minions
			{0, 4800}, // FISH: multi-attack
			{0, 800, 1600, 3200} // CROP: aura
	};

	private static final int[] STORAGE_PCT = {0, 100, 300, 700, 1400, 3300, 7900};
	private static final int[] EMERALD_STORAGE_COST = {0, 200, 400, 1000, 2500, 8000, 24000};
	private static final int[] RATE_SECONDS = {4, 3, 2, 1};
	private static final int[] EFFICIENT_EMERALDS_PCT = {0, 35, 100, 300};
	private static final int[] EFFICIENT_EMERALDS_COST = {0, 2000, 8000, 32000};
	private static final int[] EMERALD_RATE_COST = {0, 2000, 8000, 32000};
	private static final int[] EFFICIENT_RESOURCES_PCT = {0, 50, 100, 150, 200, 250, 300};

	private static final int[] RATING_FLOOR = {0, 6, 19, 31, 49};
	private static final List<String> RATINGS = List.of("VERY_LOW", "LOW", "MEDIUM", "HIGH", "VERY_HIGH");
	private static final int MAX_SCORE = 11 * 4 + 8 + 6;
	private static final double OFF_RATING = 4.0;
	private static final int CHUNK = 4;

	private record Profile(Map<String, Integer> bonuses, int[] known, int rate, int emeraldRate, boolean spendsEmeralds) {
	}

	private record Option(double error, int upgrade, int bonus) {
	}

	private record Pick(double error, int[] upgrades, int[] bonuses) {
	}

	private record AbsReading(double upkeep, double minUpkeep, double maxUpkeep, double sigma, AbsReading alt) {
		AbsReading(double upkeep, double minUpkeep, double maxUpkeep, double sigma) {
			this(upkeep, minUpkeep, maxUpkeep, sigma, null);
		}
	}

	private record DeltaReading(double upkeep, double sigma, double dt) {
	}

	private record LocalPhaseInfo(double phase, double emChunk, int emRate) {
	}

	/** Seconds since the last global resource tick in this snapshot, or {@code null} if undetermined. */
	public static Double resourcePhase(List<MapTerritory> territories) {
		List<Double> samples = new ArrayList<>();
		for (MapTerritory t : territories) {
			MapResource emeralds = t.resources().get(ResourceType.EMERALD);
			if (t.hq() || emeralds == null || emeralds.generation() <= 0) {
				continue;
			}
			double cap = 1.0 + TerritoryMapData.treasuryBonusPct(t.treasury()) / 100.0;
			boolean spendsEmeralds = false;
			for (ResourceType m : MATERIALS) {
				MapResource r = t.resources().get(m);
				if (r == null || r.limit() != 300 || (r.generation() > 0 && r.generation() > r.base() * cap * 1.02)) {
					spendsEmeralds = true;
					break;
				}
			}
			if (spendsEmeralds || emeralds.generation() > emeralds.base() * cap * 1.02) {
				continue;
			}
			double s = (3600.0 * emeralds.stored()) / emeralds.generation();
			if (s < 60.0) {
				samples.add(s);
			}
		}
		if (samples.size() < 5) {
			return null;
		}
		Collections.sort(samples);
		double median = samples.get(samples.size() / 2);
		double chunk = CHUNK * Math.round(median / CHUNK);

		List<MapTerritory> profiledTerrs = new ArrayList<>();
		List<Profile> profiles = new ArrayList<>();
		for (MapTerritory t : territories) {
			Profile p = profile(t);
			if (p != null) {
				profiledTerrs.add(t);
				profiles.add(p);
			}
		}

		double bestPhase = chunk + CHUNK / 2.0;
		double bestError = Double.POSITIVE_INFINITY;
		for (double offset = 0.0; offset < CHUNK; offset += 0.125) {
			double phase = chunk + offset;
			if (phase >= 59.0) {
				break;
			}
			double error = 0.0;
			for (int i = 0; i < profiledTerrs.size(); i++) {
				MapTerritory t = profiledTerrs.get(i);
				Profile p = profiles.get(i);
				for (int mi = 0; mi < MATERIALS.length; mi++) {
					MapResource r = t.resources().get(MATERIALS[mi]);
					if (r == null || stalled(r)) {
						continue;
					}
					AbsReading m = measure(r, phase, 0.0, p.rate(), p.known()[mi]);
					error += Math.min(9.0, bestCostError(mi, m.minUpkeep(), m.maxUpkeep(), m.sigma(), p.known()[mi]));
				}
			}
			if (error < bestError) {
				bestError = error;
				bestPhase = phase;
			}
		}
		return bestPhase;
	}

	/** Estimate tower upgrades and economy bonuses from one or more early-minute resource observations. */
	public static TowerEstimate estimateTower(MapTerritory t, Map<String, MapTerritory> byName, List<TowerObservation> observations) {
		int[] score = scoreRange(t);
		if (t.guild() == null) {
			return unknown("Unclaimed land has no tower upgrades.", score);
		}
		if (score == null) {
			return unknown("There's no defence rating to check against.", null);
		}
		if (t.hq()) {
			double boost = boostFor(t, byName);
			return buildEstimate(11, 11, 11, 11, 3, 3, 1, 0, boost, "assumed", 0, Map.of());
		}
		Profile p = profile(t);
		if (p == null) {
			return unknown("Its storage doesn't match any known upgrade, so it can't be read.", score);
		}

		List<TowerObservation> usable = new ArrayList<>();
		boolean hasVeryEarly = false;
		List<TowerObservation> timestamped = new ArrayList<>();
		if (observations != null) {
			for (TowerObservation o : observations) {
				double absPhase = refineLocalPhase(o, p);
				MapResource em = o.resources().get(ResourceType.EMERALD);
				int stored = em != null ? em.stored() : 0;
				int limit = em != null ? em.limit() : 1;
				if (absPhase <= 55.0 && stored < limit) {
					usable.add(new TowerObservation(absPhase, o.capturedAtMs(), o.resources()));
					if (absPhase <= 25.0) {
						hasVeryEarly = true;
					}
				}
				if (o.capturedAtMs() > 0L) {
					double chunkPhase = localPhaseInfo(o, p).phase();
					timestamped.add(new TowerObservation(chunkPhase, o.capturedAtMs(), o.resources()));
				}
			}
		}

		// Group timestamped snapshots into same-minute runs for intra-minute deltas.
		timestamped.sort(Comparator.comparingLong(TowerObservation::capturedAtMs));
		List<List<TowerObservation>> runs = new ArrayList<>();
		for (TowerObservation o : timestamped) {
			List<TowerObservation> currentRun = runs.isEmpty() ? null : runs.get(runs.size() - 1);
			TowerObservation prev = (currentRun == null || currentRun.isEmpty()) ? null : currentRun.get(currentRun.size() - 1);
			if (currentRun == null || prev == null || o.capturedAtMs() - prev.capturedAtMs() >= 55_000L || o.phase() <= prev.phase()) {
				List<TowerObservation> fresh = new ArrayList<>();
				fresh.add(o);
				runs.add(fresh);
			} else {
				currentRun.add(o);
			}
		}

		List<List<DeltaReading>> deltasByMat = new ArrayList<>(MATERIALS.length);
		for (int i = 0; i < MATERIALS.length; i++) {
			deltasByMat.add(new ArrayList<>());
		}
		double maxDeltaSpan = 0.0;
		int deltaRunCount = 0;
		int totalDeltaReads = 0;
		Set<TowerObservation> deltaObs = Collections.newSetFromMap(new IdentityHashMap<>());

		for (List<TowerObservation> run : runs) {
			if (run.size() < 2) {
				continue;
			}
			boolean runUsed = false;
			for (int mi = 0; mi < MATERIALS.length; mi++) {
				ResourceType mat = MATERIALS[mi];
				int matchI = -1;
				int matchJ = -1;
				for (int i = 0; i < run.size() - 1 && matchI < 0; i++) {
					MapResource r1 = run.get(i).resources().get(mat);
					if (r1 == null || stalled(r1)) {
						continue;
					}
					for (int j = run.size() - 1; j > i; j--) {
						if (run.get(j).phase() - run.get(i).phase() < 4.0) {
							break;
						}
						MapResource r2 = run.get(j).resources().get(mat);
						if (r2 == null || stalled(r2) || r1.generation() != r2.generation()) {
							continue;
						}
						if (r1.stored() > 0 && r2.stored() == 0 && r2.generation() == 0) {
							continue;
						}
						matchI = i;
						matchJ = j;
						break;
					}
				}
				if (matchI < 0) {
					continue;
				}
				TowerObservation o1 = run.get(matchI);
				TowerObservation o2 = run.get(matchJ);
				DeltaReading d = measureDelta(o1.resources().get(mat), o1.phase(), o2.resources().get(mat), o2.phase(), p.rate(), p.known()[mi]);
				deltasByMat.get(mi).add(d);
				maxDeltaSpan = Math.max(maxDeltaSpan, d.dt());
				totalDeltaReads++;
				runUsed = true;
				deltaObs.add(o1);
				deltaObs.add(o2);
			}
			if (runUsed) {
				deltaRunCount++;
			}
		}

		if (usable.isEmpty() && totalDeltaReads == 0) {
			return unknown("Waiting for a reading taken early in the resource minute; one usually arrives within a few minutes.", score);
		}

		int measured = 0;
		boolean unmeasured = false;
		List<Map<Integer, Option>> options = new ArrayList<>(MATERIALS.length);
		for (int mi = 0; mi < MATERIALS.length; mi++) {
			ResourceType mat = MATERIALS[mi];
			int[] bonusCosts = TOWER_BONUS_COST[mi];
			List<AbsReading> absReadings = new ArrayList<>();
			for (TowerObservation o : usable) {
				MapResource r = o.resources().get(mat);
				if (r == null || stalled(r)) {
					continue;
				}
				double produced = p.rate() * Math.floor(o.phase() / p.rate() + 1e-6);
				AbsReading primary = measureAtChunks(r, o.phase(), 0.35, produced, p.known()[mi]);
				AbsReading alt = (r.generation() > 0 && o.phase() + p.rate() < 60.0) ? measureAtChunks(r, o.phase(), 0.35, produced + p.rate(), p.known()[mi]) : null;
				absReadings.add(new AbsReading(primary.upkeep(), primary.minUpkeep(), primary.maxUpkeep(), primary.sigma(), alt));
			}
			List<DeltaReading> deltaReadings = deltasByMat.get(mi);
			List<AbsReading> keptAbs = absReadings;
			if (!deltaReadings.isEmpty()) {
				double wSum = 0.0;
				double wMean = 0.0;
				for (DeltaReading d : deltaReadings) {
					double w = 1.0 / (d.sigma() * d.sigma());
					wSum += w;
					wMean += w * d.upkeep();
				}
				double deltaMean = wMean / wSum;
				double deltaSigma = 1.0 / Math.sqrt(wSum);
				double maxCost = UPGRADE_COST[UPGRADE_COST.length - 1] + bonusCosts[bonusCosts.length - 1] + p.known()[mi];
				keptAbs = new ArrayList<>(absReadings.size());
				for (AbsReading a : absReadings) {
					double minU = a.alt() != null ? a.alt().minUpkeep() : a.upkeep();
					double diff = a.alt() != null ? Math.min(readingDiff(deltaMean, a.minUpkeep(), a.maxUpkeep()), readingDiff(deltaMean, a.alt().minUpkeep(), a.alt().maxUpkeep())) : readingDiff(deltaMean, a.minUpkeep(), a.maxUpkeep());
					if (minU <= maxCost + 3.0 * a.sigma() && diff <= 3.0 * Math.hypot(a.sigma(), deltaSigma)) {
						keptAbs.add(a);
					}
				}
			}

			double[] errors = new double[UPGRADE_COST.length * bonusCosts.length];
			for (AbsReading a : keptAbs) {
				accumulateCostError(errors, a, p.known()[mi], bonusCosts);
			}
			for (DeltaReading d : deltaReadings) {
				accumulateCostError(errors, new AbsReading(d.upkeep(), d.upkeep(), d.upkeep(), d.sigma()), p.known()[mi], bonusCosts);
			}
			int reads = keptAbs.size() + deltaReadings.size();
			measured += reads;
			if (reads == 0) {
				unmeasured = true;
			}
			Map<Integer, Option> byScore = new HashMap<>();
			for (int u = 0; u < UPGRADE_COST.length; u++) {
				for (int b = 0; b < bonusCosts.length; b++) {
					// On HIGH/VERY_HIGH territories, prefer Aura > 0 on exact/near-exact collisions (favoring lower bonus on ties);
					// otherwise break ties toward no bonus (and lower bonus level on equal upkeep+score).
					double tie = (mi == 3 && score[0] >= 31) ? (b == 0 ? 0.06 : 0.005 * b) : (b > 0 ? 0.1 + 0.01 * b : 0.0);
					double error = errors[u * bonusCosts.length + b] + tie;
					int contribution = u + bonusScore(mi, b);
					Option kept = byScore.get(contribution);
					if (kept == null || error < kept.error()) {
						byScore.put(contribution, new Option(error, u, b));
					}
				}
			}
			options.add(byScore);
		}

		if (measured == 0) {
			return unknown("Its stores were full in every reading, so its upkeep can't be read yet.", score);
		}

		Map<Integer, Pick> totals = new HashMap<>();
		totals.put(0, new Pick(0.0, new int[4], new int[4]));
		for (int mi = 0; mi < MATERIALS.length; mi++) {
			Map<Integer, Option> byScore = options.get(mi);
			Map<Integer, Pick> next = new HashMap<>();
			for (Map.Entry<Integer, Pick> sumEntry : totals.entrySet()) {
				int sum = sumEntry.getKey();
				Pick sofar = sumEntry.getValue();
				for (Map.Entry<Integer, Option> optEntry : byScore.entrySet()) {
					int total = sum + optEntry.getKey();
					Option opt = optEntry.getValue();
					double error = sofar.error() + opt.error();
					Pick kept = next.get(total);
					if (kept == null || error < kept.error()) {
						int[] upgrades = sofar.upgrades().clone();
						upgrades[mi] = opt.upgrade();
						int[] bonuses = sofar.bonuses().clone();
						bonuses[mi] = opt.bonus();
						next.put(total, new Pick(error, upgrades, bonuses));
					}
				}
			}
			totals = next;
		}

		Pick best = null;
		double bestError = Double.POSITIVE_INFINITY;
		for (Map.Entry<Integer, Pick> entry : totals.entrySet()) {
			int total = entry.getKey();
			Pick pick = entry.getValue();
			int off = Math.max(0, Math.max(score[0] - total, total - score[1]));
			double error = pick.error() + OFF_RATING * off;
			if (error < bestError) {
				best = pick;
				bestError = error;
			}
		}
		if (best == null) {
			return unknown("No upgrade mix fits its stores.", score);
		}

		int dmgLv = best.upgrades()[0];
		int hpLv = best.upgrades()[1];
		int defLv = best.upgrades()[2];
		int atkLv = best.upgrades()[3];
		int volleyLv = best.bonuses()[0];
		int minionsLv = best.bonuses()[1];
		int multiLv = best.bonuses()[2];
		int auraLv = best.bonuses()[3];

		double boost = boostFor(t, byName);
		double rms = Math.sqrt(bestError / Math.max(1, measured));
		boolean hasStrongWindow = hasVeryEarly || maxDeltaSpan >= 25.0 || deltaRunCount >= 2;
		String fit = rms > 2.5 ? "poor" : (rms > 1.2 || unmeasured || !hasStrongWindow ? "rough" : "good");
		int readingsCount = Math.max(usable.size(), deltaObs.size());
		return buildEstimate(dmgLv, atkLv, hpLv, defLv, auraLv, volleyLv, multiLv, minionsLv, boost, fit, readingsCount, p.bonuses());
	}

	private static TowerEstimate buildEstimate(int dmgLv, int atkLv, int hpLv, int defLv, int auraLv, int volleyLv, int multiLv, int minionsLv, double boost, String fit, int readings, Map<String, Integer> ecoBonuses) {
		double dmgMult = 1.0 + DMG_PCT[dmgLv] / 100.0;
		double atkMult = 1.0 + ATK_PCT[atkLv] / 100.0;
		double hpMult = 1.0 + HP_PCT[hpLv] / 100.0;
		double defMult = 1.0 + DEF_PCT[defLv] / 100.0;

		int dmgMin = (int) Math.round(1000.0 * dmgMult * boost);
		int dmgMax = (int) Math.round(1500.0 * dmgMult * boost);
		double attackSpeed = 0.5 * atkMult;
		double health = 300_000.0 * hpMult * boost;
		double defencePct = 10.0 * defMult;

		return new TowerEstimate(true, "", null, dmgLv, atkLv, hpLv, defLv, auraLv, volleyLv, multiLv, minionsLv, dmgMin, dmgMax, attackSpeed, health, defencePct, boost, fit, readings, ecoBonuses);
	}

	private static TowerEstimate unknown(String reason, int[] scoreRange) {
		return new TowerEstimate(false, reason, scoreRange, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0.0, 0.0, 0.0, 1.0, "unknown", 0, Map.of());
	}

	private static int[] scoreRange(MapTerritory t) {
		if (t.defence() == null) {
			return null;
		}
		int idx = RATINGS.indexOf(t.defence());
		if (idx < 0) {
			return null;
		}
		int tier = Math.max(0, idx - (t.hq() ? 1 : 0));
		int ceiling = (t.hq() && "VERY_HIGH".equals(t.defence())) ? MAX_SCORE : (tier + 1 < RATING_FLOOR.length ? RATING_FLOOR[tier + 1] - 1 : MAX_SCORE);
		return new int[]{RATING_FLOOR[tier], ceiling};
	}

	private static int storageLevel(int limit, int base) {
		for (int i = 0; i < STORAGE_PCT.length; i++) {
			if (Math.round(base * (1.0 + STORAGE_PCT[i] / 100.0)) == limit) {
				return i;
			}
		}
		return -1;
	}

	private static int[] outputBonuses(MapResource resource, int[] efficiencyPct, String treasury) {
		if (resource == null || resource.generation() <= 0 || resource.base() <= 0) {
			return new int[]{0, 0};
		}
		double full = 1.0 + TerritoryMapData.treasuryBonusPct(treasury) / 100.0;
		double ratio = (double) resource.generation() / (double) resource.base();
		int bestEff = 0;
		int bestRate = 0;
		double bestMiss = Double.POSITIVE_INFINITY;
		for (int e = 0; e < efficiencyPct.length; e++) {
			for (int r = 0; r < RATE_SECONDS.length; r++) {
				double factor = ratio / ((1.0 + efficiencyPct[e] / 100.0) * ((double) CHUNK / (double) RATE_SECONDS[r]));
				if (factor > full * 1.02 || factor < 0.95) {
					continue;
				}
				double miss = Math.abs(full - factor);
				if (miss < bestMiss) {
					bestMiss = miss;
					bestEff = e;
					bestRate = r;
				}
			}
		}
		return new int[]{bestEff, bestRate};
	}

	private static Profile profile(MapTerritory t) {
		MapResource emeralds = t.resources().get(ResourceType.EMERALD);
		int materialLimit = 0;
		for (ResourceType m : MATERIALS) {
			MapResource mr = t.resources().get(m);
			if (mr == null) {
				return null;
			}
			materialLimit = Math.max(materialLimit, mr.limit());
		}
		int emeraldStorage = emeralds != null ? storageLevel(emeralds.limit(), 3000) : -1;
		int resourceStorage = storageLevel(materialLimit, 300);
		if (t.hq() || emeraldStorage < 0 || resourceStorage < 0) {
			return null;
		}

		int[] emeraldOutput = outputBonuses(emeralds, EFFICIENT_EMERALDS_PCT, t.treasury());
		MapResource activeMaterial = null;
		for (ResourceType m : MATERIALS) {
			MapResource mr = t.resources().get(m);
			if (mr != null && mr.generation() > 0) {
				activeMaterial = mr;
				break;
			}
		}
		int[] materialOutput = outputBonuses(activeMaterial, EFFICIENT_RESOURCES_PCT, t.treasury());

		int efficientResources = materialOutput[0];
		int resourceRate = materialOutput[1];
		int efficientEmeralds = emeraldOutput[0];
		int emeraldRate = emeraldOutput[1];

		Map<String, Integer> eco = new LinkedHashMap<>();
		if (resourceStorage > 0) {
			eco.put("Larger Resource Storage", resourceStorage);
		}
		if (emeraldStorage > 0) {
			eco.put("Larger Emerald Storage", emeraldStorage);
		}
		if (efficientResources > 0) {
			eco.put("Efficient Resources", efficientResources);
		}
		if (efficientEmeralds > 0) {
			eco.put("Efficient Emeralds", efficientEmeralds);
		}
		if (resourceRate > 0) {
			eco.put("Resource Rate", resourceRate);
		}
		if (emeraldRate > 0) {
			eco.put("Emerald Rate", emeraldRate);
		}

		// Order matches MATERIALS: ORE, WOOD, FISH, CROP
		int[] known = {EFFICIENT_EMERALDS_COST[efficientEmeralds], EMERALD_STORAGE_COST[emeraldStorage], 0, EMERALD_RATE_COST[emeraldRate]};
		boolean spendsEmeralds = resourceStorage > 0 || efficientResources > 0 || resourceRate > 0;
		return new Profile(Collections.unmodifiableMap(eco), known, RATE_SECONDS[resourceRate], RATE_SECONDS[emeraldRate], spendsEmeralds);
	}

	private static LocalPhaseInfo localPhaseInfo(TowerObservation o, Profile p) {
		if (p.spendsEmeralds()) {
			return new LocalPhaseInfo(o.phase(), -1.0, CHUNK);
		}
		MapResource em = o.resources().get(ResourceType.EMERALD);
		if (em == null || em.generation() <= 0 || stalled(em)) {
			return new LocalPhaseInfo(o.phase(), -1.0, CHUNK);
		}
		int emRate = p.emeraldRate();
		double sEm = (3600.0 * em.stored()) / em.generation();
		if (sEm < 0.0 || sEm >= 60.0) {
			return new LocalPhaseInfo(o.phase(), -1.0, emRate);
		}
		double emChunk = emRate * Math.round(sEm / emRate);
		if (Math.abs(emChunk - o.phase()) > 12.0) {
			return new LocalPhaseInfo(o.phase(), -1.0, emRate);
		}
		double sub = o.phase() - emRate * Math.floor(o.phase() / emRate);
		return new LocalPhaseInfo(Math.min(58.5, Math.max(0.0, emChunk + sub)), emChunk, emRate);
	}

	private static double refineLocalPhase(TowerObservation o, Profile p) {
		LocalPhaseInfo info = localPhaseInfo(o, p);
		double basePhase = info.phase();
		double lo = Math.max(0.0, info.emChunk() >= 0.0 ? info.emChunk() : basePhase - 3.0);
		double hi = Math.min(58.5, info.emChunk() >= 0.0 ? info.emChunk() + info.emRate() - 0.125 : basePhase + 3.0);
		double baseErr = 0.0;
		int activeCount = 0;
		for (int mi = 0; mi < MATERIALS.length; mi++) {
			MapResource r = o.resources().get(MATERIALS[mi]);
			if (r == null || stalled(r) || (r.stored() == 0 && r.generation() == 0)) {
				continue;
			}
			activeCount++;
			AbsReading ms = measure(r, basePhase, 0.0, p.rate(), p.known()[mi]);
			baseErr += Math.min(9.0, bestCostError(mi, ms.minUpkeep(), ms.maxUpkeep(), ms.sigma(), p.known()[mi]));
		}
		if (activeCount < 2) {
			return basePhase;
		}
		double bestP = basePhase;
		double bestErr = Double.POSITIVE_INFINITY;
		for (double cand = lo; cand <= hi + 1e-9; cand += 0.25) {
			double diff = cand - basePhase;
			double err = 0.05 * diff * diff;
			for (int mi = 0; mi < MATERIALS.length; mi++) {
				MapResource r = o.resources().get(MATERIALS[mi]);
				if (r == null || stalled(r) || (r.stored() == 0 && r.generation() == 0)) {
					continue;
				}
				AbsReading ms = measure(r, cand, 0.0, p.rate(), p.known()[mi]);
				err += Math.min(9.0, bestCostError(mi, ms.minUpkeep(), ms.maxUpkeep(), ms.sigma(), p.known()[mi]));
			}
			if (err < bestErr) {
				bestErr = err;
				bestP = cand;
			}
		}
		return (bestErr / activeCount < 0.5 && bestErr < baseErr - 0.25) ? bestP : basePhase;
	}

	private static boolean stalled(MapResource r) {
		return r.limit() > 0 && r.stored() >= r.limit();
	}

	private static AbsReading measureAtChunks(MapResource r, double phase, double phaseError, double produced, int known) {
		double left = 60.0 - phase;
		double prodExact = (r.generation() * produced) / 3600.0;
		double prodFloor = Math.floor(prodExact + 1e-6);
		boolean isFlooredZero = r.stored() <= prodFloor;
		double minUpkeep = isFlooredZero ? 0.0 : (3600.0 * (r.stored() + 0.5 - prodExact)) / left;
		double maxUpkeep = isFlooredZero ? (3600.0 * (prodFloor + 1.0 - prodExact)) / left : minUpkeep;
		double upkeep = minUpkeep;
		double a = (0.5 * 3600.0) / left;
		double b = (Math.abs(upkeep) * phaseError) / left;
		double c = (r.generation() * phaseError) / left;
		double d = 0.02 * Math.abs(upkeep - known);
		double sigma = Math.sqrt(a * a + b * b + c * c + d * d) + 25.0;
		return new AbsReading(upkeep, minUpkeep, maxUpkeep, sigma);
	}

	private static AbsReading measure(MapResource r, double phase, double phaseError, int rate, int known) {
		double produced = rate * Math.floor(phase / rate + 1e-6);
		return measureAtChunks(r, phase, phaseError, produced, known);
	}

	private static double readingDiff(double predicted, double minUpkeep, double maxUpkeep) {
		if (predicted < minUpkeep) {
			return minUpkeep - predicted;
		}
		if (predicted > maxUpkeep) {
			return predicted - maxUpkeep;
		}
		return 0.0;
	}

	private static DeltaReading measureDelta(MapResource r1, double phase1, MapResource r2, double phase2, int rate, int known) {
		double dt = phase2 - phase1;
		double dProd = rate * (Math.floor(phase2 / rate + 1e-6) - Math.floor(phase1 / rate + 1e-6));
		double upkeep = (r1.generation() * dProd - 3600.0 * (r2.stored() - r1.stored())) / dt;
		double phaseErr = 0.35 * Math.sqrt(2.0);
		double a = (Math.sqrt(0.5) * 3600.0) / dt;
		double b = (Math.abs(upkeep) * phaseErr) / dt;
		double c = (r1.generation() * phaseErr) / dt;
		double d = 0.02 * Math.abs(upkeep - known);
		double sigma = Math.sqrt(a * a + b * b + c * c + d * d) + 25.0;
		return new DeltaReading(upkeep, sigma, dt);
	}

	private static void accumulateCostError(double[] errors, AbsReading item, int known, int[] bonusCosts) {
		for (int u = 0; u < UPGRADE_COST.length; u++) {
			for (int b = 0; b < bonusCosts.length; b++) {
				double predicted = UPGRADE_COST[u] + bonusCosts[b] + known;
				double diff = readingDiff(predicted, item.minUpkeep(), item.maxUpkeep()) / item.sigma();
				double err = diff * diff;
				if (item.alt() != null) {
					double altDiff = readingDiff(predicted, item.alt().minUpkeep(), item.alt().maxUpkeep()) / item.alt().sigma();
					err = Math.min(err, altDiff * altDiff + 0.35);
				}
				errors[u * bonusCosts.length + b] += err;
			}
		}
	}

	private static double bestCostError(int matIndex, double minUpkeep, double maxUpkeep, double sigma, int known) {
		double best = Double.POSITIVE_INFINITY;
		for (int upgrade : UPGRADE_COST) {
			for (int bonus : TOWER_BONUS_COST[matIndex]) {
				double diff = readingDiff(upgrade + bonus + known, minUpkeep, maxUpkeep) / sigma;
				best = Math.min(best, diff * diff);
			}
		}
		return best;
	}

	private static int bonusScore(int matIndex, int level) {
		if (level <= 0) {
			return 0;
		}
		return switch (matIndex) {
			case 0 -> 3 + level; // ORE -> volley
			case 3 -> 5 + level; // CROP -> aura
			default -> 0;
		};
	}

	private static int ownedWithin(MapTerritory start, Map<String, MapTerritory> byName, int hops) {
		if (start.guild() == null) {
			return 0;
		}
		String owner = start.guild().uuid();
		Set<String> seen = new HashSet<>();
		seen.add(start.name());
		Deque<MapTerritory> frontier = new ArrayDeque<>();
		frontier.add(start);
		for (int hop = 0; hop < hops; hop++) {
			int size = frontier.size();
			for (int i = 0; i < size; i++) {
				MapTerritory current = frontier.poll();
				if (current == null) {
					continue;
				}
				for (String name : current.links()) {
					MapTerritory other = byName.get(name);
					if (other != null && seen.add(name)) {
						frontier.add(other);
					}
				}
			}
		}
		int owned = 0;
		for (String name : seen) {
			if (!name.equals(start.name())) {
				MapTerritory other = byName.get(name);
				if (other != null && other.guild() != null && owner.equals(other.guild().uuid())) {
					owned++;
				}
			}
		}
		return owned;
	}

	private static double boostFor(MapTerritory t, Map<String, MapTerritory> byName) {
		double links = 1.0 + 0.3 * ownedWithin(t, byName, 1);
		return t.hq() ? links * (1.5 + 0.25 * ownedWithin(t, byName, 3)) : links;
	}
}
