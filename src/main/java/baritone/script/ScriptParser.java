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

import java.util.ArrayList;
import java.util.List;

/**
 * Parser for Baritone scripts: one directive per line, {@code #} comments.
 * Pure Java (no Minecraft types) so it can be unit-tested cheaply.
 *
 * <p>Steps run in order:
 * <pre>
 * mine oak_log until_full        mine &lt;blocks...&gt; until_full|forever|&lt;count&gt;
 * goto 100 64 200                goto &lt;x&gt; &lt;y&gt; &lt;z&gt;
 * deposit 100 64 200 oak_log     deposit &lt;x&gt; &lt;y&gt; &lt;z&gt; [items...] (empty = everything)
 * wait 30                        wait &lt;seconds&gt; (suffix s) or &lt;ticks&gt; (suffix t)
 * fight 20                       fight &lt;seconds&gt;: combat forced on for this long
 * chat hello                     chat &lt;text...&gt; (leading / sends a command)
 * disconnect                     disconnect now
 * loop                           jump back to the first step
 * stop                           end the script
 * </pre>
 * Rules are checked every tick and interrupt the current step:
 * <pre>
 * on_player_nearby 40 disconnect    actions: disconnect | flee | pause
 * on_hostile_nearby 12 fight        actions: fight | flee | pause
 * on_low_health 6 flee              actions: disconnect | flee | eat
 * </pre>
 */
public final class ScriptParser {

    private ScriptParser() {
    }

    public static final class Step {
        public final String verb;
        public final List<String> args;
        public final String raw;
        public final int line;

        Step(String verb, List<String> args, String raw, int line) {
            this.verb = verb;
            this.args = args;
            this.raw = raw;
            this.line = line;
        }

        @Override
        public String toString() {
            return "line " + line + ": " + raw;
        }
    }

    public static final class Rule {
        public final String trigger;
        public final List<String> args;
        public final String action;
        public final String raw;
        public final int line;

        Rule(String trigger, List<String> args, String action, String raw, int line) {
            this.trigger = trigger;
            this.args = args;
            this.action = action;
            this.raw = raw;
            this.line = line;
        }

        @Override
        public String toString() {
            return "line " + line + ": " + raw;
        }
    }

    public static final class Parsed {
        public final List<Step> steps = new ArrayList<>();
        public final List<Rule> rules = new ArrayList<>();
    }

    public static class ScriptParseException extends Exception {
        ScriptParseException(String message) {
            super(message);
        }
    }

