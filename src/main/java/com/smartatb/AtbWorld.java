package com.smartatb;

import com.smartatb.AtbCore.*;
import com.smartatb.AtbEatCoop.AutoEat;
import com.smartatb.AtbEatCoop.CoopSync;
import com.smartatb.AtbOrderSell.AutoSellBuckets;
import com.smartatb.AtbOrderSell.OrderRestock;
import com.smartatb.AtbSchem.LayerPlanner;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.*;

public final class AtbWorld {

  private AtbWorld() {}

  public static final class BuildEngine {
    private enum State { IDLE, SELECT, WALKING, CLIMB_BLOCK, AIMING, BREAKING, ACTING, VERIFYING }

    private final HumanDelay delay = new HumanDelay();
    private final LegitRotator rotator = new LegitRotator();
    private final AtbEasyPlace easyPlace = new AtbEasyPlace();
    private final LayerPlanner planner = new LayerPlanner();
    private final AtbPathfinder pathfinder = new AtbPathfinder();
    private final OrderRestock orderRestock = new OrderRestock();
    private final AutoSellBuckets sellBuckets = new AutoSellBuckets();
    private final AutoEat autoEat = new AutoEat();
    private final CoopSync coop;

    private State state = State.IDLE;
    private boolean running = false, climbAfterPlace = false;
    private int steppedUpLayerY = Integer.MIN_VALUE;
    private BlockPos climbTargetPos = null;
    private LayerPlanner.Task task;
    private AtbEasyPlace.PlacementPlan plan;
    private List<BlockPos> path = List.of();
    private int pathIdx = 0, aimRetryCount = 0, repathCount = 0, dirSettleTicks = 0;
    private long verifyStartMs = 0L, lastMoveCheckMs = 0L, climbStartMs = 0L, aimSettleReadyMs = 0L;
    private double lastMoveX = 0, lastMoveZ = 0;
    private String status = "Paused (Bam F10 de xay)";

    public BuildEngine(CoopSync coop) { this.coop = coop; }
    public boolean isRunning() { return running; }
    public BlockPos getCurrentTargetBlock() { return task != null ? task.pos() : null; }
    public Vec3d getCurrentTargetPoint() { return plan != null ? plan.hitPoint() : (task != null ? Vec3d.ofCenter(task.pos()) : null); }

