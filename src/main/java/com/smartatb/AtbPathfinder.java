package com.smartatb;

import com.smartatb.AtbEatCoop.CoopSync;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.*;

public final class AtbPathfinder {

  private record Node(BlockPos pos, double g, double f, Node parent) {}

  public List<BlockPos> findPathToPlace(
    ClientWorld world, ClientPlayerEntity player, BlockPos start, BlockPos target,
    BlockState expectedState, int buildLayerY, CoopSync coop
  ) {
    Direction reqLook = expectedState != null ? AtbEasyPlace.getRequiredPlayerLookDir(expectedState) : null;
    boolean startOnTop = start.getY() >= buildLayerY + 1;

    if (reqLook == null) {
      int minY = startOnTop ? (buildLayerY + 1) : Math.min(start.getY(), buildLayerY);
      return searchPath(world, player, start, target, expectedState, minY, buildLayerY, coop, false);
    }

    if (startOnTop && reqLook != Direction.UP) {
      List<BlockPos> onTop = searchPath(world, player, start, target, expectedState, buildLayerY + 1, buildLayerY, coop, true);
      if (!onTop.isEmpty()) return onTop;
    }

    int floorMinY = (reqLook == Direction.UP) ? (target.getY() - 2) : Math.min(start.getY(), buildLayerY);
    List<BlockPos> legitFloor = searchPath(world, player, start, target, expectedState, floorMinY, buildLayerY, coop, true);
    if (!legitFloor.isEmpty()) return legitFloor;

    return List.of();
  }

  private List<BlockPos> searchPath(
    ClientWorld world, ClientPlayerEntity player, BlockPos start, BlockPos target,
    BlockState expectedState, int minAllowedY, int buildLayerY, CoopSync coop, boolean requireNaturalHit
  ) {
    PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
    Map<BlockPos, Double> bestG = new HashMap<>();
    Node startNode = new Node(start, 0.0, Math.sqrt(start.getSquaredDistance(target)), null);
    open.add(startNode);
    bestG.put(start, 0.0);

    Node bestAnyInReach = null;
    double bestAnyD2 = Double.MAX_VALUE;
    Node closestOverall = startNode;
    double closestD2 = start.getSquaredDistance(target);
    boolean hasDir = expectedState != null && AtbEasyPlace.getRequiredPlayerLookDir(expectedState) != null;
    double reachCheck = Math.max(4.15, AtbCore.Config.get().maxPlaceReach);

    int steps = 0;
    while (!open.isEmpty() && steps++ < 2600) {
      Node cur = open.poll();
      double d2 = cur.pos.getSquaredDistance(target);

      if (cur != startNode && !cur.pos.equals(target) && !cur.pos.up().equals(target)) {
        if (d2 < closestD2) { closestD2 = d2; closestOverall = cur; }

        if (d2 >= 1.0 && d2 <= 17.6 && Math.abs(cur.pos.getY() - target.getY()) <= 2) {
          if (player != null && expectedState != null
            && AtbEasyPlace.canPlaceNaturallyFromStand(world, player, cur.pos, target, expectedState, reachCheck)) {
            return smoothPath(world, rebuild(cur));
          }
          if (!hasDir && d2 <= 9.5) {
            return smoothPath(world, rebuild(cur));
          }
          if (d2 < bestAnyD2) { bestAnyD2 = d2; bestAnyInReach = cur; }
        }
      }

      for (BlockPos nxt : neighbors(world, cur.pos, minAllowedY)) {
        if (nxt.equals(target) || nxt.up().equals(target)) continue;
        double cost = Math.sqrt(cur.pos.getSquaredDistance(nxt));
        if (nxt.getY() < buildLayerY + 1) cost += (hasDir ? 1.5 : 6.0);
        if (isSlipperyIce(world, nxt.down())) cost += 1.2;
        if (coop != null && coop.isEnabled()) cost += coop.getAvoidancePenalty(nxt);

        double ng = cur.g + cost;
        if (ng < bestG.getOrDefault(nxt, Double.MAX_VALUE)) {
          bestG.put(nxt, ng);
          open.add(new Node(nxt, ng, ng + Math.sqrt(nxt.getSquaredDistance(target)), cur));
        }
      }
    }
    if (requireNaturalHit) return List.of();
    if (bestAnyInReach != null) return smoothPath(world, rebuild(bestAnyInReach));
    return closestOverall != startNode ? smoothPath(world, rebuild(closestOverall)) : List.of();
  }

