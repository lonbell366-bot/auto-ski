package com.smartatb;

import com.smartatb.AtbCore.InvHelper;
import com.smartatb.AtbEatCoop.CoopSync;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

public final class AtbSchem {

  private AtbSchem() {}

  public static final class SchematicModel {
    private final String name;
    private final Map<BlockPos, BlockState> relativeBlocks;
    private BlockPos origin = BlockPos.ORIGIN;

    public SchematicModel(String name, Map<BlockPos, BlockState> relativeBlocks) {
      this.name = name; this.relativeBlocks = new HashMap<>(relativeBlocks);
    }
    public String getName() { return name; }
    public void setOrigin(BlockPos origin) { this.origin = origin; }
    public int getTotalBlockCount() { return relativeBlocks.size(); }

    public Map<BlockPos, BlockState> toWorldBlocks() {
      Map<BlockPos, BlockState> out = new HashMap<>(relativeBlocks.size());
      for (Map.Entry<BlockPos, BlockState> e : relativeBlocks.entrySet()) out.put(e.getKey().add(origin), e.getValue());
      return out;
    }
  }

  public static final class SchematicLoader {
    public static SchematicModel load(Path file) throws IOException {
      return AtbSchemParser.load(file);
    }
  }

  public static final class LayerPlanner {
    public enum Phase { MAIN(0), FRAGILE(1), FLUID(2); final int prio; Phase(int p) { prio = p; } }
    public record Task(BlockPos pos, BlockState expected, Phase phase, boolean needsBreak) {}
    public record Entry(BlockPos pos, BlockState state) {}

    private final Map<Integer, List<BlockPos>> layers = new TreeMap<>();
    private final Map<BlockPos, BlockState> map = new HashMap<>();
    private final Map<BlockPos, Integer> failCounts = new HashMap<>();
    private final Map<BlockPos, Long> deferred = new HashMap<>();
    private int currentY = 0, maxY = 0;
    private String loadedName = "Chua load";

    public void load(String name, Map<BlockPos, BlockState> blocks, CoopSync coop) {
      layers.clear(); map.clear(); failCounts.clear(); deferred.clear();
      map.putAll(blocks); loadedName = name;
      int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
      for (BlockPos p : blocks.keySet()) {
        layers.computeIfAbsent(p.getY(), k -> new ArrayList<>()).add(p);
        minZ = Math.min(minZ, p.getZ()); maxZ = Math.max(maxZ, p.getZ());
      }
      if (!layers.isEmpty()) {
        currentY = layers.keySet().iterator().next();
        maxY = ((TreeMap<Integer, List<BlockPos>>) layers).lastKey();
        if (coop != null) coop.configureBounds(minZ, maxZ);
      }
    }

    public boolean isLoaded() { return !map.isEmpty(); }
    public String getLoadedName() { return loadedName; }
    public Optional<Entry> getAt(BlockPos pos) { BlockState s = map.get(pos); return s != null ? Optional.of(new Entry(pos, s)) : Optional.empty(); }

    public static Item getRequiredItem(BlockState expected, BlockState actual) {
      if (expected.isOf(Blocks.WATER)) return isStillFluid(expected) ? Items.WATER_BUCKET : Items.AIR;
      if (expected.isOf(Blocks.LAVA)) return isStillFluid(expected) ? Items.LAVA_BUCKET : Items.AIR;
      if (needsWaterBucketAction(actual, expected)) return Items.WATER_BUCKET;
      return expected.getBlock().asItem();
    }

    public static boolean isStillFluid(BlockState s) {
      if (s.contains(Properties.LEVEL_15)) return s.get(Properties.LEVEL_15) == 0;
      return s.getFluidState().isStill();
    }

