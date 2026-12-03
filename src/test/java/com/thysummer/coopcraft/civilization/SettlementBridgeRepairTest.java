package com.thysummer.coopcraft.civilization;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Controlled world probe, real SavedData/job/item serialization and physical supply transactions. */
class SettlementBridgeRepairTest {
	private static final BlockPos BANK = new BlockPos(0, 65, 0), GAP = new BlockPos(3, 64, 0);
	private static final UUID WORKER = new UUID(103, 1), OTHER = new UUID(103, 2);
	private static final ResourceLocation DIMENSION = ResourceLocation.parse("minecraft:overworld");
	@BeforeAll static void bootstrap() { ConstructionSupplyTest.bootstrap(); }
	private static final class Terrain implements ConstructionStepReadiness.Probe, SettlementMaterialScouting.Probe {
		final Map<BlockPos, BlockState> changes = new HashMap<>();
		BlockPos unavailable, protectedCell;
		boolean occupied;
		public boolean inBounds(BlockPos p) { return Math.abs((long) p.getX()) < 100 && p.getY() > 0 && p.getY() < 128; }
		public boolean loaded(BlockPos p) { return !p.equals(unavailable); }
		public boolean ticking(BlockPos p) { return loaded(p); }
		public boolean blocked(BlockPos p) { return p.equals(protectedCell); }
		public boolean modificationBlocked(int x, int z, int maxX, int maxZ) {
			return protectedCell != null && protectedCell.getX() >= x && protectedCell.getX() <= maxX && protectedCell.getZ() >= z && protectedCell.getZ() <= maxZ;
		}
		public boolean entityObstructed(BlockPos p) { return occupied; }
		public SettlementHousing.BedCheck inspectBed(BlockPos p) { return fail("Bridge repair must not register beds"); }
		public BlockState state(BlockPos p) {
			assertTrue(inBounds(p) && loaded(p) && ticking(p), "No read before availability checks");
			if (changes.containsKey(p)) return changes.get(p);
			if (p.equals(GAP.west()) || p.equals(GAP.east())) return Blocks.OAK_PLANKS.defaultBlockState();
			if (p.getY() == 64 && p.getX() <= 1) return Blocks.STONE.defaultBlockState();
			if (p.getY() == 63 && p.getX() >= 2) return Blocks.WATER.defaultBlockState();
			return Blocks.AIR.defaultBlockState();
		}
	}
	private static final class Fixture {
		SettlementSavedData data = new SettlementSavedData();
		Settlement camp = data.getOrCreate(BANK, "Bank", 0);
		final Terrain world = new Terrain();
		final SimpleContainer store = new SimpleContainer(3), bag = new SimpleContainer(8);
		Fixture() { data.registerMember(camp, WORKER, 0); data.registerMember(camp, OTHER, 0); store.setItem(0, new ItemStack(Items.OAK_PLANKS)); }
		String request() { return SettlementBridgeRepair.request(data, camp, GAP, BANK, WORKER, world); }
		ConstructionJob job() { return data.getConstructionJob(camp).orElseThrow(); }
		ConstructionPlan plan() { return BlueprintManager.get(job().blueprintId()); }
		boolean ready() { return ConstructionStepReadiness.inspect(job(), plan(), world, true).ready(); }
		boolean pickup(UUID actor, SimpleContainer inventory) { return ConstructionSupply.pickup(store, inventory, DIMENSION, camp.id(), actor,
			job(), plan().instructions().getFirst(), this::ready); }
		void reload() {
			var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
			ItemStack carried = bag.isEmpty() ? ItemStack.EMPTY : ItemStack.parse(registries, bag.getItem(0).save(registries)).orElseThrow();
			data = SettlementSavedData.load(data.save(new CompoundTag(), registries), registries);
			camp = data.find(BANK).orElseThrow(); bag.setItem(0, carried);
		}
		boolean place(boolean succeed) {
			var job = job(); var plan = plan();
			boolean placed = ConstructionSystem.placeIfReady(job, plan, world, () -> ConstructionSupply.place(bag, DIMENSION, camp.id(), WORKER,
				job, plan.instructions().getFirst(), () -> data.getConstructionJob(camp).filter(job::equals).isPresent() && ready(), () -> {
					if (succeed) world.changes.put(GAP, Blocks.OAK_PLANKS.defaultBlockState()); return succeed;
				}));
			if (placed) data.completeConstruction(camp);
			return placed;
		}
	}

