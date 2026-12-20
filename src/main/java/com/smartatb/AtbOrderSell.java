package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbCore.InvHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;

import java.util.*;

public final class AtbOrderSell {

  private AtbOrderSell() {}

  public static final class OrderRestock {
    private enum State { IDLE, SEND_CMD, WAIT_GUI, SCAN_AND_TAKE, WAIT_CLOSE }

    private final Map<Item, Integer> queue = new LinkedHashMap<>();
    private final Map<Item, Long> itemCooldown = new HashMap<>();
    private State state = State.IDLE;
    private Item curItem = null;
    private int curTargetTotal = 0;
    private int curWantAdd = 0;
    private int lastSyncId = -1;
    private int pageMoves = 0;
    private boolean clickedYourOrders = false;
    private long stateMs = 0L;

    public boolean isActive() { return state != State.IDLE; }

    public String getStatusText() {
      if (state == State.IDLE || curItem == null) return "Order: Idle";
      return "/order: " + curItem.getName().getString();
    }

    public boolean isOnCooldown(Item item) {
      return item != null && itemCooldown.getOrDefault(item, 0L) > System.currentTimeMillis();
    }

    public boolean startRestockForLayer(Map<Item, Integer> missingByItem) {
      if (isActive() || missingByItem.isEmpty()) return false;
      long now = System.currentTimeMillis();
      queue.clear();
      for (var e : missingByItem.entrySet()) {
        if (e.getKey() != Items.AIR && e.getValue() > 0 && itemCooldown.getOrDefault(e.getKey(), 0L) <= now) {
          queue.put(e.getKey(), e.getValue());
        }
      }
      if (queue.isEmpty()) return false;
      return advanceNextItem(null);
    }

    public void abort(MinecraftClient client) {
      closeScreen(client);
      queue.clear();
      curItem = null;
      state = State.IDLE;
    }

