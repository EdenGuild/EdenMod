package tel.eden.mod.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import tel.eden.mod.config.BridgeConfig;

class LightTowerGuideTest {
	private static final List<String> PARTY = List.of("Me", "Holder");

	private static String refusal(BridgeConfig config, boolean connected, boolean wynntils, String room, boolean holding, List<String> party) {
		return LightTowerGuide.refusal(config, connected, wynntils, room, holding, party);
	}

	@Test
	void startsOnlyInLightTowerWithEverythingInPlace() {
		BridgeConfig config = new BridgeConfig();
		assertNull(refusal(config, true, true, "Light Tower", false, PARTY));
	}

	@Test
	void refusesOutsideTheRoomOrWithoutWynntils() {
		BridgeConfig config = new BridgeConfig();
		assertTrue(refusal(config, true, true, "Decaying Tower", false, PARTY).contains("Light Tower"));
		assertTrue(refusal(config, true, true, null, false, PARTY).contains("Light Tower"));
		assertTrue(refusal(config, true, false, "Light Tower", false, PARTY).contains("Wynntils"));
	}

	@Test
	void refusesTheHolderAndMissingPartyOrConnection() {
		BridgeConfig config = new BridgeConfig();
		assertTrue(refusal(config, true, true, "Light Tower", true, PARTY).contains("holding the crystal"));
		assertTrue(refusal(config, false, true, "Light Tower", false, PARTY).contains("connected"));
		assertTrue(refusal(config, true, true, "Light Tower", false, List.of()).contains("party"));
	}

	@Test
	void refusesWhenTheHelperIsOff() {
		BridgeConfig config = new BridgeConfig();
		config.lightTowerHelper = false;
		assertTrue(refusal(config, true, true, "Light Tower", false, PARTY).contains("Light Tower helper"));
		assertEquals(LightTowerGuide.ROOM, "Light Tower");
	}
}
