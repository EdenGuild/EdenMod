package tel.eden.mod.gui;

import com.mojang.blaze3d.platform.InputConstants;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import tel.eden.mod.EdenModClient;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.war.eco.TerritoryGuideController;
import tel.eden.mod.war.eco.TerritoryPreset;
import tel.eden.mod.war.eco.TerritoryPresetCodec;

/**
 * Territory Preset bar and saved-preset dropdown shared by Eden's Territory Management Screen
 * and vanilla territory container menus (zero Wynntils dependency).
 */
public final class TerritoryMenuPanel {
	public static final int BAR_HEIGHT = 24;
	private static final int ROW_STEP = 21;
	private static final int BTN_H = 18;
	private static final int DROP_W = 228;
	private static final int COPY_OFF = 56;
	private static final int RENAME_OFF = 38;
	private static final int DELETE_OFF = 20;
	private static final int ACTION_W = 16;

	record BarLayout(int height, int btnPrevX, int btnPrevY, int btnPrevW, int btnSelX, int btnSelY, int btnSelW, int btnNextX, int btnNextY, int btnNextW, int btnCopyX, int btnCopyY, int btnCopyW, int btnPasteX, int btnPasteY, int btnPasteW, int btnRenameX, int btnRenameY, int btnRenameW, int btnUnselX, int btnUnselY, int btnUnselW, int btnSkipX, int btnSkipY, int btnSkipW, int textX, int textY, int textRight) {
		int dropdownX(int screenWidth) {
			return Math.max(2, Math.min(screenWidth - DROP_W - 2, btnSelX));
		}
	}

	private TerritoryMenuPanel() {
	}

	private static boolean dropdownOpen = false;
	private static boolean lastRenderedShowSkip = false;

	public static boolean isDropdownOpen() {
		return dropdownOpen;
	}

	public static void closeDropdown() {
		dropdownOpen = false;
	}

	/** Height of the docked preset bar for {@code barWidth} (wraps onto extra rows on narrow GUI scales). */
	public static int dockedBarHeight(int barWidth, boolean showSkip) {
		return computeBarLayout(0, 0, barWidth, showSkip, true).height();
	}

	static BarLayout computeBarLayout(int barX, int barY, int barWidth, boolean showSkip, boolean allowInstructionWrap) {
		int row1Y = barY + 3;
		int btnPrevW = 14;
		int btnNextW = 14;
		int btnCopyW = 40;
		int btnPasteW = 40;
		int btnRenameW = 46;
		int btnUnselW = 48;
		int btnSkipW = 34;
		int actionsW = btnCopyW + 3 + btnPasteW + 3 + btnRenameW + 3 + btnUnselW + (showSkip ? 3 + btnSkipW : 0);
		int selectorOverhead = 4 + btnPrevW + 2 + 2 + btnNextW + 4;
		boolean singleRowButtons = barWidth >= selectorOverhead + 64 + actionsW + 4;

		int btnPrevX = barX + 4;
		int btnSelX = btnPrevX + btnPrevW + 2;
		int btnSelW;
		int btnNextX;
		int actionsX;
		int actionsY;
		int rows;

		if (singleRowButtons) {
			btnSelW = Math.min(114, Math.max(64, barWidth - (selectorOverhead + actionsW + 4)));
			btnNextX = btnSelX + btnSelW + 2;
			actionsX = btnNextX + btnNextW + 4;
			actionsY = row1Y;
			rows = 1;
		} else {
			btnSelW = Math.min(114, Math.max(56, barWidth - selectorOverhead));
			btnNextX = btnSelX + btnSelW + 2;
			actionsX = barX + 4;
			actionsY = row1Y + ROW_STEP;
			rows = 2;
		}

		int btnCopyX = actionsX;
		int btnPasteX = btnCopyX + btnCopyW + 3;
		int btnRenameX = btnPasteX + btnPasteW + 3;
		int btnUnselX = btnRenameX + btnRenameW + 3;
		int btnSkipX = btnUnselX + btnUnselW + 3;

		int actionsEndX = (showSkip ? btnSkipX + btnSkipW : btnUnselX + btnUnselW);
		int textRight = barX + barWidth - 4;
		int textX;
		int textY;
		if (singleRowButtons) {
			int inlineTextX = actionsEndX + 6;
			if (allowInstructionWrap && textRight - inlineTextX < 120) {
				textX = barX + 4;
				textY = row1Y + ROW_STEP;
				rows = 2;
			} else {
				textX = inlineTextX;
				textY = row1Y;
			}
		} else {
			textX = barX + 4;
			textY = row1Y + ROW_STEP * 2;
			if (allowInstructionWrap) {
				rows = 3;
			} else {
				textRight = textX; // Keep vanilla chest HUD bar compact if ultra-narrow.
			}
		}
		int height = rows == 1 ? BAR_HEIGHT : (3 + rows * BTN_H + (rows - 1) * 3 + 3);
		return new BarLayout(height, btnPrevX, row1Y, btnPrevW, btnSelX, row1Y, btnSelW, btnNextX, row1Y, btnNextW, btnCopyX, actionsY, btnCopyW, btnPasteX, actionsY, btnPasteW, btnRenameX, actionsY, btnRenameW, btnUnselX, actionsY, btnUnselW, btnSkipX, actionsY, btnSkipW, textX, textY, textRight);
	}

