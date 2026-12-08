package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.InvHelper;
import com.smartatb.AtbEatCoop.CoopSync;
import com.smartatb.AtbSchem.SchematicLoader;
import com.smartatb.AtbSchem.SchematicModel;
import com.smartatb.AtbWorld.BuildEngine;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.debug.gizmo.GizmoDrawing;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

public final class SmartAtbClient implements ClientModInitializer {

    private static final KeyBinding.Category SMARTATB_CATEGORY =
        KeyBinding.Category.create(Identifier.of("smartatb", "main"));

    private BuildEngine engine;
    private SchematicModel loadedModel;
    private KeyBinding openMenuKey;
    private KeyBinding toggleBuildKey;
    private KeyBinding easyPlaceKey;
    private BlockPos manualEasyPlaceTarget = null;

    @Override
    public void onInitializeClient() {
        CoopSync coop = new CoopSync("acc-" + UUID.randomUUID().toString().substring(0, 8));
        this.engine = new BuildEngine(coop);

        this.openMenuKey = KeyBindingHelper.registerKeyBinding(
            new KeyBinding("key.smartatb.menu", GLFW.GLFW_KEY_F8, SMARTATB_CATEGORY)
        );
        this.easyPlaceKey = KeyBindingHelper.registerKeyBinding(
            new KeyBinding("key.smartatb.easyplace", GLFW.GLFW_KEY_F9, SMARTATB_CATEGORY)
        );
        this.toggleBuildKey = KeyBindingHelper.registerKeyBinding(
            new KeyBinding("key.smartatb.toggle", GLFW.GLFW_KEY_F10, SMARTATB_CATEGORY)
        );

        ClientSendMessageEvents.ALLOW_CHAT.register(this::handleBbCommand);
        ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);

        HudElementRegistry.addLast(
            Identifier.of("smartatb", "progress_hud"),
            (drawContext, tickCounter) -> renderHud(drawContext)
        );

