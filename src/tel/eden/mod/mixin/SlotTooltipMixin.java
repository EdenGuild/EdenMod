package tel.eden.mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import tel.eden.mod.EdenModClient;
import tel.eden.mod.config.BridgeConfig;
import tel.eden.mod.raid.RaidGambitSafety;

/**
 * Adds the raid-ready warnings to the tooltip of the "Click to Ready Up" slot. In 26.x a container slot is a
 * widget whose default tooltip provider builds the lines, so the lines are adjusted where it asks for them.
 */
@Mixin(targets = "net.minecraft.client.gui.components.inventory.SlotWidget$TooltipProvider$WithDefaultFilledSlot")
abstract class SlotTooltipMixin {
	@WrapOperation(method = "forFilledSlot", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/Screen;getTooltipFromItem(Lnet/minecraft/client/Minecraft;Lnet/minecraft/world/item/ItemStack;)Ljava/util/List;"))
	private List<Component> edenmod$appendRaidReadyTooltip(Minecraft minecraft, ItemStack stack, Operation<List<Component>> original, @Local(argsOnly = true) Slot slot) {
		List<Component> base = original.call(minecraft, stack);
		try {
			BridgeConfig config = EdenModClient.instance().config();
			if (config == null || !RaidGambitSafety.isReadyClickSlot(slot) || !(minecraft.gui.screen() instanceof AbstractContainerScreen<?> screen)) {
				return base;
			}
			AbstractContainerMenu menu = screen.getMenu();
			if (!RaidGambitSafety.isRaidReadyMenu(menu) || RaidGambitSafety.isPlayerAlreadyReadied(menu)) {
				return base;
			}
			List<Component> warnings = new ArrayList<>();
			if (config.raidGambitSafety && config.raidGambitMinimum > 0) {
				int enabled = RaidGambitSafety.countEnabledGambits(menu);
				if (enabled < config.raidGambitMinimum) {
					warnings.add(RaidGambitSafety.getTooltipWarning(config.raidGambitMinimum));
				}
			}
			if (config.requireGuildRaid && !RaidGambitSafety.isGuildRaidAvailable(menu)) {
				warnings.add(RaidGambitSafety.getGuildRaidTooltipWarning());
			}
			if (warnings.isEmpty()) {
				return base;
			}
			List<Component> tooltip = new ArrayList<>(base != null ? base : List.of());
			int insertIdx = -1;
			for (int i = 0; i < tooltip.size(); i++) {
				String text = net.minecraft.ChatFormatting.stripFormatting(tooltip.get(i).getString()).trim();
				if (text.contains("Click to Ready Up") || text.equalsIgnoreCase("Click to Ready Up")) {
					insertIdx = i;
					break;
				}
			}
			if (insertIdx != -1) {
				for (Component w : warnings) {
					tooltip.add(insertIdx++, w);
				}
				tooltip.add(insertIdx, Component.empty());
			} else {
				tooltip.add(Component.empty());
				tooltip.addAll(warnings);
			}
			return tooltip;
		} catch (Throwable ignored) {
			return base;
		}
	}
}
