package tel.eden.mod;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.sounds.SoundEvents;
import tel.eden.mod.chat.DiscordChatFormatter;
import tel.eden.mod.gui.AspectGiveawayScreen;
import tel.eden.mod.net.BridgeWebSocketClient;
import tel.eden.mod.net.MailEntry;
import tel.eden.mod.util.WynntilsChatBridge;

/**
 * Offline mail: {@code /eden mail}, the unread inbox the bridge pushes, and the one-time
 * announcement of each new mail per connection. Cleared by {@link #reset()} on disconnect.
 */
public final class MailInbox {
	private final EdenModClient mod;
	// Mail ids already announced this connection, so a world swap's re-send stays quiet;
	// cleared on disconnect so the next login announces unread mail again.
	private final Set<Long> shownMailIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
	// Unread mail from the bot's latest push, shown and acked by /eden mail open.
	private volatile List<MailEntry> mailInbox = List.of();

	MailInbox(EdenModClient mod) {
		this.mod = mod;
	}

	LiteralArgumentBuilder<FabricClientCommandSource> buildMailCommand() {
		return ClientCommandManager.literal("mail").then(ClientCommandManager.literal("open").executes(ctx -> openMail(ctx.getSource()))).then(ClientCommandManager.argument("player", StringArgumentType.word()).suggests(mod::suggestMembers).then(ClientCommandManager.argument("message", StringArgumentType.greedyString()).executes(ctx -> sendMail(ctx.getSource(), StringArgumentType.getString(ctx, "player"), StringArgumentType.getString(ctx, "message")))));
	}

	/** Show the unread mail from the bot's latest push, then ack it so it isn't sent again. */
	private int openMail(FabricClientCommandSource source) {
		List<MailEntry> mails = mailInbox;
		if (mails.isEmpty()) {
			source.sendFeedback(DiscordChatFormatter.pill("mail", "No unread mail."));
			return 1;
		}
		mailInbox = List.of();
		for (MailEntry mail : mails) {
			source.sendFeedback(DiscordChatFormatter.pill("mail", mail.from() + " (" + AspectGiveawayScreen.formatAge(mail.sentAt()) + "): " + mail.content()));
		}
		BridgeWebSocketClient current = mod.socket;
		if (current != null) {
			current.sendMailAck(mails.stream().map(MailEntry::id).toList());
		}
		return 1;
	}

	private int sendMail(FabricClientCommandSource source, String player, String message) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null || !current.sendMail(player, message)) {
			source.sendFeedback(EdenModClient.notConnected());
		}
		return 1;
	}

	void onMailDelivery(java.util.List<MailEntry> mails) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			// No player (mid world swap): the bot re-sends on the next world entry.
			if (mc.player == null) {
				return;
			}
			// Each push carries all unread mail. It waits for /eden mail open, which acks
			// it; this only announces mail not yet announced this connection.
			mailInbox = List.copyOf(mails);
			List<MailEntry> fresh = mails.stream().filter(m -> shownMailIds.add(m.id())).toList();
			if (fresh.isEmpty()) {
				return;
			}
			String from = String.join(", ", fresh.stream().map(MailEntry::from).distinct().toList());
			String unread = mails.size() == 1 ? "1 unread mail" : mails.size() + " unread mails";
			Style open = Style.EMPTY.withColor(ChatFormatting.GREEN).withUnderlined(true).withClickEvent(new ClickEvent.RunCommand("/eden mail open")).withHoverEvent(new HoverEvent.ShowText(Component.literal("/eden mail open")));
			Component line = DiscordChatFormatter.pill("mail", "You have " + unread + " (new from " + from + ")  ").copy().append(Component.literal("[Open]").setStyle(open));
			if (!WynntilsChatBridge.sendToTab(line)) {
				mc.player.displayClientMessage(line, false);
			}
			Component title = Component.literal("You have " + unread);
			Component body = Component.literal("From " + from + " — /eden mail open");
			SystemToast.addOrUpdate(mc.getToastManager(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION, title, body);
			if (mod.config.mailSound) {
				// Envelope rustle, then a two-note "ding-ding": vanilla sounds no Wynncraft cue uses.
				mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BOOK_PAGE_TURN, 1.0f));
				mc.getSoundManager().playDelayed(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_CHIME, 1.0f), 4);
				mc.getSoundManager().playDelayed(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_CHIME, 1.5f), 8);
			}
		});
	}

	/** Forget the inbox and which mails were announced; called on disconnect. */
	void reset() {
		shownMailIds.clear();
		mailInbox = List.of();
	}
}
