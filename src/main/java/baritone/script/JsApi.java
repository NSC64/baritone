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

package baritone.script;

import baritone.Baritone;
import baritone.api.utils.SettingsUtil;
import org.openjdk.nashorn.api.scripting.ScriptObjectMirror;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * JavaScript API exposed as {@code b} (alias {@code baritone}) to {@code .js}
 * scripts. Blocking step calls ({@code b.mineUntilFull(...)}) run on the JS
 * thread and hand the actual work to the game thread via
 * {@link ScriptRunner#runStepBlocking}; they return when the step completes.
 * That makes plain imperative JS (loops, ifs, functions) work naturally:
 *
 * <pre>
 * b.onPlayerNearby(40, "disconnect");
 * while (true) {
 *   b.mineUntilFull("oak_log");
 *   b.deposit(100, 64, 200, "oak_log");
 * }
 * </pre>
 */
public final class JsApi {

    public static final class JsStoppedException extends RuntimeException {
        JsStoppedException() {
            super("script stopped");
        }
    }

    private final ScriptRunner runner;

    JsApi(ScriptRunner runner) {
        this.runner = runner;
    }

    public static javax.script.ScriptEngine createEngine() {
        try {
            javax.script.ScriptEngine e = new javax.script.ScriptEngineManager().getEngineByName("nashorn");
            if (e != null) {
                return e;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> factoryClass = Class.forName("org.openjdk.nashorn.api.scripting.NashornScriptEngineFactory");
            Object factory = factoryClass.getDeclaredConstructor().newInstance();
            return (javax.script.ScriptEngine) factoryClass.getMethod("getScriptEngine").invoke(factory);
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---------- steps (blocking) ----------

    private ScriptParser.Step step(String verb, String... args) {
        List<String> list = new ArrayList<>(Arrays.asList(args));
        return new ScriptParser.Step(verb, list, verb + " " + String.join(" ", list), 0);
    }

    private void checkStopped() {
        if (runner.jsStopRequested) {
            throw new JsStoppedException();
        }
    }

    private void runStep(ScriptParser.Step step) {
        checkStopped();
        runner.runStepBlocking(step);
        checkStopped();
    }

    private boolean inGame() {
        return runner.ctx.player() != null && runner.ctx.world() != null;
    }

    public void mineUntilFull(String... blocks) {
        List<String> args = new ArrayList<>(Arrays.asList(blocks));
        args.add("until_full");
        runStep(step("mine", args.toArray(new String[0])));
    }

    public void mineForever(String... blocks) {
        List<String> args = new ArrayList<>(Arrays.asList(blocks));
        args.add("forever");
        runStep(step("mine", args.toArray(new String[0])));
    }

    public void mineCount(int count, String... blocks) {
        List<String> args = new ArrayList<>(Arrays.asList(blocks));
        args.add(String.valueOf(count));
        runStep(step("mine", args.toArray(new String[0])));
    }

    public void goTo(int x, int y, int z) {
        runStep(step("goto", String.valueOf(x), String.valueOf(y), String.valueOf(z)));
    }

    public void deposit(int x, int y, int z, String... items) {
        List<String> args = new ArrayList<>(List.of(String.valueOf(x), String.valueOf(y), String.valueOf(z)));
        args.addAll(Arrays.asList(items));
        runStep(step("deposit", args.toArray(new String[0])));
    }

    public void waitSeconds(double seconds) {
        runStep(step("wait", String.valueOf(seconds)));
    }

    public void fight(int seconds) {
        runStep(step("fight", String.valueOf(seconds)));
    }

    public void chat(String text) {
        runStep(step("chat", text));
    }

    public void disconnectNow() {
        runner.disconnectNow("JS requested disconnect");
        throw new JsStoppedException();
    }

    public void stopScript() {
        runner.stop();
        throw new JsStoppedException();
    }

    // ---------- rules (checked by the game thread every tick) ----------

    private void validate(String action, String... allowed) {
        for (String a : allowed) {
            if (a.equals(action)) {
                return;
            }
        }
        throw new IllegalArgumentException("invalid action `" + action + "` (allowed: " + String.join(", ", allowed) + ")");
    }

    public void onPlayerNearby(int range, String action) {
        validate(action, "disconnect", "flee", "pause");
        runner.addJsRule(new ScriptParser.Rule("on_player_nearby",
                List.of(String.valueOf(range)), action, "", 0));
    }

    public void onHostileNearby(int range, String action) {
        validate(action, "fight", "flee", "pause");
        runner.addJsRule(new ScriptParser.Rule("on_hostile_nearby",
                List.of(String.valueOf(range)), action, "", 0));
    }

    public void onLowHealth(double health, String action) {
        validate(action, "disconnect", "flee", "eat");
        runner.addJsRule(new ScriptParser.Rule("on_low_health",
                List.of(String.valueOf(health)), action, "", 0));
    }

    // ---------- queries (safe to call any time) ----------

    public boolean isAlive() {
        return inGame() && runner.ctx.player().isAlive();
    }

    public double health() {
        return inGame() ? runner.ctx.player().getHealth() : 0;
    }

    public double maxHealth() {
        return inGame() ? runner.ctx.player().getMaxHealth() : 0;
    }

    public int foodLevel() {
        return inGame() ? runner.ctx.player().getFoodData().getFoodLevel() : 0;
    }

    public double absorption() {
        return inGame() ? runner.ctx.player().getAbsorptionAmount() : 0;
    }

    public double[] pos() {
        if (!inGame()) {
            return null;
        }
        var p = runner.ctx.player().position();
        return new double[]{p.x, p.y, p.z};
    }

    public boolean inventoryFull() {
        return inGame() && runner.mainInventoryFull();
    }

    public int inventoryCount(String item) {
        return inGame() ? runner.countMatching(List.of(item)) : 0;
    }

    public boolean playerNearby(double range) {
        return inGame() && runner.nearestPlayer(range) != null;
    }

    public boolean hostileNearby(double range) {
        return inGame() && runner.nearestHostile(range) != null;
    }

    public boolean isStopped() {
        return runner.jsStopRequested;
    }

    // ---------- waiting helpers ----------

    public void waitUntil(Object fn) {
        if (!(fn instanceof ScriptObjectMirror mirror)) {
            throw new IllegalArgumentException("waitUntil expects a function, e.g. b.waitUntil(() => b.inventoryFull())");
        }
        while (true) {
            checkStopped();
            Object result = mirror.call(null, new Object[0]);
            if (Boolean.TRUE.equals(result)) {
                return;
            }
            sleepQuietly(100);
        }
    }

    public void waitTicks(int ticks) {
        long end = System.currentTimeMillis() + ticks * 50L;
        while (System.currentTimeMillis() < end) {
            checkStopped();
            sleepQuietly(50);
        }
    }

    private void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new JsStoppedException();
        }
    }

    // ---------- misc ----------

    public void log(String message) {
        runner.logDirect(message);
    }

    public void setCombat(boolean on) {
        Baritone.settings().combatEnabled.value = on;
        SettingsUtil.save(Baritone.settings());
        runner.logDirect("Combat " + (on ? "enabled" : "disabled") + " (via JS)");
    }

    public boolean combatEnabled() {
        return Baritone.settings().combatEnabled.value;
    }
}
