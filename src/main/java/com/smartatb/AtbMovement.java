package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbCore.LegitRotator;
import com.smartatb.AtbSchem.LayerPlanner;
import net.minecraft.block.BlockState;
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

  public static boolean canActFromCurrentPos(
    MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, AtbEasyPlace easyPlace
  ) {
    if (player.getBoundingBox().intersects(new Box(t.pos()))) return false;
    double r = Config.get().maxPlaceReach;
    if (player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(t.pos())) > r * r) return false;
    if (t.needsBreak()) return true;
    return easyPlace.solveVisiblePlacement(client.world, player, t.pos(), t.expected(), r).isPresent();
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
    if (dist < 0.08) {
      releaseMoveKeys(client);
      return;
    }

    BlockPos lookNode = path.get(Math.min(path.size() - 1, pathIdx + 2));
    double ldx = (lookNode.getX() + 0.5) - p.getX();
    double ldz = (lookNode.getZ() + 0.5) - p.getZ();
    if (Math.hypot(ldx, ldz) > 1.5 && !rotator.isRotating() && delay.canAct(HumanDelay.ActionType.PATH_STEP_TURN)) {
      float desiredYaw = (float) (Math.toDegrees(Math.atan2(ldz, ldx)) - 90.0);
      if (Math.abs(MathHelper.wrapDegrees(desiredYaw - p.getYaw())) > 28.0f) {
        rotator.aimAngles(p, desiredYaw, 18.0f, delay);
        delay.markActed(HumanDelay.ActionType.PATH_STEP_TURN);
      }
    }

    applyWasdVector(client, p, dx, dz);

    boolean goingUp = node.getY() > p.getBlockPos().getY();
    boolean nearEdge = !goingUp && isMovingTowardDrop(client, p, dx / dist, dz / dist);
    if (Config.get().safeWalk) {
      client.options.sneakKey.setPressed(nearEdge);
    }

    if (goingUp && dist <= 1.55 && p.isOnGround() && delay.canAct(HumanDelay.ActionType.JUMP_ACTION)) {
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

    double dx = (blockPos.getX() + 0.5) - p.getX();
    double dz = (blockPos.getZ() + 0.5) - p.getZ();
    double dist = Math.hypot(dx, dz);

    if (!rotator.isRotating() && dist > 0.4) {
      float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
      if (Math.abs(MathHelper.wrapDegrees(yaw - p.getYaw())) > 20f) {
        rotator.aimAngles(p, yaw, 20f, delay);
      }
    }
    applyWasdVector(client, p, dx, dz);

    if (dist <= 1.65 && p.isOnGround() && delay.canAct(HumanDelay.ActionType.JUMP_ACTION)) {
      p.jump();
      delay.markActed(HumanDelay.ActionType.JUMP_ACTION);
    }
  }

  private static void applyWasdVector(MinecraftClient client, ClientPlayerEntity p, double dx, double dz) {
    double rad = Math.toRadians(p.getYaw());
    double fx = -Math.sin(rad);
    double fz = Math.cos(rad);
    double rx = -fz;
    double rz = fx;

    double len = Math.hypot(dx, dz);
    double nx = dx / len;
    double nz = dz / len;

    double forwardDot = nx * fx + nz * fz;
    double rightDot = nx * rx + nz * rz;

    client.options.forwardKey.setPressed(forwardDot > 0.25);
    client.options.backKey.setPressed(forwardDot < -0.25);
    client.options.rightKey.setPressed(rightDot > 0.25);
    client.options.leftKey.setPressed(rightDot < -0.25);
  }

  private static boolean isMovingTowardDrop(MinecraftClient c, ClientPlayerEntity p, double dirX, double dirZ) {
    if (c.world == null) return false;
    double feetY = p.getY() - 0.25;
    if (isAirFloor(c, p.getX(), feetY, p.getZ())) return true;
    return isAirFloor(c, p.getX() + dirX * 0.34, feetY, p.getZ() + dirZ * 0.34);
  }

  public static boolean keepSafeWalk(MinecraftClient c) {
    if (!Config.get().safeWalk || c.player == null || c.world == null) return false;
    return isAirFloor(c, c.player.getX(), c.player.getY() - 0.25, c.player.getZ());
  }

  private static boolean isAirFloor(MinecraftClient c, double x, double y, double z) {
    BlockPos pos = BlockPos.ofFloored(x, y, z);
    return c.world.getBlockState(pos).getCollisionShape(c.world, pos).isEmpty();
  }

  public static void releaseMoveKeys(MinecraftClient c) {
    if (c == null || c.options == null) return;
    c.options.forwardKey.setPressed(false);
    c.options.backKey.setPressed(false);
    c.options.leftKey.setPressed(false);
    c.options.rightKey.setPressed(false);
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

  public static void placeHit(MinecraftClient client, ClientPlayerEntity player, BlockHitResult hit, HumanDelay delay) {
    ActionResult res = client.interactionManager.interactBlock(player, Hand.MAIN_HAND, hit);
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
