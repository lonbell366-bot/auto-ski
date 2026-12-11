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
        private BlockPos climbTargetPos = null;
        private LayerPlanner.Task task;
        private AtbEasyPlace.PlacementPlan plan;
        private List<BlockPos> path = List.of();
        private int pathIdx = 0, aimRetryCount = 0;
        private long verifyStartMs = 0L, lastMoveCheckMs = 0L, climbStartMs = 0L;
        private double lastMoveX = 0, lastMoveZ = 0;
        private String status = "Paused (Bam F10 de xay)";

        public BuildEngine(CoopSync coop) { this.coop = coop; }
        public boolean isRunning() { return running; }
        public BlockPos getCurrentTargetBlock() { return task != null ? task.pos() : null; }
        public Vec3d getCurrentTargetPoint() { return plan != null ? plan.hitPoint() : (task != null ? Vec3d.ofCenter(task.pos()) : null); }

        public boolean syncFromLitematicaNow(MinecraftClient client) {
            Optional<LitematicaBridge.SyncedSchematic> synced = LitematicaBridge.readActiveSchematic(client);
            if (synced.isEmpty()) return false;
            LitematicaBridge.SyncedSchematic sc = synced.get();
            planner.load(sc.displayName(), sc.worldBlocks(), coop);
            if (client.player != null) {
                client.player.sendMessage(Text.literal("§a[SmartATB] Da quet Litematica: §f" + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)"), false);
            }
            return true;
        }

        public void setRunning(boolean run, MinecraftClient client) {
            if (!run) {
                running = false;
                if (task != null) coop.releaseBlock(task.pos());
                task = null; plan = null; climbTargetPos = null; climbAfterPlace = false;
                orderRestock.abort(client); sellBuckets.abort(client); autoEat.stopEating(client);
                AtbMovement.stopMove(client, true); rotator.cancel();
                state = State.IDLE; status = "Paused (Bam F10 de xay)";
                return;
            }
            if (!syncFromLitematicaNow(client) && !planner.isLoaded()) {
                running = false; state = State.IDLE; status = "Khong tim thay schem!";
                if (client.player != null) client.player.sendMessage(Text.literal("§c[SmartATB] Chua load schem nao."), false);
                return;
            }
            running = true; task = null; plan = null; climbTargetPos = null; climbAfterPlace = false;
            state = State.SELECT; status = "Dang xay...";
        }

        public void onTick(MinecraftClient client) {
            if (client.player == null || client.world == null || client.interactionManager == null) return;
            rotator.tick(client);
            easyPlace.tickSwapBack(client, delay);

            if (autoEat.isEating() || autoEat.shouldStartEating(client.player)) {
                AtbMovement.stopMove(client, false); status = "AutoEat: Thit bo chin (<=3 dui)";
                autoEat.tick(client, delay); return;
            }
            if (!running || !planner.isLoaded()) return;
            ClientPlayerEntity player = client.player;

            if (coop.isEnabled() && delay.canAct(HumanDelay.ActionType.COOP_SYNC_POLL)) {
                coop.broadcastMyPosition(player.getBlockPos());
                delay.markActed(HumanDelay.ActionType.COOP_SYNC_POLL);
            }
            if (sellBuckets.isActive() || (!orderRestock.isActive() && sellBuckets.shouldTrigger(player))) {
                AtbMovement.stopMove(client, false); if (!sellBuckets.isActive()) sellBuckets.start();
                status = "AutoSell: >= 8 xo rong"; sellBuckets.tick(client, delay); return;
            }
            if (orderRestock.isActive()) {
                AtbMovement.stopMove(client, false); status = orderRestock.getStatusText();
                orderRestock.tick(client, delay); return;
            }
            if (delay.isInMicroPause()) { AtbMovement.stopMove(client, false); status = "Micro-pause (Anti-Ban)"; return; }

            long now = System.currentTimeMillis();
            switch (state) {
                case SELECT -> handleSelect(client, player, now);
                case CLIMB_BLOCK -> handleClimbBlock(client, player, now);
                case WALKING -> handleWalking(client, player, now);
                case AIMING -> handleAiming(client, player);
                case BREAKING -> {
                    if (!rotator.isRotating() && task != null && AtbMovement.tickBreak(client, player, task.pos(), delay)) state = State.SELECT;
                }
                case ACTING -> handleActing(client, player, now);
                case VERIFYING -> handleVerifying(client, now);
                case IDLE -> {}
            }
        }

        private void handleSelect(MinecraftClient client, ClientPlayerEntity player, long now) {
            int layerY = planner.getCurrentY();
            if (Config.get().cornerStepUpPerLayer && player.getBlockPos().getY() <= layerY) {
                Optional<BlockPos> placedNear = planner.findNearestPlacedStandBlock(client.world, player.getBlockPos(), coop);
                if (placedNear.isPresent() && placedNear.get().getSquaredDistance(player.getBlockPos()) <= 36.0) {
                    startClimbingOnto(client, player, placedNear.get(), now);
                    return;
                }
                Optional<LayerPlanner.Task> stepTask = planner.findNearestStepUpTask(client.world, player.getBlockPos(), player.getInventory(), coop);
                if (stepTask.isPresent()) {
                    climbAfterPlace = true; climbTargetPos = stepTask.get().pos();
                    startWorkingOnTask(client, player, stepTask.get(), now);
                    status = "Dat 1 block len tang Y=" + layerY;
                    return;
                }
            }

            climbAfterPlace = false;
            Optional<LayerPlanner.Task> next = planner.selectNext(client.world, player.getBlockPos(), player.getInventory(), coop);
            if (next.isEmpty()) {
                AtbMovement.stopMove(client, true);
                if (Config.get().autoOrderRestockEnabled) {
                    Map<Item, Integer> missing = planner.computeMissingForCurrentLayer(client.world, player.getInventory(), coop);
                    if (!missing.isEmpty() && orderRestock.startRestockForLayer(missing)) {
                        status = "Thieu " + missing.size() + " loai -> /order"; return;
                    }
                }
                status = "Hoan thanh / Cho tang Y=" + planner.getCurrentY();
                return;
            }
            LayerPlanner.Task t = next.get();
            if (AtbMovement.entityBlocking(client, t.pos())) { planner.defer(t.pos(), 2000L); return; }
            if (coop.isEnabled() && !coop.claimBlock(t.pos())) return;
            startWorkingOnTask(client, player, t, now);
        }

        private void startClimbingOnto(MinecraftClient client, ClientPlayerEntity player, BlockPos blockPos, long now) {
            climbTargetPos = blockPos; climbStartMs = now;
            path = pathfinder.findPathAdjacent(client.world, player.getBlockPos(), blockPos, coop);
            pathIdx = 0; state = State.CLIMB_BLOCK;
            status = "Leo len block tang Y=" + planner.getCurrentY();
        }

        private void handleClimbBlock(MinecraftClient client, ClientPlayerEntity player, long now) {
            if (player.getBlockPos().getY() >= planner.getCurrentY() + 1) {
                client.options.forwardKey.setPressed(false); climbTargetPos = null; state = State.SELECT; return;
            }
            if (climbTargetPos == null || now - climbStartMs > 4500L) {
                client.options.forwardKey.setPressed(false);
                if (climbTargetPos != null) planner.defer(climbTargetPos, 3000L);
                climbTargetPos = null; state = State.SELECT; return;
            }
            double distXZ = Math.hypot(player.getX() - (climbTargetPos.getX() + 0.5), player.getZ() - (climbTargetPos.getZ() + 0.5));
            if (distXZ > 1.75 && pathIdx < path.size()) {
                BlockPos node = path.get(pathIdx);
                AtbMovement.stepSmoothlyTo(client, node, rotator, delay);
                if (Math.hypot(player.getX() - (node.getX() + 0.5), player.getZ() - (node.getZ() + 0.5)) < 0.62) pathIdx++;
                return;
            }
            AtbMovement.climbOntoBlock(client, climbTargetPos, rotator, delay);
        }

        private void handleWalking(MinecraftClient client, ClientPlayerEntity player, long now) {
            if (task == null) { state = State.SELECT; return; }
            if (AtbMovement.canActFromCurrentPos(client, player, task, easyPlace)) {
                client.options.forwardKey.setPressed(false); beginAiming(client); return;
            }
            if (pathIdx >= path.size()) {
                client.options.forwardKey.setPressed(false);
                if (AtbMovement.canActFromCurrentPos(client, player, task, easyPlace)) beginAiming(client);
                else resetTaskWithFail(task.pos());
                return;
            }
            if (now - lastMoveCheckMs > 1400L) {
                double moved = Math.hypot(player.getX() - lastMoveX, player.getZ() - lastMoveZ);
                lastMoveCheckMs = now; lastMoveX = player.getX(); lastMoveZ = player.getZ();
                if (moved < 0.16) {
                    AtbMovement.stopMove(client, false);
                    resetTaskWithFail(task.pos());
                    return;
                }
            }
            BlockPos node = path.get(pathIdx);
            AtbMovement.stepSmoothlyTo(client, node, rotator, delay);
            double distXZ = Math.hypot(player.getX() - (node.getX() + 0.5), player.getZ() - (node.getZ() + 0.5));
            if (distXZ < 0.58 && Math.abs(player.getY() - node.getY()) <= 1.1) pathIdx++;
        }

        private void handleAiming(MinecraftClient client, ClientPlayerEntity player) {
            if (task == null) { state = State.SELECT; return; }
            client.options.forwardKey.setPressed(false);
            if (!task.needsBreak() && Config.get().sneakBeforePlace && !client.options.sneakKey.isPressed()) {
                if (!delay.canAct(HumanDelay.ActionType.SNEAK_TOGGLE)) return;
                client.options.sneakKey.setPressed(true); delay.markActed(HumanDelay.ActionType.SNEAK_TOGGLE); return;
            }
            if (task.needsBreak()) {
                BlockState actual = client.world.getBlockState(task.pos());
                if (actual.isAir() || actual.isReplaceable()) { state = State.SELECT; return; }
                if (AtbMovement.requiresSilkTouch(actual) && !AtbMovement.hasSilkTouch(player.getMainHandStack())) { resetTaskWithFail(task.pos()); return; }
                if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
                rotator.aimAt(player, Vec3d.ofCenter(task.pos()), delay); state = State.BREAKING; return;
            }
            Item need = task.expected().getBlock().asItem();
            if (!InvHelper.ensureItemInMainHand(client, need, Config.get().buildHotbarSlot, delay)) {
                if (!InvHelper.hasItemAnywhere(player.getInventory(), need)) { coop.releaseBlock(task.pos()); task = null; state = State.SELECT; }
                return;
            }
            Optional<AtbEasyPlace.PlacementPlan> solved = easyPlace.solveVisiblePlacement(client.world, player, task.pos(), task.expected(), Config.get().maxPlaceReach);
            if (solved.isEmpty()) { resetTaskWithFail(task.pos()); return; }
            plan = solved.get();

            if (plan.requiredLookDir() != null) {
                if (AtbEasyPlace.doAnglesMatchDirection(player.getYaw(), player.getPitch(), plan.requiredLookDir(), plan.lookNeedsFull3D())) {
                    state = State.ACTING; return;
                }
                if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
                float[] ang = AtbEasyPlace.computeTargetAngles(plan.requiredLookDir(), plan.lookNeedsFull3D(), player.getYaw());
                rotator.aimAngles(player, ang[0], ang[1], delay);
                state = State.ACTING;
                return;
            }

            if (rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), Config.get().maxPlaceReach) != null) { state = State.ACTING; return; }
            if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
            rotator.aimAt(player, plan.hitPoint(), delay); state = State.ACTING;
        }

        private void handleActing(MinecraftClient client, ClientPlayerEntity player, long now) {
            if (rotator.isRotating() || task == null || plan == null || !delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return;

            BlockHitResult hit;
            if (plan.requiredLookDir() != null) {
                if (!AtbEasyPlace.doAnglesMatchDirection(player.getYaw(), player.getPitch(), plan.requiredLookDir(), plan.lookNeedsFull3D())) {
                    float[] ang = AtbEasyPlace.computeTargetAngles(plan.requiredLookDir(), plan.lookNeedsFull3D(), player.getYaw());
                    rotator.aimAngles(player, ang[0], ang[1], delay);
                    return;
                }
                hit = new BlockHitResult(plan.hitPoint(), plan.supportFace(), plan.supportPos(), false);
            } else {
                hit = rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), Config.get().maxPlaceReach);
                if (hit == null) {
                    if (aimRetryCount < 2) {
                        aimRetryCount++;
                        rotator.aimAt(player, LegitRotator.facePoint(plan.supportPos(), plan.supportFace(), 0.5, 0.5), delay);
                        return;
                    }
                    resetTaskWithFail(task.pos()); return;
                }
            }

            AtbMovement.placeHit(client, player, hit, delay);
            if (Config.get().verifyServerBlockState) { verifyStartMs = now; state = State.VERIFYING; }
            else completeCurrentTask(client, player, now);
        }

        private void handleVerifying(MinecraftClient client, long now) {
            if (task == null) { state = State.SELECT; return; }
            if (LayerPlanner.isMatch(client.world.getBlockState(task.pos()), task.expected())) completeCurrentTask(client, client.player, now);
            else if (now - verifyStartMs > 850L) resetTaskWithFail(task.pos());
        }

        private void startWorkingOnTask(MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, long now) {
            task = t; plan = null; aimRetryCount = 0;
            status = "Y=" + planner.getCurrentY() + " | " + t.expected().getBlock().getName().getString();
            if (AtbMovement.canActFromCurrentPos(client, player, t, easyPlace)) {
                client.options.forwardKey.setPressed(false); beginAiming(client); return;
            }
            if (!AtbMovement.keepSafeWalk(client)) client.options.sneakKey.setPressed(false);
            path = pathfinder.findPathToPlace(client.world, player.getBlockPos(), t.pos(), t.expected(), planner.getCurrentY(), coop);
            pathIdx = 0; lastMoveCheckMs = now; lastMoveX = player.getX(); lastMoveZ = player.getZ();
            if (path.isEmpty()) {
                resetTaskWithFail(t.pos());
            } else {
                state = State.WALKING;
            }
        }

        private void beginAiming(MinecraftClient client) {
            if (task != null && !task.needsBreak() && Config.get().sneakBeforePlace) client.options.sneakKey.setPressed(true);
            state = State.AIMING;
        }

        private void completeCurrentTask(MinecraftClient client, ClientPlayerEntity player, long now) {
            BlockPos finished = task.pos();
            planner.clearFail(finished); coop.releaseBlock(finished);
            task = null; plan = null;
            if (climbAfterPlace && finished.equals(climbTargetPos) && player != null) {
                climbAfterPlace = false; startClimbingOnto(client, player, finished, now);
            } else state = State.SELECT;
        }

        private void resetTaskWithFail(BlockPos pos) {
            planner.recordFail(pos); coop.releaseBlock(pos); task = null; plan = null; state = State.SELECT;
        }

        public LayerPlanner getPlanner() { return planner; }
        public AtbEasyPlace getEasyPlace() { return easyPlace; }
        public HumanDelay getDelay() { return delay; }
        public LegitRotator getRotator() { return rotator; }
        public CoopSync getCoop() { return coop; }
        public String getStatus() { return status; }
    }
}