	/** Floating top HUD bar for vanilla territory chest menus. */
	public static void renderHudBar(Screen screen, GuiGraphicsExtractor graphics, int mouseX, int mouseY, TerritoryGuideController.GuideStep step) {
		if (screen == null) {
			return;
		}
		int barWidth = Math.min(screen.width - 20, 640);
		renderBarAt(screen, graphics, (screen.width - barWidth) / 2, 4, barWidth, mouseX, mouseY, step, false, false);
	}

	/** Docked Eden-styled preset bar rendered directly below the Territory Management toolbar. */
	public static void renderDockedBar(Screen screen, GuiGraphicsExtractor graphics, int barX, int barY, int barWidth, int mouseX, int mouseY, TerritoryGuideController.GuideStep step, boolean canFocusTarget) {
		if (screen == null) {
			return;
		}
		renderBarAt(screen, graphics, barX, barY, barWidth, mouseX, mouseY, step, true, canFocusTarget);
	}

	private static void renderBarAt(Screen screen, GuiGraphicsExtractor graphics, int barX, int barY, int barWidth, int mouseX, int mouseY, TerritoryGuideController.GuideStep step, boolean edenStyle, boolean canFocusTarget) {
		Minecraft mc = Minecraft.getInstance();
		Font font = mc.font;
		if (font == null) {
			return;
		}

		boolean hasActive = TerritoryGuideController.hasActivePreset();
		boolean showSkip = hasActive && (step != null && step.action() != TerritoryGuideController.ActionType.NONE && step.action() != TerritoryGuideController.ActionType.ALL_COMPLETE);
		lastRenderedShowSkip = showSkip;
		BarLayout lay = computeBarLayout(barX, barY, barWidth, showSkip, edenStyle);

		int panelBg = edenStyle ? 0xE60B100D : 0xF012161E;
		int panelBorder = edenStyle ? 0x26FFFFFF : 0xFF3E4A5B;
		graphics.fill(barX, barY, barX + barWidth, barY + lay.height(), panelBg);
		graphics.outline(barX, barY, barWidth, lay.height(), panelBorder);

		renderButton(graphics, font, lay.btnPrevX(), lay.btnPrevY(), lay.btnPrevW(), BTN_H, "<", mouseX, mouseY, edenStyle, false);

		String activeName = hasActive ? TerritoryGuideController.activePreset().name() : "None";
		String arrow = dropdownOpen ? "\u25B2" : "\u25BC";
		String displayPresetName = font.plainSubstrByWidth(activeName, lay.btnSelW() - 18) + " " + arrow;
		renderButton(graphics, font, lay.btnSelX(), lay.btnSelY(), lay.btnSelW(), BTN_H, displayPresetName, mouseX, mouseY, edenStyle, hasActive);

		renderButton(graphics, font, lay.btnNextX(), lay.btnNextY(), lay.btnNextW(), BTN_H, ">", mouseX, mouseY, edenStyle, false);
		renderButton(graphics, font, lay.btnCopyX(), lay.btnCopyY(), lay.btnCopyW(), BTN_H, "Copy", mouseX, mouseY, edenStyle, false);
		renderButton(graphics, font, lay.btnPasteX(), lay.btnPasteY(), lay.btnPasteW(), BTN_H, "Paste", mouseX, mouseY, edenStyle, false);
		renderButton(graphics, font, lay.btnRenameX(), lay.btnRenameY(), lay.btnRenameW(), BTN_H, "Rename", mouseX, mouseY, edenStyle, false);
		renderButton(graphics, font, lay.btnUnselX(), lay.btnUnselY(), lay.btnUnselW(), BTN_H, "Unselect", mouseX, mouseY, edenStyle, false);

		if (showSkip) {
			renderButton(graphics, font, lay.btnSkipX(), lay.btnSkipY(), lay.btnSkipW(), BTN_H, "Skip", mouseX, mouseY, edenStyle, false);
		}

		// Instruction label (clickable in docked map bar when a target territory can be focused)
		int textX = lay.textX();
		int textY = lay.textY();
		int textRight = lay.textRight();
		int textMaxW = textRight - textX;
		if (textMaxW > 12) {
			int boxLeft = textX == barX + 4 ? textX : textX - 3;
			boolean focusHovered = canFocusTarget && !dropdownOpen && mouseX >= boxLeft && mouseX < textRight && mouseY >= textY && mouseY < textY + BTN_H;
			if (canFocusTarget) {
				int pillBg = focusHovered ? 0x2646C67E : 0x1046C67E;
				int pillBorder = focusHovered ? 0x8046C67E : 0x3346C67E;
				graphics.fill(boxLeft, textY, textRight, textY + BTN_H, pillBg);
				graphics.outline(boxLeft, textY, textRight - boxLeft, BTN_H, pillBorder);
			}
			String focusTag = canFocusTarget ? " [Locate]" : "";
			int tagW = canFocusTarget ? font.width(focusTag) : 0;
			String instruction = (hasActive && step != null) ? step.instruction() : "§7No preset active. Select or paste a preset.";
			int padLeft = (textX == barX + 4 && canFocusTarget) ? 4 : 0;
			int availTextW = Math.max(8, textMaxW - tagW - padLeft - (canFocusTarget ? 4 : 0));
			if (font.width(instruction) > availTextW) {
				instruction = font.plainSubstrByWidth(instruction, Math.max(4, availTextW - 10)) + "...";
			}
			graphics.text(font, instruction, textX + padLeft, textY + 5, 0xFFFFFFFF);
			if (canFocusTarget && textMaxW > tagW + 12) {
				graphics.text(font, focusTag, textRight - tagW - 3, textY + 5, focusHovered ? 0xFF55FF55 : 0xFF46C67E);
			}
		}

		if (dropdownOpen) {
			renderPresetDropdown(screen, graphics, font, lay.dropdownX(screen.width), lay.btnSelY() + BTN_H + 2, mouseX, mouseY, edenStyle);
		}
	}

