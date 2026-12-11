package tel.eden.mod.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GuildMembersRewardsPanelTest {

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

		assertEquals(152 + 176 + 6, expanded[0]);
		assertEquals(40, expanded[1]);
		assertEquals(collapsed[0], expanded[0]);
		assertEquals(collapsed[2], expanded[2]);
		assertTrue(expanded[3] > collapsed[3]);
	}

	@Test
	void panelClampsToScreenRightEdge() {
		int[] bounds = GuildMembersRewardsPanel.computeBounds(400, 152, 40, 176, false);

		assertEquals(400 - bounds[2] - 4, bounds[0]);
	}
}
