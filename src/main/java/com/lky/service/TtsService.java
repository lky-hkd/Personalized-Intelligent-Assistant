package com.lky.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 语音合成：全部交给本地 GPT-SoVITS（SakuraTTS），音色由参考音频决定。
 * 只保留一条链路，省得说话一个声、唱歌另一个声。
 */
@Service
public class TtsService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TtsService.class);

    /** SakuraTTS / GPT-SoVITS api_v2 的合成接口。 */
    @Value("${tts.http.url:http://127.0.0.1:9880/tts}")
    private String httpUrl;

    /** 参考音频和它的文本决定音色，换声音只改这两项。 */
    @Value("${tts.http.ref-audio:}")
    private String refAudio;

    @Value("${tts.http.prompt-text:}")
    private String promptText;

    @Value("${tts.http.prompt-lang:all_zh}")
    private String promptLang;

    @Value("${tts.http.text-lang:all_zh}")
    private String textLang;

    @Value("${tts.http.media-type:wav}")
    private String mediaType;

    /** 唱歌专用参考：填了就用它，说话那边不受影响；不填就和说话共用一套。 */
    @Value("${tts.http.sing-ref-audio:}")
    private String singRefAudio;

    @Value("${tts.http.sing-prompt-text:}")
    private String singPromptText;

    /** 常说的短句先合好，第一次说“嗯”“行吧”就不用等。 */
    private static final List<String> WARM_UP = List.of("嗯", "行吧", "哈哈", "是啊", "怎么了", "不知道");

    /** 同一句话反复出现，合成一次就够。 */
    private final Map<String, byte[]> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            return size() > 120;
        }
    };

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final ExecutorService startup = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "tts-warmup");
        thread.setDaemon(true);
        return thread;
    });

    @PostConstruct
    public void init() {
        startup.submit(this::warmUp);
    }

    @PreDestroy
    public void shutdown() {
        startup.shutdownNow();
    }

    /** 音频字节 + 它的 MIME。 */
    public record Audio(byte[] data, String contentType) {
    }

    public byte[] speak(String text) {
        return speakAudio(text, false).data();
    }

    /**
     * @param sing 唱歌时用唱歌那套参考音频（带唱腔），没配就退回说话那套
     */
    public Audio speakAudio(String text, boolean sing) {
        String type = "audio/" + mediaType;
        if (text == null || text.isBlank()) {
            return new Audio(new byte[0], type);
        }
        String content = text.trim();
        if (content.length() > 300) {
            content = content.substring(0, 300);
        }
        boolean useSingRef = sing && notBlank(singRefAudio) && notBlank(singPromptText);
        String ref = useSingRef ? singRefAudio : refAudio;
        String prompt = useSingRef ? singPromptText : promptText;
        String key = (useSingRef ? "sing|" : "talk|") + content;
        synchronized (cache) {
            byte[] hit = cache.get(key);
            if (hit != null) {
                return new Audio(hit, type);
            }
        }
        byte[] audio = synthesize(content, ref, prompt);
        if (audio.length > 0) {
            synchronized (cache) {
                cache.put(key, audio);
            }
        }
        return new Audio(audio, type);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /** 每句换个倍率，播出来音高和语速都跟着变，和网页版 playbackRate 一个意思。 */
    private static final double[] CHANT_RATES = {1.0, 1.045, 0.975, 1.06, 0.96, 1.02, 0.99};

    /**
     * 唱歌：按句单独合成，每句重采样出一点音高起伏，再拼成一整段 wav。
     * 一句一句合是网页版的做法，整段合出来是一条平平的念白，没有起伏。
     */
    public Audio singSong(String text) {
        String type = "audio/" + mediaType;
        if (text == null || text.isBlank()) {
            return new Audio(new byte[0], type);
        }
        List<String> lines = singLines(text);
        List<byte[]> parts = new ArrayList<>();
        AudioFormat format = null;
        for (int i = 0; i < lines.size(); i++) {
            byte[] wav = speakAudio(lines.get(i), true).data();
            if (wav.length == 0) {
                continue;
            }
            try (AudioInputStream in = AudioSystem.getAudioInputStream(new ByteArrayInputStream(wav))) {
                AudioFormat src = in.getFormat();
                if (format == null) {
                    format = src;
                }
                if (!sameFormat(format, src)) {
                    continue;
                }
                parts.add(resample16(in.readAllBytes(), src, CHANT_RATES[i % CHANT_RATES.length]));
                parts.add(silence(src, 160));
            } catch (Exception e) {
                log.debug("单句音频解析失败，跳过：{}", e.getMessage());
            }
        }
        if (format == null || parts.isEmpty()) {
            return speakAudio(text, true);
        }
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            pcm.writeBytes(part);
        }
        try {
            byte[] bytes = pcm.toByteArray();
            AudioInputStream joined = new AudioInputStream(new ByteArrayInputStream(bytes), format,
                    bytes.length / Math.max(1, format.getFrameSize()));
            ByteArrayOutputStream wav = new ByteArrayOutputStream();
            AudioSystem.write(joined, AudioFileFormat.Type.WAVE, wav);
            return new Audio(wav.toByteArray(), type);
        } catch (Exception e) {
            log.warn("拼接唱歌音频失败：{}", e.getMessage());
            return speakAudio(text, true);
        }
    }

    /** 按行拆句，一行太长再按标点切，免得单句超长被截断。 */
    private static List<String> singLines(String text) {
        List<String> lines = new ArrayList<>();
        for (String raw : text.split("\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.length() <= 40) {
                lines.add(line);
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (char c : line.toCharArray()) {
                sb.append(c);
                if ("，,。！？!?；;".indexOf(c) >= 0 && sb.length() >= 18) {
                    lines.add(sb.toString().trim());
                    sb.setLength(0);
                }
            }
            if (sb.length() > 0) {
                lines.add(sb.toString().trim());
            }
        }
        return lines;
    }

    private static boolean sameFormat(AudioFormat a, AudioFormat b) {
        return a.getSampleRate() == b.getSampleRate()
                && a.getChannels() == b.getChannels()
                && a.getSampleSizeInBits() == b.getSampleSizeInBits()
                && a.isBigEndian() == b.isBigEndian();
    }

    /** 线性插值重采样：倍率大于 1 就是唱得更快更高，倍率小于 1 就压低拉慢。 */
    private static byte[] resample16(byte[] pcm, AudioFormat format, double rate) {
        if (format.getSampleSizeInBits() != 16 || format.getChannels() != 1 || format.isBigEndian()
                || Math.abs(rate - 1.0) < 0.001) {
            return pcm;
        }
        int count = pcm.length / 2;
        if (count < 2) {
            return pcm;
        }
        short[] src = new short[count];
        for (int i = 0; i < count; i++) {
            src[i] = (short) ((pcm[2 * i] & 0xFF) | ((pcm[2 * i + 1] & 0xFF) << 8));
        }
        int outCount = Math.max(1, (int) (count / rate));
        byte[] out = new byte[outCount * 2];
        for (int i = 0; i < outCount; i++) {
            double pos = i * rate;
            int index = (int) pos;
            double frac = pos - index;
            int a = src[Math.min(index, count - 1)];
            int b = src[Math.min(index + 1, count - 1)];
            short value = (short) Math.round(a + (b - a) * frac);
            out[2 * i] = (byte) (value & 0xFF);
            out[2 * i + 1] = (byte) ((value >> 8) & 0xFF);
        }
        return out;
    }

    private static byte[] silence(AudioFormat format, int millis) {
        int frames = (int) (format.getSampleRate() * millis / 1000);
        return new byte[Math.max(0, frames * format.getFrameSize())];
    }

    private void warmUp() {
        for (String word : WARM_UP) {
            speak(word);
        }
        log.info("语音预热完成，缓存 {} 条", cache.size());
    }

    /** 把文字发给本地 GPT-SoVITS 合成，拿回音频字节。 */
    private byte[] synthesize(String content, String ref, String prompt) {
        if (httpUrl == null || httpUrl.isBlank()) {
            log.warn("没配 tts.http.url，语音合成不了");
            return new byte[0];
        }
        String payload = "{\"text\":" + json(content)
                + ",\"text_lang\":" + json(textLang)
                + ",\"ref_audio_path\":" + json(ref)
                + ",\"prompt_text\":" + json(prompt)
                + ",\"prompt_lang\":" + json(promptLang)
                + ",\"media_type\":" + json(mediaType) + "}";
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(httpUrl))
                    .header("Content-Type", "application/json")
                    // 首次合成要转换权重、唤醒模型，给足时间
                    .timeout(Duration.ofSeconds(120))
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            for (int attempt = 0; attempt < 3; attempt++) {
                HttpResponse<byte[]> response =
                        httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
                String type = response.headers().firstValue("Content-Type").orElse("");
                if (response.statusCode() == 200 && type.startsWith("audio")) {
                    return response.body();
                }
                // 409 表示模型正被另一个请求占着，等一下再来
                if (response.statusCode() == 409 && attempt < 2) {
                    sleep(500L * (attempt + 1));
                    continue;
                }
                log.warn("语音合成返回异常：status={} type={}", response.statusCode(), type);
                return new byte[0];
            }
            return new byte[0];
        } catch (Exception e) {
            log.warn("调用本地语音服务失败：{}", e.getMessage());
            return new byte[0];
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String json(String value) {
        return "\"" + jsonInner(value == null ? "" : value) + "\"";
    }

    /** 只做转义，不带外层引号。 */
    private String jsonInner(String value) {
        StringBuilder sb = new StringBuilder();
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
