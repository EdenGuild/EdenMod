package tel.eden.mod;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.Locale;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.net.BridgeWebSocketClient;

/**
 * The 1-to-1 Radiance link: {@code /eden radiance}, the bridge's link requests and status,
 * and partners' Radiance casts. Link state itself lives in
 * {@link tel.eden.mod.war.radiance.RadianceTracker}.
 */
public final class RadianceLink {
	private final EdenModClient mod;

	RadianceLink(EdenModClient mod) {
		this.mod = mod;
	}

	/** Build {@code /eden radiance (add <ign> | accept <ign> | deny <ign> | disconnect | view)}. */
	LiteralArgumentBuilder<FabricClientCommandSource> buildRadianceCommand() {
		return ClientCommandManager.literal("radiance").requires(mod.guildOnly).executes(ctx -> {
			viewRadiance(ctx.getSource());
			return 1;
		}).then(ClientCommandManager.literal("view").executes(ctx -> {
			viewRadiance(ctx.getSource());
			return 1;
		})).then(ClientCommandManager.literal("add").then(ClientCommandManager.argument("ign", StringArgumentType.word()).suggests(mod::suggestMembers).executes(ctx -> {
			addRadiance(ctx.getSource(), StringArgumentType.getString(ctx, "ign"));
			return 1;
		}))).then(ClientCommandManager.literal("accept").then(ClientCommandManager.argument("ign", StringArgumentType.word()).suggests(mod::suggestMembers).executes(ctx -> {
			respondRadiance(ctx.getSource(), StringArgumentType.getString(ctx, "ign"), true);
			return 1;
		}))).then(ClientCommandManager.literal("deny").then(ClientCommandManager.argument("ign", StringArgumentType.word()).suggests(mod::suggestMembers).executes(ctx -> {
			respondRadiance(ctx.getSource(), StringArgumentType.getString(ctx, "ign"), false);
			return 1;
		}))).then(ClientCommandManager.literal("disconnect").executes(ctx -> {
			disconnectRadiance(ctx.getSource());
			return 1;
		}));
	}

