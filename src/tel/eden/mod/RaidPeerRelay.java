package tel.eden.mod;

import net.minecraft.client.Minecraft;

/**
 * In-raid messages from party members' mods: TCC labyrinth positions, golems and exits, Blood
 * Pool levels, Light Tower guide positions and Athanatic Witness kills. Each is handed to its
 * tracker on the client thread, skipping the player's own echoes.
 */
public final class RaidPeerRelay {
	private final EdenModClient mod;

	RaidPeerRelay(EdenModClient mod) {
		this.mod = mod;
	}

	void onTccMapPos(String sender, String senderUuid, double x, double y, double z, float yaw, boolean isWings) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			if (mc.player != null) {
				String myUuid = mc.player.getUUID().toString().replace("-", "");
				String cleanSenderUuid = senderUuid != null ? senderUuid.replace("-", "").trim() : "";
				if (!cleanSenderUuid.isEmpty() && cleanSenderUuid.equalsIgnoreCase(myUuid)) {
					return;
				}
			}
			tel.eden.mod.raid.tcc.TccLabyrinthTracker.onPeerPosition(sender, senderUuid, x, y, z, yaw, isWings);
		});
	}

	void onTccGolemDefeated(String sender, String golemId) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> tel.eden.mod.raid.tcc.TccLabyrinthTracker.onPeerGolemDefeated(golemId));
	}

	void onTccExitReached(String sender, String path, double x, double z) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			if (mc.player != null && sender != null && sender.equalsIgnoreCase(mc.player.getScoreboardName())) {
				return;
			}
			tel.eden.mod.raid.tcc.TccLabyrinthTracker.onPeerExitReached(sender, path, x, z, mod.config);
		});
	}

	void onBloodPool(String sender, String senderUuid, int pct, int cap) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			if (mc.player != null) {
				tel.eden.mod.raid.BloodPoolTracker.onRemote(mod.config, mc.player.getUUID().toString().replace("-", ""), sender, senderUuid, pct, cap);
			}
		});
	}

	void onLightGuide(String sender, String senderUuid, boolean guiding, double x, double y, double z) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			if (mc.player != null) {
				tel.eden.mod.raid.LightTowerHelper.onRemoteGuide(mod.config, mc.player.getUUID().toString().replace("-", ""), sender, senderUuid, guiding, x, y, z);
			}
		});
	}

	void onWitnessKill(String sender, String senderUuid, long timestamp) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			if (mc.player == null) {
				return;
			}
			String myUuid = mc.player.getUUID().toString().replace("-", "");
			String cleanSenderUuid = senderUuid != null ? senderUuid.replace("-", "").trim() : "";
			if (!cleanSenderUuid.isEmpty() && cleanSenderUuid.equalsIgnoreCase(myUuid)) {
				return;
			}
			if (sender != null && !sender.isBlank()) {
				if (sender.equalsIgnoreCase(mc.player.getGameProfile().name()) || sender.equalsIgnoreCase(mc.player.getName().getString())) {
					return;
				}
			}
			tel.eden.mod.raid.WitnessCooldownTracker.onRemoteWitnessKill(sender);
		});
	}
}
