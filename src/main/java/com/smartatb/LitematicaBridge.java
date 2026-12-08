package com.smartatb;

import com.smartatb.AtbSchem.LayerPlanner;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;

import java.lang.reflect.Method;
import java.util.*;

public final class LitematicaBridge {

    public record SyncedSchematic(String signature, String displayName, Map<BlockPos, BlockState> worldBlocks) {}
    public record SchematicHit(BlockPos pos, BlockState state) {}

    private static boolean checkedAvailable = false;
    private static boolean available = false;
    private static Method getSchematicWorldMethod;
    private static Method getPlacementManagerMethod;

    private LitematicaBridge() {}

    public static boolean isLitematicaInstalled() {
        if (!checkedAvailable) {
            checkedAvailable = true;
            try {
                Class<?> worldHandler = Class.forName("fi.dy.masa.litematica.world.SchematicWorldHandler");
                getSchematicWorldMethod = worldHandler.getMethod("getSchematicWorld");
                Class<?> dataManager = Class.forName("fi.dy.masa.litematica.data.DataManager");
                getPlacementManagerMethod = dataManager.getMethod("getSchematicPlacementManager");
                available = true;
            } catch (Throwable ignored) {
                available = false;
            }
        }
        return available;
    }

    public static BlockView getSchematicWorld() {
        if (!isLitematicaInstalled()) return null;
        try {
            Object raw = getSchematicWorldMethod.invoke(null);
            return (raw instanceof BlockView bv) ? bv : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Optional<SchematicHit> raycastSchematicTarget(MinecraftClient client, LayerPlanner planner, double maxReach) {
        if (client.player == null || client.world == null) return Optional.empty();
        BlockView schemWorld = getSchematicWorld();

        Vec3d eye = client.player.getEyePos();
        Vec3d look = client.player.getRotationVec(1.0f);
        BlockPos.Mutable mut = new BlockPos.Mutable();
        BlockPos lastChecked = null;

        for (double dist = 0.5; dist <= maxReach; dist += 0.08) {
            double px = eye.x + look.x * dist;
            double py = eye.y + look.y * dist;
            double pz = eye.z + look.z * dist;
            mut.set(Math.floor(px), Math.floor(py), Math.floor(pz));
            if (mut.equals(lastChecked)) continue;
            lastChecked = mut.toImmutable();

            BlockState real = client.world.getBlockState(mut);
            BlockState expected = null;
            if (schemWorld != null) {
                BlockState st = schemWorld.getBlockState(mut);
                if (st != null && !st.isAir()) expected = st;
            }
            if (expected == null && planner != null && planner.isLoaded()) {
                Optional<LayerPlanner.Entry> e = planner.getAt(lastChecked);
                if (e.isPresent()) expected = e.get().state();
            }

            if (expected != null && !LayerPlanner.isMatch(real, expected) && (real.isAir() || real.isReplaceable())) {
                return Optional.of(new SchematicHit(lastChecked, expected));
            }
            if (!real.isAir() && !real.isReplaceable()) {
                break;
            }
        }
        return Optional.empty();
    }

    public static Optional<SyncedSchematic> readActiveSchematic(MinecraftClient client) {
        if (!isLitematicaInstalled() || client.player == null || client.world == null) return Optional.empty();
        try {
            BlockView schemWorld = getSchematicWorld();
            if (schemWorld == null) return Optional.empty();
            Object manager = getPlacementManagerMethod.invoke(null);
            if (manager == null) return Optional.empty();
            List<?> placements = invokeList(manager, "getAllSchematicsPlacements");
            if (placements == null || placements.isEmpty()) return Optional.empty();

            Map<BlockPos, BlockState> blocks = new HashMap<>();
            StringBuilder sig = new StringBuilder();
            String firstName = null;
            List<BlockPos[]> boxes = new ArrayList<>();

            for (Object p : placements) {
                if (!invokeBool(p, "isEnabled", true)) continue;
                String name = invokeString(p, "getName", "Litematica");
                if (firstName == null) firstName = name;
                BlockPos origin = invokeBlockPos(p, "getOrigin");
                sig.append(name).append('@')
                   .append(origin != null ? origin.toShortString() : "0,0,0").append(';');
                extractPlacementBoxes(p, boxes);
            }
            if (sig.isEmpty()) return Optional.empty();

            BlockPos.Mutable mut = new BlockPos.Mutable();
            int scanned = 0;
            for (BlockPos[] box : boxes) {
                int minX = Math.min(box[0].getX(), box[1].getX());
                int minY = Math.min(box[0].getY(), box[1].getY());
                int minZ = Math.min(box[0].getZ(), box[1].getZ());
                int maxX = Math.max(box[0].getX(), box[1].getX());
                int maxY = Math.max(box[0].getY(), box[1].getY());
                int maxZ = Math.max(box[0].getZ(), box[1].getZ());
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        for (int x = minX; x <= maxX; x++) {
                            if (++scanned > 2_500_000) break;
                            mut.set(x, y, z);
                            BlockState st = schemWorld.getBlockState(mut);
                            if (st != null && !st.isAir()) blocks.put(mut.toImmutable(), st);
                        }
                    }
                }
            }

            if (blocks.isEmpty()) {
                BlockPos c = client.player.getBlockPos();
                int r = 48;
                int minY = Math.max(client.world.getBottomY(), c.getY() - 32);
                int maxY = Math.min(client.world.getBottomY() + client.world.getHeight() - 1, c.getY() + 64);
                for (int y = minY; y <= maxY; y++) {
                    for (int z = c.getZ() - r; z <= c.getZ() + r; z++) {
                        for (int x = c.getX() - r; x <= c.getX() + r; x++) {
                            mut.set(x, y, z);
                            BlockState st = schemWorld.getBlockState(mut);
                            if (st != null && !st.isAir()) blocks.put(mut.toImmutable(), st);
                        }
                    }
                }
            }

            if (blocks.isEmpty()) return Optional.empty();
            return Optional.of(new SyncedSchematic(sig.toString(), firstName != null ? firstName : "Litematica", blocks));
        } catch (Throwable ignored) {
            return Optional.empty();
        }
    }

