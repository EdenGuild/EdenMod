package tel.eden.mod;

import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;

/**
 * Brings the game's registries up for tests that build {@code ItemStack}s, without a client or server.
 * Since 26.x {@code Bootstrap.bootStrap()} no longer attaches the default data components to items (they are
 * computed from the registries when a world loads), so an {@code ItemStack} would throw "Components not
 * bound yet". This does that step by hand.
 */
public final class MinecraftBootstrap {
	private static boolean done;

	private MinecraftBootstrap() {
	}

	public static synchronized void init() {
		if (done) {
			return;
		}
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		HolderLookup.Provider registries = VanillaRegistries.createWorldLookup();
		BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(registries).forEach(DataComponentInitializers.PendingComponents::apply);
		done = true;
	}
}