        WorldRenderEvents.BEFORE_BLOCK_OUTLINE.register((context, hitResult) -> {
            renderCyanTargetBeam();
            return true;
        });
    }

    private void onEndTick(MinecraftClient client) {
        while (openMenuKey.wasPressed()) {
            client.setScreen(new ConfigScreen(engine));
        }

        while (toggleBuildKey.wasPressed()) {
            boolean next = !engine.isRunning();
            engine.setRunning(next, client);
            if (client.player != null) {
                client.player.sendMessage(Text.literal(
                    engine.isRunning() ? "§a[SmartATB] BAT - Dang quet & xay" : "§e[SmartATB] TAT"
                ), true);
            }
        }

        manualEasyPlaceTarget = null;
        if (!engine.isRunning() && Config.get().easyPlaceEnabled && client.player != null && client.world != null) {
            if (easyPlaceKey.isPressed()) {
                Optional<LitematicaBridge.SchematicHit> hitOpt =
                    LitematicaBridge.raycastSchematicTarget(client, engine.getPlanner(), Config.get().maxPlaceReach);
                if (hitOpt.isPresent()) {
                    LitematicaBridge.SchematicHit hit = hitOpt.get();
                    manualEasyPlaceTarget = hit.pos();
                    engine.getEasyPlace().tryAssistManualPlace(
                        client, hit.pos(), hit.state(), engine.getDelay(), engine.getRotator()
                    );
                }
            } else {
                engine.getEasyPlace().releaseManualSneakIfHeld(client);
            }
        }

        engine.onTick(client);
    }

    private void renderCyanTargetBeam() {
        if (!Config.get().showCyanBeam) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) return;

        BlockPos targetBlock = engine.getCurrentTargetBlock();
        Vec3d targetPoint = engine.getCurrentTargetPoint();
        if (targetBlock == null && manualEasyPlaceTarget != null) {
            targetBlock = manualEasyPlaceTarget;
            targetPoint = Vec3d.ofCenter(targetBlock);
        }
        if (targetBlock == null || targetPoint == null) return;

        Vec3d eye = client.player.getEyePos();
        Vec3d look = client.player.getRotationVec(1.0f);
        Vec3d start = eye.add(look.multiply(0.45)).add(0.0, -0.18, 0.0);

        int cyanBeam = 0xFF00D8FF;
        int cyanBox  = 0xFF38BDF8;

        GizmoDrawing.line(start, targetPoint, cyanBeam, 3.0f);
        drawWireBox(targetBlock, cyanBox, 2.0f);
    }

    private void drawWireBox(BlockPos pos, int color, float width) {
        double x1 = pos.getX(), y1 = pos.getY(), z1 = pos.getZ();
        double x2 = x1 + 1.0, y2 = y1 + 1.0, z2 = z1 + 1.0;

        Vec3d p000 = new Vec3d(x1, y1, z1), p100 = new Vec3d(x2, y1, z1);
        Vec3d p010 = new Vec3d(x1, y2, z1), p110 = new Vec3d(x2, y2, z1);
        Vec3d p001 = new Vec3d(x1, y1, z2), p101 = new Vec3d(x2, y1, z2);
        Vec3d p011 = new Vec3d(x1, y2, z2), p111 = new Vec3d(x2, y2, z2);

        GizmoDrawing.line(p000, p100, color, width);
        GizmoDrawing.line(p100, p101, color, width);
        GizmoDrawing.line(p101, p001, color, width);
        GizmoDrawing.line(p001, p000, color, width);

        GizmoDrawing.line(p010, p110, color, width);
        GizmoDrawing.line(p110, p111, color, width);
        GizmoDrawing.line(p111, p011, color, width);
        GizmoDrawing.line(p011, p010, color, width);

        GizmoDrawing.line(p000, p010, color, width);
        GizmoDrawing.line(p100, p110, color, width);
        GizmoDrawing.line(p101, p111, color, width);
        GizmoDrawing.line(p001, p011, color, width);
    }

    private boolean handleBbCommand(String raw) {
        if (!raw.startsWith(".bb")) return true;
        MinecraftClient client = MinecraftClient.getInstance();
        String[] args = raw.trim().split("\\s+");

        if (args.length == 1 || args[1].equalsIgnoreCase("help")) {
            chat(client, "§a[SmartATB] Lenh .bb:");
            chat(client, "§7.bb start / stop §f- Bat ATB (tu quet Litematica & xay) / Tat");
            chat(client, "§7.bb load <file> §f- Tai file tu .minecraft/schematics/");
            chat(client, "§7.bb origin §f- Dat goc schem ngay chan");
            chat(client, "§7.bb coop host <so_acc> [port] §f- Mo phong xay chung");
            chat(client, "§7.bb coop join <ip> <port> <sector> <so_acc>");
            return false;
        }

        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "load" -> {
                if (args.length < 3) { chat(client, "§cDung: .bb load <ten_file>"); return false; }
                Path path = client.runDirectory.toPath().resolve("schematics").resolve(args[2]);
                try {
                    loadedModel = SchematicLoader.load(path);
                    if (client.player != null) loadedModel.setOrigin(client.player.getBlockPos());
                    engine.getPlanner().load(loadedModel.getName(), loadedModel.toWorldBlocks(), engine.getCoop());
                    chat(client, "§aDa tai " + loadedModel.getName() + " (" + loadedModel.getTotalBlockCount() + " blocks). Bam F10 de xay.");
                } catch (Exception e) {
                    chat(client, "§cLoi tai file: " + e.getMessage());
                }
            }
            case "origin" -> {
                if (loadedModel == null || client.player == null) { chat(client, "§cChua tai schem."); return false; }
                BlockPos pos = client.player.getBlockPos();
                loadedModel.setOrigin(pos);
                engine.getPlanner().load(loadedModel.getName(), loadedModel.toWorldBlocks(), engine.getCoop());
                chat(client, "§aDat goc schem tai " + pos.toShortString());
            }
            case "start" -> engine.setRunning(true, client);
            case "stop" -> engine.setRunning(false, client);
            case "coop" -> handleCoop(client, args);
            default -> chat(client, "§cGo .bb help de xem lenh.");
        }
        return false;
    }

    private void handleCoop(MinecraftClient client, String[] args) {
        Config cfg = Config.get();
        try {
            if (args.length >= 4 && args[2].equalsIgnoreCase("host")) {
                cfg.coopEnabled = true;
                cfg.coopIsHost = true;
                cfg.coopSectorIndex = 0;
                cfg.coopTotalWorkers = Integer.parseInt(args[3]);
                cfg.coopPort = args.length >= 5 ? Integer.parseInt(args[4]) : 25590;
                engine.getCoop().startNetwork();
                chat(client, "§aCo-op HOST port " + cfg.coopPort + " (" + cfg.coopTotalWorkers + " acc)");
            } else if (args.length >= 7 && args[2].equalsIgnoreCase("join")) {
                cfg.coopEnabled = true;
                cfg.coopIsHost = false;
                cfg.coopHostAddress = args[3];
                cfg.coopPort = Integer.parseInt(args[4]);
                cfg.coopSectorIndex = Integer.parseInt(args[5]);
                cfg.coopTotalWorkers = Integer.parseInt(args[6]);
                engine.getCoop().startNetwork();
                chat(client, "§aCo-op WORKER sector " + cfg.coopSectorIndex + "/" + cfg.coopTotalWorkers);
            } else {
                chat(client, "§cDung: .bb coop host <so_acc> [port] | .bb coop join <ip> <port> <sector> <so_acc>");
            }
        } catch (NumberFormatException e) {
            chat(client, "§cSai dinh dang so.");
        }
    }

    private void chat(MinecraftClient client, String msg) {
        if (client.player != null) client.player.sendMessage(Text.literal(msg), false);
    }

    private void renderHud(DrawContext ctx) {
        if (!Config.get().showHud) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null || client.options.hudHidden) return;

        int x = 10, y = 10, w = 240, h = 68;
        ctx.fill(x, y, x + w, y + h, 0xAA141821);
        ctx.fill(x, y, x + w, y + 2, engine.isRunning() ? 0xFF00D8FF : 0xFF6B7280);

        String title = "SmartATB [" + (engine.isRunning() ? "ON" : "OFF") + "] " + engine.getPlanner().getLoadedName();
        ctx.drawText(client.textRenderer, title, x + 7, y + 6, 0xFFFFFFFF, true);

        double pct = engine.getPlanner().getProgressPercent(client.world);
        String layer = String.format(Locale.US, "Tang Y: %d/%d | %.1f%%",
            engine.getPlanner().getCurrentY(), engine.getPlanner().getMaxY(), pct);
        ctx.drawText(client.textRenderer, layer, x + 7, y + 19, 0xFFE5E7EB, true);

        int buckets = InvHelper.countItem(client.player.getInventory(), Items.BUCKET);
        int beef = InvHelper.countItem(client.player.getInventory(), Items.COOKED_BEEF);
        String info = "Xo: " + buckets + "/" + Config.get().emptyBucketSellThreshold
            + " | Bo: " + beef + " | EP(F9): " + (Config.get().easyPlaceEnabled ? "ON" : "OFF");
        ctx.drawText(client.textRenderer, info, x + 7, y + 32, 0xFF93C5FD, true);
        ctx.drawText(client.textRenderer, "TT: " + engine.getStatus(), x + 7, y + 46, 0xFFFDE68A, true);

        int bx = x + 7, by = y + 59, bw = w - 14;
        ctx.fill(bx, by, bx + bw, by + 4, 0xFF374151);
        int fw = (int) Math.round(bw * Math.max(0.0, Math.min(100.0, pct)) / 100.0);
        ctx.fill(bx, by, bx + fw, by + 4, 0xFF00D8FF);
    }

    private static final class ConfigScreen extends Screen {
        private final BuildEngine engine;

        ConfigScreen(BuildEngine engine) {
            super(Text.literal("SmartATB 1.21.11 Settings"));
            this.engine = engine;
        }

        @Override
        protected void init() {
            Config cfg = Config.get();
            int cx = this.width / 2, y = 26, bw = 240, bh = 18, gap = 21;

            addBtn(cx, y, bw, bh, "AutoBuild (F10): " + onOff(engine.isRunning()), b -> {
                engine.setRunning(!engine.isRunning(), MinecraftClient.getInstance());
                b.setMessage(Text.literal("AutoBuild (F10): " + onOff(engine.isRunning())));
            }); y += gap;

            addBtn(cx, y, bw, bh, "Dat goc & leo len moi tang: " + onOff(cfg.cornerStepUpPerLayer), b -> {
                cfg.cornerStepUpPerLayer = !cfg.cornerStepUpPerLayer;
                b.setMessage(Text.literal("Dat goc & leo len moi tang: " + onOff(cfg.cornerStepUpPerLayer)));
            }); y += gap;

            addBtn(cx, y, bw, bh, "Tia xanh lam chi block dat: " + onOff(cfg.showCyanBeam), b -> {
                cfg.showCyanBeam = !cfg.showCyanBeam;
                b.setMessage(Text.literal("Tia xanh lam chi block dat: " + onOff(cfg.showCyanBeam)));
            }); y += gap;

            addBtn(cx, y, bw, bh, "Ngoi Sneak khi dat: " + onOff(cfg.sneakBeforePlace), b -> {
                cfg.sneakBeforePlace = !cfg.sneakBeforePlace;
                b.setMessage(Text.literal("Ngoi Sneak khi dat: " + onOff(cfg.sneakBeforePlace)));
            }); y += gap;

            addBtn(cx, y, bw, bh, "EasyPlace F9 (No Meteor): " + onOff(cfg.easyPlaceEnabled), b -> {
                cfg.easyPlaceEnabled = !cfg.easyPlaceEnabled;
                b.setMessage(Text.literal("EasyPlace F9 (No Meteor): " + onOff(cfg.easyPlaceEnabled)));
            }); y += gap;

            addBtn(cx, y, bw, bh, "Auto /order ca tang Y: " + onOff(cfg.autoOrderRestockEnabled), b -> {
                cfg.autoOrderRestockEnabled = !cfg.autoOrderRestockEnabled;
                b.setMessage(Text.literal("Auto /order ca tang Y: " + onOff(cfg.autoOrderRestockEnabled)));
            }); y += gap;

            addBtn(cx, y, bw, bh, "Auto /sell 8 xo rong: " + onOff(cfg.autoSellBucketsEnabled), b -> {
                cfg.autoSellBucketsEnabled = !cfg.autoSellBucketsEnabled;
                b.setMessage(Text.literal("Auto /sell 8 xo rong: " + onOff(cfg.autoSellBucketsEnabled)));
            }); y += gap;

            addBtn(cx, y, bw, bh, "AutoEat Thit Bo (<=3 dui): " + onOff(cfg.autoEatEnabled), b -> {
                cfg.autoEatEnabled = !cfg.autoEatEnabled;
                b.setMessage(Text.literal("AutoEat Thit Bo (<=3 dui): " + onOff(cfg.autoEatEnabled)));
            }); y += gap;

            addBtn(cx, y, bw, bh, "Co-op (" + cfg.coopTotalWorkers + " acc): " + onOff(cfg.coopEnabled), b -> {
                cfg.coopEnabled = !cfg.coopEnabled;
                if (cfg.coopEnabled) engine.getCoop().startNetwork();
                else engine.getCoop().stopNetwork();
                b.setMessage(Text.literal("Co-op (" + cfg.coopTotalWorkers + " acc): " + onOff(cfg.coopEnabled)));
            }); y += gap + 4;

            this.addDrawableChild(ButtonWidget.builder(Text.literal("Dong"), b -> this.close())
                .dimensions(cx - 60, y, 120, bh).build());
        }

        private void addBtn(int cx, int y, int bw, int bh, String label, ButtonWidget.PressAction action) {
            this.addDrawableChild(ButtonWidget.builder(Text.literal(label), action)
                .dimensions(cx - bw / 2, y, bw, bh).build());
        }

        private String onOff(boolean v) { return v ? "ON" : "OFF"; }

        @Override
        public void render(DrawContext context, int mouseX, int mouseY, float delta) {
            super.render(context, mouseX, mouseY, delta);
            context.drawCenteredTextWithShadow(this.textRenderer, this.title, this.width / 2, 10, 0xFFFFFFFF);
        }
    }
                   }
                                                                    
