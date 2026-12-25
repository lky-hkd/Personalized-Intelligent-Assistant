package com.lky.controller;

import com.lky.model.ToolItem;
import com.lky.service.ToolService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 待办、便签、到点提醒的接口，给聊天窗里的那个实用面板用。
 */
@RestController
@RequestMapping("/api/tools")
public class ToolController {

    private final ToolService toolService;

    public ToolController(ToolService toolService) {
        this.toolService = toolService;
    }

    @GetMapping("/all")
    public Map<String, Object> all() {
        return Map.of("todos", toolService.todos(), "notes", toolService.notes());
    }

    @PostMapping("/todo")
    public ToolItem addTodo(@RequestBody Map<String, Object> body) {
        String text = String.valueOf(body.getOrDefault("text", "")).trim();
        Long dueAt = null;
        Object raw = body.get("dueAt");
        if (raw instanceof Number) {
            dueAt = ((Number) raw).longValue();
        }
        return toolService.addTodo(text, dueAt);
    }

    @PostMapping("/todo/toggle")
    public Map<String, Object> toggle(@RequestBody Map<String, String> body) {
        boolean done = toolService.toggleTodo(body.getOrDefault("id", ""));
        return Map.of("done", done);
    }

    @PostMapping("/todo/remove")
    public Map<String, Object> removeTodo(@RequestBody Map<String, String> body) {
        toolService.removeTodo(body.getOrDefault("id", ""));
        return Map.of("ok", true);
    }

    @PostMapping("/note")
    public ToolItem addNote(@RequestBody Map<String, String> body) {
        return toolService.addNote(body.getOrDefault("text", "").trim());
    }

    @PostMapping("/note/remove")
    public Map<String, Object> removeNote(@RequestBody Map<String, String> body) {
        toolService.removeNote(body.getOrDefault("id", ""));
        return Map.of("ok", true);
    }

    /** 前端每半分钟来问一次有没有该提醒的 */
    @GetMapping("/due")
    public List<ToolItem> due() {
        return toolService.dueTodos();
    }

    @PostMapping("/due/ack")
    public Map<String, Object> ack(@RequestBody Map<String, List<String>> body) {
        toolService.ackDue(body.get("ids"));
        return Map.of("ok", true);
    }
}
