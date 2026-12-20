package com.smartatb;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

public final class AtbCore {

  private AtbCore() {}

  public static final class Config {
    private static final Config INSTANCE = new Config();

    public boolean sneakBeforePlace = true;
    public boolean cornerStepUpPerLayer = true;
    public boolean showCyanBeam = true;
    public boolean safeWalk = true;
    public boolean verifyServerBlockState = true;
    public double closePlaceReach = 3.4;
    public double maxPlaceReach = 4.2;
    public int buildHotbarSlot = 7;

    public boolean easyPlaceEnabled = true;
    public boolean easyPlaceAutoPullFromInventory = true;
    public boolean easyPlaceSwapBackAfterManual = true;
    public boolean easyPlaceAlignFacing = true;

    public boolean autoOrderRestockEnabled = true;
    public String orderCommand = "order";
    public int orderMinFreeSlotsToKeep = 2;

    public boolean autoSellBucketsEnabled = true;
    public String sellCommand = "sell";
    public int emptyBucketSellThreshold = 8;

    public boolean autoEatEnabled = true;
    public int autoEatHungerThreshold = 6;
    public int autoEatStopThreshold = 18;
    public int foodHotbarSlot = 8;

    public boolean coopEnabled = false;
    public boolean coopIsHost = false;
    public String coopHostAddress = "127.0.0.1";
    public int coopPort = 25590;
    public int coopSectorIndex = 0;
    public int coopTotalWorkers = 1;

    public boolean showHud = true;

    private Config() {}
    public static Config get() { return INSTANCE; }
  }

  public static final class HumanDelay {
    public enum ActionType {
      PLACE_BLOCK(125, 240, 170, 28),
      AIM_SETTLE(45, 110, 70, 15),
      BREAK_WRONG_BLOCK(140, 280, 198, 36),
      SWITCH_HOTBAR(80, 185, 125, 22),
      INVENTORY_SWAP(140, 285, 200, 36),
      GUI_CLICK(165, 355, 240, 44),
      GUI_OPEN_WAIT(350, 700, 500, 82),
      GUI_CLOSE_WAIT(230, 490, 345, 62),
      CHAT_COMMAND(400, 820, 575, 98),
      ROTATE_RETARGET(45, 125, 78, 16),
      PATH_STEP_TURN(50, 130, 84, 16),
      SNEAK_TOGGLE(50, 125, 82, 16),
      JUMP_ACTION(110, 220, 152, 24),
      EAT_REACT(130, 260, 185, 32),
      COOP_SYNC_POLL(210, 390, 290, 42);

      final long minMs, maxMs;
      final double meanMs, stdDevMs;

      ActionType(long minMs, long maxMs, double meanMs, double stdDevMs) {
        this.minMs = minMs; this.maxMs = maxMs; this.meanMs = meanMs; this.stdDevMs = stdDevMs;
      }
    }

    private final Map<ActionType, Long> nextAllowedTime = new EnumMap<>(ActionType.class);
    private int actionsSincePause = 0;
    private int nextPauseThreshold = randomBetween(34, 68);
    private long globalPauseUntil = 0L;

    public boolean canAct(ActionType type) {
      long now = System.currentTimeMillis();
      if (now < globalPauseUntil) return false;
      return now >= nextAllowedTime.getOrDefault(type, 0L);
    }

    public void markActed(ActionType type) {
      long now = System.currentTimeMillis();
      long delay = sampleGaussian(type.minMs, type.maxMs, type.meanMs, type.stdDevMs);
      double jitter = 1.0 + ThreadLocalRandom.current().nextDouble(-0.09, 0.14);
      nextAllowedTime.put(type, now + Math.max(type.minMs, Math.round(delay * jitter)));

      if (type == ActionType.PLACE_BLOCK || type == ActionType.BREAK_WRONG_BLOCK || type == ActionType.GUI_CLICK) {
        if (++actionsSincePause >= nextPauseThreshold) {
          actionsSincePause = 0;
          nextPauseThreshold = randomBetween(34, 68);
          globalPauseUntil = Math.max(globalPauseUntil, now + sampleGaussian(780, 2100, 1320, 320));
        }
      }
    }

