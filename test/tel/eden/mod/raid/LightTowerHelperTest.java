package tel.eden.mod.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.world.BossEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LightTowerHelperTest {
	private long now = 1_000L;
	private BossEvent bar;

	@BeforeEach
	void setUp() {
		LightTowerHelper.reset();
		LightTowerHelper.setTimeSupplier(() -> now);
		// As the replay shows it: added blank, named for picking up the crystal, then the guide text.
		bar = new BossEvent(UUID.randomUUID(), Component.literal(""), BossEvent.BossBarColor.YELLOW, BossEvent.BossBarOverlay.PROGRESS) {
		};
		send(ClientboundBossEventPacket.createAddPacket(bar));
		rename("Have a player pick up the Decaying Crystal!");
	}

	@AfterEach
	void tearDown() {
		LightTowerHelper.reset();
		LightTowerHelper.setTimeSupplier(null);
	}

	private static void send(ClientboundBossEventPacket packet) {
		LightTowerHelper.onBossPacket(packet);
	}

	private void rename(String name) {
		bar.setName(Component.literal(name));
		send(ClientboundBossEventPacket.createUpdateNamePacket(bar));
	}

	private void fill(float progress) {
		bar.setProgress(progress);
		send(ClientboundBossEventPacket.createUpdateProgressPacket(bar));
	}

	@Test
	void onlyTheHolderBarStartsIt() {
		assertFalse(LightTowerHelper.active());
		rename("§eFollow other players if they glow yellow!");
		assertTrue(LightTowerHelper.active());
		assertEquals(1, LightTowerHelper.floor());
	}

	@Test
	void risingFillIsInTheLightAndSilenceIsOut() {
		rename("Follow other players if they glow yellow!");
		assertFalse(LightTowerHelper.inLight(now), "nothing risen yet");
		fill(0.0026f);
		assertTrue(LightTowerHelper.inLight(now));
		now += 200;
		assertTrue(LightTowerHelper.inLight(now), "a 4-tick gap is still in");
		fill(0.0052f);
		now += LightTowerHelper.OUT_AFTER_MS + 1;
		assertFalse(LightTowerHelper.inLight(now), "no rise for over 300ms is out");
	}

	@Test
	void dropToZeroIsTheNextFloorAndRemovalEndsIt() {
		rename("Follow other players if they glow yellow!");
		fill(0.997f);
		fill(0f);
		assertEquals(2, LightTowerHelper.floor());
		fill(0.998f);
		fill(0f);
		fill(0.5f);
		fill(0f);
		assertEquals(LightTowerHelper.FLOORS, LightTowerHelper.floor(), "never past the last floor");
		send(ClientboundBossEventPacket.createRemovePacket(bar.getId()));
		assertFalse(LightTowerHelper.active());
	}

	@Test
	void otherBarsAreIgnored() {
		rename("Follow other players if they glow yellow!");
		BossEvent other = new BossEvent(UUID.randomUUID(), Component.literal("Seraphic Presence"), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.PROGRESS) {
		};
		send(ClientboundBossEventPacket.createAddPacket(other));
		other.setProgress(0.9f);
		send(ClientboundBossEventPacket.createUpdateProgressPacket(other));
		send(ClientboundBossEventPacket.createRemovePacket(other.getId()));
		assertTrue(LightTowerHelper.active());
		assertFalse(LightTowerHelper.inLight(now));
	}

	private static final String ME = "0000000000000000000000000000000a";
	private static final String GUIDE = "00000000-0000-0000-0000-000000000002";

	@Test
	void guidePositionsOnlyCountWhileHolding() {
		tel.eden.mod.config.BridgeConfig config = new tel.eden.mod.config.BridgeConfig();
		LightTowerHelper.onRemoteGuide(config, ME, "Guide", GUIDE, true, 1, 2, 3);
		assertTrue(LightTowerHelper.liveGuides(now).isEmpty(), "not the holder yet");
		rename("Follow other players if they glow yellow!");
		LightTowerHelper.onRemoteGuide(config, ME, "Guide", GUIDE, true, 1, 2, 3);
		assertEquals(java.util.List.of(new LightTowerHelper.Guide("Guide", 1, 2, 3, now)), LightTowerHelper.liveGuides(now));
		LightTowerHelper.onRemoteGuide(config, ME, "Guide", GUIDE, false, Double.NaN, Double.NaN, Double.NaN);
		assertTrue(LightTowerHelper.liveGuides(now).isEmpty(), "the guide stopped");
	}

	@Test
	void staleOwnAndJunkGuidesAreDropped() {
		tel.eden.mod.config.BridgeConfig config = new tel.eden.mod.config.BridgeConfig();
		rename("Follow other players if they glow yellow!");
		LightTowerHelper.onRemoteGuide(config, ME, "Me", "00000000-0000-0000-0000-00000000000A", true, 1, 2, 3);
		LightTowerHelper.onRemoteGuide(config, ME, "Guide", GUIDE, true, Double.NaN, 2, 3);
		LightTowerHelper.onRemoteGuide(config, ME, "", GUIDE, true, 1, 2, 3);
		assertTrue(LightTowerHelper.liveGuides(now).isEmpty());
		LightTowerHelper.onRemoteGuide(config, ME, "Guide", GUIDE, true, 1, 2, 3);
		now += LightTowerHelper.GUIDE_STALE_MS + 1;
		assertTrue(LightTowerHelper.liveGuides(now).isEmpty(), "no update for 1.5s");
	}

	@Test
	void arrowPointsRelativeToWhereYouFace() {
		// Minecraft yaw 0 faces +z; turning right raises yaw.
		assertEquals("↑", LightTowerHelper.arrowFor(0f, 0, 10));
		assertEquals("↓", LightTowerHelper.arrowFor(0f, 0, -10));
		assertEquals("←", LightTowerHelper.arrowFor(0f, 10, 0));
		assertEquals("→", LightTowerHelper.arrowFor(0f, -10, 0));
		assertEquals("↑", LightTowerHelper.arrowFor(90f, -10, 0));
		assertEquals("↗", LightTowerHelper.arrowFor(0f, -10, 10));
	}
}
