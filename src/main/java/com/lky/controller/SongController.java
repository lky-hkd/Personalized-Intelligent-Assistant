package com.lky.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 点歌：先列候选让人挑，再转音色入库。
 * 转一首要两三分钟，所以开成后台任务，前端拿着 id 轮询进度。
 */
@RestController
@RequestMapping("/api/song")
@CrossOrigin
public class SongController {

    private static final Logger log = LoggerFactory.getLogger(SongController.class);

    /** 分离人声、识别歌词都在这个 venv 里；RVC 内部再切到 python310。 */
    private static final String PYTHON = "D:/AICompany/tools/rvc-venv/Scripts/python.exe";
    private static final String WORK = "D:/AICompany/tools/rvc-weights";
    /** 脚本最后一行固定是 "RESULT {json}"，别去猜人类可读的输出。 */
    private static final String RESULT = "RESULT ";

    private final ObjectMapper mapper = new ObjectMapper();
    /** 显卡只有一张，同时转两首只会互相拖慢。 */
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();

    /** 搜索候选：只搜不下，几百毫秒就回来了。 */
    @GetMapping("/candidates")
    public Map<String, Object> candidates(@RequestParam String name) {
        String keyword = name == null ? "" : name.trim();
        if (keyword.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "歌名不能为空");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        try {
            String output = runText(List.of(PYTHON, "song.py", "--list", keyword), 40);
            int from = output.indexOf('[');
            int to = output.lastIndexOf(']');
            if (from >= 0 && to > from) {
                items = mapper.readValue(output.substring(from, to + 1),
                        new TypeReference<List<Map<String, Object>>>() { });
            }
        } catch (Exception e) {
            log.warn("搜索候选失败：{}", e.getMessage());
        }
        return Map.of("name", keyword, "candidates", items);
    }

    /** 开始转换，立刻返回任务 id。 */
    @PostMapping("/build")
    public Map<String, Object> build(@RequestBody Map<String, String> body) {
        String name = body.getOrDefault("name", "").trim();
        String id = body.getOrDefault("id", "").trim();
        if (name.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "歌名不能为空");
        }
        // 同一首歌已经在转就直接复用，别排队等两遍
        for (Job job : jobs.values()) {
            if (job.keyword.equals(name) && "running".equals(job.status)) {
                return job.toMap();
            }
        }
        jobs.values().removeIf(job -> !"running".equals(job.status)
                && System.currentTimeMillis() - job.startedAt > 600_000L);

        Job job = new Job(name);
        jobs.put(job.id, job);
        List<String> command = new ArrayList<>(List.of(PYTHON, "song.py", name));
        if (!id.isEmpty()) {
            command.add("--id");
            command.add(id);
        }
        pool.submit(() -> runBuild(job, command));
        return job.toMap();
    }

    @GetMapping("/jobs/{id}")
    public Map<String, Object> job(@PathVariable String id) {
        Job job = jobs.get(id);
        if (job == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "任务不存在");
        }
        return job.toMap();
    }

    private void runBuild(Job job, List<String> command) {
        String result = "";
        try {
            Process process = start(command);
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                    if (line.startsWith(RESULT)) {
                        result = line.substring(RESULT.length()).trim();
                    } else {
                        stepOf(job, line);
                    }
                }
            }
            process.waitFor();
            if (result.isEmpty()) {
                job.status = "failed";
                job.reason = "转换脚本没给出结果";
                return;
            }
            Map<String, Object> data = mapper.readValue(result, new TypeReference<Map<String, Object>>() { });
            job.file = String.valueOf(data.getOrDefault("file", ""));
            job.note = String.valueOf(data.getOrDefault("note", ""));
            if (Boolean.TRUE.equals(data.get("ok")) && !job.file.isEmpty()) {
                job.status = "done";
                job.step = "入库完成";
            } else {
                job.status = "failed";
                job.reason = job.note.isEmpty() ? "没转成" : job.note;
                job.step = "这首没转成";
            }
        } catch (Exception e) {
            log.warn("转换失败：{}", e.getMessage());
            job.status = "failed";
            job.reason = "转换失败：" + e.getMessage();
            job.step = "出错了";
        } finally {
            if ("running".equals(job.status)) {
                job.status = "failed";
                job.reason = "转换中断";
            }
            log.info("点歌任务 {} 结束：{} {}", job.keyword, job.status, job.note);
        }
    }

    /** 把脚本的进度揉成一句人话，前端直接显示。 */
    private void stepOf(Job job, String line) {
        if (line.startsWith("歌词基准")) {
            job.step = "先找一份歌词当对照";
        } else if (line.startsWith("下到：")) {
            job.step = "音源下好了 正在分离人声";
        } else if (line.startsWith("分离完成")) {
            job.step = "分离完成 正在换音色";
        } else if (line.startsWith("歌词校验")) {
            job.step = "在核对歌词是不是这首";
        } else if (line.startsWith("转换完成")) {
            job.step = "音色换好了 正在混音";
        } else if (line.startsWith("混音完成")) {
            job.step = "混音完成 正在入库";
        } else if (line.startsWith("时长不足") || line.startsWith("下载失败")
                || line.startsWith("解码失败") || line.contains("只有试听片段")) {
            job.step = "这条下不到整首 换下一条";
        }
    }

    private Process start(List<String> command) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(command).directory(new File(WORK));
        builder.redirectErrorStream(true);
        // 输出里有中文和歌名，统一按 UTF-8 走，别被控制台编码截断
        builder.environment().put("PYTHONIOENCODING", "utf-8");
        builder.environment().put("PYTHONUNBUFFERED", "1");
        builder.environment().put("HF_ENDPOINT", "https://hf-mirror.com");
        return builder.start();
    }

    private String runText(List<String> command, long seconds) throws Exception {
        Process process = start(command);
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                text.append(line).append('\n');
            }
        }
        process.waitFor(seconds, TimeUnit.SECONDS);
        return text.toString();
    }

    private static final class Job {
        final String id = UUID.randomUUID().toString().substring(0, 8);
        final String keyword;
        final long startedAt = System.currentTimeMillis();
        volatile String status = "running";
        volatile String step = "去下音源";
        volatile String file = "";
        volatile String note = "";
        volatile String reason = "";

        Job(String keyword) {
            this.keyword = keyword;
        }

        Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", id);
            data.put("name", keyword);
            data.put("status", status);
            data.put("step", step);
            data.put("file", file);
            data.put("note", note);
            data.put("reason", reason);
            data.put("elapsed", (System.currentTimeMillis() - startedAt) / 1000);
            return data;
        }
    }
}
