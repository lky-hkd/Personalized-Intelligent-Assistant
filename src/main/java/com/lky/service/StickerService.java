package com.lky.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 表情图：按用户这句话的情绪挑一张，偶尔跟着回复一起发出去。
 * 图放在前端 public/stickers，manifest.json 里带情绪标签。
 */
@Service
public class StickerService {

    private static final Logger log = LoggerFactory.getLogger(StickerService.class);

    private final Path manifest = Paths.get("D:/AICompany/AICompany/frontend/public/stickers/manifest.json");
    /** 情绪词表：先命中哪个算哪个，越靠前越具体。 */
    private static final List<String> SAD = List.of(
            "难过", "伤心", "哭了", "想哭", "委屈", "难受", "崩溃", "抑郁", "emo", "心情不好",
            "好累", "累死", "压力", "不开心", "失眠", "孤独", "寂寞", "烦");
    private static final List<String> ANGRY = List.of(
            "生气", "气死", "愤怒", "讨厌", "烦死", "滚", "闭嘴", "欠揍", "过分", "凭什么", "离谱");
    private static final List<String> SHY = List.of(
            "喜欢你", "爱你", "想你", "表白", "亲亲", "抱抱", "么么", "心动", "宝贝", "老婆",
            "真可爱", "你好可爱", "嫁给我");
    private static final List<String> TIRED = List.of(
            "困", "睡觉", "晚安", "熬夜", "加班", "摆烂", "不想动", "好累", "摸鱼", "躺平");
    private static final List<String> SPEECHLESS = List.of(
            "无语", "服了", "啊这", "真的假的", "可能吗", "牛啊", "好家伙", "离谱", "哈?", "？");
    private static final List<String> HAPPY = List.of(
            "哈哈", "笑死", "开心", "高兴", "好耶", "太好了", "太棒", "厉害", "成功了", "成了",
            "谢谢", "喜欢");

    private final ObjectMapper mapper = new ObjectMapper();
    private List<Map<String, Object>> cache = new ArrayList<>();
    private long loadedAt = 0L;
    /** 上次发图是第几轮，隔两轮才发，不然像刷屏。 */
    private int lastTurn = -10;

    /** 返回要发的图片文件名；这轮不发就返回 null。 */
    public synchronized String pick(String userText, String replyText, int turn, boolean singTurn) {
        if (singTurn || userText == null || userText.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> items = load();
        if (items.isEmpty()) {
            return null;
        }
        // 先看对方这句话什么情绪，看不出来再看自己刚回的那段
        String emotion = detect(userText);
        if (emotion == null && replyText != null) {
            emotion = detect(replyText);
        }
        // 情绪对不上的时候乱发一张只会驴唇不对马嘴，干脆不发
        if (emotion == null) {
            return null;
        }
        double chance = 0.8;
        if (turn - lastTurn < 2 || ThreadLocalRandom.current().nextDouble() > chance) {
            return null;
        }
        List<Map<String, Object>> pool = new ArrayList<>();
        for (Map<String, Object> item : items) {
            if (emotion != null && emotion.equals(item.get("emotion"))) {
                pool.add(item);
            }
        }
        if (pool.isEmpty()) {
            pool = items;
        }
        String file = String.valueOf(pool.get(ThreadLocalRandom.current().nextInt(pool.size())).get("file"));
        lastTurn = turn;
        log.info("这一轮发表情：{}", file);
        return file;
    }

    /** 从这句话里判断情绪，判断不出来返回 null。 */
    private String detect(String text) {
        if (SAD.stream().anyMatch(text::contains)) {
            return "sad";
        }
        if (SHY.stream().anyMatch(text::contains)) {
            return "shy";
        }
        if (ANGRY.stream().anyMatch(text::contains)) {
            return "angry";
        }
        if (TIRED.stream().anyMatch(text::contains)) {
            return "tired";
        }
        if (SPEECHLESS.stream().anyMatch(text::contains)) {
            return "speechless";
        }
        if (HAPPY.stream().anyMatch(text::contains)) {
            return "happy";
        }
        return null;
    }

    /** 读 manifest；文件改过就重新读，方便随时加图。 */
    private List<Map<String, Object>> load() {
        try {
            if (!Files.isRegularFile(manifest)) {
                return List.of();
            }
            long stamp = Files.getLastModifiedTime(manifest).toMillis();
            if (stamp != loadedAt) {
                cache = mapper.readValue(Files.readAllBytes(manifest),
                        new TypeReference<List<Map<String, Object>>>() { });
                loadedAt = stamp;
                log.info("表情库加载 {} 张", cache.size());
            }
            return cache;
        } catch (IOException e) {
            log.warn("读表情库失败：{}", e.getMessage());
            return List.of();
        }
    }
}
