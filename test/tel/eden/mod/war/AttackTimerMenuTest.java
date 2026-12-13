package tel.eden.mod.war;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tel.eden.mod.net.WarBoardEntry;
import tel.eden.mod.net.WarGoer;
import tel.eden.mod.net.WarQueuer;

class AttackTimerMenuTest {
	private static final WarQueuer ALICE = new WarQueuer("Alice", "00000000-0000-0000-0000-00000000000a", false);
	private static final WarQueuer BOB = new WarQueuer("Bob", "00000000-0000-0000-0000-00000000000b", false);

	@BeforeEach
	void setUp() {
		AttackTimerMenu.reset();
	}

	@Test
	void boardOwnedQueuerDropsWhenTheBoardStopsListingIt() {
		AttackTimerMenu.updateBoard(List.of(new WarBoardEntry("Detlas", "", false, ALICE, List.of())));
		assertEquals(ALICE, AttackTimerMenu.queuerForTesting("Detlas"));

		AttackTimerMenu.updateBoard(List.of());
		assertNull(AttackTimerMenu.queuerForTesting("Detlas"));
	}

	@Test
	void localQueuerSurvivesBoardUpdatesUntilTheBoardOwnsIt() {
		AttackTimerMenu.putLocalQueuerForTesting("Detlas", ALICE);
		AttackTimerMenu.updateBoard(List.of());
		assertEquals(ALICE, AttackTimerMenu.queuerForTesting("Detlas"));

		// The board's (first-come) queuer wins, and from then on the board owns the entry.
		AttackTimerMenu.updateBoard(List.of(new WarBoardEntry("Detlas", "", false, BOB, List.of())));
		assertEquals(BOB, AttackTimerMenu.queuerForTesting("Detlas"));
		AttackTimerMenu.updateBoard(List.of());
		assertNull(AttackTimerMenu.queuerForTesting("Detlas"));
	}

	@Test
	void localQueuerWithNoTimerIsDroppedAfterTheGracePeriod() {
		AttackTimerMenu.putLocalQueuerForTesting("Detlas", ALICE);
		AttackTimerMenu.dropStaleLocalQueuersForTesting(Set.of(), 1_000L);
		AttackTimerMenu.dropStaleLocalQueuersForTesting(Set.of(), 30_999L);
		assertNotNull(AttackTimerMenu.queuerForTesting("Detlas"));

		AttackTimerMenu.dropStaleLocalQueuersForTesting(Set.of(), 31_000L);
		assertNull(AttackTimerMenu.queuerForTesting("Detlas"));
	}

	@Test
	void localQueuerWithATimerOnTheSidebarIsKept() {
		AttackTimerMenu.putLocalQueuerForTesting("Detlas", ALICE);
		AttackTimerMenu.dropStaleLocalQueuersForTesting(Set.of(), 1_000L);
		// The timer shows up: the no-timer clock restarts.
		AttackTimerMenu.dropStaleLocalQueuersForTesting(Set.of("Detlas"), 20_000L);
		AttackTimerMenu.dropStaleLocalQueuersForTesting(Set.of(), 40_000L);
		assertNotNull(AttackTimerMenu.queuerForTesting("Detlas"));
	}

	@Test
	void timerThatRunsOutEndsOnceItLeavesTheSidebar() {
		assertEquals(List.of("Detlas"), AttackTimerMenu.advanceTimers(Map.of("Detlas", 10), 0L).appeared());
		assertEquals(List.of(), AttackTimerMenu.advanceTimers(Map.of(), 1_000L).ended()); // a re-render blip
		assertEquals(List.of("Detlas"), AttackTimerMenu.advanceTimers(Map.of(), 4_000L).ended());
	}

	@Test
	void timerHiddenWithTimeLeftIsHeldUntilItsWarIsDue() {
		// Five minutes left when the sidebar stops showing it (another sidebar took over).
		AttackTimerMenu.advanceTimers(Map.of("Detlas", 300), 0L);
		AttackTimerMenu.advanceTimers(Map.of(), 1_000L);
		assertEquals(List.of(), AttackTimerMenu.advanceTimers(Map.of(), 60_000L).ended());
		assertEquals(List.of(), AttackTimerMenu.advanceTimers(Map.of(), 309_999L).ended());
		// Due at 300s, ended once the grace after that has passed.
		assertEquals(List.of("Detlas"), AttackTimerMenu.advanceTimers(Map.of(), 310_000L).ended());
	}

	@Test
	void hiddenTimerComingBackIsNotANewTimer() {
		AttackTimerMenu.advanceTimers(Map.of("Detlas", 300), 0L);
		AttackTimerMenu.advanceTimers(Map.of(), 1_000L);
		AttackTimerMenu.advanceTimers(Map.of(), 30_000L);
		AttackTimerMenu.TimerChanges back = AttackTimerMenu.advanceTimers(Map.of("Detlas", 270), 31_000L);
		assertEquals(List.of(), back.appeared());
		assertEquals(List.of(), back.ended());
	}

