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

package baritone.api.script;

import java.io.File;
import java.util.List;

/**
 * Runs user-written automation scripts: plain-text files (one directive per
 * line) stored in {@code <game>/baritone/scripts/}. Example:
 * <pre>
 * on_player_nearby 40 disconnect
 * on_hostile_nearby 12 fight
 * mine oak_log until_full
 * deposit 100 64 200 oak_log
 * loop
 * </pre>
 */
public interface IScriptManager {

    /**
     * The directory scripts are loaded from. Created (with an example
     * script) on first use.
     */
    File directory();

    /**
     * @return All {@code .bts} script files in the scripts directory.
     */
    List<File> listScripts();

    /**
     * Run a script by file name (with or without the {@code .bts} suffix).
     *
     * @throws IllegalArgumentException If no such script exists or it fails to parse
     */
    void runByName(String name);

    /**
     * Run a script file.
     *
     * @throws IllegalArgumentException If the file cannot be read or parsed
     */
    void run(File file);

    /**
     * Stop the running script, if any. Does not cancel pathing started by
     * other means.
     */
    void stop();

    boolean isRunning();

    /**
     * Human-readable one-liner for GUIs/logs: script name, current step,
     * and overlay state (fighting / fleeing / paused), or why it is idle.
     */
    String status();
}
