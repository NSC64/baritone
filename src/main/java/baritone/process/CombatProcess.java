/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.process;

import baritone.Baritone;
import baritone.api.process.ICombatProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.utils.Rotation;
import baritone.api.utils.input.Input;
import baritone.utils.BaritoneProcessHelper;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;

/**
 * Fights hostiles that engage the player (and players that attack first),
 * blocks with a shield while closing in, eats to heal, and flees at low
 * health. Temporary: the previously running process resumes afterwards.
 */
public final class CombatProcess extends BaritoneProcessHelper implements ICombatProcess {

    private Entity target;
    private boolean forcedCombat;
    private boolean forceEat;
    private boolean eating;
    private int slotBeforeCombat = -1;
    private int equippedForTargetId = -1;
    private int calcFailures;
    private int lastPlayerAttackerId = -1;
    private long lastPlayerAttackerExpiryTick;
    private final Map<Integer, Long> targetBlacklist = new HashMap<>();

    public CombatProcess(Baritone baritone) {
        super(baritone);
    }

    @Override
    public boolean isTemporary() {
        return true;
    }

    @Override
    public double priority() {
        return 10;
    }

    @Override
    public Entity getCurrentTarget() {
        return target;
    }

    @Override
    public void setForcedCombat(boolean forced) {
        this.forcedCombat = forced;
    }

    @Override
    public void setForceEat(boolean eat) {
        this.forceEat = eat;
    }

    private boolean combatOn() {
        return Baritone.settings().combatEnabled.value || forcedCombat;
    }

    private int tick() {
        LocalPlayer p = ctx.player();
        return p == null ? 0 : p.tickCount;
    }

    private void rememberAttackerIfHurt() {
        LocalPlayer p = ctx.player();
        if (p == null || p.hurtTime <= 0) {
            return;
        }
        // Vanilla remembers the last *mob* that hurt you. For players, infer
        // "whoever is right next to me right now" for a short window.
        if (!Baritone.settings().combatAttackPlayersWhenAttacked.value) {
            return;
        }
        for (Entity e : ctx.entities()) {
            if (e instanceof Player other && !other.isSpectator() && !e.equals(p)
                    && e.distanceToSqr(p) <= 36) {
                lastPlayerAttackerId = e.getId();
                lastPlayerAttackerExpiryTick = p.tickCount + 600L;
            }
        }
    }

    private boolean isBlacklisted(Entity e) {
        Long expiry = targetBlacklist.get(e.getId());
        return expiry != null && expiry > tick();
    }

