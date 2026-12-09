package tel.eden.mod.mixin;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import tel.eden.mod.chat.InlineChatImages;

/** Draws inline images while chat is closed. */
@Mixin(targets = "net.minecraft.client.gui.components.ChatComponent$DrawingBackgroundGraphicsAccess")
public class ChatBackgroundGraphicsMixin {
	@Shadow
	@Final
	private GuiGraphicsExtractor graphics;

	@Inject(method = "handleMessage", at = @At("RETURN"))
	private void edenmod$drawInlineImage(int textY, float opacity, FormattedCharSequence line, CallbackInfoReturnable<Boolean> cir) {
		InlineChatImages.renderRow(this.graphics, textY, opacity, line);
	}
}
