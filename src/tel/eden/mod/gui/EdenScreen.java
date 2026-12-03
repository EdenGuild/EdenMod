package tel.eden.mod.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Base of every EdenMod screen: gives them all the same backdrop, see {@link EdenBackdrop}. */
public abstract class EdenScreen extends Screen implements EdenBackdrop {
	protected EdenScreen(Component title) {
		super(title);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor guiGraphics) {
		super.extractBackground(guiGraphics);
		guiGraphics.fill(0, 0, this.width, this.height, DIM);
	}

	// Vanilla's own darkening is left out; the dim above replaces it, and the blur is capped by OptionsMixin.
	@Override
	protected void extractMenuBackground(GuiGraphicsExtractor guiGraphics) {
	}

	@Override
	protected void extractMenuBackground(GuiGraphicsExtractor guiGraphics, int x, int y, int width, int height) {
	}
}
