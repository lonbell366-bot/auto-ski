package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbCore.InvHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

public final class AtbEatCoop {

    private AtbEatCoop() {}

    // ===================== 1. AUTO EAT (CHI AN THIT BO CHIN <= 3 DUI) =====================
    public static final class AutoEat {
        private boolean eating = false;
        private int previousSlot = -1;
        private long releaseAfterMs = 0L;

        public boolean isEating() { return eating; }

        public boolean shouldStartEating(ClientPlayerEntity player) {
            if (!Config.get().autoEatEnabled || player.isCreative() || player.isSpectator()) return false;
            if (player.getHungerManager().getFoodLevel() > Config.get().autoEatHungerThreshold) return false;
            return InvHelper.hasItemAnywhere(player.getInventory(), Items.COOKED_BEEF);
        }

        public void tick(MinecraftClient client, HumanDelay delay) {
            ClientPlayerEntity player = client.player;
            if (player == null || client.interactionManager == null) { stopEating(client); return; }

            if (!eating) {
                if (!shouldStartEating(player) || !delay.canAct(HumanDelay.ActionType.EAT_REACT)) return;
                previousSlot = InvHelper.getSelectedSlot(player.getInventory());
                if (!InvHelper.ensureItemInMainHand(client, Items.COOKED_BEEF, Config.get().foodHotbarSlot, delay)) return;

                eating = true;
                delay.markActed(HumanDelay.ActionType.EAT_REACT);
                client.options.useKey.setPressed(true);
                client.interactionManager.interactItem(player, Hand.MAIN_HAND);
                return;
            }

            boolean fullEnough = player.getHungerManager().getFoodLevel() >= Config.get().autoEatStopThreshold;
            boolean stillBeef = player.getMainHandStack().isOf(Items.COOKED_BEEF);

            if (fullEnough || !stillBeef) {
                if (releaseAfterMs == 0L) {
                    releaseAfterMs = System.currentTimeMillis() + HumanDelay.sampleGaussian(90, 210, 145, 30);
                    return;
                }
                if (System.currentTimeMillis() >= releaseAfterMs) {
                    stopEating(client);
                    if (previousSlot >= 0 && previousSlot < 9 && delay.canAct(HumanDelay.ActionType.SWITCH_HOTBAR)) {
                        InvHelper.setSelectedSlot(player.getInventory(), previousSlot);
                        delay.markActed(HumanDelay.ActionType.SWITCH_HOTBAR);
                    }
                    previousSlot = -1;
                    releaseAfterMs = 0L;
                }
                return;
            }

            if (!player.isUsingItem() && delay.canAct(HumanDelay.ActionType.EAT_REACT)) {
                client.options.useKey.setPressed(true);
                client.interactionManager.interactItem(player, Hand.MAIN_HAND);
                delay.markActed(HumanDelay.ActionType.EAT_REACT);
            }
        }

        public void stopEating(MinecraftClient client) {
            if (eating && client != null && client.options != null) {
                client.options.useKey.setPressed(false);
            }
            eating = false;
            releaseAfterMs = 0L;
        }
    }

    // ===================== 2. XAY CHUNG CO-OP (5+ ACC) =====================
    public static final class CoopSync {
        private record Claim(String workerId, long expiresAtMs) {}

        private final String myWorkerId;
        private int minZ = 0, maxZ = 0;
        private final Map<BlockPos, Claim> claims = new ConcurrentHashMap<>();
        private final Map<String, BlockPos> teammatePos = new ConcurrentHashMap<>();
        private final Map<String, Integer> completedLayer = new ConcurrentHashMap<>();

        private ServerSocket serverSocket;
        private Socket clientSocket;
        private PrintWriter clientOut;
        private final List<PrintWriter> hostClients = new CopyOnWriteArrayList<>();
        private final ExecutorService pool = Executors.newCachedThreadPool();

        public CoopSync(String myWorkerId) { this.myWorkerId = myWorkerId; }

        public void configureBounds(int minZ, int maxZ) { this.minZ = minZ; this.maxZ = maxZ; }

        public void startNetwork() {
            stopNetwork();
            Config cfg = Config.get();
            if (!cfg.coopEnabled) return;

            if (cfg.coopIsHost) {
                pool.submit(() -> {
                    try {
                        serverSocket = new ServerSocket(cfg.coopPort);
                        while (!serverSocket.isClosed()) {
                            Socket s = serverSocket.accept();
                            PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
                            hostClients.add(out);
                            pool.submit(() -> readLoop(s, out));
                        }
                    } catch (IOException ignored) {}
                });
            } else {
                pool.submit(() -> {
                    try {
                        clientSocket = new Socket(cfg.coopHostAddress, cfg.coopPort);
                        clientOut = new PrintWriter(new OutputStreamWriter(clientSocket.getOutputStream(), StandardCharsets.UTF_8), true);
                        readLoop(clientSocket, null);
                    } catch (IOException ignored) {}
                });
            }
        }

