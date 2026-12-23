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
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalRunAway;
import baritone.api.process.ICombatProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.utils.Rotation;
import baritone.api.utils.input.Input;
import baritone.utils.BaritoneProcessHelper;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * Fights hostiles that engage the player (and players that attack first).
 * Features: crit jump-attacks, axe shield-breaking, strafe-combo movement
 * between swings, shield blocking while closing in, potion drinking and
 * eating heals, fleeing at low health (earlier when outnumbered), best
 * hotbar weapon auto-equip, and optional humanized aim/timing. Temporary:
 * the previously running process resumes afterwards.
 */
public final class CombatProcess extends BaritoneProcessHelper implements ICombatProcess {

    private static final Random RANDOM = new Random();

    private enum Consume {NONE, FOOD, POTION}

    private Entity target;
    private boolean forcedCombat;
    private boolean forceEat;
    private Consume consuming = Consume.NONE;
    private int slotBeforeCombat = -1;
    private int equippedForTargetId = -1;
    private boolean equippedForShieldBreak;
    private int calcFailures;
    private int lastPlayerAttackerId = -1;
    private long lastPlayerAttackerExpiryTick;
    private final Map<Integer, Long> targetBlacklist = new HashMap<>();

    // human/crit/strafe state
    private long acquireTick;
    private float nextAttackThreshold = 0.92f;
    private long critJumpTick = -1;
    private boolean strafeLeft = true;
    private long strafeSwitchTick;
    private Vec3 aimPoint;
    private long aimRefreshTick;

    // PvP tech state
    private int prevHurtTime;
    private long hitSelectUntil;
    private long sprintOffUntil;
    private long sTapUntil;
    private long ourShieldDisabledUntil;
    private boolean wasBlockingWithShield;
    private boolean prevTargetWasBlocking;
    private long shieldBreakFollowUpUntil;
    private long targetAirborneSince = -1;
    private int totemEquippedForTargetId = -1;

    private float rollThreshold() {
        // Half-swing: anything above 84.8% still crits / sprint-knockbacks,
        // so swing early in that window instead of waiting for a full 100%.
        return human() ? 0.86f + RANDOM.nextFloat() * 0.13f : 0.9f;
    }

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

    private boolean human() {
        return Baritone.settings().humanCombat.value;
    }

    private void rememberAttackerIfHurt() {
        LocalPlayer p = ctx.player();
        if (p == null || p.hurtTime <= 0
                || !Baritone.settings().combatAttackPlayersWhenAttacked.value) {
            return;
        }
        // Vanilla remembers the last *mob* that hurt you. For players, infer
        // "whoever is right next to me right now" for a short window.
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

    int countHostiles(double range) {
        LocalPlayer p = ctx.player();
        if (p == null) {
            return 0;
        }
        double rangeSq = range * range;
        int count = 0;
        for (Entity e : ctx.entities()) {
            if (e != null && e.isAlive() && e instanceof Enemy && !e.equals(p)
                    && e.distanceToSqr(p) <= rangeSq) {
                count++;
            }
        }
        return count;
    }

    /**
     * Best hostile mob worth fighting, or a player that recently attacked
     * us. Mobs targeting us engage at full combatRange; idle mobs only at
     * half range. Scored so attackers near us beat idle mobs a bit farther.
     */
    private Entity pickTarget() {
        LocalPlayer p = ctx.player();
        if (p == null) {
            return null;
        }
        double range = Baritone.settings().combatRange.value;
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity e : ctx.entities()) {
            if (e == null || !e.isAlive() || e.equals(p) || isBlacklisted(e)) {
                continue;
            }
            double distSq = e.distanceToSqr(p);
            double score;
            if (e instanceof Player player) {
                if (player.isSpectator() || player.isAlliedTo(p)) {
                    continue;
                }
                boolean attacker = Baritone.settings().combatAttackPlayersWhenAttacked.value
                        && e.getId() == lastPlayerAttackerId
                        && tick() < lastPlayerAttackerExpiryTick;
                if (!attacker || distSq > 32 * 32) {
                    continue;
                }
                score = distSq * 0.3;
            } else if (e instanceof Enemy) {
                boolean targetingUs = e instanceof Mob mob && mob.getTarget() == p;
                double engage = targetingUs ? range : range / 2;
                if (distSq > engage * engage) {
                    continue;
                }
                score = targetingUs ? distSq * 0.5 : distSq;
            } else {
                continue;
            }
            if (score < bestScore) {
                best = e;
                bestScore = score;
            }
        }
        return best;
    }