    public boolean isInMicroPause() { return System.currentTimeMillis() < globalPauseUntil; }

    public static long sampleGaussian(long min, long max, double mean, double stdDev) {
      double val = mean + ThreadLocalRandom.current().nextGaussian() * stdDev;
      return Math.max(min, Math.min(max, Math.round(val)));
    }

    public static int randomBetween(int min, int max) {
      return ThreadLocalRandom.current().nextInt(min, max + 1);
    }
  }

  public static final class LegitRotator {
    private float startYaw, startPitch, targetYaw, targetPitch, ctrlYaw, ctrlPitch;
    private long animStartMs = 0L, animDurationMs = 0L;
    private boolean active = false;

    public static Vec3d facePoint(BlockPos supportPos, Direction face, double u, double v) {
      double x = supportPos.getX() + 0.5, y = supportPos.getY() + 0.5, z = supportPos.getZ() + 0.5;
      switch (face) {
        case UP ->    { x = supportPos.getX() + u; y = supportPos.getY() + 1.0; z = supportPos.getZ() + v; }
        case DOWN ->  { x = supportPos.getX() + u; y = supportPos.getY();       z = supportPos.getZ() + v; }
        case NORTH -> { x = supportPos.getX() + u; y = supportPos.getY() + v;   z = supportPos.getZ(); }
        case SOUTH -> { x = supportPos.getX() + u; y = supportPos.getY() + v;   z = supportPos.getZ() + 1.0; }
        case WEST ->  { x = supportPos.getX();     y = supportPos.getY() + v;   z = supportPos.getZ() + u; }
        case EAST ->  { x = supportPos.getX() + 1.0; y = supportPos.getY() + v; z = supportPos.getZ() + u; }
      }
      return new Vec3d(x, y, z);
    }

    public void aimAt(ClientPlayerEntity player, Vec3d hitPoint, HumanDelay delayEngine) {
      Vec3d eye = player.getEyePos();
      double dx = hitPoint.x - eye.x, dy = hitPoint.y - eye.y, dz = hitPoint.z - eye.z;
      float desiredYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
      float desiredPitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
      aimAngles(player, desiredYaw, desiredPitch, delayEngine);
    }

    public void aimAngles(ClientPlayerEntity player, float desiredYaw, float desiredPitch, HumanDelay delayEngine) {
      desiredPitch = MathHelper.clamp(desiredPitch, -89.4f, 89.4f);
      float deltaYaw = MathHelper.wrapDegrees(desiredYaw - player.getYaw());
      float deltaPitch = desiredPitch - player.getPitch();
      float angularDist = (float) Math.hypot(deltaYaw, deltaPitch);
      if (angularDist < 0.25f) { active = false; return; }

      this.startYaw = player.getYaw();
      this.startPitch = player.getPitch();
      this.targetYaw = this.startYaw + deltaYaw;
      this.targetPitch = desiredPitch;

      ThreadLocalRandom rng = ThreadLocalRandom.current();
      float curveBias = (float) rng.nextDouble(-0.14, 0.14) * angularDist;
      this.ctrlYaw = startYaw + deltaYaw * (float) rng.nextDouble(0.40, 0.60) + curveBias * 0.24f;
      this.ctrlPitch = MathHelper.clamp(
        startPitch + deltaPitch * (float) rng.nextDouble(0.40, 0.60) + curveBias * 0.14f, -89.4f, 89.4f
      );

      long baseMs = Math.round(70 + angularDist * rng.nextDouble(1.2, 2.0));
      this.animDurationMs = HumanDelay.sampleGaussian(Math.max(60, baseMs - 28), Math.min(420, baseMs + 65), baseMs, 22.0);
      this.animStartMs = System.currentTimeMillis();
      this.active = true;
      delayEngine.markActed(HumanDelay.ActionType.ROTATE_RETARGET);
    }

