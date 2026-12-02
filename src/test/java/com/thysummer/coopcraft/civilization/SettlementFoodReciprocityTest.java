package com.thysummer.coopcraft.civilization;

import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Real inventory/history/session pipeline with controlled terrain, not a live navigation test. */
class SettlementFoodReciprocityTest {
	@BeforeAll static void bootstrap() { SettlementFoodSharingTest.bootstrap(); }
	private record Candidate(UUID id, SimpleContainer bag, BlockPos position) { }

	@Test void actualHelpChangesOrdinaryChoiceButNeverBypassesNeedRouteOrJointHandover() {
		for (String scenario : List.of("ordinary", "blocked", "full", "fed", "left", "emergency")) {
			var f = new SettlementFoodSharingTest.Fixture();
			Candidate formerGiver = new Candidate(f.giver, f.bag, f.camp.center().offset(4, 0, 0));
			Candidate stranger = new Candidate(new UUID(92, 3), new SimpleContainer(8), f.camp.center().offset(-4, 0, 0));
			f.data.registerMember(f.camp, stranger.id(), 0); f.data.setSatiety(f.camp, stranger.id(), 35);
			var nearby = List.of(stranger, formerGiver); // World order initially favors the stranger.
			var cancelled = f.prepare(); SettlementFoodSharing.cancel(cancelled);
			assertNull(SettlementFoodSharing.finish(cancelled, () -> true, 1, "A", "B"));
			assertEquals(nearby, SettlementFoodSharingMemories.prioritizeRecipients(f.data, f.camp, f.recipient, nearby, Candidate::id));

			var proof = SettlementFoodSharing.finish(f.prepare(), () -> true, 2, "A", "B");
			assertNotNull(proof); assertTrue(f.data.rememberFoodSharing(f.camp, proof));
			assertEquals(15, f.bag.countItem(Items.BREAD)); assertEquals(1, f.other.countItem(Items.BREAD));
			assertEquals(nearby, SettlementFoodSharingMemories.prioritizeRecipients(f.data, f.camp, f.giver, nearby, Candidate::id),
				"Giving to someone does not mean they previously helped you");
			// Later B has surplus, while A and C need food. No simulation Person is required.
			f.bag.clearContent(); f.other.setItem(0, new ItemStack(Items.BREAD, 16));
			f.data.setSatiety(f.camp, f.giver, 35); f.data.setSatiety(f.camp, f.recipient, 80);
			switch (scenario) {
				case "full" -> { for (int i = 0; i < 8; i++) f.bag.setItem(i, new ItemStack(Items.STICK)); }
				case "fed" -> f.data.setSatiety(f.camp, f.giver, 80);
				case "left" -> f.data.removeMember(f.giver);
				case "emergency" -> f.data.setSatiety(f.camp, stranger.id(), 19);
			}
			f.data.setDirty(false);
			var ordered = SettlementFoodSharingMemories.prioritizeRecipients(f.data, f.camp, f.recipient, nearby, Candidate::id);
			assertFalse(f.data.isDirty());
			var selected = select(f, ordered, scenario.equals("blocked"));
			assertNotNull(selected, scenario);
			assertEquals(scenario.equals("ordinary") ? f.giver : stranger.id(), selected.recipient, scenario);
			assertEquals(16, f.other.countItem(Items.BREAD), "Planning and travel cannot debit food");
			assertEquals(1, f.data.foodSharingMemoriesOf(f.camp, f.recipient).size());

			var sessions = new SettlementFoodSharingSessions<SettlementFoodSharing.Ticket>();
			var pair = sessions.reserve(f.recipient, selected.recipient, 60, selected);
			assertNotNull(pair);
			assertTrue(sessions.join(pair, f.recipient, 60)); assertTrue(sessions.join(pair, selected.recipient, 60));
			for (long tick = 60; tick <= 100; tick++) {
				assertFalse(sessions.pulse(pair, f.recipient, tick, SettlementFoodSharing.valid(selected)));
				boolean completed = sessions.pulse(pair, selected.recipient, tick, SettlementFoodSharing.valid(selected));
				assertEquals(tick == 100, completed);
				if (completed) {
					var returned = SettlementFoodSharing.finish(selected, pair::completed, tick, "B", "Recipient");
					assertNotNull(returned); assertTrue(f.data.rememberFoodSharing(f.camp, returned));
				}
				assertEquals(tick == 100 ? 15 : 16, f.other.countItem(Items.BREAD));
			}
			assertEquals(1, selected.recipientBag.countItem(Items.BREAD));
			assertEquals(2, f.data.foodSharingMemoriesOf(f.camp, f.recipient).size());
			assertFalse(SettlementFoodSharing.finish(selected, () -> true));
			assertEquals(scenario.equals("emergency") ? 19 : 35, f.data.needsOf(f.camp, selected.recipient).satiety());
			assertTrue(f.data.simulationOf(f.camp).isEmpty(), "No trust or debt state is created");
		}
	}

	private static SettlementFoodSharing.Ticket select(SettlementFoodSharingTest.Fixture f, List<Candidate> candidates, boolean barrier) {
		SettlementMaterialScouting.Probe terrain = new SettlementMaterialScouting.Probe() {
			public boolean inBounds(BlockPos p) { return true; }
			public boolean loaded(BlockPos p) { return true; }
			public boolean ticking(BlockPos p) { return true; }
			public boolean blocked(BlockPos p) { return false; }
			public BlockState state(BlockPos p) {
				return (p.getY() < 64 || barrier && p.getX() == 2 ? Blocks.STONE : Blocks.AIR).defaultBlockState();
			}
		};
		for (Candidate candidate : candidates) {
			var ticket = SettlementFoodSharing.prepare(f.data, f.camp, f.recipient, f.other, candidate.id(), candidate.bag(), () -> true);
			if (ticket == null) continue;
			if (!SettlementFoodDeliveryRoute.find(f.camp.center(), candidate.position(), terrain).isEmpty()) return ticket;
			SettlementFoodSharing.cancel(ticket);
		}
		return null;
	}
}