    public static boolean needsWaterBucketAction(BlockState actual, BlockState expected) {
      if (expected.isOf(Blocks.WATER) && isStillFluid(expected)) return true;
      return expected.contains(Properties.WATERLOGGED) && expected.get(Properties.WATERLOGGED)
        && actual != null && actual.getBlock() == expected.getBlock()
        && actual.contains(Properties.WATERLOGGED) && !actual.get(Properties.WATERLOGGED);
    }

    public Optional<BlockPos> findNearestPlacedStandBlock(ClientWorld world, BlockPos playerPos, CoopSync coop) {
      BlockPos best = null; double bestD2 = Double.MAX_VALUE;
      for (BlockPos p : layers.getOrDefault(currentY, List.of())) {
        if (coop != null && coop.isEnabled() && !coop.isInMySector(p)) continue;
        BlockState act = world.getBlockState(p);
        if (act.isAir() || act.getCollisionShape(world, p).isEmpty()) continue;
        if (!world.getBlockState(p.up()).getCollisionShape(world, p.up()).isEmpty()) continue;
        if (!world.getBlockState(p.up(2)).getCollisionShape(world, p.up(2)).isEmpty()) continue;
        double d2 = p.getSquaredDistance(playerPos);
        if (d2 < bestD2) { bestD2 = d2; best = p; }
      }
      return Optional.ofNullable(best);
    }

    public Optional<Task> findNearestStepUpTask(ClientWorld world, BlockPos playerPos, PlayerInventory inv, CoopSync coop) {
      long now = System.currentTimeMillis();
      Task best = null; double bestScore = Double.MAX_VALUE;
      for (BlockPos p : layers.getOrDefault(currentY, List.of())) {
        if (coop != null && coop.isEnabled() && !coop.isInMySector(p)) continue;
        BlockState exp = map.get(p), act = world.getBlockState(p);
        if (isMatch(act, exp) || classify(exp, act) != Phase.MAIN || p.equals(playerPos) || p.equals(playerPos.up())) continue;
        Item item = getRequiredItem(exp, act);
        if (item == Items.AIR || !InvHelper.hasItemAnywhere(inv, item)) continue;
        boolean needsBreak = !act.isAir() && !act.isReplaceable() && !needsWaterBucketAction(act, exp);
        if (!needsBreak && !hasAnySupportNeighbor(world, p)) continue;
        double dirPen = (AtbEasyPlace.getRequiredPlayerLookDir(exp) != null) ? 4.0 : 0.0;
        double sc = Math.sqrt(p.getSquaredDistance(playerPos)) + dirPen + (deferred.getOrDefault(p, 0L) > now ? 15.0 : 0.0);
        if (sc < bestScore) { bestScore = sc; best = new Task(p, exp, Phase.MAIN, needsBreak); }
      }
      return Optional.ofNullable(best);
    }

    public Map<Item, Integer> computeMissingForCurrentLayer(ClientWorld world, PlayerInventory inv, CoopSync coop) {
      Map<Item, Integer> req = new LinkedHashMap<>();
      for (BlockPos pos : layers.getOrDefault(currentY, List.of())) {
        if (coop != null && coop.isEnabled() && !coop.isInMySector(pos)) continue;
        BlockState exp = map.get(pos), act = world.getBlockState(pos);
        if (isMatch(act, exp)) continue;
        Item item = getRequiredItem(exp, act);
        if (item != Items.AIR) req.merge(item, 1, Integer::sum);
      }
      Map<Item, Integer> missing = new LinkedHashMap<>();
      for (Map.Entry<Item, Integer> e : req.entrySet()) {
        int need = e.getValue() - InvHelper.countItem(inv, e.getKey());
        if (need > 0) missing.put(e.getKey(), need);
      }
      return missing;
    }

