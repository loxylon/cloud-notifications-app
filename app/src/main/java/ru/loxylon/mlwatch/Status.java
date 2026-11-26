package ru.loxylon.mlwatch;

import java.util.Locale;

final class Status {
    static String normalize(String raw) {
        switch (raw.toLowerCase(Locale.ROOT)) {
            case "restarting": case "pending": case "queued": case "waiting": case "created": return "queued";
            case "completing": case "running": case "active": case "in_progress": return "running";
            case "succeeded": case "success": case "completed": case "finished": return "completed";
            case "failed": case "error": case "crashed": return "failed";
            case "terminated": case "terminating": case "deleted": case "cancelled": case "canceled": case "stopped": return "cancelled";
            default: return "unknown";
        }
    }
    static boolean alert(String previous, String next) {
        if (previous == null || previous.equals(next)) return false;
        if (next.equals("running")) return previous.equals("queued");
        return (next.equals("completed") || next.equals("failed"))
                && (previous.equals("running") || previous.equals("queued"));
    }
    static String label(String status) {
        switch (status) {
            case "queued": return "В очереди";
            case "running": return "Выполняется";
            case "completed": return "Завершена";
            case "failed": return "Ошибка";
            case "cancelled": return "Остановлена";
            default: return "Неизвестный статус";
        }
    }
    static int color(String status) {
        switch (status) {
            case "queued": return 0xFFE5BD78;
            case "running": return 0xFF89B6FF;
            case "completed": return 0xFFA3E2C4;
            case "failed": return 0xFFFF8B95;
            default: return 0xFFA8ACB4;
        }
    }
}
