package tel.eden.mod.gui;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Renders visual guide overlays: pixel-art pulsing circles, pixel-art checkmarks, and clicks-remaining badges.
 */
public final class TerritoryUpgradeGuideOverlay {
	public static final int CHECKMARK_W = 11;
	public static final int CHECKMARK_H = 9;
	public static final int MINI_CHECKMARK_W = 7;
	public static final int MINI_CHECKMARK_H = 6;
	private static final int PIXEL_OUTLINE = 0xFF0A0A0A;

	// 11x9 crisp pixel-art checkmark with watertight 1px black outline and 3-tone shading
	static final String[] CHECKMARK_ROWS = {"........##.", ".......#HH#", "......#HM##", ".##..#HM#..", "#HH##HM#...", "#MHHML#....", ".#MML#.....", "..#LL#.....", "...##......"};

	// Compact 7x6 softer checkmark for chest slots so underlying item models stay clear
	static final String[] MINI_CHECKMARK_ROWS = {".....#.", "....#H#", ".#.#HM#", "#H#HM#.", "#MMM#..", ".###..."};

	private TerritoryUpgradeGuideOverlay() {
	}

	public static char checkmarkChar(int x, int y) {
		if (y < 0 || y >= CHECKMARK_H || x < 0 || x >= CHECKMARK_W) {
			return '.';
		}
		return CHECKMARK_ROWS[y].charAt(x);
	}

	public static void renderGreenCheckmark(GuiGraphicsExtractor graphics, int centerX, int centerY) {
		renderPixelCheckmark(graphics, centerX, centerY, 0xFF5CFF5C, 0xFF32D632, 0xFF1EA31E);
	}

	public static void renderSoftSlotCheckmark(GuiGraphicsExtractor graphics, int x, int y) {
		renderMask(graphics, MINI_CHECKMARK_ROWS, MINI_CHECKMARK_W, MINI_CHECKMARK_H, x, y, 0x880C180C, 0xD866F266, 0xD834C834, 0xD8249E24);
	}

	public static void renderPixelCheckmark(GuiGraphicsExtractor graphics, int centerX, int centerY, int hiColor, int midColor, int loColor) {
		renderMask(graphics, CHECKMARK_ROWS, CHECKMARK_W, CHECKMARK_H, centerX - CHECKMARK_W / 2, centerY - CHECKMARK_H / 2, PIXEL_OUTLINE, hiColor, midColor, loColor);
	}

	private static void renderMask(GuiGraphicsExtractor graphics, String[] rows, int w, int h, int x0, int y0, int outlineColor, int hiColor, int midColor, int loColor) {
		for (int py = 0; py < h; py++) {
			String row = rows[py];
			int runStart = -1;
			int runColor = 0;
			for (int px = 0; px <= w; px++) {
				char ch = px < w ? row.charAt(px) : '.';
				int color = switch (ch) {
					case '#' -> outlineColor;
					case 'H' -> hiColor;
					case 'M' -> midColor;
					case 'L' -> loColor;
					default -> 0;
				};
				if (color != runColor) {
					if (runColor != 0 && runStart >= 0) {
						graphics.fill(x0 + runStart, y0 + py, x0 + px, y0 + py + 1, runColor);
					}
					runStart = px;
					runColor = color;
				}
			}
		}
	}

	public static int pulseOuterRadius(int width, int height, double phase) {
		double clampedPhase = Math.max(0.0, Math.min(1.0, phase));
		int base = Math.max(7, Math.min(24, Math.min(width, height) / 2 + 2));
		return base + (int) Math.round((clampedPhase - 0.5) * 4.0);
	}

	private static boolean isCircleBody(int dx, int dy, int outerRadius) {
		double outerBody = Math.max(2.0, outerRadius - 1.0);
		double innerBody = Math.max(1.0, outerBody - 2.0);
		int dSq = dx * dx + dy * dy;
		return dSq >= innerBody * innerBody && dSq <= outerBody * outerBody;
	}

