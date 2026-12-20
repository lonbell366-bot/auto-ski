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
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Properties;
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

  private static long noSneakUntilMs = 0L;
  private static int jumpHoldTicks = 0;

  private AtbMovement() {}

  public static void setSneak(MinecraftClient c, boolean wantSneak) {
    if (c == null || c.options == null) return;
    if (c.options.getSneakToggled().getValue()) {
      if (c.options.sneakKey.isPressed() != wantSneak) c.options.sneakKey.setPressed(true);
    } else {
      c.options.sneakKey.setPressed(wantSneak);
    }
  }

  public static boolean isSneakActive(MinecraftClient c) {
    return c != null && c.options != null && c.options.sneakKey.isPressed();
  }

  public static boolean canPlaceCloseAndLegit(
    MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, AtbEasyPlace easyPlace
  ) {
    if (!LayerPlanner.needsWaterBucketAction(client.world.getBlockState(t.pos()), t.expected())
      && player.getBoundingBox().intersects(new Box(t.pos()))) {
      return false;
    }
    Direction reqLook = AtbEasyPlace.getRequiredPlayerLookDir(t.expected());
    double allowedReach = (reqLook != null)
      ? Math.max(4.2, Config.get().maxPlaceReach)
      : Math.max(3.5, Config.get().closePlaceReach);

    if (player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(t.pos())) > allowedReach * allowedReach) return false;
    if (t.needsBreak()) return true;

    boolean mustBeNatural = (reqLook != null) && !Config.get().allowSpoofFacing;
    return easyPlace.solveLegitPlacement(client.world, player, t.pos(), t.expected(), allowedReach, mustBeNatural).isPresent();
  }

  public static void syncGhostBlock(MinecraftClient client, BlockPos pos) {
    if (client == null || pos == null || client.getNetworkHandler() == null) return;
    client.getNetworkHandler().sendPacket(
      new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.UP)
    );
  }

  public static boolean isPlayerStopped(ClientPlayerEntity player) {
    Vec3d v = player.getVelocity();
    return Math.hypot(v.x, v.z) < 0.04;
  }

  public static int skipCurrentPosIndex(List<BlockPos> p, BlockPos feet) {
    return (p.size() > 1 && p.get(0).equals(feet)) ? 1 : 0;
  }

  public static boolean reachedNode(ClientPlayerEntity p, BlockPos node, double xzTol, double yTol) {
    return Math.hypot(p.getX() - (node.getX() + 0.5), p.getZ() - (node.getZ() + 0.5)) < xzTol
      && Math.abs(p.getY() - node.getY()) <= yTol;
  }

  public static void followPathNode(
    MinecraftClient client, List<BlockPos> path, int pathIdx, LegitRotator rotator, HumanDelay delay
  ) {
    ClientPlayerEntity p = client.player;
    if (p == null || pathIdx < 0 || pathIdx >= path.size()) return;
    rotator.cancel();
    client.options.sprintKey.setPressed(false);

    BlockPos node = path.get(pathIdx);
    double dx = (node.getX() + 0.5) - p.getX(), dz = (node.getZ() + 0.5) - p.getZ();
    double dist = Math.hypot(dx, dz);
    if (dist < 0.14) { releaseMoveKeys(client); return; }

    float desiredYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float yawDiff = steerYawSmoothGcd(client, p, desiredYaw, 20.0f);

    releaseSideKeys(client);
    boolean walkForward = yawDiff < 42.0f;
    client.options.forwardKey.setPressed(walkForward);

    int playerY = p.getBlockPos().getY();
    boolean goingUp = node.getY() > playerY;
    boolean goingDown = node.getY() < playerY;
    boolean onIce = isStandingOnIce(client, p);
    long now = System.currentTimeMillis();

    if (jumpHoldTicks > 0) {
      jumpHoldTicks--;
      client.options.jumpKey.setPressed(jumpHoldTicks > 0);
    } else if (walkForward && p.isOnGround() && ((goingUp && dist <= 1.18) || (p.horizontalCollision && !goingDown))) {
      setSneak(client, false);
      client.options.jumpKey.setPressed(true);
      jumpHoldTicks = 2;
      noSneakUntilMs = now + 460L;
    } else {
      client.options.jumpKey.setPressed(false);
    }

    if (!p.isOnGround() || goingUp || goingDown || now < noSneakUntilMs) {
      setSneak(client, false);
    } else {
      boolean nearLedge = Config.get().safeWalk && isMovingTowardAnyLedge(client, p, dx / dist, dz / dist);
      boolean brakeIce = onIce && dist < 1.15;
      setSneak(client, nearLedge || brakeIce);
    }
  }

  public static void climbOntoBlock(
    MinecraftClient client, BlockPos blockPos, LegitRotator rotator, HumanDelay delay
  ) {
    ClientPlayerEntity p = client.player;
    if (p == null || blockPos == null) return;
    rotator.cancel();
    client.options.sprintKey.setPressed(false);
    setSneak(client, false);
    releaseSideKeys(client);

    double dx = (blockPos.getX() + 0.5) - p.getX(), dz = (blockPos.getZ() + 0.5) - p.getZ();
    double dist = Math.hypot(dx, dz);
    float desiredYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float yawDiff = steerYawSmoothGcd(client, p, desiredYaw, 22.0f);

    boolean walkForward = yawDiff < 40.0f;
    client.options.forwardKey.setPressed(walkForward);

    if (jumpHoldTicks > 0) {
      jumpHoldTicks--;
      client.options.jumpKey.setPressed(jumpHoldTicks > 0);
    } else if (walkForward && p.isOnGround() && (dist <= 1.18 || p.horizontalCollision)) {
      client.options.jumpKey.setPressed(true);
      jumpHoldTicks = 2;
      noSneakUntilMs = System.currentTimeMillis() + 480L;
    } else {
      client.options.jumpKey.setPressed(false);
    }
  }

  public static void sneakEdgePeek(MinecraftClient client, BlockPos targetPos, LegitRotator rotator) {
    ClientPlayerEntity p = client.player;
    if (p == null) return;
    rotator.cancel();
    client.options.sprintKey.setPressed(false);
    setSneak(client, true);
    client.options.jumpKey.setPressed(false);
    releaseSideKeys(client);
    double dx = (targetPos.getX() + 0.5) - p.getX(), dz = (targetPos.getZ() + 0.5) - p.getZ();
    float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float diff = steerYawSmoothGcd(client, p, yaw, 18.0f);
    client.options.forwardKey.setPressed(diff < 35.0f);
  }

  private static float steerYawSmoothGcd(MinecraftClient client, ClientPlayerEntity p, float desiredYaw, float maxStepDeg) {
    float diff = MathHelper.wrapDegrees(desiredYaw - p.getYaw());
    if (Math.abs(diff) > 1.2f) {
      double sens = client.options.getMouseSensitivity().getValue();
      double f = sens * 0.6 + 0.2;
      double gcd = Math.max(0.01, f * f * f * 1.2);
      float step = MathHelper.clamp(diff * 0.45f, -maxStepDeg, maxStepDeg);
      if (Math.abs(step) < gcd) step = (float) (Math.signum(diff) * gcd);
      p.setYaw(p.getYaw() + (float) (Math.round(step / gcd) * gcd));
    }
    return Math.abs(MathHelper.wrapDegrees(desiredYaw - p.getYaw()));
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
      || isAirFloor(c, ax + rx * 0.24, y1, az + rz * 0.24)
      || isAirFloor(c, ax - rx * 0.24, y1, az - rz * 0.24);
  }

  public static boolean keepSafeWalk(MinecraftClient c) {
    if (!Config.get().safeWalk || c.player == null || c.world == null || !c.player.isOnGround()) return false;
    if (System.currentTimeMillis() < noSneakUntilMs) return false;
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
    c.options.jumpKey.setPressed(false);
    c.options.sprintKey.setPressed(false);
    jumpHoldTicks = 0;
    releaseSideKeys(c);
  }

  public static void stopMove(MinecraftClient c, boolean releaseSneak) {
    releaseMoveKeys(c);
    if (c != null && c.options != null && releaseSneak && !keepSafeWalk(c)) setSneak(c, false);
  }

  public static boolean entityBlocking(MinecraftClient c, BlockPos pos) {
    Box box = new Box(pos);
    for (Entity e : c.world.getOtherEntities(null, box)) if (e.isAlive() && !e.isSpectator()) return true;
    return false;
  }

  public static boolean requiresSilkTouch(BlockState s) {
    String path = Registries.BLOCK.getId(s.getBlock()).getPath();
    return path.contains("ice") || path.contains("glass");
  }

  public static boolean hasSilkTouch(ItemStack stack) {
    return stack.getEnchantments().getEnchantments().stream().anyMatch(e -> e.matchesKey(Enchantments.SILK_TOUCH));
  }

  public static void aimForPlan(ClientPlayerEntity p, AtbEasyPlace.PlacementPlan plan, LegitRotator rotator, HumanDelay delay) {
    if (Config.get().allowSpoofFacing && plan.requiredLookDir() != null && !plan.naturalAnglesMatch()) {
      float[] ang = AtbEasyPlace.computeEasyPlaceAngles(plan.requiredLookDir(), plan.lookNeedsFull3D(), p.getYaw());
      rotator.aimAngles(p, ang[0], ang[1], delay);
    } else {
      rotator.aimAt(p, plan.hitPoint(), delay);
    }
  }

  public static BlockHitResult resolveActHit(
    MinecraftClient client, ClientPlayerEntity p, AtbEasyPlace easyPlace, AtbEasyPlace.PlacementPlan plan,
    LegitRotator rotator, HumanDelay delay, int aimRetry
  ) {
    double rayReach = Math.max(4.4, Config.get().maxPlaceReach);
    if (Config.get().allowSpoofFacing && plan.requiredLookDir() != null && !plan.naturalAnglesMatch()) {
      return new BlockHitResult(plan.hitPoint(), plan.supportFace(), plan.supportPos(), false);
    }
    BlockHitResult hit = rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), rayReach);
    if (hit != null) return hit;
    if (aimRetry < 2) rotator.aimAt(p, plan.hitPoint(), delay);
    return null;
  }

  public static boolean placeHit(MinecraftClient client, ClientPlayerEntity player, BlockHitResult hit, boolean isFluid, HumanDelay delay) {
    ActionResult res;
    AtbEasyPlace.internalPlacing = true;
    try {
      res = client.interactionManager.interactBlock(player, Hand.MAIN_HAND, hit);
      if (isFluid && !res.isAccepted()) res = client.interactionManager.interactItem(client.player, Hand.MAIN_HAND);
    } finally {
      AtbEasyPlace.internalPlacing = false;
    }
    if (res.isAccepted()) player.swingHand(Hand.MAIN_HAND);
    delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);
    return res.isAccepted();
  }

  public static String describeState(BlockState s) {
    if (s.isAir()) return "Server chan/Air";
    if (s.contains(Properties.FACING)) return "facing=" + s.get(Properties.FACING).asString();
    if (s.contains(Properties.HORIZONTAL_FACING)) return "facing=" + s.get(Properties.HORIZONTAL_FACING).asString();
    return s.getBlock().getName().getString();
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
