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
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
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

  public record PlacementPlan(
    BlockPos targetPos,
    BlockPos supportPos,
    Direction supportFace,
    Vec3d hitPoint,
    boolean mustSneak,
    Direction requiredLookDir,
    boolean lookNeedsFull3D,
    boolean naturalAnglesMatch,
    boolean isFluidPlace
  ) {}

  private int savedHotbarSlot = -1;
  private long swapBackAtMs = 0L;
  private boolean manualSneakHeld = false;
  private BlockPos lockedManualPos = null;
  private BlockState lockedManualState = null;
  private int manualSettleTicks = 0;

  public static Direction getRequiredPlayerLookDir(BlockState expected) {
    if (!Config.get().easyPlaceAlignFacing || expected == null) return null;
    Block b = expected.getBlock();
    if (b instanceof HopperBlock || b instanceof RodBlock || b instanceof FluidBlock) return null;

    if (expected.contains(Properties.FACING)) {
      Direction want = expected.get(Properties.FACING);
      if (b instanceof ObserverBlock) return want;
      return want.getOpposite();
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
    return switch (dir) {
      case SOUTH -> 0.0f;
      case WEST  -> 90.0f;
      case NORTH -> 180.0f;
      case EAST  -> -90.0f;
      default -> 0.0f;
    };
  }

  public static float[] computeEasyPlaceAngles(Direction requiredLookDir, boolean full3D, float currentYaw) {
    ThreadLocalRandom rng = ThreadLocalRandom.current();
    float yj = (float) rng.nextDouble(-1.8, 1.8), pj = (float) rng.nextDouble(-1.6, 1.6);
    if (requiredLookDir == Direction.DOWN) return new float[]{currentYaw + yj, MathHelper.clamp(78.0f + pj, 66.0f, 86.0f)};
    if (requiredLookDir == Direction.UP) return new float[]{currentYaw + yj, MathHelper.clamp(-78.0f + pj, -86.0f, -66.0f)};
    return new float[]{directionToYaw(requiredLookDir) + yj, full3D ? (float) rng.nextDouble(-2.5, 2.5) : (12.0f + pj)};
  }

  public static boolean doNaturalAnglesMatch(float yaw, float pitch, Direction requiredLookDir, boolean full3D) {
    if (requiredLookDir == null) return true;
    float pitchRad = pitch * ((float) Math.PI / 180.0f);
    float yawRad = -yaw * ((float) Math.PI / 180.0f);
    float sinPitch = MathHelper.sin(pitchRad), cosPitch = MathHelper.cos(pitchRad);
    float sinYaw = MathHelper.sin(yawRad), cosYaw = MathHelper.cos(yawRad);

    float ax = Math.abs(sinYaw * cosPitch), ay = Math.abs(sinPitch), az = Math.abs(cosYaw * cosPitch);
    if (full3D) {
      Direction dom = (ay > ax && ay > az) ? ((pitch > 0) ? Direction.DOWN : Direction.UP)
        : (ax > az ? ((sinYaw > 0) ? Direction.EAST : Direction.WEST)
                   : ((cosYaw > 0) ? Direction.SOUTH : Direction.NORTH));
      return dom == requiredLookDir;
    }
    int idx = MathHelper.floor((yaw * 4.0f / 360.0f) + 0.5) & 3;
    Direction horiz = switch (idx) {
      case 0 -> Direction.SOUTH;
      case 1 -> Direction.WEST;
      case 2 -> Direction.NORTH;
      default -> Direction.EAST;
    };
    return horiz == requiredLookDir;
  }

  public static boolean canPlaceNaturallyFromStand(
    ClientWorld world, ClientPlayerEntity player, BlockPos standPos, BlockPos targetPos, BlockState expected, double maxReach
  ) {
    Vec3d eye = new Vec3d(standPos.getX() + 0.5, standPos.getY() + 1.27, standPos.getZ() + 0.5);
    Direction reqLook = getRequiredPlayerLookDir(expected);
    boolean full3D = needsFull3DLook(expected);
    List<Direction> dirs = getAllowedSupportNeighbors(expected);

    for (Direction neighborDir : dirs) {
      BlockPos sup = targetPos.offset(neighborDir);
      BlockState ss = world.getBlockState(sup);
      if (ss.isAir() || ss.isReplaceable()) continue;
      Direction face = neighborDir.getOpposite();
      Vec3d pt = LegitRotator.facePoint(sup, face, 0.5, (face.getAxis().isHorizontal() ? 0.78 : 0.5));
      if (eye.squaredDistanceTo(pt) > maxReach * maxReach) continue;

      Vec3d rayEnd = eye.add(pt.subtract(eye).normalize().multiply(maxReach));
      BlockHitResult hit = world.raycast(new RaycastContext(
        eye, rayEnd, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player
      ));
      if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(sup) || hit.getSide() != face) continue;
      if (reqLook == null) return true;

      double dx = pt.x - eye.x, dy = pt.y - eye.y, dz = pt.z - eye.z;
      float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
      float pitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
      if (doNaturalAnglesMatch(yaw, pitch, reqLook, full3D)) return true;
    }
    return false;
  }

  public Optional<PlacementPlan> solveLegitPlacement(
    ClientWorld world, ClientPlayerEntity player, BlockPos targetPos, BlockState expected,
    double maxReach, boolean requireNaturalFacingMatch
  ) {
    Vec3d eye = player.getEyePos();
    BlockState existing = world.getBlockState(targetPos);

    if (AtbSchem.LayerPlanner.needsWaterBucketAction(existing, expected)) {
      return solveFluidPlacement(world, player, targetPos, existing, expected, maxReach);
    }

    if (expected.contains(Properties.SLAB_TYPE) && expected.get(Properties.SLAB_TYPE) == SlabType.DOUBLE
      && existing.getBlock() == expected.getBlock() && existing.contains(Properties.SLAB_TYPE)) {
      Direction face = (existing.get(Properties.SLAB_TYPE) == SlabType.BOTTOM) ? Direction.UP : Direction.DOWN;
      Vec3d pt = LegitRotator.facePoint(targetPos, face, 0.5, 0.5);
      if (eye.squaredDistanceTo(pt) <= maxReach * maxReach && hitsExactFace(world, player, eye, pt, targetPos, face, maxReach)) {
        return Optional.of(new PlacementPlan(targetPos, targetPos, face, pt, Config.get().sneakBeforePlace, null, false, true, false));
      }
    }

    Boolean upperHalf = resolveUpperHalf(expected);
    List<Direction> dirs = getAllowedSupportNeighbors(expected);
    Direction reqLook = getRequiredPlayerLookDir(expected);
    boolean full3D = needsFull3DLook(expected);

    double[][] uvOffsets = (upperHalf == null)
      ? new double[][]{{0.50, 0.82}, {0.50, 0.50}, {0.30, 0.78}, {0.70, 0.78}, {0.30, 0.30}, {0.70, 0.30}}
      : (upperHalf
        ? new double[][]{{0.50, 0.78}, {0.30, 0.80}, {0.70, 0.80}, {0.50, 0.88}}
        : new double[][]{{0.50, 0.24}, {0.30, 0.22}, {0.70, 0.22}, {0.50, 0.14}});

    ThreadLocalRandom rng = ThreadLocalRandom.current();
    boolean mustSneak = Config.get().sneakBeforePlace || touchesContainer(world, targetPos);
    PlacementPlan fallbackVisible = null;

    for (Direction neighborDir : dirs) {
      BlockPos supportPos = targetPos.offset(neighborDir);
      if (!isSolidSupport(world, supportPos)) continue;
      Direction clickFace = neighborDir.getOpposite();

      if (upperHalf != null && (clickFace == Direction.UP || clickFace == Direction.DOWN)) {
        boolean matchesHalf = (clickFace == Direction.DOWN && upperHalf) || (clickFace == Direction.UP && !upperHalf);
        if (!matchesHalf) continue;
      }

      for (double[] uv : uvOffsets) {
        double u = MathHelper.clamp(uv[0] + rng.nextDouble(-0.03, 0.03), 0.14, 0.86);
        double v = MathHelper.clamp(uv[1] + rng.nextDouble(-0.03, 0.03), 0.14, 0.86);
        Vec3d pt = LegitRotator.facePoint(supportPos, clickFace, u, v);
        if (eye.squaredDistanceTo(pt) > maxReach * maxReach) continue;
        if (!hitsExactFace(world, player, eye, pt, supportPos, clickFace, maxReach)) continue;

        double dx = pt.x - eye.x, dy = pt.y - eye.y, dz = pt.z - eye.z;
        float ptYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float ptPitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
        boolean anglesOk = doNaturalAnglesMatch(ptYaw, ptPitch, reqLook, full3D);

        PlacementPlan plan = new PlacementPlan(targetPos, supportPos, clickFace, pt, mustSneak, reqLook, full3D, anglesOk, false);
        if (anglesOk) return Optional.of(plan);
        if (fallbackVisible == null) fallbackVisible = plan;
      }
    }
    return requireNaturalFacingMatch ? Optional.empty() : Optional.ofNullable(fallbackVisible);
  }

  private Optional<PlacementPlan> solveFluidPlacement(
    ClientWorld world, ClientPlayerEntity player, BlockPos targetPos, BlockState existing, BlockState expected, double maxReach
  ) {
    Vec3d eye = player.getEyePos();
    if (!existing.isAir() && !existing.isReplaceable() && existing.getBlock() == expected.getBlock()) {
      for (Direction face : new Direction[]{Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN}) {
        Vec3d pt = LegitRotator.facePoint(targetPos, face, 0.5, 0.5);
        if (eye.squaredDistanceTo(pt) <= maxReach * maxReach && hitsExactFace(world, player, eye, pt, targetPos, face, maxReach)) {
          return Optional.of(new PlacementPlan(targetPos, targetPos, face, pt, true, null, false, true, true));
        }
      }
      return Optional.empty();
    }
    for (Direction neighborDir : new Direction[]{Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP}) {
      BlockPos supportPos = targetPos.offset(neighborDir);
      if (!isSolidSupport(world, supportPos)) continue;
      Direction clickFace = neighborDir.getOpposite();
      Vec3d pt = LegitRotator.facePoint(supportPos, clickFace, 0.5, 0.5);
      if (eye.squaredDistanceTo(pt) <= maxReach * maxReach && hitsExactFace(world, player, eye, pt, supportPos, clickFace, maxReach)) {
        return Optional.of(new PlacementPlan(targetPos, supportPos, clickFace, pt, touchesContainer(world, targetPos), null, false, true, true));
      }
    }
    return Optional.empty();
  }

  private boolean hitsExactFace(
    ClientWorld world, ClientPlayerEntity player, Vec3d eye, Vec3d pt, BlockPos supportPos, Direction clickFace, double maxReach
  ) {
    Vec3d rayEnd = eye.add(pt.subtract(eye).normalize().multiply(maxReach));
    BlockHitResult hit = world.raycast(new RaycastContext(
      eye, rayEnd, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player
    ));
    return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(supportPos) && hit.getSide() == clickFace;
  }

  public boolean hasManualPending() { return lockedManualPos != null && lockedManualState != null; }
  public BlockPos getLockedManualPos() { return lockedManualPos; }
  public void queueManualPlace(BlockPos pos, BlockState state) { lockedManualPos = pos; lockedManualState = state; manualSettleTicks = 0; }

  public boolean tryAssistManualPlace(
    MinecraftClient client, BlockPos targetPos, BlockState expected, HumanDelay delay, LegitRotator rotator
  ) {
    if (!Config.get().easyPlaceEnabled || client.player == null || client.world == null || client.interactionManager == null) return false;
    if (lockedManualPos != null && lockedManualState != null
      && !AtbSchem.LayerPlanner.isMatch(client.world.getBlockState(lockedManualPos), lockedManualState)) {
      targetPos = lockedManualPos; expected = lockedManualState;
    } else if (targetPos != null && expected != null) {
      lockedManualPos = targetPos; lockedManualState = expected; manualSettleTicks = 0;
    } else { clearManualLock(); return false; }

    if (!delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return false;

    BlockState actual = client.world.getBlockState(targetPos);
    Item needed = AtbSchem.LayerPlanner.getRequiredItem(expected, actual);
    if (needed == Items.AIR) { clearManualLock(); return false; }

    Optional<PlacementPlan> opt = solveLegitPlacement(
      client.world, client.player, targetPos, expected, Math.max(4.3, Config.get().maxPlaceReach), false
    );
    if (opt.isEmpty()) { clearManualLock(); return false; }
    PlacementPlan plan = opt.get();

    int currentSlot = InvHelper.getSelectedSlot(client.player.getInventory());
    if (Config.get().easyPlaceAutoPullFromInventory) {
      if (!InvHelper.ensureItemInMainHand(client, needed, Config.get().buildHotbarSlot, delay)) return false;
    } else if (!client.player.getMainHandStack().isOf(needed)) { clearManualLock(); return false; }

    if (plan.mustSneak() && !client.player.isSneaking()) {
      if (delay.canAct(HumanDelay.ActionType.SNEAK_TOGGLE)) {
        client.options.sneakKey.setPressed(true); manualSneakHeld = true; delay.markActed(HumanDelay.ActionType.SNEAK_TOGGLE);
      }
      return false;
    }

    if (plan.requiredLookDir() != null && !plan.naturalAnglesMatch()) {
      if (!doNaturalAnglesMatch(client.player.getYaw(), client.player.getPitch(), plan.requiredLookDir(), plan.lookNeedsFull3D())) {
        manualSettleTicks = 0;
        if (!rotator.isRotating() && delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) {
          float[] ang = computeEasyPlaceAngles(plan.requiredLookDir(), plan.lookNeedsFull3D(), client.player.getYaw());
          rotator.aimAngles(client.player, ang[0], ang[1], delay);
        }
        return false;
      }
      if (rotator.isRotating()) { manualSettleTicks = 0; return false; }
      if (++manualSettleTicks < 2) return false;
      return executeManualAction(client, new BlockHitResult(plan.hitPoint(), plan.supportFace(), plan.supportPos(), false), plan.isFluidPlace(), currentSlot, delay);
    }

    BlockHitResult hit = rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), Math.max(4.4, Config.get().maxPlaceReach));
    if (hit == null) {
      if (!rotator.isRotating() && delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) rotator.aimAt(client.player, plan.hitPoint(), delay);
      return false;
    }
    if (rotator.isRotating()) return false;
    return executeManualAction(client, hit, plan.isFluidPlace(), currentSlot, delay);
  }

  private boolean executeManualAction(MinecraftClient client, BlockHitResult hit, boolean isFluid, int oldSlot, HumanDelay delay) {
    ActionResult res;
    internalPlacing = true;
    try {
      res = client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
      if (isFluid && !res.isAccepted()) res = client.interactionManager.interactItem(client.player, Hand.MAIN_HAND);
    } finally {
      internalPlacing = false;
    }
    if (res.isAccepted()) {
      client.player.swingHand(Hand.MAIN_HAND);
      delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);
      clearManualLock();
      if (Config.get().easyPlaceSwapBackAfterManual && oldSlot != InvHelper.getSelectedSlot(client.player.getInventory())) {
        savedHotbarSlot = oldSlot;
        swapBackAtMs = System.currentTimeMillis() + HumanDelay.sampleGaussian(110, 220, 155, 25);
      }
      return true;
    }
    clearManualLock();
    return false;
  }

  public void clearManualLock() { lockedManualPos = null; lockedManualState = null; manualSettleTicks = 0; }

  public void releaseManualSneakIfHeld(MinecraftClient client) {
    clearManualLock();
    if (manualSneakHeld && client != null && client.options != null) {
      client.options.sneakKey.setPressed(false); manualSneakHeld = false;
    }
  }

  public void tickSwapBack(MinecraftClient client, HumanDelay delay) {
    if (savedHotbarSlot == -1 || client.player == null) return;
    if (System.currentTimeMillis() >= swapBackAtMs && delay.canAct(HumanDelay.ActionType.SWITCH_HOTBAR)) {
      InvHelper.setSelectedSlot(client.player.getInventory(), savedHotbarSlot);
      delay.markActed(HumanDelay.ActionType.SWITCH_HOTBAR);
      savedHotbarSlot = -1;
    }
  }

  private static Boolean resolveUpperHalf(BlockState s) {
    if (s.contains(Properties.SLAB_TYPE)) {
      SlabType t = s.get(Properties.SLAB_TYPE);
      if (t == SlabType.TOP) return true;
      if (t == SlabType.BOTTOM) return false;
    }
    if (s.contains(Properties.BLOCK_HALF)) return s.get(Properties.BLOCK_HALF) == BlockHalf.TOP;
    return null;
  }

  private static List<Direction> getAllowedSupportNeighbors(BlockState s) {
    Block b = s.getBlock();
    if (b instanceof HopperBlock && s.contains(HopperBlock.FACING)) {
      Direction f = s.get(HopperBlock.FACING);
      return (f == Direction.DOWN) ? List.of(Direction.DOWN, Direction.UP) : List.of(f);
    }
    if (b instanceof RodBlock && s.contains(Properties.FACING)) return List.of(s.get(Properties.FACING).getOpposite());
    if (b instanceof WallTorchBlock && s.contains(Properties.HORIZONTAL_FACING)) return List.of(s.get(Properties.HORIZONTAL_FACING).getOpposite());
    if (s.contains(Properties.AXIS)) {
      return switch (s.get(Properties.AXIS)) {
        case X -> List.of(Direction.WEST, Direction.EAST);
        case Y -> List.of(Direction.DOWN, Direction.UP);
        case Z -> List.of(Direction.NORTH, Direction.SOUTH);
      };
    }
    return List.of(Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP);
  }

  private static boolean isSolidSupport(ClientWorld world, BlockPos pos) {
    BlockState s = world.getBlockState(pos);
    return !s.isAir() && !s.isReplaceable();
  }

  private static boolean touchesContainer(ClientWorld world, BlockPos pos) {
    for (Direction d : Direction.values()) {
      Block b = world.getBlockState(pos.offset(d)).getBlock();
      if (b instanceof ChestBlock || b instanceof HopperBlock || b instanceof BarrelBlock
        || b instanceof DispenserBlock || b instanceof FurnaceBlock || b instanceof CraftingTableBlock) {
        return true;
      }
    }
    return false;
  }
}