	/**
	 * Classify a relative pixel cell on the pulsing pixel-art circle:
	 * 0 = transparent, 1 = 1px black outline, 2 = highlight, 3 = mid, 4 = shadow.
	 */
	public static int pixelCircleCell(int dx, int dy, int outerRadius) {
		if (outerRadius <= 2) {
			return 0;
		}
		if (isCircleBody(dx, dy, outerRadius)) {
			double outerBody = Math.max(2.0, outerRadius - 1.0);
			double diag = dx + dy;
			if (diag < -outerBody * 0.35) {
				return 2;
			}
			if (diag > outerBody * 0.35) {
				return 4;
			}
			return 3;
		}
		if (isCircleBody(dx - 1, dy, outerRadius) || isCircleBody(dx + 1, dy, outerRadius) || isCircleBody(dx, dy - 1, outerRadius) || isCircleBody(dx, dy + 1, outerRadius)) {
			return 1;
		}
		return 0;
	}

	public static void renderTargetPulse(GuiGraphicsExtractor graphics, int slotX, int slotY) {
		renderTargetPulse(graphics, slotX, slotY, 16, 16);
	}

	public static void renderTargetPulse(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
		if (width <= 0 || height <= 0) {
			return;
		}
		int cx = x + width / 2;
		int cy = y + height / 2;
		double phase = (Math.sin(System.currentTimeMillis() / 180.0) + 1.0) * 0.5;
		int r = pulseOuterRadius(width, height, phase);
		for (int dy = -r; dy <= r; dy++) {
			int runStart = 0;
			int runCell = 0;
			for (int dx = -r; dx <= r + 1; dx++) {
				int cell = dx <= r ? pixelCircleCell(dx, dy, r) : 0;
				if (cell != runCell) {
					if (runCell != 0) {
						int color = switch (runCell) {
							case 1 -> PIXEL_OUTLINE;
							case 2 -> 0xFF5CFF5C;
							case 4 -> 0xFF1EA31E;
							default -> 0xFF32D632;
						};
						graphics.fill(cx + runStart, cy + dy, cx + dx, cy + dy + 1, color);
					}
					runStart = dx;
					runCell = cell;
				}
			}
		}
	}

	public static void renderClickBadge(GuiGraphicsExtractor graphics, Font font, int slotX, int slotY, int diff, boolean matches) {
		if (matches || diff == 0) {
			renderSoftSlotCheckmark(graphics, slotX + 10, slotY - 1);
		} else {
			String badge = (diff > 0) ? ("+" + diff) : String.valueOf(diff);
			int color = (diff > 0) ? 0xFFFFAA00 : 0xFFFF5555;
			String prefix = (diff > 0) ? "§6" : "§c";
			int bw = font.width(badge) + 4;
			int bx = slotX + 16 - bw;
			int by = slotY;

			graphics.fill(bx, by, bx + bw, by + 9, 0xEE111111);
			graphics.outline(bx, by, bw, 9, color);
			graphics.text(font, prefix + badge, bx + 2, by + 1, color);
		}
	}

