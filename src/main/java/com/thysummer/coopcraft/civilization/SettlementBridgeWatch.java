package com.thysummer.coopcraft.civilization;

import java.util.Comparator;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.Function;
import java.util.stream.Stream;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

/** One expressly authorized bridge board per settlement; never scans for or alters other blocks. */
final class SettlementBridgeWatch {
	private static final long INTERVAL = 100;

	private SettlementBridgeWatch() { }

	record Site(BlockPos target, BlockPos bank, UUID autoJob) {
		Site {
			target = target.immutable();
			bank = bank.immutable();
		}

		boolean owns(ConstructionJob job) {
			return autoJob != null && job != null && autoJob.equals(job.jobId())
				&& SettlementBridgeRepair.isRepair(job.blueprintId());
		}

		CompoundTag save() {
			var tag = new CompoundTag();
			tag.putLong("Target", target.asLong());
			tag.putLong("Bank", bank.asLong());
			if (autoJob != null) tag.putUUID("AutoJob", autoJob);
			return tag;
		}

		static Site load(CompoundTag tag) {
			if (!tag.contains("Target", Tag.TAG_LONG) || !tag.contains("Bank", Tag.TAG_LONG)
				|| (tag.contains("AutoJob") && !tag.hasUUID("AutoJob"))) return null;
			return new Site(BlockPos.of(tag.getLong("Target")), BlockPos.of(tag.getLong("Bank")),
				tag.hasUUID("AutoJob") ? tag.getUUID("AutoJob") : null);
		}
	}

	static boolean validPosition(Settlement camp, Site site) {
		BlockPos target = site.target(), bank = site.bank();
		long dx = Math.abs((long) target.getX() - bank.getX());
		long dz = Math.abs((long) target.getZ() - bank.getZ());
		return bank.getY() == (long) target.getY() + 1 && (dx == 3 && dz == 0 || dx == 0 && dz == 3)
			&& SettlementMaterialScouting.withinCamp(target, camp) && SettlementMaterialScouting.withinCamp(bank, camp);
	}

	static String register(SettlementSavedData data, Settlement camp, BlockPos target, BlockPos bank, UUID authorizer,
		ConstructionStepReadiness.Probe probe) {
		var site = new Site(target, bank, null);
		if (!data.canonicalSettlement(camp) || !validPosition(camp, site)) return "invalid_target";
		if (data.bridgeWatch(camp) != null) return "watch_exists";
		var proposal = SettlementBridgeRepair.proposed(target, bank, authorizer);
		if (proposal == null) return "invalid_target";
		var check = SettlementBridgeRepair.inspectIntact(proposal, SettlementBridgeRepair.plan(proposal.blueprintId()), probe);
		if (!check.ready()) return check.blocker();
		return data.addBridgeWatch(camp, site) ? "created" : "watch_exists";
	}

	static boolean trySchedule(SettlementSavedData data, Settlement camp, ConstructionStepReadiness.Probe probe,
		Supplier<UUID> findWorker) {
		var site = data.bridgeWatch(camp);
		if (site == null || data.getConstructionJob(camp).isPresent() || !validPosition(camp, site)
			|| !probe.inBounds(site.target()) || !probe.ticking(site.target())
			|| probe.modificationBlocked(site.target().getX(), site.target().getZ(), site.target().getX(), site.target().getZ())
			|| !probe.state(site.target()).isAir()) return false;
		// The complete footprint, block shape, protection and occupants are checked before worker lookup.
		var shape = SettlementBridgeRepair.proposed(site.target(), site.bank(), camp.id());
		if (shape == null || !ConstructionStepReadiness.inspect(shape, SettlementBridgeRepair.plan(shape.blueprintId()), probe, true).ready())
			return false;
		UUID worker = findWorker.get();
		if (worker == null || !"created".equals(SettlementBridgeRepair.request(data, camp, site.target(), site.bank(), worker, probe)))
			return false;
		data.getConstructionJob(camp).ifPresent(job -> data.recordBridgeWatchJob(camp, site, job.jobId()));
		return true;
	}

	static void tick(ServerLevel level, SettlementSavedData data, Settlement camp) {
		if (Math.floorMod(level.getGameTime() + Math.floorMod(camp.id().getLeastSignificantBits(), INTERVAL), INTERVAL) != 0
			|| SettlementSimulationService.isSurvivalEnabled(data, camp)) return;
		var site = data.bridgeWatch(camp);
		if (site == null) return;
		if (trySchedule(data, camp, SettlementBridgeRepair.siteProbe(level, data), () -> findWorker(level, data, camp, site.bank())))
			SettlementCoordination.requestReplan(data, camp);
	}

	private static UUID findWorker(ServerLevel level, SettlementSavedData data, Settlement camp, BlockPos bank) {
		var stockpile = data.getStockpile(camp).orElse(null);
		if (stockpile == null || !level.isLoaded(stockpile) || !level.isPositionEntityTicking(stockpile)
			|| bank.getCenter().distanceToSqr(stockpile.getCenter()) > 100.0
			|| ConstructionSupply.countAvailable(SettlementStockpile.getStockpile(level, data, camp), Items.OAK_PLANKS) == 0) return null;
		var point = bank.getCenter();
		var eligible = level.getEntitiesOfClass(Villager.class, new AABB(bank).inflate(16)).stream()
			.filter(v -> v.isAlive() && !v.isRemoved() && !v.isBaby() && !v.isSleeping() && !v.isTrading() && !v.isNoAi() && !v.isPassenger())
			.filter(v -> v.distanceToSqr(point) <= 256 && data.isMember(camp, v.getUUID()) && level.isPositionEntityTicking(v.blockPosition())
				&& data.needsOf(camp, v.getUUID()).satiety() > SettlementNeeds.HUNGRY_AT)
			.filter(v -> SettlementMembershipClaims.belongsTo(SettlementMembershipClaims.resolve(level, v.getUUID()), level.dimension(), data, camp));
		return chooseWorker(eligible, Villager::getInventory,
			Comparator.comparingDouble((Villager v) -> v.distanceToSqr(point)).thenComparing(v -> v.getUUID().toString()),
			Villager::getUUID);
	}

	static <T> UUID chooseWorker(Stream<T> eligible, Function<T, Container> inventory, Comparator<T> order, Function<T, UUID> id) {
		return eligible.filter(candidate -> canCarryBoard(inventory.apply(candidate)))
			.min(order).map(id).orElse(null);
	}

	private static boolean canCarryBoard(Container bag) {
		if (ConstructionSupply.hasAny(bag)) return false;
		// A marked board cannot stack with ordinary boards; it needs its own slot in a villager's inventory.
		for (int slot = 0; slot < bag.getContainerSize(); slot++) {
			if (bag.getItem(slot).isEmpty()) return true;
		}
		return false;
	}
}
