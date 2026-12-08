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
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.*;

public final class AtbWorld {

    private AtbWorld() {}

    public static final class BuildEngine {
        private enum State { IDLE, SELECT, WALKING, SNEAK_PREP, AIMING, BREAKING, ACTING, VERIFYING }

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
        private boolean running = false;
        private LayerPlanner.Task task;
        private AtbEasyPlace.PlacementPlan plan;
        private List<BlockPos> path = List.of();
        private int pathIdx = 0;
        private long verifyStartMs = 0L, lastMoveCheckMs = 0L;
        private double lastMoveX = 0, lastMoveZ = 0;
        private String status = "Paused (Bam F10 de xay)";

        public BuildEngine(CoopSync coop) { this.coop = coop; }
        public boolean isRunning() { return running; }

        public boolean syncFromLitematicaNow(MinecraftClient client) {
            Optional<LitematicaBridge.SyncedSchematic> synced = LitematicaBridge.readActiveSchematic(client);
            if (synced.isEmpty()) return false;
            LitematicaBridge.SyncedSchematic sc = synced.get();
            planner.load(sc.displayName(), sc.worldBlocks(), coop);
            if (client.player != null) {
                client.player.sendMessage(Text.literal("§a[SmartATB] Da quet Litematica: §f"
                    + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)"), false);
            }
            return true;
        }

        public void setRunning(boolean run, MinecraftClient client) {
            if (!run) {
                this.running = false;
                if (task != null) coop.releaseBlock(task.pos());
                task = null; plan = null;
                orderRestock.abort(client);
                sellBuckets.abort(client);
                autoEat.stopEating(client);
                stopMove(client, true);
                rotator.cancel();
                state = State.IDLE;
                status = "Paused (Bam F10 de xay)";
                return;
            }
            boolean loaded = syncFromLitematicaNow(client);
            if (!loaded && !planner.isLoaded()) {
                this.running = false;
                state = State.IDLE;
                status = "Khong tim thay schem!";
                if (client.player != null) {
                    client.player.sendMessage(Text.literal("§c[SmartATB] Chua load schem nao trong Litematica (hoac .bb load)."), false);
                }
                return;
            }
            this.running = true;
            this.task = null;
            this.plan = null;
            this.state = State.SELECT;
            this.status = "Dang xay...";
        }

        public void onTick(MinecraftClient client) {
            if (client.player == null || client.world == null || client.interactionManager == null) return;
            rotator.tick(client);
            easyPlace.tickSwapBack(client, delay);

            if (autoEat.isEating() || autoEat.shouldStartEating(client.player)) {
                stopMove(client, false);
                status = "AutoEat: Thit bo chin (<=3 dui)";
                autoEat.tick(client, delay);
                return;
            }

            if (!running || !planner.isLoaded()) return;
            ClientPlayerEntity player = client.player;

            if (coop.isEnabled() && delay.canAct(HumanDelay.ActionType.COOP_SYNC_POLL)) {
                coop.broadcastMyPosition(player.getBlockPos());
                delay.markActed(HumanDelay.ActionType.COOP_SYNC_POLL);
            }

            if (sellBuckets.isActive() || (!orderRestock.isActive() && sellBuckets.shouldTrigger(player))) {
                stopMove(client, false);
                if (!sellBuckets.isActive()) sellBuckets.start();
                status = "AutoSell: >= 8 xo rong";
                sellBuckets.tick(client, delay);
                return;
            }

            if (orderRestock.isActive()) {
                stopMove(client, false);
                status = orderRestock.getStatusText();
                orderRestock.tick(client, delay);
                return;
            }

            if (delay.isInMicroPause()) {
                stopMove(client, false);
                status = "Micro-pause (Anti-Ban)";
                return;
            }

            long now = System.currentTimeMillis();

            switch (state) {
                case SELECT -> {
                    Optional<LayerPlanner.Task> next = planner.selectNext(client.world, player.getBlockPos(), player.getInventory(), coop);
                    if (next.isEmpty()) {
                        stopMove(client, true);
                        if (Config.get().autoOrderRestockEnabled) {
                            Map<Item, Integer> missing = planner.computeMissingForCurrentLayer(client.world, player.getInventory(), coop);
                            if (!missing.isEmpty() && orderRestock.startRestockForLayer(missing)) {
                                status = "Thieu " + missing.size() + " loai -> /order";
                                return;
                            }
                        }
                        status = "Hoan thanh / Cho tang Y=" + planner.getCurrentY();
                        return;
                    }

                    LayerPlanner.Task t = next.get();
                    if (entityBlocking(client, t.pos())) { planner.defer(t.pos(), 2500L); return; }
                    if (coop.isEnabled() && !coop.claimBlock(t.pos())) return;

                    task = t;
                    plan = null;
                    status = "Y=" + planner.getCurrentY() + " | " + t.expected().getBlock().getName().getString();

                    if (canActFromCurrentPos(client, player, t)) {
                        client.options.forwardKey.setPressed(false);
                        state = State.SNEAK_PREP;
                        return;
                    }

                    if (!keepSafeWalk(client)) client.options.sneakKey.setPressed(false);
                    path = pathfinder.findPath(client.world, player.getBlockPos(), t.pos(), t.expected(), coop);
                    pathIdx = 0;
                    lastMoveCheckMs = now;
                    lastMoveX = player.getX();
                    lastMoveZ = player.getZ();

                    if (path.isEmpty()) {
                        if (player.getBlockPos().getSquaredDistance(t.pos()) <= 36.0) {
                            path = List.of(t.pos());
                            state = State.WALKING;
                        } else {
                            resetTaskWithFail(t.pos());
                        }
                    } else {
                        state = State.WALKING;
                    }
                }

                case WALKING -> {
                    if (task == null) { state = State.SELECT; return; }
                    if (canActFromCurrentPos(client, player, task) || pathIdx >= path.size()) {
                        client.options.forwardKey.setPressed(false);
                        state = State.SNEAK_PREP;
                        return;
                    }

                    if (now - lastMoveCheckMs > 1400L) {
                        double moved = Math.hypot(player.getX() - lastMoveX, player.getZ() - lastMoveZ);
                        lastMoveCheckMs = now;
                        lastMoveX = player.getX();
                        lastMoveZ = player.getZ();
                        if (moved < 0.16) {
                            if (player.isOnGround() && delay.canAct(HumanDelay.ActionType.JUMP_ACTION)) {
                                player.jump();
                                delay.markActed(HumanDelay.ActionType.JUMP_ACTION);
                            } else {
                                stopMove(client, false);
                                resetTaskWithFail(task.pos());
                                return;
                            }
                        }
                    }

                    BlockPos node = path.get(pathIdx);
                    stepSmoothlyTo(client, node);
                    double distXZ = Math.hypot(player.getX() - (node.getX() + 0.5), player.getZ() - (node.getZ() + 0.5));
                    if (distXZ < 0.62 && Math.abs(player.getY() - node.getY()) <= 1.2) pathIdx++;
                }

                case SNEAK_PREP -> {
                    if (task == null) { state = State.SELECT; return; }
                    client.options.forwardKey.setPressed(false);
                    boolean wantSneak = !task.needsBreak() && Config.get().sneakBeforePlace;
                    if (wantSneak && !player.isSneaking()) {
                        if (!client.options.sneakKey.isPressed()) {
                            if (!delay.canAct(HumanDelay.ActionType.SNEAK_TOGGLE)) return;
                            client.options.sneakKey.setPressed(true);
                            delay.markActed(HumanDelay.ActionType.SNEAK_TOGGLE);
                        }
                        return;
                    }
                    state = State.AIMING;
                }

                case AIMING -> {
                    if (task == null) { state = State.SELECT; return; }
                    if (task.needsBreak()) {
                        BlockState actual = client.world.getBlockState(task.pos());
                        if (actual.isAir() || actual.isReplaceable()) { state = State.SELECT; return; }
                        if (requiresSilkTouch(actual) && !hasSilkTouch(player.getMainHandStack())) {
                            resetTaskWithFail(task.pos());
                            return;
                        }
                        if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
                        rotator.aimAt(player, Vec3d.ofCenter(task.pos()), delay);
                        state = State.BREAKING;
                        return;
                    }

                    Item need = task.expected().getBlock().asItem();
                    if (!InvHelper.ensureItemInMainHand(client, need, Config.get().buildHotbarSlot, delay)) {
                        if (!InvHelper.hasItemAnywhere(player.getInventory(), need)) {
                            coop.releaseBlock(task.pos());
                            task = null;
                            state = State.SELECT;
                        }
                        return;
                    }

                    Optional<AtbEasyPlace.PlacementPlan> solved = easyPlace.solveVisiblePlacement(
                        client.world, player, task.pos(), task.expected(), Config.get().maxPlaceReach
                    );
                    if (solved.isEmpty()) {
                        resetTaskWithFail(task.pos());
                        return;
                    }

                    plan = solved.get();
                    if (rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), Config.get().maxPlaceReach) != null) {
                        state = State.ACTING;
                        return;
                    }
                    if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
                    rotator.aimAt(player, plan.hitPoint(), delay);
                    state = State.ACTING;
                }

                case BREAKING -> {
                    if (rotator.isRotating() || task == null) return;
                    BlockState actual = client.world.getBlockState(task.pos());
                    if (actual.isAir() || actual.isReplaceable()) {
                        client.interactionManager.cancelBlockBreaking();
                        delay.markActed(HumanDelay.ActionType.BREAK_WRONG_BLOCK);
                        state = State.SELECT;
                        return;
                    }
                    if (!delay.canAct(HumanDelay.ActionType.BREAK_WRONG_BLOCK)) return;
                    client.interactionManager.updateBlockBreakingProgress(task.pos(), Direction.UP);
                    player.swingHand(Hand.MAIN_HAND);
                }

                case ACTING -> {
                    if (rotator.isRotating() || task == null || plan == null) return;
                    if (!delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return;

                    BlockHitResult hit = rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), Config.get().maxPlaceReach);
                    if (hit == null) {
                        rotator.aimAt(player, plan.hitPoint(), delay);
                        planner.defer(task.pos(), 450L);
                        coop.releaseBlock(task.pos());
                        task = null;
                        state = State.SELECT;
                        return;
                    }

                    ActionResult res = client.interactionManager.interactBlock(player, Hand.MAIN_HAND, hit);
                    if (res.isAccepted()) player.swingHand(Hand.MAIN_HAND);
                    delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);

