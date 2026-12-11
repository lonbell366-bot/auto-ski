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
    int minAllowedY = (start.getY() >= buildLayerY + 1) ? (buildLayerY + 1) : (buildLayerY - 1);

    PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
    Map<BlockPos, Double> bestG = new HashMap<>();
    Node startNode = new Node(start, 0.0, Math.sqrt(start.getSquaredDistance(target)), null);
    open.add(startNode);
    bestG.put(start, 0.0);

    Node bestCandidate = null;
    double bestCandidateScore = Double.MAX_VALUE;

    int steps = 0;
    while (!open.isEmpty() && steps++ < 2200) {
      Node cur = open.poll();
      if (!cur.pos.equals(target) && !cur.pos.up().equals(target)) {
        double d2 = cur.pos.getSquaredDistance(target);
        if (isIdealStandPos(cur.pos, target, reqLook, full3D)) {
          return smoothPath(world, rebuild(cur));
        }
        if (d2 >= 1.0 && d2 <= 10.5) {
          double sc = Math.sqrt(d2) + standDirPenalty(cur.pos, target, reqLook, full3D);
          if (sc < bestCandidateScore) {
            bestCandidateScore = sc;
            bestCandidate = cur;
          }
        }
      }

      for (BlockPos nxt : neighbors(world, cur.pos, minAllowedY)) {
        if (nxt.equals(target) || nxt.up().equals(target)) continue;
        double cost = Math.sqrt(cur.pos.getSquaredDistance(nxt));
        if (isSlipperyIce(world, nxt.down())) cost += 1.8;
        if (coop != null && coop.isEnabled()) cost += coop.getAvoidancePenalty(nxt);
        double ng = cur.g + cost;
        if (ng < bestG.getOrDefault(nxt, Double.MAX_VALUE)) {
          bestG.put(nxt, ng);
          open.add(new Node(nxt, ng, ng + Math.sqrt(nxt.getSquaredDistance(target)), cur));
        }
      }
    }
    return bestCandidate != null ? smoothPath(world, rebuild(bestCandidate)) : List.of();
  }

  private boolean isIdealStandPos(BlockPos stand, BlockPos target, Direction reqLook, boolean full3D) {
    double dx = target.getX() - stand.getX();
    double dy = (target.getY() + 0.65) - (stand.getY() + 1.27);
    double dz = target.getZ() - stand.getZ();
    double horiz = Math.hypot(dx, dz);

    if (reqLook == null) {
      return horiz >= 1.0 && horiz <= 2.25 && Math.abs(target.getY() - stand.getY()) <= 2;
    }

    if (horiz > 3.1 || horiz < 1.0) return false;
    float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
    return AtbEasyPlace.doNaturalAnglesMatch(yaw, pitch, reqLook, full3D);
  }

  private double standDirPenalty(BlockPos stand, BlockPos target, Direction reqLook, boolean full3D) {
    if (reqLook == null) return 0.0;
    double dx = target.getX() - stand.getX();
    double dy = (target.getY() + 0.65) - (stand.getY() + 1.27);
    double dz = target.getZ() - stand.getZ();
    double horiz = Math.hypot(dx, dz);
    float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float pitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.max(0.1, horiz))));
    return AtbEasyPlace.doNaturalAnglesMatch(yaw, pitch, reqLook, full3D) ? 0.0 : 8.0;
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
      double px = -dz / dist * 0.28;
      double pz = dx / dist * 0.28;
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
    List<BlockPos> list = new ArrayList<>(12);
    int[][] dirs = {{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};
    for (int[] d : dirs) {
      int dx = d[0], dz = d[1];
      if (dx != 0 && dz != 0) {
        if (!canStand(w, p.add(dx, 0, 0)) || !canStand(w, p.add(0, 0, dz))) continue;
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
