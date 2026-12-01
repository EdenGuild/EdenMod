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
import tel.eden.mod.map.TerritoryManagementSession.ApplyState;
import tel.eden.mod.map.TerritoryManagementSession.BonusHighlight;
import tel.eden.mod.map.TerritoryManagementSession.ConnectionType;
import tel.eden.mod.map.TerritoryManagementSession.InfoMode;
import tel.eden.mod.map.TerritoryManagementSession.ManagedTerritory;
import tel.eden.mod.map.TerritoryManagementSession.UpgradeCost;
import tel.eden.mod.map.TerritoryMapData.ResourceType;

class TerritoryManagementSessionTest {

	@Test
	void testTitleMatching() {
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
	void testParseTerritoryLoreAndTotals() {
		List<String> lore = List.of("+9000 Emeralds per Hour", "\u24b7 +3600 Ore per Hour", "1250/3000 stored", "\u24b7 150/300 stored", "\u24b8 60/300 stored", "\u24c0 120/300 stored", "\u24bf 180/300 stored", "✦ Treasury Bonus: 22.5%", "- No route to HQ", "- Damage [Lv. 5]", "- Attack [Lv. 4]", "- Emerald Seeking [Lv. 2]", "- Tower Multi-Attacks [Lv. 1]", "Territory Defences: High", "Click to Unselect");

		ManagedTerritory parsed = TerritoryManagementSession.parseTerritoryItem(12, "[!] Ragni (HQ)", lore, false, null);
		assertNotNull(parsed);
		assertEquals("Ragni", parsed.name());
		assertTrue(parsed.hq());
		assertTrue(parsed.selected());
		assertEquals("HIGH", parsed.defenceTier());
		assertEquals(22.5f, parsed.treasuryBonusPct(), 0.01f);
		assertEquals("MEDIUM", TerritoryManagementSession.treasuryTier(parsed.treasuryBonusPct()));
		assertEquals(9000, parsed.generators().get(ResourceType.EMERALD));
		assertEquals(3600, parsed.generators().get(ResourceType.ORE));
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
		assertEquals(List.of(BonusHighlight.MULTI_ATTACK, BonusHighlight.EMERALD_SEEKING), TerritoryManagementSession.bonusHighlights(parsed));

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
		assertEquals(9000L, session.overallProduction(ResourceType.EMERALD));
		assertEquals(1250L, session.overallStorage(ResourceType.EMERALD)[0]);
		assertEquals(3000L, session.overallStorage(ResourceType.EMERALD)[1]);
		assertEquals(4800L, UpgradeCost.TOWER_MULTI_ATTACKS.costForLevel(1));
	}

	@Test
	void testConnectionBfs() {
		ManagedTerritory hq = TerritoryManagementSession.parseTerritoryItem(0, "Detlas (HQ)", List.of(), false, null);
		ManagedTerritory neighbor = TerritoryManagementSession.parseTerritoryItem(1, "Nemract", List.of(), false, null);
		ManagedTerritory hop2 = TerritoryManagementSession.parseTerritoryItem(2, "Selchar", List.of(), false, null);
		ManagedTerritory island = TerritoryManagementSession.parseTerritoryItem(3, "Ahmsord", List.of(), false, null);

		Map<String, Set<String>> adj = Map.of("detlas", Set.of("nemract"), "nemract", Set.of("detlas", "selchar"), "selchar", Set.of("nemract"), "ahmsord", Set.of());
		Map<String, ConnectionType> conns = TerritoryManagementSession.computeConnections(List.of(hq, neighbor, hop2, island), adj);
		assertEquals(ConnectionType.HEADQUARTERS, conns.get("detlas"));
		assertEquals(ConnectionType.DIRECT_HQ, conns.get("nemract"));
		assertEquals(ConnectionType.CONNECTED, conns.get("selchar"));
		assertEquals(ConnectionType.DISCONNECTED, conns.get("ahmsord"));
	}

	@Test
	void testMultiPageAutoScanAndCrossPageManageAndSelectionClicks() {
		// 1. Normal mode: 2 pages, click territory back on page 0 while currently on page 1
		TerritoryManagementSession normal = new TerritoryManagementSession("Eden: Territories");
		List<Integer> clicks = new ArrayList<>();
		normal.setNavigationForTesting(false, true, ApplyState.NONE);
		// Feed page 0: 35 slots with "Ragni" at slot 2
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (!TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				continue;
			}
			normal.ingestSlotForTesting(slot, slot == 2 ? "Ragni (HQ)" : "Terr-" + slot, List.of("+100 Emeralds per Hour"), false);
		}
		assertFalse(normal.isInitialLoadFinished());
		// After 5 ticks, session should page to page 1 via SLOT_NEXT_PAGE (27)
		for (long t = 0; t <= TerritoryManagementSession.NORMAL_POLL_DELAY_TICKS; t++) {
			normal.tick(t, clicks::add);
		}
		assertEquals(List.of(TerritoryManagementSession.SLOT_NEXT_PAGE), clicks);
		assertEquals(1, normal.currentPage());

		// Feed page 1 (final page, no Next Page)
		normal.setNavigationForTesting(true, false, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (!TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				continue;
			}
			normal.ingestSlotForTesting(slot, slot == 2 ? "Detlas" : null, List.of(), false);
		}
		assertTrue(normal.isInitialLoadFinished());

		// Click "Ragni" (which is on page 0!) while currentPage == 1
		clicks.clear();
		normal.requestTerritoryClick("Ragni", clicks::add);
		assertEquals(List.of(TerritoryManagementSession.SLOT_PREV_PAGE), clicks);
		assertEquals(0, normal.currentPage());
		// Wait a tick before page 0 arrives: must NOT click territory slot yet!
		normal.tick(10L, clicks::add);
		assertEquals(List.of(TerritoryManagementSession.SLOT_PREV_PAGE), clicks);

		// Page 0 arrives from server -> next tick clicks Ragni's slot (slot 2)
		normal.setNavigationForTesting(false, true, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (!TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				continue;
			}
			normal.ingestSlotForTesting(slot, slot == 2 ? "Ragni (HQ)" : "Terr-" + slot, List.of(), false);
		}
		normal.tick(11L, clicks::add);
		assertEquals(List.of(TerritoryManagementSession.SLOT_PREV_PAGE, 2), clicks);

		// 2. Selection mode: queued cross-page toggles prefer current page first, then page back
		TerritoryManagementSession select = new TerritoryManagementSession("Select Territories");
		select.setNavigationForTesting(false, true, ApplyState.UNCONFIRMED);
		select.ingestSlotForTesting(2, "Ragni (HQ)", List.of(), false);
		for (int slot = 3; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				select.ingestSlotForTesting(slot, null, List.of(), false);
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
				select.ingestSlotForTesting(slot, slot == 3 ? "Detlas" : null, List.of(), false);
			}
		}
		assertTrue(select.isInitialLoadFinished());
		assertEquals(ApplyState.UNCONFIRMED, select.applyState());

