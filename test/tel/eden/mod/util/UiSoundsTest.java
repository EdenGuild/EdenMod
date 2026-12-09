package tel.eden.mod.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tel.eden.mod.MinecraftBootstrap;

/** Every overload must reach vanilla; an earlier version called itself and overflowed the stack on any button click. */
class UiSoundsTest {
	@BeforeAll
	static void setupMinecraft() {
		MinecraftBootstrap.init();
	}

	@Test
	void everyOverloadBuildsAUiSoundWithoutRecursing() {
		SimpleSoundInstance[] instances = {UiSounds.forUI(SoundEvents.UI_BUTTON_CLICK, 1.2f, 0.5f), UiSounds.forUI(SoundEvents.ANVIL_LAND, 1.0f, 0.5f), UiSounds.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0f), UiSounds.forUI(SoundEvents.ANVIL_LAND, 1.0f),};
		for (SimpleSoundInstance instance : instances) {
			assertEquals(SoundSource.UI, instance.getSource());
			assertTrue(instance.isRelative());
		}
		assertEquals(SoundEvents.UI_BUTTON_CLICK.value().location(), instances[0].getIdentifier());
		assertEquals(SoundEvents.ANVIL_LAND.location(), instances[1].getIdentifier());
	}
}
