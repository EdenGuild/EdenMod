package tel.eden.mod.raid;

import java.util.Locale;
import java.util.function.LongSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.sounds.SoundEvents;
import tel.eden.mod.EdenModClient;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.hud.HudPanel;
import tel.eden.mod.hud.HudRender;
import tel.eden.mod.hud.RectangleElement;
import tel.eden.mod.hud.TextElement;

/**
 * The Nameless Anomaly boss, obelisk phase: the Sightseeing Interceptor's gaze picks each
 * player with two chimes at their feet (evoker prepare-summon, pitch 1.0 then 1.5, one second
 * apart), then a trident thunder one second later. About half a second after the thunder a
 * blast lands where that player stood, so the dodge is moving off the spot on the thunder.
 * Driven by those sounds alone: the obelisks rising (warden emerge, pitch 2.0) starts a
 * countdown to the first chime 3 seconds later, then it shows 1, then 2 with a countdown to the
 * beam (timed from the gap between the first two), then BOOM.
 */
public final class WatchedBeamTracker {
	private WatchedBeamTracker() {
	}

	public static final String PANEL = "watchedBeam";
	public static final float DEFAULT_X = 0.45f;
	public static final float DEFAULT_Y = 0.34f;

	static final String CHIME_PATH = "entity.evoker.prepare_summon";
	static final String THUNDER_PATH = "item.trident.thunder";
	static final String EMERGE_PATH = "entity.warden.emerge";
	static final String BOSS_ROOM = "The ##### Anomaly";
	/** Obelisks rise 61 ticks before the first chime of the phase. */
	static final long EMERGE_LEAD_MS = 3050L;
	/** The chimes and thunder play on the targeted player; others' land 16+ blocks away. */
	static final double NEAR_DISTANCE_SQ = 3.0 * 3.0;
	/** The server sends each chime twice in the same tick. */
	static final long DUPLICATE_MS = 250L;
	/** Used when the first chime was missed and there is no gap to measure. */
	static final long DEFAULT_GAP_MS = 1000L;
	static final long MAX_GAP_MS = 3000L;
	/** How long "1" or "2" waits for the next sound before the alert is dropped. */
	static final long STALE_MS = 4000L;
	static final long MOVE_SHOW_MS = 1500L;
	private static final int PANEL_BG = 0x80000000;

	private static long emergeAt;
	private static long firstAt;
	private static long secondAt;
	private static long moveAt;
	private static boolean pinged;
	private static LongSupplier timeSupplier = () -> System.nanoTime() / 1_000_000L;

	static void setTimeSupplier(LongSupplier supplier) {
		timeSupplier = supplier != null ? supplier : () -> System.nanoTime() / 1_000_000L;
	}