    public boolean isNearestUnfinishedMissingMaterial(ClientWorld world, BlockPos playerPos, PlayerInventory inv, CoopSync coop) {
      BlockPos nearest = null; double bestD2 = Double.MAX_VALUE;
      for (BlockPos pos : layers.getOrDefault(currentY, List.of())) {
        if (coop != null && coop.isEnabled() && !coop.isInMySector(pos)) continue;
        BlockState exp = map.get(pos), act = world.getBlockState(pos);
        if (isMatch(act, exp)) continue;
        double d2 = pos.getSquaredDistance(playerPos);
        if (d2 < bestD2) { bestD2 = d2; nearest = pos; }
      }
      if (nearest == null) return false;
      Item need = getRequiredItem(map.get(nearest), world.getBlockState(nearest));
      return need != Items.AIR && !InvHelper.hasItemAnywhere(inv, need);
    }

    public Optional<Task> selectNext(MinecraftClient client, ClientPlayerEntity player, CoopSync coop, AtbEasyPlace easyPlace) {
      ClientWorld world = client.world;
      PlayerInventory inv = player.getInventory();
      BlockPos playerPos = player.getBlockPos();
      long now = System.currentTimeMillis();

      while (currentY <= maxY) {
        List<Task> closeReady = new ArrayList<>(), walkReady = new ArrayList<>(), walkDelayed = new ArrayList<>();
        boolean unfinished = false;
        for (BlockPos pos : layers.getOrDefault(currentY, List.of())) {
          BlockState exp = map.get(pos), act = world.getBlockState(pos);
          if (isMatch(act, exp)) continue;
          unfinished = true;
          if (coop != null && coop.isEnabled() && !coop.canWorkOn(pos)) continue;
          Item item = getRequiredItem(exp, act);
          if (item == Items.AIR || !InvHelper.hasItemAnywhere(inv, item)) continue;
          boolean waterAction = needsWaterBucketAction(act, exp);
          boolean needsBreak = !waterAction && !act.isAir() && !act.isReplaceable();
          if (!needsBreak && !waterAction && !hasAnySupportNeighbor(world, pos)) continue;
          if (waterAction && act.isAir() && !hasAnySupportNeighbor(world, pos)) continue;

          Task t = new Task(pos, exp, classify(exp, act), needsBreak);
          boolean isDef = deferred.getOrDefault(pos, 0L) > now;
          if (!isDef && AtbMovement.canPlaceCloseAndLegit(client, player, t, easyPlace)) closeReady.add(t);
          else if (!isDef) walkReady.add(t);
          else walkDelayed.add(t);
        }
        if (!unfinished) {
          if (coop != null && coop.isEnabled() && !coop.tryAdvanceLayer(currentY)) return Optional.empty();
          failCounts.clear(); deferred.clear(); currentY++; continue;
        }
        if (!closeReady.isEmpty()) {
          int minP = closeReady.stream().mapToInt(t -> t.phase.prio).min().orElse(0);
          return closeReady.stream().filter(t -> t.phase.prio == minP).min(Comparator.comparingDouble(t -> t.pos.getSquaredDistance(playerPos)));
        }
        List<Task> pool = !walkReady.isEmpty() ? walkReady : walkDelayed;
        if (pool.isEmpty()) return Optional.empty();
        int minP = pool.stream().mapToInt(t -> t.phase.prio).min().orElse(0);
        return pool.stream().filter(t -> t.phase.prio == minP).min(Comparator.comparingDouble(t -> scoreWalkTask(world, t, playerPos, coop)));
      }
      return Optional.empty();
    }

