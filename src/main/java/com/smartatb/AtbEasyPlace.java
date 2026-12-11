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

  public record PlacementPlan(
    BlockPos targetPos,
    BlockPos supportPos,
    Direction supportFace,
    Vec3d hitPoint,
    boolean mustSneak,
    Direction requiredLookDir,
    boolean lookNeedsFull3D
  ) {}

  private int savedHotbarSlot = -1;
  private long swapBackAtMs = 0L;
  private boolean manualSneakHeld = false;
  private BlockPos lockedManualPos = null;
  private BlockState lockedManualState = null;
  private long manualRotSettledAtMs = 0L;

  public static Direction getRequiredPlayerLookDir(BlockState expected) {
    if (!Config.get().easyPlaceAlignFacing) return null;
    Block b = expected.getBlock();
    if (b instanceof HopperBlock || b instanceof RodBlock) return null;

    if (expected.contains(Properties.FACING)) {
      Direction want = expected.get(Properties.FACING);
      if (b instanceof ObserverBlock) return want;
      return want.getOpposite();
    }
    if (expected.contains(Properties.HORIZONTAL_FACING)) {
      Direction want = expected.get(Properties.HORIZONTAL_FACING);
      if (b instanceof StairsBlock || b instanceof FenceGateBlock || b instanceof DoorBlock || b instanceof BedBlock) {
        return want;
      }
      if (b instanceof AnvilBlock) return want.rotateYCounterclockwise();
      return want.getOpposite();
    }
    return null;
  }

  public static boolean needsFull3DLook(BlockState expected) {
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

  public static float[] computeTargetAngles(Direction requiredLookDir, boolean full3D, float currentYaw) {
    ThreadLocalRandom rng = ThreadLocalRandom.current();
    float yawJitter = (float) rng.nextDouble(-2.0, 2.0);
    float pitchJitter = (float) rng.nextDouble(-1.8, 1.8);
    if (requiredLookDir == Direction.DOWN) {
      return new float[]{currentYaw + yawJitter, MathHelper.clamp(74.0f + pitchJitter, 58.0f, 85.0f)};
    }
    if (requiredLookDir == Direction.UP) {
      return new float[]{currentYaw + yawJitter, MathHelper.clamp(-74.0f + pitchJitter, -85.0f, -58.0f)};
    }
    float yaw = directionToYaw(requiredLookDir) + yawJitter;
    float pitch = full3D ? (6.0f + pitchJitter) : (14.0f + pitchJitter);
    return new float[]{yaw, pitch};
  }

  public static boolean doAnglesMatchDirection(float yaw, float pitch, Direction requiredLookDir, boolean full3D) {
    if (requiredLookDir == null) return true;
    if (full3D) {
      if (requiredLookDir == Direction.DOWN) return pitch > 52.0f;
      if (requiredLookDir == Direction.UP) return pitch < -52.0f;
      if (Math.abs(pitch) > 36.0f) return false;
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

  public Optional<PlacementPlan> solveVisiblePlacement(
    ClientWorld world, ClientPlayerEntity player, BlockPos targetPos, BlockState expected, double maxReach
  ) {
    Vec3d eye = player.getEyePos();
    Boolean upperHalf = resolveUpperHalf(expected);
    List<Direction> dirs = getAllowedSupportNeighbors(expected);
    Direction reqLook = getRequiredPlayerLookDir(expected);
    boolean full3D = needsFull3DLook(expected);

    BlockState existing = world.getBlockState(targetPos);
    if (expected.contains(Properties.SLAB_TYPE) && expected.get(Properties.SLAB_TYPE) == SlabType.DOUBLE
      && existing.getBlock() == expected.getBlock() && existing.contains(Properties.SLAB_TYPE)) {
      SlabType curType = existing.get(Properties.SLAB_TYPE);
      Direction face = (curType == SlabType.BOTTOM) ? Direction.UP : Direction.DOWN;
      Vec3d pt = LegitRotator.facePoint(targetPos, face, 0.5, 0.5);
      if (eye.squaredDistanceTo(pt) <= maxReach * maxReach) {
        return Optional.of(new PlacementPlan(targetPos, targetPos, face, pt, Config.get().sneakBeforePlace, null, false));
      }
    }

    double[][] uvOffsets = (upperHalf == null)
      ? new double[][]{{0.50, 0.50}, {0.32, 0.32}, {0.68, 0.32}, {0.32, 0.68}, {0.68, 0.68}}
      : (upperHalf
        ? new double[][]{{0.50, 0.75}, {0.32, 0.78}, {0.68, 0.78}, {0.50, 0.86}}
        : new double[][]{{0.50, 0.25}, {0.32, 0.22}, {0.68, 0.22}, {0.50, 0.14}});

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
        double u = MathHelper.clamp(uv[0] + rng.nextDouble(-0.04, 0.04), 0.14, 0.86);
        double v = MathHelper.clamp(uv[1] + rng.nextDouble(-0.04, 0.04), 0.14, 0.86);
        Vec3d pt = LegitRotator.facePoint(supportPos, clickFace, u, v);
        if (eye.squaredDistanceTo(pt) > maxReach * maxReach) continue;

        Vec3d rayEnd = eye.add(pt.subtract(eye).normalize().multiply(maxReach));
        BlockHitResult hit = world.raycast(new RaycastContext(
          eye, rayEnd, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player
        ));
        if (hit.getType() == HitResult.Type.BLOCK
          && hit.getBlockPos().equals(supportPos)
          && hit.getSide() == clickFace) {
          PlacementPlan plan = new PlacementPlan(targetPos, supportPos, clickFace, pt, mustSneak, reqLook, full3D);
          if (reqLook == null) return Optional.of(plan);

          double dx = pt.x - eye.x, dy = pt.y - eye.y, dz = pt.z - eye.z;
          float ptYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
          float ptPitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
          if (doAnglesMatchDirection(ptYaw, ptPitch, reqLook, full3D)) return Optional.of(plan);
          if (fallbackVisible == null) fallbackVisible = plan;
        }
      }
    }
    return Optional.ofNullable(fallbackVisible);
  }

  public boolean hasManualPending() {
    return lockedManualPos != null && lockedManualState != null;
  }

  public BlockPos getLockedManualPos() {
    return lockedManualPos;
  }

  public void queueManualPlace(BlockPos pos, BlockState state) {
    this.lockedManualPos = pos;
    this.lockedManualState = state;
    this.manualRotSettledAtMs = 0L;
  }

  public boolean tryAssistManualPlace(
    MinecraftClient client, BlockPos targetPos, BlockState expected, HumanDelay delay, LegitRotator rotator
  ) {
    if (!Config.get().easyPlaceEnabled || client.player == null || client.world == null || client.interactionManager == null) {
      return false;
    }
    if (lockedManualPos != null && lockedManualState != null
      && !AtbSchem.LayerPlanner.isMatch(client.world.getBlockState(lockedManualPos), lockedManualState)) {
      targetPos = lockedManualPos;
      expected = lockedManualState;
    } else if (targetPos != null && expected != null) {
      lockedManualPos = targetPos;
      lockedManualState = expected;
      manualRotSettledAtMs = 0L;
    } else {
      clearManualLock();
      return false;
    }

    if (!delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return false;

    Item needed = expected.getBlock().asItem();
    if (needed == Items.AIR) { clearManualLock(); return false; }

    int currentSlot = InvHelper.getSelectedSlot(client.player.getInventory());
    if (Config.get().easyPlaceAutoPullFromInventory) {
      if (!InvHelper.ensureItemInMainHand(client, needed, Config.get().buildHotbarSlot, delay)) return false;
    } else if (!client.player.getMainHandStack().isOf(needed)) {
      clearManualLock();
      return false;
    }

    boolean needSneak = Config.get().sneakBeforePlace || touchesContainer(client.world, targetPos);
    if (needSneak && !client.player.isSneaking()) {
      if (delay.canAct(HumanDelay.ActionType.SNEAK_TOGGLE)) {
        client.options.sneakKey.setPressed(true);
        manualSneakHeld = true;
        delay.markActed(HumanDelay.ActionType.SNEAK_TOGGLE);
      }
      return false;
    }

    Optional<PlacementPlan> opt = solveVisiblePlacement(client.world, client.player, targetPos, expected, Config.get().maxPlaceReach);
    if (opt.isEmpty()) { clearManualLock(); return false; }
    PlacementPlan plan = opt.get();

    if (plan.requiredLookDir() != null) {
      if (!doAnglesMatchDirection(client.player.getYaw(), client.player.getPitch(), plan.requiredLookDir(), plan.lookNeedsFull3D())) {
        manualRotSettledAtMs = 0L;
        if (!rotator.isRotating() && delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) {
          float[] ang = computeTargetAngles(plan.requiredLookDir(), plan.lookNeedsFull3D(), client.player.getYaw());
          rotator.aimAngles(client.player, ang[0], ang[1], delay);
        }
        return false;
      }
      if (rotator.isRotating()) {
        manualRotSettledAtMs = 0L;
        return false;
      }
      long now = System.currentTimeMillis();
      if (manualRotSettledAtMs == 0L) {
        manualRotSettledAtMs = now + 75L;
        return false;
      }
      if (now < manualRotSettledAtMs) return false;

      BlockHitResult exactHit = new BlockHitResult(plan.hitPoint(), plan.supportFace(), plan.supportPos(), false);
      return executeManualPlace(client, exactHit, currentSlot, delay);
    }

    BlockHitResult hit = rotator.verifyLegitRaycast(client, plan.supportPos(), plan.supportFace(), Config.get().maxPlaceReach);
    if (hit == null) {
      if (!rotator.isRotating() && delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) {
        rotator.aimAt(client.player, plan.hitPoint(), delay);
      }
      return false;
    }
    return executeManualPlace(client, hit, currentSlot, delay);
  }

  private boolean executeManualPlace(MinecraftClient client, BlockHitResult hit, int oldSlot, HumanDelay delay) {
    ActionResult res = client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
    if (res.isAccepted()) {
      client.player.swingHand(Hand.MAIN_HAND);
      delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);
      clearManualLock();
      if (Config.get().easyPlaceSwapBackAfterManual
        && oldSlot != InvHelper.getSelectedSlot(client.player.getInventory())) {
        savedHotbarSlot = oldSlot;
        swapBackAtMs = System.currentTimeMillis() + HumanDelay.sampleGaussian(110, 230, 160, 28);
      }
      return true;
    }
    clearManualLock();
    return false;
  }

  public void clearManualLock() {
    lockedManualPos = null;
    lockedManualState = null;
    manualRotSettledAtMs = 0L;
  }

  public void releaseManualSneakIfHeld(MinecraftClient client) {
    clearManualLock();
    if (manualSneakHeld && client != null && client.options != null) {
      client.options.sneakKey.setPressed(false);
      manualSneakHeld = false;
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

  private Boolean resolveUpperHalf(BlockState s) {
    if (s.contains(Properties.SLAB_TYPE)) {
      SlabType t = s.get(Properties.SLAB_TYPE);
      if (t == SlabType.TOP) return true;
      if (t == SlabType.BOTTOM) return false;
    }
    if (s.contains(Properties.BLOCK_HALF)) return s.get(Properties.BLOCK_HALF) == BlockHalf.TOP;
    return null;
  }

  private List<Direction> getAllowedSupportNeighbors(BlockState s) {
    Block b = s.getBlock();
    if (b instanceof HopperBlock && s.contains(HopperBlock.FACING)) {
      Direction f = s.get(HopperBlock.FACING);
      return (f == Direction.DOWN) ? List.of(Direction.DOWN, Direction.UP) : List.of(f);
    }
    if (b instanceof RodBlock && s.contains(Properties.FACING)) {
      return List.of(s.get(Properties.FACING).getOpposite());
    }
    if (b instanceof WallTorchBlock && s.contains(Properties.HORIZONTAL_FACING)) {
      return List.of(s.get(Properties.HORIZONTAL_FACING).getOpposite());
    }
    if (s.contains(Properties.AXIS)) {
      return switch (s.get(Properties.AXIS)) {
        case X -> List.of(Direction.WEST, Direction.EAST);
        case Y -> List.of(Direction.DOWN, Direction.UP);
        case Z -> List.of(Direction.NORTH, Direction.SOUTH);
      };
    }
    return List.of(Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP);
  }

  private boolean isSolidSupport(ClientWorld world, BlockPos pos) {
    BlockState s = world.getBlockState(pos);
    return !s.isAir() && !s.isReplaceable();
  }

  private boolean touchesContainer(ClientWorld world, BlockPos pos) {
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
