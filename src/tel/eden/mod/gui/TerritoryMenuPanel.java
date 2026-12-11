package tel.eden.mod.gui;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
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
	private static final int DROP_W = 228;
	private static final int COPY_OFF = 56;
	private static final int RENAME_OFF = 38;
	private static final int DELETE_OFF = 20;
	private static final int ACTION_W = 16;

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

	/** Floating top HUD bar for vanilla territory chest menus. */
	public static void renderHudBar(Screen screen, GuiGraphics graphics, int mouseX, int mouseY, TerritoryGuideController.GuideStep step) {
		if (screen == null) {
			return;
		}
		int barWidth = Math.min(screen.width - 20, 640);
		renderBarAt(screen, graphics, (screen.width - barWidth) / 2, 4, barWidth, mouseX, mouseY, step, false, false);
	}

	/** Docked Eden-styled preset bar rendered directly below the Territory Management toolbar. */
	public static void renderDockedBar(Screen screen, GuiGraphics graphics, int barX, int barY, int barWidth, int mouseX, int mouseY, TerritoryGuideController.GuideStep step, boolean canFocusTarget) {
		if (screen == null) {
			return;
		}
		renderBarAt(screen, graphics, barX, barY, barWidth, mouseX, mouseY, step, true, canFocusTarget);
	}

	private static void renderBarAt(Screen screen, GuiGraphics graphics, int barX, int barY, int barWidth, int mouseX, int mouseY, TerritoryGuideController.GuideStep step, boolean edenStyle, boolean canFocusTarget) {
		Minecraft mc = Minecraft.getInstance();
		Font font = mc.font;
		if (font == null) {
			return;
		}

		int panelBg = edenStyle ? 0xE60B100D : 0xF012161E;
		int panelBorder = edenStyle ? 0x26FFFFFF : 0xFF3E4A5B;
		graphics.fill(barX, barY, barX + barWidth, barY + BAR_HEIGHT, panelBg);
		graphics.renderOutline(barX, barY, barWidth, BAR_HEIGHT, panelBorder);

		int btnY = barY + 3;
		int btnH = 18;
		int btnPrevX = barX + 4;
		int btnPrevW = 14;
		renderButton(graphics, font, btnPrevX, btnY, btnPrevW, btnH, "<", mouseX, mouseY, edenStyle, false);

		int btnSelX = btnPrevX + btnPrevW + 2;
		int btnSelW = 114;
		boolean hasActive = TerritoryGuideController.hasActivePreset();
		String activeName = hasActive ? TerritoryGuideController.activePreset().name() : "None";
		String arrow = dropdownOpen ? "\u25B2" : "\u25BC";
		String displayPresetName = font.plainSubstrByWidth(activeName, btnSelW - 18) + " " + arrow;
		renderButton(graphics, font, btnSelX, btnY, btnSelW, btnH, displayPresetName, mouseX, mouseY, edenStyle, hasActive);

		int btnNextX = btnSelX + btnSelW + 2;
		int btnNextW = 14;
		renderButton(graphics, font, btnNextX, btnY, btnNextW, btnH, ">", mouseX, mouseY, edenStyle, false);

		int btnCopyX = btnNextX + btnNextW + 4;
		int btnCopyW = 40;
		renderButton(graphics, font, btnCopyX, btnY, btnCopyW, btnH, "Copy", mouseX, mouseY, edenStyle, false);

		int btnPasteX = btnCopyX + btnCopyW + 3;
		int btnPasteW = 40;
		renderButton(graphics, font, btnPasteX, btnY, btnPasteW, btnH, "Paste", mouseX, mouseY, edenStyle, false);

		int btnRenameX = btnPasteX + btnPasteW + 3;
		int btnRenameW = 46;
		renderButton(graphics, font, btnRenameX, btnY, btnRenameW, btnH, "Rename", mouseX, mouseY, edenStyle, false);

		int btnUnselX = btnRenameX + btnRenameW + 3;
		int btnUnselW = 48;
		renderButton(graphics, font, btnUnselX, btnY, btnUnselW, btnH, "Unselect", mouseX, mouseY, edenStyle, false);

		boolean showSkip = hasActive && (step != null && step.action() != TerritoryGuideController.ActionType.NONE && step.action() != TerritoryGuideController.ActionType.ALL_COMPLETE);
		lastRenderedShowSkip = showSkip;
		int btnSkipX = btnUnselX + btnUnselW + 3;
		int btnSkipW = 34;
		if (showSkip) {
			renderButton(graphics, font, btnSkipX, btnY, btnSkipW, btnH, "Skip", mouseX, mouseY, edenStyle, false);
		}

		// Instruction label (clickable in docked map bar when a target territory can be focused)
		int textX = showSkip ? (btnSkipX + btnSkipW + 6) : (btnUnselX + btnUnselW + 6);
		int btnDisableW = 24;
		int btnDisableX = barX + barWidth - 4 - btnDisableW;
		int btnCollapseW = 16;
		int btnCollapseX = btnDisableX - 2 - btnCollapseW;
		int textRight = edenStyle ? (btnCollapseX - 4) : (barX + barWidth - 4);
		int textMaxW = textRight - textX;
		if (textMaxW > 12) {
			boolean focusHovered = canFocusTarget && !dropdownOpen && mouseX >= textX - 3 && mouseX < textRight && mouseY >= barY + 2 && mouseY < barY + BAR_HEIGHT - 2;
			if (canFocusTarget) {
				int pillBg = focusHovered ? 0x2646C67E : 0x1046C67E;
				int pillBorder = focusHovered ? 0x8046C67E : 0x3346C67E;
				graphics.fill(textX - 3, btnY, textRight, btnY + btnH, pillBg);
				graphics.renderOutline(textX - 3, btnY, textRight - (textX - 3), btnH, pillBorder);
			}
			String focusTag = canFocusTarget ? " [Locate]" : "";
			int tagW = canFocusTarget ? font.width(focusTag) : 0;
			String instruction = (hasActive && step != null) ? step.instruction() : "§7No preset active. Select or paste a preset.";
			int availTextW = Math.max(8, textMaxW - tagW - (canFocusTarget ? 4 : 0));
			if (font.width(instruction) > availTextW) {
				instruction = font.plainSubstrByWidth(instruction, Math.max(4, availTextW - 10)) + "...";
			}
			graphics.drawString(font, instruction, textX, barY + 8, 0xFFFFFFFF);
			if (canFocusTarget && textMaxW > tagW + 12) {
				graphics.drawString(font, focusTag, textRight - tagW - 3, barY + 8, focusHovered ? 0xFF55FF55 : 0xFF46C67E);
			}
		}
		if (edenStyle) {
			renderButton(graphics, font, btnCollapseX, btnY, btnCollapseW, btnH, "\u25B2", mouseX, mouseY, true, false);
			renderButton(graphics, font, btnDisableX, btnY, btnDisableW, btnH, "Off", mouseX, mouseY, true, false);
		}

		if (dropdownOpen) {
			renderPresetDropdown(screen, graphics, font, btnSelX, btnY + btnH + 2, mouseX, mouseY, edenStyle);
		}
	}

	private static void renderPresetDropdown(Screen screen, GuiGraphics graphics, Font font, int x, int y, int mouseX, int mouseY, boolean edenStyle) {
		Map<String, String> presets = TerritoryGuideController.savedPresets();
		int count = presets.size();
		int headerH = 18;
		int rowH = 16;
		int dropH = headerH + (1 + Math.max(1, count)) * rowH + 4;

		graphics.fill(x, y, x + DROP_W, y + dropH, edenStyle ? 0xF50B100D : 0xF510141D);
		graphics.renderOutline(x, y, DROP_W, dropH, edenStyle ? 0x38FFFFFF : 0xFF3E4A5B);

		graphics.drawString(font, "§6Saved Presets (" + count + "):", x + 6, y + 5, 0xFFE9C15E);

		int curY = y + headerH;
		String active = TerritoryGuideController.hasActivePreset() ? TerritoryGuideController.activePreset().name() : "";
		int hoverFill = edenStyle ? 0x2846C67E : 0xFF2A394D;

		boolean isNoneActive = !TerritoryGuideController.hasActivePreset();
		boolean noneHover = mouseX >= x + 4 && mouseX < x + DROP_W - 4 && mouseY >= curY && mouseY < curY + rowH;
		if (noneHover) {
			graphics.fill(x + 2, curY, x + DROP_W - 4, curY + rowH, hoverFill);
		}
		String noneBullet = isNoneActive ? "§a● " : "§7○ ";
		graphics.drawString(font, noneBullet + "§7None §8(Unselect)", x + 6, curY + 4, isNoneActive ? 0xFF55FF55 : 0xFFCCCCCC);
		curY += rowH;

		String hoveredTip = null;
		if (presets.isEmpty()) {
			graphics.drawString(font, "§7No presets saved yet.", x + 8, curY + 4, 0xFFAAAAAA);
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
				graphics.drawString(font, label, x + 6, curY + 4, isActive ? 0xFF55FF55 : 0xFFDDDDDD);

				graphics.drawString(font, copyHover ? "§b[C]" : "§8[c]", copyX, curY + 4, copyHover ? 0xFF55FFFF : 0xFF888888);
				graphics.drawString(font, renHover ? "§e[R]" : "§8[r]", renX, curY + 4, renHover ? 0xFFFFAA00 : 0xFF888888);
				graphics.drawString(font, delHover ? "§c[X]" : "§8[x]", delX, curY + 4, delHover ? 0xFFFF5555 : 0xFF888888);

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
			graphics.renderOutline(tx, ty, tw, th, 0xFF46C67E);
			graphics.drawString(font, hoveredTip, tx + 4, ty + 3, 0xFFFFFFFF);
		}
	}

	private static void renderButton(GuiGraphics graphics, Font font, int x, int y, int w, int h, String text, int mouseX, int mouseY, boolean edenStyle, boolean active) {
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
		graphics.renderOutline(x, y, w, h, border);
		int textX = x + (w - font.width(text)) / 2;
		int textY = y + (h - 8) / 2;
		graphics.drawString(font, text, textX, textY, textCol);
	}

	/** Click handler for vanilla territory chest menus (returns {@code false} if click was consumed). */
	public static boolean handleMouseClick(Screen screen, double mouseX, double mouseY, int button, Map<String, TerritoryPreset.TerritoryLoadout> fallbackLoadouts) {
		if (screen == null) {
			return true;
		}
		int barWidth = Math.min(screen.width - 20, 640);
		return handleMouseClickAt(screen, (screen.width - barWidth) / 2, 4, barWidth, mouseX, mouseY, button, fallbackLoadouts, null, null, null);
	}

	/** Click handler for the docked preset bar inside Eden's Territory Management Screen. */
	public static boolean handleDockedMouseClick(Screen screen, int barX, int barY, int barWidth, double mouseX, double mouseY, int button, Map<String, TerritoryPreset.TerritoryLoadout> fallbackLoadouts, Runnable onFocusTarget, Runnable onCollapse, Runnable onDisable) {
		if (screen == null) {
			return true;
		}
		return handleMouseClickAt(screen, barX, barY, barWidth, mouseX, mouseY, button, fallbackLoadouts, onFocusTarget, onCollapse, onDisable);
	}

	private static boolean handleMouseClickAt(Screen screen, int barX, int barY, int barWidth, double mouseX, double mouseY, int button, Map<String, TerritoryPreset.TerritoryLoadout> fallbackLoadouts, Runnable onFocusTarget, Runnable onCollapse, Runnable onDisable) {
		EdenModClient mod = EdenModClient.instance();
		BridgeConfig config = mod != null ? mod.config() : null;
		if (mod == null || mod.isObserver() || config == null || !config.presetsEnabled() || (button != 0 && button != 1)) {
			return true;
		}

		int btnY = barY + 3;
		int btnH = 18;
		int btnPrevX = barX + 4;
		int btnPrevW = 14;
		int btnSelX = btnPrevX + btnPrevW + 2;
		int btnSelW = 114;
		int btnNextX = btnSelX + btnSelW + 2;
		int btnNextW = 14;
		int btnCopyX = btnNextX + btnNextW + 4;
		int btnCopyW = 40;
		int btnPasteX = btnCopyX + btnCopyW + 3;
		int btnPasteW = 40;
		int btnRenameX = btnPasteX + btnPasteW + 3;
		int btnRenameW = 46;
		int btnUnselX = btnRenameX + btnRenameW + 3;
		int btnUnselW = 48;
		int btnSkipX = btnUnselX + btnUnselW + 3;
		int btnSkipW = 34;

		Minecraft mc = Minecraft.getInstance();

		// Right click on preset selector -> Rename active preset
		if (button == 1 && mouseX >= btnSelX && mouseX < btnSelX + btnSelW && mouseY >= btnY && mouseY < btnY + btnH) {
			if (TerritoryGuideController.hasActivePreset()) {
				dropdownOpen = false;
				mc.setScreen(new RenamePresetScreen(screen, TerritoryGuideController.activePreset().name()));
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
			int dropX = btnSelX;
			int dropY = btnY + btnH + 2;

			if (mouseX >= dropX && mouseX < dropX + DROP_W && mouseY >= dropY && mouseY < dropY + dropH) {
				int curY = dropY + headerH;
				if (mouseX >= dropX + 4 && mouseX < dropX + DROP_W - 4 && mouseY >= curY && mouseY < curY + rowH) {
					TerritoryGuideController.unselectPreset();
					dropdownOpen = false;
					if (mc.gui != null) {
						mc.gui.getChat().addMessage(Component.literal("§e[Eden] Unselected territory preset."));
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
								mc.gui.getChat().addMessage(Component.literal("§a[Eden] Copied preset '" + pName + "' to clipboard!"));
							}
						} else if (mc.gui != null) {
							mc.gui.getChat().addMessage(Component.literal("§c[Eden] Preset '" + pName + "' has no saved code."));
						}
						return false;
					}
					if (mouseX >= renX && mouseX < renX + ACTION_W && mouseY >= curY && mouseY < curY + rowH) {
						dropdownOpen = false;
						mc.setScreen(new RenamePresetScreen(screen, pName));
						return false;
					}
					if (mouseX >= delX && mouseX < delX + ACTION_W && mouseY >= curY && mouseY < curY + rowH) {
						dropdownOpen = false;
						mc.setScreen(new ConfirmScreen(confirmed -> {
							if (confirmed) {
								TerritoryGuideController.deleteSavedPreset(pName);
								if (mc.gui != null) {
									mc.gui.getChat().addMessage(Component.literal("§e[Eden] Deleted preset: " + pName));
								}
							}
							mc.setScreen(screen);
						}, Component.literal("Delete Territory Preset"), Component.literal("Are you sure you want to delete preset '§e" + pName + "§r'?")));
						return false;
					}
					if (mouseX >= dropX + 4 && mouseX < copyX - 2 && mouseY >= curY && mouseY < curY + rowH) {
						TerritoryGuideController.selectSavedPreset(pName);
						dropdownOpen = false;
						if (mc.gui != null) {
							mc.gui.getChat().addMessage(Component.literal("§a[Eden] Selected preset: " + pName));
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

		if (mouseX < barX || mouseX >= barX + barWidth || mouseY < barY || mouseY >= barY + BAR_HEIGHT) {
			return true;
		}

		if (mouseX >= btnPrevX && mouseX < btnPrevX + btnPrevW && mouseY >= btnY && mouseY < btnY + btnH) {
			String next = TerritoryGuideController.cycleSavedPreset(-1);
			if (next != null && mc.gui != null) {
				mc.gui.getChat().addMessage(Component.literal("§a[Eden] Preset: " + next));
			}
			return false;
		}

		if (mouseX >= btnSelX && mouseX < btnSelX + btnSelW && mouseY >= btnY && mouseY < btnY + btnH) {
			dropdownOpen = !dropdownOpen;
			return false;
		}

		if (mouseX >= btnNextX && mouseX < btnNextX + btnNextW && mouseY >= btnY && mouseY < btnY + btnH) {
			String next = TerritoryGuideController.cycleSavedPreset(1);
			if (next != null && mc.gui != null) {
				mc.gui.getChat().addMessage(Component.literal("§a[Eden] Preset: " + next));
			}
			return false;
		}

		if (mouseX >= btnCopyX && mouseX < btnCopyX + btnCopyW && mouseY >= btnY && mouseY < btnY + btnH) {
			Map<String, TerritoryPreset.TerritoryLoadout> currentLoadouts = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
			currentLoadouts.putAll(TerritoryGuideController.sessionLoadouts());
			if (fallbackLoadouts != null) {
				currentLoadouts.putAll(fallbackLoadouts);
			}
			if (currentLoadouts.isEmpty()) {
				if (mc.gui != null) {
					mc.gui.getChat().addMessage(Component.literal("§c[Eden] No territories loaded yet. Wait for menu to load."));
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
					mc.gui.getChat().addMessage(Component.literal("§a[Eden] Copied preset to clipboard & saved as '" + pName + "' (" + cleanMap.size() + " territories)!"));
				}
			}
			return false;
		}

		if (mouseX >= btnPasteX && mouseX < btnPasteX + btnPasteW && mouseY >= btnY && mouseY < btnY + btnH) {
			String clipboard = mc.keyboardHandler.getClipboard();
			if (clipboard != null && clipboard.length() > TerritoryPresetCodec.MAX_INPUT_CHARS) {
				if (mc.gui != null) {
					mc.gui.getChat().addMessage(Component.literal("§c[Eden] Preset code in clipboard is too large (max 64 KB)."));
				}
				return false;
			}
			try {
				TerritoryPreset preset = TerritoryPresetCodec.parse(clipboard);
				if (preset != null && !preset.territories().isEmpty()) {
					TerritoryGuideController.savePresetToStorage(preset.name(), clipboard);
					if (mc.gui != null) {
						mc.gui.getChat().addMessage(Component.literal("§a[Eden] Imported preset: " + preset.name() + " (" + preset.territories().size() + " territories)!"));
					}
				} else {
					if (mc.gui != null) {
						mc.gui.getChat().addMessage(Component.literal("§c[Eden] Preset code contains no territories."));
					}
				}
			} catch (Exception e) {
				if (mc.gui != null) {
					mc.gui.getChat().addMessage(Component.literal("§c[Eden] Invalid preset in clipboard: " + e.getMessage()));
				}
			}
			return false;
		}

		if (mouseX >= btnRenameX && mouseX < btnRenameX + btnRenameW && mouseY >= btnY && mouseY < btnY + btnH) {
			if (TerritoryGuideController.hasActivePreset()) {
				dropdownOpen = false;
				mc.setScreen(new RenamePresetScreen(screen, TerritoryGuideController.activePreset().name()));
			} else if (mc.gui != null) {
				mc.gui.getChat().addMessage(Component.literal("§c[Eden] No active preset to rename."));
			}
			return false;
		}

		if (mouseX >= btnUnselX && mouseX < btnUnselX + btnUnselW && mouseY >= btnY && mouseY < btnY + btnH) {
			TerritoryGuideController.unselectPreset();
			if (mc.gui != null) {
				mc.gui.getChat().addMessage(Component.literal("§e[Eden] Unselected territory preset."));
			}
			return false;
		}

		boolean showSkip = lastRenderedShowSkip && TerritoryGuideController.hasActivePreset();
		if (showSkip && mouseX >= btnSkipX && mouseX < btnSkipX + btnSkipW && mouseY >= btnY && mouseY < btnY + btnH) {
			if (button == 0) {
				TerritoryGuideController.skipForward();
				if (mc.gui != null) {
					mc.gui.getChat().addMessage(Component.literal("§e[Eden] Skipped current instruction."));
				}
			} else if (button == 1) {
				TerritoryGuideController.skipBackwards();
				if (mc.gui != null) {
					mc.gui.getChat().addMessage(Component.literal("§e[Eden] Returned to previous instruction."));
				}
			}
			return false;
		}

		int btnDisableW = 24;
		int btnDisableX = barX + barWidth - 4 - btnDisableW;
		int btnCollapseW = 16;
		int btnCollapseX = btnDisableX - 2 - btnCollapseW;

		if (onDisable != null && mouseX >= btnDisableX && mouseX < btnDisableX + btnDisableW && mouseY >= btnY && mouseY < btnY + btnH) {
			dropdownOpen = false;
			onDisable.run();
			return false;
		}

		if (onCollapse != null && mouseX >= btnCollapseX && mouseX < btnCollapseX + btnCollapseW && mouseY >= btnY && mouseY < btnY + btnH) {
			dropdownOpen = false;
			onCollapse.run();
			return false;
		}

		// Clickable instruction / [Locate] area pans map to target territory
		int textX = showSkip ? (btnSkipX + btnSkipW + 6) : (btnUnselX + btnUnselW + 6);
		int textRight = (onDisable != null || onCollapse != null) ? (btnCollapseX - 4) : (barX + barWidth - 4);
		if (onFocusTarget != null && mouseX >= textX - 3 && mouseX < textRight && mouseY >= btnY && mouseY < btnY + btnH) {
			onFocusTarget.run();
			return false;
		}

		return false;
	}
}
