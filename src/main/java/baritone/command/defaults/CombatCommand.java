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

package baritone.command.defaults;

import baritone.Baritone;
import baritone.api.IBaritone;
import baritone.api.command.Command;
import baritone.api.command.argument.IArgConsumer;
import baritone.api.command.exception.CommandException;
import baritone.api.command.exception.CommandInvalidStateException;
import baritone.api.utils.SettingsUtil;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

public class CombatCommand extends Command {

    public CombatCommand(IBaritone baritone) {
        super(baritone, "combat", "fight");

    }

    @Override
    public void execute(String label, IArgConsumer args) throws CommandException {
        if (!args.hasAny()) {
            var target = baritone.getCombatProcess().getCurrentTarget();
            logDirect("Combat: " + (Baritone.settings().combatEnabled.value ? "ON" : "OFF")
                    + " (range " + Baritone.settings().combatRange.value
                    + ", flee at HP " + Baritone.settings().combatFleeHealth.value + ")"
                    + (target == null ? "" : ", fighting " + target.getName().getString()));
            return;
        }
        String sub = args.getString().toLowerCase(java.util.Locale.ROOT);
        switch (sub) {
            case "on":
                Baritone.settings().combatEnabled.value = true;
                SettingsUtil.save(Baritone.settings());
                logDirect("Combat enabled");
                break;
            case "off":
                Baritone.settings().combatEnabled.value = false;
                SettingsUtil.save(Baritone.settings());
                logDirect("Combat disabled");
                break;
            default:
                throw new CommandInvalidStateException("Usage: #combat [on|off]");
        }
    }

    @Override
    public Stream<String> tabComplete(String label, IArgConsumer args) {
        return Stream.of("on", "off");
    }

    @Override
    public String getShortDesc() {
        return "Show or toggle auto-combat";
    }

    @Override
    public List<String> getLongDesc() {
        return Arrays.asList(
                "With no arguments, shows combat state and current target.",
                "Settings: combatEnabled, combatRange, combatFleeHealth,",
                "combatHealHealth, combatUseShield, combatAutoEquipWeapon,",
                "combatAttackPlayersWhenAttacked (set via #set or the menu).",
                "",
                "Usage:",
                "> combat",
                "> combat on",
                "> combat off"
        );
    }
}
