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
import baritone.api.event.events.TickEvent;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalRunAway;
import baritone.api.script.IScriptManager;
import baritone.api.utils.Helper;
import baritone.api.utils.Rotation;
import baritone.api.utils.input.Input;
import baritone.behavior.Behavior;
import baritone.utils.BaritoneMenuScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Executes parsed scripts one step at a time, plus the always-on safety
 * reflexes (disconnect-on-player setting, menu keybind). See
 * {@link ScriptParser} for the directive list.
 */
public final class ScriptRunner extends Behavior implements IScriptManager, Helper {

    private enum Overlay {NONE, FLEE, PAUSED}

    // parsed is written by the JS thread and read by the game thread;
    // volatile publishes the step fields written before it.
    private volatile ScriptParser.Parsed parsed;
    private String scriptName;
    private int stepIndex;
    private boolean stepStarted;
    private long stepStartTick;
    private long stepEndTick;
    private int depositPhase;
    private Overlay overlay = Overlay.NONE;
    private double overlayRange;
    private long overlayStartTick;
    private boolean ruleFightActive;
    private boolean examplesEnsured;

    // JS bridge: JS runs on its own thread and posts blocking steps here;
    // the game thread executes them and notifies on completion.
    final Object stepLock = new Object();
    volatile boolean jsStopRequested;
    volatile boolean lastStepFailed;
    volatile String lastStepFailReason;
    private Thread jsThread;
    private String jsScriptName;
    private final java.util.concurrent.CopyOnWriteArrayList<ScriptParser.Rule> jsRules = new java.util.concurrent.CopyOnWriteArrayList<>();

    // script list cache (GUI render calls listScripts every frame)
    private List<File> cachedScripts;
    private long cachedScriptsAtMs;

    // menu keybind edge detection
    private boolean menuKeyWasDown;
    private String cachedMenuKeyName;
    private int cachedMenuKeyCode = GLFW.GLFW_KEY_RIGHT_SHIFT;

    public ScriptRunner(Baritone baritone) {
        super(baritone);
    }

    // ---------- IScriptManager ----------

    @Override
    public File directory() {
        return baritone.getDirectory().resolve("scripts").toFile();
    }

