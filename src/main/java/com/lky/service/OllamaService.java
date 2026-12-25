package com.lky.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * 调用本地 Ollama 的 /api/chat，按行解析流式返回（NDJSON）。
 */
@Service
public class OllamaService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(OllamaService.class);

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${ollama.base-url}")
    private String baseUrl;

    @Value("${ollama.model}")
    private String model;

    @Value("${ollama.temperature:0.8}")
    private double temperature;

    @Value("${ollama.num-ctx:4096}")
    private int numCtx;

    @Value("${ollama.repeat-penalty:1.15}")
    private double repeatPenalty;

    /** 按出现次数累计扣分：同一个词说得越多越不想说，专治一句话里绕圈。 */
    @Value("${ollama.frequency-penalty:0.5}")
    private double frequencyPenalty;

    /** 说过就扣一次分：压住不停重新铺一遍同一段话的退化。 */
    @Value("${ollama.presence-penalty:0.3}")
    private double presencePenalty;

    @Value("${ollama.num-predict:220}")
    private int numPredict;

    public String getModel() {
        return model;
    }

    /** 非流式单次调用，用于内部判断类任务。 */
    public String chatOnce(List<Map<String, String>> messages, int numPredict) {
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", model);
            body.put("stream", false);
            body.put("think", false);
            body.set("messages", objectMapper.valueToTree(messages));
            ObjectNode options = body.putObject("options");
            options.put("temperature", 0.0);
            options.put("num_predict", numPredict);

            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/chat"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(30))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return "";
            }
            JsonNode node = objectMapper.readTree(response.body());
            return node.path("message").path("content").asText("").trim();
        } catch (Exception e) {
            return "";
        }
    }

    /** 探测 Ollama 是否在线。 */
    public boolean isOnline() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/tags"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            return httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 流式对话：每收到一个增量就回调 onDelta，正常结束回调 onDone，失败回调 onError。
     */
    public void streamChat(List<Map<String, String>> messages,
                           Consumer<String> onDelta,
                           Runnable onDone,
                           Consumer<Throwable> onError) {
        streamChat(messages, 0, onDelta, onDone, onError);
    }

    /**
     * @param predict 本轮最多生成多少 token；<=0 用配置里的默认值。唱歌要吐十几行歌词，得放宽
     */
    public void streamChat(List<Map<String, String>> messages,
                           int predict,
                           Consumer<String> onDelta,
                           Runnable onDone,
                           Consumer<Throwable> onError) {
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", model);
            body.put("stream", true);
            // Qwen3 默认会先输出思考过程，聊天场景关掉以保证回复直接、口语
            body.put("think", false);
            body.set("messages", objectMapper.valueToTree(messages));
            ObjectNode options = body.putObject("options");
            options.put("temperature", temperature);
            options.put("num_ctx", numCtx);
            options.put("repeat_penalty", repeatPenalty);
            options.put("frequency_penalty", frequencyPenalty);
            options.put("presence_penalty", presencePenalty);
            // 默认 seed=0 会让同样的上下文产出逐字相同的回复，聊天里看着像卡带
            options.put("seed", ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE));
            // 惩罚窗口放大到 256 个 token，压掉跨句复读
            options.put("repeat_last_n", 256);
            options.put("num_predict", predict > 0 ? predict : numPredict);

            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/chat"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();

            HttpResponse<Stream<String>> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofLines());

            if (response.statusCode() != 200) {
                throw new IllegalStateException("Ollama 返回状态码 " + response.statusCode());
            }

            try (Stream<String> lines = response.body()) {
                lines.forEach(line -> {
                    if (line == null || line.isBlank()) {
                        return;
                    }
                    try {
                        JsonNode node = objectMapper.readTree(line);
                        if (node.path("done").asBoolean()) {
                            log.info("Ollama 本轮 prompt tokens={}", node.path("prompt_eval_count").asInt());
                        }
                        JsonNode content = node.path("message").path("content");
                        if (!content.isMissingNode() && !content.asText().isEmpty()) {
                            onDelta.accept(content.asText());
                        }
                    } catch (Exception ignored) {
                        // 单行解析失败不影响整体输出
                    }
                });
            }
            onDone.run();
        } catch (Exception e) {
            onError.accept(e);
        }
    }
}
