package tel.eden.mod;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import tel.eden.mod.chat.PartyFormatter;
import tel.eden.mod.gui.PartyCreateScreen;
import tel.eden.mod.gui.PartyListScreen;
import tel.eden.mod.gui.PartyManageScreen;
import tel.eden.mod.net.BridgeWebSocketClient;
import tel.eden.mod.net.PartyInfo;

/**
 * Raid parties: the bridge's party finder ({@code /eden party}, {@code /eden anni} and the party
 * screens), the known-party list it pushes, and the in-game {@code /party} commands queued for
 * a party the player hosts.
 */
public final class Parties {
	private final EdenModClient mod;
	// Spaces out the "party create" + each "party <ign>" invite so Wynncraft has time
	// to register the new party before the invites land.
	private static final long PARTY_COMMAND_DELAY_MS = 400L;
	private final java.util.concurrent.atomic.AtomicInteger partyCommandGeneration = new java.util.concurrent.atomic.AtomicInteger();
	// Mutated on the inbound-message path and read from GUI screens on the render
	// thread. Each change publishes one immutable snapshot through this volatile field,
	// so readers cannot observe the remove/add or clear/addAll halves of an update.
	private volatile java.util.List<PartyInfo> knownParties = java.util.List.of();
	private volatile boolean festivalEnabled = false;
	private volatile boolean annihilationActive = false;

	Parties(EdenModClient mod) {
		this.mod = mod;
	}

	public boolean isFestivalEnabled() {
		return festivalEnabled;
	}

	public boolean isAnnihilationActive() {
		return annihilationActive;
	}

	public PartyInfo activeParty() {
		String ign = EdenModClient.playerName();
		if (ign == null || ign.isBlank()) {
			return null;
		}
		for (PartyInfo party : knownParties) {
			if (party.host().equalsIgnoreCase(ign) || party.members().stream().anyMatch(m -> m.equalsIgnoreCase(ign))) {
				return party;
			}
		}
		return null;
	}

	/** An immutable snapshot of the currently known parties, safe to read off-thread. */
	public java.util.List<PartyInfo> knownParties() {
		return knownParties;
	}

	private synchronized void updateKnownParty(String event, PartyInfo party) {
		java.util.List<PartyInfo> updated = new java.util.ArrayList<>(knownParties);
		updated.removeIf(existing -> existing.id() == party.id());
		if (!event.equals("closed")) {
			updated.add(party);
		}
		knownParties = java.util.List.copyOf(updated);
	}

	private synchronized void replaceKnownParties(java.util.List<PartyInfo> parties) {
		knownParties = java.util.List.copyOf(parties);
	}

	private int openPartyCreateGui(FabricClientCommandSource source) {
		return openPartyCreateGui(source, null);
	}