                    if (Config.get().verifyServerBlockState) {
                        verifyStartMs = now;
                        state = State.VERIFYING;
                    } else {
                        completeCurrentTask();
                    }
                }

                case VERIFYING -> {
                    if (task == null) { state = State.SELECT; return; }
                    if (LayerPlanner.isMatch(client.world.getBlockState(task.pos()), task.expected())) {
                        completeCurrentTask();
                    } else if (now - verifyStartMs > 950L) {
                        resetTaskWithFail(task.pos());
                    }
                }

                case IDLE -> {}
            }
        }

        private void completeCurrentTask() {
            planner.clearFail(task.pos());
            coop.releaseBlock(task.pos());
            task = null;
            state = State.SELECT;
        }

        private void resetTaskWithFail(BlockPos pos) {
            planner.recordFail(pos);
            coop.releaseBlock(pos);
            task = null;
            state = State.SELECT;
        }

        private boolean canActFromCurrentPos(MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t) {
            if (player.getBoundingBox().intersects(new Box(t.pos()))) return false;
            double r = Config.get().maxPlaceReach;
            if (player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(t.pos())) > r * r) return false;
            if (t.needsBreak()) return true;
            return easyPlace.solveVisiblePlacement(client.world, player, t.pos(), t.expected(), r).isPresent();
        }

        private void stepSmoothlyTo(MinecraftClient client, BlockPos node) {
            ClientPlayerEntity p = client.player;
            if (p == null) return;
            double dx = (node.getX() + 0.5) - p.getX();
            double dz = (node.getZ() + 0.5) - p.getZ();
            float desiredYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            float yawDiff = Math.abs(MathHelper.wrapDegrees(desiredYaw - p.getYaw()));

            if (!rotator.isRotating() && yawDiff > 8.0f && delay.canAct(HumanDelay.ActionType.PATH_STEP_TURN)) {
                rotator.aimAngles(p, desiredYaw, 15.0f, delay);
                delay.markActed(HumanDelay.ActionType.PATH_STEP_TURN);
            }
            client.options.forwardKey.setPressed(yawDiff < 42.0f);
            if (Config.get().safeWalk) client.options.sneakKey.setPressed(keepSafeWalk(client));
            if (node.getY() > p.getBlockPos().getY() && p.isOnGround() && yawDiff < 35.0f
                && delay.canAct(HumanDelay.ActionType.JUMP_ACTION)) {
                p.jump();
                delay.markActed(HumanDelay.ActionType.JUMP_ACTION);
            }
        }

        private boolean keepSafeWalk(MinecraftClient c) {
            if (!Config.get().safeWalk || c.player == null || c.world == null) return false;
            BlockPos below = c.player.getBlockPos().down();
            return c.world.getBlockState(below).getCollisionShape(c.world, below).isEmpty();
        }

        private void stopMove(MinecraftClient c, boolean releaseSneak) {
            if (c == null || c.options == null) return;
            c.options.forwardKey.setPressed(false);
            if (releaseSneak && !keepSafeWalk(c)) c.options.sneakKey.setPressed(false);
        }

        private boolean entityBlocking(MinecraftClient c, BlockPos pos) {
            Box box = new Box(pos);
            for (Entity e : c.world.getOtherEntities(null, box)) {
                if (e.isAlive() && !e.isSpectator()) return true;
            }
            return false;
        }

        private boolean requiresSilkTouch(BlockState s) {
            String path = Registries.BLOCK.getId(s.getBlock()).getPath();
            return path.contains("ice") || path.contains("glass");
        }

        private boolean hasSilkTouch(ItemStack stack) {
            return stack.getEnchantments().getEnchantments().stream()
                .anyMatch(e -> e.matchesKey(Enchantments.SILK_TOUCH));
        }

        public LayerPlanner getPlanner() { return planner; }
        public AtbEasyPlace getEasyPlace() { return easyPlace; }
        public HumanDelay getDelay() { return delay; }
        public LegitRotator getRotator() { return rotator; }
        public CoopSync getCoop() { return coop; }
        public String getStatus() { return status; }
    }
                      }
                      
