package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.InvHelper;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class AtbDiagnostics {

  public enum Level {
    ERROR(0xFFEF4444, "LOI"),
    WARN(0xFFF59E0B, "CANH BAO"),
    INFO(0xFF38BDF8, "THONG TIN");

    public final int color;
    public final String tag;

    Level(int color, String tag) {
      this.color = color;
      this.tag = tag;
    }
  }

  public static final class LogEntry {
    public final Level level;
    public final String code;
    public final String message;
    public final BlockPos pos;
    public long lastTimeMs;
    public int count;

    public LogEntry(Level level, String code, String message, BlockPos pos, long timeMs) {
      this.level = level;
      this.code = code;
      this.message = message;
      this.pos = pos;
      this.lastTimeMs = timeMs;
      this.count = 1;
    }

    public String formattedTime() {
      return TIME_FMT.format(Instant.ofEpochMilli(lastTimeMs));
    }
  }

  private static final DateTimeFormatter TIME_FMT =
    DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

  private static final int MAX_ENTRIES = 60;
  private static final List<LogEntry> ENTRIES = new ArrayList<>();
  private static int unreadErrors = 0;
  private static int sessionPlaced = 0;
  private static long sessionStartMs = 0L;
  private static long lastProgressMs = 0L;
  private static long lastStallReportMs = 0L;
  private static long lastNoFoodWarnMs = 0L;
  private static long lastNoMatsWarnMs = 0L;

  private AtbDiagnostics() {}

  public static synchronized void onSessionStart() {
    long now = System.currentTimeMillis();
    sessionStartMs = now;
    lastProgressMs = now;
    lastStallReportMs = 0L;
    sessionPlaced = 0;
  }

  public static synchronized void recordPlaced() {
    sessionPlaced++;
    lastProgressMs = System.currentTimeMillis();
    lastStallReportMs = 0L;
  }

  public static synchronized void checkAfkHealth(
    boolean running, ClientPlayerEntity player, String currentStatus, int currentY, BlockPos targetPos
  ) {
    if (!running || player == null) return;
    long now = System.currentTimeMillis();

    if (Config.get().autoEatEnabled && !player.isCreative() && !player.isSpectator()
      && player.getHungerManager().getFoodLevel() <= Config.get().autoEatHungerThreshold
      && !InvHelper.hasItemAnywhere(player.getInventory(), Items.COOKED_BEEF)
      && (now - lastNoFoodWarnMs) > 25_000L) {
      lastNoFoodWarnMs = now;
      log(Level.ERROR, "HET_THIT_BO", "Doi <= 3 dui nhung khong con Thit bo chin trong kho!", player.getBlockPos());
    }

    if (lastProgressMs == 0L) return;
    long idleSec = (now - lastProgressMs) / 1000L;
    if (idleSec >= 18L && (now - lastStallReportMs) >= 15_000L) {
      lastStallReportMs = now;
      log(Level.ERROR, "TREO_ATB",
        "Da " + idleSec + "s chua dat them block (Y=" + currentY + " | " + currentStatus + ")",
        targetPos);
    }
  }

  public static synchronized void reportMissingMaterials(Map<Item, Integer> missing, int layerY, BlockPos playerPos) {
    long now = System.currentTimeMillis();
    if (missing.isEmpty() || (now - lastNoMatsWarnMs) < 20_000L) return;
    lastNoMatsWarnMs = now;
    Map.Entry<Item, Integer> first = missing.entrySet().iterator().next();
    log(Level.WARN, "THIEU_DO",
      "Thieu " + first.getKey().getName().getString() + " (can " + first.getValue()
        + ", tong " + missing.size() + " loai) tang Y=" + layerY,
      playerPos);
  }

  public static void error(String code, String msg, BlockPos pos) { log(Level.ERROR, code, msg, pos); }
  public static void warn(String code, String msg, BlockPos pos) { log(Level.WARN, code, msg, pos); }
  public static void info(String code, String msg, BlockPos pos) { log(Level.INFO, code, msg, pos); }

  private static synchronized void log(Level level, String code, String message, BlockPos pos) {
    long now = System.currentTimeMillis();
    if (!ENTRIES.isEmpty()) {
      LogEntry top = ENTRIES.get(0);
      if (top.level == level && top.code.equals(code) && top.message.equals(message)
        && (now - top.lastTimeMs) < 20_000L) {
        top.count++;
        top.lastTimeMs = now;
        if (level == Level.ERROR) unreadErrors++;
        return;
      }
    }
    ENTRIES.add(0, new LogEntry(level, code, message, pos, now));
    if (ENTRIES.size() > MAX_ENTRIES) ENTRIES.remove(ENTRIES.size() - 1);
    if (level == Level.ERROR || level == Level.WARN) unreadErrors++;
  }

  public static synchronized List<LogEntry> snapshot() { return new ArrayList<>(ENTRIES); }
  public static synchronized int getUnreadCount() { return unreadErrors; }
  public static synchronized void markAllRead() { unreadErrors = 0; }
  public static synchronized int getSessionPlaced() { return sessionPlaced; }

  public static synchronized int countByLevel(Level level) {
    int c = 0;
    for (LogEntry e : ENTRIES) if (e.level == level) c++;
    return c;
  }

  public static synchronized void clear() {
    ENTRIES.clear();
    unreadErrors = 0;
  }

  public static synchronized long getSecondsSinceLastPlace() {
    if (lastProgressMs == 0L) return 0L;
    return Math.max(0L, (System.currentTimeMillis() - lastProgressMs) / 1000L);
  }

  public static synchronized String getUptimeText() {
    if (sessionStartMs == 0L) return "00:00";
    long sec = Math.max(0L, (System.currentTimeMillis() - sessionStartMs) / 1000L);
    return String.format("%02d:%02d", sec / 60, sec % 60);
  }

  public static synchronized String exportForClipboard() {
    if (ENTRIES.isEmpty()) return "[SmartATB] Khong co loi nao.";
    StringBuilder sb = new StringBuilder("=== SmartATB Error Report ===\n");
    int limit = Math.min(20, ENTRIES.size());
    for (int i = 0; i < limit; i++) {
      LogEntry e = ENTRIES.get(i);
      sb.append("[").append(e.formattedTime()).append("][").append(e.level.tag)
        .append("][").append(e.code).append("] ").append(e.message);
      if (e.pos != null) sb.append(" @ ").append(e.pos.toShortString());
      if (e.count > 1) sb.append(" (x").append(e.count).append(")");
      sb.append("\n");
    }
    return sb.toString();
  }
}