	@Test
	void newTimerIsThisClientsQueueOnlyIfItsAttackSlotWasJustClickedHere() {
		long now = System.currentTimeMillis();
		assertEquals(List.of(), AttackTimerMenu.matchQueues(List.of("Detlas"), now)); // never clicked

		AttackTimerMenu.noteAttackClick("Detlas");
		assertEquals(List.of(), AttackTimerMenu.matchQueues(List.of("Ragni"), now)); // a different territory
		assertEquals(List.of("Detlas"), AttackTimerMenu.matchQueues(List.of("Detlas"), now));
		assertEquals(List.of(), AttackTimerMenu.matchQueues(List.of("Detlas"), now + 6_000L)); // too long ago
	}

	@Test
	void newTimerSomeoneElseQueuedIsNotClaimed() {
		AttackTimerMenu.putLocalQueuerForTesting("Detlas", BOB);
		AttackTimerMenu.noteAttackClick("Detlas");
		assertEquals(List.of(), AttackTimerMenu.matchQueues(List.of("Detlas"), System.currentTimeMillis()));
	}

	@Test
	void chatAnnouncedAttackShowsWhenTheSidebarDropsIt() {
		AttackTimerMenu.onWarChat("The war for Dodegar's Forge will start in 8 minutes.", 0L);
		AttackTimerMenu.onWarChat("The war for Detlas will start in 1 minute and 30 seconds.", 0L);
		AttackTimerMenu.onWarChat("The war for Ragni will start in 30 seconds.", 0L);

		assertEquals(Map.of("Dodegar's Forge", 480, "Detlas", 90, "Ragni", 30), AttackTimerMenu.chatOnlyTimers(Map.of(), 0L));
		// Counts down, and a timer that is due is gone.
		assertEquals(Map.of("Dodegar's Forge", 450, "Detlas", 60), AttackTimerMenu.chatOnlyTimers(Map.of(), 30_000L));
	}

	@Test
	void chatTimerTheSidebarAlreadyShowsIsNotDoubled() {
		AttackTimerMenu.onWarChat("The war for Guardian of the Forest will start in 9 minutes.", 0L);
		AttackTimerMenu.onWarChat("The war for Detlas Suburbs will start in 3 minutes.", 0L);

		assertEquals(Map.of(), AttackTimerMenu.chatOnlyTimers(Map.of("Guardian of the Forest", 538, "Detlas Suburbs", 180), 1_000L));
		// A cut-off sidebar name is the same attack only when its countdown matches.
		assertEquals(Map.of(), AttackTimerMenu.chatOnlyTimers(Map.of("Guardian of the", 539, "Detlas Suburbs", 180), 1_000L));
		assertEquals(Map.of("Detlas Suburbs", 179), AttackTimerMenu.chatOnlyTimers(Map.of("Guardian of the Forest", 539, "Detlas", 60), 1_000L));
	}

	@Test
	void captureCancelsTheAttack() {
		AttackTimerMenu.onWarChat("The war for Mycelial Expanse will start in 7 minutes.", 0L);
		AttackTimerMenu.onWarChat("Your active attack was canceled and refunded to your headquarter.", 1_000L);
		AttackTimerMenu.onWarChat("[PLHR] captured the territory Mycelial Expanse.", 1_000L);

		assertEquals(Map.of(), AttackTimerMenu.chatOnlyTimers(Map.of(), 2_000L));
		assertEquals(List.of("Mycelial Expanse"), AttackTimerMenu.cancelledAttacksForTesting());

		AttackTimerMenu.onWarChat("[PLHR] has captured the territory Dodegar's Forge.", 3_000L);
		assertEquals(List.of("Mycelial Expanse", "Dodegar's Forge"), AttackTimerMenu.cancelledAttacksForTesting());
	}

	@Test
	void linesThatOnlyLookLikeWarNewsAreIgnored() {
		AttackTimerMenu.onWarChat("If they capture it first your attack will be canceled and refunded.", 0L);
		AttackTimerMenu.onWarChat("Be careful, this territory is also being attacked by Polish Hussars!", 0L);
		AttackTimerMenu.onWarChat("Alice: The war for Detlas will start in 5 minutes.", 0L);
		AttackTimerMenu.onWarChat("The war battle will start in 25 seconds.", 0L);
		AttackTimerMenu.onWarChat("The war for Detlas will start in .", 0L);

		assertEquals(Map.of(), AttackTimerMenu.chatOnlyTimers(Map.of(), 0L));
		assertEquals(List.of(), AttackTimerMenu.cancelledAttacksForTesting());
	}

