package tel.eden.mod.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import tel.eden.mod.EdenModClient.BridgeStatus;

class GuildMembersRewardsPanelTest {

	@Test
	void onlyShowsForFullMembersOnWynncraft() {
		assertTrue(GuildMembersRewardsPanel.isMemberEligible(true, BridgeStatus.FULL, "Members", 45 + 36));
		assertFalse(GuildMembersRewardsPanel.isMemberEligible(true, BridgeStatus.TRAVELER, "Members", 45 + 36));
		assertFalse(GuildMembersRewardsPanel.isMemberEligible(true, BridgeStatus.NOT_MEMBER, "Members", 45 + 36));
		assertFalse(GuildMembersRewardsPanel.isMemberEligible(true, BridgeStatus.NOT_LINKED, "Members", 45 + 36));
		assertFalse(GuildMembersRewardsPanel.isMemberEligible(true, BridgeStatus.UNKNOWN, "Members", 45 + 36));
		assertFalse(GuildMembersRewardsPanel.isMemberEligible(false, BridgeStatus.FULL, "Members", 45 + 36));
	}

	@Test
	void identifiesMembersContainerByTitleAndSlotCount() {
		assertTrue(GuildMembersRewardsPanel.isMembersContainer("Members", 45 + 36));
		assertTrue(GuildMembersRewardsPanel.isMembersContainer("Eden: Members", 45 + 36));
		assertFalse(GuildMembersRewardsPanel.isMembersContainer("Manage", 27 + 36));
		assertFalse(GuildMembersRewardsPanel.isMembersContainer("Members", 27 + 36));
		assertFalse(GuildMembersRewardsPanel.isMembersContainer(null, 45 + 36));
	}

	@Test
	void collapsedPanelShrinksToHeaderAndExpandsForAllFourRows() {
		int[] collapsed = GuildMembersRewardsPanel.computeBounds(480, 152, 40, 176, true);
		int[] expanded = GuildMembersRewardsPanel.computeBounds(480, 152, 40, 176, false);

		assertNotNull(collapsed);
		assertNotNull(expanded);
		assertEquals(152 + 176, expanded[0]);
		assertEquals(40, expanded[1]);
		assertEquals(collapsed[0], expanded[0]);
		assertEquals(collapsed[2], expanded[2]);
		assertTrue(expanded[3] > collapsed[3]);
	}

	@Test
	void panelFallsBackLeftOrHidesInsteadOfOverlappingChestOnNarrowScreens() {
		// Too narrow on the right, fits flush on the left of the chest
		int[] leftAttached = GuildMembersRewardsPanel.computeBounds(400, 152, 40, 176, false);
		assertNotNull(leftAttached);
		assertEquals(152 - leftAttached[2], leftAttached[0]);

		// Too narrow on both sides -> returns null instead of covering chest slots
		assertNull(GuildMembersRewardsPanel.computeBounds(300, 62, 40, 176, false));
	}
}
