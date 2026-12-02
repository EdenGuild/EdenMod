package tel.eden.mod.raid;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import java.util.function.LongSupplier;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.net.BridgeWebSocketClient;
import tel.eden.mod.raid.tcc.TccLabyrinthTracker;

/**
 * Light Tower guide role: a party member presses a key to share their own position with the
 * crystal holder while they lead them to the Purifying Light.
 *
 * <p>Nothing here looks at other players: the guide's client sends only where its own player
 * stands, and EdenBot passes it only to party members who claimed the holder role (see
 * {@link LightTowerHelper}). The key only works while Wynntils says this player is in the
 * Light Tower room, and the role ends on leaving it. Client thread.
 */
public final class LightTowerGuide {
	private LightTowerGuide() {
	}

	static final String ROOM = "Light Tower";
	static final long SEND_INTERVAL_MS = 100L;
	static final long ROOM_CHECK_MS = 1000L;

	private static KeyMapping key;
	private static boolean guiding;
	private static long lastSendMs;
	private static long lastRoomCheckMs;
	private static LongSupplier timeSupplier = System::currentTimeMillis;

	public static void registerKeybind(KeyMapping.Category category) {
		key = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.edenmod.light_tower_guide", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, category));
	}

	public static boolean isGuiding() {
		return guiding;
	}

	public static void tick(BridgeConfig config, BridgeWebSocketClient socket) {
		Minecraft mc = Minecraft.getInstance();
		long now = timeSupplier.getAsLong();
		while (key != null && key.consumeClick()) {
			if (guiding) {
				stop(socket, "You stopped guiding.");
			} else {
				start(config, socket, mc, now);
			}
		}
		if (!guiding) {
			return;
		}
		if (config == null || !config.lightTowerHelper || mc.player == null) {
			stop(socket, null);
			return;
		}
		if (now - lastRoomCheckMs >= ROOM_CHECK_MS) {
			lastRoomCheckMs = now;
			if (!ROOM.equals(WynntilsRaidBridge.currentRoomName())) {
				stop(socket, "You left Light Tower, so you stopped guiding.");
				return;
			}
		}
		if (now - lastSendMs < SEND_INTERVAL_MS || socket == null || !socket.isConnected()) {
			return;
		}
		List<String> party = TccLabyrinthTracker.getRaidPartyMembers();
		if (party.isEmpty()) {
			return;
		}
		lastSendMs = now;
		socket.sendLightGuide(mc.player.getX(), mc.player.getY(), mc.player.getZ(), party);
	}

	private static void start(BridgeConfig config, BridgeWebSocketClient socket, Minecraft mc, long now) {
		String refusal = refusal(config, socket != null && socket.isConnected(), WynntilsRaidBridge.isAvailable(), WynntilsRaidBridge.currentRoomName(), LightTowerHelper.active(), TccLabyrinthTracker.getRaidPartyMembers());
		if (refusal != null) {
			tell(mc, refusal, ChatFormatting.RED);
			return;
		}
		guiding = true;
		lastSendMs = 0L;
		lastRoomCheckMs = now;
		tell(mc, "You're guiding: the crystal holder now sees where you are. Press again to stop.", ChatFormatting.YELLOW);
	}

	/** Why the guide key can't start here, or null when it can. */
	static String refusal(BridgeConfig config, boolean connected, boolean wynntils, String room, boolean holding, List<String> party) {
		if (config == null || !config.lightTowerHelper) {
			return "Turn on \"Light Tower helper\" in EdenMod settings first.";
		}
		if (!wynntils) {
			return "The guide key needs Wynntils to know which raid room you're in.";
		}
		if (!ROOM.equals(room)) {
			return "The guide key only works in Nexus of Light's Light Tower.";
		}
		if (holding) {
			return "You're holding the crystal, so you can't guide.";
		}
		if (!connected) {
			return "EdenMod isn't connected to EdenBot right now.";
		}
		if (party == null || party.isEmpty()) {
			return "EdenMod couldn't find your party.";
		}
		return null;
	}

	private static void stop(BridgeWebSocketClient socket, String message) {
		guiding = false;
		if (socket != null && socket.isConnected()) {
			List<String> party = TccLabyrinthTracker.getRaidPartyMembers();
			if (!party.isEmpty()) {
				socket.sendLightGuideStop(party);
			}
		}
		if (message != null) {
			tell(Minecraft.getInstance(), message, ChatFormatting.GRAY);
		}
	}

	private static void tell(Minecraft mc, String text, ChatFormatting color) {
		if (mc.player != null) {
			mc.player.displayClientMessage(Component.literal(text).withStyle(color), false);
		}
	}

	/** New connection or character: the role ends without telling anyone (the holder drops it after a second). */
	public static void reset() {
		guiding = false;
		lastSendMs = 0L;
		lastRoomCheckMs = 0L;
	}
}
