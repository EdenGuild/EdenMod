package tel.eden.mod.raid;

import java.lang.reflect.Method;
import net.fabricmc.loader.api.FabricLoader;
import tel.eden.mod.EdenLogger;

/**
 * The raid room Wynntils says this player is in ({@code Models.Raid.getCurrentRoomName()}), read
 * by reflection so EdenMod still runs without Wynntils. Wynntils names the room from the raid
 * scoreboard objective, e.g. NoL's "Purify the decaying..." is {@code Light Tower}.
 */
public final class WynntilsRaidBridge {
	private WynntilsRaidBridge() {
	}

	private static final EdenLogger LOGGER = EdenLogger.get();
	private static boolean initialized;
	private static Object raidModel;
	private static Method currentRoomName;

	/** Whether Wynntils is loaded and its raid model was found. */
	public static boolean isAvailable() {
		ensureLoaded();
		return currentRoomName != null;
	}

	/** The current raid room's name, or null outside a raid or without Wynntils. */
	public static String currentRoomName() {
		if (!isAvailable()) {
			return null;
		}
		try {
			Object name = currentRoomName.invoke(raidModel);
			return name instanceof String s && !s.isBlank() ? s : null;
		} catch (ReflectiveOperationException | RuntimeException e) {
			return null;
		}
	}

	private static synchronized void ensureLoaded() {
		if (initialized) {
			return;
		}
		initialized = true;
		if (!FabricLoader.getInstance().isModLoaded("wynntils")) {
			return;
		}
		try {
			Class<?> models = Class.forName("com.wynntils.core.components.Models");
			raidModel = models.getField("Raid").get(null);
			if (raidModel == null) {
				// Wynntils hasn't built its models yet: look again next time.
				initialized = false;
				return;
			}
			currentRoomName = raidModel.getClass().getMethod("getCurrentRoomName");
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			raidModel = null;
			currentRoomName = null;
			LOGGER.warn("[LightTower] Wynntils raid model not found, guide key disabled: {}", e.toString());
		}
	}
}