    private static double foodScore(ItemStack s) {
        if (s.isEmpty() || s.get(DataComponents.FOOD) == null) {
            return -1;
        }
        var item = s.getItem();
        if (item == Items.ENCHANTED_GOLDEN_APPLE) {
            return 100;
        }
        if (item == Items.GOLDEN_APPLE) {
            return 60;
        }
        if (item == Items.COOKED_BEEF || item == Items.COOKED_PORKCHOP
                || item == Items.COOKED_MUTTON || item == Items.COOKED_CHICKEN
                || item == Items.COOKED_RABBIT || item == Items.COOKED_COD
                || item == Items.COOKED_SALMON || item == Items.GOLDEN_CARROT) {
            return 40;
        }
        if (item == Items.BREAD) {
            return 20;
        }
        return 1;
    }

    int findFoodSlot() {
        int best = -1;
        double bestScore = -1;
        for (int i = 0; i < 9; i++) {
            double s = foodScore(ctx.player().getInventory().getItem(i));
            if (s > bestScore) {
                bestScore = s;
                best = i;
            }
        }
        return bestScore < 0 ? -1 : best;
    }

    private static boolean isGapple(ItemStack s) {
        return s.is(Items.GOLDEN_APPLE) || s.is(Items.ENCHANTED_GOLDEN_APPLE);
    }

