package tel.eden.mod.util;

import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.Holder;
import net.minecraft.sounds.SoundEvent;

/** UI sound instances. Minecraft 26.x only takes holders, and always wants a volume. */
public final class UiSounds {
	/** The volume vanilla used when none was given. */
	private static final float DEFAULT_VOLUME = 0.25f;

	private UiSounds() {
	}

	public static SimpleSoundInstance forUI(Holder<SoundEvent> sound, float pitch, float volume) {
		return SimpleSoundInstance.forUI(sound, pitch, volume);
	}

	public static SimpleSoundInstance forUI(SoundEvent sound, float pitch, float volume) {
		return SimpleSoundInstance.forUI(Holder.direct(sound), pitch, volume);
	}

	public static SimpleSoundInstance forUI(Holder<SoundEvent> sound, float pitch) {
		return SimpleSoundInstance.forUI(sound, pitch, DEFAULT_VOLUME);
	}

	public static SimpleSoundInstance forUI(SoundEvent sound, float pitch) {
		return SimpleSoundInstance.forUI(Holder.direct(sound), pitch, DEFAULT_VOLUME);
	}
}
