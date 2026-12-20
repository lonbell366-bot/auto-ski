package com.smartatb;

import com.smartatb.AtbSchem.SchematicModel;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public final class AtbSchemParser {

  private AtbSchemParser() {}

  public static SchematicModel load(Path file) throws IOException {
    String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
    try (InputStream in = Files.newInputStream(file)) {
      NbtCompound root = NbtIo.readCompressed(in, NbtSizeTracker.ofUnlimitedBytes());
      if (lower.endsWith(".litematic")) return parseLitematic(file.getFileName().toString(), root);
      if (lower.endsWith(".schem")) return parseSponge(file.getFileName().toString(), root);
      if (lower.endsWith(".nbt")) return parseVanilla(file.getFileName().toString(), root);
      throw new IOException("Chi ho tro .litematic, .schem, .nbt");
    }
  }

  private static SchematicModel parseLitematic(String name, NbtCompound root) {
    Map<BlockPos, BlockState> blocks = new HashMap<>();
    NbtCompound regions = root.getCompoundOrEmpty("Regions");
    for (String rName : regions.getKeys()) {
      NbtCompound reg = regions.getCompoundOrEmpty(rName);
      NbtCompound pos = reg.getCompoundOrEmpty("Position"), size = reg.getCompoundOrEmpty("Size");
      int ox = pos.getInt("x", 0), oy = pos.getInt("y", 0), oz = pos.getInt("z", 0);
      int sx = size.getInt("x", 0), sy = size.getInt("y", 0), sz = size.getInt("z", 0);
      int ax = Math.abs(sx), ay = Math.abs(sy), az = Math.abs(sz);
      if (ax == 0 || ay == 0 || az == 0) continue;

      int minX = sx < 0 ? ox + sx + 1 : ox;
      int minY = sy < 0 ? oy + sy + 1 : oy;
      int minZ = sz < 0 ? oz + sz + 1 : oz;

      NbtList pList = reg.getListOrEmpty("BlockStatePalette");
      List<BlockState> pal = new ArrayList<>(pList.size());
      for (int i = 0; i < pList.size(); i++) pal.add(parseStateNbt(pList.getCompoundOrEmpty(i)));
      if (pal.isEmpty()) continue;

      long[] data = reg.getLongArray("BlockStates").orElse(new long[0]);
      int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, pal.size() - 1)));
      long mask = (1L << bits) - 1L, total = (long) ax * ay * az;

      for (long idx = 0; idx < total; idx++) {
        long bitIdx = idx * bits;
        int sl = (int) (bitIdx >>> 6), sb = (int) (bitIdx & 63L);
        if (sl >= data.length) break;
        long val = (data[sl] >>> sb) & mask;
        if (sb + bits > 64 && sl + 1 < data.length) val |= (data[sl + 1] << (64 - sb)) & mask;
        int pid = (int) val;
        if (pid < 0 || pid >= pal.size()) continue;
        BlockState st = pal.get(pid);
        if (!st.isAir()) {
          int x = (int) (idx % ax);
          int z = (int) ((idx / ax) % az);
          int y = (int) (idx / ((long) ax * az));
          blocks.put(new BlockPos(minX + x, minY + y, minZ + z), st);
        }
      }
    }
    return new SchematicModel(name, blocks);
  }

  private static SchematicModel parseSponge(String name, NbtCompound root) {
    Map<BlockPos, BlockState> blocks = new HashMap<>();
    NbtCompound sc = root.contains("Schematic") ? root.getCompoundOrEmpty("Schematic") : root;
    int w = sc.getShort("Width", (short) 0) & 0xFFFF, l = sc.getShort("Length", (short) 0) & 0xFFFF;
    NbtCompound bc = sc.contains("Blocks") ? sc.getCompoundOrEmpty("Blocks") : sc;
    NbtCompound pTag = bc.getCompoundOrEmpty("Palette");
    byte[] data = bc.contains("Data") ? bc.getByteArray("Data").orElse(new byte[0]) : sc.getByteArray("BlockData").orElse(new byte[0]);
    Map<Integer, BlockState> map = new HashMap<>();
    for (String k : pTag.getKeys()) { int id = pTag.getInt(k, -1); if (id >= 0) map.put(id, parseStateString(k)); }
    int i = 0, index = 0;
    while (i < data.length) {
      int val = 0, shift = 0;
      while (i < data.length) { byte b = data[i++]; val |= (b & 0x7F) << shift; if ((b & 0x80) == 0) break; shift += 7; }
      BlockState st = map.getOrDefault(val, Blocks.AIR.getDefaultState());
      if (!st.isAir() && w > 0 && l > 0) {
        int y = index / (w * l), rem = index % (w * l);
        blocks.put(new BlockPos(rem % w, y, rem / w), st);
      }
      index++;
    }
    return new SchematicModel(name, blocks);
  }

  private static SchematicModel parseVanilla(String name, NbtCompound root) {
    Map<BlockPos, BlockState> blocks = new HashMap<>();
    NbtList pList = root.getListOrEmpty("palette");
    List<BlockState> pal = new ArrayList<>(pList.size());
    for (int i = 0; i < pList.size(); i++) pal.add(parseStateNbt(pList.getCompoundOrEmpty(i)));
    NbtList bList = root.getListOrEmpty("blocks");
    for (int i = 0; i < bList.size(); i++) {
      NbtCompound e = bList.getCompoundOrEmpty(i);
      int idx = e.getInt("state", -1);
      if (idx < 0 || idx >= pal.size()) continue;
      BlockState st = pal.get(idx);
      NbtList p = e.getListOrEmpty("pos");
      if (!st.isAir() && p.size() >= 3) blocks.put(new BlockPos(p.getInt(0, 0), p.getInt(1, 0), p.getInt(2, 0)), st);
    }
    return new SchematicModel(name, blocks);
  }

  private static BlockState parseStateNbt(NbtCompound tag) {
    Identifier id = Identifier.tryParse(tag.getString("Name", "minecraft:air"));
    Block b = id != null ? Registries.BLOCK.get(id) : Blocks.AIR;
    BlockState s = b.getDefaultState();
    NbtCompound props = tag.getCompoundOrEmpty("Properties");
    for (String k : props.getKeys()) {
      Property<?> p = b.getStateManager().getProperty(k);
      if (p != null) s = applyProp(s, p, props.getString(k, ""));
    }
    return s;
  }

  private static BlockState parseStateString(String raw) {
    int br = raw.indexOf('[');
    Identifier id = Identifier.tryParse(br >= 0 ? raw.substring(0, br) : raw);
    Block b = id != null ? Registries.BLOCK.get(id) : Blocks.AIR;
    BlockState s = b.getDefaultState();
    if (br >= 0 && raw.endsWith("]")) {
      for (String pair : raw.substring(br + 1, raw.length() - 1).split(",")) {
        String[] kv = pair.split("=", 2);
        if (kv.length == 2) {
          Property<?> p = b.getStateManager().getProperty(kv[0].trim());
          if (p != null) s = applyProp(s, p, kv[1].trim());
        }
      }
    }
    return s;
  }

  private static <T extends Comparable<T>> BlockState applyProp(BlockState s, Property<T> p, String v) {
    return p.parse(v).map(val -> s.with(p, val)).orElse(s);
  }
}