	@Test void oneAssignedWorkerCarriesLastBoardAcrossReloadAndInstallsExactlyOnce() {
		var f = new Fixture(); assertEquals("created", f.request());
		var job = f.job(); assertEquals(WORKER, job.assignedWorker());
		assertTrue(SettlementBridgeRepair.atStand(job, WORKER, ConstructionApproach.feet(BANK), true));
		assertFalse(SettlementBridgeRepair.atStand(job, OTHER, ConstructionApproach.feet(BANK), true));
		assertFalse(SettlementBridgeRepair.atStand(job, WORKER, ConstructionApproach.feet(BANK), false));
		assertFalse(SettlementBridgeRepair.atStand(job, WORKER, ConstructionApproach.feet(BANK.east()), true));
		assertEquals("unchanged", f.request()); assertEquals(job, f.job());
		assertEquals("busy", SettlementBridgeRepair.request(f.data, f.camp, GAP.east(10), BANK.east(10), OTHER, f.world));
		assertFalse(f.pickup(OTHER, new SimpleContainer(8))); assertEquals(1, f.store.countItem(Items.OAK_PLANKS));
		assertTrue(f.pickup(WORKER, f.bag)); assertTrue(f.store.isEmpty());
		assertFalse(f.pickup(WORKER, f.bag));
		f.reload(); f.reload(); assertEquals(job, f.job());
		assertEquals("unchanged", f.request()); assertFalse(f.pickup(WORKER, f.bag));
		assertTrue(ConstructionSystem.materialReady(f.job(), f.plan().instructions().getFirst(), DIMENSION, f.camp.id(), WORKER, f.bag,
			() -> { fail("Carried last board must not reread stockpile"); return null; }, () -> null));
		var carried = f.bag.getItem(0).copy(); assertFalse(f.place(false)); assertTrue(ItemStack.matches(carried, f.bag.getItem(0)));
		assertTrue(f.place(true)); assertTrue(f.bag.isEmpty()); assertTrue(f.data.getConstructionJob(f.camp).isEmpty());
		assertTrue(f.world.state(GAP).is(Blocks.OAK_PLANKS)); assertEquals("target_occupied", f.request());
		f.reload(); assertEquals("target_occupied", f.request()); assertTrue(f.store.isEmpty());
	}

	@Test void changedProtectedUnloadedOrObstructedSitePausesWithoutLosingMaterialAndCancelReturnsIt() {
		for (String scenario : List.of("target", "bridge", "protected", "unloaded", "bank", "entity")) {
			var f = new Fixture(); assertEquals("created", f.request()); assertTrue(f.pickup(WORKER, f.bag));
			switch (scenario) {
				case "target" -> f.world.changes.put(GAP, Blocks.CHEST.defaultBlockState());
				case "bridge" -> f.world.changes.put(GAP.west(), Blocks.AIR.defaultBlockState());
				case "protected" -> f.world.protectedCell = GAP;
				case "unloaded" -> f.world.unavailable = BANK.above();
				case "bank" -> f.world.changes.put(BANK.below(), Blocks.WATER.defaultBlockState());
				case "entity" -> f.world.occupied = true;
			}
			var before = Map.copyOf(f.world.changes); var carried = f.bag.getItem(0).copy();
			assertFalse(f.place(true), scenario); assertEquals(before, f.world.changes);
			assertTrue(ItemStack.matches(carried, f.bag.getItem(0))); assertTrue(f.store.isEmpty());
			f.reload(); assertFalse(f.place(true)); assertEquals(before, f.world.changes);
			f.data.cancelConstruction(f.camp);
			assertEquals(1, ConstructionSupply.returnUnused(f.bag, f.store, DIMENSION, f.camp.id(), WORKER, null, () -> true));
			assertEquals(0, ConstructionSupply.returnUnused(f.bag, f.store, DIMENSION, f.camp.id(), WORKER, null, () -> true));
			assertEquals(1, f.store.countItem(Items.OAK_PLANKS)); assertTrue(f.bag.isEmpty());
		}
	}

