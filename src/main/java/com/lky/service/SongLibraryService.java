package com.lky.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 点歌曲库：网页版点歌转出来的 RVC 成品放在这里，index.json 里标了每首的副歌时间段。
 * QQ 里点歌就直接切副歌发语音条，这样才有真正的旋律和伴奏。
 */
@Service
public class SongLibraryService {

    private static final Logger log = LoggerFactory.getLogger(SongLibraryService.class);

    @Value("${qq.song-dir:D:/AICompany/AICompany/frontend/public/songs}")
    private String songDir;

    @Value("${qq.ffmpeg:D:/AICompany/tools/SakuraTTS/SakuraTTS-windows-x64-zh/runtime/bin/ffmpeg.exe}")
    private String ffmpeg;

    private final ObjectMapper mapper = new ObjectMapper();

    private List<Entry> entries = List.of();
    private long loadedAt = 0L;

    private record Entry(String name, String file, List<String> alias, double[] chorus) {
    }

    /** 刚转完一首新歌要立刻用上，别等那分钟缓存过期。 */
    public synchronized void refresh() {
        loadedAt = 0L;
    }

    /** 整首按 55 秒一段切开，每段都能当一条语音条发；切不动返回空列表。 */
    public List<byte[]> clipsOf(Path file) {
        List<byte[]> clips = new ArrayList<>();
        // 不知道确切时长也没关系，切到后面 ffmpeg 会给出空段，空了就说明到底了
        for (int index = 0; index < 12; index++) {
            byte[] clip = cut(file, index * 55.0, 55);
            if (clip.length < 2048) {
                break;
            }
            clips.add(clip);
        }
        return clips;
    }

    /** 整首成品的本地路径，没命中或文件不在返回 null。 */
    public Path fullSong(String text) {
        Entry hit = find(text);
        if (hit == null) {
            return null;
        }
        Path file = Path.of(songDir, hit.file());
        return Files.exists(file) ? file : null;
    }

    /** 没说歌名就从曲库随机挑一首的副歌，别退回没旋律的念白。 */
    public byte[] randomChorus() {
        Entry pick = randomEntry();
        if (pick == null || pick.chorus() == null || pick.chorus().length < 2) {
            return new byte[0];
        }
        Path file = Path.of(songDir, pick.file());
        if (!Files.exists(file)) {
            return new byte[0];
        }
        double from = pick.chorus()[0];
        double length = Math.max(5, pick.chorus()[1] - pick.chorus()[0]);
        return cut(file, from, Math.min(length, 55));
    }

    /** 没说歌名又点名要完整版，就随机挑一首整首。 */
    public Path randomFullSong() {
        Entry pick = randomEntry();
        if (pick == null) {
            return null;
        }
        Path file = Path.of(songDir, pick.file());
        return Files.exists(file) ? file : null;
    }

    private Entry randomEntry() {
        List<Entry> all = load();
        if (all.isEmpty()) {
            return null;
        }
        return all.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(all.size()));
    }

    /** 按用户这句话找歌，命中就把副歌切出来转成 wav；找不到或切失败返回空数组。 */
    public byte[] chorus(String text) {
        Entry hit = find(text);
        if (hit == null) {
            return new byte[0];
        }
        if (hit.chorus() == null || hit.chorus().length < 2) {
            return new byte[0];
        }
        Path file = Path.of(songDir, hit.file());
        if (!Files.exists(file)) {
            log.warn("曲库文件不存在：{}", file);
            return new byte[0];
        }
        double from = hit.chorus()[0];
        double length = Math.max(5, hit.chorus()[1] - hit.chorus()[0]);
        return cut(file, from, Math.min(length, 55));
    }

    /** 句子里的歌名要和曲库对得上，别名也算，取命中里最长的那个免得被短名抢走。 */
    private Entry find(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String lower = text.toLowerCase();
        Entry best = null;
        int bestLength = 0;
        for (Entry entry : load()) {
            List<String> keys = new ArrayList<>();
            keys.add(entry.name());
            if (entry.alias() != null) {
                keys.addAll(entry.alias());
            }
            for (String key : keys) {
                if (key == null || key.isBlank()) {
                    continue;
                }
                if (lower.contains(key.toLowerCase()) && key.length() > bestLength) {
                    best = entry;
                    bestLength = key.length();
                }
            }
        }
        return best;
    }

    /** index.json 很小，改了就重新读，一分钟最多看一次。 */
    private synchronized List<Entry> load() {
        if (System.currentTimeMillis() - loadedAt < 60_000L && !entries.isEmpty()) {
            return entries;
        }
        loadedAt = System.currentTimeMillis();
        Path index = Path.of(songDir, "index.json");
        if (!Files.exists(index)) {
            return entries;
        }
        try {
            List<Map<String, Object>> raw = mapper.readValue(Files.readString(index),
                    new TypeReference<List<Map<String, Object>>>() { });
            List<Entry> list = new ArrayList<>();
            for (Map<String, Object> item : raw) {
                Object name = item.get("name");
                Object file = item.get("file");
                if (name == null || file == null) {
                    continue;
                }
                List<String> alias = new ArrayList<>();
                Object aliasRaw = item.get("alias");
                if (aliasRaw instanceof List<?> values) {
                    for (Object value : values) {
                        if (value != null) {
                            alias.add(String.valueOf(value));
                        }
                    }
                }
                double[] chorus = null;
                Object chorusRaw = item.get("chorus");
                if (chorusRaw instanceof List<?> values && values.size() >= 2) {
                    chorus = new double[]{
                            Double.parseDouble(String.valueOf(values.get(0))),
                            Double.parseDouble(String.valueOf(values.get(1)))
                    };
                }
                list.add(new Entry(String.valueOf(name), String.valueOf(file), alias, chorus));
            }
            entries = list;
        } catch (Exception e) {
            log.warn("读取曲库索引失败：{}", e.getMessage());
        }
        return entries;
    }

    /** 用 ffmpeg 从成品里切一段，直接出 32k 单声道 wav。 */
    private byte[] cut(Path file, double from, double length) {
        try {
            ProcessBuilder builder = new ProcessBuilder(
                    ffmpeg, "-v", "error",
                    "-ss", String.valueOf(from),
                    "-t", String.valueOf(length),
                    "-i", file.toString(),
                    "-ac", "1", "-ar", "32000",
                    "-f", "wav", "pipe:1");
            builder.redirectErrorStream(false);
            Process process = builder.start();
            byte[] audio = process.getInputStream().readAllBytes();
            process.getErrorStream().close();
            process.waitFor();
            if (audio.length < 1024) {
                log.warn("切副歌失败：{} 只有 {} 字节", file.getFileName(), audio.length);
                return new byte[0];
            }
            return audio;
        } catch (IOException e) {
            log.warn("调用 ffmpeg 失败：{}", e.getMessage());
            return new byte[0];
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new byte[0];
        }
    }
}
