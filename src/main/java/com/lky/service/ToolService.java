package com.lky.service;

import com.lky.model.ToolItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 待办、便签、到点提醒。
 * 除了面板上手动加，聊天里说一句“帮我记一下…”“明天提醒我…”也会自动记进来，
 * 这部分用关键词加规则解析，不走模型，快而且不会瞎编时间。
 */
@Service
public class ToolService {

    private static final Logger log = LoggerFactory.getLogger(ToolService.class);

    /** 明确在让我记事才处理，闲聊里出现“记得”不算 */
    private static final String[] COMMANDS = {
            "帮我记", "记一下", "记下来", "记录一下", "加个待办", "加个提醒",
            "提醒我", "提醒一下", "记个笔记", "备忘",
    };

    private static final String[] CHIT_CHAT = {"我记得", "你记得", "还记得", "记得吗", "别忘了吗"};

    private static final String[] NOISE = {
            "帮我记一下", "帮我记录一下", "帮我记", "记一下", "记下来", "记录一下",
            "加个待办", "加个提醒", "提醒我一下", "提醒我", "提醒一下",
            "记个笔记", "帮我备忘", "备忘一下", "备忘",
    };

    private final PersistService persist;
    private final List<ToolItem> todos = new ArrayList<>();
    private final List<ToolItem> notes = new ArrayList<>();

    public ToolService(PersistService persist) {
        this.persist = persist;
    }

    @PostConstruct
    void init() {
        todos.addAll(persist.loadTodos());
        notes.addAll(persist.loadNotes());
        log.info("待办 {} 条，便签 {} 条", todos.size(), notes.size());
    }

    // ===== 待办 =====

    public synchronized List<ToolItem> todos() {
        return new ArrayList<>(todos);
    }

    public synchronized ToolItem addTodo(String text, Long dueAt) {
        ToolItem item = new ToolItem(UUID.randomUUID().toString().substring(0, 8), "todo", text, dueAt);
        todos.add(item);
        persist.saveTodos(todos);
        return item;
    }

    public synchronized boolean toggleTodo(String id) {
        for (ToolItem item : todos) {
            if (item.id.equals(id)) {
                item.done = !item.done;
                persist.saveTodos(todos);
                return item.done;
            }
        }
        return false;
    }

    public synchronized void removeTodo(String id) {
        todos.removeIf(item -> item.id.equals(id));
        persist.saveTodos(todos);
    }

    /** 到点了还没提醒过的，前端定时来取，取完调一遍 ack */
    public synchronized List<ToolItem> dueTodos() {
        long now = System.currentTimeMillis();
        List<ToolItem> out = new ArrayList<>();
        for (ToolItem item : todos) {
            if (!item.done && !item.reminded && item.dueAt != null && item.dueAt <= now) {
                out.add(item);
            }
        }
        return out;
    }

    public synchronized void ackDue(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        for (ToolItem item : todos) {
            if (ids.contains(item.id)) {
                item.reminded = true;
            }
        }
        persist.saveTodos(todos);
    }

    // ===== 便签 =====

    public synchronized List<ToolItem> notes() {
        return new ArrayList<>(notes);
    }

    public synchronized ToolItem addNote(String text) {
        ToolItem item = new ToolItem(UUID.randomUUID().toString().substring(0, 8), "note", text, null);
        notes.add(0, item);
        persist.saveNotes(notes);
        return item;
    }

    public synchronized void removeNote(String id) {
        notes.removeIf(item -> item.id.equals(id));
        persist.saveNotes(notes);
    }

    // ===== 聊天里自动识别 =====

    /**
     * 看看这句话是不是在让我记事。
     * 是的话直接记进待办或便签，返回一句自然的确认；不是就返回 null，交给模型正常聊。
     */
    public String tryHandle(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty() || text.length() > 60) {
            return null;
        }
        for (String bad : CHIT_CHAT) {
            if (text.contains(bad)) {
                return null;
            }
        }
        boolean hit = false;
        for (String word : COMMANDS) {
            if (text.contains(word)) {
                hit = true;
                break;
            }
        }
        if (!hit) {
            return null;
        }

        Long dueAt = parseDue(text);
        String body = cleanBody(text);
        if (body.isEmpty()) {
            return null;
        }

        boolean asNote = text.contains("笔记") || (text.contains("备忘") && dueAt == null);
        if (asNote) {
            addNote(body);
            return "记便签上了 「" + body + "」";
        }

