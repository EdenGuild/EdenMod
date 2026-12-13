package tel.eden.mod.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tel.eden.mod.TestResources;
import tel.eden.mod.map.TerritoryMapData.TerritoryMapSnapshot;
import tel.eden.mod.map.TerritoryMapService.PlayerGuild;

class TerritoryMapServiceTest {
	@Test
	void savesAndLoadsTerritoryCacheAsStaleSnapshot(@TempDir Path tempDir) throws Exception {
		String wynnJson = TestResources.text(TerritoryMapDataTest.class, "wynn-territory-list.json");
		Path cacheFile = tempDir.resolve("territory-map-cache.json");

		TerritoryMapService.saveCacheTo(cacheFile, 123_456L, wynnJson, Map.of("uuid-eden", "#46c67e"));
		assertTrue(Files.isRegularFile(cacheFile));

		TerritoryMapSnapshot loaded = TerritoryMapService.loadCacheFrom(cacheFile);
		assertNotNull(loaded);
		assertTrue(loaded.stale());
		assertEquals(123_456L, loaded.updatedAtMs());
		assertEquals(4, loaded.territories().size());
		assertEquals("#46c67e", loaded.byName().get("Detlas").guild().colorHex());
	}

	@Test
	void loadCacheRejectsMissingOrCorruptFiles(@TempDir Path tempDir) throws Exception {
		assertNull(TerritoryMapService.loadCacheFrom(tempDir.resolve("missing.json")));

		Path corrupt = tempDir.resolve("corrupt.json");
		Files.writeString(corrupt, "{not valid json");
		assertNull(TerritoryMapService.loadCacheFrom(corrupt));
	}

	@Test
	void parsesPlayerGuildSafely() {
		PlayerGuild full = TerritoryMapService.parsePlayerGuild("{\"username\":\"Steve\",\"guild\":{\"uuid\":\"u-1\",\"name\":\"Eden\"}}");
		assertEquals(new PlayerGuild("u-1", "Eden"), full);

		PlayerGuild guildless = TerritoryMapService.parsePlayerGuild("{\"username\":\"Alex\",\"guild\":null}");
		assertEquals(new PlayerGuild("", ""), guildless);

		assertNull(TerritoryMapService.parsePlayerGuild("not-json"));
		assertNull(TerritoryMapService.parsePlayerGuild(""));
	}
}