	@Test
	void worldJoinKeepsTheBoardButResetClearsIt() {
		WarGoer goer = new WarGoer("Carol", "00000000-0000-0000-0000-00000000000c", false);
		AttackTimerMenu.updateBoard(List.of(new WarBoardEntry("Detlas", "High", false, ALICE, List.of(goer))));

		AttackTimerMenu.onWorldJoin();
		assertEquals(ALICE, AttackTimerMenu.queuerForTesting("Detlas"));
		assertEquals(List.of(goer), AttackTimerMenu.goingForTesting("Detlas"));

		AttackTimerMenu.reset();
		assertNull(AttackTimerMenu.queuerForTesting("Detlas"));
		assertNull(AttackTimerMenu.goingForTesting("Detlas"));
	}

	@Test
	void activeAttackOverlaysExcludesWarBoardForTravelers() {
		WarGoer goer = new WarGoer("Carol", "00000000-0000-0000-0000-00000000000c", false);
		AttackTimerMenu.updateBoard(List.of(new WarBoardEntry("Detlas", "High", false, ALICE, List.of(goer))));
		AttackTimerMenu.onWarChat("The war for Detlas will start in 3 minutes.", System.currentTimeMillis());

		List<AttackTimerMenu.Upcoming> live = List.of(new AttackTimerMenu.Upcoming("3:00", "Detlas"));
		List<AttackTimerMenu.ActiveAttack> memberOverlays = AttackTimerMenu.activeAttackOverlays(true, live);
		assertEquals(1, memberOverlays.size());
		assertEquals(ALICE, memberOverlays.get(0).queuer());
		assertEquals(List.of(goer), memberOverlays.get(0).going());
		assertEquals("High", memberOverlays.get(0).defense());

		List<AttackTimerMenu.ActiveAttack> travelerOverlays = AttackTimerMenu.activeAttackOverlays(false, live);
		assertEquals(1, travelerOverlays.size());
		assertNull(travelerOverlays.get(0).queuer());
		assertEquals(List.of(), travelerOverlays.get(0).going());
		assertEquals("", travelerOverlays.get(0).defense());
	}

	@Test
	void disconnectPreservesChatTimersUntilExpiryOrAccountSwitch() {
		UUID acctA = UUID.fromString("00000000-0000-0000-0000-000000000001");
		UUID acctB = UUID.fromString("00000000-0000-0000-0000-000000000002");
		long future = System.currentTimeMillis() + 180_000L;
		AttackTimerMenu.onWorldJoin(acctA);
		AttackTimerMenu.onWarChat("The war for Detlas will start in 3 minutes.", future - 180_000L);
		AttackTimerMenu.updateBoard(List.of(new WarBoardEntry("Detlas", "High", false, ALICE, List.of())));

		AttackTimerMenu.onDisconnect();
		assertNull(AttackTimerMenu.queuerForTesting("Detlas"));
		assertEquals(1, AttackTimerMenu.chatOnlyTimers(Map.of(), System.currentTimeMillis()).size());

		// Reconnecting on the same account keeps the timer; switching accounts clears it.
		AttackTimerMenu.onWorldJoin(acctA);
		assertEquals(1, AttackTimerMenu.chatOnlyTimers(Map.of(), System.currentTimeMillis()).size());

		AttackTimerMenu.onWorldJoin(acctB);
		assertEquals(0, AttackTimerMenu.chatOnlyTimers(Map.of(), System.currentTimeMillis()).size());
	}

	@Test
	void buildActiveAttackOverlaysFallsBackToWarBoardWithoutDuplicatingLiveTimers() {
		WarGoer goer = new WarGoer("Carol", "00000000-0000-0000-0000-00000000000c", false);
		AttackTimerMenu.updateBoard(List.of(new WarBoardEntry("Guardian of the Forest", "High", false, ALICE, List.of()), new WarBoardEntry("Detlas", "Low", false, null, List.of(goer)), new WarBoardEntry("Detlas Suburbs", "Low", false, null, List.of(goer)), new WarBoardEntry("Scouted Only", "Medium", false, null, List.of())));

		List<AttackTimerMenu.ActiveAttack> overlays = AttackTimerMenu.buildActiveAttackOverlays(List.of(new AttackTimerMenu.Upcoming("4:12", "Guardian of the"), new AttackTimerMenu.Upcoming("5:00", "Detlas")));
		assertEquals(3, overlays.size());
		assertEquals("Guardian of the", overlays.get(0).territory());
		assertEquals("4:12", overlays.get(0).timeText());
		assertEquals("Detlas", overlays.get(1).territory());
		assertEquals("Detlas Suburbs", overlays.get(2).territory());
		assertEquals("", overlays.get(2).timeText());
		assertEquals(List.of(goer), overlays.get(2).going());
	}
}