		selClicks.clear();
		// Queued Detlas (page 1, current page) and Ragni (page 0): Detlas clicks immediately, then Ragni pages back
		select.requestTerritoryClick("Detlas", selClicks::add);
		select.requestTerritoryClick("Ragni", selClicks::add);
		assertEquals(List.of(3), selClicks);
		// Server confirms Detlas slot update, then next tick pages back to page 0 for Ragni
		select.ingestSlotForTesting(3, "Detlas", List.of("Click to Unselect"), true);
		select.tick(25L, selClicks::add);
		assertEquals(List.of(3, TerritoryManagementSession.SLOT_PREV_PAGE), selClicks);
		assertEquals(0, select.currentPage());
	}

	@Test
	void testEmptyInitialContentAndLateNextPageAdvancesToPage2() {
		TerritoryManagementSession session = new TerritoryManagementSession("Eden: Territories");
		// Empty initial snapshot before server sends items must NOT finish initial load.
		session.onContainerContent(Collections.nCopies(TerritoryManagementSession.CONTAINER_SLOTS, null));
		assertFalse(session.isInitialLoadFinished());

		List<Integer> clicks = new ArrayList<>();
		session.tick(0L, clicks::add);
		assertTrue(clicks.isEmpty());
		assertFalse(session.isInitialLoadFinished());

		// Server streams page 0 items (trailing empty slots must not finish load prematurely either)
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (!TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				continue;
			}
			session.ingestSlotForTesting(slot, slot < 20 ? "Terr-" + slot : null, List.of(), false);
		}
		// Late Next Page indicator arrives at slot 27 (after grid items)
		session.setNavigationForTesting(false, true, ApplyState.NONE);
		assertFalse(session.isInitialLoadFinished());

		for (long t = 1L; t <= TerritoryManagementSession.NORMAL_POLL_DELAY_TICKS + 1L; t++) {
			session.tick(t, clicks::add);
		}
		assertEquals(List.of(TerritoryManagementSession.SLOT_NEXT_PAGE), clicks);
		assertEquals(1, session.currentPage());

		// Page 1 arrives with HQ and no Next Page -> initial load finishes cleanly
		session.setNavigationForTesting(true, false, ApplyState.NONE);
		for (int slot = 0; slot < TerritoryManagementSession.CONTAINER_SLOTS; slot++) {
			if (TerritoryManagementSession.isTerritoryGridSlot(slot)) {
				session.ingestSlotForTesting(slot, slot == 2 ? "Cinfras (HQ)" : null, List.of(), false);
			}
		}
		assertTrue(session.isInitialLoadFinished());
		assertNotNull(session.hqTerritory());
		assertEquals("Cinfras", session.hqTerritory().name());
	}

	@Test
	void testAbbreviateUsageHqAndModeBorders() {
		assertEquals("RO", TerritoryManagementSession.abbreviateName("Ragni Outskirts"));
		assertEquals("Det", TerritoryManagementSession.abbreviateName("Detlas"));
		assertEquals("", TerritoryManagementSession.abbreviateName("  "));

		List<String> lore = List.of("\u24b7 +3600 Ore per Hour", "\u24b8 +1800 Wood per Hour", "- Damage [Lv. 5]", "- Tower Multi-Attacks [Lv. 1]", "- Emerald Seeking [Lv. 2]", "Territory Defences: High");
		ManagedTerritory regular = TerritoryManagementSession.parseTerritoryItem(5, "Almuj City", lore, true, null);
		assertEquals(2400L, TerritoryManagementSession.territoryUsage(regular, ResourceType.ORE));
		assertEquals(4800L, TerritoryManagementSession.territoryUsage(regular, ResourceType.FISH));
		assertEquals(800L, TerritoryManagementSession.territoryUsage(regular, ResourceType.WOOD));

		// Defense mode with Multi-Attacks gets dual border [High orange, Multi-Attack cyan]
		List<Integer> defBorders = TerritoryManagementSession.modeBorderColors(regular, InfoMode.DEFENSE, ConnectionType.CONNECTED, false, false);
		assertEquals(List.of(0xFFFF7A29, 0xFF00F0FF), defBorders);

		// Production mode gets dual border [Ore, Wood]
		List<Integer> prodBorders = TerritoryManagementSession.modeBorderColors(regular, InfoMode.PRODUCTION, ConnectionType.CONNECTED, false, false);
		assertEquals(List.of(0xFFFF9EB5, 0xFFE89848), prodBorders);

		// Selection mode selected overrides to neon green; pending overrides to bright gold
		assertEquals(List.of(0xFF3CFF5A), TerritoryManagementSession.modeBorderColors(regular, InfoMode.DEFENSE, ConnectionType.CONNECTED, true, false));
		assertEquals(List.of(0xFFFFE044), TerritoryManagementSession.modeBorderColors(regular, InfoMode.DEFENSE, ConnectionType.CONNECTED, true, true));

		// Disconnected overrides non-selected non-HQ border to vivid red
		assertEquals(List.of(0xFFFF2A2A), TerritoryManagementSession.modeBorderColors(regular, InfoMode.TREASURY, ConnectionType.DISCONNECTED, false, false));

		TerritoryManagementSession empty = new TerritoryManagementSession("Eden: Territories");
		assertNull(empty.hqTerritory());
	}
}