  public List<BlockPos> findPathToTopOf(ClientWorld world, BlockPos start, BlockPos blockToClimb, CoopSync coop) {
    BlockPos goal = blockToClimb.up();
    int minAllowedY = Math.min(start.getY(), blockToClimb.getY());
    PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
    Map<BlockPos, Double> bestG = new HashMap<>();
    Node startNode = new Node(start, 0.0, Math.sqrt(start.getSquaredDistance(goal)), null);
    open.add(startNode);
    bestG.put(start, 0.0);

    Node closest = startNode;
    double closestD2 = start.getSquaredDistance(goal);

    int steps = 0;
    while (!open.isEmpty() && steps++ < 1500) {
      Node cur = open.poll();
      if (cur.pos.equals(goal)) return smoothPath(world, rebuild(cur));
      double d2 = cur.pos.getSquaredDistance(goal);
      if (d2 < closestD2) { closestD2 = d2; closest = cur; }

      for (BlockPos nxt : neighbors(world, cur.pos, minAllowedY)) {
        double cost = Math.sqrt(cur.pos.getSquaredDistance(nxt));
        if (coop != null && coop.isEnabled()) cost += coop.getAvoidancePenalty(nxt);
        double ng = cur.g + cost;
        if (ng < bestG.getOrDefault(nxt, Double.MAX_VALUE)) {
          bestG.put(nxt, ng);
          open.add(new Node(nxt, ng, ng + Math.sqrt(nxt.getSquaredDistance(goal)), cur));
        }
      }
    }
    return closest != startNode ? smoothPath(world, rebuild(closest)) : List.of();
  }

  private List<BlockPos> smoothPath(ClientWorld world, List<BlockPos> raw) {
    if (raw.size() <= 2) return raw;
    List<BlockPos> out = new ArrayList<>();
    int i = 0;
    out.add(raw.get(0));
    while (i < raw.size() - 1) {
      int farthest = i + 1;
      int maxLook = Math.min(raw.size() - 1, i + 8);
      for (int j = maxLook; j > i + 1; j--) {
        if (hasSafeFlatLine(world, raw.get(i), raw.get(j))) { farthest = j; break; }
      }
      out.add(raw.get(farthest));
      i = farthest;
    }
    return out;
  }

  private boolean hasSafeFlatLine(ClientWorld world, BlockPos a, BlockPos b) {
    if (a.getY() != b.getY()) return false;
    double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ(), dist = Math.hypot(dx, dz);
    int samples = Math.max(2, (int) Math.ceil(dist * 3.0));
    for (int s = 1; s < samples; s++) {
      double t = (double) s / samples;
      double x = a.getX() + 0.5 + dx * t, z = a.getZ() + 0.5 + dz * t;
      double px = -dz / dist * 0.25, pz = dx / dist * 0.25;
      if (!canStand(world, BlockPos.ofFloored(x, a.getY(), z))) return false;
      if (!canStand(world, BlockPos.ofFloored(x + px, a.getY(), z + pz))) return false;
      if (!canStand(world, BlockPos.ofFloored(x - px, a.getY(), z - pz))) return false;
    }
    return true;
  }

  private List<BlockPos> rebuild(Node end) {
    LinkedList<BlockPos> path = new LinkedList<>();
    for (Node n = end; n != null; n = n.parent) path.addFirst(n.pos);
    return path;
  }

  private List<BlockPos> neighbors(ClientWorld w, BlockPos p, int minAllowedY) {
    List<BlockPos> list = new ArrayList<>(16);
    int[][] dirs = {{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};
    for (int[] d : dirs) {
      int dx = d[0], dz = d[1];
      if (dx != 0 && dz != 0 && (!canStand(w, p.add(dx, 0, 0)) || !canStand(w, p.add(0, 0, dz)))) continue;
      BlockPos flat = p.add(dx, 0, dz);
      if (flat.getY() >= minAllowedY && canStand(w, flat)) { list.add(flat); continue; }
      BlockPos up = p.add(dx, 1, dz);
      if (up.getY() >= minAllowedY && isPassable(w, p.up(2)) && canStand(w, up)) { list.add(up); continue; }
      for (int drop = 1; drop <= 2; drop++) {
        BlockPos dn = p.add(dx, -drop, dz);
        if (dn.getY() >= minAllowedY && isPassable(w, p.add(dx, 0, dz)) && canStand(w, dn)) { list.add(dn); break; }
      }
    }
    return list;
  }

  private boolean canStand(ClientWorld w, BlockPos feet) {
    if (!hasFloor(w, feet.down()) || !isPassable(w, feet) || !isPassable(w, feet.up())) return false;
    BlockState fl = w.getBlockState(feet.down());
    return !fl.isOf(Blocks.LAVA) && !fl.isOf(Blocks.MAGMA_BLOCK) && !fl.isOf(Blocks.CACTUS) && !fl.isOf(Blocks.CAMPFIRE);
  }

  private boolean isSlipperyIce(ClientWorld w, BlockPos p) {
    BlockState s = w.getBlockState(p);
    return s.isOf(Blocks.ICE) || s.isOf(Blocks.PACKED_ICE) || s.isOf(Blocks.BLUE_ICE);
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
