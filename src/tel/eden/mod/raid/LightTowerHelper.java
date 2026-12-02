package tel.eden.mod.raid;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.BossEvent;
import net.minecraft.world.phys.Vec3;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.hud.HudPanel;
import tel.eden.mod.hud.HudRender;
import tel.eden.mod.hud.RectangleElement;
import tel.eden.mod.hud.TextElement;
import tel.eden.mod.net.BridgeWebSocketClient;
import tel.eden.mod.raid.tcc.TccLabyrinthTracker;
import tel.eden.mod.war.WarDPS;

/**
 * Tells the Light Tower crystal holder whether they are standing in the Purifying Light, and where
 * any guide who claimed the role (see {@link LightTowerGuide}) is.
 *
 * <p>Only the holder gets the {@code Follow other players if they glow yellow!} boss bar, and
 * its fill is the floor's progress: the server raises it every tick or two while the holder is in
 * the light and sends nothing while they are out. So "in the light" is "the bar rose just now",
 * read from the boss bar packets alone. A fill falling back to 0 is the next floor.
 *
 * <p>While the bar is up this client claims the holder role with EdenBot, which then passes it the
 * positions guides send of themselves. Guide markers come only from those messages, never from
 * the world. Client thread.
 */
public final class LightTowerHelper {
	private LightTowerHelper() {
	}

