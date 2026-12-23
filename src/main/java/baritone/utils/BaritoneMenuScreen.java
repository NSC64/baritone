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
import baritone.api.utils.SettingsUtil;
import baritone.script.ScriptRunner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.File;
import java.util.List;
import java.util.Optional;

/**
 * Main menu (Right Shift by default, or {@code #menu}): run/stop automation
 * scripts and flip the combat/safety settings without typing chat commands.
 */
public final class BaritoneMenuScreen extends Screen {

    private static final int PANEL_W = 360;
    private static final int PANEL_H = 248;

    private final Baritone baritone;
    private String selectedScript;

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
    }

    private void saveSettings() {
        SettingsUtil.save(Baritone.settings());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        int x0 = (this.width - PANEL_W) / 2;
        int y0 = (this.height - PANEL_H) / 2;
        List<File> scripts = runner().listScripts();
        if (selectedScript == null && !scripts.isEmpty()) {
            selectedScript = scripts.get(0).getName();
        }

        // --- script controls (left column) ---
        this.addRenderableWidget(Button.builder(Component.literal("Run selected script"), b -> {
            if (selectedScript != null) {
                try {
                    runner().runByName(selectedScript);
                } catch (IllegalArgumentException e) {
                    // surfaced in chat by the runner/command layer; status line below covers it
                }
                refresh();
            }
        }).bounds(x0 + 12, y0 + 168, 150, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("Stop script"), b -> {
            runner().stop();
            refresh();
        }).bounds(x0 + 12, y0 + 194, 150, 20).build());

        // --- combat toggles (right column) ---
        int rx = x0 + 178;
        int row = y0 + 52;
        this.addRenderableWidget(toggleButton(rx, row, 168, "Combat (auto-fight)",
                Baritone.settings().combatEnabled.value,
                v -> Baritone.settings().combatEnabled.value = v));
        row += 24;
        this.addRenderableWidget(toggleButton(rx, row, 168, "Block with shield (offhand)",
                Baritone.settings().combatUseShield.value,
                v -> Baritone.settings().combatUseShield.value = v));
        row += 24;
        this.addRenderableWidget(toggleButton(rx, row, 168, "Auto-equip best weapon",
                Baritone.settings().combatAutoEquipWeapon.value,
                v -> Baritone.settings().combatAutoEquipWeapon.value = v));
        row += 24;
        this.addRenderableWidget(toggleButton(rx, row, 168, "Fight players who attack you",
                Baritone.settings().combatAttackPlayersWhenAttacked.value,
                v -> Baritone.settings().combatAttackPlayersWhenAttacked.value = v));

        // --- numeric steppers ---
        int stepperRow = y0 + 156;
        addStepper(rx, stepperRow, "Combat range", Baritone.settings().combatRange.value, 1, 64,
                v -> Baritone.settings().combatRange.value = v);
        addStepper(rx, stepperRow + 24, "Flee at HP <= ", Baritone.settings().combatFleeHealth.value.intValue(), 0, 20,
                v -> Baritone.settings().combatFleeHealth.value = v.floatValue());
        addStepper(rx, stepperRow + 48, "Disconnect if player < ", Baritone.settings().safetyDisconnectOnPlayerRange.value, 0, 128,
                v -> Baritone.settings().safetyDisconnectOnPlayerRange.value = v);

        // --- bottom row ---
        this.addRenderableWidget(Button.builder(Component.literal("Stop everything"), b -> {
            runner().stop();
            baritone.getPathingBehavior().cancelEverything();
            refresh();
        }).bounds(x0 + 12, y0 + PANEL_H - 26, 120, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("Close ("
                + Baritone.settings().menuKey.value.replace("key.keyboard.", "").replace("key.mouse.", "mouse") + ")"), b -> {
            Minecraft.getInstance().setScreen(null);
        }).bounds(x0 + PANEL_W - 92, y0 + PANEL_H - 26, 80, 20).build());
    }

    private Button toggleButton(int x, int y, int w, String label, boolean value, java.util.function.Consumer<Boolean> setter) {
        return Button.builder(Component.literal(label + ": " + (value ? "ON" : "OFF")), b -> {
            setter.accept(!value);
            saveSettings();
            refresh();
        }).bounds(x, y, w, 20).build();
    }

    private void addStepper(int x, int y, String label, int value, int min, int max, java.util.function.IntConsumer setter) {
        String shown = (min == 0 && label.startsWith("Disconnect")) ? (value == 0 ? "off" : value + " blocks")
                : String.valueOf(value);
        this.addRenderableWidget(Button.builder(Component.literal("-"), b -> {
            setter.accept(Math.max(min, value - 1));
            saveSettings();
            refresh();
        }).bounds(x, y, 20, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal(label + ": " + shown), b -> {
        }).bounds(x + 24, y, 104, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("+"), b -> {
            setter.accept(Math.min(max, value + 1));
            saveSettings();
            refresh();
        }).bounds(x + 132, y, 20, 20).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics, mouseX, mouseY, partialTick);
        int x0 = (this.width - PANEL_W) / 2;
        int y0 = (this.height - PANEL_H) / 2;

        graphics.fill(x0, y0, x0 + PANEL_W, y0 + PANEL_H, 0xCC111111);
        graphics.renderOutline(x0, y0, PANEL_W, PANEL_H, 0xFF888888);
        super.render(graphics, mouseX, mouseY, partialTick);

        graphics.drawString(this.font, "Baritone", x0 + 12, y0 + 10, 0xFFFFFF);
        graphics.drawString(this.font, "Scripts (baritone/scripts/*.bts):", x0 + 12, y0 + 26, 0xAAAAAA);

        List<File> scripts = runner().listScripts();
        int sy = y0 + 40;
        if (scripts.isEmpty()) {
            graphics.drawString(this.font, "(none found)", x0 + 12, sy, 0x777777);
        }
        int shown = 0;
        for (File f : scripts) {
            if (shown >= 8) {
                graphics.drawString(this.font, "... and more", x0 + 12, sy, 0x777777);
                break;
            }
            boolean selected = f.getName().equals(selectedScript);
            if (selected) {
                graphics.fill(x0 + 10, sy - 2, x0 + 164, sy + 11, 0x553366FF);
            }
            String label = f.getName().length() > 24 ? f.getName().substring(0, 23) + "..." : f.getName();
            graphics.drawString(this.font, label, x0 + 14, sy, selected ? 0xFFFFFF : 0xBBBBBB);
            sy += 14;
            shown++;
        }

        // status block
        int tx = x0 + 178;
        graphics.drawString(this.font, "Status:", x0 + 12, y0 + 132, 0xAAAAAA);
        String scriptStatus = runner().status();
        graphics.drawString(this.font, fit(scriptStatus, 44), x0 + 12, y0 + 144, 0xFFFFFF);

        String proc = "idle";
        try {
            Optional<?> inControl = baritone.getPathingControlManager().mostRecentInControl();
            if (inControl.isPresent()) {
                proc = ((baritone.api.process.IBaritoneProcess) inControl.get()).displayName();
            }
        } catch (Exception ignored) {
        }
        graphics.drawString(this.font, "Process: " + fit(proc, 44), x0 + 12, y0 + 156, 0xCCCCCC);

        // combat column heading + hints
        graphics.drawString(this.font, "Combat & safety:", tx, y0 + 26, 0xAAAAAA);
        graphics.drawString(this.font, fit("Target: " + targetDescription(), 30), tx, y0 + 40, 0x999999);
        graphics.drawString(this.font, "0 disconnect range = off", tx, y0 + 222, 0x777777);
        if (mouseX >= x0 + 10 && mouseX <= x0 + 164) {
            int idx = (mouseY - (y0 + 38)) / 14;
            if (idx >= 0 && idx < Math.min(8, scripts.size())) {
                graphics.fill(x0 + 10, y0 + 38 + idx * 14, x0 + 164, y0 + 38 + idx * 14 + 13, 0x22FFFFFF);
            }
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

    private static String fit(String s, int maxChars) {
        return s.length() <= maxChars ? s : s.substring(0, maxChars - 1) + "...";
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        int x0 = (this.width - PANEL_W) / 2;
        int y0 = (this.height - PANEL_H) / 2;
        int idx = (int) ((event.y() - (y0 + 38)) / 14);
        List<File> scripts = runner().listScripts();
        if (event.button() == 0 && idx >= 0 && idx < Math.min(8, scripts.size())
                && event.x() >= x0 + 10 && event.x() <= x0 + 164) {
            selectedScript = scripts.get(idx).getName();
            refresh();
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }
}