    public boolean syncFromLitematicaNow(MinecraftClient client) {
      Optional<LitematicaBridge.SyncedSchematic> synced = LitematicaBridge.readActiveSchematic(client);
      if (synced.isEmpty()) { AtbDiagnostics.warn("NO_LITEMATICA", "Khong thay schematic dang bat.", null); return false; }
      LitematicaBridge.SyncedSchematic sc = synced.get();
      planner.load(sc.displayName(), sc.worldBlocks(), coop);
      steppedUpLayerY = Integer.MIN_VALUE;
      AtbDiagnostics.info("LOAD_OK", "Da quet: " + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)", null);
      if (client.player != null) client.player.sendMessage(Text.literal("§a[SmartATB] Da quet: §f" + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)"), false);
      return true;
    }

    public void setRunning(boolean run, MinecraftClient client) {
      if (!run) {
        running = false;
        if (task != null) coop.releaseBlock(task.pos());
        task = null; plan = null; climbTargetPos = null; climbAfterPlace = false;
        orderRestock.abort(client); sellBuckets.abort(client); autoEat.stopEating(client);
        AtbMovement.stopMove(client, true); rotator.cancel();
        state = State.IDLE; status = "Paused (Bam F10 de xay)"; return;
      }
      if (!syncFromLitematicaNow(client) && !planner.isLoaded()) {
        running = false; state = State.IDLE; status = "Khong tim thay schem!";
        AtbDiagnostics.error("NO_SCHEM", "Chua load schematic trong Litematica hoac .bb load.", null);
        if (client.player != null) client.player.sendMessage(Text.literal("§c[SmartATB] Chua load schem nao."), false);
        return;
      }
      running = true; task = null; plan = null; climbTargetPos = null; climbAfterPlace = false;
      steppedUpLayerY = Integer.MIN_VALUE; AtbDiagnostics.onSessionStart();
      state = State.SELECT; status = "Dang xay...";
    }

    public void onTick(MinecraftClient client) {
      if (client.player == null || client.world == null || client.interactionManager == null) return;
      rotator.tick(client);
      easyPlace.tickSwapBack(client, delay);
      ClientPlayerEntity player = client.player;

      if (autoEat.isEating() || autoEat.shouldStartEating(player)) {
        AtbMovement.stopMove(client, false); status = "AutoEat: Thit bo chin (<=3 dui)"; autoEat.tick(client, delay); return;
      }
      if (!running || !planner.isLoaded()) return;

      if (coop.isEnabled() && delay.canAct(HumanDelay.ActionType.COOP_SYNC_POLL)) {
        coop.broadcastMyPosition(player.getBlockPos()); delay.markActed(HumanDelay.ActionType.COOP_SYNC_POLL);
      }
      if (sellBuckets.isActive() || (!orderRestock.isActive() && sellBuckets.shouldTrigger(player))) {
        AtbMovement.stopMove(client, false); if (!sellBuckets.isActive()) sellBuckets.start();
        status = "AutoSell: >= 8 xo rong"; sellBuckets.tick(client, delay); return;
      }
      if (orderRestock.isActive()) {
        AtbMovement.stopMove(client, false); status = orderRestock.getStatusText(); orderRestock.tick(client, delay); return;
      }
      if (delay.isInMicroPause()) { AtbMovement.stopMove(client, false); status = "Micro-pause (Anti-Ban)"; return; }

      AtbDiagnostics.checkAfkHealth(running, player, status, planner.getCurrentY(), getCurrentTargetBlock());
      long now = System.currentTimeMillis();
      switch (state) {
        case SELECT -> handleSelect(client, player, now);
        case CLIMB_BLOCK -> handleClimbBlock(client, player, now);
        case WALKING -> handleWalking(client, player, now);
        case AIMING -> handleAiming(client, player, now);
        case BREAKING -> { if (!rotator.isRotating() && task != null && AtbMovement.tickBreak(client, player, task.pos(), delay)) state = State.SELECT; }
        case ACTING -> handleActing(client, player, now);
        case VERIFYING -> handleVerifying(client, now);
        case IDLE -> {}
      }
    }

    private void handleSelect(MinecraftClient client, ClientPlayerEntity player, long now) {
      int layerY = planner.getCurrentY();

      if (Config.get().autoOrderRestockEnabled
        && InvHelper.countEmptySlots(player.getInventory()) > Config.get().orderMinFreeSlotsToKeep
        && planner.isNearestUnfinishedMissingMaterial(client.world, player.getBlockPos(), player.getInventory(), coop)) {
        Map<Item, Integer> missing = planner.computeMissingForCurrentLayer(client.world, player.getInventory(), coop);
        if (!missing.isEmpty() && orderRestock.startRestockForLayer(missing)) {
          AtbMovement.stopMove(client, true); status = "Lay do /order (" + missing.size() + " loai)"; return;
        }
      }

      boolean needStepUp = Config.get().cornerStepUpPerLayer
        && ((steppedUpLayerY != layerY && player.getBlockPos().getY() <= layerY) || player.getBlockPos().getY() < layerY);
      if (needStepUp) {
        if (player.getBlockPos().getY() >= layerY + 1) steppedUpLayerY = layerY;
        else {
          Optional<BlockPos> near = planner.findNearestPlacedStandBlock(client.world, player.getBlockPos(), coop);
          if (near.isPresent() && near.get().getSquaredDistance(player.getBlockPos()) <= 36.0) { startClimbingOnto(client, player, near.get(), now); return; }
          Optional<LayerPlanner.Task> st = planner.findNearestStepUpTask(client.world, player.getBlockPos(), player.getInventory(), coop);
          if (st.isPresent()) { climbAfterPlace = true; climbTargetPos = st.get().pos(); startWorkingOnTask(client, player, st.get(), now); status = "Dat 1 block len tang Y=" + layerY; return; }
          steppedUpLayerY = layerY;
        }
      }

      climbAfterPlace = false;
      Optional<LayerPlanner.Task> next = planner.selectNext(client, player, coop, easyPlace);
      if (next.isEmpty()) {
        AtbMovement.stopMove(client, true);
        Map<Item, Integer> missing = planner.computeMissingForCurrentLayer(client.world, player.getInventory(), coop);
        if (!missing.isEmpty()) {
          if (Config.get().autoOrderRestockEnabled && orderRestock.startRestockForLayer(missing)) { status = "Thieu " + missing.size() + " loai -> /order"; return; }
          AtbDiagnostics.reportMissingMaterials(missing, layerY, player.getBlockPos()); status = "Thieu vat lieu tang Y=" + layerY; return;
        }
        status = "Hoan thanh / Cho tang Y=" + planner.getCurrentY(); return;
      }
      LayerPlanner.Task t = next.get();
      if (AtbMovement.entityBlocking(client, t.pos())) { planner.defer(t.pos(), 1800L); return; }
      if (coop.isEnabled() && !coop.claimBlock(t.pos())) return;
      startWorkingOnTask(client, player, t, now);
    }

    private void startClimbingOnto(MinecraftClient client, ClientPlayerEntity player, BlockPos blockPos, long now) {
      climbTargetPos = blockPos; climbStartMs = now;
      path = pathfinder.findPathAdjacent(client.world, player.getBlockPos(), blockPos, coop);
      pathIdx = AtbMovement.skipCurrentPosIndex(path, player.getBlockPos());
      state = State.CLIMB_BLOCK; status = "Leo len block tang Y=" + planner.getCurrentY();
    }

    private void handleClimbBlock(MinecraftClient client, ClientPlayerEntity player, long now) {
      if (player.getBlockPos().getY() >= planner.getCurrentY() + 1) {
        AtbMovement.releaseMoveKeys(client); steppedUpLayerY = planner.getCurrentY(); climbTargetPos = null; state = State.SELECT; return;
      }
      if (climbTargetPos == null || now - climbStartMs > 4500L) {
        AtbMovement.releaseMoveKeys(client); steppedUpLayerY = planner.getCurrentY();
        if (climbTargetPos != null) { AtbDiagnostics.warn("LEO_LOI", "Khong leo len duoc tang Y=" + planner.getCurrentY(), climbTargetPos); planner.defer(climbTargetPos, 2500L); }
        climbTargetPos = null; state = State.SELECT; return;
      }
      double distXZ = Math.hypot(player.getX() - (climbTargetPos.getX() + 0.5), player.getZ() - (climbTargetPos.getZ() + 0.5));
      if (distXZ > 1.75 && pathIdx < path.size()) {
        AtbMovement.followPathNode(client, path, pathIdx, rotator, delay);
        if (AtbMovement.reachedNode(player, path.get(pathIdx), 0.55, 1.2)) pathIdx++;
        return;
      }
      AtbMovement.climbOntoBlock(client, climbTargetPos, rotator, delay);
    }

    private void handleWalking(MinecraftClient client, ClientPlayerEntity player, long now) {
      if (task == null) { state = State.SELECT; return; }
      Item need = LayerPlanner.getRequiredItem(task.expected(), client.world.getBlockState(task.pos()));
      if (need == Items.AIR || !InvHelper.hasItemAnywhere(player.getInventory(), need)) {
        AtbMovement.stopMove(client, true); coop.releaseBlock(task.pos()); task = null; state = State.SELECT; return;
      }
      if (AtbMovement.canPlaceCloseAndLegit(client, player, task, easyPlace)) { AtbMovement.releaseMoveKeys(client); state = State.AIMING; return; }
      if (pathIdx >= path.size()) {
        AtbMovement.releaseMoveKeys(client);
        if (AtbMovement.canPlaceCloseAndLegit(client, player, task, easyPlace)) state = State.AIMING;
        else if (player.getBlockPos().getSquaredDistance(task.pos()) > 14.0 && repathCount < 2) {
          repathCount++;
          path = pathfinder.findPathToPlace(client.world, player.getBlockPos(), task.pos(), task.expected(), planner.getCurrentY(), coop);
          pathIdx = AtbMovement.skipCurrentPosIndex(path, player.getBlockPos());
          if (path.isEmpty() || pathIdx >= path.size()) resetTaskWithFail(task.pos());
        } else { AtbDiagnostics.warn("GOC_KHUAT", "Mat tua bi che: " + blockName(task), task.pos()); resetTaskWithFail(task.pos()); }
        return;
      }
      if (now - lastMoveCheckMs > 1800L) {
        double moved = Math.hypot(player.getX() - lastMoveX, player.getZ() - lastMoveZ);
        lastMoveCheckMs = now; lastMoveX = player.getX(); lastMoveZ = player.getZ();
        if (moved < 0.22) {
          if (repathCount < 1) {
            repathCount++;
            path = pathfinder.findPathToPlace(client.world, player.getBlockPos(), task.pos(), task.expected(), planner.getCurrentY(), coop);
            pathIdx = AtbMovement.skipCurrentPosIndex(path, player.getBlockPos());
            if (!path.isEmpty() && pathIdx < path.size()) return;
          }
          AtbDiagnostics.error("KET_DI_CHUYEN", "Bi ket khi di toi " + blockName(task), task.pos());
          AtbMovement.stopMove(client, false); resetTaskWithFail(task.pos()); return;
        }
      }
      AtbMovement.followPathNode(client, path, pathIdx, rotator, delay);
      if (AtbMovement.reachedNode(player, path.get(pathIdx), 0.55, 1.2)) pathIdx++;
    }

    private void handleAiming(MinecraftClient client, ClientPlayerEntity player, long now) {
      if (task == null) { state = State.SELECT; return; }
      AtbMovement.releaseMoveKeys(client);
      if (!AtbMovement.isPlayerStopped(player)) return;

      BlockState actual = client.world.getBlockState(task.pos());
      if (task.needsBreak()) {
        if (actual.isAir() || actual.isReplaceable()) { state = State.SELECT; return; }
        if (AtbMovement.requiresSilkTouch(actual) && !AtbMovement.hasSilkTouch(player.getMainHandStack())) { AtbDiagnostics.warn("CAN_SILK", "Can Silk Touch: " + actual.getBlock().getName().getString(), task.pos()); resetTaskWithFail(task.pos()); return; }
        if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
        rotator.aimAt(player, Vec3d.ofCenter(task.pos()), delay); state = State.BREAKING; return;
      }

      Item need = LayerPlanner.getRequiredItem(task.expected(), actual);
      if (need == Items.AIR || !InvHelper.hasItemAnywhere(player.getInventory(), need)) { coop.releaseBlock(task.pos()); task = null; state = State.SELECT; return; }
      if (!player.getMainHandStack().isOf(need)) {
        if (!AtbMovement.keepSafeWalk(client)) client.options.sneakKey.setPressed(false);
        if (!InvHelper.ensureItemInMainHand(client, need, Config.get().buildHotbarSlot, delay)) return;
      }
      if (Config.get().sneakBeforePlace && !client.options.sneakKey.isPressed()) {
        if (!delay.canAct(HumanDelay.ActionType.SNEAK_TOGGLE)) return;
        client.options.sneakKey.setPressed(true); delay.markActed(HumanDelay.ActionType.SNEAK_TOGGLE); return;
      }

      double reach = (AtbEasyPlace.getRequiredPlayerLookDir(task.expected()) != null) ? Math.max(3.9, Config.get().maxPlaceReach) : Math.max(3.4, Config.get().closePlaceReach);
      Optional<AtbEasyPlace.PlacementPlan> solved = easyPlace.solveLegitPlacement(client.world, player, task.pos(), task.expected(), reach, false);
      if (solved.isEmpty()) { AtbDiagnostics.warn("KHONG_MAT_TUA", "Khong tim thay mat tua cho " + blockName(task), task.pos()); resetTaskWithFail(task.pos()); return; }
      plan = solved.get(); aimSettleReadyMs = 0L; dirSettleTicks = 0;

      if (plan.requiredLookDir() != null && !plan.naturalAnglesMatch()) {
        if (AtbEasyPlace.doNaturalAnglesMatch(player.getYaw(), player.getPitch(), plan.requiredLookDir(), plan.lookNeedsFull3D())) { dirSettleTicks = 2; state = State.ACTING; return; }
      } else if (rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), Math.max(4.3, reach)) != null) {
        aimSettleReadyMs = now + HumanDelay.sampleGaussian(45, 110, 70, 15); state = State.ACTING; return;
      }
      if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
      AtbMovement.aimForPlan(player, plan, rotator, delay);
      state = State.ACTING;
    }