    private static void extractPlacementBoxes(Object placement, List<BlockPos[]> out) {
        for (String mName : new String[]{"getEclosingBox", "getEnclosingBox"}) {
            try {
                Object box = placement.getClass().getMethod(mName).invoke(placement);
                if (addBoxObject(box, out)) return;
            } catch (Throwable ignored) {}
        }
        try {
            Object res = placement.getClass().getMethod("getAllSubRegionBoxes").invoke(placement);
            if (res instanceof Collection<?> col) {
                for (Object b : col) addBoxObject(b, out);
            } else if (res instanceof Map<?, ?> map) {
                for (Object b : map.values()) addBoxObject(b, out);
            }
        } catch (Throwable ignored) {}
    }

    private static boolean addBoxObject(Object box, List<BlockPos[]> out) {
        if (box == null) return false;
        BlockPos p1 = invokeBlockPos(box, "getPos1");
        BlockPos p2 = invokeBlockPos(box, "getPos2");
        if (p1 != null && p2 != null) {
            out.add(new BlockPos[]{p1, p2});
            return true;
        }
        return false;
    }

    private static List<?> invokeList(Object obj, String name) {
        try {
            Object r = obj.getClass().getMethod(name).invoke(obj);
            if (r instanceof List<?> l) return l;
            if (r instanceof Collection<?> c) return new ArrayList<>(c);
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean invokeBool(Object obj, String name, boolean def) {
        try {
            Object r = obj.getClass().getMethod(name).invoke(obj);
            if (r instanceof Boolean b) return b;
        } catch (Throwable ignored) {}
        return def;
    }

    private static String invokeString(Object obj, String name, String def) {
        try {
            Object r = obj.getClass().getMethod(name).invoke(obj);
            if (r instanceof String s && !s.isBlank()) return s;
        } catch (Throwable ignored) {}
        return def;
    }

    private static BlockPos invokeBlockPos(Object obj, String name) {
        try {
            Object r = obj.getClass().getMethod(name).invoke(obj);
            if (r instanceof BlockPos p) return p;
        } catch (Throwable ignored) {}
        return null;
    }
}
