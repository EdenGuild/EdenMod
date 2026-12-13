package tel.eden.mod.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import tel.eden.mod.chat.GuildReward;
import tel.eden.mod.guild.BackgroundContainerSession;
import tel.eden.mod.reward.GuildRewards.RewardType;

/**
 * A gift of 75 emerald clicks lost its first 20 confirmations: the burst is paced to the server's acknowledgements
 * (about 2.7 a second, so roughly 28 seconds), confirmations are claimed only after it, and every arriving one pruned
 * the queue of anything older than 20 seconds. The Guild Log was meant to make up the difference but could not be read.
 */
class GuildRewardsConfirmationMemoryTest {
	private static final String RECEIVER = "Asthae";
	private static final long START = 1_000_000L;

	private static GuildRewards rewards() {
		return new GuildRewards(new BackgroundContainerSession());
	}

	private static GuildReward emeraldGift() {
		return new GuildReward("catboy", RewardType.EMERALD.unitReward(), RECEIVER);
	}

	private static int claim(GuildRewards rewards, long since) {
		int claimed = 0;
		while (rewards.consumeConfirmation(RECEIVER, RewardType.EMERALD.unitReward(), since)) {
			claimed++;
		}
		return claimed;
	}

	@Test
	void everyConfirmationOfABurstLongerThanTwentySecondsIsStillClaimedAfterIt() {
		GuildRewards rewards = rewards();
		rewards.giftInProgress = true;
		for (int i = 0; i < 75; i++) {
			rewards.onConfirmedRewardAt(emeraldGift(), START + i * 370L);
		}
		assertEquals(75, claim(rewards, START));
	}

	@Test
	void strayConfirmationsAreStillForgottenWhenNoGiftRuns() {
		GuildRewards rewards = rewards();
		rewards.onConfirmedRewardAt(emeraldGift(), START);
		rewards.onConfirmedRewardAt(emeraldGift(), START + 25_000L);
		// The first is older than the 20 seconds kept for strays when the second arrives.
		assertEquals(1, claim(rewards, START));
	}

	@Test
	void aConfirmationFromBeforeTheRunIsNeverClaimedByIt() {
		GuildRewards rewards = rewards();
		rewards.onConfirmedRewardAt(emeraldGift(), START - 5_000L);
		rewards.giftInProgress = true;
		rewards.onConfirmedRewardAt(emeraldGift(), START + 100L);
		assertEquals(1, claim(rewards, START));
		assertFalse(rewards.consumeConfirmation(RECEIVER, RewardType.EMERALD.unitReward(), START));
	}
}
