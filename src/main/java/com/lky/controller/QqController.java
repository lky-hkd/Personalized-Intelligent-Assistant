package com.lky.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.lky.service.OneBotService;
import com.lky.service.SongLibraryService;
import com.lky.service.TtsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.PreDestroy;
import javax.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * QQ 接入（NapCat + OneBot11）：收 HTTP 上报的事件，回私聊、群里被@时回话、偶尔自己插一句。
 * 事件先收下立刻返回 200，真正回话丢到线程池慢慢做，免得 NapCat 等超时重发。
 */
@RestController
@RequestMapping("/api/qq")
@CrossOrigin
public class QqController {

    private static final Logger log = LoggerFactory.getLogger(QqController.class);

    private final ChatController chatController;
    private final OneBotService oneBot;
    private final TtsService ttsService;
    private final SongLibraryService songLibrary;
    private final SongController songController;

    @Value("${qq.enabled:true}")
    private boolean enabled;

    /** 上报校验用的 token，留空就不校验；填了要带 Authorization: Bearer <token>。 */
    @Value("${qq.webhook-token:}")
    private String webhookToken;

    /** 群里没被@时主动接话的概率，0 就是只被@才说话。 */
    @Value("${qq.group.chat-probability:0.06}")
    private double chatProbability;

    /** 同一个群两次主动插话最少隔多少秒，免得它自己刷屏。 */
    @Value("${qq.group.chat-cooldown:180}")
    private long chatCooldown;