	@Test void damagedAssignmentCannotBecomeUnassignedConstructionAndLegacyJobsRemainCompatible() {
		var f = new Fixture(); assertEquals("created", f.request()); var tag = f.job().save();
		tag.put("AssignedWorker", StringTag.valueOf("unreadable"));
		for (int i = 0; i < 2; i++) {
			var job = ConstructionJob.load(tag); assertEquals("invalid_worker_id", job.compatibilityBlocker(f.plan()));
			assertFalse(job.permitsWorker(WORKER)); tag = job.save(); assertEquals("unreadable", tag.getString("AssignedWorker"));
		}
		tag.remove("AssignedWorker"); var missing = ConstructionJob.load(tag);
		assertEquals("bridge_invalid_job", missing.compatibilityBlocker(f.plan())); assertFalse(missing.permitsWorker(OTHER));
		var legacy = new ConstructionJob(ResourceLocation.parse("coopcraft:ordinary"), BANK, 0);
		assertTrue(legacy.permitsWorker(OTHER)); assertFalse(legacy.save().contains("AssignedWorker"));
	}

	@Test void exactBankRouteRejectsWaterProtectionAndLongSearchesWithoutCrossingGap() {
		var world = new Terrain(); BlockPos from = BANK.west(5);
		world.changes.put(from.north(), Blocks.CHEST.defaultBlockState());
		assertFalse(SettlementMaterialScouting.safe(from, world), "The stockpile occupies a shoulder cell");
		var path = SettlementFoodDeliveryRoute.findTo(from, BANK, world);
		assertEquals(from, path.getFirst()); assertEquals(BANK, path.getLast());
		assertTrue(SettlementFoodDeliveryRoute.validTo(path, from, BANK, world));
		assertTrue(path.stream().allMatch(p -> p.getX() <= 0));
		world.unavailable = from.above(); assertFalse(SettlementFoodDeliveryRoute.validTo(path, from, BANK, world));
		world.unavailable = null;
		world.changes.put(from.above(), Blocks.STONE.defaultBlockState());
		assertFalse(SettlementFoodDeliveryRoute.validTo(path, from, BANK, world));
		world.changes.remove(from.above());
		world.protectedCell = BANK.west(2); assertFalse(SettlementFoodDeliveryRoute.validTo(path, from, BANK, world));
		world.protectedCell = null;
		world.changes.put(BANK.west(2).below(), Blocks.WATER.defaultBlockState());
		assertFalse(SettlementFoodDeliveryRoute.validTo(path, from, BANK, world));
		assertTrue(SettlementFoodDeliveryRoute.findTo(BANK.west(9), BANK, world).isEmpty());
		assertTrue(SettlementFoodDeliveryRoute.findTo(BANK.above(), BANK, world).isEmpty());
		assertEquals(List.of(BANK), SettlementFoodDeliveryRoute.findTo(BANK, BANK, world));
	}

	@Test void bridgeWatchIsExplicitAndSurvivesReloadWithoutDuplicatingJobsOrTakingMaterials() {
		var f = new Fixture();
		assertFalse(SettlementBridgeWatch.trySchedule(f.data, f.camp, f.world, () -> WORKER));
		assertEquals("bridge_changed", SettlementBridgeWatch.register(f.data, f.camp, GAP, BANK, OTHER, f.world));
		f.world.changes.put(GAP, Blocks.OAK_PLANKS.defaultBlockState());
		f.world.protectedCell = GAP;
		assertEquals("protected_area", SettlementBridgeWatch.register(f.data, f.camp, GAP, BANK, OTHER, f.world));
		f.world.protectedCell = null;
		assertEquals("created", SettlementBridgeWatch.register(f.data, f.camp, GAP, BANK, OTHER, f.world));
		f.reload();
		assertEquals(GAP, f.data.bridgeWatch(f.camp).target());
		assertFalse(SettlementBridgeWatch.trySchedule(f.data, f.camp, f.world, () -> fail("Intact bridge")));
		f.world.changes.put(GAP, Blocks.CHEST.defaultBlockState());
		assertFalse(SettlementBridgeWatch.trySchedule(f.data, f.camp, f.world, () -> fail("Player block")));
		f.world.changes.remove(GAP);
		f.world.unavailable = BANK.above();
		assertFalse(SettlementBridgeWatch.trySchedule(f.data, f.camp, f.world, () -> fail("Unloaded bank")));
		f.world.unavailable = null;
		assertTrue(SettlementBridgeWatch.trySchedule(f.data, f.camp, f.world, () -> WORKER));
		var job = f.job();
		assertEquals(1, f.store.countItem(Items.OAK_PLANKS));
		assertTrue(f.pickup(WORKER, f.bag));
		f.reload();
		assertEquals(job, f.job());
		assertTrue(f.data.bridgeWatch(f.camp).owns(job));
		assertFalse(SettlementBridgeWatch.trySchedule(f.data, f.camp, f.world, () -> fail("Already active")));
		assertTrue(f.data.removeBridgeWatch(f.camp));
		assertTrue(f.data.getConstructionJob(f.camp).isEmpty());
		assertEquals(1, ConstructionSupply.returnUnused(f.bag, f.store, DIMENSION, f.camp.id(), WORKER, null, () -> true));
		f.reload();
		assertNull(f.data.bridgeWatch(f.camp));
		assertFalse(SettlementBridgeWatch.trySchedule(f.data, f.camp, f.world, () -> fail("Revoked")));
	}

