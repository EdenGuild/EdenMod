package tel.eden.mod.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import tel.eden.mod.EdenModClient;
import tel.eden.mod.RewardsBridge;
import tel.eden.mod.config.BridgeConfig;

/**
 * Collapsible side panel attached flush to the left of Wynncraft's {@code /gu man -> Members}
 * chest GUI, letting full guild members toggle Aspects, Emeralds, Warpay, and Raffle opt-in/out.
 */
public final class GuildMembersRewardsPanel {
	private static final int PLAYER_INVENTORY_SLOTS = 36;
	private static final int MEMBERS_CONTAINER_SLOTS = 45;
	private static final int PANEL_WIDTH = 134;
	private static final int HEADER_HEIGHT = 20;
	private static final int ROW_HEIGHT = 18;
	private static final int ROW_GAP = 3;
	private static final int PANEL_PADDING = 5;

	private static boolean requestedThisOpen = false;

	private record RowSpec(String kind, String label) {
	}

	private static final RowSpec[] ROWS = {new RowSpec("aspects", "Aspects"), new RowSpec("emeralds", "Emeralds"), new RowSpec("warpay", "Warpay"), new RowSpec("raffle", "Raffle")};

	private GuildMembersRewardsPanel() {
	}

	/** Whether this container screen is Wynncraft's 45-slot guild Members menu for a full member. */
	public static boolean shouldShow(EdenModClient mod, String title, AbstractContainerMenu menu) {
		if (mod == null) {
			return false;
		}
		return isMemberEligible(mod.onWynncraft(), mod.bridgeStatus(), title, menu != null ? menu.slots.size() : 0);
	}

	static boolean isMemberEligible(boolean onWynncraft, EdenModClient.BridgeStatus status, String title, int totalSlots) {
		return onWynncraft && status == EdenModClient.BridgeStatus.FULL && isMembersContainer(title, totalSlots);
	}

	static boolean isMembersContainer(String title, int totalSlots) {
		return title != null && title.contains("Members") && totalSlots - PLAYER_INVENTORY_SLOTS == MEMBERS_CONTAINER_SLOTS;
	}

	/** Reset per-open state when the container screen closes. */
	public static void onScreenClosed() {
		requestedThisOpen = false;
	}

	/**
	 * Compute the panel bounds {@code {x, y, width, height}} attached flush to the left of the
	 * container GUI (falling back to the right edge if the left side lacks room), or {@code null}
	 * when the screen is too narrow to attach without overlapping the chest slots.
	 */
	public static int[] computeBounds(int screenWidth, int leftPos, int topPos, int imageWidth, boolean collapsed) {
		int leftX = leftPos - PANEL_WIDTH;
		int rightX = leftPos + imageWidth;
		int panelX;
		if (leftX >= 4) {
			panelX = leftX;
		} else if (rightX + PANEL_WIDTH <= screenWidth - 4) {
			panelX = rightX;
		} else {
			return null;
		}
		int panelY = Math.max(4, topPos);
		int height = collapsed ? HEADER_HEIGHT : HEADER_HEIGHT + PANEL_PADDING + ROWS.length * ROW_HEIGHT + (ROWS.length - 1) * ROW_GAP + PANEL_PADDING;
		return new int[]{panelX, panelY, PANEL_WIDTH, height};
	}

	/** Render the collapsible Eden Rewards opt-in/out panel attached to the Members container. */
	public static void render(Screen screen, GuiGraphics graphics, Font font, int leftPos, int topPos, int imageWidth, int mouseX, int mouseY, EdenModClient mod) {
		if (screen == null || graphics == null || font == null || mod == null) {
			return;
		}
		if (!requestedThisOpen && mod.socket() != null && mod.socket().isConnected()) {
			requestedThisOpen = true;
			mod.rewards().requestStatusSilent();
		}

		BridgeConfig config = mod.config();
		boolean collapsed = config != null && config.guildMembersRewardsCollapsed;
		int[] bounds = computeBounds(screen.width, leftPos, topPos, imageWidth, collapsed);
		if (bounds == null) {
			return;
		}
		int px = bounds[0];
		int py = bounds[1];
		int pw = bounds[2];
		int ph = bounds[3];

		graphics.fill(px, py, px + pw, py + ph, 0xEB0B100D);
		graphics.renderOutline(px, py, pw, ph, 0x38FFFFFF);
		graphics.fill(px + 1, py + 1, px + pw - 1, py + 3, 0xFF46C67E);

		boolean headerHovered = hit(mouseX, mouseY, px, py, pw, HEADER_HEIGHT);
		int headerBg = headerHovered ? 0x24FFFFFF : 0x12FFFFFF;
		graphics.fill(px + 1, py + 3, px + pw - 1, py + HEADER_HEIGHT, headerBg);
		String arrow = collapsed ? "\u25B2" : "\u25BC";
		int textY = py + (HEADER_HEIGHT - 8) / 2 + 1;
		graphics.drawString(font, "Eden Rewards", px + 6, textY, headerHovered ? 0xFF6BE09E : 0xFF46C67E);
		int arrowW = font.width(arrow);
		graphics.drawString(font, arrow, px + pw - arrowW - 6, textY, headerHovered ? 0xFFFFFFFF : 0xFFD0D8D3);

		if (collapsed) {
			return;
		}
		graphics.fill(px + 1, py + HEADER_HEIGHT, px + pw - 1, py + HEADER_HEIGHT + 1, 0x26FFFFFF);

		RewardsBridge rewards = mod.rewards();
		int btnX = px + PANEL_PADDING;
		int btnW = pw - PANEL_PADDING * 2;
		int btnY = py + HEADER_HEIGHT + PANEL_PADDING;
		for (int i = 0; i < ROWS.length; i++) {
			RowSpec row = ROWS[i];
			int ry = btnY + i * (ROW_HEIGHT + ROW_GAP);
			Boolean blocked = blockedFor(rewards, row.kind());
			boolean hovered = hit(mouseX, mouseY, btnX, ry, btnW, ROW_HEIGHT);
			renderToggleButton(graphics, font, btnX, ry, btnW, ROW_HEIGHT, row.label(), blocked, hovered);
		}
	}

