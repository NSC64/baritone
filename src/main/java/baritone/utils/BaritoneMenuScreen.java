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

package baritone.utils;

import baritone.Baritone;
import baritone.api.process.IBaritoneProcess;
import baritone.api.utils.SettingsUtil;
import baritone.script.ScriptRunner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Main menu (Right Shift by default, or {@code #menu}): run/stop automation
 * scripts and tune the combat/safety settings without typing chat commands.
 */
public final class BaritoneMenuScreen extends Screen {

    private static final int PANEL_W = 420;
    private static final int PANEL_H = 268;
    private static final int ROWS_VISIBLE = 9;

    private static final String[] TAB_NAMES = {"Scripts", "Combat", "Safety"};
    private static final int[] TAB_COLORS = {0xFF4CAF50, 0xFFFF7043, 0xFF42A5F5};

    private final Baritone baritone;
    private String selectedScript;
    private int tab;
    private int scriptScroll;
    private String feedback = "";
    private long feedbackAt;

    public BaritoneMenuScreen(Baritone baritone) {
        this(baritone, null);
    }

    public BaritoneMenuScreen(Baritone baritone, String selectedScript) {
        super(Component.literal("Baritone"));
        this.baritone = baritone;
        this.selectedScript = selectedScript;
    }

    private ScriptRunner runner() {
        return (ScriptRunner) baritone.getScriptManager();
    }

    private void refresh() {
        Minecraft.getInstance().setScreen(new BaritoneMenuScreen(baritone, selectedScript));
        ((BaritoneMenuScreen) Minecraft.getInstance().screen).tab = tab;
        ((BaritoneMenuScreen) Minecraft.getInstance().screen).scriptScroll = scriptScroll;
        ((BaritoneMenuScreen) Minecraft.getInstance().screen).feedback = feedback;
        ((BaritoneMenuScreen) Minecraft.getInstance().screen).feedbackAt = feedbackAt;
    }

    private void say(String message) {
        feedback = message;
        feedbackAt = System.currentTimeMillis();
    }

    private void saveSettings() {
        SettingsUtil.save(Baritone.settings());
    }

    private int x0() {
        return (this.width - PANEL_W) / 2;
    }

    private int y0() {
        return (this.height - PANEL_H) / 2;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        int x0 = x0();
        int y0 = y0();
        // tabs
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int t = i;
            Button b = Button.builder(Component.literal(TAB_NAMES[i]), btn -> {
                tab = t;
                refresh();
            }).bounds(x0 + 12 + i * 88, y0 + 20, 84, 18).build();
            if (tab == i) {
                b.active = false;
            }
            this.addRenderableWidget(b);
        }
        switch (tab) {
            case 0:
                initScriptsTab(x0, y0);
                break;
            case 1:
                initCombatTab(x0, y0);
                break;
            default:
                initSafetyTab(x0, y0);
                break;
        }
        this.addRenderableWidget(Button.builder(
                Component.literal("Close (" + keyName() + ")"),
                b -> Minecraft.getInstance().setScreen(null))
                .bounds(x0 + PANEL_W - 100, y0 + PANEL_H - 26, 88, 20).build());
    }

    private String keyName() {
        return Baritone.settings().menuKey.value
                .replace("key.keyboard.", "")
                .replace("key.mouse.", "mouse");
    }

    private void initScriptsTab(int x0, int y0) {
        List<File> scripts = runner().listScripts();
        if (selectedScript == null && !scripts.isEmpty()) {
            selectedScript = scripts.get(0).getName();
        }
        int listTop = y0 + 58;
        int rowH = 14;
        int rows = Math.min(ROWS_VISIBLE, Math.max(0, scripts.size() - scriptScroll));
        for (int i = 0; i < rows; i++) {
            File f = scripts.get(scriptScroll + i);
            final String name = f.getName();
            boolean selected = name.equals(selectedScript);
            Button b = Button.builder(
                    Component.literal((selected ? "> " : "  ") + fit(name, 26)),
                    btn -> {
                        selectedScript = name;
                        refresh();
                    }).bounds(x0 + 12, listTop + i * rowH, 200, 13).build();
            this.addRenderableWidget(b);
        }
        this.addRenderableWidget(Button.builder(Component.literal("^"), b -> {
            scriptScroll = Math.max(0, scriptScroll - ROWS_VISIBLE);
            refresh();
        }).bounds(x0 + 12, listTop + ROWS_VISIBLE * rowH + 4, 20, 16).build());
        this.addRenderableWidget(Button.builder(Component.literal("v"), b -> {
            scriptScroll = Math.max(0, Math.min(scriptScroll + ROWS_VISIBLE,
                    Math.max(0, scripts.size() - ROWS_VISIBLE)));
            refresh();
        }).bounds(x0 + 36, listTop + ROWS_VISIBLE * rowH + 4, 20, 16).build());

        this.addRenderableWidget(Button.builder(Component.literal("Run selected"), b -> {
            if (selectedScript == null) {
                say("no script selected");
            } else {
                try {
                    runner().runByName(selectedScript);
                    say("started " + selectedScript);
                } catch (IllegalArgumentException e) {
                    say(fit(e.getMessage(), 60));
                }
            }
            refresh();
        }).bounds(x0 + 64, listTop + ROWS_VISIBLE * rowH + 4, 150, 16).build());

        this.addRenderableWidget(Button.builder(Component.literal(runner().isRunning() ? "Stop script" : "(nothing running)"), b -> {
            runner().stop();
            say("script stopped");
            refresh();
        }).bounds(x0 + 12, listTop + ROWS_VISIBLE * rowH + 26, 200, 16).build());

        this.addRenderableWidget(Button.builder(Component.literal("Stop everything (script + path)"), b -> {
            runner().stop();
            baritone.getPathingBehavior().cancelEverything();
            say("everything stopped");
            refresh();
        }).bounds(x0 + 12, listTop + ROWS_VISIBLE * rowH + 48, 200, 16).build());
    }

    private void initCombatTab(int x0, int y0) {
        int rx = x0 + 222;
        int row = y0 + 52;
        addToggle(rx, row, "Combat (auto-fight)", Baritone.settings().combatEnabled.value,
                v -> Baritone.settings().combatEnabled.value = v);
        row += 22;
        addToggle(rx, row, "Human aim/timing", Baritone.settings().humanCombat.value,
                v -> Baritone.settings().humanCombat.value = v);
        row += 22;
        addToggle(rx, row, "Crit jump attacks", Baritone.settings().combatCrit.value,
                v -> Baritone.settings().combatCrit.value = v);
        row += 22;
        addToggle(rx, row, "Strafe combos", Baritone.settings().combatStrafe.value,
                v -> Baritone.settings().combatStrafe.value = v);
        row += 22;
        addToggle(rx, row, "W-tap / S-tap", Baritone.settings().combatWTap.value,
                v -> Baritone.settings().combatWTap.value = v);
        row += 22;
        addToggle(rx, row, "Jump-reset when hit", Baritone.settings().combatJumpReset.value,
                v -> Baritone.settings().combatJumpReset.value = v);
        row += 22;
        addToggle(rx, row, "Combo discipline", Baritone.settings().combatCombo.value,
                v -> Baritone.settings().combatCombo.value = v);
        row += 22;
        addToggle(rx, row, "Break shields (axe)", Baritone.settings().combatBreakShields.value,
                v -> Baritone.settings().combatBreakShields.value = v);
        row += 22;
        addToggle(rx, row, "Block with shield", Baritone.settings().combatUseShield.value,
                v -> Baritone.settings().combatUseShield.value = v);
        row += 22;
        addToggle(rx, row, "Totem in offhand", Baritone.settings().combatTotem.value,
                v -> Baritone.settings().combatTotem.value = v);
        row += 22;
        addToggle(rx, row, "Pre-gap vs players", Baritone.settings().combatPregap.value,
                v -> Baritone.settings().combatPregap.value = v);
        row += 22;
        addToggle(rx, row, "Fight players who hit you", Baritone.settings().combatAttackPlayersWhenAttacked.value,
                v -> Baritone.settings().combatAttackPlayersWhenAttacked.value = v);

        int stepperRow = y0 + 52;
        addStepper(x0 + 12, stepperRow, "Range", Baritone.settings().combatRange.value, 1, 64,
                v -> Baritone.settings().combatRange.value = v);
        addStepper(x0 + 12, stepperRow + 22, "Flee at HP", Baritone.settings().combatFleeHealth.value.intValue(), 0, 20,
                v -> Baritone.settings().combatFleeHealth.value = (float) v);
        addStepper(x0 + 12, stepperRow + 44, "Heal at HP", Baritone.settings().combatHealHealth.value.intValue(), 0, 20,
                v -> Baritone.settings().combatHealHealth.value = (float) v);
    }

    private void initSafetyTab(int x0, int y0) {
        int rx = x0 + 12;
        int row = y0 + 52;
        addStepper(rx, row, "Disconnect if player closer than", Baritone.settings().safetyDisconnectOnPlayerRange.value, 0, 128,
                v -> Baritone.settings().safetyDisconnectOnPlayerRange.value = v);
        row += 30;
        this.addRenderableWidget(Button.builder(Component.literal("0 disables it (currently "
                + (Baritone.settings().safetyDisconnectOnPlayerRange.value == 0 ? "disabled)"
                : Baritone.settings().safetyDisconnectOnPlayerRange.value + " blocks)")),
                b -> {
                }).bounds(rx, row, 260, 16).build());
        row += 30;
        this.addRenderableWidget(Button.builder(Component.literal("Scripts can also: flee / pause / eat instead"),
                b -> {
                }).bounds(rx, row, 260, 16).build());
        row += 30;
        this.addRenderableWidget(Button.builder(Component.literal("Menu key: " + keyName() + "  (setting menuKey)"),
                b -> {
                }).bounds(rx, row, 260, 16).build());
    }

    private void addToggle(int x, int y, String label, boolean value, java.util.function.Consumer<Boolean> setter) {
        this.addRenderableWidget(Button.builder(
                Component.literal(label + ": " + (value ? "ON" : "OFF")),
                b -> {
                    setter.accept(!value);
                    saveSettings();
                    say(label + " -> " + (!value ? "ON" : "OFF"));
                    refresh();
                }).bounds(x, y, 186, 18).build());
    }

    private void addStepper(int x, int y, String label, int value, int min, int max, java.util.function.IntConsumer setter) {
        String shown = value == 0 && min == 0 ? "off" : String.valueOf(value);
        this.addRenderableWidget(Button.builder(Component.literal("-"), b -> {
            setter.accept(Math.max(min, value - 1));
            saveSettings();
            refresh();
        }).bounds(x, y, 20, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal(label + ": " + shown), b -> {
        }).bounds(x + 24, y, 156, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("+"), b -> {
            setter.accept(Math.min(max, value + 1));
            saveSettings();
            refresh();
        }).bounds(x + 184, y, 20, 18).build());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g, mouseX, mouseY, partialTick);
        int x0 = x0();
        int y0 = y0();

        g.fill(x0, y0, x0 + PANEL_W, y0 + PANEL_H, 0xE6101010);
        int edge = 0xFF555555;
        g.fill(x0, y0, x0 + PANEL_W, y0 + 1, edge);
        g.fill(x0, y0 + PANEL_H - 1, x0 + PANEL_W, y0 + PANEL_H, edge);
        g.fill(x0, y0, x0 + 1, y0 + PANEL_H, edge);
        g.fill(x0 + PANEL_W - 1, y0, x0 + PANEL_W, y0 + PANEL_H, edge);

        // header + tab underline
        g.drawString(this.font, "Baritone", x0 + 12, y0 + 8, 0xFFFFFF);
        g.fill(x0 + 12 + tab * 88, y0 + 38, x0 + 12 + tab * 88 + 84, y0 + 40, TAB_COLORS[tab]);
        super.render(g, mouseX, mouseY, partialTick);

        switch (tab) {
            case 0:
                renderScriptsTab(g, x0, y0);
                break;
            case 1:
                renderCombatTab(g, x0, y0);
                break;
            default:
                renderSafetyTab(g, x0, y0);
                break;
        }

        // footer: feedback, fading after 4s
        String footer = System.currentTimeMillis() - feedbackAt < 4000
                ? feedback
                : "scripts in baritone/scripts/  -  #script run <name>  -  #combat";
        g.drawString(this.font, fit(footer, 68), x0 + 12, y0 + PANEL_H - 20, 0x999999);
    }

    private void renderScriptsTab(GuiGraphics g, int x0, int y0) {
        int listTop = y0 + 58;
        List<File> scripts = runner().listScripts();
        g.drawString(this.font, "Scripts (" + scripts.size() + "):", x0 + 12, y0 + 46, 0xAAAAAA);
        if (scripts.isEmpty()) {
            g.drawString(this.font, "(none in baritone/scripts)", x0 + 16, listTop, 0x777777);
        }
        g.drawString(this.font, "Status:", x0 + 222, y0 + 46, 0xAAAAAA);
        String status = runner().status();
        int sy = y0 + 58;
        for (String line : wrap(status, 32)) {
            g.drawString(this.font, line, x0 + 222, sy, 0xFFFFFF);
            sy += 11;
        }
        sy += 4;
        g.drawString(this.font, "Process:", x0 + 222, sy, 0xAAAAAA);
        sy += 12;
        g.drawString(this.font, fit(currentProcess(), 34), x0 + 222, sy, 0xDDDDDD);
        sy += 16;
        g.drawString(this.font, "Target:", x0 + 222, sy, 0xAAAAAA);
        sy += 12;
        g.drawString(this.font, fit(targetDescription(), 34), x0 + 222, sy, 0xDDDDDD);
    }

    private void renderCombatTab(GuiGraphics g, int x0, int y0) {
        g.drawString(this.font, "Combat tuning (saved to settings.txt):", x0 + 12, y0 + 46, 0xAAAAAA);
        g.drawString(this.font, "Toggles:", x0 + 222, y0 + 46, 0xAAAAAA);
    }

    private void renderSafetyTab(GuiGraphics g, int x0, int y0) {
        g.drawString(this.font, "Safety reflexes:", x0 + 12, y0 + 46, 0xAAAAAA);
    }

    private String currentProcess() {
        try {
            Optional<IBaritoneProcess> inControl = baritone.getPathingControlManager().mostRecentInControl();
            return inControl.map(IBaritoneProcess::displayName).orElse("idle");
        } catch (Exception e) {
            return "idle";
        }
    }

    private String targetDescription() {
        try {
            var target = baritone.getCombatProcess().getCurrentTarget();
            return target == null ? "none" : target.getName().getString();
        } catch (Exception e) {
            return "none";
        }
    }

    private static List<String> wrap(String s, int maxChars) {
        List<String> out = new ArrayList<>();
        String rest = s;
        while (rest.length() > maxChars) {
            int cut = rest.lastIndexOf(' ', maxChars);
            if (cut <= 0) {
                cut = maxChars;
            }
            out.add(rest.substring(0, cut));
            rest = rest.substring(cut).trim();
        }
        out.add(rest);
        return out;
    }

    private static String fit(String s, int maxChars) {
        return s.length() <= maxChars ? s : s.substring(0, maxChars - 1) + "...";
    }

}
