package com.thysummer.coopcraft.civilization;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;

/** Read-only, same-height delivery routing. Budget exhaustion is a failed route, never a partial path. */
final class SettlementFoodDeliveryRoute {
	static final int RADIUS = 8, MAX_EXPLORED = 128, MAX_STEPS = 16;
	private static final int[][] DIRECTIONS = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };
	private SettlementFoodDeliveryRoute() { }

	static List<BlockPos> find(BlockPos from, BlockPos recipient, SettlementMaterialScouting.Probe probe) {
		return find(from, recipient, probe, false);
	}

	static List<BlockPos> findTo(BlockPos from, BlockPos destination, SettlementMaterialScouting.Probe probe) {
		return find(from, destination, probe, true);
	}

	private static List<BlockPos> find(BlockPos from, BlockPos recipient, SettlementMaterialScouting.Probe probe, boolean exact) {
		if (probe == null || from == null || recipient == null || !within(recipient, from)
			|| !exact && from.equals(recipient)) return List.of();
		BlockPos start = from.immutable();
		Set<BlockPos> visited = new HashSet<>();
		Map<BlockPos, BlockPos> parents = new HashMap<>();
		ArrayDeque<Step> pending = new ArrayDeque<>();
		visited.add(start); // The start and rejected terrain both consume the exploration budget.
		if (!safe(start, probe, exact)) return List.of();
		if (arrived(start, recipient, exact)) return List.of(start);
		pending.addLast(new Step(start, 0));
		while (!pending.isEmpty()) {
			Step step = pending.removeFirst();
			if (step.depth() == MAX_STEPS) continue;
			for (int[] direction : DIRECTIONS) {
				BlockPos next = step.position().offset(direction[0], 0, direction[1]);
				if (!within(next, start) || !exact && next.equals(recipient) || visited.contains(next)) continue;
				if (visited.size() >= MAX_EXPLORED) return List.of();
				visited.add(next);
				if (!safe(next, probe, exact)) continue;
				parents.put(next, step.position());
				if (arrived(next, recipient, exact)) return reconstruct(next, parents);
				pending.addLast(new Step(next, step.depth() + 1));
			}
		}
		return List.of();
	}

	private static boolean arrived(BlockPos current, BlockPos destination, boolean exact) {
		return exact ? current.equals(destination) : adjacent(current, destination);
	}

	/** Exact bank routes must be able to leave the adjacent stockpile. Each cardinal step checks the body column. */
	private static boolean safe(BlockPos feet, SettlementMaterialScouting.Probe probe, boolean exact) {
		if (!exact) return SettlementMaterialScouting.safe(feet, probe);
		if (feet.getY() <= Integer.MIN_VALUE + 1 || feet.getY() >= Integer.MAX_VALUE - 1
			|| Math.abs((long) feet.getX()) > 29_999_980 || Math.abs((long) feet.getZ()) > 29_999_980) return false;
		for (int y = -1; y <= 1; y++) {
			BlockPos cell = feet.offset(0, y, 0);
			if (!probe.inBounds(cell) || !probe.loaded(cell) || !probe.ticking(cell) || probe.blocked(cell)) return false;
		}
		return probe.state(feet).isAir() && probe.state(feet.above()).isAir()
			&& !probe.state(feet.below()).is(Blocks.FARMLAND) && ConstructionSite.safeSupport(probe.state(feet.below()));
	}

	static boolean validTo(List<BlockPos> nodes, BlockPos from, BlockPos destination, SettlementMaterialScouting.Probe probe) {
		if (probe == null || from == null || destination == null || !within(destination, from)
			|| nodes == null || nodes.isEmpty() || nodes.size() > MAX_STEPS + 1
			|| !from.equals(nodes.getFirst()) || !destination.equals(nodes.getLast())) return false;
		Set<BlockPos> visited = new HashSet<>(); BlockPos previous = null;
		for (BlockPos node : nodes) {
			if (node == null || !within(node, from) || !visited.add(node)
				|| previous != null && !adjacent(previous, node) || !safe(node, probe, true)) return false;
			previous = node;
		}
		return true;
	}

	/** Recheck every node against current terrain before following a previously calculated route. */
	static boolean valid(List<BlockPos> nodes, BlockPos from, BlockPos recipient, SettlementMaterialScouting.Probe probe) {
		if (probe == null || !endpoints(from, recipient) || nodes == null || nodes.isEmpty()
			|| nodes.size() > MAX_STEPS + 1 || !from.equals(nodes.getFirst())
			|| nodes.getLast() == null || !adjacent(nodes.getLast(), recipient)) return false;
		Set<BlockPos> visited = new HashSet<>();
		BlockPos previous = null;
		for (BlockPos node : nodes) {
			if (node == null || !within(node, from) || node.equals(recipient) || !visited.add(node)
				|| previous != null && !adjacent(previous, node) || !SettlementMaterialScouting.safe(node, probe)) return false;
			previous = node;
		}
		return true;
	}

	private static boolean endpoints(BlockPos from, BlockPos recipient) {
		return from != null && recipient != null && !from.equals(recipient) && within(recipient, from);
	}

	private static boolean within(BlockPos position, BlockPos origin) {
		long dx = (long) position.getX() - origin.getX(), dz = (long) position.getZ() - origin.getZ();
		return position.getY() == origin.getY() && Math.abs(dx) <= RADIUS && Math.abs(dz) <= RADIUS
			&& dx * dx + dz * dz <= (long) RADIUS * RADIUS;
	}

	private static boolean adjacent(BlockPos a, BlockPos b) {
		return a.getY() == b.getY() && Math.abs((long) a.getX() - b.getX()) + Math.abs((long) a.getZ() - b.getZ()) == 1;
	}

	private static List<BlockPos> reconstruct(BlockPos end, Map<BlockPos, BlockPos> parents) {
		List<BlockPos> nodes = new ArrayList<>();
		for (BlockPos node = end; node != null; node = parents.get(node)) nodes.add(node);
		Collections.reverse(nodes);
		return List.copyOf(nodes);
	}

	private record Step(BlockPos position, int depth) { }
}
