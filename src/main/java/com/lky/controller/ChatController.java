package com.lky.controller;

import com.lky.model.ChatRequest;
import com.lky.model.HistoryItem;
import com.lky.model.Profile;
import com.lky.service.ChatQueue;
import com.lky.service.OllamaService;
import com.lky.service.PersistService;
import com.lky.service.ProfileService;
import com.lky.service.PromptService;
import com.lky.service.StickerService;
import com.lky.service.TtsService;
import com.lky.service.ToolService;
import com.lky.service.WebSearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import javax.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api")
@CrossOrigin
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    private final OllamaService ollamaService;
    private final PromptService promptService;
    private final ProfileService profileService;
    private final WebSearchService webSearchService;
    private final TtsService ttsService;
    private final PersistService persistService;
    private final StickerService stickerService;
    private final ToolService toolService;
    /** 问答排队：同一个群里好几个人同时问，按先来后到一个个答。 */
    private final ChatQueue chatQueue;

    /** 聊天记录落盘，重启后接着聊。 */
    private final List<HistoryItem> history = Collections.synchronizedList(new ArrayList<>());
    private final ExecutorService executor = Executors.newCachedThreadPool();

    /** 长期记忆：从聊天里提炼出的用户信息，重启不丢。 */
    private final List<String> memories = Collections.synchronizedList(new ArrayList<>());

    /** 累计用户轮数，每几轮提炼一次记忆。 */
    private int userTurns = 0;

    @Value("${history.recent:14}")
    private int recentMessages;

    /** 自动提炼的记忆最多留几条，超了从最老的开始删。画像不占这个额度，永远留着。 */
    @Value("${memory.max:20}")
    private int maxMemories;

    /** 聊天记录最多留几条，超了从最老的删，免得文件越滚越大。 */
    @Value("${history.max:400}")
    private int maxHistory;

    /** 用于识别用户是否在重复同一句话。 */
    private String lastUserText = "";
    private int repeatCount = 1;

    /** 当前聊天使用的方言，用户提到方言后一直沿用，直到切换或说普通话。 */
    private String activeDialect = null;

    /** 上一次成功联网搜索用的查询词，用于接住“这件事后来怎样”这类追问。 */
    private String lastQuery = null;

    /** 上一次抽出来的事实，追问时可以继续用，避免模型自己编人名。 */
    private String lastFacts = "";

    /** 出现这些词时，即使重复输入也不吐槽，改用温和回应。 */
    private static final List<String> DISTRESS_WORDS = List.of(
            "自杀", "想不开", "不想活", "活着没意思", "难过", "崩溃", "抑郁", "哭", "难受", "心累", "好累");

    /** 这些词指的是聊天里的东西，不是外面的事实，别拿去联网搜。 */
    private static final List<String> CHAT_SCOPE_WORDS = List.of(
            "图", "表情", "刚才", "上一句", "上句", "你刚说", "这句", "聊天", "话题",
            "聊什么", "说什么", "干嘛", "在干嘛", "回复", "复读");

    /** 要求唱歌时，限制不要编歌词、不要舞台提示。只认明确的句子，“你会唱歌吗”这种不算。 */
    private static final List<String> SING_WORDS = List.of(
            "唱首歌", "唱一首", "唱个歌", "唱一句", "给我唱", "唱歌给我", "唱歌听", "来一段",
            "唱首", "来首", "帮我唱", "唱下", "随便唱", "唱吧", "唱一段", "唱一下",
            "听你唱", "唱来听");

    /** 提到睡不着时，提醒模型别把话聊死。 */
    private static final List<String> SLEEP_WORDS = List.of(
            "睡不着", "失眠", "熬夜", "睡不着觉");

    /** 出现这些词时先联网搜一下，弥补模型知识截止后的空白。 */
    private static final List<String> SEARCH_WORDS = List.of(
            "搜一下", "查一下", "搜索", "百度", "梗", "热搜", "新闻",
            "最新", "多少钱", "价格", "天气", "比分", "上映", "新番", "官宣", "发布会",
            "是什么", "是啥", "是谁", "为什么", "怎么样", "多少", "哪个", "哪里",
            "啥意思", "什么时候", "啥时候", "怎么回事", "怎么用", "怎么弄",
            "听说", "什么歌", "哪首歌", "火的歌", "短视频", "动画", "火吗");

    /** 这些话是在问伴侣自己，不该去搜。 */
    private static final List<String> NO_SEARCH_WORDS = List.of(
            "你是谁", "你叫什么", "你多大", "你几岁", "你在干嘛", "你叫什么名字",
            "你咋知道", "你怎么知道", "你咋晓得", "你还记得", "你咋记得");

    /** 短句追问，没有实体可搜。 */
    private static final List<String> VAGUE_WORDS = List.of(
            "什么意思", "啥意思", "你说什么", "真的吗", "然后呢", "怎么了", "是吗", "为啥", "？？");

    /** 追问细节的词：命中时沿用上一轮主题重搜，否则模型只能靠编。 */
    private static final List<String> ASK_DETAIL_WORDS = List.of(
            "名字", "叫什么", "年龄", "多大", "判", "结果", "后来", "过程", "经过", "细节",
            "为什么", "怎么回事", "谁干的", "抓", "凶手");

    /** 找歌：对方给一句（可能记错的）歌词或描述，想知道是哪首歌。 */
    private static final List<String> LYRIC_WORDS = List.of(
            "歌词", "歌名", "什么歌", "哪首歌", "哪首", "开头是", "里面有一句", "有一句",
            "副歌", "里面唱", "这首歌", "那首歌", "谁唱的", "歌里唱");

    public ChatController(OllamaService ollamaService,
                          PromptService promptService,
                          ProfileService profileService,
                          WebSearchService webSearchService,
                          TtsService ttsService,
                          PersistService persistService,
                          StickerService stickerService,
                          ToolService toolService,
                          ChatQueue chatQueue) {
        this.ollamaService = ollamaService;
        this.promptService = promptService;
        this.profileService = profileService;
        this.webSearchService = webSearchService;
        this.ttsService = ttsService;
        this.persistService = persistService;
        this.stickerService = stickerService;
        this.toolService = toolService;
        this.chatQueue = chatQueue;
    }

    /** 启动时把上次的聊天记录和长期记忆读回来。 */
    @PostConstruct
    public void restore() {
        List<HistoryItem> saved = persistService.loadHistory();
        history.addAll(saved);
        trimHistory();
        synchronized (memories) {
            memories.addAll(persistService.loadMemories());
            // 老文件里可能存过头了，启动时先按阈值削一遍
            int over = memories.size() - maxMemories;
            if (over > 0) {
                memories.subList(0, over).clear();
                persistService.saveMemories(memories);
            }
        }
        log.info("恢复历史 {} 条，长期记忆 {} 条", history.size(), memories.size());
    }

    /** 每次写入后统一裁一次，超出上限的从最老的删。 */
    private void trimHistory() {
        synchronized (history) {
            while (history.size() > maxHistory) {
                history.remove(0);
            }
        }
    }

    @GetMapping("/state")
    public Map<String, Object> state() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", ollamaService.getModel());
        data.put("online", ollamaService.isOnline());
        data.put("profile", profileService.get());
        data.put("messageCount", history.size());
        data.put("memoryCount", memories.size());
        return data;
    }

    @GetMapping("/memory")
    public Map<String, Object> memory() {
        synchronized (memories) {
            return Map.of("memories", new ArrayList<>(memories));
        }
    }

    /** 只清长期记忆，聊天记录保留。 */
    @DeleteMapping("/memory")
    public Map<String, Object> clearMemory(@RequestParam(required = false) String keyword) {
        synchronized (memories) {
            if (keyword == null || keyword.isBlank()) {
                memories.clear();
            } else {
                memories.removeIf(item -> item.contains(keyword));
            }
            persistService.saveMemories(memories);
        }
        return Map.of("ok", true, "memories", new ArrayList<>(memories));
    }

    @GetMapping("/history")
    public Map<String, Object> history() {
        synchronized (history) {
            return Map.of("messages", new ArrayList<>(history));
        }
    }

    @DeleteMapping("/history")
    public Map<String, Object> clearHistory() {
        history.clear();
        persistService.saveHistory(history);
        synchronized (this) {
            lastUserText = "";
            repeatCount = 1;
            activeDialect = null;
            lastQuery = null;
            lastFacts = "";
        }
        return Map.of("ok", true);
    }

    @PutMapping("/profile")
    public Map<String, Object> saveProfile(@RequestBody Profile profile) {
        return Map.of("profile", profileService.save(profile));
    }

    /** 朗读：走本地 GPT-SoVITS 时是 wav，走 Edge 时是 mp3。 */
    @PostMapping("/tts")
    public ResponseEntity<byte[]> tts(@RequestBody Map<String, String> body) {
        String text = body.getOrDefault("text", "").trim();
        if (text.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文本不能为空");
        }
        boolean sing = "true".equalsIgnoreCase(body.getOrDefault("sing", "false"));
        TtsService.Audio audio = ttsService.speakAudio(text, sing);
        if (audio.data().length == 0) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "语音合成失败");
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(audio.contentType()))
                .header("Cache-Control", "no-store")
                .body(audio.data());
    }

    /** 前端记一笔刚做过的事（比如唱了一段），下一轮模型才知道刚才发生过什么。 */
    @PostMapping("/event")
    public Map<String, Object> event(@RequestBody Map<String, String> body) {
        String text = body.getOrDefault("text", "").trim();
        if (!text.isEmpty()) {
            history.add(new HistoryItem("assistant", text, System.currentTimeMillis()));
            trimHistory();
            persistService.saveHistory(history);
        }
        return Map.of("ok", true);
    }

    /** 流式对话：SSE 推送 delta / done / error 三类事件。 */
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@RequestBody ChatRequest request) {
        String text = request.message() == null ? "" : request.message().trim();
        if (text.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "消息不能为空");
        }

        // 私聊一个队，每个群各自一个队；sender 为空就是用户本人
        final String session = request.sessionId() == null || request.sessionId().isBlank()
                ? "default"
                : request.sessionId().trim();
        final String sender = request.sender() == null ? "" : request.sender().trim();
        SseEmitter emitter = new SseEmitter(0L);
        int ahead = chatQueue.submit(session, () -> answer(text, sender, sseSink(emitter)));
        if (ahead > 0) {
            // 前面还有人问，先告诉他排第几，别让人干等
            send(emitter, Map.of("type", "queued", "position", ahead));
        }
        return emitter;
    }

    /**
     * 给 QQ 这类外部接入用：整段拿回复，不走 SSE。
     * session 决定排队，sender 是群里说话的人。
     */
    public String replyOnce(String text, String session, String sender) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String key = (session == null || session.isBlank()) ? "qq" : session.trim();
        String who = sender == null ? "" : sender.trim();
        final String msg = text.trim();
        TextSink sink = new TextSink();
        chatQueue.submit(key, () -> answer(msg, who, sink));
        sink.await(180);
        String raw = sink.text();
        if (raw.isEmpty()) {
            return "";
        }
        // QQ 那边不走前端，这里补一遍同样的清理：去括号旁白、去装饰表情，只留人脸
        return collapseRepeats(stripCaptions(raw), sink.sing());
    }

    /** 排到队了才开始干活：这会儿才拼提示词，能看到前面几轮已经答完的内容。 */
    private void answer(String text, String sender, ReplySink sink) {
        history.add(new HistoryItem("user", text, System.currentTimeMillis()));
        trimHistory();
        persistService.saveHistory(history);

        // 这句话是在让我记事就当场记下，不用绕模型，回得快也不会记错时间
        String toolReply = toolService.tryHandle(text);
        if (toolReply != null) {
            history.add(new HistoryItem("assistant", toolReply, System.currentTimeMillis()));
            trimHistory();
            persistService.saveHistory(history);
            sink.meta(false);
            sink.delta(toolReply);
            sink.done("");
            sink.complete();
            return;
        }
        int turn;
        synchronized (this) {
            turn = ++userTurns;
        }

        String normalized = normalize(text);
        synchronized (this) {
            if (!normalized.isEmpty() && normalized.equals(lastUserText)) {
                repeatCount++;
            } else {
                repeatCount = 1;
            }
            lastUserText = normalized;
        }

        List<String> hints = new ArrayList<>();
        hints.add("回复拆成 1~3 条微信式短消息：每条单独一行，每条不超过 25 字，不要编号、不要空行；"
        + "能一句说完就只发一条。别用句号收尾，也别写“；”“：”。别安慰、别给建议、别主动换话题。");
        hints.add("聊天里出现的图片都是你发的表情包，对方不会发图；"
        + "对方说“你这图”就按表情包接一句，不许说“你发的图”“你发的那张图”。");
        if (!sender.isEmpty()) {
            hints.add("这是群聊，说话的人叫" + sender + "。只回他一个人，别接别人的话，也别在回复里带他的昵称。");
        }
        // 只发问号、单字语气词的时候，别当成复读，也别追问他在问什么
        String bare = normalize(text);
        boolean filler = bare.length() <= 2;
        if (filler) {
            String before = lastAssistantText();
            hints.add("对方这句只是简短应声（“" + text + "”），没提新内容。"
            + (before.isBlank() ? "" : "只能接着你上一句「" + before + "」这件事往下说一句，")
            + "不许提别的话题、不许提以前聊过的别的场景，也不许主动结束对话；用一句很短的话接住。");
        }
        // 8B 很容易把上一句原样再吐一遍，每轮都点名让它避开
        String said = filler ? "" : recentAssistantTexts(5);
        if (!said.isEmpty()) {
            hints.add("你最近已经说过这些话：" + said + "。这轮不能再说其中任何一句，也别换个字重说一遍，"
            + "要有新的内容或新的角度；也别只回“哈？”“嗯…”这种敷衍。");
        }
        if (text.contains("正常说") || text.contains("正常点") || text.contains("别台湾腔") || text.contains("别机车")) {
            activeDialect = null;
        } else if (text.contains("普通话") && !"台湾腔".equals(activeDialect)) {
            // 台湾腔本来就是普通话，说“普通话”不用退出，只有别的方言才需要切回来
            activeDialect = null;
        } else {
            String dialect = detectDialect(text);
            if (dialect != null) {
                activeDialect = dialect;
            }
        }
        if ("台湾腔".equals(activeDialect)) {
            // 音调交给台湾女声，文字只负责“机车”那股劲儿，免得模型写繁体、注音、～这些
            hints.add(1, "只用普通话，简体字；不写繁体、注音（ㄚㄛ）、拼音、英文，不用“～”，也别说“台语/闽南语”。"
            + "语气像台湾女生，但要机车：爱吐槽、不耐烦、少哄人，"
            + "可以用“欸”“超…的”“最好是”“啊不然咧”“你很机车欸”。直接接话，别解释自己在干嘛。");
        } else if (activeDialect != null) {
            hints.add("从现在起用" + activeDialect + "的口语回复，带方言词和腔调"
            + dialectExamples(activeDialect) + "，别切回普通话。");
        }
        final boolean singTurn = SING_WORDS.stream().anyMatch(text::contains);
        if (SLEEP_WORDS.stream().anyMatch(text::contains)) {
            hints.add("对方现在睡不着：接着往下聊，别主动结束对话，别说“那咱也不聊了”“快睡吧”“早点睡”，也别用“又”假设以前发生过。");
        }
        if (repeatCount >= 2 && !filler) {
            String lastReply = lastAssistantText();
            String avoidRepeat = lastReply.isBlank()
            ? ""
            : "你上次回的是“" + lastReply + "”，这次别重复这句话。";
            if (recentDistress()) {
                hints.add("用户最近在说自己难受、状态不好，这次又重复了“" + text + "”。"
                + "别调侃、别损人、别劝睡，用一两句短话顺着就行。");
            } else if (repeatCount == 2) {
                hints.add("用户刚重复了上一句“" + text + "”。别客气，直接吐槽一句，这次要把话说得跟上一轮不一样，"
                + "别再问问题，也别提议换话题。" + avoidRepeat);
            } else {
                hints.add("用户已经连续第 " + repeatCount + " 次说同一句“" + text + "”，明显在烦你。"
                + "用一句短话怼回去，别哄、别问、别提议换话题，而且必须换一种说法，不许和上一轮重样。" + avoidRepeat);
            }
        }

        List<String> webResults;
        boolean lyricMode = false;
        if (isHotQuery(text)) {
            webResults = webSearchService.hotList();
        } else if (isLyricQuery(text)) {
            lyricMode = true;
            String query = lyricQuery(text);
            WebSearchService.Lyric lyric = webSearchService.findSongByLyric(query);
            if (lyric != null) {
                lastQuery = query;
                List<String> doc = new ArrayList<>();
                doc.add("《" + lyric.song() + "》" + (lyric.artist().isBlank() ? "" : " " + lyric.artist()));
                if (!lyric.lines().isEmpty()) {
                    doc.add("歌词：" + String.join(" / ", lyric.lines()));
                }
                webResults = doc;
                hints.add("对方在找歌。");
                if (lyric.lines().isEmpty()) {
                    hints.add("就说歌名是《" + lyric.song() + "》"
                    + (lyric.artist().isBlank() ? "" : "，歌手 " + lyric.artist())
                    + "。歌词没查到，只提对方那一句，别自己补词。");
                } else {
                    hints.add("先说歌名《" + lyric.song() + "》"
                    + (lyric.artist().isBlank() ? "" : "，是" + lyric.artist() + "唱的")
                    + "，再把下面这几句原词念出来，一字不许改、不许加、不许念整首："
                    + String.join(" / ", lyric.lines()));
                }
            } else {
                // 网易云也没查到，退回普通搜索，让模型自己看着办
                webResults = webSearchService.searchWithContent(query + " 歌词", 5);
                hints.add("没查到对得上的歌就直说想不起来，别硬套歌名，别编歌词。");
            }
        } else if (needSearch(text)) {
            String query = searchQuery(text);
            // “这事后来怎么样了”这种追问，补上上一轮的主题再搜；但新问题自己带了主题就别重复塞
            String subject = lastQuery == null ? "" : lastQuery.replaceAll(" (最新消息|新闻)$", "");
            if (!subject.isEmpty() && isFollowUp(text) && !query.contains(subject)) {
                if (ASK_DETAIL_WORDS.stream().anyMatch(query::contains) || query.length() > 8) {
                    // “他叫什么名字”“讲一下具体过程”单独搜会跑偏，直接沿用上一轮的查询
                    query = lastQuery;
                } else {
                    query = subject + " " + query;
                }
            }
            webResults = webSearchService.searchWithContent(query, 5);
            if (!webResults.isEmpty()) {
                lastQuery = query;
            }
        } else {
            webResults = List.of();
        }
        if (!webResults.isEmpty() && !lyricMode) {
            // 先从资料里抽事实，再让伴侣转述：8B 直接边演边说容易编细节
            String docs = String.join("\n---\n", webResults);
            if (docs.length() > 2500) {
                docs = docs.substring(0, 2500);
            }
            String facts = ollamaService.chatOnce(List.of(
            Map.of("role", "system", "content",
            "你是资料抽取器。只依据给出的网页搜索结果回答用户的问题："
            + "只要标题或正文里有相关的人和事，就归纳成一句结论，不超过 60 个字。"
            + "完全不相关才输出“无”。不推测、不补充背景、不出现“资料”两个字。"),
            Map.of("role", "user", "content", "问题：" + text + "\n搜索结果：\n" + docs)), 160);
            String f = facts == null ? "" : facts.trim();
            boolean hasFacts = f.length() > 2 && !f.equals("无")
            && !f.contains("没有提到") && !f.contains("没有相关") && !f.contains("未提及");
            if (hasFacts) {
                lastFacts = f;
                hints.add("【事实】" + f + "。只能照着这些事实说，不许改身份、人数、方式和结论，"
                + "也不许补充事实之外的细节；人名、地名、数字照抄，不许另起一个名字；"
                + "对方说的和事实不一样，就照事实说。");
            } else {
                // 抽不出结论时，至少把最相关的标题给模型，别一句“没查到”打发
                StringBuilder titles = new StringBuilder();
                for (String doc : webResults.subList(0, Math.min(3, webResults.size()))) {
                    String title = doc.split("[：\\n]")[0].trim();
                    if (!title.isEmpty()) {
                        titles.append("「").append(title).append("」");
                    }
                }
                if (titles.length() > 0) {
                    hints.add("【相关标题】" + titles + "。有能对上的就照着说，别回“没查到”。");
                }
            }
            hints.add("这轮搜到了东西（含网页正文/热榜）：里面写了的就直接说出来，别再说“不确定”；"
            + "出现相关词句就可以据此回答，不必逐字确认；确实没有的才说不知道，不许猜。");
        } else if (lyricMode && webResults.isEmpty()) {
            // 找歌没搜到：直说想不起来，别把别的歌套上去
            hints.add("没搜到对得上的歌：直接说想不起来是哪首，别硬套一首歌名，也别编歌词。");
        } else if (!lastFacts.isEmpty() && isFollowUp(text)) {
            // 追问没再搜，把上一轮的事实接着用，别让人名从头编
            hints.add("【上一轮查到的事实】" + lastFacts + "。接着这个说，人名、数字照抄，不许换一个。");
        }

        List<Map<String, String>> messages = new ArrayList<>();
        String hintText = String.join("\n", hints);
        List<String> memorySnapshot;
        synchronized (memories) {
            int from = Math.max(0, memories.size() - maxMemories);
            memorySnapshot = new ArrayList<>(memories.subList(from, memories.size()));
        }
        String systemPrompt;
        if (singTurn) {
            // 唱歌只给最短的指令，长规矩会把“唱”稀释成“你点哪首”
            systemPrompt = promptService.buildSinging(profileService.get(), wantsFullSong(text));
        } else if (webResults.isEmpty()) {
            systemPrompt = promptService.build(profileService.get(), hintText, memorySnapshot);
        } else {
            systemPrompt = promptService.buildWithDocs(profileService.get(), webResults, hintText, memorySnapshot);
        }
        messages.add(Map.of("role", "system", "content", systemPrompt));
        synchronized (history) {
            // 对方只回两个字的时候，历史给多了模型容易捡起旧话题乱接，砍到最近 6 条
            int limit = filler ? Math.min(recentMessages, 6) : recentMessages;
            int from = Math.max(0, history.size() - limit);
            for (HistoryItem item : history.subList(from, history.size())) {
                messages.add(Map.of("role", item.role(), "content", item.content()));
            }
        }

        StringBuilder reply = new StringBuilder();
        sink.meta(singTurn);
        try {
            ollamaService.streamChat(
            messages,
            // 唱歌要吐十来行歌词，给足 token，不然唱到一半被截断
            singTurn ? 420 : 0,
            delta -> {
                reply.append(delta);
                sink.delta(delta);
            },
            () -> {
                String content = collapseRepeats(stripCaptions(reply.toString().trim()), singTurn);
                if (content.isEmpty()) {
                    sink.error("模型没有返回内容");
                } else {
                    history.add(new HistoryItem("assistant", content, System.currentTimeMillis()));
                    trimHistory();
                    persistService.saveHistory(history);
                    // 听完这轮再挑图：把对方的话和自己的回复合起来判断情绪，图才贴得上
                    String sticker = stickerService.pick(text, content, turn, singTurn);
                    sink.done(sticker == null ? "" : sticker);
                    extractMemoryIfNeeded();
                }
                sink.complete();
            },
            error -> {
                sink.error(String.valueOf(error.getMessage()));
                sink.complete();
            });
        } catch (Exception e) {
            sink.error(String.valueOf(e.getMessage()));
            sink.complete();
        }
    }

    /**
     * 每 3 轮提炼一次长期记忆：只留称呼、偏好、忌讳、生活情况这类能长期用的信息，
     * 寒暄和情绪不记。放在回复结束之后跑，不挡用户看消息。
     */
    private void extractMemoryIfNeeded() {
        int turns;
        synchronized (this) {
            turns = userTurns;
        }
        if (turns == 0 || turns % 3 != 0) {
            return;
        }
        List<HistoryItem> recent = new ArrayList<>();
        synchronized (history) {
            int from = Math.max(0, history.size() - 6);
            recent.addAll(history.subList(from, history.size()));
        }
        StringBuilder transcript = new StringBuilder();
        for (HistoryItem item : recent) {
            transcript.append("user".equals(item.role()) ? "用户：" : "伴侣：")
                    .append(item.content()).append('\n');
        }
        String existing;
        synchronized (memories) {
            existing = String.join("；", memories);
        }
        executor.submit(() -> {
            String out = ollamaService.chatOnce(List.of(
                    Map.of("role", "system", "content",
                            "你是记忆提炼器。只记录用户亲口说出来的具体信息：名字、住哪、做什么工作、"
                                    + "宠物和家人的名字、口味喜好、作息习惯、明确说讨厌的东西、约好的事。"
                                    + "每条不超过 20 字，一行一条，用“用户”开头。"
                                    + "凡是用户没说过的，一律不写；不要写“未提及”“不详”“未知”这类占位；"
                                    + "不要写关于你自己（伴侣）的事；寒暄、情绪、玩笑、一次性的提问都不要。"
                                    + "已经有的一样别重复。没有新信息就只输出：无"),
                    Map.of("role", "user", "content",
                            "已有记忆：" + (existing.isEmpty() ? "（空）" : existing)
                                    + "\n最近对话：\n" + transcript)), 200);
            if (out == null || out.isBlank()) {
                return;
            }
            List<String> fresh = new ArrayList<>();
            for (String line : out.split("\n")) {
                String item = line.replaceAll("^[-\\d.、\\s]+", "").trim();
                if (item.length() < 4 || item.equals("无") || item.contains("没有新信息")
                        || item.contains("未提及") || item.contains("不详") || item.contains("未知")
                        || item.contains("没有提到") || item.contains("未说明")) {
                    continue;
                }
                synchronized (memories) {
                    boolean dup = memories.stream().anyMatch(old -> old.equals(item)
                            || old.contains(item) || item.contains(old));
                    if (!dup) {
                        memories.add(item);
                        fresh.add(item);
                    }
                }
            }
            if (fresh.isEmpty()) {
                return;
            }
            synchronized (memories) {
                while (memories.size() > maxMemories) {
                    memories.remove(0);
                }
                persistService.saveMemories(memories);
            }
            log.info("新增长期记忆 {} 条：{}", fresh.size(), fresh);
        });
    }

    private void send(SseEmitter emitter, Map<String, Object> payload) {
        try {
            emitter.send(SseEmitter.event().data(payload, MediaType.APPLICATION_JSON));
        } catch (Exception ignored) {
            // 客户端断开后继续发送会失败，忽略即可
        }
    }

    /** 最近几条自己说过的话，拼成一句，让模型这轮换个说法。 */
    private String recentAssistantTexts(int count) {
        List<String> lines = new ArrayList<>();
        synchronized (history) {
            for (int i = history.size() - 1; i >= 0 && lines.size() < count; i--) {
                HistoryItem item = history.get(i);
                if (!"assistant".equals(item.role())) {
                    continue;
                }
                String content = item.content() == null ? "" : item.content().replace("\n", " ").trim();
                if (content.isEmpty() || content.startsWith("（")) {
                    continue;
                }
                lines.add(content.length() > 18 ? content.substring(0, 18) + "…" : content);
            }
        }
        Collections.reverse(lines);
        return String.join(" / ", lines);
    }

    /** 点歌时说没说“要整首/唱完整”。没说就只唱副歌。 */
    private boolean wantsFullSong(String text) {
        for (String marker : new String[]{"完整", "整首", "全曲", "全首", "唱完", "从头", "全部"}) {
            if (text.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /** 模型爱自己编“（配图：xx.jpg）”，历史里也清掉，不然它会照着学。 */
    private static final Pattern CAPTION = Pattern.compile("[（(]\\s*(?:配图|[图圖])\\s*[：:][^）)]*[）)]");

    private String stripCaptions(String text) {
        if (text == null) {
            return "";
        }
        String out = CAPTION.matcher(text).replaceAll("");
        // 提示词里禁了括号旁白、波浪号和英文解释，8B 照样会写，这里直接抹掉
        out = STAGE_DIRECTION.matcher(out).replaceAll("");
        out = out.replaceAll("[（）()]", "").replace("～", "").replace("~", "");
        out = filterEmoji(out);
        out = out.replaceAll("[ \\t]{2,}", " ")
                .replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{3,}", "\n\n");
        return out.trim();
    }

    /** 括号旁白：（歪着头想了想）（哼）这类。 */
    private static final Pattern STAGE_DIRECTION = Pattern.compile("[（(][^（）()]{1,20}[）)]");

    /**
     * 只留人脸表情（😅😴🤔这种），咖啡杯、星星、火箭、手势这类一律删掉。
     * 8B 爱一个词配一串图，看着像刷屏。
     */
    private String filterEmoji(String text) {
        StringBuilder sb = new StringBuilder();
        text.codePoints().forEach(cp -> {
            if (isFaceEmoji(cp)) {
                sb.appendCodePoint(cp);
            } else if (!isOtherEmoji(cp)) {
                sb.appendCodePoint(cp);
            }
        });
        return sb.toString().replaceAll(" {2,}", " ").replaceAll("[ \\t]+\\n", "\n");
    }

    private static boolean isFaceEmoji(int cp) {
        return (cp >= 0x1F600 && cp <= 0x1F64F)
                || (cp >= 0x1F910 && cp <= 0x1F92F)
                || cp == 0x263A || cp == 0x2639 || cp == 0x263B;
    }

    /** 装饰类表情：图形、交通、符号、旗帜、手势、变体选择符。 */
    private static boolean isOtherEmoji(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1F2FF)
                || (cp >= 0x1F300 && cp <= 0x1F5FF)
                || (cp >= 0x1F650 && cp <= 0x1F6FF)
                || (cp >= 0x1F900 && cp <= 0x1F9FF)
                || (cp >= 0x1FA00 && cp <= 0x1FAFF)
                || (cp >= 0x2600 && cp <= 0x27BF)
                || (cp >= 0x2B00 && cp <= 0x2BFF)
                || cp == 0xFE0F || cp == 0x200D || cp == 0x20E3;
    }

    /** 整段原地重来：同一块连着说了三遍以上。 */
    private static final Pattern BLOCK_REPEAT = Pattern.compile("(.{4,60}?)\\1{2,}");

    /**
     * 解码偶尔会陷进复读：要么整段原地重来，要么一句话越叠越长地重来。
     * 前者用正则压回一遍，后者找出短时间里重复三遍的六个字，从第一次说完的地方截断。
     */
    private String collapseRepeats(String text, boolean sing) {
        String out = BLOCK_REPEAT.matcher(text).replaceAll("$1");
        out = BLOCK_REPEAT.matcher(out).replaceAll("$1");
        // 唱歌是照着歌词唱，副歌本来就会重复，不能截
        if (!sing) {
            for (int i = 0; i + 6 <= out.length(); i++) {
                String gram = out.substring(i, i + 6);
                int second = out.indexOf(gram, i + 1);
                if (second < 0) {
                    continue;
                }
                int third = out.indexOf(gram, second + 1);
                // 三遍挤在九十来个字里，就是卡住了，不是正常修辞
                if (third < 0 || third + 6 - i > 90) {
                    continue;
                }
                out = out.substring(0, i + 6);
                break;
            }
            // 再兜一道：真要失控也别把一屏复读发出去
            if (out.length() > 240) {
                int cut = Math.max(Math.max(out.lastIndexOf('。', 240), out.lastIndexOf('！', 240)),
                        out.lastIndexOf('？', 240));
                out = cut > 30 ? out.substring(0, cut + 1) : out.substring(0, 240);
            }
        }
        return out.trim();
    }

    /** 去掉空白和标点，用于判断是否重复提问。 */
    private String normalize(String text) {
        return text == null ? "" : text.replaceAll("[\\s\\p{P}\\p{S}]", "");
    }

    private boolean needSearch(String text) {
        if (NO_SEARCH_WORDS.stream().anyMatch(text::contains)) {
            return false;
        }
        // 追问同一个事的细节（叫什么、多大、后来判了没），沿用上一轮主题再搜一次
        if (lastQuery != null && isFollowUp(text) && ASK_DETAIL_WORDS.stream().anyMatch(text::contains)) {
            return true;
        }
        // 短句追问（什么意思、真的吗、然后呢）没有可搜的实体，别浪费一次搜索
        if (text.length() <= 10 && VAGUE_WORDS.stream().anyMatch(text::contains)) {
            return false;
        }
        // “你是谁/你是什么/你多大”这类是在问伴侣自己，别去搜
        if (text.startsWith("你") && (text.contains("谁") || text.contains("什么")
                || text.contains("啥") || text.contains("多大") || text.contains("几岁"))) {
            return false;
        }
        if (SEARCH_WORDS.stream().anyMatch(text::contains)) {
            return true;
        }
        // 问的是聊天本身（你说的、我发的图、刚才那句），没有能搜的实体
        boolean aboutChat = (text.contains("你") || text.contains("我") || text.contains("咱"))
                && CHAT_SCOPE_WORDS.stream().anyMatch(text::contains);
        if (aboutChat) {
            return false;
        }
        // 没有命中关键词时，只对疑问句做一次轻量判断，避免闲聊也去搜
        if (!isQuestion(text) || normalize(text).length() <= 8) {
            return false;
        }
        String verdict = ollamaService.chatOnce(List.of(
                Map.of("role", "system", "content",
                        "判断用户这句话是否必须联网查资料才能答准。"
                                + "涉及新闻、人物、作品、产品、价格、赛事、日期、热点、冷门事实就回答“需要”；"
                                + "闲聊、情绪、问候、让伴侣扮演或吐槽就回答“不需要”；"
                                + "如果问的是聊天里出现过的东西（对方发的图、你刚说的话、刚才的话题），"
                                + "也算“不需要”。只输出两个词之一。"),
                Map.of("role", "user", "content", text)), 6);
        return verdict.contains("需要");
    }

    private boolean isQuestion(String text) {
        return text.contains("吗") || text.contains("？") || text.contains("?")
                || text.contains("什么") || text.contains("谁") || text.contains("怎么")
                || text.contains("为什么") || text.contains("多少") || text.contains("哪")
                || text.contains("是不是") || text.contains("有没有");
    }

    /** 追问上一轮的事：带“这事/过程/后来”之类的指代，且本身信息量很少。 */
    private boolean isFollowUp(String text) {
        if (text.length() > 24) {
            return false;
        }
        String[] markers = {"这事", "这件事", "这个事", "过程", "后续", "后来", "经过",
                "具体", "真的吗", "怎么可能", "原因", "结果", "进展", "他", "她", "这新闻", "多少"};
        for (String marker : markers) {
            if (text.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 找歌：说了歌词/歌名/开头是，或者整句都包在引号里（“就这样被你征服”）。
     */
    private boolean isLyricQuery(String text) {
        if (LYRIC_WORDS.stream().anyMatch(text::contains)) {
            return true;
        }
        return text.matches(".*[“\"「『].{4,}[”\"」』].*");
    }

    /**
     * 把“有一首歌歌词是…”剥成能搜的片段，歌词本身保留原样（哪怕记错）。
     */
    private String lyricQuery(String text) {
        String query = text
                .replaceAll("[“”\"「」『』]", " ")
                .replaceAll("(有一首歌|有首歌|一首歌|这首歌|那首歌|的歌词|歌词是|歌词|歌名|"
                        + "是什么歌|什么歌|哪首歌|哪首|开头是|开头|里面有一句|有一句|副歌是|副歌|"
                        + "里面唱|歌里唱|是谁唱的|谁唱的|怎么唱|你还记得|帮我找|我想找|找一下|查一下|"
                        + "吗|呢|啊|吧)", " ")
                .replaceAll("[，,。！!？?、；;：]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        // 末尾常剩下“是”“的”这种没有信息量的字
        query = query.replaceAll("[是的了]+$", "").trim();
        return query.length() >= 4 ? query : text.replaceAll("[\\p{P}]", "");
    }

    /** “最近什么火/有什么热点”这类问题直接看热榜，比搜索更准。 */
    private boolean isHotQuery(String text) {
        return text.contains("热点") || text.contains("热搜") || text.contains("热门")
                || text.contains("什么火") || text.contains("哪些火");
    }

    /** 问“最近/近况/新闻”时，光搜人名只会搜到同名汉字或百科，补一个“最新消息”才能命中新闻。 */
    private boolean isNewsQuery(String text) {
        String[] markers = {"最近", "近期", "近来", "这两天", "这几天", "近况", "最新",
                "新闻", "消息", "事情", "的事", "怎么了", "出什么事", "发生了什么", "后来", "进展"};
        for (String marker : markers) {
            if (text.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /** 用户说“搜一下奶龙”时，去掉指令词再搜。 */
    private String searchQuery(String text) {
        String query = text
                .replaceAll("^(搜一下|查一下|搜索一下|搜索|百度一下|百度|请问一下|请问|想问一下|我想问|你知不知道|你知道|知不知道|听说|那|就是|我是说|我说的是|说的是|你说的)", "")
                .replaceAll("在[^的，。]{1,12}?(工作|生活|留学|读书|上班)的", "")
                .replaceAll("最近|这两天|这几天|目前|现在|今年|闹的|很火|特别火", "")
                .replaceAll("(是什么颜色的|是什么颜色|什么颜色的|什么颜色|是什么歌|是哪首歌|什么地方|是什么|是谁|为什么|怎么样|怎么用|啥意思|吗|呢|啊|呀|吧)", "")
                .replaceAll("(的事情|的事|的新闻|的消息|最近的事)$", "")
                .replaceAll("^(他|她|它|现在|目前)", "")
                .replaceAll("这个|那个|这首|那首|这首歌|那首歌", "")
                .replaceAll("^的|的$", "")
                .trim();
        if (query.length() < 2) {
            query = text;
        }
        if (isNewsQuery(text) && !query.contains("最新消息") && !query.contains("新闻")) {
            query = query + " 最新消息";
        }
        return query;
    }

    /** 最近一条伴侣回复，用来避免重复同一句话。 */
    private String lastAssistantText() {
        synchronized (history) {
            for (int i = history.size() - 1; i >= 0; i--) {
                HistoryItem item = history.get(i);
                if ("assistant".equals(item.role())) {
                    String content = item.content();
                    if (content == null || content.isBlank()) {
                        return "";
                    }
                    content = content.replace("\n", " ").trim();
                    return content.length() > 30 ? content.substring(0, 30) + "…" : content;
                }
            }
        }
        return "";
    }

    /** 从这句话里识别用户想用的方言，必须明确是让伴侣“说方言”，只提到地名不算。 */
    private String detectDialect(String text) {
        // 提到“机车/台湾腔/台湾口音”就算点名要台湾语气，不必带“说”这个字
        if (text.contains("机车") || text.contains("台湾腔") || text.contains("台腔")
                || text.contains("台湾音") || text.contains("台湾口音")) {
            return "台湾腔";
        }
        boolean asked = text.contains("说") || text.contains("用") || text.contains("讲")
                || text.contains("来两句") || text.contains("整两句");
        if (!asked) {
            return null;
        }
        if (text.contains("河南")) return "河南话";
        if (text.contains("东北")) return "东北话";
        if (text.contains("台湾")) return "台湾腔";
        if (text.contains("四川") || text.contains("川话")) return "四川话";
        if (text.contains("粤语") || text.contains("广东话")) return "粤语";
        if (text.contains("山东")) return "山东话";
        if (text.contains("陕西")) return "陕西话";
        return null;
    }

    /** 给方言几个常用词，帮助模型进入语感。 */
    private String dialectExamples(String dialect) {
        return switch (dialect) {
            case "河南话" -> "（比如 俺、恁、弄啥类、中、咋着）";
            case "东北话" -> "（比如 嘎哈、咋整、贼、老铁）";
            case "四川话" -> "（比如 要得、晓得、巴适、干啥子）";
            case "粤语" -> "（比如 唔该、做乜、系咁、好正）";
            case "山东话" -> "（比如 俺、么、杠赛来）";
            case "陕西话" -> "（比如 额、咋咧、嫽扎咧）";
            case "台湾腔" -> "（比如 欸、屁咧、最好是、超烦的、啊不然咧、你很机车欸）";
            default -> "";
        };
    }

    /** 最近几轮用户消息里是否出现过负面情绪。 */
    private boolean recentDistress() {
        synchronized (history) {
            int from = Math.max(0, history.size() - 6);
            for (HistoryItem item : history.subList(from, history.size())) {
                if (!"user".equals(item.role())) {
                    continue;
                }
                String content = item.content();
                if (content != null && DISTRESS_WORDS.stream().anyMatch(content::contains)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 回复往哪儿送：网页走 SSE，QQ 走整段文本。 */
    public interface ReplySink {
        void meta(boolean sing);

        void delta(String text);

        void done(String sticker);

        void error(String message);

        void complete();
    }

    private ReplySink sseSink(SseEmitter emitter) {
        return new ReplySink() {
            @Override
            public void meta(boolean sing) {
                send(emitter, Map.of("type", "meta", "sing", sing, "sticker", ""));
            }

            @Override
            public void delta(String text) {
                send(emitter, Map.of("type", "delta", "text", text));
            }

            @Override
            public void done(String sticker) {
                send(emitter, Map.of("type", "done", "sticker", sticker));
            }

            @Override
            public void error(String message) {
                send(emitter, Map.of("type", "error", "message", message));
            }

            @Override
            public void complete() {
                emitter.complete();
            }
        };
    }

    /** 把流式增量攒成一段完整文本，QQ 那边等这一段。 */
    private static class TextSink implements ReplySink {
        private final StringBuilder text = new StringBuilder();
        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile boolean failed;
        private volatile boolean sing;

        @Override
        public void meta(boolean sing) {
            this.sing = sing;
        }

        @Override
        public void delta(String delta) {
            text.append(delta);
        }

        @Override
        public void done(String sticker) {
        }

        @Override
        public void error(String message) {
            failed = true;
            log.warn("生成回复失败：{}", message);
        }

        @Override
        public void complete() {
            latch.countDown();
        }

        void await(long seconds) {
            try {
                if (!latch.await(seconds, TimeUnit.SECONDS)) {
                    failed = true;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failed = true;
            }
        }

        String text() {
            return failed ? "" : text.toString().trim();
        }

        boolean sing() {
            return sing;
        }
    }
}
