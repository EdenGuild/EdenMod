package tel.eden.mod.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import tel.eden.mod.gui.ProgressScreenGuard;
import tel.eden.mod.guild.BackgroundContainerSession;
import tel.eden.mod.map.TerritoryManageMapScreen;

@Mixin(Gui.class)
public abstract class GuiScreenSwitchMixin {
	/** While a background run's progress screen is held, other screen switches leave it where it is; see {@link ProgressScreenGuard}. */
	@Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
	private void edenmod$holdProgressScreen(@Nullable Screen screen, CallbackInfo ci) {
		Minecraft mc = Minecraft.getInstance();
		Screen held = ProgressScreenGuard.replacementFor(mc, screen);
		if (held != null) {
			ci.cancel();
			if (mc.gui.screen() != held) {
				mc.gui.setScreen(held);
			}
			if (screen instanceof AbstractContainerScreen<?>) {
				// The server has already opened that menu for us; close it rather than leave it open unseen.
				BackgroundContainerSession.closeContainerKeepingScreen(mc);
			}
			return;
		}
		if (TerritoryManageMapScreen.shouldCancelWynntilsScreen(mc, screen)) {
			ci.cancel();
			return;
		}
		TerritoryManageMapScreen.onScreenChanged(screen);
		Screen replacement = TerritoryManageMapScreen.interceptScreen(mc, screen);
		if (replacement != null) {
			ci.cancel();
			mc.gui.setScreen(replacement);
		}
	}
}
