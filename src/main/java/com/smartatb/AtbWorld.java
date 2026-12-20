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
    private enum State { IDLE, SELECT, WALKING, CLIMB_BLOCK, EDGE_PEEK, AIMING, BREAKING, ACTING, VERIFYING }

    private final HumanDelay delay = new HumanDelay();
    private final LegitRotator rotator = new LegitRotator();
    private final AtbEasyPlace easyPlace = new AtbEasyPlace();
    private final LayerPlanner planner = new LayerPlanner();
    private final AtbPathfinder pathfinder = new AtbPathfinder();
    private final OrderRestock orderRestock = new OrderRestock();
    private final AutoSellBuckets sellBuckets = new AutoSellBuckets();
    private final AutoEat autoEat = new AutoEat();
    private final AtbInvPull invPull = new AtbInvPull();
    private final CoopSync coop;

    private State state = State.IDLE;
    private boolean running = false, climbAfterPlace = false;
    private BlockPos climbTargetPos = null;
    private LayerPlanner.Task task;
    private AtbEasyPlace.PlacementPlan plan;
    private List<BlockPos> path = List.of();
    private int pathIdx = 0, aimRetry = 0, repath = 0, postRotTicks = 0, crouchTicks = 0;
    private long verifyMs = 0L, moveChkMs = 0L, climbMs = 0L, climbRetryMs = 0L, peekMs = 0L;
    private double lastX = 0, lastZ = 0;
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
      climbRetryMs = 0L;
      AtbDiagnostics.info("LOAD_OK", "Da quet: " + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)", null);
      if (client.player != null) client.player.sendMessage(Text.literal("§a[SmartATB] Da quet: §f" + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)"), false);
      return true;
    }

    public void setRunning(boolean run, MinecraftClient client) {
      if (!run) {
        running = false;
        if (task != null) coop.releaseBlock(task.pos());
        task = null; plan = null; climbTargetPos = null; climbAfterPlace = false;
        invPull.abort(client); orderRestock.abort(client); sellBuckets.abort(client); autoEat.stopEating(client);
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
      climbRetryMs = 0L; AtbDiagnostics.onSessionStart();
      state = State.SELECT; status = "Dang xay...";
    }

    public void onTick(MinecraftClient client) {
      if (client.player == null || client.world == null || client.interactionManager == null) return;
      rotator.tick(client);
      easyPlace.tickSwapBack(client, delay);
      ClientPlayerEntity p = client.player;

      if (invPull.isActive()) { AtbMovement.stopMove(client, false); rotator.cancel(); status = invPull.getStatusText(); invPull.tick(client, delay); return; }
      if (autoEat.isEating() || autoEat.shouldStartEating(p)) {
        AtbMovement.stopMove(client, false);
        if (!autoEat.isEating() && invPull.startIfNeeded(p, Items.COOKED_BEEF, Config.get().foodHotbarSlot)) { status = invPull.getStatusText(); return; }
        status = "AutoEat: Thit bo chin (<=3 dui)"; autoEat.tick(client, delay); return;
      }
      if (!running || !planner.isLoaded()) return;

      if (coop.isEnabled() && delay.canAct(HumanDelay.ActionType.COOP_SYNC_POLL)) { coop.broadcastMyPosition(p.getBlockPos()); delay.markActed(HumanDelay.ActionType.COOP_SYNC_POLL); }
      if (sellBuckets.isActive() || (!orderRestock.isActive() && sellBuckets.shouldTrigger(p))) { AtbMovement.stopMove(client, false); if (!sellBuckets.isActive()) sellBuckets.start(); status = "AutoSell: >= 8 xo rong"; sellBuckets.tick(client, delay); return; }
      if (orderRestock.isActive()) { AtbMovement.stopMove(client, false); status = orderRestock.getStatusText(); orderRestock.tick(client, delay); return; }
      if (delay.isInMicroPause()) { AtbMovement.stopMove(client, false); status = "Micro-pause (Anti-Ban)"; return; }

      AtbDiagnostics.checkAfkHealth(running, p, status, planner.getCurrentY(), getCurrentTargetBlock());
      long now = System.currentTimeMillis();
      switch (state) {
        case SELECT -> handleSelect(client, p, now);
        case CLIMB_BLOCK -> handleClimbBlock(client, p, now);
        case WALKING -> handleWalking(client, p, now);
        case EDGE_PEEK -> handleEdgePeek(client, p, now);
        case AIMING -> handleAiming(client, p, now);
        case BREAKING -> { if (!rotator.isRotating() && task != null && AtbMovement.tickBreak(client, p, task.pos(), delay)) state = State.SELECT; }
        case ACTING -> handleActing(client, p, now);
        case VERIFYING -> handleVerifying(client, now);
        case IDLE -> {}
      }
    }

    private void handleSelect(MinecraftClient client, ClientPlayerEntity p, long now) {
      int layerY = planner.getCurrentY();

      if (Config.get().autoOrderRestockEnabled
        && InvHelper.countEmptySlots(p.getInventory()) > Config.get().orderMinFreeSlotsToKeep
        && planner.isNearestUnfinishedMissingMaterial(client.world, p.getBlockPos(), p.getInventory(), coop)) {
        Map<Item, Integer> missing = planner.computeMissingForCurrentLayer(client.world, p.getInventory(), coop);
        if (!missing.isEmpty() && orderRestock.startRestockForLayer(missing)) { AtbMovement.stopMove(client, true); status = "Lay do /order (" + missing.size() + " loai)"; return; }
      }

      if (Config.get().cornerStepUpPerLayer && p.getBlockPos().getY() <= layerY && now >= climbRetryMs) {
        Optional<BlockPos> near = planner.findNearestPlacedStandBlock(client.world, p.getBlockPos(), coop);
        if (near.isPresent() && near.get().getSquaredDistance(p.getBlockPos()) <= 144.0) { startClimb(client, p, near.get(), now); return; }
        Optional<LayerPlanner.Task> st = planner.findNearestStepUpTask(client.world, p.getBlockPos(), p.getInventory(), coop);
        if (st.isPresent()) { climbAfterPlace = true; climbTargetPos = st.get().pos(); startTask(client, p, st.get(), now); status = "Dat 1 block & leo len Y=" + (layerY + 1); return; }
      }

      climbAfterPlace = false;
      Optional<LayerPlanner.Task> next = planner.selectNext(client, p, coop, easyPlace);
      if (next.isEmpty()) {
        AtbMovement.stopMove(client, true);
        Map<Item, Integer> missing = planner.computeMissingForCurrentLayer(client.world, p.getInventory(), coop);
        if (!missing.isEmpty()) {
          if (Config.get().autoOrderRestockEnabled && orderRestock.startRestockForLayer(missing)) { status = "Thieu " + missing.size() + " loai -> /order"; return; }
          AtbDiagnostics.reportMissingMaterials(missing, layerY, p.getBlockPos()); status = "Thieu vat lieu tang Y=" + layerY; return;
        }
        status = "Hoan thanh / Cho tang Y=" + layerY; return;
      }
      LayerPlanner.Task t = next.get();
      if (AtbMovement.entityBlocking(client, t.pos())) { planner.defer(t.pos(), 1800L); return; }
      if (coop.isEnabled() && !coop.claimBlock(t.pos())) return;
      startTask(client, p, t, now);
    }

    private void startClimb(MinecraftClient client, ClientPlayerEntity p, BlockPos pos, long now) {
      rotator.cancel(); climbTargetPos = pos; climbMs = now;
      path = pathfinder.findPathToTopOf(client.world, p.getBlockPos(), pos, coop);
      pathIdx = AtbMovement.skipCurrentPosIndex(path, p.getBlockPos());
      state = State.CLIMB_BLOCK; status = "Leo len mat tang Y=" + (planner.getCurrentY() + 1);
    }

    private void handleClimbBlock(MinecraftClient client, ClientPlayerEntity p, long now) {
      if (p.getBlockPos().getY() >= planner.getCurrentY() + 1) { AtbMovement.releaseMoveKeys(client); climbTargetPos = null; state = State.SELECT; return; }
      if (climbTargetPos == null || now - climbMs > 4500L) {
        AtbMovement.releaseMoveKeys(client); climbRetryMs = now + 2500L;
        if (climbTargetPos != null) { AtbDiagnostics.warn("LEO_LOI", "Khong leo len duoc tang Y=" + planner.getCurrentY(), climbTargetPos); planner.defer(climbTargetPos, 2500L); }
        climbTargetPos = null; state = State.SELECT; return;
      }
      if (pathIdx < path.size()) {
        AtbMovement.followPathNode(client, path, pathIdx, rotator, delay);
        if (AtbMovement.reachedNode(p, path.get(pathIdx), 0.50, 0.9)) pathIdx++;
        return;
      }
      AtbMovement.climbOntoBlock(client, climbTargetPos, rotator, delay);
    }

    private void handleWalking(MinecraftClient client, ClientPlayerEntity p, long now) {
      if (task == null) { state = State.SELECT; return; }
      Item need = LayerPlanner.getRequiredItem(task.expected(), client.world.getBlockState(task.pos()));
      if (need == Items.AIR || !InvHelper.hasItemAnywhere(p.getInventory(), need)) { AtbMovement.stopMove(client, true); coop.releaseBlock(task.pos()); task = null; state = State.SELECT; return; }
      if (AtbMovement.canPlaceCloseAndLegit(client, p, task, easyPlace)) { AtbMovement.releaseMoveKeys(client); enterAim(); return; }
      if (pathIdx >= path.size()) {
        AtbMovement.releaseMoveKeys(client);
        if (AtbMovement.canPlaceCloseAndLegit(client, p, task, easyPlace)) enterAim();
        else if (p.getBlockPos().getY() == task.pos().getY() + 1 && p.getBlockPos().getSquaredDistance(task.pos()) <= 4.5) { peekMs = now; state = State.EDGE_PEEK; }
        else if (p.getBlockPos().getSquaredDistance(task.pos()) > 14.0 && repath < 2) {
          repath++; path = pathfinder.findPathToPlace(client.world, p, p.getBlockPos(), task.pos(), task.expected(), planner.getCurrentY(), coop);
          pathIdx = AtbMovement.skipCurrentPosIndex(path, p.getBlockPos());
          if (path.isEmpty() || pathIdx >= path.size()) failTask(task.pos());
        } else { AtbDiagnostics.warn("GOC_KHUAT", "Mat tua bi che: " + bName(task), task.pos()); failTask(task.pos()); }
        return;
      }
      if (now - moveChkMs > 1800L) {
        double moved = Math.hypot(p.getX() - lastX, p.getZ() - lastZ);
        moveChkMs = now; lastX = p.getX(); lastZ = p.getZ();
        if (moved < 0.22) {
          if (repath < 1) {
            repath++; path = pathfinder.findPathToPlace(client.world, p, p.getBlockPos(), task.pos(), task.expected(), planner.getCurrentY(), coop);
            pathIdx = AtbMovement.skipCurrentPosIndex(path, p.getBlockPos());
            if (!path.isEmpty() && pathIdx < path.size()) return;
          }
          AtbDiagnostics.error("KET_DI_CHUYEN", "Bi ket khi di toi " + bName(task), task.pos());
          AtbMovement.stopMove(client, false); failTask(task.pos()); return;
        }
      }
      AtbMovement.followPathNode(client, path, pathIdx, rotator, delay);
      if (AtbMovement.reachedNode(p, path.get(pathIdx), 0.50, 1.0)) pathIdx++;
    }

    private void handleEdgePeek(MinecraftClient client, ClientPlayerEntity p, long now) {
      if (task == null) { state = State.SELECT; return; }
      if (AtbMovement.canPlaceCloseAndLegit(client, p, task, easyPlace)) { AtbMovement.releaseMoveKeys(client); enterAim(); return; }
      if (now - peekMs > 1100L) { AtbMovement.releaseMoveKeys(client); failTask(task.pos()); return; }
      AtbMovement.sneakEdgePeek(client, task.pos(), rotator);
    }

    private void handleAiming(MinecraftClient client, ClientPlayerEntity p, long now) {
      if (task == null) { state = State.SELECT; return; }
      AtbMovement.releaseMoveKeys(client);
      if (!AtbMovement.isPlayerStopped(p)) return;

      BlockState actual = client.world.getBlockState(task.pos());
      if (task.needsBreak()) {
        if (actual.isAir() || actual.isReplaceable()) { state = State.SELECT; return; }
        if (AtbMovement.requiresSilkTouch(actual) && !AtbMovement.hasSilkTouch(p.getMainHandStack())) { AtbDiagnostics.warn("CAN_SILK", "Can Silk Touch: " + actual.getBlock().getName().getString(), task.pos()); failTask(task.pos()); return; }
        if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
        rotator.aimAt(p, Vec3d.ofCenter(task.pos()), delay); state = State.BREAKING; return;
      }

      if (Config.get().sneakBeforePlace) {
        if (!AtbMovement.isSneakActive(client)) {
          if (!delay.canAct(HumanDelay.ActionType.SNEAK_TOGGLE)) return;
          AtbMovement.setSneak(client, true); delay.markActed(HumanDelay.ActionType.SNEAK_TOGGLE); crouchTicks = 0; return;
        }
        if (++crouchTicks < 2 || (!p.isSneaking() && crouchTicks < 5)) return;
      }

      double reach = (AtbEasyPlace.getRequiredPlayerLookDir(task.expected()) != null) ? Math.max(4.2, Config.get().maxPlaceReach) : Math.max(3.5, Config.get().closePlaceReach);
      Optional<AtbEasyPlace.PlacementPlan> solved = easyPlace.solveLegitPlacement(client.world, p, task.pos(), task.expected(), reach, false);
      if (solved.isEmpty()) {
        if (p.getBlockPos().getY() == task.pos().getY() + 1 && p.getBlockPos().getSquaredDistance(task.pos()) <= 4.5) { peekMs = now; state = State.EDGE_PEEK; return; }
        AtbDiagnostics.warn("KHONG_MAT_TUA", "Khong thay mat tua cho " + bName(task), task.pos()); failTask(task.pos()); return;
      }

      Item need = LayerPlanner.getRequiredItem(task.expected(), actual);
      if (need == Items.AIR || !InvHelper.hasItemAnywhere(p.getInventory(), need)) { coop.releaseBlock(task.pos()); task = null; state = State.SELECT; return; }
      if (!p.getMainHandStack().isOf(need)) {
        if (invPull.startIfNeeded(p, need, Config.get().buildHotbarSlot)) return;
        if (!InvHelper.ensureItemInMainHand(client, need, Config.get().buildHotbarSlot, delay)) return;
      }

      plan = solved.get(); postRotTicks = 0;
      if (plan.requiredLookDir() != null && !plan.naturalAnglesMatch()) {
        if (AtbEasyPlace.doNaturalAnglesMatch(p.getYaw(), p.getPitch(), plan.requiredLookDir(), plan.lookNeedsFull3D())) { postRotTicks = 2; state = State.ACTING; return; }
      } else if (rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), Math.max(4.4, reach)) != null) {
        postRotTicks = 1; state = State.ACTING; return;
      }
      if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
      AtbMovement.aimForPlan(p, plan, rotator, delay); state = State.ACTING;
    }

    private void handleActing(MinecraftClient client, ClientPlayerEntity p, long now) {
      if (rotator.isRotating() || task == null || plan == null || !AtbMovement.isPlayerStopped(p)) return;
      if (++postRotTicks < 2 || !delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return;

      if (plan.requiredLookDir() != null && !plan.naturalAnglesMatch()
        && !AtbEasyPlace.doNaturalAnglesMatch(p.getYaw(), p.getPitch(), plan.requiredLookDir(), plan.lookNeedsFull3D())) {
        postRotTicks = 0; AtbMovement.aimForPlan(p, plan, rotator, delay); return;
      }

      BlockHitResult hit = AtbMovement.resolveActHit(client, p, easyPlace, plan, rotator, delay, aimRetry);
      if (hit == null) {
        if (aimRetry == 0) { aimRetry++; postRotTicks = 0; return; }
        AtbDiagnostics.warn("LECH_RAYCAST", "Mat tua bi che: " + bName(task), task.pos()); failTask(task.pos()); return;
      }
      if (!AtbMovement.placeHit(client, p, hit, plan.isFluidPlace(), delay)) { AtbDiagnostics.warn("CLIENT_TU_CHOI", "Khong dat duoc: " + bName(task), task.pos()); failTask(task.pos()); return; }
      if (Config.get().verifyServerBlockState) { verifyMs = now; state = State.VERIFYING; }
      else doneTask(client, p, now);
    }

    private void handleVerifying(MinecraftClient client, long now) {
      if (task == null) { state = State.SELECT; return; }
      BlockState act = client.world.getBlockState(task.pos());
      if (LayerPlanner.isMatch(act, task.expected())) { doneTask(client, client.player, now); return; }
      if (now - verifyMs > 950L) {
        String detail = AtbMovement.describeState(act) + " != " + AtbMovement.describeState(task.expected());
        AtbDiagnostics.error("SERVER_CHAN", bName(task) + " -> " + detail, task.pos()); failTask(task.pos());
      }
    }

    private void startTask(MinecraftClient client, ClientPlayerEntity p, LayerPlanner.Task t, long now) {
      task = t; plan = null; aimRetry = 0; repath = 0; postRotTicks = 0; crouchTicks = 0;
      status = "Y=" + planner.getCurrentY() + " | " + bName(t);
      if (AtbMovement.canPlaceCloseAndLegit(client, p, t, easyPlace)) { AtbMovement.releaseMoveKeys(client); enterAim(); return; }
      rotator.cancel();
      if (!AtbMovement.keepSafeWalk(client)) AtbMovement.setSneak(client, false);
      path = pathfinder.findPathToPlace(client.world, p, p.getBlockPos(), t.pos(), t.expected(), planner.getCurrentY(), coop);
      pathIdx = AtbMovement.skipCurrentPosIndex(path, p.getBlockPos());
      moveChkMs = now; lastX = p.getX(); lastZ = p.getZ();
      if (path.isEmpty() || pathIdx >= path.size()) {
        if (p.getBlockPos().getY() == t.pos().getY() + 1 && p.getBlockPos().getSquaredDistance(t.pos()) <= 4.5) { peekMs = now; state = State.EDGE_PEEK; return; }
        AtbDiagnostics.warn("KHONG_DUONG", "Khong tim duoc duong toi " + bName(t), t.pos()); failTask(t.pos());
      } else state = State.WALKING;
    }

    private void enterAim() { crouchTicks = 0; postRotTicks = 0; state = State.AIMING; }
    private String bName(LayerPlanner.Task t) { return t.expected().getBlock().getName().getString(); }

    private void doneTask(MinecraftClient client, ClientPlayerEntity p, long now) {
      BlockPos fin = task.pos();
      AtbDiagnostics.recordPlaced(); planner.clearFail(fin); coop.releaseBlock(fin);
      task = null; plan = null;
      if (climbAfterPlace && fin.equals(climbTargetPos) && p != null) { climbAfterPlace = false; startClimb(client, p, fin, now); }
      else state = State.SELECT;
    }

    private void failTask(BlockPos pos) { planner.recordFail(pos); coop.releaseBlock(pos); task = null; plan = null; state = State.SELECT; }

    public LayerPlanner getPlanner() { return planner; }
    public AtbEasyPlace getEasyPlace() { return easyPlace; }
    public HumanDelay getDelay() { return delay; }
    public LegitRotator getRotator() { return rotator; }
    public CoopSync getCoop() { return coop; }
    public String getStatus() { return status; }
  }
}
