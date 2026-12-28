package denzo;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayDeque;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

public class Combat {
    public enum M {
        AIM("Aim Bot"), ATTACK("Auto Attack"), FIGHT("Auto Fight"), DASH("Auto Dash"),
        SHIELD("Auto Shield Break"), PEARL("Auto EnderPearl Windball"), MACE("Auto Mace Attack");
        final String label;
        boolean on, open, wasDown;
        int key = -1;
        float anim, openAnim;
        M(String l) { label = l; }
    }

    static int pearlDelay = 1; // tick: 0, 1, 2 = 0ms, 50ms, 100ms
    private record Step(int ticks, Runnable run) {}
    private static final ArrayDeque<Step> steps = new ArrayDeque<>();
    private static int waited, sinceHit, tap, age, cool;
    private static boolean released, moving;
    private static Player locked;
    private static float lastYaw, lastPitch;

    static void toggle(M m) {
        if (M.FIGHT.on && (m == M.AIM || m == M.ATTACK)) {
            Esp.notify("!", "Once Auto Fight kapat");
            return;
        }
        m.on = !m.on;
        if (m == M.FIGHT && m.on) M.AIM.on = M.ATTACK.on = false;
        Esp.notify(m.on ? "ON" : "OFF", m.label);
    }

    static void tick(Minecraft mc) {
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null || mc.gameMode == null) {
            for (M m : M.values()) m.on = false;
            steps.clear();
            stop(mc);
            locked = null;
            return;
        }
        sinceHit++;
        age++;
        if (cool > 0) cool--;
        if (!steps.isEmpty()) {
            if (++waited >= steps.peek().ticks) {
                waited = 0;
                steps.poll().run.run();
            }
            return;
        }
        boolean dash = pressed(mc, M.DASH), pearl = pressed(mc, M.PEARL);
        if (mc.screen != null) { stop(mc); return; }
        if (dash) dash(mc, p);
        if (pearl) pearl(mc, p);
        if (!steps.isEmpty()) return;

        LivingEntity look = mc.hitResult instanceof EntityHitResult hr
                && hr.getEntity() instanceof LivingEntity e && e.isAlive() ? e : null;
        boolean falling = !p.onGround() && p.getDeltaMovement().y < -0.1;

        if (look instanceof Player t && cool == 0) {
            if (M.SHIELD.on && t.isBlocking() && (mc.options.keyAttack.isDown() || falling)
                    && !p.getMainHandItem().is(ItemTags.AXES)
                    && swapHit(mc, p, t, s -> s.is(ItemTags.AXES))) return;
            if (M.MACE.on && falling && !p.getMainHandItem().is(Items.MACE)
                    && swapHit(mc, p, t, s -> s.is(Items.MACE))) return;
        }

        if (!M.AIM.on && !M.FIGHT.on) locked = null;
        else aim(mc, p);