    /** 转歌要同步等几分钟，用缓存池，别让长任务把回话的线程全占住。 */
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "qq-reply");
        thread.setDaemon(true);
        return thread;
    });

    /** 群号 -> 上次主动插话的时间。 */
    private final Map<Long, Long> lastGroupChat = new ConcurrentHashMap<>();

    /** 已经处理过的事件，NapCat 超时重发时不再答一遍。 */
    private final Map<Long, Long> seen = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Long> eldest) {
            return size() > 200;
        }
    };

    /** 明确要语音才发语音条，默认只发文字。 */
    private static final List<String> VOICE_WORDS = List.of(
            "念一下", "念给我听", "说话给我听", "说句话给我听", "唱给我听", "唱来听");

    /** 点歌的几种说法，唱歌的回复是整段歌词，不能按三条截断。 */
    private static final List<String> SING_WORDS = List.of(
            "唱首歌", "唱一首", "唱个歌", "唱一句", "唱给我", "给我唱", "唱首", "来一首", "来首", "唱一段", "唱一下");

    public QqController(ChatController chatController, OneBotService oneBot, TtsService ttsService,
                        SongLibraryService songLibrary, SongController songController) {
        this.chatController = chatController;
        this.oneBot = oneBot;
        this.ttsService = ttsService;
        this.songLibrary = songLibrary;
        this.songController = songController;
    }

    @PreDestroy
    public void shutdown() {
        pool.shutdownNow();
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", enabled);
        data.put("online", enabled && oneBot.isOnline());
        data.put("chatProbability", chatProbability);
        data.put("chatCooldown", chatCooldown);
        data.put("queued", lastGroupChat.size());
        return data;
    }

    /** 协议端的上报地址填 http://127.0.0.1:8081/api/qq/event，只接本机。 */
    @PostMapping("/event")
    public ResponseEntity<Map<String, Object>> event(
            @RequestHeader(value = "Authorization", required = false) String auth,
            HttpServletRequest request,
            @RequestBody JsonNode body) {
        if (!enabled) {
            return ResponseEntity.ok(Map.of("status", "disabled"));
        }
        if (!isLocal(request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("status", "forbidden"));
        }
        if (!webhookToken.isBlank() && !("Bearer " + webhookToken).equals(auth)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("status", "forbidden"));
        }
        if (!"message".equals(body.path("post_type").asText())) {
            return ResponseEntity.ok(Map.of("status", "ignored"));
        }
        long selfId = body.path("self_id").asLong();
        long userId = body.path("user_id").asLong();
        if (selfId != 0 && userId == selfId) {
            return ResponseEntity.ok(Map.of("status", "self"));
        }
        long messageId = body.path("message_id").asLong();
        if (messageId != 0 && markSeen(messageId)) {
            return ResponseEntity.ok(Map.of("status", "dup"));
        }

        boolean group = "group".equals(body.path("message_type").asText());
        long groupId = body.path("group_id").asLong();
        String sender = senderName(body, group);
        String text = extractText(body.path("message"), selfId);
        boolean atMe = mentioned(body.path("message"), selfId);
        if (text.isBlank()) {
            return ResponseEntity.ok(Map.of("status", "empty"));
        }
        if (group && !atMe && !shouldJoin(groupId)) {
            return ResponseEntity.ok(Map.of("status", "quiet"));
        }

        pool.submit(() -> reply(group, groupId, userId, sender, text, atMe));
        return ResponseEntity.ok(Map.of("status", "ok"));
    }

    private void reply(boolean group, long groupId, long userId, String sender, String text, boolean atMe) {
        String session = group ? "qq-group-" + groupId : "qq-private-" + userId;
        String reply;
        try {
            reply = chatController.replyOnce(text, session, group ? sender : "");
        } catch (Exception e) {
            log.warn("生成 QQ 回复失败：{}", e.getMessage());
            return;
        }
        if (reply == null || reply.isBlank()) {
            return;
        }
        String plain = reply.replaceAll("[ \\t]+", " ").trim();
        boolean sing = isSing(text);
        try {
            if (sing) {
                boolean full = wantsFull(text);
                String name = songName(text);
                if (name != null) {
                    // 点了具体歌名：完整版发整首文件，默认发副歌语音条，曲库没有就同步转
                    if (full) {
                        java.nio.file.Path file = songLibrary.fullSong(text);
                        if (file != null && sendFullSong(group, groupId, userId, file, atMe)) {
                            return;
                        }
                    } else {
                        byte[] chorus = songLibrary.chorus(text);
                        if (chorus.length > 0 && sendRecord(group, groupId, userId, chorus, atMe)) {
                            return;
                        }
                    }
                    if (!convertAndSend(name, group, groupId, userId, atMe, full)) {
                        sendText(group, groupId, userId, "这个歌我还没练过 等学会了给你唱", atMe, false);
                    }
                    return;
                }
                // 只说“唱首歌”：从曲库随机挑，不再退回没旋律的念白
                if (full) {
                    java.nio.file.Path file = songLibrary.randomFullSong();
                    if (file != null && sendFullSong(group, groupId, userId, file, atMe)) {
                        return;
                    }
                } else {
                    byte[] chorus = songLibrary.randomChorus();
                    if (chorus.length > 0 && sendRecord(group, groupId, userId, chorus, atMe)) {
                        return;
                    }
                }
                sendText(group, groupId, userId, "想听哪首 报个歌名给我", atMe, false);
                return;
            }
            // 聊天里明确提到“语音”才走语音，其余发文字
            if (wantsVoice(text)) {
                if (sendVoice(group, groupId, userId, plain, atMe, false)) {
                    return;
                }
                // 语音没合成出来就退回文字，别让人等半天没反应
            }
            sendText(group, groupId, userId, plain, atMe, false);
        } catch (Exception e) {
            log.warn("发送 QQ 消息失败：{}", e.getMessage());
        }
    }

    /** 一段回话按行拆成几条发，像真人一句句说；闲聊最多三条，长的截掉。 */
    private void sendText(boolean group, long groupId, long userId, String text, boolean atMe, boolean sing) {
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\\n")) {
            String item = line.trim();
            if (!item.isEmpty()) {
                lines.add(item.length() > 45 ? item.substring(0, 45) + "…" : item);
            }
        }
        if (lines.isEmpty()) {
            lines.add(text);
        }
        // 歌词本来就长，闲聊才截到三条
        if (!sing && lines.size() > 3) {
            lines = new ArrayList<>(lines.subList(0, 3));
        }
        for (int i = 0; i < lines.size(); i++) {
            ArrayNode segments = oneBot.segments();
            if (group && atMe && i == 0) {
                segments.add(oneBot.at(userId));
                segments.add(oneBot.text(" " + lines.get(i)));
            } else {
                segments.add(oneBot.text(lines.get(i)));
            }
            if (group) {
                oneBot.sendGroup(groupId, segments);
            } else {
                oneBot.sendPrivate(userId, segments);
            }
            if (i < lines.size() - 1) {
                sleep(400);
            }
        }
    }

    private boolean sendVoice(boolean group, long groupId, long userId, String text, boolean atMe, boolean sing) {
        String content = sing ? text.trim() : text.replace("\n", " ").trim();
        if (content.isEmpty()) {
            return false;
        }
        // 唱歌按句合成再拼起来，带着音高起伏；说话整段合一条
        TtsService.Audio audio = sing ? ttsService.singSong(content) : ttsService.speakAudio(content, false);
        if (audio.data().length == 0) {
            return false;
        }
        ArrayNode segments = oneBot.segments();
        if (group && atMe) {
            segments.add(oneBot.at(userId));
        }
        segments.add(oneBot.record(audio.data()));
        return group ? oneBot.sendGroup(groupId, segments) : oneBot.sendPrivate(userId, segments);
    }

    /** 直接把现成的音频当语音条发出去。 */
    private boolean sendRecord(boolean group, long groupId, long userId, byte[] audio, boolean atMe) {
        ArrayNode segments = oneBot.segments();
        if (group && atMe) {
            segments.add(oneBot.at(userId));
        }
        segments.add(oneBot.record(audio));
        return group ? oneBot.sendGroup(groupId, segments) : oneBot.sendPrivate(userId, segments);
    }

    /** 从“唱首晴天”里把歌名抠出来，抠不出来返回 null，那就曲库随机挑。 */
    private String songName(String text) {
        String name = text == null ? "" : text;
        // “完整版”“整首”是要求不是歌名，先剥掉
        name = name.replace("完整版", " ").replace("完整", " ")
                .replace("整首", " ").replace("全首", " ");
        for (String trigger : SING_WORDS) {
            name = name.replace(trigger, " ");
        }
        name = name.replace("语音", " ")
                .replace("的歌", " ").replace("的唱", " ").replace("地唱", " ")
                .replaceAll("[，。！？、,.!?~～\\s\"“”《》]+", "")
                .trim();
        // “那唱首泡沫”的“那”不能算进歌名，不然搜不到音源
        name = name.replaceAll("^(那|再|接着|然后|还有|就)+", "");
        name = name.replaceAll("^唱+", "");
        // “李荣浩的李白”是歌手加歌名，只拿歌名去搜去转
        // 前面限定 2 到 4 个字，免得把“我的祖国”这种歌名也切开
        int de = name.lastIndexOf('的');
        if (de > 0 && de < name.length() - 1) {
            String artist = name.substring(0, de);
            if (artist.length() >= 2 && artist.length() <= 4) {
                name = name.substring(de + 1);
            }
        }
        if (name.length() > 20) {
            return null;
        }
        if (name.isEmpty() || name.equals("歌") || name.equals("首歌") || name.equals("一首歌")) {
            return null;
        }
        return name;
    }

    /**
     * 同步等转换结果：转好了把副歌发出去返回 true，转不出来或超时返回 false。
     * 同一首歌重复点会复用 SongController 里已经在跑的任务，不会重复转。
     */
    private boolean convertAndSend(String name, boolean group, long groupId, long userId, boolean atMe, boolean full) {
        try {
            Map<String, Object> job = songController.build(Map.of("name", name));
            String id = String.valueOf(job.get("id"));
            long deadline = System.currentTimeMillis() + 8 * 60 * 1000L;
            while (System.currentTimeMillis() < deadline) {
                String status = String.valueOf(job.get("status"));
                if ("done".equals(status)) {
                    songLibrary.refresh();
                    if (full) {
                        java.nio.file.Path file = songLibrary.fullSong(name);
                        return file != null && sendFullSong(group, groupId, userId, file, atMe);
                    }
                    byte[] chorus = songLibrary.chorus(name);
                    return chorus.length > 0 && sendRecord(group, groupId, userId, chorus, atMe);
                }
                if (!"running".equals(status)) {
                    log.info("《{}》没转成：{}", name, job.getOrDefault("reason", ""));
                    return false;
                }
                sleep(5000);
                try {
                    job = songController.job(id);
                } catch (Exception e) {
                    return false;
                }
            }
            log.info("《{}》转换超时", name);
            return false;
        } catch (Exception e) {
            log.warn("现点现转失败：{}", e.getMessage());
            return false;
        }
    }

    /** 提到“语音”两个字就算要语音条，发语音、发一条语音、语音条这些都兜住了。 */
    private boolean wantsVoice(String text) {
        return text.contains("语音") || VOICE_WORDS.stream().anyMatch(text::contains);
    }

    private boolean isSing(String text) {
        if (SING_WORDS.stream().anyMatch(text::contains)) {
            return true;
        }
        // “完整的唱戒不掉”这种也要算点歌，别当成闲聊回一段文字歌词
        return wantsFull(text) && text.contains("唱");
    }

    /** 要整首的说法：完整版、完整、整首、全首。 */
    private boolean wantsFull(String text) {
        return text.contains("完整") || text.contains("整首") || text.contains("全首");
    }

    /** 整首拆成 55 秒一条的语音连着发，实在切不出来才退回发文件。 */
    private boolean sendFullSong(boolean group, long groupId, long userId, java.nio.file.Path file, boolean atMe) {
        List<byte[]> clips = songLibrary.clipsOf(file);
        if (clips.isEmpty()) {
            return sendFile(group, groupId, userId, file);
        }
        boolean ok = false;
        for (int i = 0; i < clips.size(); i++) {
            ArrayNode segments = oneBot.segments();
            if (group && atMe && i == 0) {
                segments.add(oneBot.at(userId));
            }
            segments.add(oneBot.record(clips.get(i)));
            boolean sent = group ? oneBot.sendGroup(groupId, segments) : oneBot.sendPrivate(userId, segments);
            ok = ok || sent;
            if (i < clips.size() - 1) {
                sleep(500);
            }
        }
        return ok;
    }

    /** 整首超过语音条 60 秒上限时的兜底：当文件发。 */
    private boolean sendFile(boolean group, long groupId, long userId, java.nio.file.Path file) {
        return group ? oneBot.sendGroupFile(groupId, file) : oneBot.sendPrivateFile(userId, file);
    }

    /** 群里没人叫它，掷个骰子决定要不要自己接一句；插过话的群先进冷却。 */
    private boolean shouldJoin(long groupId) {
        if (chatProbability <= 0) {
            return false;
        }
        long now = System.currentTimeMillis();
        Long last = lastGroupChat.get(groupId);
        if (last != null && now - last < chatCooldown * 1000L) {
            return false;
        }
        if (Math.random() >= chatProbability) {
            return false;
        }
        lastGroupChat.put(groupId, now);
        return true;
    }

    private boolean markSeen(long messageId) {
        synchronized (seen) {
            if (seen.containsKey(messageId)) {
                return true;
            }
            seen.put(messageId, System.currentTimeMillis());
            return false;
        }
    }

    private String senderName(JsonNode body, boolean group) {
        JsonNode sender = body.path("sender");
        String name = group ? sender.path("card").asText("") : "";
        if (name.isBlank()) {
            name = sender.path("nickname").asText("");
        }
        if (name.isBlank()) {
            name = String.valueOf(body.path("user_id").asLong());
        }
        return name.trim();
    }

    private boolean mentioned(JsonNode message, long selfId) {
        if (!message.isArray()) {
            return false;
        }
        for (JsonNode segment : message) {
            if ("at".equals(segment.path("type").asText())
                    && String.valueOf(selfId).equals(segment.path("data").path("qq").asText())) {
                return true;
            }
        }
        return false;
    }

    /** 只取文字，@别人和表情图片这些都丢掉；全是图没有字就当没听见。 */
    private String extractText(JsonNode message, long selfId) {
        if (message.isTextual()) {
            return clean(message.asText());
        }
        if (!message.isArray()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode segment : message) {
            String type = segment.path("type").asText();
            if ("text".equals(type)) {
                sb.append(segment.path("data").path("text").asText(""));
            } else if ("at".equals(type)
                    && !String.valueOf(selfId).equals(segment.path("data").path("qq").asText())) {
                sb.append("@").append(segment.path("data").path("name").asText(""));
            }
        }
        return clean(sb.toString());
    }

    private String clean(String text) {
        return text.replace("\r", "").replaceAll("\n{2,}", "\n").trim();
    }

    /** 只认本机来的事件，协议端和后端都在同一台机器上。 */
    private boolean isLocal(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        return "127.0.0.1".equals(remote) || "::1".equals(remote) || "0:0:0:0:0:0:0:1".equals(remote);
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
