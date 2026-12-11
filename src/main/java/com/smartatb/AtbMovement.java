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

    public static void stepSmoothlyTo(
        MinecraftClient client, BlockPos node, LegitRotator rotator, HumanDelay delay
    ) {
        ClientPlayerEntity p = client.player;
        if (p == null) return;
        double dx = (node.getX() + 0.5) - p.getX();
        double dz = (node.getZ() + 0.5) - p.getZ();
        float desiredYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float yawDiff = Math.abs(MathHelper.wrapDegrees(desiredYaw - p.getYaw()));

        if (!rotator.isRotating() && yawDiff > 8.0f && delay.canAct(HumanDelay.ActionType.PATH_STEP_TURN)) {
            rotator.aimAngles(p, desiredYaw, 18.0f, delay);
            delay.markActed(HumanDelay.ActionType.PATH_STEP_TURN);
        }
        client.options.forwardKey.setPressed(yawDiff < 42.0f);
        if (Config.get().safeWalk) {
            client.options.sneakKey.setPressed(keepSafeWalk(client));
        }
        if (node.getY() > p.getBlockPos().getY() && p.isOnGround() && yawDiff < 35.0f
            && delay.canAct(HumanDelay.ActionType.JUMP_ACTION)) {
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
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        if (!rotator.isRotating() && Math.abs(MathHelper.wrapDegrees(yaw - p.getYaw())) > 8f) {
            rotator.aimAngles(p, yaw, 25f, delay);
        }
        client.options.forwardKey.setPressed(true);
        double horizDist = Math.hypot(dx, dz);
        if (horizDist <= 1.65 && p.isOnGround() && delay.canAct(HumanDelay.ActionType.JUMP_ACTION)) {
            p.jump();
            delay.markActed(HumanDelay.ActionType.JUMP_ACTION);
        }
    }

    public static void sneakTowardTargetEdge(MinecraftClient client, BlockPos targetPos, LegitRotator rotator, HumanDelay delay) {
        ClientPlayerEntity p = client.player;
        if (p == null) return;
        client.options.sneakKey.setPressed(true);
        double dx = (targetPos.getX() + 0.5) - p.getX();
        double dz = (targetPos.getZ() + 0.5) - p.getZ();
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        if (!rotator.isRotating() && Math.abs(MathHelper.wrapDegrees(yaw - p.getYaw())) > 10f) {
            rotator.aimAngles(p, yaw, 45f, delay);
        }
        client.options.forwardKey.setPressed(true);
    }

    public static boolean keepSafeWalk(MinecraftClient c) {
        if (!Config.get().safeWalk || c.player == null || c.world == null) return false;
        BlockPos below = c.player.getBlockPos().down();
        return c.world.getBlockState(below).getCollisionShape(c.world, below).isEmpty();
    }

    public static void stopMove(MinecraftClient c, boolean releaseSneak) {
        if (c == null || c.options == null) return;
        c.options.forwardKey.setPressed(false);
        if (releaseSneak && !keepSafeWalk(c)) {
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
