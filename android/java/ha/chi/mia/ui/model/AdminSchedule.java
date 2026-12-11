package ha.chi.mia.ui.model;

import java.util.Map;

/** Subset of the gateway scheduler contract. Permission modes and custom tools aren't editable here. */
final class AdminSchedule {
    private AdminSchedule() {}

    static Map<String, Object> draft(Object value) {
        var a = AdminValues.object(value);
        AdminValues.fields(a, "name", "prompt", "projectId", "freq", "limitMin", "limitCost", "missed");
        String project = AdminValues.trimmed(a.get("projectId"), 64, true);
        return Map.of("name", AdminValues.trimmed(a.get("name"), 60, false),
            "prompt", AdminValues.bodyText(a.get("prompt"), 8000, false).trim(),
            "projectId", project.isEmpty() ? "" : AdminValues.id(project), "freq", frequency(a.get("freq")),
            "limitMin", AdminValues.integer(a.get("limitMin"), 1, 600),
            "limitCost", AdminValues.number(a.get("limitCost"), 0, 100),
            "missed", AdminValues.oneOf(a.get("missed"), "ask", "skip", "run"));
    }

    static Map<String, Object> frequency(Object value) {
        var a = AdminValues.object(value);
        String kind = AdminValues.oneOf(a.get("kind"), "daily", "weekly", "monthly", "once", "every", "cron");
        return switch (kind) {
            case "daily" -> {
                AdminValues.fields(a, "kind", "time");
                yield Map.of("kind", kind, "time", time(a.get("time")));
            }
            case "weekly" -> {
                AdminValues.fields(a, "kind", "time", "days");
                yield Map.of("kind", kind, "time", time(a.get("time")), "days", AdminValues.weekdays(a.get("days")));
            }
            case "monthly" -> {
                AdminValues.fields(a, "kind", "time", "day");
                Object day = "last".equals(a.get("day")) ? "last" : AdminValues.integer(a.get("day"), 1, 31);
                yield Map.of("kind", kind, "time", time(a.get("time")), "day", day);
            }
            case "once" -> {
                AdminValues.fields(a, "kind", "time", "date");
                yield Map.of("kind", kind, "time", time(a.get("time")), "date", AdminValues.date(a.get("date")));
            }
            case "every" -> {
                AdminValues.fields(a, "kind", "hours", "from", "to");
                String from = time(a.get("from")), to = time(a.get("to"));
                AdminValues.need(from.compareTo(to) <= 0);
                yield Map.of("kind", kind, "hours", AdminValues.integer(a.get("hours"), 1, 24), "from", from, "to", to);
            }
            case "cron" -> {
                AdminValues.fields(a, "kind", "cron");
                String cron = AdminValues.trimmed(a.get("cron"), 100, false);
                // The gateway checks ranges and cron semantics. Reject names, macros, and extra fields here.
                AdminValues.need(cron.matches("[0-9*/,\\-]+(?:[ ]+[0-9*/,\\-]+){4}"));
                yield Map.of("kind", kind, "cron", cron);
            }
            default -> throw AdminValues.invalid();
        };
    }

    private static String time(Object value) {
        return AdminValues.match(value, 5, "(?:[01][0-9]|2[0-3]):[0-5][0-9]");
    }
}
