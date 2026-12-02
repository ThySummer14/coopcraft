package com.thysummer.coopcraft.civilization;

import java.util.Comparator;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.npc.Villager;

/** Player-selected gap and bank, one persisted worker, no direct material or world mutation. */
final class SettlementBridgeRepairCommands {
	private SettlementBridgeRepairCommands() { }
	static int execute(CommandContext<CommandSourceStack> context, String operation) throws CommandSyntaxException {
		var source = context.getSource(); var player = source.getPlayerOrException(); var level = player.serverLevel();
		if (!SettlementTeachingScene.actualPlayer(source, player, level, !operation.isEmpty())) return fail(source, "player_unavailable");
		var data = SettlementSavedData.get(level);
		var camp = SettlementCommands.nearest(data.all(), player.position()).orElse(null);
		if (camp == null) { source.sendFailure(Component.translatable("coopcraft.command.settlement.no_settlement")); return 0; }
		var current = data.getConstructionJob(camp).orElse(null);
		if (operation.isEmpty()) {
			send(source, "help");
			var watch = data.bridgeWatch(camp);
			if (watch != null) send(source, "watched", watch.target().toShortString(), watch.bank().toShortString());
			if (current != null && SettlementBridgeRepair.isRepair(current.blueprintId())) {
				var plan = BlueprintManager.get(current.blueprintId());
				var status = ConstructionStepReadiness.inspect(current, plan, SettlementBridgeRepair.siteProbe(level, data), true);
				send(source, "status", current.origin().offset(plan.instructions().getFirst().offset()).toShortString(),
					SettlementBridgeRepair.stand(current).toShortString(), String.valueOf(current.assignedWorker()),
					Component.translatable("coopcraft.interaction.blocker.construction_" + status.blocker()));
			} else send(source, current == null ? "none" : "busy");
			return 1;
		}
		if (operation.equals("unwatch")) {
			if (!data.removeBridgeWatch(camp)) return fail(source, "no_watch");
			SettlementCoordination.requestReplan(data, camp);
			send(source, "unwatched"); return 1;
		}
		if (operation.equals("cancel")) {
			if (current == null || !SettlementBridgeRepair.isRepair(current.blueprintId())) return fail(source, "none");
			var watch = data.bridgeWatch(camp);
			boolean automatic = watch != null && watch.owns(current);
			if (automatic) data.removeBridgeWatch(camp);
			else data.cancelConstruction(camp);
			SettlementCoordination.requestReplan(data, camp);
			if (automatic) send(source, "unwatched");
			send(source, "cancelled"); return 1;
		}
		if (!operation.equals("repair") && !operation.equals("watch")) return 0;
		var gap = new BlockPos(IntegerArgumentType.getInteger(context, "x"), IntegerArgumentType.getInteger(context, "y"), IntegerArgumentType.getInteger(context, "z"));
		var standing = player.blockPosition();
		if (operation.equals("watch")) {
			if (SettlementSimulationService.isSurvivalEnabled(data, camp)) return fail(source, "physical_mode");
			String result = SettlementBridgeWatch.register(data, camp, gap, standing, player.getUUID(),
				SettlementBridgeRepair.siteProbe(level, data));
			if (result.equals("watch_exists") || result.equals("invalid_target")) return fail(source, result);
			if (!result.equals("created")) {
				source.sendFailure(Component.translatable("coopcraft.interaction.blocker.construction_" + result)); return 0;
			}
			send(source, "watched", gap.toShortString(), standing.toShortString()); return 1;
		}
		if (current != null) {
			var duplicate = SettlementBridgeRepair.proposed(gap, standing, player.getUUID());
			if (duplicate != null && current.blueprintId().equals(duplicate.blueprintId()) && current.origin().equals(duplicate.origin())) {
				send(source, "unchanged"); return 1;
			}
			return fail(source, "busy");
		}
		if (SettlementSimulationService.isSurvivalEnabled(data, camp)) return fail(source, "physical_mode");
		if (SettlementStockpile.getStockpile(level, data, camp) == null) return fail(source, "stockpile");
		Villager worker = level.getEntitiesOfClass(Villager.class, player.getBoundingBox().inflate(16)).stream()
			.filter(v -> v.isAlive() && !v.isRemoved() && !v.isBaby() && !v.isSleeping() && !v.isTrading() && !v.isNoAi() && !v.isPassenger())
			.filter(v -> v.distanceToSqr(player) <= 16 * 16 && data.isMember(camp, v.getUUID()) && level.isPositionEntityTicking(v.blockPosition())
				&& data.needsOf(camp, v.getUUID()).satiety() > SettlementNeeds.HUNGRY_AT && !ConstructionSupply.hasAny(v.getInventory()))
			.filter(v -> SettlementMembershipClaims.belongsTo(SettlementMembershipClaims.resolve(level, v.getUUID()), level.dimension(), data, camp))
			.min(Comparator.comparingDouble((Villager v) -> v.distanceToSqr(player)).thenComparing(v -> v.getUUID().toString())).orElse(null);
		if (worker == null) return fail(source, "worker");
		if (!SettlementTeachingScene.actualPlayer(source, player, level, true)) return fail(source, "player_unavailable");
		String result = SettlementBridgeRepair.request(data, camp, gap, standing, worker.getUUID(), SettlementBridgeRepair.siteProbe(level, data));
		if (!result.equals("created") && !result.equals("unchanged")) {
			if (result.equals("invalid_target") || result.equals("busy")) return fail(source, result);
			source.sendFailure(Component.translatable("coopcraft.interaction.blocker.construction_" + result)); return 0;
		}
		SettlementCoordination.requestReplan(data, camp);
		send(source, "created", VillagerInteraction.nameOf(worker), gap.toShortString(), standing.toShortString()); return 1;
	}
	private static void send(CommandSourceStack source, String key, Object... args) {
		source.sendSuccess(() -> Component.translatable("coopcraft.command.settlement.bridge_" + key, args), false);
	}
	private static int fail(CommandSourceStack source, String key) {
		source.sendFailure(Component.translatable("coopcraft.command.settlement.bridge_" + key)); return 0;
	}
}