	private static void renderPresetDropdown(Screen screen, GuiGraphicsExtractor graphics, Font font, int x, int y, int mouseX, int mouseY, boolean edenStyle) {
		Map<String, String> presets = TerritoryGuideController.savedPresets();
		int count = presets.size();
		int headerH = 18;
		int rowH = 16;
		int dropH = headerH + (1 + Math.max(1, count)) * rowH + 4;

		graphics.fill(x, y, x + DROP_W, y + dropH, edenStyle ? 0xF50B100D : 0xF510141D);
		graphics.outline(x, y, DROP_W, dropH, edenStyle ? 0x38FFFFFF : 0xFF3E4A5B);

		graphics.text(font, "§6Saved Presets (" + count + "):", x + 6, y + 5, 0xFFE9C15E);

		int curY = y + headerH;
		String active = TerritoryGuideController.hasActivePreset() ? TerritoryGuideController.activePreset().name() : "";
		int hoverFill = edenStyle ? 0x2846C67E : 0xFF2A394D;

		boolean isNoneActive = !TerritoryGuideController.hasActivePreset();
		boolean noneHover = mouseX >= x + 4 && mouseX < x + DROP_W - 4 && mouseY >= curY && mouseY < curY + rowH;
		if (noneHover) {
			graphics.fill(x + 2, curY, x + DROP_W - 4, curY + rowH, hoverFill);
		}
		String noneBullet = isNoneActive ? "§a● " : "§7○ ";
		graphics.text(font, noneBullet + "§7None §8(Unselect)", x + 6, curY + 4, isNoneActive ? 0xFF55FF55 : 0xFFCCCCCC);
		curY += rowH;

		String hoveredTip = null;
		if (presets.isEmpty()) {
			graphics.text(font, "§7No presets saved yet.", x + 8, curY + 4, 0xFFAAAAAA);
		} else {
			for (String pName : presets.keySet()) {
				boolean isActive = pName.equalsIgnoreCase(active);
				int copyX = x + DROP_W - COPY_OFF;
				int renX = x + DROP_W - RENAME_OFF;
				int delX = x + DROP_W - DELETE_OFF;
				boolean rowHover = mouseX >= x + 4 && mouseX < copyX - 2 && mouseY >= curY && mouseY < curY + rowH;
				boolean copyHover = mouseX >= copyX && mouseX < copyX + ACTION_W && mouseY >= curY && mouseY < curY + rowH;
				boolean renHover = mouseX >= renX && mouseX < renX + ACTION_W && mouseY >= curY && mouseY < curY + rowH;
				boolean delHover = mouseX >= delX && mouseX < delX + ACTION_W && mouseY >= curY && mouseY < curY + rowH;

				if (rowHover) {
					graphics.fill(x + 2, curY, copyX - 2, curY + rowH, hoverFill);
				}

				String bullet = isActive ? "§a● " : "§7○ ";
				String label = bullet + font.plainSubstrByWidth(pName, DROP_W - 72);
				graphics.text(font, label, x + 6, curY + 4, isActive ? 0xFF55FF55 : 0xFFDDDDDD);

				graphics.text(font, copyHover ? "§b[C]" : "§8[c]", copyX, curY + 4, copyHover ? 0xFF55FFFF : 0xFF888888);
				graphics.text(font, renHover ? "§e[R]" : "§8[r]", renX, curY + 4, renHover ? 0xFFFFAA00 : 0xFF888888);
				graphics.text(font, delHover ? "§c[X]" : "§8[x]", delX, curY + 4, delHover ? 0xFFFF5555 : 0xFF888888);

				if (copyHover) {
					hoveredTip = "Copy";
				} else if (renHover) {
					hoveredTip = "Rename";
				} else if (delHover) {
					hoveredTip = "Delete";
				}

				curY += rowH;
			}
		}

		if (hoveredTip != null) {
			int tw = font.width(hoveredTip) + 8;
			int th = 13;
			int tx = Math.max(2, Math.min(screen.width - tw - 2, mouseX + 8));
			int ty = Math.max(2, Math.min(screen.height - th - 2, mouseY - 14));
			graphics.fill(tx, ty, tx + tw, ty + th, 0xF50B100D);
			graphics.outline(tx, ty, tw, th, 0xFF46C67E);
			graphics.text(font, hoveredTip, tx + 4, ty + 3, 0xFFFFFFFF);
		}
	}

