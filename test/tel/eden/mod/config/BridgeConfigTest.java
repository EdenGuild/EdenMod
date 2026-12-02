package tel.eden.mod.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import tel.eden.mod.EdenModClient;

class BridgeConfigTest {
	@Test
	void presetsFollowSuiteRegardlessOfMemberStatus() {
		BridgeConfig config = new Gson().fromJson("{\"enabled\":true}", BridgeConfig.class);
		assertTrue(config.presetsEnabled());
		config.wasMember = false;
		assertTrue(config.presetsEnabled());
		config.wasMember = true;
		assertTrue(config.presetsEnabled());
		config.territoryMenuSuite = false;
		assertFalse(config.presetsEnabled());
	}

	@Test
	void travelerChatDefaultsOnAndGamesDefaultPerStanding() {
		BridgeConfig config = new BridgeConfig();
		assertTrue(config.travelerChat);
		assertEquals(BridgeConfig.MemberGames.GUILD, config.memberGames);
		assertTrue(config.travelerGames);
	}

	@Test
	void defaultsDiscordBridgeMessagesToTrue() {
		BridgeConfig config = new BridgeConfig();
		assertTrue(config.discordBridgeMessages);
	}

	@Test
	void preservesDiscordBridgeMessagesStateAcrossSerialization() {
		Gson gson = new Gson();
		BridgeConfig config = new BridgeConfig();
		config.discordBridgeMessages = false;

		String json = gson.toJson(config);
		BridgeConfig loaded = gson.fromJson(json, BridgeConfig.class);

		assertFalse(loaded.discordBridgeMessages);
	}

	@Test
	void defaultsToTrueWhenOmittedFromSerializedJson() {
		Gson gson = new Gson();
		String jsonWithoutField = "{\"enabled\":true}";

		BridgeConfig loaded = gson.fromJson(jsonWithoutField, BridgeConfig.class);

		assertTrue(loaded.discordBridgeMessages);
	}

	@Test
	void defaultsLoginLogoutModeToAll() {
		BridgeConfig config = new BridgeConfig();
		assertEquals(BridgeConfig.LoginLogoutMode.ALL, config.loginLogoutMode);
	}

	@Test
	void preservesLoginLogoutModeAcrossSerialization() {
		Gson gson = new Gson();
		BridgeConfig config = new BridgeConfig();
		config.loginLogoutMode = BridgeConfig.LoginLogoutMode.HIDE_ALL;

		String json = gson.toJson(config);
		BridgeConfig loaded = gson.fromJson(json, BridgeConfig.class);

		assertEquals(BridgeConfig.LoginLogoutMode.HIDE_ALL, loaded.loginLogoutMode);
	}

	@Test
	void migratesLegacyAnnounceSelfPresenceWhenPresent() {
		Gson gson = new Gson();
		String falseJson = "{\"announceSelfPresence\":false}";
		BridgeConfig loadedFalse = gson.fromJson(falseJson, BridgeConfig.class);
		BridgeConfig.migrateLegacyFields(loadedFalse);
		assertEquals(BridgeConfig.LoginLogoutMode.HIDE_MINE, loadedFalse.loginLogoutMode);

		String trueJson = "{\"announceSelfPresence\":true}";
		BridgeConfig loadedTrue = gson.fromJson(trueJson, BridgeConfig.class);
		BridgeConfig.migrateLegacyFields(loadedTrue);
		assertEquals(BridgeConfig.LoginLogoutMode.ALL, loadedTrue.loginLogoutMode);
	}

	@Test
	void ignoresRemovedEventAnnouncementsFieldOnLoad() {
		BridgeConfig loaded = new Gson().fromJson("{\"enabled\":true,\"eventAnnouncements\":false,\"partyAnnounce\":false}", BridgeConfig.class);
		BridgeConfig.migrateLegacyFields(loaded);
		assertTrue(loaded.enabled);
		assertFalse(loaded.partyAnnounce);
	}

	@Test
	void observersExcludeOnlyVerifiedMembersAndTravelers() {
		assertTrue(EdenModClient.isObserverStatus(EdenModClient.BridgeStatus.UNKNOWN));
		assertTrue(EdenModClient.isObserverStatus(EdenModClient.BridgeStatus.NOT_LINKED));
		assertTrue(EdenModClient.isObserverStatus(EdenModClient.BridgeStatus.NOT_MEMBER));
		assertFalse(EdenModClient.isObserverStatus(EdenModClient.BridgeStatus.TRAVELER));
		assertFalse(EdenModClient.isObserverStatus(EdenModClient.BridgeStatus.FULL));
	}
}
