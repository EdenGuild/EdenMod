package tel.eden.mod.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

/**
 * Shows a linked image inside chat. The message reserves {@link #ROWS} extra lines, each holding one
 * invisible glyph that says which slice of the image belongs there, and chat draws that slice with the
 * line. Scrolling, fading and chat scale therefore need no handling of their own.
 */
public final class InlineChatImages {
	/** The invisible glyphs build.gradle adds to the emote font; keep these three in step with it. */
	static final int ROW_BASE = 0xF800;
	static final int ROWS = 8;
	static final int ROW_WIDTH = 72;

	private InlineChatImages() {
	}

	/** The lines that hold the first image linked in {@code body}; empty if it links none. */
	static List<Component> rowsFor(Component body) {
		Optional<Style> link = body.visitUnbounded((style, text) -> isImageLink(style) ? Optional.of(style) : Optional.empty(), Style.EMPTY);
		if (link.isEmpty()) {
			return List.of();
		}
		// Same click and hover as the [Image] label, so the picture itself can be opened or enlarged.
		Style rowStyle = link.get().withUnderlined(false).withFont(EmoteRegistry.font());
		List<Component> rows = new ArrayList<>(ROWS);
		for (int row = 0; row < ROWS; row++) {
			rows.add(Component.literal(Character.toString(ROW_BASE + row)).withStyle(rowStyle));
		}
		return rows;
	}

	private static boolean isImageLink(Style style) {
		return style.getClickEvent() instanceof ClickEvent.OpenUrl && style.getHoverEvent() instanceof HoverEvent.ShowText hover && hover.value().getString().contains(ImagePreviewManager.HOVER_MARKER);
	}

	/** Draw {@code line}'s slice of an image, if it is one of ours. {@code textY} is where chat draws the line's text. */
	public static void renderRow(GuiGraphicsExtractor graphics, int textY, float opacity, FormattedCharSequence line) {
		int[] row = {-1};
		String[] url = {null};
		line.accept((index, style, codepoint) -> {
			if (codepoint < ROW_BASE || codepoint >= ROW_BASE + ROWS || !EmoteRegistry.font().equals(style.getFont()) || !(style.getClickEvent() instanceof ClickEvent.OpenUrl open)) {
				return true;
			}
			row[0] = codepoint - ROW_BASE;
			url[0] = open.uri().toString();
			return false;
		});
		if (url[0] == null) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		// The line box, from the same sums as ChatComponent.render.
		double spacing = mc.options.chatLineSpacing().get();
		int lineHeight = (int) (mc.font.lineHeight * (spacing + 1.0));
		int top = textY + (int) Math.round(8.0 * (spacing + 1.0) - 4.0 * spacing) - lineHeight;
		int x = mc.font.width(line) - ROW_WIDTH;
		ImagePreviewManager.renderSlice(graphics, url[0], row[0], ROWS, x, top, lineHeight, DiscordChatFormatter.chatWidth(mc) - x, opacity);
	}
}