    public void tick(MinecraftClient client, HumanDelay delay) {
      if (state == State.IDLE || client.player == null || client.interactionManager == null) return;
      ClientPlayerEntity p = client.player;
      long now = System.currentTimeMillis();

      if (now - stateMs > 8000L) {
        if (curItem != null) {
          itemCooldown.put(curItem, now + 30_000L);
          AtbDiagnostics.warn("ORDER_TIMEOUT", "Qua 8s khong lay duoc " + curItem.getName().getString() + " tu /order", p.getBlockPos());
        }
        closeScreen(client);
        if (!advanceNextItem(p)) state = State.IDLE;
        return;
      }

      switch (state) {
        case SEND_CMD -> {
          if (curItem == null) { state = State.IDLE; return; }
          if (curTargetTotal == 0) {
            curTargetTotal = InvHelper.countItem(p.getInventory(), curItem) + Math.max(1, curWantAdd);
          }
          if (InvHelper.countItem(p.getInventory(), curItem) >= curTargetTotal
            || InvHelper.countEmptySlots(p.getInventory()) <= Config.get().orderMinFreeSlotsToKeep) {
            if (!advanceNextItem(p)) state = State.IDLE;
            return;
          }
          if (!delay.canAct(HumanDelay.ActionType.CHAT_COMMAND)) return;
          if (client.currentScreen instanceof HandledScreen) closeScreen(client);
          String cmd = Config.get().orderCommand.trim();
          if (cmd.startsWith("/")) cmd = cmd.substring(1);
          p.networkHandler.sendChatCommand(cmd);
          delay.markActed(HumanDelay.ActionType.CHAT_COMMAND);
          delay.markActed(HumanDelay.ActionType.GUI_OPEN_WAIT);
          lastSyncId = -1;
          pageMoves = 0;
          clickedYourOrders = false;
          transition(State.WAIT_GUI);
        }

        case WAIT_GUI -> {
          if (!(client.currentScreen instanceof HandledScreen)) return;
          if (!delay.canAct(HumanDelay.ActionType.GUI_OPEN_WAIT)) return;
          transition(State.SCAN_AND_TAKE);
        }

        case SCAN_AND_TAKE -> {
          if (!(client.currentScreen instanceof HandledScreen screen)) {
            if (!advanceNextItem(p)) state = State.IDLE;
            return;
          }
          if (InvHelper.countItem(p.getInventory(), curItem) >= curTargetTotal
            || InvHelper.countEmptySlots(p.getInventory()) <= Config.get().orderMinFreeSlotsToKeep) {
            delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
            transition(State.WAIT_CLOSE);
            return;
          }
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLICK)) return;

          ScreenHandler h = screen.getScreenHandler();
          if (h.syncId != lastSyncId) {
            lastSyncId = h.syncId;
            delay.markActed(HumanDelay.ActionType.GUI_OPEN_WAIT);
            transition(State.WAIT_GUI);
            return;
          }

          int topSize = Math.max(0, h.slots.size() - 36);
          if (topSize == 0) {
            transition(State.WAIT_CLOSE);
            return;
          }

          String title = screen.getTitle().getString().toLowerCase(Locale.ROOT);
          boolean isYourOrderMenu = title.contains("your") || title.contains("my order")
            || title.contains("storage") || title.contains("claim") || title.contains("deliver")
            || title.contains("collect") || title.contains("stash") || title.contains("kho");
          int contentLimit = (topSize >= 27) ? (topSize - 9) : topSize;

          if (!isYourOrderMenu && !clickedYourOrders) {
            int myOrdersSlot = findButtonByName(h, topSize, "your order", "my order", "cua ban");
            if (myOrdersSlot != -1) {
              clickedYourOrders = true;
              client.interactionManager.clickSlot(h.syncId, myOrdersSlot, 0, SlotActionType.PICKUP, p);
              delay.markActed(HumanDelay.ActionType.GUI_CLICK);
              stateMs = now;
              return;
            }
          }

          int matchSlot = -1;
          boolean looksLikeOrderEntry = false;
          for (int i = 0; i < contentLimit; i++) {
            ItemStack st = h.getSlot(i).getStack();
            if (st.isEmpty() || !st.isOf(curItem)) continue;
            if (isUiControlItem(st)) continue;
            matchSlot = i;
            String name = st.getName().getString().toLowerCase(Locale.ROOT);
            looksLikeOrderEntry = title.contains("order") && !title.contains("deliver") && !title.contains("collect")
              && !title.contains("storage") && !title.contains("claim") && st.getCount() == 1
              && !name.equals(curItem.getName().getString().toLowerCase(Locale.ROOT));
            break;
          }

          if (matchSlot != -1) {
            SlotActionType action = looksLikeOrderEntry ? SlotActionType.PICKUP : SlotActionType.QUICK_MOVE;
            client.interactionManager.clickSlot(h.syncId, matchSlot, 0, action, p);
            delay.markActed(HumanDelay.ActionType.GUI_CLICK);
            stateMs = now;
            return;
          }

          if (pageMoves < 3) {
            int nextBtn = findButtonByName(h, topSize, "next", "trang sau", "->");
            if (nextBtn != -1) {
              pageMoves++;
              client.interactionManager.clickSlot(h.syncId, nextBtn, 0, SlotActionType.PICKUP, p);
              delay.markActed(HumanDelay.ActionType.GUI_CLICK);
              stateMs = now;
              return;
            }
          }

          itemCooldown.put(curItem, now + 30_000L);
          AtbDiagnostics.warn("ORDER_KHONG_CO", "Khong thay " + curItem.getName().getString() + " trong /order (nghi 30s)", p.getBlockPos());
          delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
          transition(State.WAIT_CLOSE);
        }

