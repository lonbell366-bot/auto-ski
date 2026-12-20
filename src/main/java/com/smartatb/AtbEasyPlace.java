package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbCore.InvHelper;
import com.smartatb.AtbCore.LegitRotator;
import net.minecraft.block.*;
import net.minecraft.block.enums.BlockHalf;
import net.minecraft.block.enums.SlabType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.state.property.Properties;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

public final class AtbEasyPlace {

  public static volatile boolean internalPlacing = false;

  private static final double[][] UV_FULL = {
    {0.50, 0.50}, {0.76, 0.78}, {0.24, 0.78}, {0.50, 0.80},
    {0.78, 0.50}, {0.22, 0.50}, {0.76, 0.24}, {0.24, 0.24}, {0.50, 0.22}
  };
  private static final double[][] UV_TOP = {{0.50, 0.78}, {0.76, 0.80}, {0.24, 0.80}, {0.50, 0.86}};
  private static final double[][] UV_BOT = {{0.50, 0.24}, {0.76, 0.22}, {0.24, 0.22}, {0.50, 0.16}};

  public record PlacementPlan(
    BlockPos targetPos, BlockPos supportPos, Direction supportFace, Vec3d hitPoint,
    boolean mustSneak, Direction requiredLookDir, boolean lookNeedsFull3D,
    boolean naturalAnglesMatch, boolean isFluidPlace
  ) {}

  private int savedHotbarSlot = -1, manualSettleTicks = 0;
  private long swapBackAtMs = 0L;
  private boolean manualSneakHeld = false;
  private BlockPos lockedManualPos = null;
  private BlockState lockedManualState = null;

  public static Direction getRequiredPlayerLookDir(BlockState expected) {
    if (!Config.get().easyPlaceAlignFacing || expected == null) return null;
    Block b = expected.getBlock();
    if (b instanceof HopperBlock || b instanceof RodBlock || b instanceof FluidBlock) return null;
    if (expected.contains(Properties.FACING)) {
      Direction want = expected.get(Properties.FACING);
      return (b instanceof ObserverBlock) ? want : want.getOpposite();
    }
    if (expected.contains(Properties.HORIZONTAL_FACING)) {
      Direction want = expected.get(Properties.HORIZONTAL_FACING);
      if (b instanceof StairsBlock || b instanceof FenceGateBlock || b instanceof DoorBlock || b instanceof BedBlock) return want;
      if (b instanceof AnvilBlock) return want.rotateYCounterclockwise();
      return want.getOpposite();
    }
    return null;
  }

  public static boolean needsFull3DLook(BlockState expected) {
    if (expected == null) return false;
    Block b = expected.getBlock();
    return expected.contains(Properties.FACING) && !(b instanceof HopperBlock) && !(b instanceof RodBlock);
  }

  public static float directionToYaw(Direction dir) {
    return switch (dir) { case SOUTH -> 0f; case WEST -> 90f; case NORTH -> 180f; case EAST -> -90f; default -> 0f; };
  }

  public static float[] computeEasyPlaceAngles(Direction requiredLookDir, boolean full3D, float currentYaw) {
    ThreadLocalRandom rng = ThreadLocalRandom.current();
    float yj = (float) rng.nextDouble(-1.8, 1.8), pj = (float) rng.nextDouble(-1.6, 1.6);
    if (requiredLookDir == Direction.DOWN) return new float[]{currentYaw + yj, MathHelper.clamp(78f + pj, 68f, 86f)};
    if (requiredLookDir == Direction.UP) return new float[]{currentYaw + yj, MathHelper.clamp(-78f + pj, -86f, -68f)};
    return new float[]{directionToYaw(requiredLookDir) + yj, full3D ? (float) rng.nextDouble(-2.5, 2.5) : (12f + pj)};
  }

