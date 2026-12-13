package tel.eden.mod.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.gui.TerritoryUpgradeGuideOverlay;
import tel.eden.mod.map.TerritoryManagementSession.ApplyState;
import tel.eden.mod.map.TerritoryManagementSession.ConnectionType;
import tel.eden.mod.map.TerritoryManagementSession.InfoMode;
import tel.eden.mod.map.TerritoryManagementSession.ManagedTerritory;
import tel.eden.mod.map.TerritoryManagementSession.UpgradeCost;
import tel.eden.mod.map.TerritoryMapData.MapResource;
import tel.eden.mod.map.TerritoryMapData.MapTerritory;
import tel.eden.mod.map.TerritoryMapData.ResourceType;
import tel.eden.mod.war.eco.TerritoryGuideController;
import tel.eden.mod.war.eco.TerritoryPreset;
import tel.eden.mod.war.eco.TerritoryPreset.TerritoryLoadout;

class TerritoryManagementSessionTest {

	private static final List<String> VIEW_LORE = List.of("Left-Click to view territory");
	private static final List<String> SELECT_LORE = List.of("Click to Select");

	@Test
	void testSlotConstantsAndTitleMatching() {
		assertEquals(0, TerritoryManagementSession.SLOT_APPLY);
		assertEquals(9, TerritoryManagementSession.SLOT_PREV_PAGE);
		assertEquals(18, TerritoryManagementSession.SLOT_BACK);
		assertEquals(27, TerritoryManagementSession.SLOT_NEXT_PAGE);
		assertEquals(36, TerritoryManagementSession.SLOT_LOADOUTS);

		assertTrue(TerritoryManagementSession.isManagementTitle("Eden: Territories"));
		assertTrue(TerritoryManagementSession.isManagementTitle("Select Territories"));
		assertTrue(TerritoryManagementSession.isSelectionTitle("Select Territories"));
		assertFalse(TerritoryManagementSession.isSelectionTitle("Eden: Territories"));
		assertFalse(TerritoryManagementSession.isManagementTitle("Eden: Manage"));
		assertFalse(TerritoryManagementSession.isManagementTitle("Eden's Territory Loadouts"));
		assertFalse(TerritoryManagementSession.isManagementTitle("Ragni: Upgrades"));
		assertFalse(TerritoryManagementSession.isManagementTitle(null));
	}

