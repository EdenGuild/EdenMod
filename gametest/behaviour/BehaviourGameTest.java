package behaviour;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import support.Failures;
import support.Output;
import support.Worlds;
import tel.eden.mod.gui.GiftProgressScreen;
import tel.eden.mod.gui.ProgressScreenGuard;
import tel.eden.mod.render.Gammabright;
import tel.eden.mod.util.BabyPlayerEmoteTracker;

/**
 * Checks that EdenMod does the right thing in a real client, in one shared world. Each check is a
 * method that gets a clean world (no entities but the player) and throws if the behaviour is wrong.
 * Add a check by writing a method and calling it from {@link #runTest}.
 */
public final class BehaviourGameTest implements FabricClientGameTest {
	/** Around the ring display. Integer summon coordinates are centred on the block, so it is at 3.5, -59, 0.5 and not 3, -59, 0. */
	private static final AABB RING_AREA = new AABB(2, -60, -1, 5, -58, 2);
	/** Generous: a two-core CI runner can leave the server seconds behind. */
	private static final int WAIT_TICKS = 600;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Output.enabled("behaviour")) {
			Failures.run("behaviour", () -> runSuite(context));
		}
	}

	private void runSuite(ClientGameTestContext context) {
		try (TestSingleplayerContext world = Worlds.open(context)) {
			TestServerContext server = world.getServer();
			server.runCommand("gamemode creative @p");

			cleanWorld(context, server);
			babyModeIgnoresDisplaysNearAMountedRider(context, server);
			gammabrightBrightensTheFrame(context, server);
			progressScreenSurvivesScreenSwitches(context, server);
			compassPointsWhereTheMapSays(context);
		}
		Output.marker("behaviour.ok");
	}

	/**
	 * The territory map's "Compass" button used to send {@code /compass <x> <z>}, which is a Wynntils command: Wynncraft
	 * answers it with "Invalid command". Without Wynntils the compass has to be moved on the client, so the level's
	 * spawn point (what a compass follows) must end up at the requested column.
	 */
	private static void compassPointsWhereTheMapSays(ClientGameTestContext context) {
		boolean[] moved = new boolean[1];
		int[] target = new int[2];
		context.runOnClient(client -> {
			moved[0] = tel.eden.mod.util.WynncraftCompass.pointAt(-176, -4575);
			var spawn = client.level.getRespawnData().pos();
			target[0] = spawn.getX();
			target[1] = spawn.getZ();
		});
		if (!moved[0] || target[0] != -176 || target[1] != -4575) {
			throw new AssertionError("The compass was not pointed at (-176, -4575): moved=" + moved[0] + ", spawn x/z=" + target[0] + "/" + target[1]);
		}
	}

	/** Back to the player alone at the origin, so one check cannot see another's entities. */
	private static void cleanWorld(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("ride @p dismount");
		server.runCommand("kill @e[type=!player]");
		server.runCommand("tp @p 0 -60 0 0 0");
		context.waitFor(client -> client.player.position().distanceToSqr(0, -60, 0) < 1.0, WAIT_TICKS);
	}

	/**
	 * Baby mode must not treat things merely near a mounted rider as part of the rider.
	 *
	 * <p>Wynncraft draws a mount in the same packed format as an emote, so a rider counts as
	 * "active" for the whole ride. Time-trial rings and mobs that came within five blocks were then
	 * scaled about the rider's feet and appeared to shrink and sink. Run on foot, the same display
	 * is a legitimate emote companion, so the second half proves this check can tell the difference.
	 */
	private static void babyModeIgnoresDisplaysNearAMountedRider(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("summon horse 0 -60 0 {Tame:1b,NoAI:1b,Tags:[\"behaviour-mount\"]}");
		// A ring-like display three blocks from the rider, not attached to anything.
		server.runCommand("summon item_display 3 -59 0 {item:{id:\"minecraft:oak_boat\",count:1}}");
		// Wait for the condition, not a number of ticks: a small CI runner can leave the server
		// seconds behind, so the client has not been told about the entities yet.
		context.waitFor(client -> !client.level.getEntitiesOfClass(Display.ItemDisplay.class, RING_AREA).isEmpty(), WAIT_TICKS);

		server.runCommand("ride @p mount @e[tag=behaviour-mount,limit=1]");
		context.waitFor(client -> client.player.getRootVehicle() != client.player, WAIT_TICKS);
		check(ownerNear(context) == null, "a mounted rider must not own a display that is only nearby");

		server.runCommand("ride @p dismount");
		context.waitFor(client -> client.player.getRootVehicle() == client.player, WAIT_TICKS);
		check(ownerNear(context) != null, "on foot, the same nearby display should still be matched as an emote companion");
	}

	/** Marks the local player as mid-emote, then asks who owns the ring display; both in one client call so the grace window cannot lapse. */
	private static AbstractClientPlayer ownerNear(ClientGameTestContext context) {
		return context.computeOnClient(client -> {
			BabyPlayerEmoteTracker.markActive(client.player.getUUID());
			List<Display.ItemDisplay> displays = client.level.getEntitiesOfClass(Display.ItemDisplay.class, RING_AREA);
			check(!displays.isEmpty(), "the ring display was not found on the client");
			Entity ring = displays.getFirst();
			return BabyPlayerEmoteTracker.findActiveOwner(ring);
		});
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	/**
	 * Gammabright is a post effect injected into the game renderer, so a Minecraft update that moves the
	 * injection point turns it into a silent no-op. Compare the same night scene with it off and on.
	 */
	private static void gammabrightBrightensTheFrame(ClientGameTestContext context, TestServerContext server) {
		cleanWorld(context, server);
		server.runCommand("time set midnight");
		context.waitTicks(20);
		double off = averageBrightness(context.takeScreenshot("gammabright-off"));
		Gammabright.setEnabled(true);
		context.waitTicks(5);
		double on = averageBrightness(context.takeScreenshot("gammabright-on"));
		Gammabright.setEnabled(false);
		if (on < off * 1.3) {
			throw new AssertionError(String.format("Gammabright barely changed the night scene: average brightness %.1f off, %.1f on", off, on));
		}
	}

	private static double averageBrightness(Path screenshot) {
		try {
			BufferedImage image = ImageIO.read(screenshot.toFile());
			long sum = 0;
			for (int y = 0; y < image.getHeight(); y++) {
				for (int x = 0; x < image.getWidth(); x++) {
					int rgb = image.getRGB(x, y);
					sum += ((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF);
				}
			}
			return sum / (3.0 * image.getWidth() * image.getHeight());
		} catch (IOException e) {
			throw new IllegalStateException("Could not read " + screenshot, e);
		}
	}

	/**
	 * A gift or payout holds the player behind its progress screen. Wynncraft opening a menu, a teleporter or a
	 * closing container must not take it down while the run is still going, or the player is free to move and
	 * even to open other menus mid-run.
	 */
	private static void progressScreenSurvivesScreenSwitches(ClientGameTestContext context, TestServerContext server) {
		cleanWorld(context, server);
		GiftProgressScreen[] shown = new GiftProgressScreen[1];
		context.runOnClient(client -> {
			shown[0] = new GiftProgressScreen("Test Gift", () -> {
			});
			client.setScreen(shown[0]);
		});
		GiftProgressScreen progress = shown[0];
		context.waitTicks(3);
		context.runOnClient(client -> client.setScreen(null));
		context.runOnClient(client -> client.setScreen(new ChatScreen("", false)));
		context.runOnClient(client -> client.setScreen(new InventoryScreen(client.player)));
		context.waitTicks(3);
		Screen during = context.computeOnClient(client -> client.screen);
		context.runOnClient(client -> progress.onDone());
		context.waitTicks(3);
		Screen after = context.computeOnClient(client -> client.screen);
		ProgressScreenGuard.releaseAll();
		if (during != progress) {
			throw new AssertionError("The progress screen was replaced mid-run by " + (during == null ? "no screen" : during.getClass().getSimpleName()));
		}
		if (after != null) {
			throw new AssertionError("The progress screen did not close when its run finished; now showing " + after.getClass().getSimpleName());
		}
	}
}