	public static int[] renderUpgradeGuideBanner(GuiGraphicsExtractor graphics, Font font, int guiLeft, int guiTop, int xSize, String territory, tel.eden.mod.war.eco.TerritoryPreset preset, tel.eden.mod.war.eco.TerritoryPreset.TerritoryLoadout target, java.util.List<tel.eden.mod.war.eco.TerritoryContainerScanner.UpgradeSlotInfo> upgrades) {
		if (territory == null || preset == null) {
			return null;
		}

		boolean isBonusView = false;
		if (upgrades != null) {
			for (tel.eden.mod.war.eco.TerritoryContainerScanner.UpgradeSlotInfo up : upgrades) {
				if (!up.upgradeName().equals("Damage") && !up.upgradeName().equals("Attack") && !up.upgradeName().equals("Health") && !up.upgradeName().equals("Defence")) {
					isBonusView = true;
					break;
				}
			}
		}

		int totalClicksNeeded = 0;
		StringBuilder sb = new StringBuilder();
		if (upgrades != null && target != null) {
			for (tel.eden.mod.war.eco.TerritoryContainerScanner.UpgradeSlotInfo up : upgrades) {
				int targetLvl = switch (up.upgradeName()) {
					case "Damage" -> target.damage();
					case "Attack" -> target.attack();
					case "Health" -> target.health();
					case "Defence" -> target.defence();
					default -> target.bonus(up.upgradeName());
				};
				int diff = targetLvl - up.currentLevel();
				if (diff != 0) {
					totalClicksNeeded += Math.abs(diff);
					if (sb.length() > 0) {
						sb.append(", ");
					}
					String clickType = (diff > 0) ? "L-Click" : "R-Click";
					String sign = (diff > 0) ? ("+" + diff) : String.valueOf(diff);
					sb.append(up.upgradeName()).append(" (").append(sign).append(" ").append(clickType).append(")");
				}
			}
		}

		String typeLabel = isBonusView ? "Bonuses" : "Upgrades";
		String header = "§b[Eden Guide] §f" + territory + " §8(" + typeLabel + " • Preset: §6" + preset.name() + "§8)";

		Set<String> seenUpgrades = new HashSet<>();
		if (upgrades != null) {
			for (tel.eden.mod.war.eco.TerritoryContainerScanner.UpgradeSlotInfo up : upgrades) {
				seenUpgrades.add(up.upgradeName());
			}
		}
		boolean allRequiredSeen;
		if (isBonusView) {
			boolean allPresetBonusesSeen = true;
			if (target != null && target.bonuses() != null) {
				for (java.util.Map.Entry<String, Integer> b : target.bonuses().entrySet()) {
					if (b.getValue() > 0 && !seenUpgrades.contains(b.getKey())) {
						allPresetBonusesSeen = false;
						break;
					}
				}
			}
			allRequiredSeen = allPresetBonusesSeen && !seenUpgrades.isEmpty();
		} else {
			allRequiredSeen = seenUpgrades.contains("Damage") && seenUpgrades.contains("Attack") && seenUpgrades.contains("Health") && seenUpgrades.contains("Defence");
		}

		String status;
		if (upgrades == null || upgrades.isEmpty() || !allRequiredSeen) {
			status = "§eScanning " + typeLabel + "...";
		} else if (totalClicksNeeded > 0) {
			status = "§eAdjust highlighted: " + sb.toString() + " §7(§6" + totalClicksNeeded + " clicks left§7)";
		} else {
			status = "§a✔ " + typeLabel + " match preset! No further clicks needed.";
		}

		int skipW = 34;
		int skipH = 18;
		int maxContentW = Math.max(font.width(header), font.width(status));
		int bannerWidth = Math.max(Math.max(xSize, 240), maxContentW + skipW + 24);
		int bannerHeight = 28;
		int bannerX = Math.max(4, guiLeft + (xSize - bannerWidth) / 2);
		int bannerY = guiTop - bannerHeight - 4;

		graphics.fill(bannerX, bannerY, bannerX + bannerWidth, bannerY + bannerHeight, 0xF012161E);
		graphics.outline(bannerX, bannerY, bannerWidth, bannerHeight, 0xFF3E4A5B);

		graphics.text(font, header, bannerX + 8, bannerY + 4, 0xFFFFFFFF);
		graphics.text(font, status, bannerX + 8, bannerY + 16, 0xFFFFFFFF);

		int skipX = bannerX + bannerWidth - skipW - 4;
		int skipY = bannerY + (bannerHeight - skipH) / 2;
		graphics.fill(skipX, skipY, skipX + skipW, skipY + skipH, 0xFF18202A);
		graphics.outline(skipX, skipY, skipW, skipH, 0xFFFFAA00);
		int stx = skipX + (skipW - font.width("Skip")) / 2;
		graphics.text(font, "§6Skip", stx, skipY + 5, 0xFFFFAA00);

		return new int[]{skipX, skipY, skipW, skipH};
	}
}