        addTodo(body, dueAt);
        if (dueAt != null) {
            return "记好了 「" + body + "」 " + formatDue(dueAt) + "叫你";
        }
        return "记下来了 「" + body + "」";
    }

    /** 从话里把时间抠出来，抠不到就返回 null */
    private Long parseDue(String text) {
        LocalDateTime now = LocalDateTime.now();
        ZoneId zone = ZoneId.systemDefault();

        Matcher min = Pattern.compile("(\\d{1,3}|半|一|两|三)\\s*分钟后").matcher(text);
        if (min.find()) {
            int m = chineseNumber(min.group(1));
            if (m > 0) {
                return now.plusMinutes(m).atZone(zone).toInstant().toEpochMilli();
            }
        }
        Matcher hour = Pattern.compile("(\\d{1,2}|半|一|两|三)\\s*(个)?小时后").matcher(text);
        if (hour.find()) {
            int h = chineseNumber(hour.group(1));
            if (h > 0) {
                return now.plusHours(h).atZone(zone).toInstant().toEpochMilli();
            }
        }

        LocalDate day = null;
        if (text.contains("大后天")) {
            day = LocalDate.now().plusDays(3);
        } else if (text.contains("后天")) {
            day = LocalDate.now().plusDays(2);
        } else if (text.contains("明天")) {
            day = LocalDate.now().plusDays(1);
        } else if (text.contains("今天") || text.contains("待会") || text.contains("一会儿")) {
            day = LocalDate.now();
        }
        if (day == null) {
            return null;
        }

        int atHour = 9;
        if (text.contains("晚上") || text.contains("下午")) {
            atHour = 19;
        } else if (text.contains("中午")) {
            atHour = 12;
        } else if (text.contains("上午") || text.contains("早上")) {
            atHour = 9;
        }
        Matcher clock = Pattern.compile("(\\d{1,2})\\s*[点:：]").matcher(text);
        boolean hasClock = clock.find();
        if (hasClock) {
            int h = Integer.parseInt(clock.group(1));
            if (h >= 0 && h <= 23) {
                if (h < 12 && (text.contains("下午") || text.contains("晚上"))) {
                    h += 12;
                }
                atHour = h;
            }
        }
        // 只说今天又没具体钟点，就当今天收工前提醒
        if (text.contains("今天") && !hasClock && !text.contains("上午") && !text.contains("下午")
                && !text.contains("中午") && !text.contains("晚上") && !text.contains("早上")) {
            return LocalDate.now().atTime(21, 0).atZone(zone).toInstant().toEpochMilli();
        }
        LocalDateTime when = day.atTime(atHour, 0);
        if (when.isBefore(now)) {
            when = when.plusDays(1);
        }
        return when.atZone(zone).toInstant().toEpochMilli();
    }

    private int chineseNumber(String raw) {
        switch (raw) {
            case "半":
                return 30;
            case "一":
                return 1;
            case "两":
                return 2;
            case "三":
                return 3;
            default:
                try {
                    return Integer.parseInt(raw);
                } catch (Exception e) {
                    return 0;
                }
        }
    }

    /** 把“帮我记一下”“提醒我”这类话和时间词剥掉，只留要做的事 */
    private String cleanBody(String text) {
        String body = text;
        for (String word : NOISE) {
            body = body.replace(word, "");
        }
        body = body.replaceAll("^(今天|明天|后天|大后天|上午|下午|中午|晚上|早上|待会|一会儿)", "");
        body = body.replaceAll("^(我)?(得|要|需要|应该|想|记得)", "");
        body = body.replaceAll("^(今天|明天|后天|上午|下午|中午|晚上|早上)", "");
        body = body.replaceAll("[，,。！!？?；;～~\\s]+$", "");
        return body.trim();
    }

    private String formatDue(long dueAt) {
        LocalDateTime t = LocalDateTime.ofInstant(Instant.ofEpochMilli(dueAt), ZoneId.systemDefault());
        LocalDate today = LocalDate.now();
        String day;
        if (t.toLocalDate().equals(today)) {
            day = "今天";
        } else if (t.toLocalDate().equals(today.plusDays(1))) {
            day = "明天";
        } else if (t.toLocalDate().equals(today.plusDays(2))) {
            day = "后天";
        } else {
            day = t.getMonthValue() + "月" + t.getDayOfMonth() + "日";
        }
        int h = t.getHour();
        String period;
        if (h < 6) {
            period = "凌晨";
        } else if (h < 12) {
            period = "上午";
        } else if (h < 14) {
            period = "中午";
        } else if (h < 18) {
            period = "下午";
        } else {
            period = "晚上";
        }
        int h12 = h % 12 == 0 ? 12 : h % 12;
        String clock = period + h12 + "点";
        if (t.getMinute() != 0) {
            clock += t.getMinute() + "分";
        }
        return day + clock;
    }
}