    private void handleActing(MinecraftClient client, ClientPlayerEntity player, long now) {
      if (rotator.isRotating() || task == null || plan == null || !AtbMovement.isPlayerStopped(player) || !delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return;

      BlockHitResult hit;
      if (plan.requiredLookDir() != null && !plan.naturalAnglesMatch()) {
        if (!AtbEasyPlace.doNaturalAnglesMatch(player.getYaw(), player.getPitch(), plan.requiredLookDir(), plan.lookNeedsFull3D())) {
          dirSettleTicks = 0; AtbMovement.aimForPlan(player, plan, rotator, delay); return;
        }
        if (++dirSettleTicks < 2) return;
        hit = new BlockHitResult(plan.hitPoint(), plan.supportFace(), plan.supportPos(), false);
      } else {
        hit = rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), Math.max(4.3, Config.get().maxPlaceReach));
        if (hit == null) {
          if (aimRetryCount < 2) { aimRetryCount++; aimSettleReadyMs = 0L; rotator.aimAt(player, LegitRotator.facePoint(plan.supportPos(), plan.supportFace(), 0.5, 0.5), delay); return; }
          AtbDiagnostics.warn("LECH_RAYCAST", "Tam ngam bi che/lech: " + blockName(task), task.pos()); resetTaskWithFail(task.pos()); return;
        }
        if (aimSettleReadyMs == 0L) { aimSettleReadyMs = now + HumanDelay.sampleGaussian(45, 115, 72, 16); return; }
        if (now < aimSettleReadyMs) return;
      }

