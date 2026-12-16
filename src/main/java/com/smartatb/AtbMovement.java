package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbCore.LegitRotator;
import com.smartatb.AtbSchem.LayerPlanner;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.List;

public final class AtbMovement {

  private AtbMovement() {}

  public static boolean canPlaceCloseAndLegit(
    MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, AtbEasyPlace easyPlace
  ) {
    if (!LayerPlanner.needsWaterBucketAction(client.world.getBlockState(t.pos()), t.expected())
      && player.getBoundingBox().intersects(new Box(t.pos()))) {
      return false;
    }
    boolean hasDir = AtbEasyPlace.getRequiredPlayerLookDir(t.expected()) != null;
    double allowedReach = hasDir
      ? Math.max(3.8, Config.get().maxPlaceReach)
      : Math.max(3.2, Config.get().closePlaceReach);

    if (player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(t.pos())) > allowedReach * allowedReach) {
      return false;
    }
    if (t.needsBreak()) return true;
    return easyPlace.solveLegitPlacement(client.world, player, t.pos(), t.expected(), allowedReach, true).isPresent();
  }

  public static boolean isPlayerStopped(ClientPlayerEntity player) {
    Vec3d v = player.getVelocity();
    return Math.hypot(v.x, v.z) < 0.055;
  }

  public static void followPathNode(
    MinecraftClient client, List<BlockPos> path, int pathIdx, LegitRotator rotator, HumanDelay delay
  ) {
    ClientPlayerEntity p = client.player;
    if (p == null || pathIdx < 0 || pathIdx >= path.size()) return;

    BlockPos node = path.get(pathIdx);
    double dx = (node.getX() + 0.5) - p.getX();
    double dz = (node.getZ() + 0.5) - p.getZ();
    double dist = Math.hypot(dx, dz);
    if (dist < 0.14) {
      releaseMoveKeys(client);
      return;
    }

    float desiredYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float yawDiff = Math.abs(MathHelper.wrapDegrees(desiredYaw - p.getYaw()));

    if (!rotator.isRotating() && yawDiff > 6.5f && delay.canAct(HumanDelay.ActionType.PATH_STEP_TURN)) {
      rotator.aimAngles(p, desiredYaw, 18.0f, delay);
      delay.markActed(HumanDelay.ActionType.PATH_STEP_TURN);
    }

    releaseSideKeys(client);
    boolean walkForward = yawDiff < 32.0f;
    client.options.forwardKey.setPressed(walkForward);

    int playerY = p.getBlockPos().getY();
    boolean goingUp = node.getY() > playerY;
    boolean goingDown = node.getY() < playerY;
    boolean onIce = isStandingOnIce(client, p);

    boolean nearLedge = !goingUp && !goingDown && isMovingTowardAnyLedge(client, p, dx / dist, dz / dist);
    boolean shouldSneak = nearLedge || (onIce && !goingDown && dist < 1.35);

    if (Config.get().safeWalk || onIce) {
      client.options.sneakKey.setPressed(shouldSneak);
    }

    if (goingUp && walkForward && dist <= 1.55 && p.isOnGround() && delay.canAct(HumanDelay.ActionType.JUMP_ACTION)) {
      client.options.sneakKey.setPressed(false);
      p.jump();
      delay.markActed(HumanDelay.ActionType.JUMP_ACTION);
    }
  }

  public static void climbOntoBlock(
    MinecraftClient client, BlockPos blockPos, LegitRotator rotator, HumanDelay delay
  ) {
    ClientPlayerEntity p = client.player;
    if (p == null || blockPos == null) return;
    client.options.sneakKey.setPressed(false);
    releaseSideKeys(client);

    double dx = (blockPos.getX() + 0.5) - p.getX();
    double dz = (blockPos.getZ() + 0.5) - p.getZ();
    double dist = Math.hypot(dx, dz);
    float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float yawDiff = Math.abs(MathHelper.wrapDegrees(yaw - p.getYaw()));

    if (!rotator.isRotating() && yawDiff > 8f) rotator.aimAngles(p, yaw, 20f, delay);
    client.options.forwardKey.setPressed(yawDiff < 36f);

    if (yawDiff < 36f && dist <= 1.65 && p.isOnGround() && delay.canAct(HumanDelay.ActionType.JUMP_ACTION)) {
      p.jump();
      delay.markActed(HumanDelay.ActionType.JUMP_ACTION);
    }
  }

  private static boolean isStandingOnIce(MinecraftClient c, ClientPlayerEntity p) {
    if (c.world == null) return false;
    BlockState s = c.world.getBlockState(BlockPos.ofFloored(p.getX(), p.getY() - 0.25, p.getZ()));
    return s.isOf(Blocks.ICE) || s.isOf(Blocks.PACKED_ICE) || s.isOf(Blocks.BLUE_ICE);
  }

  private static boolean isMovingTowardAnyLedge(MinecraftClient c, ClientPlayerEntity p, double dirX, double dirZ) {
    if (c.world == null) return false;
    double y1 = p.getY() - 0.25;
    if (isAirFloor(c, p.getX(), y1, p.getZ())) return true;
    double rx = -dirZ, rz = dirX;
    double ax = p.getX() + dirX * 0.34, az = p.getZ() + dirZ * 0.34;
    return isAirFloor(c, ax, y1, az)
      || isAirFloor(c, ax + rx * 0.26, y1, az + rz * 0.26)
      || isAirFloor(c, ax - rx * 0.26, y1, az - rz * 0.26);
  }

  public static boolean keepSafeWalk(MinecraftClient c) {
    if (!Config.get().safeWalk || c.player == null || c.world == null) return false;
    return isAirFloor(c, c.player.getX(), c.player.getY() - 0.25, c.player.getZ());
  }

  private static boolean isAirFloor(MinecraftClient c, double x, double y, double z) {
    BlockPos pos = BlockPos.ofFloored(x, y, z);
    return c.world.getBlockState(pos).getCollisionShape(c.world, pos).isEmpty();
  }

  private static void releaseSideKeys(MinecraftClient c) {
    if (c == null || c.options == null) return;
    c.options.backKey.setPressed(false);
    c.options.leftKey.setPressed(false);
    c.options.rightKey.setPressed(false);
  }

  public static void releaseMoveKeys(MinecraftClient c) {
    if (c == null || c.options == null) return;
    c.options.forwardKey.setPressed(false);
    releaseSideKeys(c);
  }

  public static void stopMove(MinecraftClient c, boolean releaseSneak) {
    releaseMoveKeys(c);
    if (c != null && c.options != null && releaseSneak && !keepSafeWalk(c)) {
      c.options.sneakKey.setPressed(false);
    }
  }

  public static boolean entityBlocking(MinecraftClient c, BlockPos pos) {
    Box box = new Box(pos);
    for (Entity e : c.world.getOtherEntities(null, box)) {
      if (e.isAlive() && !e.isSpectator()) return true;
    }
    return false;
  }

  public static boolean requiresSilkTouch(BlockState s) {
    String path = Registries.BLOCK.getId(s.getBlock()).getPath();
    return path.contains("ice") || path.contains("glass");
  }

  public static boolean hasSilkTouch(ItemStack stack) {
    return stack.getEnchantments().getEnchantments().stream()
      .anyMatch(e -> e.matchesKey(Enchantments.SILK_TOUCH));
  }

  public static void placeHit(MinecraftClient client, ClientPlayerEntity player, BlockHitResult hit, boolean isFluid, HumanDelay delay) {
    ActionResult res;
    AtbEasyPlace.internalPlacing = true;
    try {
      res = client.interactionManager.interactBlock(player, Hand.MAIN_HAND, hit);
      if (isFluid && !res.isAccepted()) {
        res = client.interactionManager.interactItem(client.player, Hand.MAIN_HAND);
      }
    } finally {
      AtbEasyPlace.internalPlacing = false;
    }
    if (res.isAccepted()) player.swingHand(Hand.MAIN_HAND);
    delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);
  }

  public static boolean tickBreak(MinecraftClient client, ClientPlayerEntity player, BlockPos pos, HumanDelay delay) {
    BlockState actual = client.world.getBlockState(pos);
    if (actual.isAir() || actual.isReplaceable()) {
      client.interactionManager.cancelBlockBreaking();
      delay.markActed(HumanDelay.ActionType.BREAK_WRONG_BLOCK);
      return true;
    }
    if (delay.canAct(HumanDelay.ActionType.BREAK_WRONG_BLOCK)) {
      client.interactionManager.updateBlockBreakingProgress(pos, Direction.UP);
      player.swingHand(Hand.MAIN_HAND);
    }
    return false;
  }
}
