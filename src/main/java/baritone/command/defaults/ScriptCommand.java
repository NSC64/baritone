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
import net.minecraft.ChatFormatting;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class ScriptCommand extends Command {

    public ScriptCommand(IBaritone baritone) {
        super(baritone, "script", "scripts", "runscript");
    }

    @Override
    public void execute(String label, IArgConsumer args) throws CommandException {
        if (!args.hasAny()) {
            logDirect(baritone.getScriptManager().status());
            return;
        }
        String sub = args.getString().toLowerCase(java.util.Locale.ROOT);
        switch (sub) {
            case "run": {
                if (!args.hasAny()) {
                    throw new CommandInvalidStateException("Usage: #script run <name> (see #script list)");
                }
                String name = args.getString();
                try {
                    baritone.getScriptManager().runByName(name);
                } catch (IllegalArgumentException e) {
                    logDirect(e.getMessage(), ChatFormatting.RED);
                }
                break;
            }
            case "stop": {
                args.requireMax(0);
                if (!baritone.getScriptManager().isRunning()) {
                    throw new CommandInvalidStateException("No script is running");
                }
                baritone.getScriptManager().stop();
                break;
            }
            case "list": {
                args.requireMax(0);
                List<File> scripts = baritone.getScriptManager().listScripts();
                if (scripts.isEmpty()) {
                    logDirect("No scripts found in " + baritone.getScriptManager().directory().getPath());
                } else {
                    logDirect("Scripts in baritone/scripts/:");
                    for (File f : scripts) {
                        logDirect("  " + f.getName());
                    }
                }
                break;
            }
            default:
                throw new CommandInvalidStateException("Unknown subcommand `" + sub + "`. Usage: #script run|stop|list");
        }
    }

    @Override
    public Stream<String> tabComplete(String label, IArgConsumer args) throws CommandException {
        if (!args.hasAny()) {
            return Stream.of("run", "stop", "list");
        }
        String first = args.peekString() == null ? "" : args.peekString();
        if (first.equalsIgnoreCase("run")) {
            args.getString(); // consume `run`
            if (args.hasAny()) {
                return Stream.empty();
            }
            return baritone.getScriptManager().listScripts().stream()
                    .map(f -> f.getName().replaceAll("\\.(bts|js)$", ""));
        }
        return Stream.empty();
    }

    @Override
    public String getShortDesc() {
        return "Run/stop user automation scripts (baritone/scripts/*.bts)";
    }

    @Override
    public List<String> getLongDesc() {
        return Arrays.asList(
                "Runs plain-text automation scripts from baritone/scripts/.",
                "One directive per line; `#` starts a comment. Steps:",
                "",
                "> mine <blocks...> until_full|forever|<count>",
                "> goto <x> <y> <z>",
                "> deposit <x> <y> <z> [items...]",
                "> wait <seconds|100t>",
                "> fight <seconds>",
                "> chat <text...>   /  disconnect   /  loop   /  stop",
                "",
                "Rules (checked every tick, interrupt the current step):",
                "> on_player_nearby <range> disconnect|flee|pause",
                "> on_hostile_nearby <range> fight|flee|pause",
                "> on_low_health <hp> disconnect|flee|eat",
                "",
                "Usage:",
                "> script list",
                "> script run <name>",
                "> script stop"
        );
    }
}