    public void tick(MinecraftClient client) {
      if (!active || client.player == null) return;
      long elapsed = System.currentTimeMillis() - animStartMs;
      float t = MathHelper.clamp((float) elapsed / (float) Math.max(1L, animDurationMs), 0f, 1f);
      float e = t * t * (3f - 2f * t), inv = 1f - e;

      float desiredYaw = (t >= 1.0f) ? targetYaw : (inv * inv * startYaw + 2f * inv * e * ctrlYaw + e * e * targetYaw);
      float desiredPitch = (t >= 1.0f) ? targetPitch : (inv * inv * startPitch + 2f * inv * e * ctrlPitch + e * e * targetPitch);

      double sens = client.options.getMouseSensitivity().getValue();
      double f = sens * 0.6 + 0.2;
      double gcd = Math.max(0.01, f * f * f * 1.2);

      float rawDy = MathHelper.clamp(MathHelper.wrapDegrees(desiredYaw - client.player.getYaw()), -28.0f, 28.0f);
      float rawDp = MathHelper.clamp(desiredPitch - client.player.getPitch(), -24.0f, 24.0f);

      float snappedYaw = (float) (Math.round(rawDy / gcd) * gcd);
      float snappedPitch = (float) (Math.round(rawDp / gcd) * gcd);

      client.player.setYaw(client.player.getYaw() + snappedYaw);
      client.player.setPitch(MathHelper.clamp(client.player.getPitch() + snappedPitch, -90.0f, 90.0f));

      float remYaw = Math.abs(MathHelper.wrapDegrees(targetYaw - client.player.getYaw()));
      float remPitch = Math.abs(targetPitch - client.player.getPitch());
      if (t >= 1.0f && ((remYaw <= gcd + 0.35f && remPitch <= gcd + 0.35f) || elapsed > animDurationMs + 180L)) {
        active = false;
      }
    }

    public BlockHitResult verifyLegitRaycast(MinecraftClient client, BlockPos supportPos, Direction expectedFace, double maxReach) {
      if (client.player == null || client.world == null) return null;
      Vec3d start = client.player.getEyePos();
      Vec3d end = start.add(client.player.getRotationVec(1.0f).multiply(maxReach));
      BlockHitResult hit = client.world.raycast(new RaycastContext(
        start, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, client.player
      ));
      if (hit.getType() == HitResult.Type.BLOCK
        && hit.getBlockPos().equals(supportPos)
        && hit.getSide() == expectedFace) {
        return hit;
      }
      return null;
    }

    public boolean isRotating() { return active; }
    public void cancel() { active = false; }
  }

  public static final class InvHelper {
    private static int swapFailStreak = 0;

    public static int getSelectedSlot(PlayerInventory inv) { return inv.getSelectedSlot(); }
    public static void setSelectedSlot(PlayerInventory inv, int slot) { inv.setSelectedSlot(slot); }

    public static int countItem(PlayerInventory inv, Item target) {
      if (target == null || target == Items.AIR) return 0;
      int total = 0;
      for (int i = 0; i < 36; i++) {
        ItemStack s = inv.getStack(i);
        if (!s.isEmpty() && s.isOf(target)) total += s.getCount();
      }
      return total;
    }

    public static int countEmptySlots(PlayerInventory inv) {
      int empty = 0;
      for (int i = 0; i < 36; i++) if (inv.getStack(i).isEmpty()) empty++;
      return empty;
    }

    public static boolean hasItemAnywhere(PlayerInventory inv, Item target) { return countItem(inv, target) > 0; }