	public static final String PANEL = "lightTower";
	public static final float DEFAULT_X = 0.45f;
	public static final float DEFAULT_Y = 0.30f;
	static final String BAR_TEXT = "Follow other players if they glow yellow!";
	// The bar rises every 1-2 ticks in the light, with gaps of up to 4 ticks (200ms) between rises.
	static final long OUT_AFTER_MS = 300L;
	static final int FLOORS = 3;
	// The bot drops a holder claim after 15s; resending inside that keeps it.
	static final long CLAIM_INTERVAL_MS = 5_000L;
	// Guides send every 100ms; a marker not refreshed for this long has stopped or dropped out.
	static final long GUIDE_STALE_MS = 1_500L;
	private static final float NEW_FLOOR_DROP = 0.5f;
	private static final int PANEL_BG = 0x80000000;
	private static final int IN_COLOR = 0xFF55FF55;
	private static final int OUT_COLOR = 0xFFFF5555;
	private static final int INFO_COLOR = 0xFFFFFFFF;
	private static final int GUIDE_COLOR = 0xFFFFFF55;
	private static final int ROW_H = 10;
	private static final float RING_RADIUS = 1.25f;
	private static final double BEAM_HEIGHT = 40.0;
	private static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};

	record Guide(String name, double x, double y, double z, long seenMs) {
	}

	private static UUID barId;
	private static float fill;
	private static long lastRiseMs;
	private static int floor;
	private static boolean wasInLight;
	private static boolean claimSent;
	private static long lastClaimMs;
	// Guides by undashed lower-case UUID.
	private static final Map<String, Guide> guides = new LinkedHashMap<>();
	private static LongSupplier timeSupplier = System::currentTimeMillis;
	private static final ClientboundBossEventPacket.Handler BAR_PACKETS = new ClientboundBossEventPacket.Handler() {
		@Override
		public void add(UUID id, Component name, float progress, BossEvent.BossBarColor color, BossEvent.BossBarOverlay overlay, boolean darkenScreen, boolean playMusic, boolean createWorldFog) {
			onName(id, name);
			if (id.equals(barId)) {
				fill = progress;
			}
		}

		@Override
		public void updateName(UUID id, Component name) {
			onName(id, name);
		}

		@Override
		public void updateProgress(UUID id, float progress) {
			if (!id.equals(barId)) {
				return;
			}
			if (progress < fill - NEW_FLOOR_DROP) {
				floor = Math.min(FLOORS, floor + 1);
			} else if (progress > fill) {
				lastRiseMs = timeSupplier.getAsLong();
			}
			fill = progress;
		}

		@Override
		public void remove(UUID id) {
			if (id.equals(barId)) {
				reset();
			}
		}
	};

	static void setTimeSupplier(LongSupplier supplier) {
		timeSupplier = supplier != null ? supplier : System::currentTimeMillis;
	}

	/** Every boss bar packet, ahead of the overlay. Client thread. */
	public static void onBossPacket(ClientboundBossEventPacket packet) {
		packet.dispatch(BAR_PACKETS);
	}

	private static void onName(UUID id, Component name) {
		if (BAR_TEXT.equals(WarDPS.clean(name.getString()).trim())) {
			if (!id.equals(barId)) {
				barId = id;
				fill = 0f;
				lastRiseMs = 0L;
				floor = 1;
			}
		} else if (id.equals(barId)) {
			reset();
		}
	}

	public static boolean active() {
		return barId != null;
	}

	static boolean inLight(long now) {
		return barId != null && lastRiseMs > 0L && now - lastRiseMs <= OUT_AFTER_MS;
	}

	static int floor() {
		return floor;
	}

	static float fill() {
		return fill;
	}

	/** A guide's own position, relayed by EdenBot to this holder. Client thread. */
	public static void onRemoteGuide(BridgeConfig config, String ownUuid, String sender, String senderUuid, boolean guiding, double x, double y, double z) {
		if (config == null || !config.lightTowerHelper || barId == null || senderUuid == null) {
			return;
		}
		String key = senderUuid.replace("-", "").trim().toLowerCase(Locale.ROOT);
		if (key.isEmpty() || key.equalsIgnoreCase(ownUuid)) {
			return;
		}
		if (!guiding) {
			guides.remove(key);
			return;
		}
		if (sender == null || sender.isBlank() || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
			return;
		}
		guides.put(key, new Guide(sender, x, y, z, timeSupplier.getAsLong()));
	}

	/** Guides heard from in the last {@link #GUIDE_STALE_MS}; older ones are dropped. */
	static List<Guide> liveGuides(long now) {
		for (Iterator<Guide> it = guides.values().iterator(); it.hasNext();) {
			if (now - it.next().seenMs() > GUIDE_STALE_MS) {
				it.remove();
			}
		}
		return new ArrayList<>(guides.values());
	}

	/** The arrow pointing from a player facing {@code yaw} (Minecraft degrees) towards an offset. */
	static String arrowFor(float yaw, double dx, double dz) {
		double target = Math.toDegrees(Math.atan2(-dx, dz));
		double relative = ((target - yaw) % 360 + 540) % 360 - 180;
		int index = (int) Math.floorMod(Math.round(relative / 45.0), 8);
		return ARROWS[index];
	}

	/** Step-in and step-out sounds, and the holder claim. Client thread. */
	public static void tick(BridgeConfig config, BridgeWebSocketClient socket) {
		boolean holding = config != null && config.lightTowerHelper && barId != null;
		long now = timeSupplier.getAsLong();
		updateClaim(holding, socket, now);
		if (!holding) {
			wasInLight = false;
			return;
		}
		boolean in = inLight(now);
		if (in != wasInLight) {
			wasInLight = in;
			Minecraft mc = Minecraft.getInstance();
			if (in) {
				mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING, 2.0f));
			} else {
				mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BASS, 0.7f));
			}
		}
	}

	private static void updateClaim(boolean holding, BridgeWebSocketClient socket, long now) {
		if (socket == null || !socket.isConnected()) {
			return;
		}
		if (holding && (!claimSent || now - lastClaimMs >= CLAIM_INTERVAL_MS)) {
			List<String> party = TccLabyrinthTracker.getRaidPartyMembers();
			if (party.isEmpty()) {
				return;
			}
			socket.sendLightHolder(true, party);
			claimSent = true;
			lastClaimMs = now;
		} else if (!holding && claimSent) {
			socket.sendLightHolder(false, TccLabyrinthTracker.getRaidPartyMembers());
			claimSent = false;
		}
	}

	public static void render(BridgeConfig config, GuiGraphics graphics) {
		if (config == null || !config.lightTowerHelper || barId == null) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null || mc.options.hideGui) {
			return;
		}
		long now = timeSupplier.getAsLong();
		boolean in = inLight(now);
		List<String> lines = new ArrayList<>();
		lines.add(in ? "IN THE LIGHT" : "OUT OF THE LIGHT");
		lines.add("Floor " + floor + "/" + FLOORS + " · " + Math.round(fill * 100) + "%");
		for (Guide g : liveGuides(now)) {
			double dx = g.x() - mc.player.getX();
			double dz = g.z() - mc.player.getZ();
			lines.add(arrowFor(mc.player.getYRot(), dx, dz) + " " + g.name() + " " + Math.round(Math.sqrt(dx * dx + dz * dz)) + "m");
		}
		int w = 0;
		for (String line : lines) {
			w = Math.max(w, mc.font.width(line));
		}
		w += 8;
		int h = lines.size() * ROW_H + 4;
		HudPanel panel = new HudPanel();
		panel.add(new RectangleElement(0, 0, w, h, PANEL_BG));
		for (int i = 0; i < lines.size(); i++) {
			int color = i == 0 ? (in ? IN_COLOR : OUT_COLOR) : i == 1 ? INFO_COLOR : GUIDE_COLOR;
			panel.add(new TextElement(lines.get(i), 4, 3 + i * ROW_H, color));
		}
		HudRender.draw(config, PANEL, DEFAULT_X, DEFAULT_Y, w, h, panel, graphics);
	}

	/** Ring and/or beam at each guide's relayed position. Called during the world's gizmo pass. */
	public static void renderWorld(BridgeConfig config) {
		if (config == null || !config.lightTowerHelper || barId == null || (!config.lightTowerRing && !config.lightTowerBeam)) {
			return;
		}
		for (Guide g : liveGuides(timeSupplier.getAsLong())) {
			if (config.lightTowerRing) {
				Gizmos.circle(new Vec3(g.x(), g.y() + 0.05, g.z()), RING_RADIUS, GizmoStyle.stroke(GUIDE_COLOR, 3.0f));
			}
			if (config.lightTowerBeam) {
				Gizmos.line(new Vec3(g.x(), g.y(), g.z()), new Vec3(g.x(), g.y() + BEAM_HEIGHT, g.z()), GUIDE_COLOR, 4.0f).setAlwaysOnTop();
				Gizmos.billboardText(g.name(), new Vec3(g.x(), g.y() + 2.6, g.z()), TextGizmo.Style.forColorAndCentered(GUIDE_COLOR)).setAlwaysOnTop();
			}
		}
	}

	/** Bar gone or a new connection: the room is over for this client. The claim is dropped on the next tick. */
	public static void reset() {
		barId = null;
		fill = 0f;
		lastRiseMs = 0L;
		floor = 0;
		wasInLight = false;
		guides.clear();
	}
}