        case WAIT_CLOSE -> {
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLOSE_WAIT)) return;
          closeScreen(client);
          if (!advanceNextItem(p)) state = State.IDLE;
        }

        case IDLE -> {}
      }
    }

    private boolean advanceNextItem(ClientPlayerEntity p) {
      if (queue.isEmpty()) { curItem = null; state = State.IDLE; return false; }
      var it = queue.entrySet().iterator();
      var next = it.next();
      it.remove();
      curItem = next.getKey();
      curWantAdd = next.getValue();
      curTargetTotal = (p != null) ? (InvHelper.countItem(p.getInventory(), curItem) + curWantAdd) : 0;
      transition(State.SEND_CMD);
      return true;
    }

    private int findButtonByName(ScreenHandler h, int topSize, String... keywords) {
      for (int i = 0; i < topSize; i++) {
        ItemStack st = h.getSlot(i).getStack();
        if (st.isEmpty()) continue;
        String nm = st.getName().getString().toLowerCase(Locale.ROOT);
        for (String kw : keywords) if (nm.contains(kw)) return i;
      }
      return -1;
    }

    private boolean isUiControlItem(ItemStack st) {
      String nm = st.getName().getString().toLowerCase(Locale.ROOT);
      return nm.contains("search") || nm.contains("filter") || nm.contains("sort")
        || nm.contains("next") || nm.contains("prev") || nm.contains("back")
        || nm.contains("close") || nm.contains("your order") || nm.contains("my order");
    }

    private void closeScreen(MinecraftClient c) {
      if (c != null && c.player != null && c.currentScreen instanceof HandledScreen) {
        c.player.closeHandledScreen();
      }
    }

    private void transition(State s) { this.state = s; this.stateMs = System.currentTimeMillis(); }
  }

  public static final class AutoSellBuckets {
    private enum State { IDLE, SEND_SELL, WAIT_OPEN, MOVE_BUCKETS, WAIT_CLOSE }

    private State state = State.IDLE;
    private long stateMs = 0L;

    public boolean isActive() { return state != State.IDLE; }

    public boolean shouldTrigger(ClientPlayerEntity p) {
      if (!Config.get().autoSellBucketsEnabled || p == null) return false;
      return InvHelper.countItem(p.getInventory(), Items.BUCKET) >= Config.get().emptyBucketSellThreshold;
    }

    public void start() { transition(State.SEND_SELL); }

    public void abort(MinecraftClient c) {
      if (c != null && c.player != null && c.currentScreen instanceof HandledScreen) c.player.closeHandledScreen();
      state = State.IDLE;
    }

    public void tick(MinecraftClient client, HumanDelay delay) {
      if (state == State.IDLE || client.player == null || client.interactionManager == null) return;
      ClientPlayerEntity p = client.player;
      if (System.currentTimeMillis() - stateMs > 7000L) { abort(client); return; }

      switch (state) {
        case SEND_SELL -> {
          if (!delay.canAct(HumanDelay.ActionType.CHAT_COMMAND)) return;
          String cmd = Config.get().sellCommand.trim();
          if (cmd.startsWith("/")) cmd = cmd.substring(1);
          p.networkHandler.sendChatCommand(cmd);
          delay.markActed(HumanDelay.ActionType.CHAT_COMMAND);
          delay.markActed(HumanDelay.ActionType.GUI_OPEN_WAIT);
          transition(State.WAIT_OPEN);
        }
        case WAIT_OPEN -> {
          if (!(client.currentScreen instanceof HandledScreen)) return;
          if (!delay.canAct(HumanDelay.ActionType.GUI_OPEN_WAIT)) return;
          transition(State.MOVE_BUCKETS);
        }
        case MOVE_BUCKETS -> {
          if (!(client.currentScreen instanceof HandledScreen screen)) { state = State.IDLE; return; }
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLICK)) return;
          ScreenHandler h = screen.getScreenHandler();
          int invStart = Math.max(0, h.slots.size() - 36);
          int bucketSlot = -1;
          for (int i = invStart; i < h.slots.size(); i++) {
            if (h.getSlot(i).getStack().isOf(Items.BUCKET)) { bucketSlot = i; break; }
          }
          if (bucketSlot == -1) {
            delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
            transition(State.WAIT_CLOSE);
            return;
          }
          client.interactionManager.clickSlot(h.syncId, bucketSlot, 0, SlotActionType.QUICK_MOVE, p);
          delay.markActed(HumanDelay.ActionType.GUI_CLICK);
          stateMs = System.currentTimeMillis();
        }
        case WAIT_CLOSE -> {
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLOSE_WAIT)) return;
          if (client.currentScreen instanceof HandledScreen) p.closeHandledScreen();
          state = State.IDLE;
        }
        case IDLE -> {}
      }
    }

    private void transition(State s) { this.state = s; this.stateMs = System.currentTimeMillis(); }
  }
}
