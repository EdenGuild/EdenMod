package tel.eden.mod.util;

import com.mojang.blaze3d.platform.InputConstants;
import java.nio.ByteBuffer;
import net.minecraft.client.Minecraft;
import org.lwjgl.sdl.SDLMouse;

/**
 * Raw input queries that used to go through GLFW. Minecraft 26.x uses SDL: key values are SDL scancodes
 * and mouse buttons are numbered from 1 (left, middle, right), not GLFW's 0 (left), 1 (right), 2 (middle).
 */
public final class InputCompat {
	/** SDL_SCANCODE_KP_MINUS; {@link InputConstants} has no constant for it. */
	public static final int KEY_NUMPAD_SUBTRACT = 86;

	private InputCompat() {
	}

	/** True while the given mouse button (an {@code InputConstants.MOUSE_BUTTON_*} value) is held. */
	public static boolean isMouseDown(int button) {
		if (button < 1 || button > 32) {
			return false;
		}
		int mask = SDLMouse.SDL_GetMouseState((java.nio.FloatBuffer) null, (java.nio.FloatBuffer) null);
		return (mask & (1 << (button - 1))) != 0;
	}

	/** The cursor position in GUI-scaled coordinates (the same space Screen mouse events use). */
	public static double[] scaledMousePosition() {
		Minecraft mc = Minecraft.getInstance();
		return new double[]{mc.mouseHandler.getScaledXPos(mc.getWindow()), mc.mouseHandler.getScaledYPos(mc.getWindow())};
	}
}
