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

	@Test
	void negativeHealingEfficiencyIsADrawbackNotTheStat() {
		assertEquals("WD", label("potion", "Healing Efficiency -14%", "Water Damage +72%"));
		assertEquals("WD", label("scroll", "Healing Efficiency -19%", "Water Damage +88%"));
		assertEquals("HE", label("potion", "Healing Efficiency +20%"));
		assertEquals("HE", label("food", "+20% Healing Efficiency"));
	}

	@Test
	void elementalDamageBeatsHealth() {
		assertEquals("ELE", label("potion", "Health +1,286", "Reflection +12%", "Thorns +13%", "Elemental Damage +13%"));
		assertEquals("HP", label("potion", "Health +1,286", "Elemental Damage -13%"));
	}

	@Test
	void rawSpellDamageFoodIsSdr() {
		assertEquals("SDR", label("food", "Gathering Speed +18%", "Fire Damage +29%", "Spell Damage +100"));
		assertEquals("SDR", label("food", "+100 Spell Damage"));
		assertEquals("SD", label("food", "Spell Damage +20%"));
		assertEquals("GS", label("food", "Walk Speed +18%", "Gathering Speed +18%"));
	}

	@Test
	void bareDamagePotionIsDmgButElementalKindsAreNot() {
		assertEquals("DMG", label("potion", "Health Regen -481", "Poison +5,942/3s", "Damage +61%"));
		assertEquals("WD", label("potion", "Water Damage +72%"));
		assertEquals("SD/MD", label("potion", "Main Attack Damage +20%", "Spell Damage +20%"));
	}
}