    /**
     * Nearest hostile mob worth fighting, or a player that recently attacked
     * us. Mobs targeting us engage at full combatRange; idle mobs only at
     * half range so we don't go wandering off to pick fights.
     */
    private Entity pickTarget() {
        LocalPlayer p = ctx.player();
        if (p == null) {
            return null;
        }
        double range = Baritone.settings().combatRange.value;
        Entity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Entity e : ctx.entities()) {
            if (e == null || !e.isAlive() || e.equals(p) || isBlacklisted(e)) {
                continue;
            }
            double distSq = e.distanceToSqr(p);
            boolean hostile;
            double engageSq;
            if (e instanceof Player player) {
                if (player.isSpectator() || player.isAlliedTo(p)) {
                    continue;
                }
                hostile = Baritone.settings().combatAttackPlayersWhenAttacked.value
                        && e.getId() == lastPlayerAttackerId
                        && tick() < lastPlayerAttackerExpiryTick;
                engageSq = 32 * 32;
            } else if (e instanceof Enemy) {
                boolean targetingUs = e instanceof Mob mob && mob.getTarget() == p;
                double engage = targetingUs ? range : range / 2;
                hostile = true;
                engageSq = engage * engage;
            } else {
                continue;
            }
            if (hostile && distSq <= engageSq && distSq < bestDistSq) {
                best = e;
                bestDistSq = distSq;
            }
        }
        return best;
    }

    int findFoodSlot() {
        for (int i = 0; i < 9; i++) {
            ItemStack s = ctx.player().getInventory().getItem(i);
            if (!s.isEmpty() && s.get(DataComponents.FOOD) != null) {
                return i;
            }
        }
        return -1;
    }

    private boolean wantEat() {
        LocalPlayer p = ctx.player();
        if (p == null || findFoodSlot() < 0) {
            return false;
        }
        if (p.getFoodData().getFoodLevel() >= 20 && !forceEat) {
            return false;
        }
        if (forceEat) {
            return p.getHealth() < p.getMaxHealth();
        }
        return p.getHealth() <= Baritone.settings().combatHealHealth.value
                && p.getHealth() < p.getMaxHealth();
    }

    @Override
    public boolean isActive() {
        LocalPlayer p = ctx.player();
        if (p == null || ctx.world() == null || !p.isAlive()) {
            return false;
        }
        if (ctx.minecraft().screen != null) {
            // Player has a GUI open (inventory, chest, our menu, ...): hands off.
            return false;
        }
        if (!combatOn() && !forceEat) {
            return false;
        }
        rememberAttackerIfHurt();
        Entity picked = combatOn() ? pickTarget() : null;
        boolean eat = wantEat() && (picked == null || p.distanceToSqr(picked) > 64);
        if (picked != null && target != picked) {
            if (slotBeforeCombat < 0) {
                slotBeforeCombat = p.getInventory().getSelectedSlot();
            }
            calcFailures = 0;
        }
        if (picked == null && !eat) {
            target = null;
            return false;
        }
        target = picked;
        return true;
    }

    private void selectSlot(int slot) {
        LocalPlayer p = ctx.player();
        if (p.getInventory().getSelectedSlot() != slot) {
            p.getInventory().setSelectedSlot(slot);
            ctx.playerController().syncHeldItem();
        }
    }

    /**
     * 1.21.11 has no SwordItem/TieredItem classes anymore; score weapons from
     * the material tags instead (same tag list ToolSet uses, wooden=0 ..
     * netherite=5), with a bonus for swords over axes. -1 = not a weapon.
     */
    private static double weaponScore(ItemStack stack) {
        if (stack.isEmpty()) {
            return -1;
        }
        double score = -1;
        if (stack.is(ItemTags.SWORDS)) {
            score = 2;
        } else if (stack.is(ItemTags.AXES)) {
            score = 1;
        }
        if (score < 0) {
            return -1;
        }
        int material = 0;
        if (stack.is(ItemTags.WOODEN_TOOL_MATERIALS)) {
            material = 0;
        } else if (stack.is(ItemTags.STONE_TOOL_MATERIALS)) {
            material = 1;
        } else if (stack.is(ItemTags.IRON_TOOL_MATERIALS)) {
            material = 2;
        } else if (stack.is(ItemTags.GOLD_TOOL_MATERIALS)) {
            material = 3;
        } else if (stack.is(ItemTags.DIAMOND_TOOL_MATERIALS)) {
            material = 4;
        } else if (stack.is(ItemTags.NETHERITE_TOOL_MATERIALS)) {
            material = 5;
        }
        return score + material * 10;
    }

    private void equipBestWeapon() {
        if (!Baritone.settings().combatAutoEquipWeapon.value || target == null) {
            return;
        }
        if (equippedForTargetId == target.getId()) {
            return;
        }
        equippedForTargetId = target.getId();
        int bestSlot = -1;
        double bestScore = weaponScore(ctx.player().getMainHandItem());
        for (int i = 0; i < 9; i++) {
            double s = weaponScore(ctx.player().getInventory().getItem(i));
            if (s > bestScore) {
                bestScore = s;
                bestSlot = i;
            }
        }
        if (bestSlot >= 0) {
            selectSlot(bestSlot);
        }
    }

    private void lookAt(Entity e) {
        Vec3 from = ctx.playerHead();
        Vec3 to = e.getEyePosition();
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.toDegrees(Math.atan2(-dy, horiz));
        baritone.getLookBehavior().updateTarget(new Rotation(yaw, pitch), true);
    }

    private boolean hasShieldOffhand() {
        return ctx.player().getOffhandItem().is(Items.SHIELD);
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        LocalPlayer p = ctx.player();

        // Heal first if nothing is close enough to hit us right now.
        boolean eatNow = eating || (wantEat() && (target == null || p.distanceToSqr(target) > 64));
        if (eatNow && isSafeToCancel) {
            int food = findFoodSlot();
            if (food < 0 || (p.getHealth() >= p.getMaxHealth() && !forceEat)) {
                eating = false;
                baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
                if (slotBeforeCombat >= 0) {
                    selectSlot(slotBeforeCombat);
                    slotBeforeCombat = -1;
                }
            } else {
                if (!eating) {
                    if (slotBeforeCombat < 0) {
                        slotBeforeCombat = p.getInventory().getSelectedSlot();
                    }
                    eating = true;
                }
                selectSlot(food);
                baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, true);
                if (!p.isUsingItem()) {
                    ctx.playerController().processRightClick(p, ctx.world(), InteractionHand.MAIN_HAND);
                }
            }
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        eating = false;
        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);

        if (target == null || !target.isAlive()) {
            return null;
        }

        if (calcFailed) {
            calcFailures++;
            if (calcFailures > 4) {
                // Can't path to this one; ignore it for a while instead of
                // hammering the pathfinder every tick.
                targetBlacklist.put(target.getId(), tick() + 200L);
                logDirect("Combat: can't reach " + target.getName().getString() + ", ignoring it for now");
                target = null;
                return null;
            }
        } else {
            calcFailures = 0;
        }

        lookAt(target);
        equipBestWeapon();

        boolean fleeing = p.getHealth() <= Baritone.settings().combatFleeHealth.value;
        if (fleeing) {
            return new PathingCommand(
                    new baritone.api.pathing.goals.GoalRunAway(Baritone.settings().combatFleeDistance.value, target.blockPosition()),
                    PathingCommandType.REVALIDATE_GOAL_AND_PATH);
        }

        double attackRange = Baritone.settings().combatAttackRange.value;
        double distSq = p.distanceToSqr(target);
        if (distSq > attackRange * attackRange) {
            if (Baritone.settings().combatUseShield.value && hasShieldOffhand()) {
                baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, true);
            }
            return new PathingCommand(
                    new baritone.api.pathing.goals.GoalNear(target.blockPosition(), 2),
                    PathingCommandType.REVALIDATE_GOAL_AND_PATH);
        }

        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
        if (p.getAttackStrengthScale(0f) >= 0.9f && ctx.minecraft().gameMode != null) {
            ctx.minecraft().gameMode.attack(p, target);
            p.swing(InteractionHand.MAIN_HAND);
        }
        return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
    }

    @Override
    public void onLostControl() {
        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
        LocalPlayer p = ctx.player();
        if (p != null && slotBeforeCombat >= 0) {
            selectSlot(slotBeforeCombat);
        }
        slotBeforeCombat = -1;
        equippedForTargetId = -1;
        eating = false;
        target = null;
        calcFailures = 0;
    }

    @Override
    public String displayName0() {
        if (eating) {
            return "Combat: eating";
        }
        if (target == null) {
            return "Combat";
        }
        LocalPlayer p = ctx.player();
        double d = p == null ? -1 : Math.sqrt(p.distanceToSqr(target));
        return "Combat: " + target.getName().getString() + " (" + String.format("%.1f", d) + "m)";
    }
}
