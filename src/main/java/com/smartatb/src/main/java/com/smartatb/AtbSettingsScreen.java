package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbWorld.BuildEngine;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class AtbSettingsScreen extends Screen {

  private enum Tab { SETTINGS, ERRORS, TUNING }

  private record ToggleCard(int x, int y, int w, int h, String title, String desc, BooleanSupplier state) {}
  private record ActionBtn(int x, int y, int w, int h, Supplier<String> label, int accentColor, boolean activeTab) {}
  private record StepperRow(int x, int y, int w, int h, String title, String desc, Supplier<String> valueText) {}

  private final BuildEngine engine;
  private Tab currentTab = Tab.SETTINGS;
  private int errorScroll = 0;
  private long copyToastUntilMs = 0L;

  private final List<ToggleCard> toggleCards = new ArrayList<>();
  private final List<ActionBtn> actionBtns = new ArrayList<>();
  private final List<StepperRow> stepperRows = new ArrayList<>();

  private int px, py, pw, ph;

  public AtbSettingsScreen(BuildEngine engine) {
    super(Text.literal("SmartATB Settings"));
    this.engine = engine;
    if (AtbDiagnostics.getUnreadCount() > 0) {
      this.currentTab = Tab.ERRORS;
    }
  }

  @Override
  protected void init() {
    rebuildUi();
  }

  private void rebuildUi() {
    this.clearChildren();
    toggleCards.clear();
    actionBtns.clear();
    stepperRows.clear();

    pw = Math.min(448, this.width - 20);
    ph = Math.min(286, this.height - 20);
    px = (this.width - pw) / 2;
    py = (this.height - ph) / 2;

    if (currentTab == Tab.ERRORS) {
      AtbDiagnostics.markAllRead();
    }

    int tabY = py + 36;
    int tabH = 22;
    int tabGap = 6;
    int tabW = (pw - 24 - tabGap * 2) / 3;

    addTabBtn(px + 12, tabY, tabW, tabH, () -> "Cai Dat", Tab.SETTINGS, 0xFF00D8FF);
    addTabBtn(px + 12 + (tabW + tabGap), tabY, tabW, tabH, () -> {
      int n = AtbDiagnostics.countByLevel(AtbDiagnostics.Level.ERROR)
        + AtbDiagnostics.countByLevel(AtbDiagnostics.Level.WARN);
      return n > 0 ? "Bao Loi (" + n + ")" : "Bao Loi (0)";
    }, Tab.ERRORS, 0xFFEF4444);
    addTabBtn(px + 12 + (tabW + tabGap) * 2, tabY, tabW, tabH, () -> "Tinh Chinh", Tab.TUNING, 0xFF818CF8);

    int contentY = py + 66;
    int contentW = pw - 24;

    switch (currentTab) {
      case SETTINGS -> buildSettingsTab(px + 12, contentY, contentW);
      case ERRORS -> buildErrorsTab(px + 12, contentY, contentW);
      case TUNING -> buildTuningTab(px + 12, contentY, contentW);
    }

    int closeW = 72, closeH = 20;
    addAction(px + pw - 12 - closeW, py + ph - 26, closeW, closeH, () -> "Dong", 0xFF475569, false, this::close);
  }

  private void buildSettingsTab(int x, int y, int w) {
    Config cfg = Config.get();
    int gap = 8;
    int cw = (w - gap) / 2;
    int ch = 40;
    int rowGap = 6;

    addToggle(x, y, cw, ch, "AutoBuild (F10)", "Quet Litematica & tu chay",
      engine::isRunning, () -> engine.setRunning(!engine.isRunning(), MinecraftClient.getInstance()));
    addToggle(x + cw + gap, y, cw, ch, "Leo Len Tang Moi", "Dat 1 block & dung len tren",
      () -> cfg.cornerStepUpPerLayer, () -> cfg.cornerStepUpPerLayer = !cfg.cornerStepUpPerLayer);
    y += ch + rowGap;

    addToggle(x, y, cw, ch, "Tia Xanh Lam", "Chi thang vao block sap dat",
      () -> cfg.showCyanBeam, () -> cfg.showCyanBeam = !cfg.showCyanBeam);
    addToggle(x + cw + gap, y, cw, ch, "Ngoi Sneak Khi Dat", "Chong truot & giam flag",
      () -> cfg.sneakBeforePlace, () -> cfg.sneakBeforePlace = !cfg.sneakBeforePlace);
    y += ch + rowGap;

    addToggle(x, y, cw, ch, "EasyPlace Doc Lap", "Chuot phai / F9 khong Meteor",
      () -> cfg.easyPlaceEnabled, () -> cfg.easyPlaceEnabled = !cfg.easyPlaceEnabled);
    addToggle(x + cw + gap, y, cw, ch, "Auto /order Tang Y", "Tu lay vua du vat lieu",
      () -> cfg.autoOrderRestockEnabled, () -> cfg.autoOrderRestockEnabled = !cfg.autoOrderRestockEnabled);
    y += ch + rowGap;

    addToggle(x, y, cw, ch, "Auto /sell Xo Rong", "Tu ban khi >= " + cfg.emptyBucketSellThreshold + " xo",
      () -> cfg.autoSellBucketsEnabled, () -> cfg.autoSellBucketsEnabled = !cfg.autoSellBucketsEnabled);
    addToggle(x + cw + gap, y, cw, ch, "AutoEat Thit Bo", "Tu an khi <= 3 cai dui",
      () -> cfg.autoEatEnabled, () -> cfg.autoEatEnabled = !cfg.autoEatEnabled);
  }

  private void buildErrorsTab(int x, int y, int w) {
    int btnY = py + ph - 52;
    int bh = 20;
    addAction(x, btnY, 54, bh, () -> "Len", 0xFF334155, false, () -> {
      if (errorScroll > 0) errorScroll--;
    });
    addAction(x + 58, btnY, 60, bh, () -> "Xuong", 0xFF334155, false, () -> {
      int maxScroll = Math.max(0, AtbDiagnostics.snapshot().size() - 4);
      if (errorScroll < maxScroll) errorScroll++;
    });
    addAction(x + 124, btnY, 76, bh, () -> "Copy Loi", 0xFF0284C7, false, () -> {
      MinecraftClient.getInstance().keyboard.setClipboard(AtbDiagnostics.exportForClipboard());
      copyToastUntilMs = System.currentTimeMillis() + 2000L;
    });
    addAction(x + 206, btnY, 68, bh, () -> "Xoa Log", 0xFFDC2626, false, () -> {
      AtbDiagnostics.clear();
      errorScroll = 0;
      rebuildUi();
    });
    addAction(x + 280, btnY, w - 280, bh, () -> "Quet lai Schem", 0xFF059669, false, () -> {
      engine.syncFromLitematicaNow(MinecraftClient.getInstance());
    });
  }

  private void buildTuningTab(int x, int y, int w) {
    Config cfg = Config.get();
    int rh = 30, gap = 6;

    addStepper(x, y, w, rh, "Tam dat gan (ATB)", "Di sat block truoc khi dat (chong flag)",
      () -> String.format(Locale.US, "%.2f", cfg.closePlaceReach),
      () -> cfg.closePlaceReach = Math.max(2.0, Math.round((cfg.closePlaceReach - 0.15) * 100.0) / 100.0),
      () -> cfg.closePlaceReach = Math.min(3.5, Math.round((cfg.closePlaceReach + 0.15) * 100.0) / 100.0));
    y += rh + gap;

    addStepper(x, y, w, rh, "Tam voi toi da (Reach)", "Ap dung cho block 3D & EasyPlace",
      () -> String.format(Locale.US, "%.2f", cfg.maxPlaceReach),
      () -> cfg.maxPlaceReach = Math.max(3.0, Math.round((cfg.maxPlaceReach - 0.2) * 100.0) / 100.0),
      () -> cfg.maxPlaceReach = Math.min(4.4, Math.round((cfg.maxPlaceReach + 0.2) * 100.0) / 100.0));
    y += rh + gap;

    addStepper(x, y, w, rh, "Nguong /sell xo rong", "So xo rong trong kho de tu dong /sell",
      () -> cfg.emptyBucketSellThreshold + " xo",
      () -> cfg.emptyBucketSellThreshold = Math.max(2, cfg.emptyBucketSellThreshold - 1),
      () -> cfg.emptyBucketSellThreshold = Math.min(20, cfg.emptyBucketSellThreshold + 1));
    y += rh + gap + 2;

    int cw = (w - 8) / 2, ch = 36;
    addToggle(x, y, cw, ch, "SafeWalk Chong Te", "Tu phanh khi sap ra mep",
      () -> cfg.safeWalk, () -> cfg.safeWalk = !cfg.safeWalk);
    addToggle(x + cw + 8, y, cw, ch, "Hien HUD Goc Trai", "Thong so tien do & canh bao",
      () -> cfg.showHud, () -> cfg.showHud = !cfg.showHud);
    y += ch + 6;

    addToggle(x, y, cw, ch, "Xac Thuc Server", "Kiem tra block dat thanh cong",
      () -> cfg.verifyServerBlockState, () -> cfg.verifyServerBlockState = !cfg.verifyServerBlockState);
    addToggle(x + cw + 8, y, cw, ch, "Co-op (" + cfg.coopTotalWorkers + " acc)", "Dong bo xay chung nhieu acc",
      () -> cfg.coopEnabled, () -> {
        cfg.coopEnabled = !cfg.coopEnabled;
        if (cfg.coopEnabled) engine.getCoop().startNetwork();
        else engine.getCoop().stopNetwork();
      });
  }

  private void addTabBtn(int x, int y, int w, int h, Supplier<String> label, Tab tab, int accent) {
    actionBtns.add(new ActionBtn(x, y, w, h, label, accent, currentTab == tab));
    this.addSelectableChild(ButtonWidget.builder(Text.empty(), b -> {
      currentTab = tab;
      rebuildUi();
    }).dimensions(x, y, w, h).build());
  }

  private void addToggle(int x, int y, int w, int h, String title, String desc, BooleanSupplier state, Runnable toggle) {
    toggleCards.add(new ToggleCard(x, y, w, h, title, desc, state));
    this.addSelectableChild(ButtonWidget.builder(Text.empty(), b -> toggle.run()).dimensions(x, y, w, h).build());
  }

  private void addAction(int x, int y, int w, int h, Supplier<String> label, int accent, boolean activeTab, Runnable onPress) {
    actionBtns.add(new ActionBtn(x, y, w, h, label, accent, activeTab));
    this.addSelectableChild(ButtonWidget.builder(Text.empty(), b -> onPress.run()).dimensions(x, y, w, h).build());
  }

  private void addStepper(int x, int y, int w, int h, String title, String desc,
                          Supplier<String> val, Runnable minus, Runnable plus) {
    stepperRows.add(new StepperRow(x, y, w, h, title, desc, val));
    int bw = 22, bh = 20, by = y + (h - bh) / 2;
    int plusX = x + w - bw - 6;
    int minusX = plusX - 66;
    addAction(minusX, by, bw, bh, () -> "-", 0xFF334155, false, minus);
    addAction(plusX, by, bw, bh, () -> "+", 0xFF334155, false, plus);
  }

  @Override
  public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {}

  @Override
  public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
    ctx.fillGradient(0, 0, this.width, this.height, 0xA8050811, 0xCC0A1020);

    ctx.fill(px - 3, py - 3, px + pw + 3, py + ph + 3, 0x66000000);
    ctx.fill(px, py, px + pw, py + ph, 0xF00F172A);
    drawBorder(ctx, px, py, pw, ph, 0xFF1E293B);
    ctx.fillGradient(px, py, px + pw, py + 3, 0xFF00D8FF, 0xFF6366F1);

    ctx.fill(px + 1, py + 3, px + pw - 1, py + 31, 0xFF131D31);
    ctx.fill(px + 12, py + 12, px + 18, py + 18, engine.isRunning() ? 0xFF00D8FF : 0xFF64748B);
    ctx.drawText(this.textRenderer, "SMART ATB", px + 24, py + 11, 0xFFFFFFFF, true);
    drawBadge(ctx, px + 88, py + 9, "1.21.11", 0xFF1E3A5F, 0xFF7DD3FC);

    boolean run = engine.isRunning();
    String runTxt = run ? "DANG CHAY" : "TAM DUNG";
    drawBadge(ctx, px + pw - 82, py + 9, runTxt, run ? 0xFF064E3B : 0xFF334155, run ? 0xFF34D399 : 0xFFCBD5E1);

    int errTotal = AtbDiagnostics.countByLevel(AtbDiagnostics.Level.ERROR);
    int warnTotal = AtbDiagnostics.countByLevel(AtbDiagnostics.Level.WARN);
    String healthTxt = (errTotal > 0) ? ("! " + errTotal + " LOI") : (warnTotal > 0 ? ("! " + warnTotal + " CB") : "ON DINH");
    int healthBg = (errTotal > 0) ? 0xFF7F1D1D : (warnTotal > 0 ? 0xFF78350F : 0xFF0C4A6E);
    int healthFg = (errTotal > 0) ? 0xFFFCA5A5 : (warnTotal > 0 ? 0xFFFDE68A : 0xFF7DD3FC);
    drawBadge(ctx, px + pw - 150, py + 9, healthTxt, healthBg, healthFg);

    for (ToggleCard card : toggleCards) {
      renderToggleCard(ctx, card, isHover(mouseX, mouseY, card.x, card.y, card.w, card.h));
    }

    for (StepperRow row : stepperRows) {
      ctx.fill(row.x, row.y, row.x + row.w, row.y + row.h, 0xFF162033);
      drawBorder(ctx, row.x, row.y, row.w, row.h, 0xFF243249);
      ctx.drawText(this.textRenderer, row.title, row.x + 10, row.y + 6, 0xFFF8FAFC, true);
      ctx.drawText(this.textRenderer, row.desc, row.x + 10, row.y + 17, 0xFF94A3B8, false);
      String v = row.valueText.get();
      int vx = row.x + row.w - 60 - this.textRenderer.getWidth(v) / 2;
      ctx.drawText(this.textRenderer, v, vx, row.y + 11, 0xFF38BDF8, true);
    }

    if (currentTab == Tab.ERRORS) {
      renderErrorsPanel(ctx, px + 12, py + 66, pw - 24);
    }

    for (ActionBtn btn : actionBtns) {
      renderActionBtn(ctx, btn, isHover(mouseX, mouseY, btn.x, btn.y, btn.w, btn.h));
    }

    ctx.fill(px + 1, py + ph - 30, px + pw - 1, py + ph - 29, 0xFF1E293B);
    String foot = (System.currentTimeMillis() < copyToastUntilMs)
      ? "Da copy bao loi vao Clipboard!"
      : "F8: Cai Dat | F9/Chuot phai: EasyPlace | F10: Bat/Tat";
    int footCol = (System.currentTimeMillis() < copyToastUntilMs) ? 0xFF34D399 : 0xFF64748B;
    ctx.drawText(this.textRenderer, foot, px + 12, py + ph - 20, footCol, false);
  }

  private void renderToggleCard(DrawContext ctx, ToggleCard c, boolean hover) {
    boolean on = c.state.getAsBoolean();
    int bg = hover ? 0xFF1D2B44 : 0xFF151F32;
    int border = on ? (hover ? 0xFF38BDF8 : 0xFF0E7490) : (hover ? 0xFF475569 : 0xFF243249);
    ctx.fill(c.x, c.y, c.x + c.w, c.y + c.h, bg);
    drawBorder(ctx, c.x, c.y, c.w, c.h, border);
    if (on) ctx.fill(c.x, c.y + 1, c.x + 3, c.y + c.h - 1, 0xFF00D8FF);

    ctx.drawText(this.textRenderer, c.title, c.x + 10, c.y + 8, 0xFFF8FAFC, true);
    ctx.drawText(this.textRenderer, trimText(c.desc, c.w - 56), c.x + 10, c.y + 22, 0xFF94A3B8, false);

    int swW = 30, swH = 14;
    int swX = c.x + c.w - swW - 9;
    int swY = c.y + (c.h - swH) / 2;
    ctx.fill(swX, swY, swX + swW, swY + swH, on ? 0xFF0891B2 : 0xFF334155);
    drawBorder(ctx, swX, swY, swW, swH, on ? 0xFF22D3EE : 0xFF475569);
    int knobX = on ? (swX + swW - 12) : (swX + 2);
    ctx.fill(knobX, swY + 2, knobX + 10, swY + swH - 2, on ? 0xFFFFFFFF : 0xFFCBD5E1);
  }

  private void renderErrorsPanel(DrawContext ctx, int x, int y, int w) {
    ctx.fill(x, y, x + w, y + 22, 0xFF162033);
    drawBorder(ctx, x, y, w, 22, 0xFF243249);
    String stats = "Da dat: " + AtbDiagnostics.getSessionPlaced()
      + " | Treo: " + AtbDiagnostics.getUptimeText()
      + " | Cach day: " + AtbDiagnostics.getSecondsSinceLastPlace() + "s"
      + " | Y=" + engine.getPlanner().getCurrentY();
    ctx.drawText(this.textRenderer, trimText(stats, w - 16), x + 8, y + 7, 0xFF7DD3FC, true);

    List<AtbDiagnostics.LogEntry> logs = AtbDiagnostics.snapshot();
    int listY = y + 28;
    int listH = (py + ph - 58) - listY;

    if (logs.isEmpty()) {
      ctx.fill(x, listY, x + w, listY + listH, 0xFF11192B);
      drawBorder(ctx, x, listY, w, listH, 0xFF1E293B);
      String ok1 = "Khong co loi nao duoc ghi nhan!";
      String ok2 = "Khi treo ATB neu bi ket, thieu do hoac bi server chan se bao tai day.";
      ctx.drawText(this.textRenderer, ok1, x + (w - this.textRenderer.getWidth(ok1)) / 2, listY + listH / 2 - 12, 0xFF34D399, true);
      String ok2t = trimText(ok2, w - 16);
      ctx.drawText(this.textRenderer, ok2t, x + Math.max(8, (w - this.textRenderer.getWidth(ok2t)) / 2), listY + listH / 2 + 4, 0xFF94A3B8, false);
      return;
    }

    int maxVisible = Math.max(1, listH / 34);
    errorScroll = Math.max(0, Math.min(errorScroll, Math.max(0, logs.size() - maxVisible)));

    for (int i = 0; i < maxVisible && (i + errorScroll) < logs.size(); i++) {
      AtbDiagnostics.LogEntry e = logs.get(i + errorScroll);
      int ey = listY + i * 34;
      int eh = 31;
      ctx.fill(x, ey, x + w, ey + eh, 0xFF141E30);
      drawBorder(ctx, x, ey, w, eh, 0xFF243249);
      ctx.fill(x, ey, x + 3, ey + eh, e.level.color);

      String header = "[" + e.formattedTime() + "] " + e.code
        + (e.count > 1 ? " (x" + e.count + ")" : "");
      ctx.drawText(this.textRenderer, header, x + 8, ey + 5, e.level.color, true);

      if (e.pos != null) {
        String coord = "(" + e.pos.getX() + ", " + e.pos.getY() + ", " + e.pos.getZ() + ")";
        ctx.drawText(this.textRenderer, coord, x + w - this.textRenderer.getWidth(coord) - 8, ey + 5, 0xFF64748B, false);
      }
      ctx.drawText(this.textRenderer, trimText(e.message, w - 16), x + 8, ey + 18, 0xFFE2E8F0, false);
    }
  }

  private void renderActionBtn(DrawContext ctx, ActionBtn b, boolean hover) {
    int bg = b.activeTab ? 0xFF1E293B : (hover ? 0xFF26354D : 0xFF162033);
    int border = b.activeTab ? b.accentColor : (hover ? b.accentColor : 0xFF2A3A52);
    ctx.fill(b.x, b.y, b.x + b.w, b.y + b.h, bg);
    drawBorder(ctx, b.x, b.y, b.w, b.h, border);
    if (b.activeTab) {
      ctx.fill(b.x + 2, b.y + b.h - 2, b.x + b.w - 2, b.y + b.h, b.accentColor);
    }
    String lbl = b.label.get();
    int tx = b.x + (b.w - this.textRenderer.getWidth(lbl)) / 2;
    int ty = b.y + (b.h - 8) / 2;
    ctx.drawText(this.textRenderer, lbl, tx, ty, b.activeTab ? 0xFFFFFFFF : 0xFFE2E8F0, true);
  }

  private void drawBadge(DrawContext ctx, int x, int y, String text, int bg, int fg) {
    int w = this.textRenderer.getWidth(text) + 10;
    ctx.fill(x, y, x + w, y + 14, bg);
    ctx.drawText(this.textRenderer, text, x + 5, y + 3, fg, true);
  }

  private void drawBorder(DrawContext ctx, int x, int y, int w, int h, int color) {
    ctx.fill(x, y, x + w, y + 1, color);
    ctx.fill(x, y + h - 1, x + w, y + h, color);
    ctx.fill(x, y, x + 1, y + h, color);
    ctx.fill(x + w - 1, y, x + w, y + h, color);
  }

  private boolean isHover(int mx, int my, int x, int y, int w, int h) {
    return mx >= x && mx < x + w && my >= y && my < y + h;
  }

  private String trimText(String s, int maxWidth) {
    if (this.textRenderer.getWidth(s) <= maxWidth) return s;
    String ell = "...";
    int cut = s.length();
    while (cut > 0 && this.textRenderer.getWidth(s.substring(0, cut) + ell) > maxWidth) cut--;
    return s.substring(0, Math.max(0, cut)) + ell;
  }
}