    public static boolean ensureItemInMainHand(MinecraftClient client, Item target, int preferredHotbarSlot, HumanDelay delay) {
      ClientPlayerEntity player = client.player;
      if (player == null || client.interactionManager == null || target == null || target == Items.AIR) return false;
      if (player.getMainHandStack().isOf(target)) { swapFailStreak = 0; return true; }

      PlayerInventory inv = player.getInventory();
      for (int i = 0; i < 9; i++) {
        if (inv.getStack(i).isOf(target)) {
          if (!delay.canAct(HumanDelay.ActionType.SWITCH_HOTBAR)) return false;
          setSelectedSlot(inv, i);
          delay.markActed(HumanDelay.ActionType.SWITCH_HOTBAR);
          swapFailStreak = 0;
          return true;
        }
      }

      if (player.currentScreenHandler != player.playerScreenHandler) return false;

      int handlerSlot = -1;
      int maxSlot = Math.min(36, player.playerScreenHandler.slots.size());
      for (int i = 9; i < maxSlot; i++) {
        ItemStack st = player.playerScreenHandler.getSlot(i).getStack();
        if (!st.isEmpty() && st.isOf(target)) { handlerSlot = i; break; }
      }
      if (handlerSlot == -1 || !delay.canAct(HumanDelay.ActionType.INVENTORY_SWAP)) return false;

      if (!player.playerScreenHandler.getCursorStack().isEmpty()) {
        for (int i = 9; i < 45 && i < player.playerScreenHandler.slots.size(); i++) {
          if (player.playerScreenHandler.getSlot(i).getStack().isEmpty()) {
            client.interactionManager.clickSlot(player.playerScreenHandler.syncId, i, 0, SlotActionType.PICKUP, player);
            delay.markActed(HumanDelay.ActionType.INVENTORY_SWAP);
            return false;
          }
        }
        return false;
      }

      int syncId = player.playerScreenHandler.syncId;
      int emptyHotbar = findEmptyHotbarSlot(inv);
      if (emptyHotbar != -1) {
        client.interactionManager.clickSlot(syncId, handlerSlot, 0, SlotActionType.QUICK_MOVE, player);
        delay.markActed(HumanDelay.ActionType.INVENTORY_SWAP);
        for (int i = 0; i < 9; i++) {
          if (inv.getStack(i).isOf(target)) { setSelectedSlot(inv, i); return true; }
        }
        return false;
      }

      int dest = pickSafeHotbarSlot(inv, preferredHotbarSlot, target);
      int destHandlerSlot = 36 + dest;
      if (swapFailStreak < 2) {
        client.interactionManager.clickSlot(syncId, handlerSlot, dest, SlotActionType.SWAP, player);
        swapFailStreak++;
      } else {
        client.interactionManager.clickSlot(syncId, handlerSlot, 0, SlotActionType.PICKUP, player);
        client.interactionManager.clickSlot(syncId, destHandlerSlot, 0, SlotActionType.PICKUP, player);
        client.interactionManager.clickSlot(syncId, handlerSlot, 0, SlotActionType.PICKUP, player);
        swapFailStreak = 0;
      }
      delay.markActed(HumanDelay.ActionType.INVENTORY_SWAP);
      setSelectedSlot(inv, dest);
      return player.getMainHandStack().isOf(target);
    }

    private static int findEmptyHotbarSlot(PlayerInventory inv) {
      for (int i = 0; i < 9; i++) if (inv.getStack(i).isEmpty()) return i;
      return -1;
    }

    private static int pickSafeHotbarSlot(PlayerInventory inv, int preferred, Item incoming) {
      int empty = findEmptyHotbarSlot(inv);
      if (empty != -1) return empty;
      int clamped = Math.max(0, Math.min(8, preferred));
      if (isSafeSlot(inv.getStack(clamped), incoming)) return clamped;
      for (int i = 8; i >= 0; i--) if (isSafeSlot(inv.getStack(i), incoming)) return i;
      return clamped;
    }

    private static boolean isSafeSlot(ItemStack s, Item incoming) {
      if (s.isEmpty() || s.isOf(incoming)) return true;
      if (s.isOf(Items.COOKED_BEEF) || s.isOf(Items.TOTEM_OF_UNDYING) || s.isOf(Items.WATER_BUCKET)) return false;
      return s.getMaxDamage() == 0;
    }
  }
}