    private double scoreWalkTask(ClientWorld world, Task t, BlockPos playerPos, CoopSync coop) {
      double d = Math.sqrt(t.pos.getSquaredDistance(playerPos));
      double sec = (coop != null && coop.isEnabled() && !coop.isInMySector(t.pos)) ? 24.0 : 0.0;
      double fails = failCounts.getOrDefault(t.pos, 0) * 2.0;
      double dirBonus = 0.0;
      Direction reqLook = AtbEasyPlace.getRequiredPlayerLookDir(t.expected);
      if (reqLook != null && reqLook.getAxis().isHorizontal()) {
        BlockPos back = t.pos.offset(reqLook.getOpposite());
        boolean backEmpty = world.getBlockState(back).isAir() || world.getBlockState(back).isReplaceable();
        BlockPos left = t.pos.offset(reqLook.rotateYCounterclockwise());
        BlockPos right = t.pos.offset(reqLook.rotateYClockwise());
        boolean hasSideAnchor = !world.getBlockState(left).isAir() || !world.getBlockState(right).isAir();
        dirBonus = (backEmpty || hasSideAnchor) ? -1.2 : 3.5;
      }
      return d + sec + fails + dirBonus;
    }

    private boolean hasAnySupportNeighbor(ClientWorld world, BlockPos pos) {
      for (Direction d : Direction.values()) {
        BlockState s = world.getBlockState(pos.offset(d));
        if (!s.isAir() && !s.isReplaceable()) return true;
      }
      return false;
    }

    public static Phase classify(BlockState exp, BlockState act) {
      Block b = exp.getBlock();
      if (b instanceof FluidBlock || needsWaterBucketAction(act, exp)) return Phase.FLUID;
      if (b instanceof RedstoneWireBlock || b instanceof TorchBlock || b instanceof AbstractRailBlock
        || b instanceof CarpetBlock || b instanceof SugarCaneBlock || b instanceof LeverBlock
        || b instanceof ButtonBlock || b instanceof RepeaterBlock || b instanceof ComparatorBlock) return Phase.FRAGILE;
      return Phase.MAIN;
    }

    public static boolean isMatch(BlockState a, BlockState e) {
      if (e.isOf(Blocks.WATER) || e.isOf(Blocks.LAVA)) {
        if (!isStillFluid(e)) return true;
        return a.getBlock() == e.getBlock() && isStillFluid(a);
      }
      if (a.getBlock() != e.getBlock()) return false;
      if (e.contains(Properties.WATERLOGGED) && a.contains(Properties.WATERLOGGED) && a.get(Properties.WATERLOGGED) != e.get(Properties.WATERLOGGED)) return false;
      if (e.contains(Properties.FACING) && a.contains(Properties.FACING) && a.get(Properties.FACING) != e.get(Properties.FACING)) return false;
      if (e.contains(Properties.HORIZONTAL_FACING) && a.contains(Properties.HORIZONTAL_FACING) && a.get(Properties.HORIZONTAL_FACING) != e.get(Properties.HORIZONTAL_FACING)) return false;
      if (e.contains(Properties.SLAB_TYPE) && a.contains(Properties.SLAB_TYPE) && a.get(Properties.SLAB_TYPE) != e.get(Properties.SLAB_TYPE)) return false;
      if (e.contains(Properties.BLOCK_HALF) && a.contains(Properties.BLOCK_HALF) && a.get(Properties.BLOCK_HALF) != e.get(Properties.BLOCK_HALF)) return false;
      if (e.contains(Properties.AXIS) && a.contains(Properties.AXIS) && a.get(Properties.AXIS) != e.get(Properties.AXIS)) return false;
      return true;
    }

    public void defer(BlockPos pos, long ms) { deferred.put(pos, System.currentTimeMillis() + ms); }
    public void recordFail(BlockPos pos) { defer(pos, Math.min(3500L, 600L * failCounts.merge(pos, 1, Integer::sum))); }
    public void clearFail(BlockPos pos) { failCounts.remove(pos); deferred.remove(pos); }
    public int getCurrentY() { return currentY; }
    public int getMaxY() { return maxY; }

    public double getProgressPercent(ClientWorld world) {
      if (map.isEmpty() || world == null) return 0.0;
      int done = 0;
      for (Map.Entry<BlockPos, BlockState> e : map.entrySet()) if (isMatch(world.getBlockState(e.getKey()), e.getValue())) done++;
      return (done * 100.0) / map.size();
    }
  }
}