	/** Handle a mouse click; returns {@code true} if the click was inside the panel and consumed. */
	public static boolean handleMouseClick(Screen screen, int leftPos, int topPos, int imageWidth, double mouseX, double mouseY, int button, EdenModClient mod) {
		if (screen == null || mod == null) {
			return false;
		}
		BridgeConfig config = mod.config();
		boolean collapsed = config != null && config.guildMembersRewardsCollapsed;
		int[] bounds = computeBounds(screen.width, leftPos, topPos, imageWidth, collapsed);
		if (bounds == null) {
			return false;
		}
		int px = bounds[0];
		int py = bounds[1];
		int pw = bounds[2];
		int ph = bounds[3];
		if (!hit(mouseX, mouseY, px, py, pw, ph)) {
			return false;
		}
		if (button != 0) {
			return true;
		}

		if (hit(mouseX, mouseY, px, py, pw, HEADER_HEIGHT)) {
			if (config != null) {
				config.guildMembersRewardsCollapsed = !config.guildMembersRewardsCollapsed;
				config.save();
			}
			return true;
		}

		if (collapsed) {
			return true;
		}

		RewardsBridge rewards = mod.rewards();
		int btnX = px + PANEL_PADDING;
		int btnW = pw - PANEL_PADDING * 2;
		int btnY = py + HEADER_HEIGHT + PANEL_PADDING;
		for (int i = 0; i < ROWS.length; i++) {
			RowSpec row = ROWS[i];
			int ry = btnY + i * (ROW_HEIGHT + ROW_GAP);
			if (hit(mouseX, mouseY, btnX, ry, btnW, ROW_HEIGHT)) {
				Boolean currentlyBlocked = blockedFor(rewards, row.kind());
				if (currentlyBlocked == null) {
					return true;
				}
				rewards.setRewardOptOut(row.kind(), !currentlyBlocked);
				return true;
			}
		}
		return true;
	}

	private static void renderToggleButton(GuiGraphics graphics, Font font, int x, int y, int w, int h, String label, Boolean blocked, boolean hovered) {
		int bg;
		int border;
		String stateText;
		int stateColor;
		int labelColor = (hovered && blocked != null) ? 0xFFFFFFFF : 0xFFD0D8D3;
		if (blocked == null) {
			bg = 0x14FFFFFF;
			border = 0x26FFFFFF;
			stateText = "...";
			stateColor = 0xFF8F9B95;
		} else if (blocked) {
			bg = hovered ? 0x3DE05252 : 0x22E05252;
			border = hovered ? 0xB3E05252 : 0x66E05252;
			stateText = "Opted Out";
			stateColor = 0xFFFF6B6B;
		} else {
			bg = hovered ? 0x3D46C67E : 0x2446C67E;
			border = hovered ? 0xB346C67E : 0x6646C67E;
			stateText = "Opted In";
			stateColor = 0xFF46C67E;
		}
		graphics.fill(x, y, x + w, y + h, bg);
		graphics.renderOutline(x, y, w, h, border);
		int textY = y + (h - 8) / 2;
		graphics.drawString(font, label, x + 5, textY, labelColor);
		int stateW = font.width(stateText);
		graphics.drawString(font, stateText, x + w - stateW - 5, textY, stateColor);
	}

	private static Boolean blockedFor(RewardsBridge rewards, String kind) {
		return switch (kind) {
			case "aspects" -> rewards.aspectsBlocked();
			case "emeralds" -> rewards.emeraldsBlocked();
			case "warpay" -> rewards.warpayBlocked();
			case "raffle" -> rewards.raffleBlocked();
			default -> null;
		};
	}

	private static boolean hit(double mouseX, double mouseY, int x, int y, int w, int h) {
		return mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
	}
}
