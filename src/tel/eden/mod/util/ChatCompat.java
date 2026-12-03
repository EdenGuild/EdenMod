package tel.eden.mod.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

/** Small helpers for chat APIs that Minecraft 26.x removed from {@link Component} and {@link ChatFormatting}. */
public final class ChatCompat {
	private ChatCompat() {
	}

	/** Each non-empty run of text as its own component, with the style that applies to it (the old {@code Component#toFlatList}). */
	public static List<Component> toFlatList(Component component) {
		List<Component> list = new ArrayList<>();
		component.visitUnbounded((style, contents) -> {
			if (!contents.isEmpty()) {
				list.add(Component.literal(contents).withStyle(style));
			}
			return Optional.empty();
		}, Style.EMPTY);
		return list;
	}

	/** The RGB colour of a colour formatting code, or {@code null} for bold, italic, reset and the like. */
	public static Integer colorRgb(ChatFormatting formatting) {
		TextColor color = TextColor.fromLegacyFormat(formatting);
		return color == null ? null : color.getValue();
	}

	/** The character after the section sign, e.g. {@code 'c'} for {@link ChatFormatting#RED}. */
	public static char code(ChatFormatting formatting) {
		return formatting.toString().charAt(1);
	}
}