      AtbMovement.placeHit(client, player, hit, plan.isFluidPlace(), delay);
      if (Config.get().verifyServerBlockState) { verifyStartMs = now; state = State.VERIFYING; }
      else completeCurrentTask(client, player, now);
    }

    private void handleVerifying(MinecraftClient client, long now) {
      if (task == null) { state = State.SELECT; return; }
      if (LayerPlanner.isMatch(client.world.getBlockState(task.pos()), task.expected())) completeCurrentTask(client, client.player, now);
      else if (now - verifyStartMs > 900L) { AtbDiagnostics.error("SERVER_CHAN", "Dat " + blockName(task) + " that bai/sai huong", task.pos()); resetTaskWithFail(task.pos()); }
    }

    private void startWorkingOnTask(MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, long now) {
      task = t; plan = null; aimRetryCount = 0; repathCount = 0; aimSettleReadyMs = 0L; dirSettleTicks = 0;
      status = "Y=" + planner.getCurrentY() + " | " + blockName(t);
      if (AtbMovement.canPlaceCloseAndLegit(client, player, t, easyPlace)) { AtbMovement.releaseMoveKeys(client); state = State.AIMING; return; }
      if (!AtbMovement.keepSafeWalk(client)) client.options.sneakKey.setPressed(false);
      path = pathfinder.findPathToPlace(client.world, player.getBlockPos(), t.pos(), t.expected(), planner.getCurrentY(), coop);
      pathIdx = AtbMovement.skipCurrentPosIndex(path, player.getBlockPos());
      lastMoveCheckMs = now; lastMoveX = player.getX(); lastMoveZ = player.getZ();
      if (path.isEmpty() || pathIdx >= path.size()) { AtbDiagnostics.warn("KHONG_DUONG", "Khong tim duoc duong toi " + blockName(t), t.pos()); resetTaskWithFail(t.pos()); }
      else state = State.WALKING;
    }

    private String blockName(LayerPlanner.Task t) { return t.expected().getBlock().getName().getString(); }

    private void completeCurrentTask(MinecraftClient client, ClientPlayerEntity player, long now) {
      BlockPos finished = task.pos();
      AtbDiagnostics.recordPlaced();
      planner.clearFail(finished); coop.releaseBlock(finished);
      task = null; plan = null;
      if (climbAfterPlace && finished.equals(climbTargetPos) && player != null) { climbAfterPlace = false; startClimbingOnto(client, player, finished, now); }
      else state = State.SELECT;
    }

    private void resetTaskWithFail(BlockPos pos) { planner.recordFail(pos); coop.releaseBlock(pos); task = null; plan = null; state = State.SELECT; }

    public LayerPlanner getPlanner() { return planner; }
    public AtbEasyPlace getEasyPlace() { return easyPlace; }
    public HumanDelay getDelay() { return delay; }
    public LegitRotator getRotator() { return rotator; }
    public CoopSync getCoop() { return coop; }
    public String getStatus() { return status; }
            }
}
