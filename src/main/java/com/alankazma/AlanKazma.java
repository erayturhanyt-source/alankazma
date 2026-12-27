package com.alankazma;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class AlanKazma implements ClientModInitializer {
    private boolean areaMode = false;   // kazma açık mı
    private boolean pressing = false;   // alan modu tuş basıyor mu
    private BlockPos corner1, corner2;
    private int depth = 1;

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
                    c.getSource().sendFeedback(Component.literal("§aKazma başladı"));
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

    private void mineArea(Minecraft mc) {
        var tool = mc.player.getMainHandItem();
        if (tool.isDamageableItem() && tool.getMaxDamage() - tool.getDamageValue() < 10) {
            stop(mc, "§cKazman kırılmak üzere, durdum");
            return;
        }
        mc.options.keyUp.setDown(false);
        mc.options.keyJump.setDown(false);

        List<BlockPos> left = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(minX(), bottom(), minZ(), maxX(), top(), maxZ())) {
            if (mineable(mc, p)) left.add(p.immutable());
        }
        if (left.isEmpty()) {
            stop(mc, "§aAlan bitti (lava yanındaki bloklar bırakıldı)");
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
                    && inArea(hit.getBlockPos()) && mineable(mc, hit.getBlockPos())) {
                pressing = true;
                mc.options.keyAttack.setDown(true);
                return;
            }
        }

        // uzanamıyorsa en yakın bloğa doğru yürü
        if (pressing) {
            mc.options.keyAttack.setDown(false);
            pressing = false;
        }
        Vec3 goal = Vec3.atCenterOf(left.get(0));
        look(mc, eye, new Vec3(goal.x, eye.y, goal.z));
        double dx = goal.x - eye.x, dz = goal.z - eye.z;
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 1) {
            stop(mc, "§eKalan bloklara ulaşamıyorum, yaklaşıp /alan basla yaz");
            return;
        }
        BlockPos ahead = BlockPos.containing(mc.player.getX() + dx / len, mc.player.getY(), mc.player.getZ() + dz / len);
        if (danger(mc, ahead)) {
            stop(mc, "§eÖnümde lava ya da uçurum var, durdum");
            return;
        }
        mc.options.keyUp.setDown(true);
        if (mc.player.horizontalCollision) mc.options.keyJump.setDown(true);
    }

    // önde lava var mı ya da 3 bloktan derin boşluk mu
    private boolean danger(Minecraft mc, BlockPos ahead) {
        for (int i = 0; i <= 3; i++) {
            BlockState s = mc.level.getBlockState(ahead.below(i));
            if (s.is(Blocks.LAVA)) return true;
            if (i > 0 && !s.isAir()) return false;
        }
        return true;
    }

    private static void look(Minecraft mc, Vec3 eye, Vec3 target) {
        double dx = target.x - eye.x, dy = target.y - eye.y, dz = target.z - eye.z;
        mc.player.setYRot((float) Math.toDegrees(Math.atan2(dz, dx)) - 90);
        mc.player.setXRot((float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
    }
}
