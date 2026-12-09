package support.mixin;

import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.lwjgl.sdl.SDLVideo;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * In background mode the game window is created hidden, so it never flashes on screen while the
 * game loads. Hiding it from the test itself comes too late: resources take several seconds to
 * load first.
 */
@Mixin(Window.class)
abstract class WindowMixin {
	@Redirect(method = "show", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_ShowWindow(J)Z", remap = false))
	private boolean edenmod$keepHiddenInBackgroundMode(long window) {
		if (Boolean.getBoolean("edenmod.gametest.background")) {
			System.out.println("[gametest] keeping the game window hidden");
			return true;
		}
		return SDLVideo.SDL_ShowWindow(window);
	}
}