        if (M.FIGHT.on) fight(mc, p, look, falling);
        else {
            stop(mc);
            if (M.ATTACK.on && (look instanceof Player || look instanceof Animal) && !p.isUsingItem()) {
                ItemStack held = p.getMainHandItem();
                boolean weapon = held.is(ItemTags.SWORDS) || held.is(ItemTags.AXES);
                if (p.getAttackStrengthScale(0) >= 1 && (weapon || sinceHit >= 12)) hit(mc, p, look);
            }
        }
    }

    private static boolean valid(LocalPlayer p, Player t) {
        return t != p && t.isAlive() && !t.isSpectator() && !t.isCreative()
                && p.distanceTo(t) <= 5 && p.hasLineOfSight(t);
    }

    private static void aim(Minecraft mc, LocalPlayer p) {
        if (locked == null || locked.isRemoved() || !valid(p, locked)) {
            locked = null;
            for (Player t : mc.level.players())
                if (valid(p, t) && (locked == null || p.distanceTo(t) < p.distanceTo(locked))) locked = t;
            released = false;
            if (locked == null) return;
            lastYaw = p.getYRot();
            lastPitch = p.getXRot();
        }
        Vec3 d = locked.getEyePosition().subtract(p.getEyePosition());
        float yaw = (float) Math.toDegrees(Math.atan2(d.z, d.x)) - 90;
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        // hizli fare hareketi kilidi birakir, hedefe tekrar bakinca geri kilitlenir
        if (!released) {
            released = Math.abs(Mth.wrapDegrees(p.getYRot() - lastYaw)) > 25
                    || Math.abs(Mth.wrapDegrees(p.getXRot() - lastPitch)) > 20;
        } else if (Math.abs(Mth.wrapDegrees(p.getYRot() - yaw)) < 8 && Math.abs(p.getXRot() - pitch) < 10) {
            released = false;
        }
        if (released) return;
        p.setYRot(p.getYRot() + Mth.wrapDegrees(yaw - p.getYRot()));
        p.setXRot(pitch);
        lastYaw = p.getYRot();
        lastPitch = pitch;
    }

    private static void fight(Minecraft mc, LocalPlayer p, LivingEntity look, boolean falling) {
        if (locked == null || released) { stop(mc); return; }
        double dist = p.distanceTo(locked);
        if (tap > 0) tap--;
        moving = true;
        boolean left = (age / 12) % 2 == 0;
        mc.options.keyUp.setDown(tap == 0 && dist > 2.2);
        mc.options.keyDown.setDown(tap > 0); // w-tap / s-tap
        mc.options.keyLeft.setDown(left);
        mc.options.keyRight.setDown(!left);
        mc.options.keyJump.setDown(p.onGround() && dist < 4);
        p.setSprinting(tap == 0 && dist > 2.2 && !falling);
        if (look == locked && falling && p.getAttackStrengthScale(0) >= 1) {
            hit(mc, p, look);
            tap = 3;
        }
    }

    private static void stop(Minecraft mc) {
        if (!moving) return;
        moving = false;
        var o = mc.options;
        for (KeyMapping k : new KeyMapping[]{o.keyUp, o.keyDown, o.keyLeft, o.keyRight, o.keyJump}) k.setDown(false);
    }

    private static void hit(Minecraft mc, LocalPlayer p, LivingEntity t) {
        mc.gameMode.attack(p, t);
        p.swing(InteractionHand.MAIN_HAND);
        sinceHit = 0;
    }

    private static int find(LocalPlayer p, Predicate<ItemStack> test) {
        for (int i = 0; i < 9; i++) if (test.test(p.getInventory().getItem(i))) return i;
        return -1;
    }

    private static void back(LocalPlayer p, int slot) {
        steps.add(new Step(2, () -> p.getInventory().setSelectedSlot(slot)));
    }

    private static boolean swapHit(Minecraft mc, LocalPlayer p, LivingEntity t, Predicate<ItemStack> item) {
        int slot = find(p, item), old = p.getInventory().getSelectedSlot();
        if (slot < 0) return false;
        p.getInventory().setSelectedSlot(slot);
        hit(mc, p, t);
        back(p, old);
        cool = 10;
        return true;
    }

    private static boolean pressed(Minecraft mc, M m) {
        boolean down = m.on && m.key > 0 && InputConstants.isKeyDown(mc.getWindow(), m.key);
        boolean edge = down && !m.wasDown;
        m.wasDown = down;
        return edge;
    }

    private static void dash(Minecraft mc, LocalPlayer p) {
        int slot = find(p, s -> s.getItem().toString().endsWith("_spear")
                && s.getEnchantments().keySet().stream()
                .anyMatch(h -> h.getRegisteredName().equals("minecraft:lunge")));
        if (slot < 0) { Esp.notify("!", "Lunge mizrak yok"); return; }
        int old = p.getInventory().getSelectedSlot();
        p.getInventory().setSelectedSlot(slot);
        KeyMapping.click(KeyBindingHelper.getBoundKeyOf(mc.options.keyAttack));
        back(p, old);
    }

    private static void pearl(Minecraft mc, LocalPlayer p) {
        int pearl = find(p, s -> s.is(Items.ENDER_PEARL)), wind = find(p, s -> s.is(Items.WIND_CHARGE));
        if (pearl < 0 || wind < 0) { Esp.notify("!", "Pearl / Wind Charge yok"); return; }
        int old = p.getInventory().getSelectedSlot();
        p.getInventory().setSelectedSlot(pearl);
        mc.gameMode.useItem(p, InteractionHand.MAIN_HAND);
        Runnable charge = () -> {
            p.getInventory().setSelectedSlot(wind);
            float pitch = p.getXRot();
            if (pitch > 0) p.setXRot(-30); // yere degil havaya
            mc.gameMode.useItem(p, InteractionHand.MAIN_HAND);
            p.setXRot(pitch);
            back(p, old);
        };
        if (pearlDelay == 0) charge.run();
        else steps.add(new Step(pearlDelay, charge));
    }
}