    public static Parsed parse(List<String> lines) throws ScriptParseException {
        Parsed parsed = new Parsed();
        for (int i = 0; i < lines.size(); i++) {
            int lineNo = i + 1;
            String raw = lines.get(i);
            String line = stripComment(raw).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\s+");
            String head = parts[0].toLowerCase(java.util.Locale.ROOT);
            List<String> args = new ArrayList<>();
            for (int j = 1; j < parts.length; j++) {
                args.add(parts[j]);
            }
            switch (head) {
                case "mine": {
                    require(lineNo, raw, args.size() >= 2,
                            "mine needs at least one block and an end condition, e.g. `mine oak_log until_full`");
                    String last = args.get(args.size() - 1).toLowerCase(java.util.Locale.ROOT);
                    if (!last.equals("until_full") && !last.equals("forever")) {
                        parseInt(lineNo, raw, last);
                    }
                    parsed.steps.add(new Step(head, args, line, lineNo));
                    break;
                }
                case "goto": {
                    require(lineNo, raw, args.size() == 3, "goto needs x y z, e.g. `goto 100 64 200`");
                    for (String a : args) {
                        parseInt(lineNo, raw, a);
                    }
                    parsed.steps.add(new Step(head, args, line, lineNo));
                    break;
                }
                case "deposit": {
                    require(lineNo, raw, args.size() >= 3,
                            "deposit needs x y z and optionally item names, e.g. `deposit 100 64 200 oak_log`");
                    for (int j = 0; j < 3; j++) {
                        parseInt(lineNo, raw, args.get(j));
                    }
                    parsed.steps.add(new Step(head, args, line, lineNo));
                    break;
                }
                case "wait": {
                    require(lineNo, raw, args.size() == 1, "wait needs a duration, e.g. `wait 30` or `wait 100t`");
                    parseDurationTicks(lineNo, raw, args.get(0));
                    parsed.steps.add(new Step(head, args, line, lineNo));
                    break;
                }
                case "fight": {
                    require(lineNo, raw, args.size() == 1, "fight needs seconds, e.g. `fight 20`");
                    parseInt(lineNo, raw, args.get(0));
                    parsed.steps.add(new Step(head, args, line, lineNo));
                    break;
                }
                case "chat": {
                    require(lineNo, raw, args.size() >= 1, "chat needs text, e.g. `chat hello`");
                    parsed.steps.add(new Step(head, args, line, lineNo));
                    break;
                }
                case "disconnect":
                case "loop":
                case "stop": {
                    require(lineNo, raw, args.isEmpty(), head + " takes no arguments");
                    parsed.steps.add(new Step(head, args, line, lineNo));
                    break;
                }
                case "on_player_nearby":
                case "on_hostile_nearby": {
                    require(lineNo, raw, args.size() == 2,
                            head + " needs a range and an action, e.g. `on_player_nearby 40 disconnect`");
                    parseInt(lineNo, raw, args.get(0));
                    String action = args.get(1).toLowerCase(java.util.Locale.ROOT);
                    require(lineNo, raw, isValidRuleAction(head, action),
                            "invalid action `" + args.get(1) + "` for " + head);
                    List<String> ruleArgs = new ArrayList<>(args.subList(0, 1));
                    parsed.rules.add(new Rule(head, ruleArgs, action, line, lineNo));
                    break;
                }
                case "on_low_health": {
                    require(lineNo, raw, args.size() == 2,
                            "on_low_health needs a health value and an action, e.g. `on_low_health 6 flee`");
                    parseDouble(lineNo, raw, args.get(0));
                    String action = args.get(1).toLowerCase(java.util.Locale.ROOT);
                    require(lineNo, raw, isValidRuleAction(head, action),
                            "invalid action `" + args.get(1) + "` for on_low_health (disconnect|flee|eat)");
                    List<String> ruleArgs = new ArrayList<>(args.subList(0, 1));
                    parsed.rules.add(new Rule(head, ruleArgs, action, line, lineNo));
                    break;
                }
                default:
                    throw new ScriptParseException("line " + lineNo + ": unknown directive `" + parts[0]
                            + "` in `" + raw.trim() + "`");
            }
        }
        return parsed;
    }

    private static boolean isValidRuleAction(String trigger, String action) {
        switch (trigger) {
            case "on_player_nearby":
                return action.equals("disconnect") || action.equals("flee") || action.equals("pause");
            case "on_hostile_nearby":
                return action.equals("fight") || action.equals("flee") || action.equals("pause");
            case "on_low_health":
                return action.equals("disconnect") || action.equals("flee") || action.equals("eat");
            default:
                return false;
        }
    }

    private static String stripComment(String line) {
        int idx = line.indexOf('#');
        return idx < 0 ? line : line.substring(0, idx);
    }

    private static void require(int lineNo, String raw, boolean ok, String message) throws ScriptParseException {
        if (!ok) {
            throw new ScriptParseException("line " + lineNo + ": " + message + " (in `" + raw.trim() + "`)");
        }
    }

    private static int parseInt(int lineNo, String raw, String value) throws ScriptParseException {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new ScriptParseException("line " + lineNo + ": expected a number but got `" + value + "` (in `" + raw.trim() + "`)");
        }
    }

    private static void parseDouble(int lineNo, String raw, String value) throws ScriptParseException {
        try {
            Double.parseDouble(value);
        } catch (NumberFormatException e) {
            throw new ScriptParseException("line " + lineNo + ": expected a number but got `" + value + "` (in `" + raw.trim() + "`)");
        }
    }

    /** `30` / `30s` = seconds, `100t` = ticks. Returns duration in ticks. */
    public static long parseDurationTicks(int lineNo, String raw, String value) throws ScriptParseException {
        String v = value.trim().toLowerCase(java.util.Locale.ROOT);
        try {
            if (v.endsWith("t")) {
                return Long.parseLong(v.substring(0, v.length() - 1));
            }
            if (v.endsWith("s")) {
                return Math.round(Double.parseDouble(v.substring(0, v.length() - 1)) * 20);
            }
            return Math.round(Double.parseDouble(v) * 20);
        } catch (NumberFormatException e) {
            throw new ScriptParseException("line " + lineNo + ": invalid duration `" + value + "` (in `" + raw.trim() + "`)");
        }
    }
}
