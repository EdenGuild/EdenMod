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
 * chest GUI, styled as an extension of its wooden frame and parchment tray so full guild members
 * can toggle Aspects, Emeralds, Warpay, and Raffle opt-in/out directly.
 */
public final class GuildMembersRewardsPanel {
	private static final int PLAYER_INVENTORY_SLOTS = 36;
	private static final int MEMBERS_CONTAINER_SLOTS = 45;
	private static final int PANEL_WIDTH = 136;
	private static final int HEADER_HEIGHT = 17;
	private static final int FRAME_MARGIN = 6;
	private static final int TRAY_PADDING = 4;
	private static final int ROW_HEIGHT = 18;
	private static final int ROW_GAP = 3;

	// Sampled directly from Wynncraft's guild Members container UI so the panel blends seamlessly.
	private static final int COL_OUTER_BORDER = 0xFF4F342C;
	private static final int COL_WOOD_HIGHLIGHT = 0xFFA58972;
	private static final int COL_WOOD_SHADOW = 0xFF5D4736;
	private static final int COL_WOOD_FILL = 0xFF81644B;
	private static final int COL_WOOD_HOVER = 0xFF8E7056;
	private static final int COL_TRAY_FILL = 0xFFCCA76F;
	private static final int COL_TITLE_TEXT = 0xFF404040;
	private static final int COL_TITLE_HOVER = 0xFF242424;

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
		int trayHeight = TRAY_PADDING * 2 + ROWS.length * ROW_HEIGHT + (ROWS.length - 1) * ROW_GAP;
		int height = collapsed ? HEADER_HEIGHT + 4 : HEADER_HEIGHT + trayHeight + FRAME_MARGIN;
		return new int[]{panelX, panelY, PANEL_WIDTH, height};
	}

	/** Render the collapsible Eden Rewards opt-in/out panel as part of the Members container frame. */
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
		boolean attachedLeft = px < leftPos;
		int seamOverlap = 3;
		int drawLeft = attachedLeft ? px : px - seamOverlap;
		int drawRight = attachedLeft ? px + pw + seamOverlap : px + pw;

		// Outer wood body extending slightly across the join so there is no gap against the chest frame.
		graphics.fill(drawLeft, py, drawRight, py + ph, COL_WOOD_FILL);

		// Outer dark-brown border & inner wooden bevels on the free edges.
		graphics.fill(drawLeft, py, drawRight, py + 1, COL_OUTER_BORDER);
		graphics.fill(drawLeft, py + ph - 1, drawRight, py + ph, COL_OUTER_BORDER);
		graphics.fill(drawLeft + (attachedLeft ? 1 : 0), py + 1, drawRight - (attachedLeft ? 0 : 1), py + 3, COL_WOOD_HIGHLIGHT);
		graphics.fill(drawLeft + (attachedLeft ? 1 : 0), py + ph - 3, drawRight - (attachedLeft ? 0 : 1), py + ph - 1, COL_WOOD_SHADOW);
		if (attachedLeft) {
			graphics.fill(px, py, px + 1, py + ph, COL_OUTER_BORDER);
			graphics.fill(px + 1, py + 1, px + 3, py + ph - 1, COL_WOOD_HIGHLIGHT);
		} else {
			graphics.fill(px + pw - 1, py, px + pw, py + ph, COL_OUTER_BORDER);
			graphics.fill(px + pw - 3, py + 1, px + pw - 1, py + ph - 1, COL_WOOD_SHADOW);
		}

		int headerHitH = collapsed ? ph : HEADER_HEIGHT;
		boolean headerHovered = hit(mouseX, mouseY, px, py, pw, headerHitH);
		if (headerHovered) {
			graphics.fill(px + (attachedLeft ? 3 : 1), py + 3, px + pw - (attachedLeft ? 1 : 3), py + HEADER_HEIGHT, COL_WOOD_HOVER);
		}

		String arrow = collapsed ? "\u25B2" : "\u25BC";
		int titleY = py + 6;
		int titleCol = headerHovered ? COL_TITLE_HOVER : COL_TITLE_TEXT;
		graphics.drawString(font, "Eden Rewards", px + 8, titleY, titleCol, false);
		int arrowW = font.width(arrow);
		graphics.drawString(font, arrow, px + pw - arrowW - 7, titleY, titleCol, false);

		if (collapsed) {
			return;
		}

		int trayX = px + FRAME_MARGIN;
		int trayY = py + HEADER_HEIGHT;
		int trayW = pw - FRAME_MARGIN * 2;
		int trayH = ph - HEADER_HEIGHT - FRAME_MARGIN;
		graphics.fill(trayX, trayY, trayX + trayW, trayY + trayH, COL_TRAY_FILL);
		graphics.renderOutline(trayX, trayY, trayW, trayH, COL_WOOD_SHADOW);

		RewardsBridge rewards = mod.rewards();
		int btnX = trayX + TRAY_PADDING;
		int btnW = trayW - TRAY_PADDING * 2;
		int btnY = trayY + TRAY_PADDING;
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

		int headerHitH = collapsed ? ph : HEADER_HEIGHT;
		if (hit(mouseX, mouseY, px, py, pw, headerHitH)) {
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
		int btnX = px + FRAME_MARGIN + TRAY_PADDING;
		int btnW = pw - (FRAME_MARGIN + TRAY_PADDING) * 2;
		int btnY = py + HEADER_HEIGHT + TRAY_PADDING;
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
		int outer;
		int fill;
		int hiBevel;
		int loBevel;
		String stateText;
		int labelColor;
		int stateColor;
		if (blocked == null) {
			outer = COL_WOOD_SHADOW;
			fill = 0xFF9C7E5E;
			hiBevel = 0xFFB09170;
			loBevel = 0xFF7B6047;
			stateText = "...";
			labelColor = 0xFFF3E6D3;
			stateColor = 0xFFE6D5BE;
		} else if (blocked) {
			outer = COL_OUTER_BORDER;
			fill = hovered ? 0xFF944742 : 0xFF7D3A36;
			hiBevel = hovered ? 0xFFB25F5A : 0xFFA2544F;
			loBevel = 0xFF522320;
			stateText = "Opted Out";
			labelColor = 0xFFF7EFE2;
			stateColor = 0xFFFFB0B0;
		} else {
			outer = COL_OUTER_BORDER;
			fill = hovered ? 0xFF4B8456 : 0xFF3E6F47;
			hiBevel = hovered ? 0xFF69A474 : 0xFF599364;
			loBevel = 0xFF284B2F;
			stateText = "Opted In";
			labelColor = 0xFFF7EFE2;
			stateColor = 0xFFA0FFAD;
		}
		graphics.fill(x, y, x + w, y + h, fill);
		graphics.renderOutline(x, y, w, h, outer);
		graphics.fill(x + 1, y + 1, x + w - 1, y + 2, hiBevel);
		graphics.fill(x + 1, y + 1, x + 2, y + h - 1, hiBevel);
		graphics.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, loBevel);
		graphics.fill(x + w - 2, y + 1, x + w - 1, y + h - 1, loBevel);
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
