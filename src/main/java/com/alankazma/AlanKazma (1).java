package com.alankazma;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

public class AlanKazma implements ClientModInitializer {
    private boolean areaMode = false;   // kazma açık mı
    private boolean pressing = false;   // alan modu tuş basıyor mu
    private BlockPos corner1, corner2;
    private int depth = 1;
    private final HashSet<BlockPos> skipped = new HashSet<>(); // ulaşılamayan bloklar
    private BlockPos goal = null;       // yürünen hedef
    private double bestDist;
    private float walkYaw;
    private int stuck = 0, turn = 0, turnTicks = 0;
    private boolean guard = false;      // tehlikede oyundan çık

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, ctx) ->
            dispatcher.register(ClientCommands.literal("alan")
                .then(ClientCommands.literal("1").executes(c -> { selectCorner(Minecraft.getInstance(), 1); return 1; }))
                .then(ClientCommands.literal("2").executes(c -> { selectCorner(Minecraft.getInstance(), 2); return 1; }))
                .then(ClientCommands.literal("basla").executes(c -> {
                    if (corner1 == null || corner2 == null) {
                        c.getSource().sendFeedback(Component.literal("§cÖnce /alan 1 ve /alan 2 yap"));
                        return 0;
                    }
                    areaMode = true;
                    skipped.clear();
                    goal = null;
                    c.getSource().sendFeedback(Component.literal("§aKazma başladı"));
                    return 1;
                }))
                .then(ClientCommands.literal("guvenlik").executes(c -> {
                    guard = !guard;
                    c.getSource().sendFeedback(Component.literal(guard ? "§aGüvenlik açık" : "§cGüvenlik kapalı"));
                    return 1;
                }))
                .then(ClientCommands.literal("dur").executes(c -> {
                    stop(Minecraft.getInstance(), "§cKazma durdu");
                    return 1;
                }))
                .then(ClientCommands.literal("derinlik")
                    .then(ClientCommands.argument("blok", IntegerArgumentType.integer(1, 64))
                        .executes(c -> {
                            depth = IntegerArgumentType.getInteger(c, "blok");
                            c.getSource().sendFeedback(Component.literal("§aDerinlik: " + depth));
                            return 1;
                        })))));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.level == null || mc.player == null) {
                areaMode = false;
                corner1 = corner2 = null;
                return;
            }
            if (guard) {
                String reason = null;
                if (mc.player.getHealth() <= 10) reason = "Can azaldı";
                else if (mc.player.isInLava() || mc.player.isOnFire()) reason = "Yanıyorsun";
                else if (mc.player.getFoodData().getFoodLevel() <= 6) reason = "Açlık azaldı";
                if (reason != null) {
                    quit(mc, reason);
                    return;
                }
            }
            if (areaMode) mineArea(mc);
        });
    }

    private static void say(Minecraft mc, String text) {
        mc.player.sendSystemMessage(Component.literal(text));
    }

    private void selectCorner(Minecraft mc, int number) {
        if (mc.player == null) return;
        if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
            say(mc, "§cBir bloğa bakarken yaz");
            return;
        }
        if (areaMode) stop(mc, "§cKazma durdu");
        if (number == 1) corner1 = hit.getBlockPos();
        else corner2 = hit.getBlockPos();
        say(mc, "§a" + number + ". köşe seçildi: " + hit.getBlockPos().toShortString());
    }

    private int minX() { return Math.min(corner1.getX(), corner2.getX()); }
    private int maxX() { return Math.max(corner1.getX(), corner2.getX()); }
    private int minZ() { return Math.min(corner1.getZ(), corner2.getZ()); }
    private int maxZ() { return Math.max(corner1.getZ(), corner2.getZ()); }
    private int top() { return Math.max(corner1.getY(), corner2.getY()); }
    private int bottom() { return top() - depth + 1; }

    private boolean inArea(BlockPos p) {
        return p.getX() >= minX() && p.getX() <= maxX() && p.getZ() >= minZ() && p.getZ() <= maxZ()
            && p.getY() >= bottom() && p.getY() <= top();
    }

    private void stop(Minecraft mc, String text) {
        areaMode = false;
        pressing = false;
        goal = null;
        mc.options.keyAttack.setDown(false);
        mc.options.keyUp.setDown(false);
        mc.options.keyJump.setDown(false);
        say(mc, text);
    }

    // kazılacak blok mu: hava, sıvı, kırılmaz ya da lava komşusu olmasın
    private boolean mineable(Minecraft mc, BlockPos p) {
        BlockState state = mc.level.getBlockState(p);
        if (state.isAir() || !state.getFluidState().isEmpty()) return false;
        if (state.getDestroySpeed(mc.level, p) < 0) return false;
        for (BlockPos n : new BlockPos[] {p.above(), p.below(), p.north(), p.south(), p.east(), p.west()}) {
            if (mc.level.getBlockState(n).is(Blocks.LAVA)) return false;
        }
        return true;
    }

    private void autoStop(Minecraft mc, String text) {
        stop(mc, text);
        if (guard) quit(mc, text);
    }

    private void quit(Minecraft mc, String reason) {
        if (areaMode) stop(mc, reason);
        guard = false;
        mc.player.connection.getConnection().disconnect(Component.literal("Alan Kazma: " + reason));
    }

    private void mineArea(Minecraft mc) {
        mc.options.keyUp.setDown(false);
        mc.options.keyJump.setDown(false);

        List<BlockPos> left = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(minX(), bottom(), minZ(), maxX(), top(), maxZ())) {
            if (mineable(mc, p)) left.add(p.immutable());
        }
        if (left.isEmpty()) {
            autoStop(mc, "§aAlan bitti (lava yanındaki bloklar bırakıldı)");
            return;
        }

        // önce üst katman, sonra en yakın
        Vec3 eye = mc.player.getEyePosition();
        left.sort(Comparator.<BlockPos>comparingInt(p -> -p.getY())
            .thenComparingDouble(p -> eye.distanceToSqr(Vec3.atCenterOf(p))));

        double reach = mc.player.blockInteractionRange();
        for (BlockPos p : left) {
            Vec3 target = Vec3.atCenterOf(p);
            if (eye.distanceTo(target) > reach) continue;
            look(mc, eye, target);
            if (mc.player.pick(reach, 1.0f, false) instanceof BlockHitResult hit
                    && hit.getType() == HitResult.Type.BLOCK
                    && inArea(hit.getBlockPos()) && mineable(mc, hit.getBlockPos())
                    && !unsafeFloor(mc, hit.getBlockPos())) {
                if (!pickTool(mc, mc.level.getBlockState(hit.getBlockPos()))) {
                    autoStop(mc, "§cSağlam kazma/kürek kalmadı");
                    return;
                }
                mc.options.keyShift.setDown(false);
                goal = null;
                pressing = true;
                mc.options.keyAttack.setDown(true);
                return;
            }
        }

        // uzanamıyorsa bir hedef seçip ona yürü
        if (pressing) {
            mc.options.keyAttack.setDown(false);
            pressing = false;
        }
        if (!mc.player.onGround()) { // zıplarken ileri gitmeye devam et, yoksa basamak çıkamaz
            if (goal != null && !danger(mc, walkYaw)) {
                mc.player.setYRot(walkYaw);
                mc.options.keyUp.setDown(true);
            }
            return;
        }

        if (goal == null || !mineable(mc, goal) || skipped.contains(goal)) {
            goal = null;
            for (BlockPos p : left) {
                if (!skipped.contains(p)) { goal = p; break; }
            }
            if (goal == null) {
                autoStop(mc, "§eKalan " + left.size() + " bloğa ulaşamıyorum, durdum");
                return;
            }
            bestDist = Double.MAX_VALUE;
            stuck = 0;
            turnTicks = 0;
        }

        Vec3 g = Vec3.atCenterOf(goal);
        double dx = g.x - mc.player.getX(), dz = g.z - mc.player.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < bestDist - 0.3) { bestDist = dist; stuck = 0; }
        else stuck++;
        if (stuck > 80 || dist < 0.5) { // 4 saniyedir yaklaşamıyor: bu bloğu atla
            skipped.add(goal);
            goal = null;
            return;
        }

        // düz gidemiyorsa yanlardan dolaş, seçtiği yönde bir süre kalsın
        double base = Math.toDegrees(Math.atan2(dz, dx)) - 90;
        if (turnTicks > 0) turnTicks--;
        if (turnTicks == 0 || danger(mc, base + turn)) {
            Integer found = null;
            for (int t : new int[] {0, 45, -45, 90, -90}) {
                if (!danger(mc, base + t)) { found = t; break; }
            }
            if (found == null) {
                skipped.add(goal);
                goal = null;
                return;
            }
            turn = found;
            turnTicks = turn == 0 ? 0 : 20;
        }
        walkYaw = (float) (base + turn);
        mc.player.setYRot(walkYaw);
        mc.player.setXRot(20);
        mc.options.keyUp.setDown(true);
        if (mc.player.horizontalCollision) mc.options.keyJump.setDown(true);
    }

    // o yönde lava ya da 3 bloktan derin boşluk var mı
    private boolean danger(Minecraft mc, double yaw) {
        double rad = Math.toRadians(yaw);
        BlockPos ahead = BlockPos.containing(mc.player.getX() - Math.sin(rad) * 0.9,
            mc.player.getY(), mc.player.getZ() + Math.cos(rad) * 0.9);
        for (int i = 0; i <= 3; i++) {
            BlockState s = mc.level.getBlockState(ahead.below(i));
            if (s.is(Blocks.LAVA)) return true;
            if (i > 0 && !s.isAir()) return false;
        }
        return true;
    }

    // ayağının altındaki bloğu kırınca derine ya da lavaya düşecekse dokunma
    private boolean unsafeFloor(Minecraft mc, BlockPos p) {
        if (!p.equals(mc.player.blockPosition().below())) return false;
        for (int i = 1; i <= 3; i++) {
            BlockState s = mc.level.getBlockState(p.below(i));
            if (s.is(Blocks.LAVA)) return true;
            if (!s.isAir()) return false;
        }
        return true;
    }

    // hotbar'dan bloğa uygun aleti seç: toprak/çakıl kürek, taş kazma
    private boolean pickTool(Minecraft mc, BlockState state) {
        var inv = mc.player.getInventory();
        var wanted = state.is(BlockTags.MINEABLE_WITH_SHOVEL) ? ItemTags.SHOVELS : ItemTags.PICKAXES;
        for (var tag : List.of(wanted, ItemTags.PICKAXES)) {
            for (int i = 0; i < 9; i++) {
                var item = inv.getItem(i);
                if (item.is(tag) && item.getMaxDamage() - item.getDamageValue() >= 10) {
                    inv.setSelectedSlot(i);
                    return true;
                }
            }
        }
        return false;
    }

    private static void look(Minecraft mc, Vec3 eye, Vec3 target) {
        double dx = target.x - eye.x, dy = target.y - eye.y, dz = target.z - eye.z;
        mc.player.setYRot((float) Math.toDegrees(Math.atan2(dz, dx)) - 90);
        mc.player.setXRot((float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
    }
}
