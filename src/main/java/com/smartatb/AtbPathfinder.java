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
    boolean full3D = expectedState != null && AtbEasyPlace.needsFull3DLook(expectedState);
    int minAllowedY = Math.min(start.getY(), buildLayerY) - 2;

    PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
    Map<BlockPos, Double> bestG = new HashMap<>();
    Node startNode = new Node(start, 0.0, Math.sqrt(start.getSquaredDistance(target)), null);
    open.add(startNode);
    bestG.put(start, 0.0);

    Node bestInReach = null;
    double bestInReachScore = Double.MAX_VALUE;
    Node closestOverall = startNode;
    double closestOverallD2 = start.getSquaredDistance(target);

    int steps = 0;
    while (!open.isEmpty() && steps++ < 2600) {
      Node cur = open.poll();
      double d2 = cur.pos.getSquaredDistance(target);

      if (!cur.pos.equals(target) && !cur.pos.up().equals(target)) {
        if (cur != startNode && d2 < closestOverallD2) {
          closestOverallD2 = d2;
          closestOverall = cur;
        }
        if (cur != startNode && isIdealStandPos(cur.pos, target, reqLook, full3D)) {
          return smoothPath(world, rebuild(cur));
        }
        if (cur != startNode && d2 >= 1.0 && d2 <= 13.0) {
          double sc = Math.sqrt(d2) + standDirPenalty(cur.pos, target, reqLook, full3D);
          if (sc < bestInReachScore) {
            bestInReachScore = sc;
            bestInReach = cur;
          }
        }
      }

      for (BlockPos nxt : neighbors(world, cur.pos, minAllowedY)) {
        if (nxt.equals(target) || nxt.up().equals(target)) continue;
        double cost = Math.sqrt(cur.pos.getSquaredDistance(nxt));
        if (nxt.getY() < buildLayerY + 1) cost += 1.6;
        if (isSlipperyIce(world, nxt.down())) cost += 1.2;
        if (coop != null && coop.isEnabled()) cost += coop.getAvoidancePenalty(nxt);

        double ng = cur.g + cost;
        if (ng < bestG.getOrDefault(nxt, Double.MAX_VALUE)) {
          bestG.put(nxt, ng);
          open.add(new Node(nxt, ng, ng + Math.sqrt(nxt.getSquaredDistance(target)), cur));
        }
      }
    }

    if (bestInReach != null) return smoothPath(world, rebuild(bestInReach));
    if (closestOverall != startNode) return smoothPath(world, rebuild(closestOverall));
    return List.of();
  }

  private boolean isIdealStandPos(BlockPos stand, BlockPos target, Direction reqLook, boolean full3D) {
    double dx = target.getX() - stand.getX();
    double dy = (target.getY() + 0.5) - (stand.getY() + 1.27);
    double dz = target.getZ() - stand.getZ();
    double horiz = Math.hypot(dx, dz);

    if (reqLook == null) {
      return horiz >= 1.0 && horiz <= 2.65 && Math.abs(target.getY() - stand.getY()) <= 2;
    }

    if (horiz < 1.0 || horiz > 3.4) return false;
    float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
    return AtbEasyPlace.doNaturalAnglesMatch(yaw, pitch, reqLook, full3D);
  }

  private double standDirPenalty(BlockPos stand, BlockPos target, Direction reqLook, boolean full3D) {
    if (reqLook == null) return 0.0;
    double dx = target.getX() - stand.getX();
    double dy = (target.getY() + 0.5) - (stand.getY() + 1.27);
    double dz = target.getZ() - stand.getZ();
    double horiz = Math.hypot(dx, dz);
    float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float pitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.max(0.1, horiz))));
    return AtbEasyPlace.doNaturalAnglesMatch(yaw, pitch, reqLook, full3D) ? 0.0 : 9.0;
  }

  public List<BlockPos> findPathAdjacent(ClientWorld world, BlockPos start, BlockPos blockToClimb, CoopSync coop) {
    int minAllowedY = Math.min(start.getY(), blockToClimb.getY()) - 2;
    PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
    Map<BlockPos, Double> bestG = new HashMap<>();
    Node startNode = new Node(start, 0.0, Math.sqrt(start.getSquaredDistance(blockToClimb)), null);
    open.add(startNode);
    bestG.put(start, 0.0);

    Node closest = startNode;
    double closestD2 = start.getSquaredDistance(blockToClimb);

    int steps = 0;
    while (!open.isEmpty() && steps++ < 1600) {
      Node cur = open.poll();
      double d2 = cur.pos.getSquaredDistance(blockToClimb);
      if (d2 < closestD2) { closestD2 = d2; closest = cur; }
      if (cur.pos.equals(blockToClimb.up())) return smoothPath(world, rebuild(cur));
      if (d2 <= 2.1 && Math.abs(cur.pos.getY() - blockToClimb.getY()) <= 1) return smoothPath(world, rebuild(cur));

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
        if (hasSafeFlatLine(world, raw.get(i), raw.get(j))) {
          farthest = j;
          break;
        }
      }
      out.add(raw.get(farthest));
      i = farthest;
    }
    return out;
  }

  private boolean hasSafeFlatLine(ClientWorld world, BlockPos a, BlockPos b) {
    if (a.getY() != b.getY()) return false;
    double dx = b.getX() - a.getX();
    double dz = b.getZ() - a.getZ();
    double dist = Math.hypot(dx, dz);
    int samples = Math.max(2, (int) Math.ceil(dist * 3.0));
    for (int s = 1; s < samples; s++) {
      double t = (double) s / samples;
      double x = a.getX() + 0.5 + dx * t;
      double z = a.getZ() + 0.5 + dz * t;
      double px = -dz / dist * 0.25;
      double pz = dx / dist * 0.25;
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
      if (dx != 0 && dz != 0) {
        if (!isPassable(w, p.add(dx, 0, 0)) || !isPassable(w, p.add(0, 0, dz))) continue;
      }
      BlockPos flat = p.add(dx, 0, dz);
      if (flat.getY() >= minAllowedY && canStand(w, flat)) { list.add(flat); continue; }
      BlockPos up = p.add(dx, 1, dz);
      if (up.getY() >= minAllowedY && isPassable(w, p.up(2)) && canStand(w, up)) { list.add(up); continue; }
      for (int drop = 1; drop <= 2; drop++) {
        BlockPos dn = p.add(dx, -drop, dz);
        if (dn.getY() >= minAllowedY && isPassable(w, p.add(dx, 0, dz)) && canStand(w, dn)) {
          list.add(dn);
          break;
        }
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