    private void ensureExamples() {
        if (examplesEnsured) {
            return;
        }
        examplesEnsured = true;
        try {
            Files.createDirectories(directory().toPath());
            File example = new File(directory(), "oak_log_farm.bts");
            if (!example.exists()) {
                Files.write(example.toPath(), EXAMPLE_SCRIPT.getBytes(StandardCharsets.UTF_8));
            }
            File jsExample = new File(directory(), "oak_farm.js");
            if (!jsExample.exists()) {
                Files.write(jsExample.toPath(), EXAMPLE_JS.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            logDirect("Could not create scripts directory: " + e.getMessage(), ChatFormatting.YELLOW);
        }
    }

    @Override
    public List<File> listScripts() {
        long nowMs = System.currentTimeMillis();
        if (cachedScripts != null && nowMs - cachedScriptsAtMs < 5000) {
            return cachedScripts;
        }
        ensureExamples();
        File[] files = directory().listFiles((dir, name) -> {
            String n = name.toLowerCase(java.util.Locale.ROOT);
            return n.endsWith(".bts") || n.endsWith(".js");
        });
        List<File> list = files == null ? new ArrayList<>()
                : new ArrayList<>(java.util.Arrays.asList(files));
        list.sort(Comparator.comparing(File::getName));
        cachedScripts = list;
        cachedScriptsAtMs = nowMs;
        return list;
    }

    static String baseName(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    @Override
    public void runByName(String name) {
        String wanted = name.trim();
        String lw = wanted.toLowerCase(java.util.Locale.ROOT);
        if (lw.endsWith(".bts") || lw.endsWith(".js")) {
            wanted = wanted.substring(0, wanted.length() - (lw.endsWith(".bts") ? 4 : 3));
        }
        for (File f : listScripts()) {
            if (baseName(f).equalsIgnoreCase(wanted)) {
                run(f);
                return;
            }
        }
        throw new IllegalArgumentException("No script named `" + name + "` in " + directory().getPath()
                + " (use #script list)");
    }

    @Override
    public void run(File file) {
        ensureExamples();
        if (file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".js")) {
            runJs(file);
            return;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not read script " + file.getPath() + ": " + e.getMessage());
        }
        try {
            this.parsed = ScriptParser.parse(lines);
        } catch (ScriptParser.ScriptParseException e) {
            throw new IllegalArgumentException("Could not run " + file.getName() + ": " + e.getMessage());
        }
        if (parsed.steps.isEmpty()) {
            throw new IllegalArgumentException("Script " + file.getName() + " has no steps to run");
        }
        this.scriptName = file.getName();
        this.stepIndex = 0;
        this.stepStarted = false;
        this.overlay = Overlay.NONE;
        logDirect("Running script " + scriptName + " (" + parsed.steps.size() + " steps, "
                + parsed.rules.size() + " rules) - #script stop to stop");
    }

    @Override
    public void stop() {
        if (!isRunning()) {
            return;
        }
        String name = scriptName != null ? scriptName : jsScriptName;
        jsStopRequested = true;
        if (jsThread != null) {
            jsThread.interrupt();
        }
        stopInternal();
        baritone.getPathingBehavior().cancelEverything();
        logDirect("Stopped script " + name);
    }

    private void stopInternal() {
        parsed = null;
        scriptName = null;
        stepIndex = 0;
        stepStarted = false;
        overlay = Overlay.NONE;
        ruleFightActive = false;
        baritone.getCombatProcess().setForcedCombat(false);
        baritone.getCombatProcess().setForceEat(false);
        synchronized (stepLock) {
            stepLock.notifyAll();
        }
    }

    @Override
    public boolean isRunning() {
        return parsed != null || (jsThread != null && jsThread.isAlive());
    }

    @Override
    public String status() {
        if (jsThread != null && jsThread.isAlive() && parsed == null) {
            return "JS: " + jsScriptName + " (waiting)";
        }
        if (!isRunning()) {
            int n = listScripts().size();
            return "No script running (" + n + " script" + (n == 1 ? "" : "s") + " in baritone/scripts)";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(scriptName).append(" - step ").append(stepIndex + 1).append("/").append(parsed.steps.size());
        if (stepIndex < parsed.steps.size()) {
            sb.append(": ").append(parsed.steps.get(stepIndex).raw);
        }
        switch (overlay) {
            case FLEE:
                sb.append(" [fleeing!]");
                break;
            case PAUSED:
                sb.append(" [paused by rule]");
                break;
            default:
                break;
        }
        return sb.toString();
    }

    // ---------- JavaScript bridge ----------

    private void runJs(File file) {
        if (isRunning()) {
            throw new IllegalArgumentException("A script is already running (stop it first)");
        }
        final String source;
        try {
            source = Files.readString(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not read script " + file.getPath() + ": " + e.getMessage());
        }
        jsScriptName = file.getName();
        jsStopRequested = false;
        jsRules.clear();
        Thread t = new Thread(() -> runJsOnScriptThread(source), "Baritone-JS-" + baseName(file));
        t.setDaemon(true);
        jsThread = t;
        t.start();
        logDirect("Running JS script " + jsScriptName + " (thread) - #script stop to stop");
    }

    private void runJsOnScriptThread(String source) {
        try {
            javax.script.ScriptEngine engine = JsApi.createEngine();
            if (engine == null) {
                logDirect("JavaScript engine unavailable: Nashorn is bundled with the Fabric jar; "
                        + "on other loaders .js scripts are not supported", ChatFormatting.RED);
                return;
            }
            JsApi api = new JsApi(this);
            engine.getBindings(javax.script.ScriptContext.ENGINE_SCOPE).put("b", api);
            engine.getBindings(javax.script.ScriptContext.ENGINE_SCOPE).put("baritone", api);
            engine.eval(source);
            logDirect("JS script " + jsScriptName + " finished");
        } catch (JsApi.JsStoppedException e) {
            // user pressed stop; stop() already logged it
        } catch (Throwable e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            logDirect("JS script " + jsScriptName + " error: " + cause, ChatFormatting.RED);
        } finally {
            jsThread = null;
            synchronized (stepLock) {
                stepLock.notifyAll();
            }
        }
    }

    /**
     * Called from the JS thread: installs one step for the game thread to
     * execute and blocks until it completes, fails, or the script is stopped.
     */
    void runStepBlocking(ScriptParser.Step step) {
        synchronized (stepLock) {
            if (jsStopRequested) {
                throw new JsApi.JsStoppedException();
            }
            if (parsed != null) {
                throw new IllegalStateException("another step is already running");
            }
            lastStepFailed = false;
            lastStepFailReason = null;
            ScriptParser.Parsed p = new ScriptParser.Parsed();
            p.steps.add(step);
            p.rules.addAll(jsRules);
            // Publish the step LAST (parsed is volatile): the game thread
            // reads parsed first and must see the fields above already set.
            scriptName = jsScriptName;
            stepIndex = 0;
            stepStarted = false;
            overlay = Overlay.NONE;
            parsed = p;
            while (parsed != null && !jsStopRequested) {
                try {
                    stepLock.wait(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (jsStopRequested) {
                throw new JsApi.JsStoppedException();
            }
            if (lastStepFailed) {
                throw new IllegalStateException("step failed: " + lastStepFailReason);
            }
        }
    }

    void addJsRule(ScriptParser.Rule rule) {
        jsRules.add(rule);
    }

    void disconnectNow(String reason) {
        // Called from the JS thread; marshalled via execute() when possible.
        Runnable r = () -> disconnect(reason);
        if (ctx.minecraft() != null) {
            ctx.minecraft().execute(r);
        } else {
            r.run();
        }
    }

    // ---------- ticking ----------

    @Override
    public void onTick(TickEvent event) {
        if (event.getType() == TickEvent.Type.OUT) {
            return;
        }
        ensureExamples();
        pollMenuKey();
        if (ctx.player() == null || ctx.world() == null || !ctx.player().isAlive()) {
            return;
        }
        if (!isRunning()) {
            checkGlobalSafety();
            return;
        }
        if (tickOverlay()) {
            return; // fleeing/paused handling consumed this tick
        }
        if (checkRules()) {
            return; // a rule took over (disconnect/flee/pause/eat/fight trigger)
        }
        tickStep();
    }

    private long now() {
        return ctx.player().tickCount;
    }

    private void pollMenuKey() {
        if (ctx.minecraft() == null) {
            return;
        }
        String setting = Baritone.settings().menuKey.value;
        if (!setting.equals(cachedMenuKeyName)) {
            cachedMenuKeyName = setting;
            try {
                cachedMenuKeyCode = com.mojang.blaze3d.platform.InputConstants.getKey(setting).getValue();
            } catch (Exception e) {
                cachedMenuKeyCode = GLFW.GLFW_KEY_RIGHT_SHIFT;
            }
        }
        boolean down = false;
        try {
            // 1.21.11's Window no longer exposes its handle; the current
            // GLFW context window is the render window we're running on.
            long handle = GLFW.glfwGetCurrentContext();
            down = handle != 0 && GLFW.glfwGetKey(handle, cachedMenuKeyCode) == GLFW.GLFW_PRESS;
        } catch (Exception ignored) {
        }
        if (down && !menuKeyWasDown) {
            onMenuKeyPressed();
        }
        menuKeyWasDown = down;
    }

    private void onMenuKeyPressed() {
        if (ctx.minecraft().screen instanceof BaritoneMenuScreen) {
            ctx.minecraft().setScreen(null);
        } else if (ctx.minecraft().screen == null && ctx.player() != null) {
            ctx.minecraft().setScreen(new BaritoneMenuScreen(baritone));
        }
    }

    private void checkGlobalSafety() {
        int range = Baritone.settings().safetyDisconnectOnPlayerRange.value;
        if (range <= 0) {
            return;
        }
        if (nearestPlayer(range) != null) {
            disconnect("player nearby (safetyDisconnectOnPlayerRange=" + range + ")");
        }
    }

    private void disconnect(String reason) {
        jsStopRequested = true;
        stopInternal();
        logDirect("Disconnecting: " + reason, ChatFormatting.RED);
        if (ctx.world() instanceof ClientLevel level) {
            level.disconnect(Component.literal("[Baritone Script] " + reason));
        } else if (ctx.minecraft() != null) {
            ctx.minecraft().getConnection().getConnection().disconnect(Component.literal("[Baritone Script] " + reason));
        }
    }

    // ---------- rules / overlays ----------

    Entity nearestPlayer(double range) {
        Player self = ctx.player();
        Entity best = null;
        double bestSq = range * range;
        for (Entity e : ctx.entities()) {
            if (e instanceof Player other && !other.isSpectator() && !e.equals(self)) {
                double d = e.distanceToSqr(self);
                if (d <= bestSq) {
                    bestSq = d;
                    best = e;
                }
            }
        }
        return best;
    }

    Entity nearestHostile(double range) {
        Player self = ctx.player();
        Entity best = null;
        double bestSq = range * range;
        for (Entity e : ctx.entities()) {
            if (e != null && e.isAlive() && e instanceof Enemy && !e.equals(self)) {
                double d = e.distanceToSqr(self);
                if (d <= bestSq) {
                    bestSq = d;
                    best = e;
                }
            }
        }
        return best;
    }

    /** @return true if an overlay handled (and consumed) this tick */
    private boolean tickOverlay() {
        if (overlay == Overlay.NONE) {
            return false;
        }
        boolean threatGone;
        if (overlay == Overlay.FLEE) {
            Entity hostile = nearestHostile(overlayRange * 1.5);
            Entity player = nearestPlayer(overlayRange * 1.5);
            threatGone = hostile == null && player == null && now() - overlayStartTick > 300;
            baritone.getInputOverrideHandler().setInputForceState(Input.SPRINT, true);
        } else { // PAUSED
            threatGone = nearestHostile(overlayRange) == null && nearestPlayer(overlayRange) == null;
            baritone.getInputOverrideHandler().clearAllKeys();
            if (now() - overlayStartTick > 600) {
                threatGone = true; // don't wait forever
            }
        }
        if (!threatGone) {
            return true;
        }
        // Resume: drop the flee goal / unpause and restart the suspended step.
        if (overlay == Overlay.FLEE) {
            baritone.getPathingBehavior().cancelEverything();
            baritone.getInputOverrideHandler().setInputForceState(Input.SPRINT, false);
        }
        overlay = Overlay.NONE;
        stepStarted = false;
        logDirect("Script: threat gone, resuming step " + (stepIndex + 1));
        return false;
    }

    /** @return true if a rule consumed this tick (disconnect/flee/pause) */
    private boolean checkRules() {
        boolean fightRuleNow = false;
        for (ScriptParser.Rule rule : parsed.rules) {
            switch (rule.trigger) {
                case "on_player_nearby": {
                    double range = Integer.parseInt(rule.args.get(0));
                    Entity threat = nearestPlayer(range);
                    if (threat != null) {
                        if (rule.action.equals("disconnect")) {
                            disconnect("player nearby (rule `" + rule.raw + "`)");
                            return true;
                        }
                        return enterOverlay(rule, threat, range);
                    }
                    break;
                }
                case "on_hostile_nearby": {
                    double range = Integer.parseInt(rule.args.get(0));
                    Entity threat = nearestHostile(range);
                    if (threat != null) {
                        if (rule.action.equals("fight")) {
                            fightRuleNow = true;
                        } else {
                            return enterOverlay(rule, threat, range);
                        }
                    }
                    break;
                }
                case "on_low_health": {
                    double health = Double.parseDouble(rule.args.get(0));
                    if (ctx.player().getHealth() <= health) {
                        if (rule.action.equals("disconnect")) {
                            disconnect("low health (rule `" + rule.raw + "`)");
                            return true;
                        } else if (rule.action.equals("eat")) {
                            baritone.getCombatProcess().setForceEat(true);
                        } else if (rule.action.equals("flee")) {
                            Entity threat = nearestHostile(32);
                            if (threat == null) {
                                threat = nearestPlayer(32);
                            }
                            if (threat != null) {
                                return enterOverlay(rule, threat, 16);
                            }
                        }
                    } else if (rule.action.equals("eat")) {
                        baritone.getCombatProcess().setForceEat(false);
                    }
                    break;
                }
                default:
                    break;
            }
        }
        if (ruleFightActive && !fightRuleNow) {
            baritone.getCombatProcess().setForcedCombat(false);
            ruleFightActive = false;
        } else if (fightRuleNow && !ruleFightActive) {
            baritone.getCombatProcess().setForcedCombat(true);
            ruleFightActive = true;
            logDirect("Script rule: hostiles nearby, fighting");
        }
        return false;
    }

    private boolean enterOverlay(ScriptParser.Rule rule, Entity threat, double range) {
        if (overlay != Overlay.NONE) {
            return true;
        }
        overlayRange = range;
        overlayStartTick = now();
        stepStarted = false; // step restarts when the overlay ends
        if (rule.action.equals("pause")) {
            overlay = Overlay.PAUSED;
            baritone.getPathingBehavior().cancelEverything();
            logDirect("Script rule `" + rule.raw + "`: pausing until area is clear", ChatFormatting.YELLOW);
        } else { // flee
            overlay = Overlay.FLEE;
            baritone.getCustomGoalProcess().setGoalAndPath(
                    new GoalRunAway(Baritone.settings().combatFleeDistance.value, threat.blockPosition()));
            logDirect("Script rule `" + rule.raw + "`: fleeing!", ChatFormatting.YELLOW);
        }
        return true;
    }

    // ---------- steps ----------

    private ScriptParser.Step currentStep() {
        return parsed.steps.get(stepIndex);
    }

    private void completeStep() {
        stepStarted = false;
        stepIndex++;
        if (stepIndex >= parsed.steps.size()) {
            String name = scriptName;
            stopInternal();
            logDirect("Script " + name + " finished");
        }
    }

    private void abortStep(String reason) {
        String name = scriptName;
        lastStepFailed = true;
        lastStepFailReason = reason;
        stopInternal();
        baritone.getPathingBehavior().cancelEverything();
        logDirect("Script " + name + " stopped: " + reason, ChatFormatting.RED);
    }

    private void tickStep() {
        if (stepIndex >= parsed.steps.size()) {
            return;
        }
        ScriptParser.Step step = currentStep();
        if (!stepStarted) {
            stepStarted = true;
            stepStartTick = now();
            depositPhase = 0;
            startStep(step);
            if (!isRunning()) {
                return; // startStep completed/stopped the script already
            }
        }
        switch (step.verb) {
            case "mine":
                tickMine(step);
                break;
            case "goto":
                tickGoto(step);
                break;
            case "deposit":
                tickDeposit(step);
                break;
            case "wait":
                if (now() >= stepEndTick) {
                    completeStep();
                }
                break;
            case "fight":
                if (now() >= stepEndTick) {
                    if (!ruleFightActive) {
                        baritone.getCombatProcess().setForcedCombat(false);
                    }
                    completeStep();
                }
                break;
            case "loop":
                stepIndex = 0;
                stepStarted = false;
                break;
            default:
                break;
        }
    }

    private void startStep(ScriptParser.Step step) {
        switch (step.verb) {
            case "mine": {
                String condition = step.args.get(step.args.size() - 1);
                int quantity = 0;
                if (condition.matches("\\d+")) {
                    quantity = Integer.parseInt(condition);
                }
                List<String> blocks = step.args.subList(0, step.args.size() - 1);
                baritone.getMineProcess().mineByName(quantity, blocks.toArray(new String[0]));
                break;
            }
            case "goto":
                baritone.getCustomGoalProcess().setGoalAndPath(new GoalBlock(parsePos(step.args, 0)));
                break;
            case "deposit":
                baritone.getCustomGoalProcess().setGoalAndPath(new GoalNear(parsePos(step.args, 0), 2));
                break;
            case "wait":
                stepEndTick = now() + Math.max(1, parseDuration(step));
                break;
            case "fight":
                stepEndTick = now() + Integer.parseInt(step.args.get(0)) * 20L;
                baritone.getCombatProcess().setForcedCombat(true);
                logDirect("Script: fighting for " + step.args.get(0) + "s");
                break;
            case "chat": {
                String text = String.join(" ", step.args);
                if (ctx.minecraft().getConnection() != null) {
                    if (text.startsWith("/")) {
                        ctx.minecraft().getConnection().sendCommand(text.substring(1));
                    } else {
                        ctx.minecraft().getConnection().sendChat(text);
                    }
                }
                completeStep();
                break;
            }
            case "disconnect":
                disconnect("script step `disconnect`");
                break;
            case "stop":
                String name = scriptName;
                stopInternal();
                logDirect("Script " + name + " stopped by `stop` step");
                break;
            case "loop":
                break; // handled in tickStep
            default:
                break;
        }
    }

    private void tickMine(ScriptParser.Step step) {
        String condition = step.args.get(step.args.size() - 1).toLowerCase(java.util.Locale.ROOT);
        if (condition.equals("until_full") && mainInventoryFull()) {
            logDirect("Script: inventory full, step done");
            baritone.getMineProcess().cancel();
            completeStep();
            return;
        }
        if (condition.matches("\\d+")) {
            int want = Integer.parseInt(condition);
            if (countMatching(step.args.subList(0, step.args.size() - 1)) >= want) {
                completeStep();
                return;
            }
        }
        if (condition.equals("forever")) {
            return;
        }
        if (!baritone.getMineProcess().isActive() && now() - stepStartTick > 40) {
            abortStep("mine ended early (no more " + String.join(", ", step.args)
                    + " found, or no path to them)");
        }
    }

    private void tickGoto(ScriptParser.Step step) {
        BlockPos pos = parsePos(step.args, 0);
        if (ctx.playerFeet().distSqr(pos) <= 2) {
            baritone.getCustomGoalProcess().onLostControl();
            completeStep();
            return;
        }
        if (!baritone.getCustomGoalProcess().isActive() && now() - stepStartTick > 60) {
            abortStep("goto " + pos + " failed (no path found?)");
        }
    }

    private void tickDeposit(ScriptParser.Step step) {
        BlockPos pos = parsePos(step.args, 0);
        List<String> filter = step.args.size() > 3 ? step.args.subList(3, step.args.size()) : new ArrayList<>();
        LocalPlayer player = ctx.player();

        switch (depositPhase) {
            case 0: // walk to the container
                if (ctx.playerFeet().distSqr(pos) <= 12) {
                    baritone.getCustomGoalProcess().onLostControl();
                    depositPhase = 1;
                    stepStartTick = now(); // reuse as phase timer
                } else if (now() - stepStartTick > 6000) {
                    abortStep("deposit: timed out walking to " + pos);
                }
                break;
            case 1: // face it and open it
                lookAtBlock(pos);
                if (now() - stepStartTick >= 3) {
                    Direction face = faceTowardsPlayer(pos, player);
                    BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), face, pos, false);
                    ctx.playerController().processRightClickBlock(player, ctx.world(), InteractionHand.MAIN_HAND, hit);
                    depositPhase = 2;
                    stepStartTick = now();
                }
                break;
            case 2: { // shift-click matching items in, one per tick
                AbstractContainerMenu menu = player.containerMenu;
                boolean open = menu != null && menu != player.inventoryMenu;
                if (!open) {
                    if (now() - stepStartTick > 60) {
                        abortStep("deposit: could not open a container at " + pos + " - is there a chest/barrel there?");
                    }
                    break;
                }
                int clicked = -1;
                for (int i = 0; i < menu.slots.size(); i++) {
                    Slot slot = menu.slots.get(i);
                    if (slot.container instanceof Inventory && slot.getContainerSlot() < 36) {
                        ItemStack stack = slot.getItem();
                        if (!stack.isEmpty() && matchesFilter(stack, filter)) {
                            clicked = i;
                            break;
                        }
                    }
                }
                if (clicked < 0) {
                    // Nothing left to deposit: close the container right away.
                    if (ctx.minecraft().screen != null) {
                        ctx.minecraft().setScreen(null);
                    }
                    if (menu != player.inventoryMenu && ctx.minecraft().getConnection() != null) {
                        ctx.minecraft().getConnection().send(new ServerboundContainerClosePacket(menu.containerId));
                    }
                    depositPhase = 3;
                    stepStartTick = now();
                } else {
                    ctx.playerController().windowClick(menu.containerId, clicked, 0, ClickType.QUICK_MOVE, player);
                }
                break;
            }
            case 3: // container already closed above; brief settle then finish
                if (now() - stepStartTick >= 5) {
                    logDirect("Script: deposit complete at " + pos);
                    completeStep();
                }
                break;
            default:
                break;
        }
    }

    // ---------- helpers ----------

    private BlockPos parsePos(List<String> args, int offset) {
        return new BlockPos(
                Integer.parseInt(args.get(offset)),
                Integer.parseInt(args.get(offset + 1)),
                Integer.parseInt(args.get(offset + 2)));
    }

    private long parseDuration(ScriptParser.Step step) {
        try {
            return ScriptParser.parseDurationTicks(step.line, step.raw, step.args.get(0));
        } catch (ScriptParser.ScriptParseException e) {
            return 20;
        }
    }

    /** Dominant-axis face of the block pointing back at the player. */
    private static Direction faceTowardsPlayer(BlockPos pos, LocalPlayer player) {
        double dx = player.getX() - (pos.getX() + 0.5);
        double dy = player.getY() - (pos.getY() + 0.5);
        double dz = player.getZ() - (pos.getZ() + 0.5);
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (ax >= ay && ax >= az) {
            return dx >= 0 ? Direction.EAST : Direction.WEST;
        }
        if (ay >= az) {
            return dy >= 0 ? Direction.UP : Direction.DOWN;
        }
        return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
    }

    private void lookAtBlock(BlockPos pos) {
        Vec3 from = ctx.playerHead();
        Vec3 to = Vec3.atCenterOf(pos);
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.toDegrees(Math.atan2(-dy, horiz));
        baritone.getLookBehavior().updateTarget(new Rotation(yaw, pitch), true);
    }

    boolean mainInventoryFull() {
        Inventory inv = ctx.player().getInventory();
        for (int i = 9; i < 36; i++) {
            if (inv.getItem(i).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeItemName(String name) {
        return name.contains(":") ? name.toLowerCase(java.util.Locale.ROOT)
                : "minecraft:" + name.toLowerCase(java.util.Locale.ROOT);
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private boolean matchesFilter(ItemStack stack, List<String> filter) {
        if (filter.isEmpty()) {
            return true;
        }
        String id = itemId(stack);
        for (String wanted : filter) {
            if (normalizeItemName(wanted).equals(id)) {
                return true;
            }
        }
        return false;
    }

    int countMatching(List<String> names) {
        Inventory inv = ctx.player().getInventory();
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && matchesFilter(s, names)) {
                total += s.getCount();
            }
        }
        return total;
    }

    public List<String> scriptNames() {
        return listScripts().stream().map(File::getName).collect(Collectors.toList());
    }

    static final String EXAMPLE_SCRIPT = String.join("\n",
            "# Oak log farm - edit the chest coordinates, then run:  #script run oak_log_farm",
            "#",
            "# Steps run top to bottom. Rules (on_*) are checked every tick and",
            "# interrupt the current step; the step restarts when the danger passes.",
            "#",
            "# If another player comes within 40 blocks, disconnect (change to",
            "# `flee` or `pause` if you prefer, or delete the line to disable):",
            "on_player_nearby 40 disconnect",
            "#",
            "# If a hostile mob gets within 12 blocks, fight it, then keep mining:",
            "on_hostile_nearby 12 fight",
            "#",
            "# If your health drops to 6 or below, run away:",
            "on_low_health 6 flee",
            "",
            "# Mine oak logs until the main inventory (everything except the",
            "# hotbar) is completely full:",
            "mine oak_log until_full",
            "",
            "# Walk to the chest at these coordinates and put every oak log in it:",
            "# (no item list = put EVERYTHING away; list items to be picky)",
            "deposit 100 64 200 oak_log",
            "",
            "# Back to the top, forever (until you stop the script):",
            "loop",
            "");

    static final String EXAMPLE_JS = String.join("\n",
            "// Oak log farm (JavaScript version) - edit chest coords, then:  #script run oak_farm",
            "// Blocking calls (b.mineUntilFull etc.) return when the step is done,",
            "// so plain loops/ifs/functions work. Rules are checked every tick",
            "// by the game thread and interrupt the current step.",
            "",
            "// If a player comes within 40 blocks, disconnect:",
            "b.onPlayerNearby(40, \"disconnect\");",
            "// If a hostile mob gets within 12 blocks, fight it, then keep mining:",
            "b.onHostileNearby(12, \"fight\");",
            "// At 6 HP or below, run away:",
            "b.onLowHealth(6, \"flee\");",
            "",
            "// FOREVER: fill up on oak logs, drop them in the chest, repeat.",
            "// (deposit with no item list would put EVERYTHING in the chest.)",
            "while (true) {",
            "    b.mineUntilFull(\"oak_log\");",
            "    b.deposit(100, 64, 200, \"oak_log\");",
            "    if (b.inventoryCount(\"oak_log\") > 0) {",
            "        b.log(\"still holding oak logs, depositing again\");",
            "    }",
            "    if (b.health() < 10) {",
            "        b.log(\"hurt - waiting to heal up\");",
            "        b.waitUntil(() => b.health() >= 18);",
            "    }",
            "}",
            "");
}