        public void stopNetwork() {
            try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) {}
            try { if (clientSocket != null) clientSocket.close(); } catch (IOException ignored) {}
            hostClients.clear();
            clientOut = null;
        }

        private void readLoop(Socket socket, PrintWriter senderIfHost) {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    handle(line);
                    if (senderIfHost != null) broadcastFromHost(line, senderIfHost);
                }
            } catch (IOException ignored) {
            } finally {
                if (senderIfHost != null) hostClients.remove(senderIfHost);
            }
        }

        private void send(String msg) {
            if (!isEnabled()) return;
            if (Config.get().coopIsHost) broadcastFromHost(msg, null);
            else if (clientOut != null) clientOut.println(msg);
        }

        private void broadcastFromHost(String msg, PrintWriter exclude) {
            for (PrintWriter out : hostClients) {
                if (out != exclude) out.println(msg);
            }
        }

        private void handle(String line) {
            String[] p = line.split("\\|");
            if (p.length < 5 || p[1].equals(myWorkerId)) return;
            try {
                BlockPos pos = new BlockPos(Integer.parseInt(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4]));
                switch (p[0]) {
                    case "CLAIM" -> claims.put(pos, new Claim(p[1], System.currentTimeMillis() + 8000L));
                    case "RELEASE" -> claims.remove(pos);
                    case "POS" -> teammatePos.put(p[1], pos);
                    case "LAYER_DONE" -> completedLayer.put(p[1], pos.getY());
                }
            } catch (NumberFormatException ignored) {}
        }

        public boolean isEnabled() { return Config.get().coopEnabled && Config.get().coopTotalWorkers > 1; }

        public boolean canWorkOn(BlockPos pos) {
            cleanup();
            Claim c = claims.get(pos);
            return c == null || c.workerId.equals(myWorkerId);
        }

        public synchronized boolean claimBlock(BlockPos pos) {
            cleanup();
            Claim c = claims.get(pos);
            if (c != null && !c.workerId.equals(myWorkerId)) return false;
            claims.put(pos, new Claim(myWorkerId, System.currentTimeMillis() + 8000L));
            send("CLAIM|" + myWorkerId + "|" + pos.getX() + "|" + pos.getY() + "|" + pos.getZ());
            return true;
        }

        public synchronized void releaseBlock(BlockPos pos) {
            Claim c = claims.get(pos);
            if (c != null && c.workerId.equals(myWorkerId)) {
                claims.remove(pos);
                send("RELEASE|" + myWorkerId + "|" + pos.getX() + "|" + pos.getY() + "|" + pos.getZ());
            }
        }

        public void broadcastMyPosition(BlockPos pos) {
            if (isEnabled()) send("POS|" + myWorkerId + "|" + pos.getX() + "|" + pos.getY() + "|" + pos.getZ());
        }

        public boolean isInMySector(BlockPos pos) {
            if (!isEnabled()) return true;
            int total = Math.max(1, Config.get().coopTotalWorkers);
            int idx = Math.max(0, Math.min(total - 1, Config.get().coopSectorIndex));
            int band = Math.max(1, (int) Math.ceil((double) Math.max(1, maxZ - minZ + 1) / total));
            int startZ = minZ + idx * band;
            return pos.getZ() >= startZ && pos.getZ() <= startZ + band - 1;
        }

        public double getAvoidancePenalty(BlockPos node) {
            double pen = 0.0;
            for (BlockPos p : teammatePos.values()) {
                double d2 = node.getSquaredDistance(p);
                if (d2 <= 2.25) pen += 65.0;
                else if (d2 <= 6.25) pen += 22.0;
            }
            return pen;
        }

        public boolean tryAdvanceLayer(int y) {
            completedLayer.put(myWorkerId, y);
            send("LAYER_DONE|" + myWorkerId + "|0|" + y + "|0");
            if (!isEnabled()) return true;
            if (completedLayer.size() < Config.get().coopTotalWorkers) return false;
            return completedLayer.values().stream().allMatch(v -> v >= y);
        }

        private void cleanup() {
            long now = System.currentTimeMillis();
            claims.entrySet().removeIf(e -> e.getValue().expiresAtMs < now);
        }
    }
              }
