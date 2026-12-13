package tel.eden.mod.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import tel.eden.mod.map.TerritoryManageMapScreen.ToolbarLayout;

class TerritoryManageMapScreenLayoutTest {

	@Test
	void toolbarFitsInSingleRowWhenScreenIsWide() {
		int[] widths = {36, 130, 44, 148, 48, 48, 52, 26, 28, 52, 66, 56};
		ToolbarLayout layout = TerritoryManageMapScreen.layoutToolbarRows(widths, 3, 900);

		assertEquals(1, layout.rows());
		for (int i = 0; i < widths.length; i++) {
			assertEquals(0, layout.groupRow()[i]);
			assertTrue(layout.groupX()[i] + widths[i] <= 900);
		}
	}

	@Test
	void toolbarWrapsPresetsAndLoadoutsInsideViewportAtHighGuiScale() {
		int[] widths = {36, 72, 44, 148, 48, 48, 52, 26, 28, 52, 66, 56};
		for (int maxInner : new int[]{580, 420, 320}) {
			ToolbarLayout layout = TerritoryManageMapScreen.layoutToolbarRows(widths, 3, maxInner);
			assertTrue(layout.rows() >= 2, "expected wrapping for maxInner=" + maxInner);
			assertTrue(layout.widestRowWidth() <= maxInner, "widest row overflowed maxInner=" + maxInner);
			for (int i = 0; i < widths.length; i++) {
				assertTrue(layout.groupX()[i] >= 0 && layout.groupX()[i] + widths[i] <= maxInner, "group " + i + " overflowed maxInner=" + maxInner);
			}
		}
	}
}
