package tel.eden.mod.item;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

// Lore lines as Wynncraft now writes them: the stat name, then its value.
class CustomItemTexturesTest {
	private static String label(String type, String... lore) {
		return CustomItemTextures.labelFor(type, "Crafted", List.of(lore));
	}

	@Test
	void negativeExplodingIsADrawbackNotTheStat() {
		assertEquals("MR", label("potion", "Mana Regen +39/5s", "Exploding -42%"));
		assertEquals("EXPL", label("potion", "Exploding +20%"));
	}

	@Test
	void fairyNeedsBothSpellDamageLinesInEitherOrder() {
		assertEquals("FAIRY", label("potion", "Mana Regen +17/5s", "Spell Damage +58%", "Spell Damage +268"));
		assertEquals("FAIRY", label("potion", "+17/5s Mana Regen", "+58% Spell Damage", "+268 Spell Damage"));
		assertEquals("GLA", label("potion", "Mana Regen +17/5s", "Spell Damage +58%"));
	}

	@Test
	void gatheringSpeedBeatsWalkSpeed() {
		assertEquals("GS", label("food", "Walk Speed +18%", "Gathering Speed +18%"));
		assertEquals("GS", label("scroll", "Walk Speed +15%", "Gathering Speed +15%"));
		assertEquals("GS", label("potion", "Walk Speed +15%", "Gathering Speed +15%"));
		assertEquals("WS", label("food", "Walk Speed +18%"));
	}
}