	@Test void automaticRepairSkipsCloserWorkerWithNoSpaceForMarkedBoard() {
		var f = new Fixture();
		f.world.changes.put(GAP, Blocks.OAK_PLANKS.defaultBlockState());
		assertEquals("created", SettlementBridgeWatch.register(f.data, f.camp, GAP, BANK, WORKER, f.world));
		f.world.changes.remove(GAP);
		var near = new SimpleContainer(2);
		near.setItem(0, new ItemStack(Items.OAK_PLANKS));
		near.setItem(1, new ItemStack(Items.OAK_PLANKS));
		var farther = new SimpleContainer(2);
		farther.setItem(0, new ItemStack(Items.OAK_PLANKS));
		record Candidate(UUID id, int distance, SimpleContainer bag) {}
		var candidates = List.of(new Candidate(OTHER, 8, farther), new Candidate(WORKER, 4, near));
		assertTrue(SettlementBridgeWatch.trySchedule(f.data, f.camp, f.world, () ->
			SettlementBridgeWatch.chooseWorker(candidates.stream(), Candidate::bag,
				java.util.Comparator.comparingInt(Candidate::distance), Candidate::id)));
		assertEquals(OTHER, f.job().assignedWorker());
		assertEquals(1, f.store.countItem(Items.OAK_PLANKS));
		assertEquals(2, near.countItem(Items.OAK_PLANKS));
		assertEquals(1, farther.countItem(Items.OAK_PLANKS));
	}

	@Test void removingWatchDoesNotCancelManualRepair() {
		var f = new Fixture();
		f.world.changes.put(GAP, Blocks.OAK_PLANKS.defaultBlockState());
		assertEquals("created", SettlementBridgeWatch.register(f.data, f.camp, GAP, BANK, OTHER, f.world));
		f.world.changes.remove(GAP);
		assertEquals("created", f.request());
		var job = f.job();
		assertTrue(f.data.removeBridgeWatch(f.camp));
		assertEquals(job, f.job());
	}

	@Test void realPlayerCommandGrammarRequiresOperatorForRepairAndCancellation() throws Exception {
		var dispatcher = new CommandDispatcher<Integer>();
		dispatcher.register(SettlementCommands.commandTree(p -> p >= 2, (ctx, action, operation) -> {
			assertEquals("bridge", action);
			if (operation.equals("repair")) { assertEquals(3, IntegerArgumentType.getInteger(ctx, "x")); assertEquals(64, IntegerArgumentType.getInteger(ctx, "y")); }
			return 1;
		}));
		assertEquals(1, dispatcher.execute("coop settlement bridge", 0));
		for (String command : List.of("coop settlement bridge repair 3 64 0", "coop settlement bridge cancel",
			"coop settlement bridge watch 3 64 0", "coop settlement bridge unwatch")) {
			assertThrows(CommandSyntaxException.class, () -> dispatcher.execute(command, 0));
			assertEquals(1, dispatcher.execute(command, 2));
		}
		assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("coop settlement bridge repair ~ ~ ~", 2));
	}
}