	private boolean ensureRadianceMember(FabricClientCommandSource source) {
		if (mod.bridgeStatus == EdenModClient.BridgeStatus.TRAVELER || mod.bridgeStatus == EdenModClient.BridgeStatus.NOT_LINKED || mod.bridgeStatus == EdenModClient.BridgeStatus.NOT_MEMBER) {
			source.sendFeedback(Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal("Radiance is exclusive to linked Eden members.").withStyle(ChatFormatting.RED)));
			return false;
		}
		BridgeWebSocketClient current = mod.socket;
		if (current == null || !current.isConnected() || mod.bridgeStatus != EdenModClient.BridgeStatus.FULL) {
			source.sendFeedback(Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal("Unable to reach EdenBot right now — server connection is down.").withStyle(ChatFormatting.RED)));
			return false;
		}
		return true;
	}

	private void addRadiance(FabricClientCommandSource source, String ign) {
		if (!ensureRadianceMember(source)) {
			return;
		}
		BridgeWebSocketClient current = mod.socket;
		if (current == null || !current.sendRadianceAdd(ign, mod.config.radianceSelfTier)) {
			source.sendFeedback(Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal("Failed to send Radiance request.").withStyle(ChatFormatting.RED)));
		}
	}

	private void respondRadiance(FabricClientCommandSource source, String ign, boolean accept) {
		if (!ensureRadianceMember(source)) {
			return;
		}
		BridgeWebSocketClient current = mod.socket;
		if (current == null || !current.sendRadianceRespond(ign, accept, mod.config.radianceSelfTier)) {
			source.sendFeedback(Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal("Failed to send Radiance response.").withStyle(ChatFormatting.RED)));
		}
	}

	private void disconnectRadiance(FabricClientCommandSource source) {
		if (!ensureRadianceMember(source)) {
			return;
		}
		BridgeWebSocketClient current = mod.socket;
		if (current == null || !current.sendRadianceDisconnect()) {
			source.sendFeedback(Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal("Failed to disconnect Radiance link.").withStyle(ChatFormatting.RED)));
		}
	}

	private void viewRadiance(FabricClientCommandSource source) {
		if (mod.isTraveler()) {
			source.sendFeedback(Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal("Radiance is exclusive to linked Eden members.").withStyle(ChatFormatting.RED)));
			return;
		}
		String partner = tel.eden.mod.war.radiance.RadianceTracker.getPartnerName();
		int partnerTier = tel.eden.mod.war.radiance.RadianceTracker.getPartnerTier();
		tel.eden.mod.war.radiance.RadianceTracker.LinkState state = tel.eden.mod.war.radiance.RadianceTracker.getLinkState();
		BridgeWebSocketClient current = mod.socket;
		boolean serverConnected = current != null && current.isConnected();

		MutableComponent statusLine;
		if (mod.bridgeStatus == EdenModClient.BridgeStatus.NOT_LINKED) {
			String msg = partner.isEmpty() ? "Unavailable (your mod is unlinked — exclusive to linked Eden members)" : "Severed with " + partner + " (your mod is unlinked)";
			statusLine = Component.literal(msg).withStyle(ChatFormatting.RED);
		} else if (mod.bridgeStatus == EdenModClient.BridgeStatus.NOT_MEMBER) {
			statusLine = Component.literal("Unavailable (not an Eden member — exclusive to linked Eden members)").withStyle(ChatFormatting.RED);
		} else if (!serverConnected || mod.bridgeStatus == EdenModClient.BridgeStatus.UNKNOWN || state == tel.eden.mod.war.radiance.RadianceTracker.LinkState.SERVER_DOWN) {
			String msg = partner.isEmpty() ? "Severed / Unavailable (EdenBot server is down)" : "Severed with " + partner + " (EdenBot server is down)";
			statusLine = Component.literal(msg).withStyle(ChatFormatting.RED);
		} else {
			statusLine = switch (state) {
				case LINKED -> Component.literal("Linked to ").withStyle(ChatFormatting.GREEN).append(Component.literal(partner).withStyle(ChatFormatting.AQUA)).append(Component.literal(" (Partner Aspect: " + tel.eden.mod.war.radiance.RadianceTracker.formatAspectTier(partnerTier) + ")").withStyle(ChatFormatting.GREEN));
				case PARTNER_OFFLINE -> Component.literal("Severed with " + partner + " (" + partner + " is offline; Aspect: " + tel.eden.mod.war.radiance.RadianceTracker.formatAspectTier(partnerTier) + ")").withStyle(ChatFormatting.GOLD);
				case SEVERED_UNLINKED -> Component.literal("Severed with " + partner + " (partner mod unlinked)").withStyle(ChatFormatting.RED);
				case SERVER_DOWN -> Component.literal("Severed with " + partner + " (EdenBot server is down)").withStyle(ChatFormatting.RED);
				case UNLINKED -> Component.literal("Not linked (/eden radiance add <ign>)").withStyle(ChatFormatting.GRAY);
			};
		}

		MutableComponent out = Component.literal("[Radiance] Status: ").withStyle(ChatFormatting.GOLD).append(statusLine).append(Component.literal("\n  Tracker: ").withStyle(ChatFormatting.GRAY)).append(Component.literal(mod.config.radianceTracker ? "On" : "Off").withStyle(mod.config.radianceTracker ? ChatFormatting.GREEN : ChatFormatting.RED)).append(Component.literal(" | Aspect: ").withStyle(ChatFormatting.GRAY)).append(Component.literal(tel.eden.mod.war.radiance.RadianceTracker.formatAspectTier(mod.config.radianceSelfTier)).withStyle(ChatFormatting.AQUA)).append(Component.literal("\n  Grace: ").withStyle(ChatFormatting.GRAY)).append(Component.literal(String.format(Locale.ROOT, "%.2fs", mod.config.radianceAdvanceNoticeSeconds)).withStyle(ChatFormatting.WHITE)).append(Component.literal(" | Require war: ").withStyle(ChatFormatting.GRAY)).append(Component.literal(mod.config.radianceRequireWar ? "On" : "Off").withStyle(mod.config.radianceRequireWar ? ChatFormatting.GREEN : ChatFormatting.YELLOW)).append(Component.literal("\n  Audio ping: ").withStyle(ChatFormatting.GRAY)).append(Component.literal(mod.config.radiancePing ? String.format(Locale.ROOT, "On (vol %.1f, pitch %.1f)", mod.config.radiancePingVolume, mod.config.radiancePingPitch) : "Off").withStyle(mod.config.radiancePing ? ChatFormatting.GREEN : ChatFormatting.RED)).append(Component.literal(" | Cast prompt: ").withStyle(ChatFormatting.GRAY)).append(Component.literal(String.format(Locale.ROOT, "%.1fs", mod.config.radianceCastPromptSeconds)).withStyle(ChatFormatting.WHITE));
		source.sendFeedback(out);
	}

	public static void syncRadianceTier(BridgeConfig config) {
		if (config == null || EdenModClient.instance == null || !EdenModClient.instance.isFullMember()) {
			return;
		}
		BridgeWebSocketClient current = EdenModClient.instance.socket;
		if (current != null && current.isConnected()) {
			current.sendRadianceTier(config.radianceSelfTier);
		}
	}

	void onRadianceRequest(String sender, int tier) {
		String cleanSender = sender != null ? sender.trim() : "";
		if (!cleanSender.matches("[A-Za-z0-9_]{1,16}")) {
			return;
		}
		mod.displayDirect(() -> {
			MutableComponent acceptBtn = Component.literal("[Accept]").withStyle(Style.EMPTY.withColor(ChatFormatting.GREEN).withBold(true).withClickEvent(new ClickEvent.RunCommand("/eden radiance accept " + cleanSender)).withHoverEvent(new HoverEvent.ShowText(Component.literal("Accept Radiance link with " + cleanSender))));
			MutableComponent denyBtn = Component.literal("[Deny]").withStyle(Style.EMPTY.withColor(ChatFormatting.RED).withBold(true).withClickEvent(new ClickEvent.RunCommand("/eden radiance deny " + cleanSender)).withHoverEvent(new HoverEvent.ShowText(Component.literal("Deny Radiance link from " + cleanSender))));
			return Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal(cleanSender).withStyle(ChatFormatting.AQUA)).append(Component.literal(" wants to link Radiance (Aspect: " + tel.eden.mod.war.radiance.RadianceTracker.formatAspectTier(tier) + ") ").withStyle(ChatFormatting.YELLOW)).append(acceptBtn).append(Component.literal(" ")).append(denyBtn);
		});
	}

	void onRadianceLinked(String partner, int partnerTier, boolean mutual) {
		Minecraft.getInstance().execute(() -> {
			tel.eden.mod.war.radiance.RadianceTracker.setLinked(partner, partnerTier);
			if (!mod.config.radianceTracker) {
				mod.config.radianceTracker = true;
				mod.config.save();
			}
		});
		mod.displayDirect(() -> Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal((mutual ? "Mutual request accepted! " : "") + "Linked with ").withStyle(ChatFormatting.GREEN)).append(Component.literal(partner).withStyle(ChatFormatting.AQUA)).append(Component.literal(" (Aspect: " + tel.eden.mod.war.radiance.RadianceTracker.formatAspectTier(partnerTier) + ").").withStyle(ChatFormatting.GREEN)));
	}

	void onRadianceDisconnected(String partner, boolean initiatedBySelf) {
		Minecraft.getInstance().execute(tel.eden.mod.war.radiance.RadianceTracker::clearLink);
		mod.displayDirect(() -> {
			String msg = initiatedBySelf ? "Disconnected Radiance link with " + partner + "." : partner + " disconnected your Radiance link.";
			return Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal(msg).withStyle(ChatFormatting.YELLOW));
		});
	}

	void onRadianceStatus(String state, String partner, int partnerTier) {
		Minecraft.getInstance().execute(() -> {
			tel.eden.mod.war.radiance.RadianceTracker.LinkState prev = tel.eden.mod.war.radiance.RadianceTracker.getLinkState();
			int prevTier = tel.eden.mod.war.radiance.RadianceTracker.getPartnerTier();
			tel.eden.mod.war.radiance.RadianceTracker.setLinkStatus(state, partner, partnerTier);
			if ("severed_unlinked".equals(state) && prev != tel.eden.mod.war.radiance.RadianceTracker.LinkState.SEVERED_UNLINKED && partner != null && !partner.isBlank()) {
				mod.displayDirect(() -> Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal("Radiance link with " + partner + " was severed (mod unlinked).").withStyle(ChatFormatting.RED)));
			} else if ("linked".equals(state) && prev == tel.eden.mod.war.radiance.RadianceTracker.LinkState.LINKED && prevTier != tel.eden.mod.war.radiance.RadianceTracker.getPartnerTier() && partner != null && !partner.isBlank()) {
				mod.displayDirect(() -> Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal(partner + " updated their Radiance aspect to " + tel.eden.mod.war.radiance.RadianceTracker.formatAspectTier(partnerTier) + ".").withStyle(ChatFormatting.YELLOW)));
			}
		});
	}

	void onRadianceFeedback(boolean ok, String message) {
		if (message != null && !message.isBlank()) {
			mod.displayDirect(() -> Component.literal("[Radiance] ").withStyle(ChatFormatting.GOLD).append(Component.literal(message).withStyle(ok ? ChatFormatting.GREEN : ChatFormatting.RED)));
		}
	}

	void onRadianceCast(String sender, String senderUuid, int tier, long remainingMs, long timestamp) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			if (mc.player == null) {
				return;
			}
			String myUuid = mc.player.getUUID().toString().replace("-", "");
			String cleanSenderUuid = senderUuid != null ? senderUuid.replace("-", "").trim() : "";
			if (!cleanSenderUuid.isEmpty() && cleanSenderUuid.equalsIgnoreCase(myUuid)) {
				return;
			}
			if (sender != null && !sender.isBlank()) {
				if (sender.equalsIgnoreCase(mc.player.getGameProfile().name()) || sender.equalsIgnoreCase(mc.player.getName().getString())) {
					return;
				}
			}
			tel.eden.mod.war.radiance.RadianceTracker.onRemoteCast(mod.config, tier, remainingMs, System.currentTimeMillis(), 0L);
		});
	}
}
