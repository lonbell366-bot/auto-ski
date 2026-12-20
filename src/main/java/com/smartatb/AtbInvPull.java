package com.smartatb;

import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbCore.InvHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;

public final class AtbInvPull {

  private enum State { IDLE, OPEN_E, WAIT_OPEN, CLICK_MOVE, WAIT_CLOSE }

  private State state = State.IDLE;
  private Item targetItem = null;
  private int targetHotbarSlot = 7;
  private long stateEnteredMs = 0L;

  public boolean isActive() {
    return state != State.IDLE;
  }

  public String getStatusText() {
    if (state == State.IDLE || targetItem == null) return "Idle";
    return "Mo E lay: " + targetItem.getName().getString();
  }

  public boolean startIfNeeded(ClientPlayerEntity player, Item item, int preferredHotbarSlot) {
    if (player == null || item == null || item == Items.AIR) return false;
    PlayerInventory inv = player.getInventory();
    for (int i = 0; i < 9; i++) {
      if (inv.getStack(i).isOf(item)) return false;
    }
    if (!InvHelper.hasItemAnywhere(inv, item)) return false;
    this.targetItem = item;
    this.targetHotbarSlot = preferredHotbarSlot;
    transition(State.OPEN_E);
    return true;
  }

  public void abort(MinecraftClient client) {
    if (client != null && client.player != null && client.currentScreen instanceof InventoryScreen) {
      client.player.closeHandledScreen();
      client.setScreen(null);
    }
    state = State.IDLE;
    targetItem = null;
  }

  public void tick(MinecraftClient client, HumanDelay delay) {
    if (state == State.IDLE || client.player == null || client.interactionManager == null || targetItem == null) {
      state = State.IDLE;
      return;
    }
    ClientPlayerEntity p = client.player;
    if (System.currentTimeMillis() - stateEnteredMs > 4500L) {
      abort(client);
      return;
    }

    switch (state) {
      case OPEN_E -> {
        if (!delay.canAct(HumanDelay.ActionType.GUI_CLICK)) return;
        client.setScreen(new InventoryScreen(p));
        delay.markActed(HumanDelay.ActionType.GUI_OPEN_WAIT);
        transition(State.WAIT_OPEN);
      }

      case WAIT_OPEN -> {
        if (!(client.currentScreen instanceof InventoryScreen)) {
          if (System.currentTimeMillis() - stateEnteredMs > 600L) abort(client);
          return;
        }
        if (!delay.canAct(HumanDelay.ActionType.GUI_OPEN_WAIT)) return;
        transition(State.CLICK_MOVE);
      }

      case CLICK_MOVE -> {
        if (!(client.currentScreen instanceof InventoryScreen)) {
          state = State.IDLE;
          return;
        }
        if (!delay.canAct(HumanDelay.ActionType.GUI_CLICK)) return;

        int syncId = p.playerScreenHandler.syncId;
        if (!p.playerScreenHandler.getCursorStack().isEmpty()) {
          for (int i = 9; i < 45 && i < p.playerScreenHandler.slots.size(); i++) {
            if (p.playerScreenHandler.getSlot(i).getStack().isEmpty()) {
              client.interactionManager.clickSlot(syncId, i, 0, SlotActionType.PICKUP, p);
              delay.markActed(HumanDelay.ActionType.GUI_CLICK);
              return;
            }
          }
          abort(client);
          return;
        }

        int srcSlot = -1;
        int maxSlot = Math.min(36, p.playerScreenHandler.slots.size());
        for (int i = 9; i < maxSlot; i++) {
          ItemStack s = p.playerScreenHandler.getSlot(i).getStack();
          if (!s.isEmpty() && s.isOf(targetItem)) { srcSlot = i; break; }
        }

        if (srcSlot == -1) {
          closeE(client, delay);
          return;
        }

        PlayerInventory inv = p.getInventory();
        int emptyHotbar = -1;
        for (int i = 0; i < 9; i++) {
          if (inv.getStack(i).isEmpty()) { emptyHotbar = i; break; }
        }

        if (emptyHotbar != -1) {
          client.interactionManager.clickSlot(syncId, srcSlot, 0, SlotActionType.QUICK_MOVE, p);
        } else {
          int dest = pickSafeHotbar(inv, targetHotbarSlot, targetItem);
          client.interactionManager.clickSlot(syncId, srcSlot, dest, SlotActionType.SWAP, p);
        }

        delay.markActed(HumanDelay.ActionType.GUI_CLICK);
        delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
        transition(State.WAIT_CLOSE);
      }

      case WAIT_CLOSE -> {
        if (!delay.canAct(HumanDelay.ActionType.GUI_CLOSE_WAIT)) return;
        closeE(client, delay);
      }

      case IDLE -> {}
    }
  }

  private void closeE(MinecraftClient client, HumanDelay delay) {
    ClientPlayerEntity p = client.player;
    if (p != null) {
      p.closeHandledScreen();
      if (client.currentScreen instanceof InventoryScreen) client.setScreen(null);
      if (targetItem != null) {
        for (int i = 0; i < 9; i++) {
          if (p.getInventory().getStack(i).isOf(targetItem)) {
            InvHelper.setSelectedSlot(p.getInventory(), i);
            break;
          }
        }
      }
    }
    delay.markActed(HumanDelay.ActionType.SWITCH_HOTBAR);
    state = State.IDLE;
    targetItem = null;
  }

  private int pickSafeHotbar(PlayerInventory inv, int preferred, Item incoming) {
    int clamped = Math.max(0, Math.min(8, preferred));
    if (isSafe(inv.getStack(clamped), incoming)) return clamped;
    for (int i = 8; i >= 0; i--) if (isSafe(inv.getStack(i), incoming)) return i;
    return clamped;
  }

  private boolean isSafe(ItemStack s, Item incoming) {
    if (s.isEmpty() || s.isOf(incoming)) return true;
    if (s.isOf(Items.COOKED_BEEF) || s.isOf(Items.TOTEM_OF_UNDYING) || s.isOf(Items.WATER_BUCKET)) return false;
    return s.getMaxDamage() == 0;
  }

  private void transition(State next) {
    this.state = next;
    this.stateEnteredMs = System.currentTimeMillis();
  }
}