  public static boolean doNaturalAnglesMatch(float yaw, float pitch, Direction requiredLookDir, boolean full3D) {
    if (requiredLookDir == null) return true;
    float pRad = pitch * ((float) Math.PI / 180f), yRad = -yaw * ((float) Math.PI / 180f);
    float sinP = MathHelper.sin(pRad), cosP = MathHelper.cos(pRad), sinY = MathHelper.sin(yRad), cosY = MathHelper.cos(yRad);
    float ax = Math.abs(sinY * cosP), ay = Math.abs(sinP), az = Math.abs(cosY * cosP);
    if (full3D) {
      Direction dom = (ay > ax && ay > az) ? ((pitch > 0) ? Direction.DOWN : Direction.UP)
        : (ax > az ? ((sinY > 0) ? Direction.EAST : Direction.WEST) : ((cosY > 0) ? Direction.SOUTH : Direction.NORTH));
      return dom == requiredLookDir;
    }
    int idx = MathHelper.floor((yaw * 4f / 360f) + 0.5) & 3;
    Direction h = switch (idx) { case 0 -> Direction.SOUTH; case 1 -> Direction.WEST; case 2 -> Direction.NORTH; default -> Direction.EAST; };
    return h == requiredLookDir;
  }

  public static boolean canPlaceNaturallyFromStand(
    ClientWorld world, ClientPlayerEntity player, BlockPos standPos, BlockPos targetPos, BlockState expected, double maxReach
  ) {
    Vec3d eye = new Vec3d(standPos.getX() + 0.5, standPos.getY() + (Config.get().sneakBeforePlace ? 1.27 : 1.62), standPos.getZ() + 0.5);
    Direction reqLook = getRequiredPlayerLookDir(expected);
    boolean full3D = needsFull3DLook(expected);
    Boolean upper = resolveUpperHalf(expected);
    double[][] pts = (upper == null) ? new double[][]{{0.5, 0.5}, {0.78, 0.80}, {0.22, 0.80}, {0.78, 0.5}, {0.22, 0.5}} : (upper ? UV_TOP : UV_BOT);

    for (Direction nDir : getAllowedSupportNeighbors(expected)) {
      BlockPos sup = targetPos.offset(nDir);
      if (!isSolidSupport(world, sup)) continue;
      Direction face = nDir.getOpposite();
      if (upper != null && (face == Direction.UP || face == Direction.DOWN) && !((face == Direction.DOWN && upper) || (face == Direction.UP && !upper))) continue;
      for (double[] uv : pts) {
        Vec3d pt = LegitRotator.facePoint(sup, face, uv[0], uv[1]);
        if (eye.squaredDistanceTo(pt) > maxReach * maxReach) continue;
        Vec3d end = eye.add(pt.subtract(eye).normalize().multiply(maxReach));
        BlockHitResult hit = world.raycast(new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player));
        if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(sup) || hit.getSide() != face) continue;
        if (reqLook == null) return true;
        double dx = pt.x - eye.x, dy = pt.y - eye.y, dz = pt.z - eye.z;
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0), pitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
        if (doNaturalAnglesMatch(yaw, pitch, reqLook, full3D)) return true;
      }
    }
    return false;
  }

  public Optional<PlacementPlan> solveLegitPlacement(
    ClientWorld world, ClientPlayerEntity player, BlockPos targetPos, BlockState expected,
    double maxReach, boolean requireNaturalFacingMatch
  ) {
    Vec3d eye = player.getEyePos();
    BlockState existing = world.getBlockState(targetPos);
    if (AtbSchem.LayerPlanner.needsWaterBucketAction(existing, expected)) return solveFluidPlacement(world, player, targetPos, existing, expected, maxReach);

    if (expected.contains(Properties.SLAB_TYPE) && expected.get(Properties.SLAB_TYPE) == SlabType.DOUBLE
      && existing.getBlock() == expected.getBlock() && existing.contains(Properties.SLAB_TYPE)) {
      Direction face = (existing.get(Properties.SLAB_TYPE) == SlabType.BOTTOM) ? Direction.UP : Direction.DOWN;
      Vec3d pt = LegitRotator.facePoint(targetPos, face, 0.5, 0.5);
      if (eye.squaredDistanceTo(pt) <= maxReach * maxReach && hitsExactFace(world, player, eye, pt, targetPos, face, maxReach)) {
        return Optional.of(new PlacementPlan(targetPos, targetPos, face, pt, Config.get().sneakBeforePlace, null, false, true, false));
      }
    }

    Boolean upper = resolveUpperHalf(expected);
    Direction reqLook = getRequiredPlayerLookDir(expected);
    boolean full3D = needsFull3DLook(expected);
    double[][] uvs = (upper == null) ? UV_FULL : (upper ? UV_TOP : UV_BOT);
    ThreadLocalRandom rng = ThreadLocalRandom.current();
    boolean mustSneak = Config.get().sneakBeforePlace || touchesContainer(world, targetPos);
    PlacementPlan fallback = null;

    for (Direction nDir : getAllowedSupportNeighbors(expected)) {
      BlockPos sup = targetPos.offset(nDir);
      if (!isSolidSupport(world, sup)) continue;
      Direction face = nDir.getOpposite();
      if (upper != null && (face == Direction.UP || face == Direction.DOWN) && !((face == Direction.DOWN && upper) || (face == Direction.UP && !upper))) continue;

      for (double[] uv : uvs) {
        double u = MathHelper.clamp(uv[0] + rng.nextDouble(-0.02, 0.02), 0.16, 0.84);
        double v = MathHelper.clamp(uv[1] + rng.nextDouble(-0.02, 0.02), 0.16, 0.84);
        Vec3d pt = LegitRotator.facePoint(sup, face, u, v);
        if (eye.squaredDistanceTo(pt) > maxReach * maxReach || !hitsExactFace(world, player, eye, pt, sup, face, maxReach)) continue;

        double dx = pt.x - eye.x, dy = pt.y - eye.y, dz = pt.z - eye.z;
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0), pitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
        boolean ok = doNaturalAnglesMatch(yaw, pitch, reqLook, full3D);
        PlacementPlan plan = new PlacementPlan(targetPos, sup, face, pt, mustSneak, reqLook, full3D, ok, false);
        if (ok) return Optional.of(plan);
        if (fallback == null) fallback = plan;
      }
    }
    return requireNaturalFacingMatch ? Optional.empty() : Optional.ofNullable(fallback);
  }

  public BlockHitResult raycastDirectToPoint(
    ClientWorld world, ClientPlayerEntity player, Vec3d pt, BlockPos supportPos, Direction clickFace, double maxReach
  ) {
    Vec3d eye = player.getEyePos();
    if (eye.squaredDistanceTo(pt) > maxReach * maxReach) return null;
    Vec3d end = eye.add(pt.subtract(eye).normalize().multiply(maxReach));
    BlockHitResult hit = world.raycast(new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player));
    return (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(supportPos) && hit.getSide() == clickFace) ? hit : null;
  }

  private Optional<PlacementPlan> solveFluidPlacement(
    ClientWorld world, ClientPlayerEntity player, BlockPos targetPos, BlockState existing, BlockState expected, double maxReach
  ) {
    Vec3d eye = player.getEyePos();
    if (!existing.isAir() && !existing.isReplaceable() && existing.getBlock() == expected.getBlock()) {
      for (Direction f : new Direction[]{Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN}) {
        Vec3d pt = LegitRotator.facePoint(targetPos, f, 0.5, 0.5);
        if (eye.squaredDistanceTo(pt) <= maxReach * maxReach && hitsExactFace(world, player, eye, pt, targetPos, f, maxReach)) {
          return Optional.of(new PlacementPlan(targetPos, targetPos, f, pt, true, null, false, true, true));
        }
      }
      return Optional.empty();
    }
    for (Direction nDir : new Direction[]{Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP}) {
      BlockPos sup = targetPos.offset(nDir);
      if (!isSolidSupport(world, sup)) continue;
      Direction f = nDir.getOpposite();
      Vec3d pt = LegitRotator.facePoint(sup, f, 0.5, 0.5);
      if (eye.squaredDistanceTo(pt) <= maxReach * maxReach && hitsExactFace(world, player, eye, pt, sup, f, maxReach)) {
        return Optional.of(new PlacementPlan(targetPos, sup, f, pt, touchesContainer(world, targetPos), null, false, true, true));
      }
    }
    return Optional.empty();
  }

  private boolean hitsExactFace(ClientWorld w, ClientPlayerEntity p, Vec3d eye, Vec3d pt, BlockPos sup, Direction face, double maxReach) {
    Vec3d end = eye.add(pt.subtract(eye).normalize().multiply(maxReach));
    BlockHitResult hit = w.raycast(new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p));
    return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(sup) && hit.getSide() == face;
  }

  public boolean hasManualPending() { return lockedManualPos != null && lockedManualState != null; }
  public BlockPos getLockedManualPos() { return lockedManualPos; }
  public void queueManualPlace(BlockPos pos, BlockState state) { lockedManualPos = pos; lockedManualState = state; manualSettleTicks = 0; }

  public boolean tryAssistManualPlace(MinecraftClient client, BlockPos targetPos, BlockState expected, HumanDelay delay, LegitRotator rotator) {
    if (!Config.get().easyPlaceEnabled || client.player == null || client.world == null || client.interactionManager == null) return false;
    if (lockedManualPos != null && lockedManualState != null && !AtbSchem.LayerPlanner.isMatch(client.world.getBlockState(lockedManualPos), lockedManualState)) {
      targetPos = lockedManualPos; expected = lockedManualState;
    } else if (targetPos != null && expected != null) {
      lockedManualPos = targetPos; lockedManualState = expected; manualSettleTicks = 0;
    } else { clearManualLock(); return false; }

    if (!delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return false;
    Item needed = AtbSchem.LayerPlanner.getRequiredItem(expected, client.world.getBlockState(targetPos));
    if (needed == Items.AIR) { clearManualLock(); return false; }

    Optional<PlacementPlan> opt = solveLegitPlacement(client.world, client.player, targetPos, expected, Math.max(4.3, Config.get().maxPlaceReach), false);
    if (opt.isEmpty()) { clearManualLock(); return false; }
    PlacementPlan plan = opt.get();

    int oldSlot = InvHelper.getSelectedSlot(client.player.getInventory());
    if (Config.get().easyPlaceAutoPullFromInventory) {
      if (!InvHelper.ensureItemInMainHand(client, needed, Config.get().buildHotbarSlot, delay)) return false;
    } else if (!client.player.getMainHandStack().isOf(needed)) { clearManualLock(); return false; }

    if (plan.mustSneak() && !AtbMovement.isSneakActive(client)) {
      if (delay.canAct(HumanDelay.ActionType.SNEAK_TOGGLE)) { AtbMovement.setSneak(client, true); manualSneakHeld = true; delay.markActed(HumanDelay.ActionType.SNEAK_TOGGLE); }
      return false;
    }

    if (plan.requiredLookDir() != null && !plan.naturalAnglesMatch()) {
      if (!doNaturalAnglesMatch(client.player.getYaw(), client.player.getPitch(), plan.requiredLookDir(), plan.lookNeedsFull3D())) {
        manualSettleTicks = 0;
        if (!rotator.isRotating() && delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) AtbMovement.aimForPlan(client.player, plan, rotator, delay);
        return false;
      }
      if (rotator.isRotating() || ++manualSettleTicks < 2) return false;
      return finishManual(client, new BlockHitResult(plan.hitPoint(), plan.supportFace(), plan.supportPos(), false), plan.isFluidPlace(), oldSlot, delay);
    }

    BlockHitResult hit = rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), Math.max(4.4, Config.get().maxPlaceReach));
    if (hit == null) {
      if (!rotator.isRotating() && delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) rotator.aimAt(client.player, plan.hitPoint(), delay);
      return false;
    }
    return !rotator.isRotating() && finishManual(client, hit, plan.isFluidPlace(), oldSlot, delay);
  }

  private boolean finishManual(MinecraftClient client, BlockHitResult hit, boolean isFluid, int oldSlot, HumanDelay delay) {
    boolean ok = AtbMovement.placeHit(client, client.player, hit, isFluid, delay);
    clearManualLock();
    if (ok && Config.get().easyPlaceSwapBackAfterManual && oldSlot != InvHelper.getSelectedSlot(client.player.getInventory())) {
      savedHotbarSlot = oldSlot; swapBackAtMs = System.currentTimeMillis() + HumanDelay.sampleGaussian(110, 220, 155, 25);
    }
    return ok;
  }

  public void clearManualLock() { lockedManualPos = null; lockedManualState = null; manualSettleTicks = 0; }
  public void releaseManualSneakIfHeld(MinecraftClient client) { clearManualLock(); if (manualSneakHeld) { AtbMovement.setSneak(client, false); manualSneakHeld = false; } }

  public void tickSwapBack(MinecraftClient client, HumanDelay delay) {
    if (savedHotbarSlot == -1 || client.player == null) return;
    if (System.currentTimeMillis() >= swapBackAtMs && delay.canAct(HumanDelay.ActionType.SWITCH_HOTBAR)) {
      InvHelper.setSelectedSlot(client.player.getInventory(), savedHotbarSlot); delay.markActed(HumanDelay.ActionType.SWITCH_HOTBAR); savedHotbarSlot = -1;
    }
  }

  private static Boolean resolveUpperHalf(BlockState s) {
    if (s.contains(Properties.SLAB_TYPE)) { SlabType t = s.get(Properties.SLAB_TYPE); if (t == SlabType.TOP) return true; if (t == SlabType.BOTTOM) return false; }
    return s.contains(Properties.BLOCK_HALF) ? (s.get(Properties.BLOCK_HALF) == BlockHalf.TOP) : null;
  }

  private static List<Direction> getAllowedSupportNeighbors(BlockState s) {
    Block b = s.getBlock();
    if (b instanceof HopperBlock && s.contains(HopperBlock.FACING)) { Direction f = s.get(HopperBlock.FACING); return (f == Direction.DOWN) ? List.of(Direction.DOWN, Direction.UP) : List.of(f); }
    if (b instanceof RodBlock && s.contains(Properties.FACING)) return List.of(s.get(Properties.FACING).getOpposite());
    if (b instanceof WallTorchBlock && s.contains(Properties.HORIZONTAL_FACING)) return List.of(s.get(Properties.HORIZONTAL_FACING).getOpposite());
    if (s.contains(Properties.AXIS)) return switch (s.get(Properties.AXIS)) { case X -> List.of(Direction.WEST, Direction.EAST); case Y -> List.of(Direction.DOWN, Direction.UP); case Z -> List.of(Direction.NORTH, Direction.SOUTH); };
    return List.of(Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP);
  }

  private static boolean isSolidSupport(ClientWorld w, BlockPos p) { BlockState s = w.getBlockState(p); return !s.isAir() && !s.isReplaceable(); }

  private static boolean touchesContainer(ClientWorld w, BlockPos pos) {
    for (Direction d : Direction.values()) {
      Block b = w.getBlockState(pos.offset(d)).getBlock();
      if (b instanceof ChestBlock || b instanceof HopperBlock || b instanceof BarrelBlock || b instanceof DispenserBlock || b instanceof FurnaceBlock || b instanceof CraftingTableBlock) return true;
    }
    return false;
  }
}
