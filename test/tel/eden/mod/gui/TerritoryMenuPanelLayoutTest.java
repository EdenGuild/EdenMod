package tel.eden.mod.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import tel.eden.mod.gui.TerritoryMenuPanel.BarLayout;

class TerritoryMenuPanelLayoutTest {

	@Test
	void wideDockedBarStaysSingleRow() {
		BarLayout layout = TerritoryMenuPanel.computeBarLayout(10, 30, 560, true, true);

		assertEquals(TerritoryMenuPanel.BAR_HEIGHT, layout.height());
		assertEquals(layout.btnPrevY(), layout.btnSkipY());
		assertEquals(layout.btnPrevY(), layout.textY());
		assertTrue(layout.btnSkipX() + layout.btnSkipW() < layout.textX());
		assertTrue(layout.textRight() <= 10 + 560 - 4);
	}

	@Test
	void narrowDockedBarWrapsWithoutOverflowingBarWidth() {
		for (int barWidth : new int[]{420, 340, 280}) {
			for (boolean showSkip : new boolean[]{false, true}) {
				BarLayout layout = TerritoryMenuPanel.computeBarLayout(10, 30, barWidth, showSkip, true);
				int rightLimit = 10 + barWidth;
				assertTrue(layout.height() > TerritoryMenuPanel.BAR_HEIGHT, "expected wrapped height for width=" + barWidth);
				assertTrue(layout.btnNextX() + layout.btnNextW() <= rightLimit);
				assertTrue(layout.btnUnselX() + layout.btnUnselW() <= rightLimit);
				if (showSkip) {
					assertTrue(layout.btnSkipX() + layout.btnSkipW() <= rightLimit);
				}
				assertTrue(layout.textRight() <= rightLimit);
			}
		}
	}

	@Test
	void vanillaChestHudBarStaysCompactWhenButtonsFit() {
		BarLayout layout = TerritoryMenuPanel.computeBarLayout(10, 4, 460, true, false);
		assertEquals(TerritoryMenuPanel.BAR_HEIGHT, layout.height());
		assertTrue(layout.btnSkipX() + layout.btnSkipW() <= 10 + 460 - 4);
	}
}
