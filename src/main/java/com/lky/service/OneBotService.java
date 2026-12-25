package com.lky.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * OneBot11（NapCat）的发送端：把回复按私聊/群聊发出去，语音走 record 段。
 */
@Service
public class OneBotService {

    private static final Logger log = LoggerFactory.getLogger(OneBotService.class);

    @Value("${qq.napcat-url:http://127.0.0.1:3000}")
    private String napcatUrl;

    @Value("${qq.token:}")
    private String token;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** NapCat 的 HTTP API 起来没有，前端状态页会问。 */
    public boolean isOnline() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(napcatUrl + "/get_status"))
                    .timeout(Duration.ofSeconds(2))
                    .header("Authorization", auth())
                    .GET()
                    .build();
            return httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean sendPrivate(long userId, ArrayNode message) {
        ObjectNode params = objectMapper.createObjectNode();
        params.put("user_id", userId);
        params.set("message", message);
        return call("send_private_msg", params);
    }

    public boolean sendGroup(long groupId, ArrayNode message) {
        ObjectNode params = objectMapper.createObjectNode();
        params.put("group_id", groupId);
        params.set("message", message);
        return call("send_group_msg", params);
    }

    public ArrayNode segments() {
        return objectMapper.createArrayNode();
    }

    /** 发文件：完整版歌曲超过语音条 60 秒上限，只能当文件发过去。 */
    public boolean sendPrivateFile(long userId, java.nio.file.Path file) {
        ObjectNode params = objectMapper.createObjectNode();
        params.put("user_id", userId);
        params.put("file", file.toUri().toString());
        params.put("name", file.getFileName().toString());
        return call("upload_private_file", params);
    }

    public boolean sendGroupFile(long groupId, java.nio.file.Path file) {
        ObjectNode params = objectMapper.createObjectNode();
        params.put("group_id", groupId);
        params.put("file", file.toUri().toString());
        params.put("name", file.getFileName().toString());
        return call("upload_group_file", params);
    }

    public ObjectNode text(String content) {
        ObjectNode segment = objectMapper.createObjectNode();
        segment.put("type", "text");
        segment.putObject("data").put("text", content);
        return segment;
    }

    public ObjectNode at(long userId) {
        ObjectNode segment = objectMapper.createObjectNode();
        segment.put("type", "at");
        segment.putObject("data").put("qq", String.valueOf(userId));
        return segment;
    }

    /** 语音：把 wav 用 base64 传过去，NapCat 会自己转成语音条。 */
    public ObjectNode record(byte[] audio) {
        ObjectNode segment = objectMapper.createObjectNode();
        segment.put("type", "record");
        segment.putObject("data").put("file", "base64://" + java.util.Base64.getEncoder().encodeToString(audio));
        return segment;
    }

    private boolean call(String action, ObjectNode params) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(napcatUrl + "/" + action))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header("Authorization", auth())
                    .POST(HttpRequest.BodyPublishers.ofString(params.toString(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("NapCat {} 返回 {}", action, response.statusCode());
                return false;
            }
            JsonNode node = objectMapper.readTree(response.body());
            int retcode = node.path("retcode").asInt(-1);
            if (retcode != 0) {
                log.warn("NapCat {} 失败：{}", action, response.body());
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("调用 NapCat {} 失败：{}", action, e.getMessage());
            return false;
        }
    }

    private String auth() {
        return token == null || token.isBlank() ? "" : "Bearer " + token;
    }
}