	/** Client thread, from the sound packet hook. */
	public static void onSoundPacket(ClientboundSoundPacket packet) {
		EdenModClient mod = EdenModClient.instance();
		if (mod == null || !mod.onWynncraft() || mod.config() == null || !mod.config().watchedBeamHelper) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}
		String path = packet.getSound().value().location().getPath();
		if (!path.equals(EMERGE_PATH) && !path.equals(CHIME_PATH) && !path.equals(THUNDER_PATH)) {
			return;
		}
		// The same sounds play in other rooms and raids.
		if (!inBossRoom(WynntilsRaidBridge.isAvailable(), WynntilsRaidBridge.currentRoomName())) {
			return;
		}
		if (path.equals(EMERGE_PATH)) {
			// Plays at the obelisk corners, below the floor, so no distance check.
			onSound(path, packet.getPitch(), timeSupplier.getAsLong());
			return;
		}
		if (mc.player.distanceToSqr(packet.getX(), packet.getY(), packet.getZ()) > NEAR_DISTANCE_SQ) {
			return;
		}
		onSound(path, packet.getPitch(), timeSupplier.getAsLong());
	}

	/**
	 * Whether the alert may run: in TNA's boss room by Wynntils' room name (named from its
	 * "Survive." objective). Without Wynntils there is no room to check, so it always runs.
	 */
	static boolean inBossRoom(boolean wynntils, String room) {
		return !wynntils || BOSS_ROOM.equals(room);
	}

	static void onSound(String path, float pitch, long now) {
		if (path.equals(EMERGE_PATH)) {
			// Vanilla wardens emerge at pitch 1.0; the obelisks use 2.0.
			if (pitch >= 1.75f && (emergeAt == 0L || now - emergeAt >= DUPLICATE_MS) && firstAt == 0L && moveAt == 0L) {
				emergeAt = now;
			}
			return;
		}
		if (path.equals(THUNDER_PATH)) {
			// A thunder alone is too common to act on; it only confirms a watched sequence.
			if (secondAt != 0L || firstAt != 0L) {
				moveAt = moveAt == 0L ? now : Math.min(moveAt, now);
			}
			return;
		}
		if (!path.equals(CHIME_PATH)) {
			return;
		}
		if (pitch < 1.25f) {
			if (firstAt != 0L && now - firstAt < DUPLICATE_MS) {
				return;
			}
			clear();
			firstAt = now;
			return;
		}
		if (secondAt != 0L && now - secondAt < DUPLICATE_MS) {
			return;
		}
		long gap = firstAt != 0L && now - firstAt <= MAX_GAP_MS ? now - firstAt : DEFAULT_GAP_MS;
		secondAt = now;
		moveAt = now + gap;
		pinged = false;
	}

	/** Ticks the alert: drops it when stale and pings once when BOOM starts. */
	public static void tick() {
		if (emergeAt == 0L && firstAt == 0L && secondAt == 0L) {
			return;
		}
		long now = timeSupplier.getAsLong();
		if (isExpired(now)) {
			clear();
			return;
		}
		if (moveAt != 0L && !pinged && now >= moveAt) {
			ping(Minecraft.getInstance());
		}
	}

	private static void ping(Minecraft mc) {
		pinged = true;
		if (mc != null && mc.getSoundManager() != null) {
			mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING.value(), 2.0f));
		}
	}

	static boolean isExpired(long now) {
		if (moveAt != 0L) {
			return now - moveAt > MOVE_SHOW_MS;
		}
		if (firstAt != 0L) {
			return now - firstAt > STALE_MS;
		}
		return emergeAt != 0L && now - emergeAt > EMERGE_LEAD_MS + STALE_MS;
	}

	/** Null when nothing should show. */
	static String getStatusText(long now) {
		if (isExpired(now)) {
			return null;
		}
		if (moveAt != 0L) {
			if (now >= moveAt) {
				return "3  BOOM!";
			}
			return String.format(Locale.ROOT, "2  |  Beam in %.1fs", (moveAt - now) / 1000.0);
		}
		if (firstAt != 0L) {
			return "1";
		}
		if (emergeAt != 0L) {
			return String.format(Locale.ROOT, "1 in %.1fs", Math.max(0L, emergeAt + EMERGE_LEAD_MS - now) / 1000.0);
		}
		return null;
	}

	static int getStatusColor(long now) {
		if (moveAt != 0L && now >= moveAt) {
			// Flash between red and white every 150 ms.
			return (now / 150L) % 2L == 0L ? 0xFFFF5555 : 0xFFFFFFFF;
		}
		if (moveAt != 0L) {
			return 0xFFFFAA00;
		}
		return firstAt != 0L ? 0xFFFFFF55 : 0xFFAAAAAA;
	}

	public static void render(BridgeConfig config, GuiGraphics graphics) {
		if (config == null || !config.watchedBeamHelper) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.player == null || mc.options.hideGui) {
			return;
		}
		long now = timeSupplier.getAsLong();
		String text = getStatusText(now);
		if (text == null) {
			return;
		}
		int textW = mc.font.width(text);
		int panelW = Math.max(60, textW + 10);
		int panelH = 14;
		HudPanel panel = new HudPanel();
		panel.add(new RectangleElement(0, 0, panelW, panelH, PANEL_BG));
		panel.add(new TextElement(text, (panelW - textW) / 2, 3, getStatusColor(now)));
		HudRender.draw(config, PANEL, DEFAULT_X, DEFAULT_Y, panelW, panelH, panel, graphics);
	}

	private static void clear() {
		emergeAt = 0L;
		firstAt = 0L;
		secondAt = 0L;
		moveAt = 0L;
		pinged = false;
	}

	public static void reset() {
		clear();
	}
}