	private static void renderButton(GuiGraphicsExtractor graphics, Font font, int x, int y, int w, int h, String text, int mouseX, int mouseY, boolean edenStyle, boolean active) {
		boolean hovered = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
		int bg;
		int border;
		int textCol;
		if (edenStyle) {
			bg = hovered ? (active ? 0x3D46C67E : 0x2EFFFFFF) : (active ? 0x2B46C67E : 0x16FFFFFF);
			border = active ? 0x8C46C67E : (hovered ? 0x66FFFFFF : 0x33FFFFFF);
			textCol = active ? 0xFF46C67E : (hovered ? 0xFFFFFFFF : 0xFFD0D8D3);
		} else {
			bg = hovered ? 0xFF2A394D : 0xFF18202A;
			border = hovered ? 0xFF55FFFF : 0xFF3E4A5B;
			textCol = hovered ? 0xFF55FFFF : 0xFFDDDDDD;
		}
		graphics.fill(x, y, x + w, y + h, bg);
		graphics.outline(x, y, w, h, border);
		int textX = x + (w - font.width(text)) / 2;
		int textY = y + (h - 8) / 2;
		graphics.text(font, text, textX, textY, textCol);
	}

	/** Click handler for vanilla territory chest menus (returns {@code false} if click was consumed). */
	public static boolean handleMouseClick(Screen screen, double mouseX, double mouseY, int button, Map<String, TerritoryPreset.TerritoryLoadout> fallbackLoadouts) {
		if (screen == null) {
			return true;
		}
		int barWidth = Math.min(screen.width - 20, 640);
		return handleMouseClickAt(screen, (screen.width - barWidth) / 2, 4, barWidth, mouseX, mouseY, button, fallbackLoadouts, null, false);
	}

