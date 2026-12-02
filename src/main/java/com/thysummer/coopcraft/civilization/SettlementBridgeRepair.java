package com.thysummer.coopcraft.civilization;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import com.thysummer.coopcraft.CoopCraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;

/** Explicit one-board repair, using the existing job, physical supply and placement transaction. */
final class SettlementBridgeRepair {
	private SettlementBridgeRepair() { }
	private static ResourceLocation id(Direction direction) { return CoopCraft.id("bridge_repair_" + direction.getName()); }
	static boolean isRepair(ResourceLocation id) { return direction(id) != null; }
	private static Direction direction(ResourceLocation id) {
		for (Direction direction : Direction.Plane.HORIZONTAL) if (id(direction).equals(id)) return direction;
		return null;
	}
	/** Reserved fixed plans cannot be expanded or replaced by a data pack. Origin is the bank support block. */
	static ConstructionPlan plan(ResourceLocation id) {
		Direction direction = direction(id);
		return direction == null ? null : new ConstructionPlan(id, List.of(new ConstructionInstruction(
			BlockPos.ZERO.relative(direction, 3), Blocks.OAK_PLANKS.defaultBlockState(), Items.OAK_PLANKS, true)));
	}
	static BlockPos stand(ConstructionJob job) { return job.origin().above(); }
	static ConstructionJob proposed(BlockPos gap, BlockPos standing, UUID worker) {
		if (gap == null || standing == null || worker == null || standing.getY() != (long) gap.getY() + 1) return null;
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			if ((long) gap.getX() - standing.getX() == direction.getStepX() * 3L
				&& (long) gap.getZ() - standing.getZ() == direction.getStepZ() * 3L)
				return ConstructionJob.start(plan(id(direction)), standing.below()).assignedTo(worker);
		}
		return null;
	}

	static String request(SettlementSavedData data, Settlement camp, BlockPos gap, BlockPos standing,
		UUID worker, ConstructionStepReadiness.Probe probe) {
		ConstructionJob proposal = proposed(gap, standing, worker);
		if (proposal == null || !data.isMember(camp, worker)
			|| !SettlementMaterialScouting.withinCamp(gap, camp) || !SettlementMaterialScouting.withinCamp(standing, camp)) return "invalid_target";
		ConstructionJob current = data.getConstructionJob(camp).orElse(null);
		if (current != null) return current.blueprintId().equals(proposal.blueprintId()) && current.origin().equals(proposal.origin())
			? "unchanged" : "busy";
		var result = ConstructionStepReadiness.inspect(proposal, plan(proposal.blueprintId()), probe, true);
		if (!result.ready()) return result.blocker();
		data.setConstructionJob(camp, proposal);
		return "created";
	}

	static ConstructionPairReadiness.Result inspect(ConstructionJob job, ConstructionPlan plan, ConstructionStepReadiness.Probe probe) {
		return inspectSite(job, plan, probe, false);
	}

	static ConstructionPairReadiness.Result inspectIntact(ConstructionJob job, ConstructionPlan plan, ConstructionStepReadiness.Probe probe) {
		return inspectSite(job, plan, probe, true);
	}

	private static ConstructionPairReadiness.Result inspectSite(ConstructionJob job, ConstructionPlan plan,
		ConstructionStepReadiness.Probe probe, boolean intact) {
		BlockPos gap = job.origin().offset(plan.instructions().getFirst().offset());
		if (job.assignedWorker() == null || !plan.equals(plan(job.blueprintId()))) return blocked(gap, "bridge_invalid_job");
		BlockPos standing = stand(job);
		Direction direction = direction(job.blueprintId());
		List<BlockPos> envelope = new ArrayList<>(List.of(gap, gap.below(), gap.relative(direction), gap.relative(direction.getOpposite())));
		for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) for (int y = -1; y <= 1; y++)
			envelope.add(standing.offset(x, y, z));
		// Check the whole small footprint before any state read. Never load a chunk to repair it.
		for (BlockPos p : envelope) {
			if (!probe.inBounds(p) || !probe.ticking(p)) return blocked(p, "bridge_unavailable");
			if (probe.modificationBlocked(p.getX(), p.getZ(), p.getX(), p.getZ())) return blocked(p, "protected_area");
		}
		if (intact ? !probe.state(gap).is(Blocks.OAK_PLANKS) : !probe.state(gap).isAir())
			return blocked(gap, intact ? "bridge_changed" : "target_occupied");
		if (!probe.state(gap.relative(direction)).is(Blocks.OAK_PLANKS)
			|| !probe.state(gap.relative(direction.getOpposite())).is(Blocks.OAK_PLANKS)
			|| !(probe.state(gap.below()).isAir() || probe.state(gap.below()).is(Blocks.WATER))) return blocked(gap, "bridge_changed");
		if (!SettlementMaterialScouting.safe(standing, new SettlementMaterialScouting.Probe() {
			public boolean inBounds(BlockPos p) { return probe.inBounds(p); }
			public boolean loaded(BlockPos p) { return probe.ticking(p); }
			public boolean ticking(BlockPos p) { return probe.ticking(p); }
			public boolean blocked(BlockPos p) { return probe.modificationBlocked(p.getX(), p.getZ(), p.getX(), p.getZ()); }
			public BlockState state(BlockPos p) { return probe.state(p); }
		})) return blocked(standing, "bridge_unsafe_bank");
		return new ConstructionPairReadiness.Result(gap, "ready");
	}
	private static ConstructionPairReadiness.Result blocked(BlockPos pos, String reason) {
		return new ConstructionPairReadiness.Result(pos, reason);
	}

	static ConstructionStepReadiness.Probe siteProbe(ServerLevel level, SettlementSavedData data) {
		return new ConstructionStepReadiness.Probe() {
			public boolean inBounds(BlockPos p) { return !level.isOutsideBuildHeight(p) && level.getWorldBorder().isWithinBounds(p); }
			public boolean ticking(BlockPos p) { return level.isLoaded(p) && level.isPositionEntityTicking(p); }
			public BlockState state(BlockPos p) { return level.getBlockState(p); }
			public boolean modificationBlocked(int x, int z, int maxX, int maxZ) {
				return data.isResidentModificationBlocked(x, z, maxX, maxZ)
					|| SettlementSavedData.get(level).isResidentModificationBlocked(x, z, maxX, maxZ);
			}
			public boolean entityObstructed(BlockPos p) {
				return !level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new net.minecraft.world.phys.AABB(p),
					e -> e.isAlive() && !e.isSpectator()).isEmpty();
			}
			public SettlementHousing.BedCheck inspectBed(BlockPos p) { return SettlementHousing.inspectBed(level, p); }
		};
	}

	static boolean atStand(ConstructionJob job, Villager worker) {
		return worker != null && atStand(job, worker.getUUID(), worker.position(), worker.getNavigation().isDone());
	}
	static boolean atStand(ConstructionJob job, UUID worker, net.minecraft.world.phys.Vec3 position, boolean navigationDone) {
		return job.permitsWorker(worker) && BlockPos.containing(position).equals(stand(job))
			&& position.distanceToSqr(ConstructionApproach.feet(stand(job))) <= 0.25 && navigationDone;
	}

	/** The food-delivery router already bounds search and rejects water, cliffs, doors and protected ground. */
	static final class Approach {
		private final Villager worker;
		private final ServerLevel level;
		private final SettlementSavedData data;
		private final Settlement camp;
		private final ConstructionJob job;
		private final BlockPos from;
		private final List<BlockPos> nodes;
		private final Path path;
		private final long started;
		private boolean moving;
		Approach(Villager worker, SettlementSavedData data, Settlement camp, ConstructionJob job) {
			this.worker = worker; this.level = (ServerLevel) worker.level(); this.data = data; this.camp = camp; this.job = job;
			from = worker.blockPosition().immutable(); started = level.getGameTime();
			nodes = SettlementFoodDeliveryRoute.findTo(from, stand(job), probe());
			path = nodes.isEmpty() ? null : new Path(new ArrayList<>(nodes.stream().map(p -> new Node(p.getX(), p.getY(), p.getZ())).toList()), stand(job), true);
		}
		private SettlementMaterialScouting.Probe probe() {
			return new SettlementMaterialScouting.Probe() {
				public boolean inBounds(BlockPos p) { return SettlementMaterialScouting.withinCamp(p, camp)
					&& !level.isOutsideBuildHeight(p) && level.getWorldBorder().isWithinBounds(p); }
				public boolean loaded(BlockPos p) { return level.isLoaded(p); }
				public boolean ticking(BlockPos p) { return level.isPositionEntityTicking(p); }
				public boolean blocked(BlockPos p) { return data.isResidentModificationBlocked(p); }
				public BlockState state(BlockPos p) { return level.getBlockState(p); }
			};
		}
		/** -1 pauses, 0 travels, 1 performs work only at the selected bank. No material is touched here. */
		int tick() {
			if (!data.getConstructionJob(camp).filter(job::equals).isPresent() || !job.permitsWorker(worker.getUUID())
				|| !data.isMember(camp, worker.getUUID()) || path == null || level.getGameTime() - started >= 160
				|| !nodes.contains(worker.blockPosition()) || path.getNodeCount() != nodes.size()
				|| !SettlementFoodDeliveryRoute.validTo(nodes, from, stand(job), probe())) return -1;
			for (int i = 0; i < nodes.size(); i++) if (!nodes.get(i).equals(path.getNodePos(i))) return -1;
			if (worker.blockPosition().equals(stand(job)) && worker.distanceToSqr(ConstructionApproach.feet(stand(job))) <= 0.25) {
				worker.getNavigation().stop(); return 1;
			}
			if (moving) return worker.getNavigation().getPath() == path && !worker.getNavigation().isDone() ? 0 : -1;
			moving = true;
			return worker.getNavigation().moveTo(path, data.personalityOf(camp, worker.getUUID()).movementSpeed()) ? 0 : -1;
		}
	}
}
