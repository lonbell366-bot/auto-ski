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
        public double maxPlaceReach = 4.4;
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
            PLACE_BLOCK(110, 225, 155, 28),
            BREAK_WRONG_BLOCK(135, 280, 195, 36),
            SWITCH_HOTBAR(85, 195, 130, 24),
            INVENTORY_SWAP(140, 295, 205, 40),
            GUI_CLICK(165, 355, 240, 45),
            GUI_OPEN_WAIT(350, 700, 500, 85),
            GUI_CLOSE_WAIT(230, 500, 350, 65),
            CHAT_COMMAND(390, 820, 575, 100),
            ROTATE_RETARGET(50, 135, 85, 18),
            PATH_STEP_TURN(50, 130, 82, 18),
            SNEAK_TOGGLE(55, 135, 88, 18),
            JUMP_ACTION(110, 225, 155, 26),
            EAT_REACT(130, 265, 188, 34),
            COOP_SYNC_POLL(200, 380, 280, 40);

            final long minMs, maxMs;
            final double meanMs, stdDevMs;

            ActionType(long minMs, long maxMs, double meanMs, double stdDevMs) {
                this.minMs = minMs;
                this.maxMs = maxMs;
                this.meanMs = meanMs;
                this.stdDevMs = stdDevMs;
            }
        }

        private final Map<ActionType, Long> nextAllowedTime = new EnumMap<>(ActionType.class);
        private int actionsSincePause = 0;
        private int nextPauseThreshold = randomBetween(36, 72);
        private long globalPauseUntil = 0L;

        public boolean canAct(ActionType type) {
            long now = System.currentTimeMillis();
            if (now < globalPauseUntil) return false;
            return now >= nextAllowedTime.getOrDefault(type, 0L);
        }

        public void markActed(ActionType type) {
            long now = System.currentTimeMillis();
            long delay = sampleGaussian(type.minMs, type.maxMs, type.meanMs, type.stdDevMs);
            double jitter = 1.0 + ThreadLocalRandom.current().nextDouble(-0.08, 0.14);
            long finalDelay = Math.max(type.minMs, Math.round(delay * jitter));
            nextAllowedTime.put(type, now + finalDelay);

            if (type == ActionType.PLACE_BLOCK || type == ActionType.BREAK_WRONG_BLOCK || type == ActionType.GUI_CLICK) {
                actionsSincePause++;
                if (actionsSincePause >= nextPauseThreshold) {
                    actionsSincePause = 0;
                    nextPauseThreshold = randomBetween(36, 72);
                    long microPause = sampleGaussian(700, 1950, 1200, 310);
                    globalPauseUntil = Math.max(globalPauseUntil, now + microPause);
                }
            }
        }

        public boolean isInMicroPause() {
            return System.currentTimeMillis() < globalPauseUntil;
        }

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
            double x = supportPos.getX() + 0.5;
            double y = supportPos.getY() + 0.5;
            double z = supportPos.getZ() + 0.5;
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
            double dx = hitPoint.x - eye.x;
            double dy = hitPoint.y - eye.y;
            double dz = hitPoint.z - eye.z;
            double horiz = Math.sqrt(dx * dx + dz * dz);

            float desiredYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            float desiredPitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
            aimAngles(player, desiredYaw, desiredPitch, delayEngine);
        }

        public void aimAngles(ClientPlayerEntity player, float desiredYaw, float desiredPitch, HumanDelay delayEngine) {
            desiredPitch = MathHelper.clamp(desiredPitch, -89.2f, 89.2f);
            float deltaYaw = MathHelper.wrapDegrees(desiredYaw - player.getYaw());
            float deltaPitch = desiredPitch - player.getPitch();
            float angularDist = (float) Math.hypot(deltaYaw, deltaPitch);

            if (angularDist < 1.1f) {
                active = false;
                return;
            }

            this.startYaw = player.getYaw();
            this.startPitch = player.getPitch();
            this.targetYaw = this.startYaw + deltaYaw;
            this.targetPitch = desiredPitch;

            ThreadLocalRandom rng = ThreadLocalRandom.current();
            float curveBias = (float) rng.nextDouble(-0.16, 0.16) * angularDist;
            this.ctrlYaw = startYaw + deltaYaw * (float) rng.nextDouble(0.40, 0.60) + curveBias * 0.28f;
            this.ctrlPitch = MathHelper.clamp(
                startPitch + deltaPitch * (float) rng.nextDouble(0.38, 0.62) + curveBias * 0.16f,
                -89.2f, 89.2f
            );

            long baseMs = Math.round(85 + angularDist * rng.nextDouble(1.4, 2.4));
            this.animDurationMs = HumanDelay.sampleGaussian(
                Math.max(75, baseMs - 35),
                Math.min(480, baseMs + 80),
                baseMs,
                28.0
            );
            this.animStartMs = System.currentTimeMillis();
            this.active = true;
            delayEngine.markActed(HumanDelay.ActionType.ROTATE_RETARGET);
        }

        public void tick(MinecraftClient client) {
            if (!active || client.player == null) return;
            long elapsed = System.currentTimeMillis() - animStartMs;
            float t = MathHelper.clamp((float) elapsed / (float) Math.max(1L, animDurationMs), 0f, 1f);
            float e = t * t * (3f - 2f * t);
            float inv = 1f - e;

            float desiredYaw = inv * inv * startYaw + 2f * inv * e * ctrlYaw + e * e * targetYaw;
            float desiredPitch = inv * inv * startPitch + 2f * inv * e * ctrlPitch + e * e * targetPitch;

            double sens = client.options.getMouseSensitivity().getValue();
            double f = sens * 0.6 + 0.2;
            double gcd = f * f * f * 1.2;

            float snappedYaw = (float) (Math.round((desiredYaw - client.player.getYaw()) / gcd) * gcd);
            float snappedPitch = (float) (Math.round((desiredPitch - client.player.getPitch()) / gcd) * gcd);

            client.player.setYaw(client.player.getYaw() + snappedYaw);
            client.player.setPitch(MathHelper.clamp(client.player.getPitch() + snappedPitch, -90.0f, 90.0f));

            if (t >= 1.0f) active = false;
        }

        public BlockHitResult verifyLegitRaycast(MinecraftClient client, BlockPos supportPos, Direction expectedFace, double maxReach) {
            if (client.player == null || client.world == null) return null;

            if (client.crosshairTarget instanceof BlockHitResult ch
                && ch.getType() == HitResult.Type.BLOCK
                && ch.getBlockPos().equals(supportPos)
                && ch.getSide() == expectedFace) {
                return ch;
            }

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
        public static int getSelectedSlot(PlayerInventory inv) { return inv.getSelectedSlot(); }
        public static void setSelectedSlot(PlayerInventory inv, int slot) { inv.setSelectedSlot(slot); }

        public static int countItem(PlayerInventory inv, Item target) {
            int total = 0;
            for (int i = 0; i < 36; i++) {
                ItemStack s = inv.getStack(i);
                if (!s.isEmpty() && s.isOf(target)) total += s.getCount();
            }
            return total;
        }

        public static int countEmptySlots(PlayerInventory inv) {
            int empty = 0;
            for (int i = 0; i < 36; i++) {
                if (inv.getStack(i).isEmpty()) empty++;
            }
            return empty;
        }

        public static boolean hasItemAnywhere(PlayerInventory inv, Item target) {
            return countItem(inv, target) > 0;
        }

        public static boolean ensureItemInMainHand(MinecraftClient client, Item target, int preferredHotbarSlot, HumanDelay delay) {
            ClientPlayerEntity player = client.player;
            if (player == null || client.interactionManager == null) return false;
            if (player.getMainHandStack().isOf(target)) return true;

            PlayerInventory inv = player.getInventory();
            for (int i = 0; i < 9; i++) {
                if (inv.getStack(i).isOf(target)) {
                    if (!delay.canAct(HumanDelay.ActionType.SWITCH_HOTBAR)) return false;
                    setSelectedSlot(inv, i);
                    delay.markActed(HumanDelay.ActionType.SWITCH_HOTBAR);
                    return true;
                }
            }

            int mainIdx = -1;
            for (int i = 9; i < 36; i++) {
                if (inv.getStack(i).isOf(target)) { mainIdx = i; break; }
            }
            if (mainIdx == -1 || !delay.canAct(HumanDelay.ActionType.INVENTORY_SWAP)) return false;

            int dest = pickSafeHotbarSlot(inv, preferredHotbarSlot, target);
            client.interactionManager.clickSlot(
                player.playerScreenHandler.syncId, mainIdx, dest, SlotActionType.SWAP, player
            );
            delay.markActed(HumanDelay.ActionType.INVENTORY_SWAP);
            if (getSelectedSlot(inv) != dest) setSelectedSlot(inv, dest);
            return player.getMainHandStack().isOf(target);
        }

        private static int pickSafeHotbarSlot(PlayerInventory inv, int preferred, Item incoming) {
            int clamped = Math.max(0, Math.min(8, preferred));
            if (isSafeSlot(inv.getStack(clamped), incoming)) return clamped;
            for (int i = 8; i >= 0; i--) if (inv.getStack(i).isEmpty()) return i;
            for (int i = 8; i >= 0; i--) if (isSafeSlot(inv.getStack(i), incoming)) return i;
            return clamped;
        }

        private static boolean isSafeSlot(ItemStack s, Item incoming) {
            if (s.isEmpty() || s.isOf(incoming)) return true;
            if (s.isOf(Items.COOKED_BEEF) || s.isOf(Items.TOTEM_OF_UNDYING)) return false;
            return s.getMaxDamage() == 0;
        }
    }
        }