	/** Click handler for the docked preset bar inside Eden's Territory Management Screen. */
	public static boolean handleDockedMouseClick(Screen screen, int barX, int barY, int barWidth, double mouseX, double mouseY, int button, Map<String, TerritoryPreset.TerritoryLoadout> fallbackLoadouts, Runnable onFocusTarget) {
		if (screen == null) {
			return true;
		}
		return handleMouseClickAt(screen, barX, barY, barWidth, mouseX, mouseY, button, fallbackLoadouts, onFocusTarget, true);
	}

	private static boolean handleMouseClickAt(Screen screen, int barX, int barY, int barWidth, double mouseX, double mouseY, int button, Map<String, TerritoryPreset.TerritoryLoadout> fallbackLoadouts, Runnable onFocusTarget, boolean allowInstructionWrap) {
		EdenModClient mod = EdenModClient.instance();
		BridgeConfig config = mod != null ? mod.config() : null;
		if (mod == null || mod.isObserver() || config == null || !config.presetsEnabled() || (button != InputConstants.MOUSE_BUTTON_LEFT && button != InputConstants.MOUSE_BUTTON_RIGHT)) {
			return true;
		}

		boolean showSkip = lastRenderedShowSkip && TerritoryGuideController.hasActivePreset();
		BarLayout lay = computeBarLayout(barX, barY, barWidth, showSkip, allowInstructionWrap);

		Minecraft mc = Minecraft.getInstance();

		// Right click on preset selector -> Rename active preset
		if (button == InputConstants.MOUSE_BUTTON_RIGHT && mouseX >= lay.btnSelX() && mouseX < lay.btnSelX() + lay.btnSelW() && mouseY >= lay.btnSelY() && mouseY < lay.btnSelY() + BTN_H) {
			if (TerritoryGuideController.hasActivePreset()) {
				dropdownOpen = false;
				mc.gui.setScreen(new RenamePresetScreen(screen, TerritoryGuideController.activePreset().name()));
				return false;
			}
		}

		// Dropdown clicks if open
		if (dropdownOpen) {
			Map<String, String> presets = TerritoryGuideController.savedPresets();
			int count = presets.size();
			int headerH = 18;
			int rowH = 16;
			int dropH = headerH + (1 + Math.max(1, count)) * rowH + 4;
			int dropX = lay.dropdownX(screen.width);
			int dropY = lay.btnSelY() + BTN_H + 2;

			if (mouseX >= dropX && mouseX < dropX + DROP_W && mouseY >= dropY && mouseY < dropY + dropH) {
				int curY = dropY + headerH;
				if (mouseX >= dropX + 4 && mouseX < dropX + DROP_W - 4 && mouseY >= curY && mouseY < curY + rowH) {
					TerritoryGuideController.unselectPreset();
					dropdownOpen = false;
					if (mc.gui != null) {
						mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§e[Eden] Unselected territory preset."));
					}
					return false;
				}
				curY += rowH;

				for (String pName : new ArrayList<>(presets.keySet())) {
					int copyX = dropX + DROP_W - COPY_OFF;
					int renX = dropX + DROP_W - RENAME_OFF;
					int delX = dropX + DROP_W - DELETE_OFF;
					if (mouseX >= copyX && mouseX < copyX + ACTION_W && mouseY >= curY && mouseY < curY + rowH) {
						dropdownOpen = false;
						String code = presets.get(pName);
						if (code != null && !code.isEmpty()) {
							mc.keyboardHandler.setClipboard(code);
							if (mc.gui != null) {
								mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§a[Eden] Copied preset '" + pName + "' to clipboard!"));
							}
						} else if (mc.gui != null) {
							mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§c[Eden] Preset '" + pName + "' has no saved code."));
						}
						return false;
					}
					if (mouseX >= renX && mouseX < renX + ACTION_W && mouseY >= curY && mouseY < curY + rowH) {
						dropdownOpen = false;
						mc.gui.setScreen(new RenamePresetScreen(screen, pName));
						return false;
					}
					if (mouseX >= delX && mouseX < delX + ACTION_W && mouseY >= curY && mouseY < curY + rowH) {
						dropdownOpen = false;
						mc.gui.setScreen(new ConfirmScreen(confirmed -> {
							if (confirmed) {
								TerritoryGuideController.deleteSavedPreset(pName);
								if (mc.gui != null) {
									mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§e[Eden] Deleted preset: " + pName));
								}
							}
							mc.gui.setScreen(screen);
						}, Component.literal("Delete Territory Preset"), Component.literal("Are you sure you want to delete preset '§e" + pName + "§r'?")));
						return false;
					}
					if (mouseX >= dropX + 4 && mouseX < copyX - 2 && mouseY >= curY && mouseY < curY + rowH) {
						TerritoryGuideController.selectSavedPreset(pName);
						dropdownOpen = false;
						if (mc.gui != null) {
							mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§a[Eden] Selected preset: " + pName));
						}
						return false;
					}
					curY += rowH;
				}
				return false;
			}
			dropdownOpen = false;
			return false;
		}

		if (mouseX < barX || mouseX >= barX + barWidth || mouseY < barY || mouseY >= barY + lay.height()) {
			return true;
		}

		if (mouseX >= lay.btnPrevX() && mouseX < lay.btnPrevX() + lay.btnPrevW() && mouseY >= lay.btnPrevY() && mouseY < lay.btnPrevY() + BTN_H) {
			String next = TerritoryGuideController.cycleSavedPreset(-1);
			if (next != null && mc.gui != null) {
				mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§a[Eden] Preset: " + next));
			}
			return false;
		}

		if (mouseX >= lay.btnSelX() && mouseX < lay.btnSelX() + lay.btnSelW() && mouseY >= lay.btnSelY() && mouseY < lay.btnSelY() + BTN_H) {
			dropdownOpen = !dropdownOpen;
			return false;
		}

		if (mouseX >= lay.btnNextX() && mouseX < lay.btnNextX() + lay.btnNextW() && mouseY >= lay.btnNextY() && mouseY < lay.btnNextY() + BTN_H) {
			String next = TerritoryGuideController.cycleSavedPreset(1);
			if (next != null && mc.gui != null) {
				mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§a[Eden] Preset: " + next));
			}
			return false;
		}

		if (mouseX >= lay.btnCopyX() && mouseX < lay.btnCopyX() + lay.btnCopyW() && mouseY >= lay.btnCopyY() && mouseY < lay.btnCopyY() + BTN_H) {
			Map<String, TerritoryPreset.TerritoryLoadout> currentLoadouts = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
			currentLoadouts.putAll(TerritoryGuideController.sessionLoadouts());
			if (fallbackLoadouts != null) {
				currentLoadouts.putAll(fallbackLoadouts);
			}
			if (currentLoadouts.isEmpty()) {
				if (mc.gui != null) {
					mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§c[Eden] No territories loaded yet. Wait for menu to load."));
				}
			} else {
				Map<String, TerritoryPreset.TerritoryLoadout> cleanMap = new LinkedHashMap<>();
				for (Map.Entry<String, TerritoryPreset.TerritoryLoadout> entry : currentLoadouts.entrySet()) {
					String clean = TerritoryGuideController.canonicalTerritoryName(entry.getKey());
					if (!clean.isEmpty()) {
						cleanMap.put(clean, entry.getValue());
					}
				}
				String stamp = new SimpleDateFormat("MMM d HH:mm", Locale.US).format(new Date());
				String pName = TerritoryGuideController.getUniquePresetName(TerritoryGuideController.savedPresets(), "Claim " + stamp);
				TerritoryPreset preset = new TerritoryPreset(pName, "", Set.of(), cleanMap);
				String code = TerritoryPresetCodec.encodeBase64(preset);
				mc.keyboardHandler.setClipboard(code);
				TerritoryGuideController.savePresetToStorage(pName, code);
				if (mc.gui != null) {
					mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§a[Eden] Copied preset to clipboard & saved as '" + pName + "' (" + cleanMap.size() + " territories)!"));
				}
			}
			return false;
		}

		if (mouseX >= lay.btnPasteX() && mouseX < lay.btnPasteX() + lay.btnPasteW() && mouseY >= lay.btnPasteY() && mouseY < lay.btnPasteY() + BTN_H) {
			String clipboard = mc.keyboardHandler.getClipboard();
			if (clipboard != null && clipboard.length() > TerritoryPresetCodec.MAX_INPUT_CHARS) {
				if (mc.gui != null) {
					mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§c[Eden] Preset code in clipboard is too large (max 64 KB)."));
				}
				return false;
			}
			try {
				TerritoryPreset preset = TerritoryPresetCodec.parse(clipboard);
				if (preset != null && !preset.territories().isEmpty()) {
					TerritoryGuideController.savePresetToStorage(preset.name(), clipboard);
					if (mc.gui != null) {
						mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§a[Eden] Imported preset: " + preset.name() + " (" + preset.territories().size() + " territories)!"));
					}
				} else {
					if (mc.gui != null) {
						mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§c[Eden] Preset code contains no territories."));
					}
				}
			} catch (Exception e) {
				if (mc.gui != null) {
					mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§c[Eden] Invalid preset in clipboard: " + e.getMessage()));
				}
			}
			return false;
		}

		if (mouseX >= lay.btnRenameX() && mouseX < lay.btnRenameX() + lay.btnRenameW() && mouseY >= lay.btnRenameY() && mouseY < lay.btnRenameY() + BTN_H) {
			if (TerritoryGuideController.hasActivePreset()) {
				dropdownOpen = false;
				mc.gui.setScreen(new RenamePresetScreen(screen, TerritoryGuideController.activePreset().name()));
			} else if (mc.gui != null) {
				mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§c[Eden] No active preset to rename."));
			}
			return false;
		}

		if (mouseX >= lay.btnUnselX() && mouseX < lay.btnUnselX() + lay.btnUnselW() && mouseY >= lay.btnUnselY() && mouseY < lay.btnUnselY() + BTN_H) {
			TerritoryGuideController.unselectPreset();
			if (mc.gui != null) {
				mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§e[Eden] Unselected territory preset."));
			}
			return false;
		}

		if (showSkip && mouseX >= lay.btnSkipX() && mouseX < lay.btnSkipX() + lay.btnSkipW() && mouseY >= lay.btnSkipY() && mouseY < lay.btnSkipY() + BTN_H) {
			if (button == InputConstants.MOUSE_BUTTON_LEFT) {
				TerritoryGuideController.skipForward();
				if (mc.gui != null) {
					mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§e[Eden] Skipped current instruction."));
				}
			} else if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
				TerritoryGuideController.skipBackwards();
				if (mc.gui != null) {
					mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§e[Eden] Returned to previous instruction."));
				}
			}
			return false;
		}

		// Clickable instruction / [Locate] area pans map to target territory
		int boxLeft = lay.textX() == barX + 4 ? lay.textX() : lay.textX() - 3;
		if (onFocusTarget != null && lay.textRight() - lay.textX() > 12 && mouseX >= boxLeft && mouseX < lay.textRight() && mouseY >= lay.textY() && mouseY < lay.textY() + BTN_H) {
			onFocusTarget.run();
			return false;
		}

		return false;
	}
}
