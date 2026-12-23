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

package baritone.api.process;

import net.minecraft.world.entity.Entity;

/**
 * Temporary process that fights hostile mobs (and players that attack you),
 * blocks with a shield, eats heals, and flees at low health. Because it is
 * temporary, the process that was running resumes when combat ends.
 */
public interface ICombatProcess extends IBaritoneProcess {

    /**
     * @return The entity currently being fought, or {@code null} if none.
     */
    Entity getCurrentTarget();

    /**
     * Scripts can force combat on while they run (e.g. an
     * {@code on_hostile_nearby ... fight} rule) regardless of the
     * {@code combatEnabled} setting.
     *
     * @param forced Whether combat should be forced on
     */
    void setForcedCombat(boolean forced);

    /**
     * Ask the combat process to eat until health is full again (used by
     * script rules such as {@code on_low_health ... eat}).
     *
     * @param eat Whether auto-eat is requested
     */
    void setForceEat(boolean eat);
}
