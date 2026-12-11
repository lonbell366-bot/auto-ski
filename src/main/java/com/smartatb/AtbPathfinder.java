package com.smartatb;

import com.smartatb.AtbEatCoop.CoopSync;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.*;

public final class AtbPathfinder {

    private record Node(BlockPos pos, double g, double f, Node parent) {}

    public List<BlockPos> findPathToPlace(
        ClientWorld world, BlockPos start, BlockPos target, BlockState expectedState, int buildLayerY, CoopSync coop
    ) {
        Direction reqLook = expectedState != null ? AtbEasyPlace.getRequiredPlayerLookDir(expectedState) : null;
        int minAllowedY = (start.getY() >= buildLayerY + 1) ? (buildLayerY + 1) : (buildLayerY - 1);

        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
        Map<BlockPos, Double> bestG = new HashMap<>();
        Node startNode = new Node(start, 0.0, Math.sqrt(start.getSquaredDistance(target)), null);
        open.add(startNode);
        bestG.put(start, 0.0);

        Node closest = startNode;
        double closestScore = Double.MAX_VALUE;

        int steps = 0;
        while (!open.isEmpty() && steps++ < 2200) {
            Node cur = open.poll();
            double d2 = cur.pos.getSquaredDistance(target);

            if (!cur.pos.equals(target) && !cur.pos.up().equals(target)) {
                double facePen = facingStandPenalty(cur.pos, target, reqLook);
                double sc = Math.sqrt(d2) + facePen;
                if (sc < closestScore) {
                    closestScore = sc;
                    closest = cur;
                }
                if (d2 >= 1.5 && d2 <= 13.5 && facePen < 2.0) {
                    return rebuild(cur);
                }
            }

            for (BlockPos nxt : neighbors(world, cur.pos, minAllowedY)) {
                if (nxt.equals(target) || nxt.up().equals(target)) continue;
                double cost = Math.sqrt(cur.pos.getSquaredDistance(nxt));
                if (coop != null && coop.isEnabled()) cost += coop.getAvoidancePenalty(nxt);
                double ng = cur.g + cost;
                if (ng < bestG.getOrDefault(nxt, Double.MAX_VALUE)) {
                    bestG.put(nxt, ng);
                    open.add(new Node(nxt, ng, ng + Math.sqrt(nxt.getSquaredDistance(target)), cur));
                }
            }
        }
        return closest != startNode ? rebuild(closest) : List.of();
    }

    public List<BlockPos> findPathAdjacent(ClientWorld world, BlockPos start, BlockPos blockToClimb, CoopSync coop) {
        int minAllowedY = Math.min(start.getY(), blockToClimb.getY());
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
        Map<BlockPos, Double> bestG = new HashMap<>();
        Node startNode = new Node(start, 0.0, Math.sqrt(start.getSquaredDistance(blockToClimb)), null);
        open.add(startNode);
        bestG.put(start, 0.0);

        Node closest = startNode;
        double closestD2 = start.getSquaredDistance(blockToClimb);

        int steps = 0;
        while (!open.isEmpty() && steps++ < 1500) {
            Node cur = open.poll();
            double d2 = cur.pos.getSquaredDistance(blockToClimb);
            if (d2 < closestD2) { closestD2 = d2; closest = cur; }
            if (cur.pos.equals(blockToClimb.up())) return rebuild(cur);
            if (d2 <= 2.1 && Math.abs(cur.pos.getY() - blockToClimb.getY()) <= 1) return rebuild(cur);

            for (BlockPos nxt : neighbors(world, cur.pos, minAllowedY)) {
                double cost = Math.sqrt(cur.pos.getSquaredDistance(nxt));
                if (coop != null && coop.isEnabled()) cost += coop.getAvoidancePenalty(nxt);
                double ng = cur.g + cost;
                if (ng < bestG.getOrDefault(nxt, Double.MAX_VALUE)) {
                    bestG.put(nxt, ng);
                    open.add(new Node(nxt, ng, ng + Math.sqrt(nxt.getSquaredDistance(blockToClimb)), cur));
                }
            }
        }
        return closest != startNode ? rebuild(closest) : List.of();
    }

    private double facingStandPenalty(BlockPos stand, BlockPos target, Direction reqLook) {
        if (reqLook == null) return 0.0;
        int dx = target.getX() - stand.getX();
        int dy = target.getY() - (stand.getY() + 1);
        int dz = target.getZ() - stand.getZ();
        return switch (reqLook) {
            case EAST  -> (dx >= 2 && Math.abs(dx) >= Math.abs(dz)) ? 0.0 : 5.0;
            case WEST  -> (dx <= -2 && Math.abs(dx) >= Math.abs(dz)) ? 0.0 : 5.0;
            case SOUTH -> (dz >= 2 && Math.abs(dz) >= Math.abs(dx)) ? 0.0 : 5.0;
            case NORTH -> (dz <= -2 && Math.abs(dz) >= Math.abs(dx)) ? 0.0 : 5.0;
            case DOWN  -> (dy < 0) ? 0.0 : 5.0;
            case UP    -> (dy > 0) ? 0.0 : 5.0;
        };
    }

    private List<BlockPos> rebuild(Node end) {
        LinkedList<BlockPos> path = new LinkedList<>();
        for (Node n = end; n != null; n = n.parent) path.addFirst(n.pos);
        return path;
    }

    private List<BlockPos> neighbors(ClientWorld w, BlockPos p, int minAllowedY) {
        List<BlockPos> list = new ArrayList<>(12);
        int[][] dirs = {{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};
        for (int[] d : dirs) {
            int dx = d[0], dz = d[1];
            if (dx != 0 && dz != 0) {
                BlockPos s1 = p.add(dx, 0, 0), s2 = p.add(0, 0, dz);
                if (!canStand(w, s1) || !canStand(w, s2)) continue;
            }
            BlockPos flat = p.add(dx, 0, dz);
            if (flat.getY() >= minAllowedY && canStand(w, flat)) { list.add(flat); continue; }
            BlockPos up = p.add(dx, 1, dz);
            if (up.getY() >= minAllowedY && isPassable(w, p.up(2)) && canStand(w, up)) { list.add(up); continue; }
            BlockPos dn = p.add(dx, -1, dz);
            if (dn.getY() >= minAllowedY && canStand(w, dn)) { list.add(dn); }
        }
        return list;
    }

    private boolean canStand(ClientWorld w, BlockPos feet) {
        if (!hasFloor(w, feet.down()) || !isPassable(w, feet) || !isPassable(w, feet.up())) return false;
        BlockState fl = w.getBlockState(feet.down());
        return !fl.isOf(Blocks.LAVA) && !fl.isOf(Blocks.MAGMA_BLOCK) && !fl.isOf(Blocks.CACTUS) && !fl.isOf(Blocks.CAMPFIRE);
    }

    private boolean hasFloor(ClientWorld w, BlockPos p) {
        BlockState s = w.getBlockState(p);
        return !s.isAir() && !s.getCollisionShape(w, p).isEmpty();
    }

    private boolean isPassable(ClientWorld w, BlockPos p) {
        BlockState s = w.getBlockState(p);
        return s.getCollisionShape(w, p).isEmpty() && !s.isOf(Blocks.LAVA);
    }
}
