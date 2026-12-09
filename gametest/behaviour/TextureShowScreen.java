package behaviour;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** Draws one texture over the whole window, so a screenshot shows exactly what that texture holds. */
final class TextureShowScreen extends Screen {
	private final Identifier texture;

	TextureShowScreen(Identifier texture) {
		super(Component.literal("texture show"));
		this.texture = texture;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		graphics.blit(GuiPipeline.TEXTURED, texture, 0, 0, 0.0f, 0.0f, width, height, 16, 16, 16, 16);
	}
}