	private int openPartyCreateGui(FabricClientCommandSource source, String target) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> mc.setScreen(new PartyCreateScreen(mc.screen, mod, target)));
		return 1;
	}

	private int openPartyListGui(FabricClientCommandSource source) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> mc.setScreen(new PartyListScreen(mc.screen, mod)));
		return 1;
	}

	private int openPartyManageGui(FabricClientCommandSource source) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			PartyInfo hostedParty = hostedParty();
			if (hostedParty != null) {
				mc.setScreen(new PartyManageScreen(mc.screen, mod, hostedParty));
			} else if (mc.player != null) {
				mc.player.displayClientMessage(Component.literal("You are not hosting a party!").withStyle(net.minecraft.ChatFormatting.RED), false);
			}
		});
		return 1;
	}

	private PartyInfo hostedParty() {
		String ign = EdenModClient.playerName();
		if (ign == null) {
			return null;
		}
		for (PartyInfo party : knownParties()) {
			if (party.host().equalsIgnoreCase(ign)) {
				return party;
			}
		}
		return null;
	}

	private LiteralArgumentBuilder<FabricClientCommandSource> otherLiteral() {
		return ClientCommandManager.literal("other").executes(ctx -> openPartyCreateGui(ctx.getSource(), "Other")).then(ClientCommandManager.argument("size", IntegerArgumentType.integer(2, 10)).executes(ctx -> partyOpen(ctx.getSource(), "Other", IntegerArgumentType.getInteger(ctx, "size"), "", 0)).then(ClientCommandManager.argument("filled", IntegerArgumentType.integer(0, 8)).executes(ctx -> partyOpen(ctx.getSource(), "Other", IntegerArgumentType.getInteger(ctx, "size"), "", IntegerArgumentType.getInteger(ctx, "filled"))).then(ClientCommandManager.argument("note", StringArgumentType.greedyString()).executes(ctx -> partyOpen(ctx.getSource(), "Other", IntegerArgumentType.getInteger(ctx, "size"), StringArgumentType.getString(ctx, "note"), IntegerArgumentType.getInteger(ctx, "filled"))))).then(ClientCommandManager.argument("note", StringArgumentType.greedyString()).executes(ctx -> partyOpen(ctx.getSource(), "Other", IntegerArgumentType.getInteger(ctx, "size"), StringArgumentType.getString(ctx, "note"), 0)))).then(ClientCommandManager.argument("note", StringArgumentType.greedyString()).executes(ctx -> partyOpen(ctx.getSource(), "Other", 4, StringArgumentType.getString(ctx, "note"), 0)));
	}

	/** Build the {@code /eden party ...} subcommand tree (list/create/join/leave). */
	LiteralArgumentBuilder<FabricClientCommandSource> buildPartyCommand() {
		return ClientCommandManager.literal("party").executes(ctx -> openPartyListGui(ctx.getSource())).then(ClientCommandManager.literal("list").executes(ctx -> openPartyListGui(ctx.getSource()))).then(ClientCommandManager.literal("create").executes(ctx -> openPartyCreateGui(ctx.getSource())).then(raidLiteral("notg", "Nest of the Grootslangs")).then(raidLiteral("nol", "Orphion's Nexus of Light")).then(raidLiteral("tcc", "The Canyon Colossus")).then(raidLiteral("tna", "The Nameless Anomaly")).then(raidLiteral("wtp", "The Wartorn Palace")).then(otherLiteral())).then(ClientCommandManager.literal("join").executes(ctx -> openPartyListGui(ctx.getSource())).then(ClientCommandManager.argument("id", IntegerArgumentType.integer()).executes(ctx -> partyJoin(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "id"))))).then(ClientCommandManager.literal("leave").executes(ctx -> partyLeave(ctx.getSource(), null)).then(ClientCommandManager.argument("id", IntegerArgumentType.integer()).executes(ctx -> partyLeave(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "id")))))
					// Driven by the "[Create party]" prompt shown when a party fills: runs
					// /party create then invites each listed member in-game.
					.then(ClientCommandManager.literal("makeingame").then(ClientCommandManager.argument("members", StringArgumentType.greedyString()).executes(ctx -> makeInGameParty(ctx.getSource(), StringArgumentType.getString(ctx, "members"))))).then(ClientCommandManager.literal("note").executes(ctx -> openPartyManageGui(ctx.getSource())).then(ClientCommandManager.argument("text", StringArgumentType.greedyString()).executes(ctx -> partyManage(ctx.getSource(), "note", StringArgumentType.getString(ctx, "text"), 0, "")))).then(ClientCommandManager.literal("filled").executes(ctx -> openPartyManageGui(ctx.getSource())).then(ClientCommandManager.argument("slots", IntegerArgumentType.integer(0, 8)).executes(ctx -> partyManage(ctx.getSource(), "filled", "", IntegerArgumentType.getInteger(ctx, "slots"), "")))).then(ClientCommandManager.literal("add").executes(ctx -> openPartyManageGui(ctx.getSource())).then(ClientCommandManager.argument("player", StringArgumentType.word()).suggests(mod::suggestMembers).executes(ctx -> partyManage(ctx.getSource(), "add", "", 0, StringArgumentType.getString(ctx, "player"))))).then(ClientCommandManager.literal("remove").executes(ctx -> openPartyManageGui(ctx.getSource())).then(ClientCommandManager.argument("player", StringArgumentType.word()).suggests(mod::suggestMembers).executes(ctx -> partyManage(ctx.getSource(), "remove", "", 0, StringArgumentType.getString(ctx, "player"))))).then(ClientCommandManager.literal("disband").executes(ctx -> partyManage(ctx.getSource(), "close", "", 0, ""))).then(ClientCommandManager.literal("close").executes(ctx -> partyManage(ctx.getSource(), "close", "", 0, "")));
	}

	private int partyManage(FabricClientCommandSource source, String action, String text, int value, String ign) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null) {
			source.sendFeedback(EdenModClient.notConnected());
			return 0;
		}
		current.sendPartyManage(action, text, value, ign);
		return 1;
	}

	/** Run {@code /party create} then {@code /party <ign>} for each member except yourself. */
	private int makeInGameParty(FabricClientCommandSource source, String membersArg) {
		String self = EdenModClient.playerName();
		List<String> invites = new ArrayList<>();
		for (String name : membersArg.trim().split("\\s+")) {
			if (!name.isEmpty() && (self == null || !name.equalsIgnoreCase(self)) && !name.startsWith("*")) {
				invites.add(name);
			}
		}
		createInGameParty(invites);
		source.sendFeedback(PartyFormatter.feedback("Creating your in-game party and inviting " + invites.size() + " player(s)..."));
		return 1;
	}

	public void createInGameParty(List<String> invites) {
		sendServerCommandLater("party create", 0L);
		long delay = PARTY_COMMAND_DELAY_MS;
		for (String ign : invites) {
			if (ign.equals("*filled*") || ign.equalsIgnoreCase(EdenModClient.playerName()))
				continue;
			if (!ign.matches("[A-Za-z0-9_]{1,16}"))
				continue;
			sendServerCommandLater("party " + ign, delay);
			delay += PARTY_COMMAND_DELAY_MS;
		}
	}

	/** Send one server command after {@code delayMs}, on the client thread. */
	private void sendServerCommandLater(String command, long delayMs) {
		int generation = partyCommandGeneration.get();
		mod.partyCommandExecutor.schedule(() -> Minecraft.getInstance().execute(() -> {
			if (partyCommandGeneration.get() != generation) {
				return;
			}
			var connection = Minecraft.getInstance().getConnection();
			if (connection != null) {
				connection.sendCommand(command);
			}
		}), delayMs, TimeUnit.MILLISECONDS);
	}

	private LiteralArgumentBuilder<FabricClientCommandSource> raidLiteral(String alias, String raid) {
		return ClientCommandManager.literal(alias).executes(ctx -> openPartyCreateGui(ctx.getSource(), raid)).then(ClientCommandManager.argument("filled", IntegerArgumentType.integer(0, 2)).executes(ctx -> partyOpen(ctx.getSource(), raid, 4, "", IntegerArgumentType.getInteger(ctx, "filled"))).then(ClientCommandManager.argument("note", StringArgumentType.greedyString()).executes(ctx -> partyOpen(ctx.getSource(), raid, 4, StringArgumentType.getString(ctx, "note"), IntegerArgumentType.getInteger(ctx, "filled"))))).then(ClientCommandManager.argument("note", StringArgumentType.greedyString()).executes(ctx -> partyOpen(ctx.getSource(), raid, 4, StringArgumentType.getString(ctx, "note"), 0)));
	}

	/** Build {@code /eden anni <size> [note]} — open an Annihilation party of 2-10. */
	LiteralArgumentBuilder<FabricClientCommandSource> buildAnnihilationCommand() {
		return ClientCommandManager.literal("anni").executes(ctx -> openPartyCreateGui(ctx.getSource(), "Annihilation")).then(ClientCommandManager.argument("size", IntegerArgumentType.integer(2, 10)).executes(ctx -> partyOpen(ctx.getSource(), "Annihilation", IntegerArgumentType.getInteger(ctx, "size"), "", 0)).then(ClientCommandManager.argument("filled", IntegerArgumentType.integer(0, 8)).executes(ctx -> partyOpen(ctx.getSource(), "Annihilation", IntegerArgumentType.getInteger(ctx, "size"), "", IntegerArgumentType.getInteger(ctx, "filled"))).then(ClientCommandManager.argument("note", StringArgumentType.greedyString()).executes(ctx -> partyOpen(ctx.getSource(), "Annihilation", IntegerArgumentType.getInteger(ctx, "size"), StringArgumentType.getString(ctx, "note"), IntegerArgumentType.getInteger(ctx, "filled"))))).then(ClientCommandManager.argument("note", StringArgumentType.greedyString()).executes(ctx -> partyOpen(ctx.getSource(), "Annihilation", IntegerArgumentType.getInteger(ctx, "size"), StringArgumentType.getString(ctx, "note"), 0))));
	}

	private int partyList(FabricClientCommandSource source) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null) {
			source.sendFeedback(EdenModClient.notConnected());
			return 0;
		}
		current.sendPartyList();
		return 1;
	}

	private int partyOpen(FabricClientCommandSource source, String raid, int maxSize, String note, int filled) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null) {
			source.sendFeedback(EdenModClient.notConnected());
			return 0;
		}
		current.sendPartyOpen(raid, maxSize, note, filled, mod.isTraveler(), "");
		return 1;
	}

	private int partyJoin(FabricClientCommandSource source, int id) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null) {
			source.sendFeedback(EdenModClient.notConnected());
			return 0;
		}
		current.sendPartyJoin(id);
		return 1;
	}

	private int partyLeave(FabricClientCommandSource source, Integer id) {
		BridgeWebSocketClient current = mod.socket;
		if (current == null) {
			source.sendFeedback(EdenModClient.notConnected());
			return 0;
		}
		current.sendPartyLeave(id);
		return 1;
	}

	void onPartyUpdate(String event, String actor, PartyInfo party, String color) {
		updateKnownParty(event, party);
		// Auto-announce party activity only when the player has the
		// (default-on) party feed enabled.
		if (!mod.config.partyAnnounce) {
			return;
		}
		switch (event) {
			case "open" -> mod.displayColored(color, () -> PartyFormatter.partyOpen(party));
			case "full" -> mod.displayColored(color, () -> PartyFormatter.partyFull(party));
			case "join" -> mod.displayColored(color, () -> PartyFormatter.partyJoin(actor, party));
			case "leave" -> mod.displayColored(color, () -> PartyFormatter.partyLeave(actor, party));
			default -> {
				/* closed/other: nothing to announce */ }
		}
	}

	void onPartyConfig(boolean festivalEnabled, boolean annihilationActive) {
		this.festivalEnabled = festivalEnabled;
		this.annihilationActive = annihilationActive;
	}

	void onPartyList(java.util.List<PartyInfo> parties, String color) {
		replaceKnownParties(parties);
		mod.displayColored(color, () -> PartyFormatter.listing(parties));
	}

	void onPartyFeedback(String message, String color) {
		mod.displayColored(color, () -> PartyFormatter.feedback(message));
	}

	/** Drop {@code /party} commands still queued from before a world join or disconnect. */
	void cancelQueuedCommands() {
		partyCommandGeneration.incrementAndGet();
	}

	/** An Annihilation warning was seen in chat, so the event is on. */
	void markAnnihilationActive() {
		annihilationActive = true;
	}
}