    int findGappleSlot() {
        int enchanted = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack s = ctx.player().getInventory().getItem(i);
            if (s.is(Items.ENCHANTED_GOLDEN_APPLE)) {
                return i;
            }
            if (enchanted < 0 && s.is(Items.GOLDEN_APPLE)) {
                enchanted = i;
            }
        }
        return enchanted;
    }

    int findPotionSlot() {
        if (!Baritone.settings().combatDrinkPotions.value) {
            return -1;
        }
        for (int i = 0; i < 9; i++) {
            ItemStack s = ctx.player().getInventory().getItem(i);
            // Items.POTION is the drinkable bottle; splash/lingering differ.
            if (s.is(Items.POTION)) {
                return i;
            }
        }
        return -1;
    }

    /** What (if anything) we want to consume right now, considering the target. */
    private Consume wantConsume(Entity picked) {
        LocalPlayer p = ctx.player();
        if (p == null) {
            return Consume.NONE;
        }
        boolean farFromFight = picked == null || p.distanceToSqr(picked) > 64;
        // Pre-gap: eat a golden apple before engaging a player (absorption
        // buffer). Golden apples can be eaten at full hunger.
        if (Baritone.settings().combatPregap.value && picked instanceof Player
                && p.getAbsorptionAmount() <= 0 && findGappleSlot() >= 0
                && p.distanceToSqr(picked) > 16) {
            return Consume.FOOD;
        }
        if (!farFromFight && !forceEat) {
            return Consume.NONE;
        }
        if (!farFromFight && forceEat && picked != null) {
            return Consume.NONE;
        }
        float health = p.getHealth();
        if (health <= Baritone.settings().combatPotionHealth.value
                && findPotionSlot() >= 0 && (picked == null || farFromFight)) {
            return Consume.POTION;
        }
        int foodSlot = findFoodSlot();
        if (foodSlot < 0) {
            return Consume.NONE;
        }
        boolean gapple = isGapple(p.getInventory().getItem(foodSlot));
        if (p.getFoodData().getFoodLevel() >= 20 && !forceEat && !gapple) {
            return Consume.NONE;
        }
        if (forceEat) {
            return health < p.getMaxHealth() ? Consume.FOOD : Consume.NONE;
        }
        boolean hungryHurt = health <= Baritone.settings().combatHealHealth.value
                && health < p.getMaxHealth();
        return hungryHurt ? Consume.FOOD : Consume.NONE;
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
        Consume consume = wantConsume(picked);
        if (picked != null && target != picked) {
            if (slotBeforeCombat < 0) {
                slotBeforeCombat = p.getInventory().getSelectedSlot();
            }
            calcFailures = 0;
            critJumpTick = -1;
            nextAttackThreshold = rollThreshold();
            acquireTick = tick() + (human() ? 4 + RANDOM.nextInt(7) : 0);
        }
        if (picked == null && consume == Consume.NONE && consuming == Consume.NONE) {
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
        double score;
        if (stack.is(ItemTags.SWORDS)) {
            score = 2;
        } else if (stack.is(ItemTags.AXES)) {
            score = 1;
        } else {
            return -1;
        }
        return score + materialScore(stack) * 10;
    }

    private static double axeScore(ItemStack stack) {
        if (stack.isEmpty() || !stack.is(ItemTags.AXES)) {
            return -1;
        }
        return materialScore(stack) * 10;
    }

    private static int materialScore(ItemStack stack) {
        if (stack.is(ItemTags.NETHERITE_TOOL_MATERIALS)) {
            return 5;
        }
        if (stack.is(ItemTags.DIAMOND_TOOL_MATERIALS)) {
            return 4;
        }
        if (stack.is(ItemTags.GOLD_TOOL_MATERIALS)) {
            return 3;
        }
        if (stack.is(ItemTags.IRON_TOOL_MATERIALS)) {
            return 2;
        }
        if (stack.is(ItemTags.STONE_TOOL_MATERIALS)) {
            return 1;
        }
        return 0;
    }

    private void equipBestWeapon(boolean forShieldBreak) {
        if (!Baritone.settings().combatAutoEquipWeapon.value || target == null) {
            return;
        }
        if (equippedForTargetId == target.getId() && equippedForShieldBreak == forShieldBreak) {
            return;
        }
        equippedForTargetId = target.getId();
        equippedForShieldBreak = forShieldBreak;
        java.util.function.ToDoubleFunction<ItemStack> scorer = forShieldBreak ? CombatProcess::axeScore : CombatProcess::weaponScore;
        ItemStack held = ctx.player().getMainHandItem();
        double bestScore = scorer.applyAsDouble(held);
        int bestSlot = -1;
        for (int i = 0; i < 9; i++) {
            double s = scorer.applyAsDouble(ctx.player().getInventory().getItem(i));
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
        Vec3 to;
        if (human()) {
            // Aim at a drifting point inside the hitbox, refreshed every
            // few ticks, instead of a laser locked to the eye position.
            if (aimPoint == null || tick() >= aimRefreshTick) {
                aimRefreshTick = tick() + 4 + RANDOM.nextInt(4);
                Vec3 bb = e.getBoundingBox().getCenter();
                double w = e.getBbWidth() / 2;
                double h = e.getBbHeight();
                aimPoint = new Vec3(
                        bb.x + (RANDOM.nextDouble() - 0.5) * w,
                        bb.y + (RANDOM.nextDouble() - 0.2) * h,
                        bb.z + (RANDOM.nextDouble() - 0.5) * w);
            }
            to = aimPoint;
        } else {
            to = e.getEyePosition();
        }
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

    private static boolean isBlockingWithShield(Entity e) {
        return e instanceof LivingEntity living
                && living.isUsingItem()
                && living.getUsedItemHand() == InteractionHand.OFF_HAND
                && living.getItemInHand(InteractionHand.OFF_HAND).is(Items.SHIELD);
    }

    private void clearCombatInputs() {
        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
        baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_LEFT, false);
        baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_RIGHT, false);
        baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_BACK, false);
        baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, false);
        baritone.getInputOverrideHandler().setInputForceState(Input.SPRINT, false);
    }

    private boolean isFacing(Entity e) {
        Vec3 look = ctx.player().getLookAngle();
        Vec3 to = e.getEyePosition().subtract(ctx.playerHead());
        double len = to.length();
        if (len < 0.001) {
            return true;
        }
        return look.dot(to.scale(1 / len)) > 0.65;
    }

    /** Fill an empty offhand with a totem from the inventory (Swap click). */
    private void equipTotemIfNeeded() {
        if (!Baritone.settings().combatTotem.value || target == null) {
            return;
        }
        LocalPlayer p = ctx.player();
        if (!p.getOffhandItem().isEmpty() || totemEquippedForTargetId == target.getId()) {
            return;
        }
        for (int i = 0; i < 36; i++) {
            if (p.getInventory().getItem(i).is(Items.TOTEM_OF_UNDYING)) {
                int menuSlot = i < 9 ? 36 + i : i;
                ctx.playerController().windowClick(p.inventoryMenu.containerId, menuSlot, 40, ClickType.SWAP, p);
                totemEquippedForTargetId = target.getId();
                return;
            }
        }
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        LocalPlayer p = ctx.player();

        // --- heal: drink a potion or eat, when nothing is hitting us ---
        Consume want = consuming != Consume.NONE ? consuming : wantConsume(target);
        boolean farFromFight = target == null || p.distanceToSqr(target) > 64;
        if (want != Consume.NONE && farFromFight && isSafeToCancel) {
            return tickConsume(p, want);
        }
        if (consuming != Consume.NONE) {
            finishConsume();
        }

        if (target == null || !target.isAlive()) {
            return null;
        }

        if (calcFailed) {
            calcFailures++;
            if (calcFailures > 4) {
                targetBlacklist.put(target.getId(), tick() + 200L);
                logDirect("Combat: can't reach " + target.getName().getString() + ", ignoring it for now");
                target = null;
                return null;
            }
        } else {
            calcFailures = 0;
        }

        clearCombatInputs();
        lookAt(target);

        // PvP tech: react the tick we take a hit. Jump-reset to cut
        // knockback, flip strafe, and open a hit-select window (attack
        // back immediately with sprint-knockback). Also notice when our
        // own shield just got axe-disabled.
        boolean justHit = p.hurtTime > prevHurtTime && p.hurtTime > 0;
        if (justHit) {
            hitSelectUntil = tick() + 8;
            strafeLeft = !strafeLeft;
            strafeSwitchTick = tick() + 8 + RANDOM.nextInt(9);
            if (Baritone.settings().combatJumpReset.value && p.onGround()) {
                baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, true);
            }
            if (wasBlockingWithShield && !isBlockingWithShield(p)) {
                ourShieldDisabledUntil = tick() + 100;
            }
        }
        prevHurtTime = p.hurtTime;
        wasBlockingWithShield = isBlockingWithShield(p);

        // Flee at low health; sooner when outnumbered.
        int hostilesNear = countHostiles(8);
        float fleeHealth = Baritone.settings().combatFleeHealth.value
                + (hostilesNear >= 3 ? 4 : hostilesNear == 2 ? 2 : 0);
        if (p.getHealth() <= fleeHealth) {
            return new PathingCommand(
                    new GoalRunAway(Baritone.settings().combatFleeDistance.value, target.blockPosition()),
                    PathingCommandType.REVALIDATE_GOAL_AND_PATH);
        }

        boolean targetBlocking = isBlockingWithShield(target);
        if (prevTargetWasBlocking && !targetBlocking && equippedForShieldBreak) {
            // Shield just broke: keep the axe out for the free follow-up hits.
            shieldBreakFollowUpUntil = tick() + 40;
        }
        prevTargetWasBlocking = targetBlocking;
        boolean shieldBreaking = Baritone.settings().combatBreakShields.value
                && (targetBlocking || tick() < shieldBreakFollowUpUntil);
        equipBestWeapon(shieldBreaking);
        equipTotemIfNeeded();

        double attackRange = Baritone.settings().combatAttackRange.value;
        double distSq = p.distanceToSqr(target);
        if (distSq > attackRange * attackRange) {
            if (Baritone.settings().combatUseShield.value && hasShieldOffhand()
                    && tick() > ourShieldDisabledUntil) {
                baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, true);
            }
            return new PathingCommand(new GoalNear(target.blockPosition(), 2),
                    PathingCommandType.REVALIDATE_GOAL_AND_PATH);
        }

        // --- in attack range ---
        float strength = p.getAttackStrengthScale(0f);
        boolean reacting = tick() < acquireTick;
        boolean hitSelect = tick() < hitSelectUntil;
        // Sprint management: off during W-tap reset and while a crit jump is
        // in the air (sprint-knockback would override the crit).
        boolean sprintBlocked = tick() <= sprintOffUntil || critJumpTick >= 0;
        baritone.getInputOverrideHandler().setInputForceState(Input.SPRINT, !sprintBlocked && !reacting);
        // Combo discipline: let a launched opponent land before hitting again.
        if (target instanceof LivingEntity le && !le.onGround()) {
            if (targetAirborneSince < 0) {
                targetAirborneSince = tick();
            }
        } else {
            targetAirborneSince = -1;
        }

        // Crit: jump, then strike while falling.
        if (!reacting && Baritone.settings().combatCrit.value && critJumpTick < 0
                && p.onGround() && strength >= nextAttackThreshold - 0.18f
                && (!human() || RANDOM.nextInt(10) < 9)) {
            critJumpTick = tick();
            baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, true);
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        boolean falling = !p.onGround() && p.getDeltaMovement().y < -0.02;
        boolean critReady = critJumpTick >= 0 && falling;
        if (critJumpTick >= 0 && tick() - critJumpTick > 30) {
            critJumpTick = -1; // jump fizzled (low ceiling etc.), stop waiting
        }

        float effectiveThreshold = hitSelect ? 0.85f : nextAttackThreshold;
        boolean comboHold = Baritone.settings().combatCombo.value
                && targetAirborneSince >= 0 && tick() - targetAirborneSince < 20
                && !critReady && !hitSelect;
        if (!reacting && strength >= effectiveThreshold && !comboHold && isFacing(target)
                && ctx.minecraft().gameMode != null
                && (critReady || critJumpTick < 0 || p.onGround() || hitSelect)) {
            boolean wasCrit = critReady;
            ctx.minecraft().gameMode.attack(p, target);
            p.swing(InteractionHand.MAIN_HAND);
            critJumpTick = -1;
            baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, false);
            baritone.getInputOverrideHandler().setInputForceState(Input.SPRINT, false);
            nextAttackThreshold = rollThreshold();
            if (!wasCrit && Baritone.settings().combatWTap.value) {
                // W-tap/S-tap: drop sprint briefly so the next hit is a fresh
                // sprint-knockback, and tap backwards to kill momentum.
                sprintOffUntil = tick() + 3;
                sTapUntil = tick() + 2;
            }
            if (human()) {
                aimRefreshTick = 0; // re-aim after every swing
            }
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }

        if (tick() <= sTapUntil) {
            baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_BACK, true);
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }

        // Cooldown still charging: strafe around the target (combo movement).
        if (!reacting && Baritone.settings().combatStrafe.value) {
            if (tick() >= strafeSwitchTick) {
                strafeSwitchTick = tick() + 8 + RANDOM.nextInt(9);
                strafeLeft = RANDOM.nextBoolean();
            }
            baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_LEFT, strafeLeft);
            baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_RIGHT, !strafeLeft);
        }
        return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
    }

    private PathingCommand tickConsume(LocalPlayer p, Consume kind) {
        int slot = kind == Consume.POTION ? findPotionSlot() : findFoodSlot();
        boolean done;
        if (kind == Consume.POTION) {
            done = slot < 0 || (consuming == Consume.POTION && !p.isUsingItem());
        } else {
            done = slot < 0
                    || (p.getFoodData().getFoodLevel() >= 20 && p.getHealth() > Baritone.settings().combatHealHealth.value && !forceEat)
                    || p.getHealth() >= p.getMaxHealth();
        }
        if (done) {
            finishConsume();
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        if (consuming == Consume.NONE) {
            if (slotBeforeCombat < 0) {
                slotBeforeCombat = p.getInventory().getSelectedSlot();
            }
            consuming = kind;
        }
        if (consuming != kind) {
            consuming = kind;
        }
        selectSlot(slot);
        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, true);
        if (!p.isUsingItem()) {
            ctx.playerController().processRightClick(p, ctx.world(), InteractionHand.MAIN_HAND);
        }
        return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
    }

    private void finishConsume() {
        consuming = Consume.NONE;
        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
        if (slotBeforeCombat >= 0 && ctx.player() != null) {
            selectSlot(slotBeforeCombat);
            slotBeforeCombat = -1;
        }
    }

    @Override
    public void onLostControl() {
        clearCombatInputs();
        LocalPlayer p = ctx.player();
        if (p != null && slotBeforeCombat >= 0) {
            selectSlot(slotBeforeCombat);
        }
        slotBeforeCombat = -1;
        equippedForTargetId = -1;
        equippedForShieldBreak = false;
        consuming = Consume.NONE;
        target = null;
        calcFailures = 0;
        critJumpTick = -1;
        aimPoint = null;
        prevHurtTime = 0;
        hitSelectUntil = 0;
        sprintOffUntil = 0;
        sTapUntil = 0;
        ourShieldDisabledUntil = 0;
        wasBlockingWithShield = false;
        prevTargetWasBlocking = false;
        shieldBreakFollowUpUntil = 0;
        targetAirborneSince = -1;
        totemEquippedForTargetId = -1;
    }

    @Override
    public String displayName0() {
        if (consuming != Consume.NONE) {
            return consuming == Consume.POTION ? "Combat: drinking potion" : "Combat: eating";
        }
        if (target == null) {
            return "Combat";
        }
        LocalPlayer p = ctx.player();
        double d = p == null ? -1 : Math.sqrt(p.distanceToSqr(target));
        return "Combat: " + target.getName().getString() + " (" + String.format("%.1f", d) + "m)";
    }
}
