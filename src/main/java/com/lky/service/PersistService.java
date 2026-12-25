package com.lky.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lky.model.HistoryItem;
import com.lky.model.Profile;
import com.lky.model.ToolItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * 把画像、聊天记录、长期记忆落到本地 JSON 文件，重启后能接着聊。
 * 文件很小（几百 KB），每次直接整份重写，先写临时文件再替换，避免写一半断电损坏。
 */
@Service
public class PersistService {

    private static final Logger log = LoggerFactory.getLogger(PersistService.class);

    private final ObjectMapper mapper = new ObjectMapper();
    private final Path dir;

    public PersistService(@Value("${companion.data-dir:data}") String dataDir) {
        this.dir = Path.of(dataDir).toAbsolutePath();
        try {
            Files.createDirectories(dir);
            log.info("数据目录：{}", dir);
        } catch (Exception e) {
            log.warn("创建数据目录失败：{}", e.getMessage());
        }
    }

    public Path dir() {
        return dir;
    }

    public Profile loadProfile() {
        Profile profile = read("profile.json", new TypeReference<Profile>() {
        });
        return profile == null ? new Profile() : profile;
    }

    public void saveProfile(Profile profile) {
        write("profile.json", profile);
    }

    public List<HistoryItem> loadHistory() {
        List<HistoryItem> items = read("history.json", new TypeReference<List<HistoryItem>>() {
        });
        return items == null ? new ArrayList<>() : items;
    }

    public void saveHistory(List<HistoryItem> items) {
        write("history.json", items);
    }

    public List<String> loadMemories() {
        List<String> items = read("memory.json", new TypeReference<List<String>>() {
        });
        return items == null ? new ArrayList<>() : items;
    }

    public void saveMemories(List<String> items) {
        write("memory.json", items);
    }

    public List<ToolItem> loadTodos() {
        List<ToolItem> items = read("todos.json", new TypeReference<List<ToolItem>>() {
        });
        return items == null ? new ArrayList<>() : items;
    }

    public void saveTodos(List<ToolItem> items) {
        write("todos.json", items);
    }

    public List<ToolItem> loadNotes() {
        List<ToolItem> items = read("notes.json", new TypeReference<List<ToolItem>>() {
        });
        return items == null ? new ArrayList<>() : items;
    }

    public void saveNotes(List<ToolItem> items) {
        write("notes.json", items);
    }

    private <T> T read(String name, TypeReference<T> type) {
        Path file = dir.resolve(name);
        if (!Files.exists(file)) {
            return null;
        }
        try {
            return mapper.readValue(Files.readString(file, StandardCharsets.UTF_8), type);
        } catch (Exception e) {
            log.warn("读取 {} 失败：{}", name, e.getMessage());
            return null;
        }
    }

    private void write(String name, Object value) {
        Path file = dir.resolve(name);
        Path tmp = dir.resolve(name + ".tmp");
        try {
            mapper.writerWithDefaultPrettyPrinter()
                    .writeValue(Files.newBufferedWriter(tmp, StandardCharsets.UTF_8), value);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicFail) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.warn("写入 {} 失败：{}", name, e.getMessage());
        }
    }
}