	@Test
	void testAbsoluteAndRelativeSlotRoundTripAcrossPages() {
		for (int page = 0; page < 3; page++) {
			for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
				if (!TerritoryManagementSession.isTerritoryGridSlot(slot)) {
					continue;
				}
				int abs = TerritoryManagementSession.absoluteSlot(page, slot);
				assertEquals(page, TerritoryManagementSession.pageOfAbsoluteSlot(abs));
				assertEquals(slot, TerritoryManagementSession.relativeSlot(page, abs));
			}
		}
	}

	@Test
	void testParseTerritoryLoreFooterGateAndStyledLines() {
		// Non-territory chest filler (e.g. "Guild Output" with no view/select footer line) MUST be ignored.
		assertNull(TerritoryManagementSession.parseTerritoryItem(0, "Guild Output", List.of("+9000 Emeralds per Hour"), false, null));
		assertNull(TerritoryManagementSession.parseTerritoryItem(0, "Detlas", List.of(), false, null));

		// Styled lore matching Wynntils TerritoryAnnotator
		List<String> lore = List.of("\u00A7a+18000 Emeralds per Hour", "\u00A7f\u24b7 +7200 Ore per Hour", "\u00A7a1250/3000 stored", "\u00A7f\u24b7 150/300 stored", "\u00A76\u24b8 60/300 stored", "\u00A7b\u24c0 120/300 stored", "\u00A7e\u24bf 180/300 stored", "\u00A7d\u2726 Treasury Bonus: \u00A7f22.5%", "\u00A7c- \u00A77No route to HQ", "\u00A7d- \u00A77Damage\u00A78 [Lv. 5]", "\u00A7d- \u00A77Attack\u00A78 [Lv. 4]", "\u00A7d- \u00A77Emerald Seeking\u00A78 [Lv. 2]", "\u00A7d- \u00A77Tower Multi-Attacks\u00A78 [Lv. 1]", "\u00A77Territory Defences: High", "\u00A7cClick to Unselect");

		ManagedTerritory parsed = TerritoryManagementSession.parseTerritoryItem(12, "[!] Ragni (HQ)", lore, false, null);
		assertNotNull(parsed);
		assertEquals("Ragni", parsed.name());
		assertEquals("R", parsed.shortName());
		assertTrue(parsed.hq());
		assertTrue(parsed.selected());
		// total = 5 + 4 = 9; no aura (-5), no volley (-3) => 1 => "LOW" per Wynntils cutoff [-2, 11)
		assertEquals("LOW", parsed.defenceTier());
		assertEquals(22.5f, parsed.treasuryBonusPct(), 0.01f);
		assertEquals("MEDIUM", TerritoryManagementSession.treasuryTier(parsed.treasuryBonusPct()));
		assertEquals(18000, parsed.generators().get(ResourceType.EMERALD));
		assertEquals(7200, parsed.generators().get(ResourceType.ORE));
		assertTrue(parsed.doubleEmeralds());
		assertTrue(parsed.doubleResource());
		assertEquals(List.of(ResourceType.ORE), parsed.materialResources());
		assertEquals(1250, parsed.storage().get(ResourceType.EMERALD)[0]);
		assertEquals(3000, parsed.storage().get(ResourceType.EMERALD)[1]);
		assertEquals(150, parsed.storage().get(ResourceType.ORE)[0]);
		assertEquals(60, parsed.storage().get(ResourceType.WOOD)[0]);
		assertEquals(120, parsed.storage().get(ResourceType.FISH)[0]);
		assertEquals(180, parsed.storage().get(ResourceType.CROP)[0]);
		assertEquals(List.of("No route to HQ"), parsed.alerts());
		assertEquals(5, parsed.loadout().damage());
		assertEquals(4, parsed.loadout().attack());
		assertEquals(2, parsed.loadout().bonus("Emerald Seeking"));

		// Check upkeep costs match Wynntils tables:
		// Damage Lv5 = 2400 Ore, Attack Lv4 = 1200 Crops, Multi-Attack Lv1 = 4800 Fish, Emerald Seeking Lv2 = 800 Wood
		TerritoryManagementSession session = new TerritoryManagementSession("Select Territories");
		session.setNavigationForTesting(false, false, ApplyState.UNCONFIRMED);
		session.ingestSlotForTesting(2, "[!] Ragni (HQ)", lore, false);
		assertEquals(2400L, session.overallUsage(ResourceType.ORE));
		assertEquals(1200L, session.overallUsage(ResourceType.CROP));
		assertEquals(4800L, session.overallUsage(ResourceType.FISH));
		assertEquals(800L, session.overallUsage(ResourceType.WOOD));
		assertEquals(0L, session.overallUsage(ResourceType.EMERALD));
		assertEquals(18000L, session.overallProduction(ResourceType.EMERALD));
		assertEquals(1250L, session.overallStorage(ResourceType.EMERALD)[0]);
		assertEquals(3000L, session.overallStorage(ResourceType.EMERALD)[1]);
		assertEquals(4800L, UpgradeCost.TOWER_MULTI_ATTACKS.costForLevel(1));
	}

	@Test
	void testDefenseDifficultyFormulaAndWynntilsColors() {
		// No upgrades: -5 (no aura) - 3 (no volley) = -8 < -2 => VERY_LOW
		assertEquals("VERY_LOW", TerritoryManagementSession.computeDefenseDifficulty(Map.of()));
		// Aura 1 + Volley 1 = 2 in [-2, 11) => LOW
		assertEquals("LOW", TerritoryManagementSession.computeDefenseDifficulty(Map.of("Tower Aura", 1, "Tower Volley", 1)));
		// 5+4+5+5+1+3 = 23 => HIGH (cutoff < 23 is MEDIUM, >= 23 is HIGH)
		assertEquals("MEDIUM", TerritoryManagementSession.computeDefenseDifficulty(Map.of("Damage", 4, "Attack", 4, "Health", 5, "Defence", 5, "Tower Aura", 1, "Tower Volley", 3)));
		assertEquals("HIGH", TerritoryManagementSession.computeDefenseDifficulty(Map.of("Damage", 5, "Attack", 4, "Health", 5, "Defence", 5, "Tower Aura", 1, "Tower Volley", 3)));
		// 10+10+10+10+1+0-3 = 38 => HIGH; 11+11+10+10+1+1 = 44 => VERY_HIGH
		assertEquals("VERY_HIGH", TerritoryManagementSession.computeDefenseDifficulty(Map.of("Damage", 11, "Attack", 11, "Health", 10, "Defence", 10, "Tower Aura", 1, "Tower Volley", 1)));

		assertEquals(0xFF2EE6E6, TerritoryManagementSession.hsvToArgb(0.5f, 0.8f, 0.9f, 255));
		// Negative hue wraps modulo 1 cleanly
		assertEquals(TerritoryManagementSession.hsvToArgb(0.75f, 0.8f, 0.9f, 255), TerritoryManagementSession.hsvToArgb(-0.25f, 0.8f, 0.9f, 255));

		float z20 = TerritoryManagementSession.wynntilsZoomScale(20f, 2.0);
		float z60 = TerritoryManagementSession.wynntilsZoomScale(60f, 2.0);
		assertTrue(z60 > z20 && z20 > 0f);
		assertEquals(1.03f, z60, 0.05f);
	}

	@Test
	void testConnectionBfs() {
		ManagedTerritory hq = TerritoryManagementSession.parseTerritoryItem(0, "Detlas (HQ)", VIEW_LORE, false, null);
		ManagedTerritory neighbor = TerritoryManagementSession.parseTerritoryItem(1, "Nemract", VIEW_LORE, false, null);
		ManagedTerritory hop2 = TerritoryManagementSession.parseTerritoryItem(2, "Selchar", VIEW_LORE, false, null);
		ManagedTerritory island = TerritoryManagementSession.parseTerritoryItem(3, "Ahmsord", VIEW_LORE, false, null);

		Map<String, Set<String>> adj = Map.of("detlas", Set.of("nemract"), "nemract", Set.of("detlas", "selchar"), "selchar", Set.of("nemract"), "ahmsord", Set.of());
		Map<String, ConnectionType> conns = TerritoryManagementSession.computeConnections(List.of(hq, neighbor, hop2, island), adj);
		assertEquals(ConnectionType.HEADQUARTERS, conns.get("detlas"));
		assertEquals(ConnectionType.DIRECT_HQ, conns.get("nemract"));
		assertEquals(ConnectionType.CONNECTED, conns.get("selchar"));
		assertEquals(ConnectionType.DISCONNECTED, conns.get("ahmsord"));

		Map<String, Integer> dists = TerritoryManagementSession.computeHqDistances(List.of(hq, neighbor, hop2, island), adj);
		assertEquals(0, dists.get("detlas"));
		assertEquals(1, dists.get("nemract"));
		assertEquals(2, dists.get("selchar"));
		assertNull(dists.get("ahmsord"));
		assertEquals("0:00", TerritoryManagementSession.formatTravelTime(dists.get("detlas")));
		assertEquals("1:00", TerritoryManagementSession.formatTravelTime(dists.get("nemract")));
		assertEquals("2:00", TerritoryManagementSession.formatTravelTime(dists.get("selchar")));
		assertEquals("No route", TerritoryManagementSession.formatTravelTime(dists.get("ahmsord")));
	}

	@Test
	void testMultiPageAutoScanAndCrossPageManageAndSelectionClicks() {
		// 1. Normal mode: 2 pages, click territory back on page 0 while currently on page 1
		TerritoryManagementSession normal = new TerritoryManagementSession("Eden: Territories");
		List<Integer> clicks = new ArrayList<>();
		normal.setNavigationForTesting(false, true, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (!TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				continue;
			}
			normal.ingestSlotForTesting(slot, slot == 2 ? "Ragni (HQ)" : "Terr-" + slot, List.of("+100 Emeralds per Hour", "Left-Click to view territory"), false);
		}
		assertFalse(normal.isInitialLoadFinished());
		for (long t = 0; t <= TerritoryManagementSession.NORMAL_POLL_DELAY_TICKS; t++) {
			normal.tick(t, clicks::add);
		}
		assertEquals(List.of(TerritoryManagementSession.SLOT_NEXT_PAGE), clicks);
		assertEquals(1, normal.currentPage());

		normal.setNavigationForTesting(true, false, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (!TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				continue;
			}
			normal.ingestSlotForTesting(slot, slot == 2 ? "Detlas" : null, VIEW_LORE, false);
		}
		assertTrue(normal.isInitialLoadFinished());

		clicks.clear();
		normal.requestTerritoryClick("Ragni", clicks::add);
		assertEquals(List.of(TerritoryManagementSession.SLOT_PREV_PAGE), clicks);
		assertEquals(0, normal.currentPage());
		normal.tick(10L, clicks::add);
		assertEquals(List.of(TerritoryManagementSession.SLOT_PREV_PAGE), clicks);

		normal.setNavigationForTesting(false, true, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (!TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				continue;
			}
			normal.ingestSlotForTesting(slot, slot == 2 ? "Ragni (HQ)" : "Terr-" + slot, VIEW_LORE, false);
		}
		normal.tick(11L, clicks::add);
		assertEquals(List.of(TerritoryManagementSession.SLOT_PREV_PAGE, 2), clicks);

		// 2. Selection mode: queued cross-page toggles prefer current page first, then page back
		TerritoryManagementSession select = new TerritoryManagementSession("Select Territories");
		select.setNavigationForTesting(false, true, ApplyState.UNCONFIRMED);
		select.ingestSlotForTesting(2, "Ragni (HQ)", SELECT_LORE, false);
		for (int slot = 3; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				select.ingestSlotForTesting(slot, null, SELECT_LORE, false);
			}
		}
		List<Integer> selClicks = new ArrayList<>();
		for (long t = 0; t <= TerritoryManagementSession.SELECTION_POLL_DELAY_TICKS; t++) {
			select.tick(t, selClicks::add);
		}
		assertEquals(1, select.currentPage());
		select.setNavigationForTesting(true, false, ApplyState.UNCONFIRMED);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				select.ingestSlotForTesting(slot, slot == 3 ? "Detlas" : null, SELECT_LORE, false);
			}
		}
		assertTrue(select.isInitialLoadFinished());
		assertEquals(ApplyState.UNCONFIRMED, select.applyState());

		selClicks.clear();
		select.requestTerritoryClick("Detlas", selClicks::add);
		select.requestTerritoryClick("Ragni", selClicks::add);
		assertEquals(List.of(3), selClicks);
		select.ingestSlotForTesting(3, "Detlas", List.of("Click to Unselect"), true);
		select.tick(25L, selClicks::add);
		assertEquals(List.of(3, TerritoryManagementSession.SLOT_PREV_PAGE), selClicks);
		assertEquals(0, select.currentPage());
	}

	/** Picking a territory on page 1 after scanning both pages must click it, not page back and forth. */
	@Test
	void testSelectingOnAnEarlierPageDoesNotRestartThePageScan() {
		TerritoryManagementSession select = new TerritoryManagementSession("Select Territories");
		List<Integer> clicks = new ArrayList<>();
		int[] serverPage = {0};
		sendSelectPage(select, 0);
		for (long t = 0; t < 200; t++) {
			if (t == 50) {
				assertTrue(select.isInitialLoadFinished());
				clicks.clear();
				select.requestTerritoryClick("Ragni", clicks::add);
			}
			int before = clicks.size();
			select.tick(t, clicks::add);
			for (int slot : List.copyOf(clicks.subList(t == 50 ? 0 : before, clicks.size()))) {
				if (slot == TerritoryManagementSession.SLOT_NEXT_PAGE) {
					serverPage[0]++;
				} else if (slot == TerritoryManagementSession.SLOT_PREV_PAGE) {
					serverPage[0]--;
				}
				sendSelectPage(select, serverPage[0]);
			}
		}
		assertEquals(List.of(TerritoryManagementSession.SLOT_PREV_PAGE, 2), clicks);
		assertTrue(select.isInitialLoadFinished());
	}

	private static void sendSelectPage(TerritoryManagementSession session, int page) {
		session.setNavigationForTesting(page > 0, page == 0, ApplyState.UNCONFIRMED);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				String name = page == 0 ? (slot == 2 ? "Ragni" : "Terr-" + slot) : (slot == 2 ? "Detlas" : null);
				session.ingestSlotForTesting(slot, name, SELECT_LORE, false);
			}
		}
	}

	@Test
	void testRewindFromPage2AndLateNextPage() {
		// Rewind-to-Page-0 when Wynncraft opens directly on Page 2 (hasPrevPage == true)
		TerritoryManagementSession reopened = new TerritoryManagementSession("Eden: Territories");
		reopened.setNavigationForTesting(true, false, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				reopened.ingestSlotForTesting(slot, slot == 2 ? "Cinfras" : null, VIEW_LORE, false);
			}
		}
		assertFalse(reopened.isInitialLoadFinished());
		List<Integer> clicks = new ArrayList<>();
		for (long t = 0; t <= TerritoryManagementSession.NORMAL_POLL_DELAY_TICKS; t++) {
			reopened.tick(t, clicks::add);
		}
		assertEquals(List.of(TerritoryManagementSession.SLOT_PREV_PAGE), clicks);

		// Arrived at Page 0 with Next Page -> clears temp items and scans forward cleanly
		reopened.setNavigationForTesting(false, true, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				reopened.ingestSlotForTesting(slot, slot == 2 ? "Ragni (HQ)" : null, VIEW_LORE, false);
			}
		}
		clicks.clear();
		for (long t = 10L; t <= 10L + TerritoryManagementSession.NORMAL_POLL_DELAY_TICKS + 1L; t++) {
			reopened.tick(t, clicks::add);
		}
		assertEquals(List.of(TerritoryManagementSession.SLOT_NEXT_PAGE), clicks);
		reopened.setNavigationForTesting(true, false, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				reopened.ingestSlotForTesting(slot, slot == 2 ? "Cinfras" : null, VIEW_LORE, false);
			}
		}
		assertTrue(reopened.isInitialLoadFinished());
		assertEquals(0, reopened.byKey("Ragni").absSlot());
		assertEquals(35, reopened.byKey("Cinfras").absSlot());

		// Empty initial snapshot + late Next Page indicator on page 0
		TerritoryManagementSession lateNext = new TerritoryManagementSession("Eden: Territories");
		lateNext.onContainerContent(Collections.nCopies(TerritoryManagementSession.CONTAINER_SLOTS, null));
		assertFalse(lateNext.isInitialLoadFinished());
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				lateNext.ingestSlotForTesting(slot, slot < 20 ? "Terr-" + slot : null, VIEW_LORE, false);
			}
		}
		lateNext.setNavigationForTesting(false, true, ApplyState.NONE);
		assertFalse(lateNext.isInitialLoadFinished());
	}

	@Test
	void testModeColorsShortNameAndCanonicalNameCache() {
		assertEquals("RO", TerritoryManagementSession.shortName("Ragni Outskirts"));
		assertEquals("D", TerritoryManagementSession.shortName("Detlas"));
		assertEquals("", TerritoryManagementSession.shortName("  "));

		List<String> lore = List.of("\u24b7 +3600 Ore per Hour", "\u24b8 +1800 Wood per Hour", "- Damage [Lv. 5]", "- Attack [Lv. 5]", "- Health [Lv. 5]", "- Defence [Lv. 5]", "- Tower Aura [Lv. 1]", "- Tower Volley [Lv. 3]", "- Tower Multi-Attacks [Lv. 1]", "- Emerald Seeking [Lv. 2]", "- Efficient Emeralds [Lv. 1]", "✦ Treasury Bonus: 22.5%", "Left-Click to view territory");
		ManagedTerritory terr = TerritoryManagementSession.parseTerritoryItem(5, "Almuj City", lore, false, null);
		assertNotNull(terr);
		// Damage (2400) + Volley (800) + Efficient Emeralds (2000) = 5200 Ore; Defence (2400) + Multi (4800) = 7200 Fish; Health (2400) + Emerald Seek (800) = 3200 Wood
		assertEquals(5200L, TerritoryManagementSession.territoryUsage(terr, ResourceType.ORE));
		assertEquals(7200L, TerritoryManagementSession.territoryUsage(terr, ResourceType.FISH));
		assertEquals(3200L, TerritoryManagementSession.territoryUsage(terr, ResourceType.WOOD));

		// Defense mode: HIGH (red 0xFFFF5555) + Multi-Attacks cyan (0xFF2EE6E6)
		assertEquals(List.of(0xFFFF5555, 0xFF2EE6E6), TerritoryManagementSession.modeColors(terr, InfoMode.DEFENSE));
		// Production mode: emerald upgrade green + grey/unused? Here EmeraldUp > 0, ResUp == 0
		assertEquals(List.of(TerritoryManagementSession.hsvToArgb(1f / 3f, 0.8f, 0.9f, 255)), TerritoryManagementSession.modeColors(terr, InfoMode.PRODUCTION));
		// Seeking mode: Emerald Seeking green
		assertEquals(List.of(TerritoryManagementSession.hsvToArgb(1f / 3f, 0.8f, 0.9f, 255)), TerritoryManagementSession.modeColors(terr, InfoMode.SEEKING));
		// Treasury mode: 1 color
		assertEquals(1, TerritoryManagementSession.modeColors(terr, InfoMode.TREASURY).size());

		// Canonical lookup cache preserves preset casing across repeated calls
		TerritoryPreset preset = new TerritoryPreset("test", "", Set.of(), Map.of("Ragni Outskirts", TerritoryLoadout.ZERO));
		TerritoryGuideController.setActivePreset(preset);
		try {
			assertEquals("Ragni Outskirts", TerritoryGuideController.canonicalTerritoryName("ragni outskirts (HQ)"));
			assertEquals("Ragni Outskirts", TerritoryGuideController.canonicalTerritoryName("RAGNI OUTSKIRTS"));
			assertEquals("Unknown Peak", TerritoryGuideController.canonicalTerritoryName("Unknown Peak"));
		} finally {
			TerritoryGuideController.reset();
		}
	}

	@Test
	void testInvisibleCharsAlertPrefixAndExactCasePreservation() {
		assertEquals("Fallen Village", TerritoryManagementSession.cleanHoverName("\u200C[!] Fallen Village"));
		assertEquals("Cinfras", TerritoryManagementSession.cleanHoverName("\uE000Cinfras"));
		assertEquals("Detlas (HQ)", TerritoryManagementSession.cleanHoverName("\uFEFF[ ! ] Detlas (HQ)"));

		ManagedTerritory fv = TerritoryManagementSession.parseTerritoryItem(0, "\u200C[!] Fallen Village", VIEW_LORE, false, null);
		assertNotNull(fv);
		assertEquals("Fallen Village", fv.name());
		assertEquals("FV", fv.shortName());

		ManagedTerritory cinfras = TerritoryManagementSession.parseTerritoryItem(1, "\uE001Cinfras", VIEW_LORE, false, null);
		assertNotNull(cinfras);
		assertEquals("Cinfras", cinfras.name());
		assertEquals("C", cinfras.shortName());

		ManagedTerritory pathToLight = TerritoryManagementSession.parseTerritoryItem(2, "Path to Light", VIEW_LORE, false, null);
		assertNotNull(pathToLight);
		assertEquals("Path to Light", pathToLight.name());
		assertEquals("PtL", pathToLight.shortName());
		assertEquals(TerritoryManagementSession.normalizeKey("Ragni\u2019s North Entrance"), TerritoryManagementSession.normalizeKey("Ragni's North Entrance"));

		// Wynncraft custom-font spacers (\u00C0, \u00C0\u00C0\u00C0, \u058E) and smart apostrophes (\u2019)
		assertEquals("Thanos", TerritoryManagementSession.cleanHoverName("\u00C0Thanos"));
		assertEquals("T", TerritoryManagementSession.shortName("\u00C0Thanos"));
		assertEquals("Cinfras Outskirts", TerritoryManagementSession.cleanHoverName("\u00C0Cinfras Outskirts"));
		assertEquals("CO", TerritoryManagementSession.shortName("\u00C0Cinfras Outskirts"));
		assertEquals("Fallen Village", TerritoryManagementSession.cleanHoverName("[!] \u00C0Fallen Village"));
		assertEquals("FV", TerritoryManagementSession.shortName("[!] \u00C0Fallen Village"));
		assertEquals("Ragni's North Entrance", TerritoryManagementSession.cleanHoverName("Ragni\u2019s North Entrance"));
		assertEquals("RNE", TerritoryManagementSession.shortName("Ragni\u2019s North Entrance"));
		assertEquals("Thanos", TerritoryManagementSession.cleanHoverName("\u00C0\u00C0\u00C0Thanos\u058E"));

		// Lore lines with \u00C0 / \u058E still parse generators, upgrades, and alerts
		List<String> dirtyLore = List.of("\u00C0\u24b7 +3600 Ore per Hour", "- Damage [Lv. 2]\u058E", "\u00C0- No\u2019 Link Alert", "Left-Click to view territory");
		ManagedTerritory dirtyLoreTerr = TerritoryManagementSession.parseTerritoryItem(4, "\u00C0\u00C0\u00C0Thanos\u058E", dirtyLore, false, null);
		assertNotNull(dirtyLoreTerr);
		assertEquals("Thanos", dirtyLoreTerr.name());
		assertEquals(3600, dirtyLoreTerr.generators().get(ResourceType.ORE));
		assertEquals(2, dirtyLoreTerr.upgrades().get("Damage"));
		assertEquals(List.of("No' Link Alert"), dirtyLoreTerr.alerts());
	}

	@Test
	void testFallbackTimeoutEmptySlotGuardAndForceRefresh() {
		TerritoryManagementSession s = new TerritoryManagementSession("Eden: Territories");
		List<Integer> clicks = new ArrayList<>();
		s.setNavigationForTesting(false, true, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				s.ingestSlotForTesting(slot, slot == 2 ? "Ragni (HQ)" : "Terr-" + slot, VIEW_LORE, false);
			}
		}
		for (long t = 0; t <= TerritoryManagementSession.NORMAL_POLL_DELAY_TICKS; t++) {
			s.tick(t, clicks::add);
		}
		assertEquals(1, s.currentPage());
		s.setNavigationForTesting(true, false, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				s.ingestSlotForTesting(slot, slot == 2 ? "Detlas" : null, VIEW_LORE, false);
			}
		}
		assertTrue(s.isInitialLoadFinished());

		// Empty slots arriving while hasNextPage == true do NOT delete previously loaded territories
		s.setNavigationForTesting(false, true, ApplyState.NONE);
		s.ingestSlotForTesting(2, null, VIEW_LORE, false);
		assertNotNull(s.byKey("Ragni"));
		assertNotNull(s.byKey("Detlas"));

		// Restore page 1 nav and simulate requestTerritoryClick back to page 0 timing out with 0 loaded items
		s.setNavigationForTesting(true, false, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				s.ingestSlotForTesting(slot, slot == 2 ? "Detlas" : null, VIEW_LORE, false);
			}
		}
		clicks.clear();
		s.requestTerritoryClick("Ragni", clicks::add);
		assertTrue(s.hasPendingManageAction());
		assertEquals(0, s.currentPage());
		// Simulate server timeout with 0 items received on page 0 -> reverts currentPage to 1 instead of drifting
		s.tick(100L, clicks::add);
		assertEquals(1, s.currentPage());
		assertNotNull(s.byKey("Ragni"));
		assertNotNull(s.byKey("Detlas"));

		// Force refresh while on page 1 (hasPrevPage == true) clears cached territories and rewinds to page 0
		s.requestForceRefresh(null);
		assertEquals(0, s.territories().size());
		assertTrue(s.hasPendingManageAction());
		clicks.clear();
		s.tick(101L, clicks::add);
		assertEquals(List.of(TerritoryManagementSession.SLOT_PREV_PAGE), clicks);
		s.setNavigationForTesting(false, false, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				s.ingestSlotForTesting(slot, slot == 2 ? "Ragni (HQ)" : null, VIEW_LORE, false);
			}
		}
		assertTrue(s.isInitialLoadFinished());
		assertNotNull(s.byKey("Ragni"));
	}

	@Test
	void testFacingArrowAnglesAndThreeTimesZoomOutScale() {
		// Minecraft yaw: 0=South (+Z / down), 90=West (-X / left), 180=North (-Z / up), -90=East (+X / right)
		assertEquals(0.0, Math.cos(TerritoryMapScreen.playerFacingAngleRad(0f)), 1e-5);
		assertEquals(1.0, Math.sin(TerritoryMapScreen.playerFacingAngleRad(0f)), 1e-5);
		assertEquals(-1.0, Math.cos(TerritoryMapScreen.playerFacingAngleRad(90f)), 1e-5);
		assertEquals(0.0, Math.sin(TerritoryMapScreen.playerFacingAngleRad(90f)), 1e-5);
		assertEquals(0.0, Math.cos(TerritoryMapScreen.playerFacingAngleRad(180f)), 1e-5);
		assertEquals(-1.0, Math.sin(TerritoryMapScreen.playerFacingAngleRad(180f)), 1e-5);
		assertEquals(1.0, Math.cos(TerritoryMapScreen.playerFacingAngleRad(-90f)), 1e-5);
		assertEquals(0.0, Math.sin(TerritoryMapScreen.playerFacingAngleRad(-90f)), 1e-5);

		float defaultWynntilsScale = TerritoryManagementSession.wynntilsZoomScale(60f, 2.0);
		float zoomedOut3x = TerritoryMapScreen.clamp(defaultWynntilsScale / 3.0f, TerritoryMapScreen.MIN_SCALE, TerritoryMapScreen.MAX_SCALE);
		assertTrue(zoomedOut3x >= TerritoryMapScreen.MIN_SCALE && zoomedOut3x <= TerritoryMapScreen.MAX_SCALE);
		assertEquals(defaultWynntilsScale / 3.0f, zoomedOut3x, 1e-5f);
	}

	@Test
	void testTreasuryTierColorsAndResourceIconScaling() {
		assertEquals(0xFF00AA00, TerritoryMapData.treasuryColorRgb("VERY_LOW"));
		assertEquals(0xFF55FF55, TerritoryMapData.treasuryColorRgb("LOW"));
		assertEquals(0xFFFFFF55, TerritoryMapData.treasuryColorRgb("MEDIUM"));
		assertEquals(0xFFFF5555, TerritoryMapData.treasuryColorRgb("HIGH"));
		assertEquals(0xFF55FFFF, TerritoryMapData.treasuryColorRgb("VERY_HIGH"));
		assertEquals(0xFFFFFFFF, TerritoryMapData.treasuryColorRgb(null));
		assertEquals(0xFF55FF55, TerritoryManagementSession.treasuryTierColor("LOW"));
		assertEquals(0xFF55FFFF, TerritoryManagementSession.treasuryTierColor("VERY_HIGH"));

		assertEquals(10, TerritoryManagementSession.fitResourceIconSize(2, 40f, 12f));
		assertEquals(7, TerritoryManagementSession.fitResourceIconSize(1, 20f, 7f));
		assertEquals(6, TerritoryManagementSession.fitResourceIconSize(3, 20f, 10f));
		assertEquals(0, TerritoryManagementSession.fitResourceIconSize(1, 20f, 5f));
		assertEquals(0, TerritoryManagementSession.fitResourceIconSize(0, 20f, 10f));
	}

	@Test
	void testPresetPixelArtGuideAndConfigToggle() {
		// Pulsing outer radius across slot sizes and animation phases
		assertEquals(8, TerritoryUpgradeGuideOverlay.pulseOuterRadius(16, 16, 0.0));
		assertEquals(12, TerritoryUpgradeGuideOverlay.pulseOuterRadius(16, 16, 1.0));
		assertTrue(TerritoryUpgradeGuideOverlay.pulseOuterRadius(4, 4, 0.0) >= 5);
		assertTrue(TerritoryUpgradeGuideOverlay.pulseOuterRadius(200, 200, 1.0) <= 26);

		// Pixel-art circle has colored body pixels and a watertight 1px black outline
		for (int r : new int[]{8, 10, 14}) {
			int coloredCount = 0;
			for (int dy = -r; dy <= r; dy++) {
				for (int dx = -r; dx <= r; dx++) {
					int cell = TerritoryUpgradeGuideOverlay.pixelCircleCell(dx, dy, r);
					if (cell >= 2) {
						coloredCount++;
						assertTrue(TerritoryUpgradeGuideOverlay.pixelCircleCell(dx - 1, dy, r) != 0);
						assertTrue(TerritoryUpgradeGuideOverlay.pixelCircleCell(dx + 1, dy, r) != 0);
						assertTrue(TerritoryUpgradeGuideOverlay.pixelCircleCell(dx, dy - 1, r) != 0);
						assertTrue(TerritoryUpgradeGuideOverlay.pixelCircleCell(dx, dy + 1, r) != 0);
					}
				}
			}
			assertTrue(coloredCount > 0);
		}

		// Pixel-art checkmark has colored pixels and a watertight 1px black outline
		int checkColored = 0;
		for (int y = 0; y < TerritoryUpgradeGuideOverlay.CHECKMARK_H; y++) {
			for (int x = 0; x < TerritoryUpgradeGuideOverlay.CHECKMARK_W; x++) {
				char ch = TerritoryUpgradeGuideOverlay.checkmarkChar(x, y);
				if (ch == 'H' || ch == 'M' || ch == 'L') {
					checkColored++;
					assertTrue(TerritoryUpgradeGuideOverlay.checkmarkChar(x - 1, y) != '.');
					assertTrue(TerritoryUpgradeGuideOverlay.checkmarkChar(x + 1, y) != '.');
					assertTrue(TerritoryUpgradeGuideOverlay.checkmarkChar(x, y - 1) != '.');
					assertTrue(TerritoryUpgradeGuideOverlay.checkmarkChar(x, y + 1) != '.');
				}
			}
		}
		assertTrue(checkColored > 0);

		BridgeConfig cfg = new BridgeConfig();
		assertTrue(cfg.presetsEnabled());
		cfg.territoryMenuSuite = false;
		assertFalse(cfg.presetsEnabled());
		cfg.territoryMenuSuite = true;
		cfg.wasMember = Boolean.TRUE;
		assertTrue(cfg.presetsEnabled());
		cfg.wasMember = Boolean.FALSE;
		assertTrue(cfg.presetsEnabled());

		assertTrue(TerritoryManageMapScreen.isBackSlotName("Back"));
		assertTrue(TerritoryManageMapScreen.isBackSlotName("Go Back"));
		assertTrue(TerritoryManageMapScreen.isBackSlotName("Back to Manage"));
		assertTrue(TerritoryManageMapScreen.isBackSlotName("Return"));
		assertFalse(TerritoryManageMapScreen.isBackSlotName("Apply"));
		assertFalse(TerritoryManageMapScreen.isBackSlotName(null));

		// Alerts filter and search combination
		ManagedTerritory noAlert = TerritoryManagementSession.parseTerritoryItem(0, "Ragni", VIEW_LORE, false, null);
		ManagedTerritory withAlert = TerritoryManagementSession.parseTerritoryItem(1, "Detlas", List.of("- No route to HQ", "Left-Click to view territory"), false, null);
		assertTrue(TerritoryManageMapScreen.matchesTerritoryFilter(noAlert, "", false));
		assertFalse(TerritoryManageMapScreen.matchesTerritoryFilter(noAlert, "", true));
		assertTrue(TerritoryManageMapScreen.matchesTerritoryFilter(withAlert, "", true));
		assertTrue(TerritoryManageMapScreen.matchesTerritoryFilter(withAlert, "det", true));
		assertFalse(TerritoryManageMapScreen.matchesTerritoryFilter(withAlert, "rag", true));
	}

	@Test
	void testRecentUpgradeChangesCacheOverlaysFinalizesAndExpires() {
		TerritoryManagementSession.clearRecentUpgradeChanges();
		long t0 = 10_000L;
		ManagedTerritory base = TerritoryManagementSession.parseTerritoryItem(0, "Detlas", List.of("- Efficient Resources [Lv. 3]", "Left-Click to view territory"), false, null);
		assertEquals(3, base.loadout().bonus("Efficient Resources"));

		// Optimistic upgrade 3 -> 4 immediately updates upgrades, loadout, and productionColors.
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Efficient Resources", 3, 4, t0);
		ManagedTerritory patched = TerritoryManagementSession.applyRecentUpgradeChanges(base, t0 + 1_000L);
		assertEquals(4, patched.upgrades().get("Efficient Resources"));
		assertEquals(4, patched.loadout().bonus("Efficient Resources"));

		// Once server scan catches up with Lv. 4 (or a guildmate changes it to Lv. 5), the pending entry finalizes and is cleared.
		ManagedTerritory serverSynced = TerritoryManagementSession.parseTerritoryItem(0, "Detlas", List.of("- Efficient Resources [Lv. 4]", "Left-Click to view territory"), false, null);
		ManagedTerritory finalized = TerritoryManagementSession.applyRecentUpgradeChanges(serverSynced, t0 + 2_000L);
		assertEquals(4, finalized.loadout().bonus("Efficient Resources"));
		// After finalization, an older Lv. 3 snapshot is no longer overridden.
		assertEquals(3, TerritoryManagementSession.applyRecentUpgradeChanges(base, t0 + 2_500L).loadout().bonus("Efficient Resources"));

		// Concurrent guildmate edit (Lv. 5 while we recorded 3 -> 4) also supersedes our pending 4 instead of downgrading.
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Efficient Resources", 3, 4, t0);
		ManagedTerritory guildmateEdited = TerritoryManagementSession.parseTerritoryItem(0, "Detlas", List.of("- Efficient Resources [Lv. 5]", "Left-Click to view territory"), false, null);
		assertEquals(5, TerritoryManagementSession.applyRecentUpgradeChanges(guildmateEdited, t0 + 1_000L).loadout().bonus("Efficient Resources"));

		// Expired entries (> TTL) and explicit clearRecentUpgradeChanges revert to server truth.
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Efficient Resources", 3, 5, t0);
		assertEquals(5, TerritoryManagementSession.applyRecentUpgradeChanges(base, t0 + 1_000L).loadout().bonus("Efficient Resources"));
		assertEquals(3, TerritoryManagementSession.applyRecentUpgradeChanges(base, t0 + TerritoryManagementSession.RECENT_CHANGE_TTL_MS + 1L).loadout().bonus("Efficient Resources"));

		TerritoryManagementSession.recordUpgradeChange("Detlas", "Efficient Resources", 3, 5, t0);
		TerritoryManagementSession.clearRecentUpgradeChanges();
		assertEquals(3, TerritoryManagementSession.applyRecentUpgradeChanges(base, t0 + 1_000L).loadout().bonus("Efficient Resources"));
	}

	@Test
	void testUnconstrainedTravelTimeAndDisconnectedFormat() {
		ManagedTerritory hq = TerritoryManagementSession.parseTerritoryItem(0, "Ragni (HQ)", VIEW_LORE, false, null);
		ManagedTerritory disconnected = TerritoryManagementSession.parseTerritoryItem(1, "Detlas", VIEW_LORE, false, null);
		Map<String, Set<String>> tradeAdj = Map.of("ragni", Set.of("emerald trail"), "emerald trail", Set.of("ragni", "detlas"), "detlas", Set.of("emerald trail"));

		Map<String, Integer> ownedDist = TerritoryManagementSession.computeHqDistances(List.of(hq, disconnected), tradeAdj, true);
		Map<String, Integer> fastDist = TerritoryManagementSession.computeHqDistances(List.of(hq, disconnected), tradeAdj, false);

		assertNull(ownedDist.get("detlas"));
		assertEquals(2, fastDist.get("detlas"));
		assertEquals("No route (2:00)", TerritoryManagementSession.formatTravelTime(ownedDist.get("detlas"), fastDist.get("detlas")));
		assertEquals("No route", TerritoryManagementSession.formatTravelTime(null, null));
		assertEquals("0:00", TerritoryManagementSession.formatTravelTime(ownedDist.get("ragni"), fastDist.get("ragni")));
	}

	@Test
	void testPersistentShiftBypassAndExternalManageClearsBackRedirect() {
		TerritoryManageMapScreen.resetSavedState();
		assertFalse(TerritoryManageMapScreen.shouldBypassManagementScreen(false, 1_000L));

		// Shift-click activates persistent bypass across vanilla container transitions & brief null gaps.
		assertTrue(TerritoryManageMapScreen.shouldBypassManagementScreen(true, 2_000L));
		TerritoryManageMapScreen.onScreenTransition(false, true, false, 2_100L); // Loadouts menu
		TerritoryManageMapScreen.onScreenTransition(false, false, true, 2_200L); // brief close packet
		TerritoryManageMapScreen.onScreenTransition(false, true, false, 2_300L); // Territories reopened
		assertTrue(TerritoryManageMapScreen.shouldBypassManagementScreen(false, 2_400L));

		// Clicking Territories in Guild Manage WITHOUT Shift exits bypass even if shift-bypass was active; WITH Shift keeps it.
		TerritoryManageMapScreen.onManageMenuTerritoryClick(true);
		assertTrue(TerritoryManageMapScreen.isShiftBypassActiveForTesting());
		TerritoryManageMapScreen.onManageMenuTerritoryClick(false);
		assertFalse(TerritoryManageMapScreen.isShiftBypassActiveForTesting());
		assertFalse(TerritoryManageMapScreen.shouldBypassManagementScreen(false, 2_450L));

		// Re-activate shift-bypass and test closing the menu past the grace window ends the bypass session.
		assertTrue(TerritoryManageMapScreen.shouldBypassManagementScreen(true, 2_500L));
		TerritoryManageMapScreen.onScreenTransition(false, false, true, 3_000L);
		assertFalse(TerritoryManageMapScreen.shouldBypassManagementScreen(false, 6_000L));
		assertFalse(TerritoryManageMapScreen.isShiftBypassActiveForTesting());

		// Opening from main Territory Map clears back-redirect state so Back won't boomerang.
		TerritoryManageMapScreen.onScreenTransition(true, false, false, 7_000L);
		assertTrue(TerritoryManageMapScreen.isBackRedirectArmedForTesting());
		TerritoryManageMapScreen.armExternalManageFallback("Detlas", false);
		assertFalse(TerritoryManageMapScreen.isBackRedirectArmedForTesting());
		TerritoryManageMapScreen.onScreenTransition(true, false, false, 7_100L);
		assertFalse(TerritoryManageMapScreen.isBackRedirectArmedForTesting());
		TerritoryManageMapScreen.resetSavedState();
	}

	@Test
	void testCityProductionMixesCityAndResourceColors() {
		List<String> cityWithProdLore = List.of("\u2726 +18000 Emeralds per Hour", "\u24b7 +3600 Ore per Hour", "- Resource Rate [Lv. 2]", "Left-Click to view territory");
		ManagedTerritory city = TerritoryManagementSession.parseTerritoryItem(0, "Cinfras", cityWithProdLore, false, null);
		assertNotNull(city);
		assertTrue(city.doubleEmeralds());
		assertEquals(List.of(TerritoryManagementSession.hsvToArgb(1f / 3f, 0.8f, 0.9f, 255), TerritoryManagementSession.hsvToArgb(1f / 6f, 0.5f, 0.8f, 255)), TerritoryManagementSession.modeColors(city, InfoMode.PRODUCTION));

		List<String> cityNoProdLore = List.of("\u2726 +18000 Emeralds per Hour", "Left-Click to view territory");
		ManagedTerritory cityOnly = TerritoryManagementSession.parseTerritoryItem(1, "Detlas", cityNoProdLore, false, null);
		assertNotNull(cityOnly);
		assertEquals(List.of(TerritoryManagementSession.hsvToArgb(1f / 3f, 0.8f, 0.9f, 255)), TerritoryManagementSession.modeColors(cityOnly, InfoMode.PRODUCTION));
	}

	@Test
	void testOptimisticLoadoutApplicationForFakeAndCustomLoadouts() {
		TerritoryManagementSession.clearRecentUpgradeChanges();
		long t0 = 20_000L;
		List<String> initialLore = List.of("- Damage [Lv. 2]", "- Tower Aura [Lv. 1]", "- Tower Multi-Attacks [Lv. 1]", "Left-Click to view territory");
		TerritoryManagementSession viewSession = new TerritoryManagementSession("Eden: Territories");
		viewSession.ingestSlotForTesting(2, "Detlas", initialLore, false);
		ManagedTerritory base = TerritoryManagementSession.parseTerritoryItem(0, "Detlas", initialLore, false, null);

		// Apply Fake High: upgrades increase and Tower Multi-Attacks (absent from Fake High) drops to 0.
		TerritoryManagementSession.recordLoadoutApplication(List.of("Detlas"), TerritoryGuideController.FAKE_HIGH, t0);
		ManagedTerritory highPatched = TerritoryManagementSession.applyRecentUpgradeChanges(base, t0 + 1_000L);
		assertEquals(TerritoryGuideController.FAKE_HIGH, highPatched.loadout());
		assertEquals(0, highPatched.upgrades().getOrDefault("Tower Multi-Attacks", 0));
		assertEquals("HIGH", highPatched.defenceTier());

		// Overwrite with Fake Medium before server catches up: Damage drops from optimistic 5 back to server 2 cleanly.
		TerritoryManagementSession.recordLoadoutApplication(List.of("Detlas"), TerritoryGuideController.FAKE_MEDIUM, t0 + 2_000L);
		ManagedTerritory medPatched = TerritoryManagementSession.applyRecentUpgradeChanges(base, t0 + 3_000L);
		assertEquals(TerritoryGuideController.FAKE_MEDIUM, medPatched.loadout());
		assertEquals("MEDIUM", medPatched.defenceTier());

		// Future/custom loadout works identically across multiple territories and drops overrides once server catches up.
		TerritoryLoadout custom = new TerritoryLoadout(1, 0, 2, 0, Map.of("Efficient Resources", 4, "Emerald Seeking", 2));
		TerritoryManagementSession.recordLoadoutApplication(List.of("Detlas", "Ragni"), custom, t0 + 4_000L);
		assertEquals(custom, TerritoryManagementSession.applyRecentUpgradeChanges(base, t0 + 5_000L).loadout());
		ManagedTerritory ragniBase = TerritoryManagementSession.parseTerritoryItem(1, "Ragni", VIEW_LORE, false, null);
		assertEquals(custom, TerritoryManagementSession.applyRecentUpgradeChanges(ragniBase, t0 + 5_000L).loadout());

		List<String> syncedCustomLore = List.of("- Damage [Lv. 1]", "- Health [Lv. 2]", "- Efficient Resources [Lv. 4]", "- Emerald Seeking [Lv. 2]", "Left-Click to view territory");
		ManagedTerritory ragniSynced = TerritoryManagementSession.parseTerritoryItem(1, "Ragni", syncedCustomLore, false, null);
		assertEquals(custom, TerritoryManagementSession.applyRecentUpgradeChanges(ragniSynced, t0 + 6_000L).loadout());
		// After server caught up, old VIEW_LORE is no longer overridden for Ragni.
		assertEquals(TerritoryLoadout.ZERO, TerritoryManagementSession.applyRecentUpgradeChanges(ragniBase, t0 + 7_000L).loadout());

		TerritoryManagementSession.clearRecentUpgradeChanges();
	}

	@Test
	void testOptimisticCaptureTrackingFromWarChat() {
		TerritoryManagementSession.clearRecentCaptures();
		long t0 = 50_000L;

		// Personal capture win -> optimistically tracked even without ownGuildTag.
		TerritoryManagementSession.onChatCapture("You have taken control of Detlas from [ANO]!", null, false, t0);
		assertEquals(Map.of("detlas", "Detlas"), TerritoryManagementSession.recentCaptures(t0 + 1_000L));

		// Own guild announcements (EDN/EDEN for members, matching ownGuildTag for travelers).
		TerritoryManagementSession.onChatCapture("[EDN] has taken control of Cinfras!", null, true, t0 + 2_000L);
		TerritoryManagementSession.onChatCapture("[AVO] captured the territory Ragni.", "AVO", false, t0 + 3_000L);
		assertEquals("Cinfras", TerritoryManagementSession.recentCaptures(t0 + 4_000L).get("cinfras"));
		assertEquals("Ragni", TerritoryManagementSession.recentCaptures(t0 + 4_000L).get("ragni"));

		// Guild/Party chat messages must be ignored even if spoofed.
		TerritoryManagementSession.onChatCapture("[Guild] player: [EDN] has taken control of Troms!", "EDN", true, t0 + 5_000L);
		assertFalse(TerritoryManagementSession.recentCaptures(t0 + 5_100L).containsKey("troms"));

		// Opposing guild capturing our optimistically captured territory removes it immediately.
		TerritoryManagementSession.onChatCapture("[ANO] has taken control of Detlas!", "EDN", true, t0 + 6_000L);
		assertFalse(TerritoryManagementSession.recentCaptures(t0 + 6_100L).containsKey("detlas"));

		// Entries expire cleanly after RECENT_CAPTURE_TTL_MS.
		assertTrue(TerritoryManagementSession.recentCaptures(t0 + TerritoryManagementSession.RECENT_CAPTURE_TTL_MS + 10_000L).isEmpty());
		TerritoryManagementSession.clearRecentCaptures();
	}

	@Test
	void testProjectedTravelHopsForUnownedTerritories() {
		Map<String, Integer> ownedDist = Map.of("ragni", 0, "emerald trail", 1);
		MapTerritory adjacent = new MapTerritory("Detlas", null, 0L, false, 0, 0, 10, 10, Map.of(), List.of("Ragni", "Emerald Trail", "Bremminglar"), null, null, List.of());
		MapTerritory island = new MapTerritory("Maro Peaks", null, 0L, false, 20, 20, 30, 30, Map.of(), List.of("Skien's Island"), null, null, List.of());

		Integer adjHops = TerritoryManagementSession.projectedTravelHops(adjacent, ownedDist);
		assertEquals(1, adjHops);
		assertEquals("1:00", TerritoryManagementSession.formatTravelTime(adjHops, 1));

		Integer islandHops = TerritoryManagementSession.projectedTravelHops(island, ownedDist);
		assertNull(islandHops);
		assertEquals("No route (4:00)", TerritoryManagementSession.formatTravelTime(islandHops, 4));
	}

	@Test
	void testBaseProductionAndPredictedOutputWithOptimisticUpgrades() {
		MapTerritory apiTerr = new MapTerritory("Cinfras", null, 0L, false, 0, 0, 10, 10, Map.of(ResourceType.EMERALD, new MapResource(18_000, 18_000, 0, 3000), ResourceType.ORE, new MapResource(3_600, 7_200, 0, 300), ResourceType.WOOD, new MapResource(3_600, 0, 0, 300)), List.of(), null, null, List.of());

		// Non-producing API placeholders (wood gen=0, base=3600) must resolve to 0; emeralds & producing ores resolve to base.
		assertEquals(18_000, TerritoryMapData.baseProduction(apiTerr, ResourceType.EMERALD));
		assertEquals(3_600, TerritoryMapData.baseProduction(apiTerr, ResourceType.ORE));
		assertEquals(0, TerritoryMapData.baseProduction(apiTerr, ResourceType.WOOD));

		TerritoryManagementSession.clearRecentUpgradeChanges();
		long t0 = 60_000L;
		ManagedTerritory base = TerritoryManagementSession.parseTerritoryItem(0, "Cinfras", List.of("✦ +18000 Emeralds per Hour", "Ⓑ +3600 Ore per Hour", "- Efficient Emeralds [Lv. 3]", "- Emerald Rate [Lv. 3]", "- Efficient Resources [Lv. 2]", "- Resource Rate [Lv. 3]", "✦ Treasury Bonus: 10.0%", "Left-Click to view territory"), false, null);

		// City emerald Lv.3/3 + 10% treasury: 18000 * 4.0 * 4.0 * 1.10 = 316800
		assertEquals(316_800L, TerritoryManagementSession.predictedTerritoryProduction(base, apiTerr, ResourceType.EMERALD));
		// Ore Lv.2 Eff (2.0) / Lv.3 Rate (4.0) + 10% treasury: 3600 * 2.0 * 4.0 * 1.10 = 31680
		assertEquals(31_680L, TerritoryManagementSession.predictedTerritoryProduction(base, apiTerr, ResourceType.ORE));
		assertEquals(0L, TerritoryManagementSession.predictedTerritoryProduction(base, apiTerr, ResourceType.WOOD));

		// Optimistic Efficient Resources 2 -> 3 immediately predicts 3600 * 2.5 * 4.0 * 1.10 = 39600
		TerritoryManagementSession.recordUpgradeChange("Cinfras", "Efficient Resources", 2, 3, t0);
		ManagedTerritory upgraded = TerritoryManagementSession.applyRecentUpgradeChanges(base, t0 + 500L);
		assertEquals(39_600L, TerritoryManagementSession.predictedTerritoryProduction(upgraded, apiTerr, ResourceType.ORE));
		TerritoryManagementSession.clearRecentUpgradeChanges();
	}

	@Test
	void testOptimisticUpgradeAddThenImmediateRemoveOverridesAddedState() {
		TerritoryManagementSession.clearRecentUpgradeChanges();
		long t0 = 80_000L;

		// Quickly add 2 Resource Storage, 3 Efficient Resources, and 3 Resource Rate from 0.
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Larger Resource Storage", 0, 1, t0);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Larger Resource Storage", 1, 2, t0 + 100L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Efficient Resources", 0, 1, t0 + 200L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Efficient Resources", 1, 2, t0 + 300L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Efficient Resources", 2, 3, t0 + 400L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Resource Rate", 0, 1, t0 + 500L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Resource Rate", 1, 2, t0 + 600L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Resource Rate", 2, 3, t0 + 700L);

		// Immediately remove all of them back to 0 within the TTL window.
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Larger Resource Storage", 2, 1, t0 + 1_000L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Larger Resource Storage", 1, 0, t0 + 1_100L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Efficient Resources", 3, 2, t0 + 1_200L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Efficient Resources", 2, 1, t0 + 1_300L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Efficient Resources", 1, 0, t0 + 1_400L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Resource Rate", 3, 2, t0 + 1_500L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Resource Rate", 2, 1, t0 + 1_600L);
		TerritoryManagementSession.recordUpgradeChange("Detlas", "Resource Rate", 1, 0, t0 + 1_700L);

		// Stale server menu data still reporting 2/3/3 (or intermediate 1/2/2) must immediately show 0/0/0.
		ManagedTerritory staleAdded = TerritoryManagementSession.parseTerritoryItem(0, "Detlas", List.of("- Larger Resource Storage [Lv. 2]", "- Efficient Resources [Lv. 3]", "- Resource Rate [Lv. 3]", "Left-Click to view territory"), false, null);
		ManagedTerritory removedView = TerritoryManagementSession.applyRecentUpgradeChanges(staleAdded, t0 + 2_000L);
		assertEquals(0, removedView.upgrades().getOrDefault("Larger Resource Storage", 0));
		assertEquals(0, removedView.upgrades().getOrDefault("Efficient Resources", 0));
		assertEquals(0, removedView.upgrades().getOrDefault("Resource Rate", 0));

		// Once server catches up with 0/0/0, overrides drop and staleAdded is no longer overridden.
		ManagedTerritory serverSyncedZero = TerritoryManagementSession.parseTerritoryItem(0, "Detlas", VIEW_LORE, false, null);
		assertEquals(0, TerritoryManagementSession.applyRecentUpgradeChanges(serverSyncedZero, t0 + 3_000L).upgrades().size());
		assertEquals(3, TerritoryManagementSession.applyRecentUpgradeChanges(staleAdded, t0 + 3_500L).upgrades().get("Efficient Resources"));

		TerritoryManagementSession.clearRecentUpgradeChanges();
	}

	@Test
	void testExternalManageReturnsToTerritoryMapInsteadOfManageScreen() {
		TerritoryManageMapScreen.resetSavedState();
		long t0 = 100_000L;

		// Opening a territory from TerritoryMapScreen arms return-to-map mode.
		TerritoryManageMapScreen.armExternalManageFallback("Detlas", false);
		assertTrue(TerritoryManageMapScreen.isReturnToTerritoryMapActiveForTesting());
		assertTrue(TerritoryManageMapScreen.shouldReturnToTerritoryMap(t0));

		// Transitioning into <Territory>: Manage / Bonuses and brief null gaps keeps return-to-map active.
		TerritoryManageMapScreen.onScreenTransition(false, true, false, t0 + 100L);
		TerritoryManageMapScreen.onScreenTransition(false, false, true, t0 + 200L);
		TerritoryManageMapScreen.onScreenTransition(false, true, false, t0 + 300L);
		assertTrue(TerritoryManageMapScreen.shouldReturnToTerritoryMap(t0 + 400L));

		// Closing past grace window clears return-to-map state.
		TerritoryManageMapScreen.onScreenTransition(false, false, true, t0 + 500L);
		assertFalse(TerritoryManageMapScreen.shouldReturnToTerritoryMap(t0 + 4_000L));
		assertFalse(TerritoryManageMapScreen.isReturnToTerritoryMapActiveForTesting());

		// Clicking Territories manually inside Guild Manage clears return-to-map mode so normal management opens.
		TerritoryManageMapScreen.armExternalManageFallback("Detlas", false);
		assertTrue(TerritoryManageMapScreen.isReturnToTerritoryMapActiveForTesting());
		TerritoryManageMapScreen.onManageMenuTerritoryClick(false);
		assertFalse(TerritoryManageMapScreen.isReturnToTerritoryMapActiveForTesting());

		TerritoryManageMapScreen.resetSavedState();
	}
}
