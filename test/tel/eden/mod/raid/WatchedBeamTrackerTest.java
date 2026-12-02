package tel.eden.mod.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Timings are from a TNA replay (2026-11-30): ticks x 50 ms, sounds heard at the recorder's feet. */
class WatchedBeamTrackerTest {

	private static final String CHIME = WatchedBeamTracker.CHIME_PATH;
	private static final String THUNDER = WatchedBeamTracker.THUNDER_PATH;

	@BeforeEach
	void setUp() {
		WatchedBeamTracker.reset();
	}

	@AfterEach
	void tearDown() {
		WatchedBeamTracker.reset();
	}

	private static long tick(int t) {
		return t * 50L;
	}

	@Test
	void replayVolleyCountsOneTwoThenMove() {
		// Each chime arrives twice in the same tick.
		WatchedBeamTracker.onSound(CHIME, 1.0f, tick(758));
		WatchedBeamTracker.onSound(CHIME, 1.0f, tick(758));
		assertEquals("1", WatchedBeamTracker.getStatusText(tick(770)));

		WatchedBeamTracker.onSound(CHIME, 1.5f, tick(778));
		WatchedBeamTracker.onSound(CHIME, 1.5f, tick(778));
		// Gap was 20 ticks, so the third is predicted at tick 798.
		assertEquals("2  |  Beam in 1.0s", WatchedBeamTracker.getStatusText(tick(778)));
		assertEquals("2  |  Beam in 0.5s", WatchedBeamTracker.getStatusText(tick(788)));
		assertEquals("3  BOOM!", WatchedBeamTracker.getStatusText(tick(798)));

		// The real thunder came a tick late; it must not push MOVE back.
		WatchedBeamTracker.onSound(THUNDER, 0.8f, tick(799));
		assertEquals("3  BOOM!", WatchedBeamTracker.getStatusText(tick(808)));
		assertNull(WatchedBeamTracker.getStatusText(tick(798) + WatchedBeamTracker.MOVE_SHOW_MS + 1));
	}

	@Test
	void obelisksRisingCountsDownToTheFirstChime() {
		String emerge = WatchedBeamTracker.EMERGE_PATH;
		// Played at two corners in the same tick.
		WatchedBeamTracker.onSound(emerge, 2.0f, tick(697));
		WatchedBeamTracker.onSound(emerge, 2.0f, tick(697));
		assertEquals("1 in 3.0s", WatchedBeamTracker.getStatusText(tick(697) + 50));
		assertEquals("1 in 1.0s", WatchedBeamTracker.getStatusText(tick(738)));
		WatchedBeamTracker.onSound(CHIME, 1.0f, tick(758));
		assertEquals("1", WatchedBeamTracker.getStatusText(tick(758)));
	}

	@Test
	void vanillaWardenEmergeIsIgnored() {
		WatchedBeamTracker.onSound(WatchedBeamTracker.EMERGE_PATH, 1.0f, tick(100));
		assertNull(WatchedBeamTracker.getStatusText(tick(101)));
	}

	@Test
	void emergeCountdownExpiresWithoutAChime() {
		WatchedBeamTracker.onSound(WatchedBeamTracker.EMERGE_PATH, 2.0f, tick(100));
		long last = tick(100) + WatchedBeamTracker.EMERGE_LEAD_MS + WatchedBeamTracker.STALE_MS;
		assertEquals("1 in 0.0s", WatchedBeamTracker.getStatusText(last));
		assertNull(WatchedBeamTracker.getStatusText(last + 1));
	}

	@Test
	void earlyThunderStartsMoveImmediately() {
		WatchedBeamTracker.onSound(CHIME, 1.0f, tick(820));
		WatchedBeamTracker.onSound(CHIME, 1.5f, tick(840));
		WatchedBeamTracker.onSound(THUNDER, 0.8f, tick(855));
		assertEquals("3  BOOM!", WatchedBeamTracker.getStatusText(tick(855)));
	}

	@Test
	void missedFirstChimeFallsBackToOneSecond() {
		WatchedBeamTracker.onSound(CHIME, 1.5f, tick(840));
		assertEquals("2  |  Beam in 1.0s", WatchedBeamTracker.getStatusText(tick(840)));
	}

	@Test
	void thunderWithoutChimesIsIgnored() {
		WatchedBeamTracker.onSound(THUNDER, 0.8f, tick(100));
		assertNull(WatchedBeamTracker.getStatusText(tick(100)));
	}

	@Test
	void loneFirstChimeExpires() {
		WatchedBeamTracker.onSound(CHIME, 1.0f, tick(100));
		assertEquals("1", WatchedBeamTracker.getStatusText(tick(100) + WatchedBeamTracker.STALE_MS));
		assertNull(WatchedBeamTracker.getStatusText(tick(100) + WatchedBeamTracker.STALE_MS + 1));
	}

	@Test
	void newFirstChimeStartsAFreshVolley() {
		WatchedBeamTracker.onSound(CHIME, 1.0f, tick(758));
		WatchedBeamTracker.onSound(CHIME, 1.5f, tick(778));
		WatchedBeamTracker.onSound(CHIME, 1.0f, tick(820));
		assertEquals("1", WatchedBeamTracker.getStatusText(tick(821)));
	}

	@Test
	void onlyRunsInTheBossRoomWhenWynntilsKnowsTheRoom() {
		assertTrue(WatchedBeamTracker.inBossRoom(true, "The ##### Anomaly"));
		assertFalse(WatchedBeamTracker.inBossRoom(true, "Twisted Jungle"));
		assertFalse(WatchedBeamTracker.inBossRoom(true, ""));
		assertFalse(WatchedBeamTracker.inBossRoom(true, null));
		assertTrue(WatchedBeamTracker.inBossRoom(false, null));
	}
}
