package tel.eden.mod.util;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.storage.LevelData;

/**
 * Points the in-game compass at a world position.
 *
 * <p>{@code /compass <x> <z>} is a Wynntils client command, not a Wynncraft server command: the server answers it
 * with "Invalid command". Wynncraft's own compass is the vanilla one, which follows the level's spawn point, and the
 * server moves it with a spawn-position packet. Without Wynntils this does what that packet does on the client.
 */
public final class WynncraftCompass {
	private WynncraftCompass() {
	}

	/** True if Wynntils is installed, in which case its {@code /compass} command is the way to do it. */
	public static boolean wynntilsHandlesCompass() {
		return FabricLoader.getInstance().isModLoaded("wynntils");
	}

	/** Point the compass at the given block column. Returns false if there is no level to set it on. */
	public static boolean pointAt(int worldX, int worldZ) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		if (level == null) {
			return false;
		}
		if (wynntilsHandlesCompass() && mc.getConnection() != null) {
			mc.getConnection().sendCommand("compass " + worldX + " " + worldZ);
			return true;
		}
		// A compass only looks at x and z; any height will do.
		int y = mc.player != null ? mc.player.blockPosition().getY() : 64;
		level.setRespawnData(LevelData.RespawnData.of(level.dimension(), new BlockPos(worldX, y, worldZ), 0.0f, 0.0f));
		return true;
	}
}
