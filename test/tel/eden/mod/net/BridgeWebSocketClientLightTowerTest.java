package tel.eden.mod.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

class BridgeWebSocketClientLightTowerTest {
	@Test
	void holderClaimNamesTheParty() {
		JsonObject obj = BridgeWebSocketClient.lightHolderPayload(true, List.of("Holder", "Guide"));
		assertEquals("lightHolder", obj.get("type").getAsString());
		assertTrue(obj.get("active").getAsBoolean());
		assertEquals(2, obj.getAsJsonArray("party").size());
		assertFalse(BridgeWebSocketClient.lightHolderPayload(false, List.of("Holder")).get("active").getAsBoolean());
	}

	@Test
	void guidePositionAndStop() {
		JsonObject pos = BridgeWebSocketClient.lightGuidePayload(true, 11310.5, 71.0, 1580.25, List.of("Guide", "Holder"));
		assertEquals("lightGuide", pos.get("type").getAsString());
		assertTrue(pos.get("active").getAsBoolean());
		assertEquals(11310.5, pos.get("x").getAsDouble());
		assertEquals(1580.25, pos.get("z").getAsDouble());
		JsonObject stop = BridgeWebSocketClient.lightGuidePayload(false, 0, 0, 0, List.of("Guide"));
		assertFalse(stop.get("active").getAsBoolean());
		assertFalse(stop.has("x"));
	}

	@Test
	void noPartyMeansNothingIsSent() {
		assertNull(BridgeWebSocketClient.lightHolderPayload(true, List.of()));
		assertNull(BridgeWebSocketClient.lightGuidePayload(true, 1, 2, 3, null));
	}
}
