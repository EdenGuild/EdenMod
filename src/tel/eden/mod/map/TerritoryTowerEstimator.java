package tel.eden.mod.map;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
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

	public record TowerObservation(double phase, Map<ResourceType, MapResource> resources) {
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
	private static final int MAX_SCORE = 11 * 4 + 8 + 8;
	private static final double OFF_RATING = 4.0;
	private static final int CHUNK = 4;

	private record Profile(Map<String, Integer> bonuses, int[] known, int rate) {
	}

	private record Option(double error, int upgrade, int bonus) {
	}

	private record Pick(double error, int[] upgrades, int[] bonuses) {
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
					double[] m = measure(r, phase, 0.0, p.rate(), p.known()[mi]);
					error += Math.min(9.0, bestCostError(mi, m[0], m[1], p.known()[mi]));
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
		boolean hasEarly = false;
		boolean hasVeryEarly = false;
		if (observations != null) {
			for (TowerObservation o : observations) {
				MapResource em = o.resources().get(ResourceType.EMERALD);
				int stored = em != null ? em.stored() : 0;
				int limit = em != null ? em.limit() : 1;
				if (o.phase() <= 50.0 && stored < limit) {
					usable.add(o);
					if (o.phase() <= 45.0) {
						hasEarly = true;
					}
					if (o.phase() <= 25.0) {
						hasVeryEarly = true;
					}
				}
			}
		}
		if (!hasEarly) {
			return unknown("Waiting for a reading taken early in the resource minute; one usually arrives within a few minutes.", score);
		}

		int measured = 0;
		boolean unmeasured = false;
		List<Map<Integer, Option>> options = new ArrayList<>(MATERIALS.length);
		for (int mi = 0; mi < MATERIALS.length; mi++) {
			ResourceType mat = MATERIALS[mi];
			int[] bonusCosts = TOWER_BONUS_COST[mi];
			double[] errors = new double[UPGRADE_COST.length * bonusCosts.length];
			int reads = 0;
			for (TowerObservation o : usable) {
				MapResource r = o.resources().get(mat);
				if (r == null || stalled(r)) {
					continue;
				}
				reads++;
				double[] m = measure(r, o.phase(), 0.35, p.rate(), p.known()[mi]);
				double upkeep = m[0];
				double sigma = m[1];
				for (int u = 0; u < UPGRADE_COST.length; u++) {
					for (int b = 0; b < bonusCosts.length; b++) {
						double predicted = UPGRADE_COST[u] + bonusCosts[b] + p.known()[mi];
						double diff = (predicted - upkeep) / sigma;
						errors[u * bonusCosts.length + b] += diff * diff;
					}
				}
			}
			measured += reads;
			if (reads == 0) {
				unmeasured = true;
			}
			Map<Integer, Option> byScore = new HashMap<>();
			for (int u = 0; u < UPGRADE_COST.length; u++) {
				for (int b = 0; b < bonusCosts.length; b++) {
					double error = errors[u * bonusCosts.length + b] + (b > 0 ? 0.1 : 0.0);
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
		String fit = rms > 2.5 ? "poor" : (rms > 1.2 || unmeasured || !hasVeryEarly ? "rough" : "good");
		return buildEstimate(dmgLv, atkLv, hpLv, defLv, auraLv, volleyLv, multiLv, minionsLv, boost, fit, usable.size(), p.bonuses());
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
		return new Profile(Collections.unmodifiableMap(eco), known, RATE_SECONDS[resourceRate]);
	}

	private static boolean stalled(MapResource r) {
		return r.limit() > 0 && r.stored() >= r.limit();
	}

	private static double[] measure(MapResource r, double phase, double phaseError, int rate, int known) {
		double left = 60.0 - phase;
		double produced = rate * Math.floor(phase / rate + 1e-6);
		double upkeep = (3600.0 * (r.stored() + 0.5) - r.generation() * produced) / left;
		double a = (0.5 * 3600.0) / left;
		double b = (upkeep * phaseError) / left;
		double c = (r.generation() * phaseError) / left;
		double d = 0.02 * Math.abs(upkeep - known);
		double sigma = Math.sqrt(a * a + b * b + c * c + d * d) + 25.0;
		return new double[]{upkeep, sigma};
	}

	private static double bestCostError(int matIndex, double upkeep, double sigma, int known) {
		double best = Double.POSITIVE_INFINITY;
		for (int upgrade : UPGRADE_COST) {
			for (int bonus : TOWER_BONUS_COST[matIndex]) {
				double diff = (upgrade + bonus + known - upkeep) / sigma;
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
			case 0 -> 2 + 2 * level; // ORE -> volley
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
