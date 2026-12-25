package com.lky.service;

import org.springframework.stereotype.Service;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 抓取 Bing 搜索结果，给模型补充训练截止日期之后的信息。
 * 不依赖任何 API Key，失败时静默返回空列表，不影响正常对话。
 */
@Service
public class WebSearchService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(WebSearchService.class);

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36";

    private static final Pattern BLOCK = Pattern.compile("<li class=\"b_algo\"[\\s\\S]*?</li>");
    private static final Pattern LINK = Pattern.compile(
            "<h2[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</a>");
    private static final Pattern SNIPPET = Pattern.compile("<p[^>]*>([\\s\\S]*?)</p>");

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public List<String> search(String query, int limit) {
        List<Hit> hits = searchHits(query, limit);
        List<String> results = new ArrayList<>();
        for (Hit hit : hits) {
            results.add(hit.snippet().isEmpty() ? hit.title() : hit.title() + "：" + hit.snippet());
        }
        return results;
    }

    /**
     * 搜索并在摘要之外再抓两条正文，答案藏在正文深处时也能拿到。
     * 正文抓取失败会自动跳过，不影响摘要结果。
     */
    public List<String> searchWithContent(String query, int limit) {
        List<Hit> hits = searchHits(query, limit);
        boolean from360 = false;
        // Bing 遇到长句会退回首个词的百科（“美国华裔受害事件”→“美国”），这时换 360 兜底
        if (hits.isEmpty() || looksJunk(hits, query)) {
            List<Hit> alt = searchHits360(query, limit);
            if (!alt.isEmpty()) {
                log.info("Bing 结果跑偏，改用 360 兜底：命中 {} 条", alt.size());
                hits = alt;
                from360 = true;
            }
        }
        String hotWord = null;
        // 两个引擎都没搜出对得上的东西时，回到热搜榜看有没有同一件事
        if (hits.isEmpty() || looksJunk(hits, query)) {
            hotWord = matchHotWord(query);
            if (hotWord != null) {
                List<Hit> alt = searchHits360(hotWord, limit);
                if (!alt.isEmpty() && !looksJunk(alt, hotWord)) {
                    log.info("搜索结果都对不上，改用热搜词「{}」：命中 {} 条", hotWord, alt.size());
                    hits = alt;
                    from360 = true;
                } else {
                    hotWord = null;
                }
            }
        }
        List<String> results = new ArrayList<>();
        if (hotWord != null) {
            results.add("热搜：" + hotWord);
        }
        int fetched = 0;
        for (Hit hit : hits) {
            StringBuilder doc = new StringBuilder(hit.title());
            if (!hit.snippet().isEmpty()) {
                doc.append("：").append(hit.snippet());
            }
            // 360 给的是跳转链接，抓正文又慢又不稳，摘要里已有时间和关键信息，直接用
            if (!from360 && fetched < 2 && isReadable(hit.url())) {
                String text = readPage(hit.url());
                if (text.isEmpty()) {
                    text = readByJina(hit.url());
                }
                if (!text.isEmpty()) {
                    doc.append("\n正文：").append(text);
                    fetched++;
                }
            }
            results.add(doc.toString());
        }
        log.info("联网搜索 [{}] 命中 {} 条，补充正文 {} 篇", query, results.size(), fetched);
        return results;
    }

    /**
     * 抓百度热搜，回答“最近什么火”这类问题时比普通搜索结果新、也集中。
     * 失败返回空列表。
     */
    public List<String> hotList() {
        List<String> hot = new ArrayList<>();
        for (String word : hotWords()) {
            hot.add("热搜：" + word);
        }
        log.info("热搜命中 {} 条", hot.size());
        return hot;
    }

    /** 热搜原始词，不带“热搜：”前缀。 */
    private List<String> hotWords() {
        List<String> hot = new ArrayList<>();
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://top.baidu.com/board?tab=realtime"))
                    .header("User-Agent", UA)
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                return hot;
            }
            String body = new String(response.body(), StandardCharsets.UTF_8);
            Matcher matcher = Pattern.compile("\"word\":\"(.*?)\"").matcher(body);
            while (matcher.find() && hot.size() < 20) {
                String word = matcher.group(1).replace("\\\"", "\"").trim();
                if (!word.isEmpty() && !hot.contains(word)) {
                    hot.add(word);
                }
            }
        } catch (Exception e) {
            log.warn("抓热搜失败：{}", e.getMessage());
        }
        return hot;
    }

    /** 找一个和问题明显是同一件事的热搜词：要求连续重合 3 个字以上，避免蹭错。 */
    private String matchHotWord(String query) {
        if (query == null || query.length() < 3) {
            return null;
        }
        for (String word : hotWords()) {
            if (word.length() < 3) {
                continue;
            }
            if (commonRun(word, query) >= 3) {
                return word;
            }
        }
        return null;
    }

    /** 两个字串最长连续重合长度。 */
    private int commonRun(String a, String b) {
        int best = 0;
        for (int i = 0; i < a.length(); i++) {
            for (int j = 0; j < b.length(); j++) {
                int k = 0;
                while (i + k < a.length() && j + k < b.length() && a.charAt(i + k) == b.charAt(j + k)) {
                    k++;
                }
                best = Math.max(best, k);
            }
        }
        return best;
    }

    public record Hit(String title, String snippet, String url) {
    }

    /** 找到的歌词：歌名、歌手，和从用户那句往后抄的原文。 */
    public record Lyric(String song, String artist, List<String> lines) {
    }

    /**
     * 按一句（可能记错的）歌词找歌。用网易云的歌词搜索对症，比搜索引擎准得多：
     * 先拿歌名歌手，再取整首歌词，最后挑出跟用户那句最像的连续几行，一字不改。
     */
    public Lyric findSongByLyric(String fragment) {
        if (fragment == null || fragment.isBlank()) {
            return null;
        }
        try {
            String searchUrl = "https://music.163.com/api/search/get/web?type=1006&limit=5&s="
                    + URLEncoder.encode(fragment.trim(), StandardCharsets.UTF_8);
            String json = getMusic(searchUrl);
            List<String[]> songs = new ArrayList<>();
            // 每条结果形如 {"id":190381,"name":"水手","artists":[{"id":6468,"name":"郑智化"...
            Matcher block = Pattern.compile("\\{\"id\":(\\d+),\"name\":\"(.*?)\"(.{0,3000}?)\\}").matcher(json);
            while (block.find() && songs.size() < 5) {
                String artist = "";
                Matcher singer = Pattern.compile("\"artists\":\\[\\{\"id\":\\d+,\"name\":\"(.*?)\"").matcher(block.group(3));
                if (singer.find()) {
                    artist = singer.group(1);
                }
                songs.add(new String[]{block.group(1), block.group(2), artist});
            }
            if (songs.isEmpty()) {
                log.info("歌词搜索没有结果：{}", fragment);
                return null;
            }
            // 搜“就这样被你征服 切断了所有退路”时，《情歌王》这种串烧也会命中同一句，
            // 而且串烧把两句并成一行、重合度更高，所以要压掉串烧，优先给原唱。
            Lyric best = null;
            int bestScore = -1;
            int bestSize = Integer.MAX_VALUE;
            for (String[] song : songs) {
                String lyricJson = getMusic("https://music.163.com/api/song/lyric?id=" + song[0] + "&lv=1&kv=1&tv=-1");
                String raw = extractLyricField(lyricJson);
                List<String> all = lyricLines(raw);
                List<String> lines = pickLyricLines(all, fragment);
                int score = lines.isEmpty() ? 0 : overlap(lines.get(0).replaceAll("[\\s\\p{P}]", ""),
                        fragment.replaceAll("[\\s\\p{P}]", ""));
                if (isMedley(song[1])) {
                    score -= 100;
                } else if (isCover(song[1])) {
                    score -= 5;
                }
                if (score > bestScore || (score == bestScore && all.size() < bestSize)) {
                    bestScore = score;
                    bestSize = all.size();
                    best = new Lyric(song[1], song[2], lines);
                }
            }
            // 只是个别字重合说明根本不是这首，宁可说想不起来，也别硬套歌名
            if (best == null || bestScore < 5) {
                log.info("歌词没对上：{}（最高重合 {} 字）", fragment, bestScore);
                return null;
            }
            log.info("歌词搜索：{} - {}，重合 {} 字", best.song(), best.artist(), bestScore);
            return best;
        } catch (Exception e) {
            log.warn("歌词搜索失败：{}", e.getMessage());
            return null;
        }
    }

    /** 串烧/联唱这类合辑不是用户要找的原曲。 */
    private boolean isMedley(String name) {
        for (String word : new String[]{"情歌王", "串烧", "联唱", "组曲", "金曲", "medley", "Medley"}) {
            if (name.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /** 现场版、翻唱、伴奏排在原版后面，但不如直接排除。 */
    private boolean isCover(String name) {
        for (String word : new String[]{"Live", "live", "翻唱", "伴奏", "remix", "Remix", "DJ", "片段"}) {
            if (name.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private String getMusic(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", UA)
                .header("Referer", "https://music.163.com/")
                .timeout(Duration.ofSeconds(6))
                .GET()
                .build();
        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        return response.statusCode() == 200 ? new String(response.body(), StandardCharsets.UTF_8) : "";
    }

    /**
     * 取出 "lyric":"..." 里的正文。这里必须手写解析：歌词 JSON 太长，
     * 用正则匹配会被回溯撑爆栈（StackOverflowError）。
     */
    private String extractLyricField(String json) {
        String key = "\"lyric\":\"";
        int start = json.indexOf(key);
        if (start < 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int i = start + key.length();
        while (i < json.length()) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char next = json.charAt(i + 1);
                switch (next) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    default -> sb.append(next);
                }
                i += 2;
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /** 去掉时间轴和“作词/作曲”这类标注，只留能念的歌词行。 */
    private List<String> lyricLines(String lrc) {
        List<String> candidates = new ArrayList<>();
        for (String raw : lrc.split("\n")) {
            String line = raw.replaceAll("^\\[\\d{1,2}:\\d{1,2}(?:[.:]\\d{1,3})?]", "")
                    .replaceAll("\\s+", " ")
                    .trim();
            if (line.length() >= 5 && line.length() <= 40
                    && !line.contains("作词") && !line.contains("作曲") && !line.contains("编曲")
                    && !line.contains("吉他") && !line.contains("制作") && !line.contains("出品")) {
                candidates.add(line);
            }
        }
        return candidates;
    }

    /** 挑出跟用户那句重合最多的一行，往后取几行。 */
    private List<String> pickLyricLines(List<String> candidates, String fragment) {
        String target = fragment == null ? "" : fragment.replaceAll("[\\s\\p{P}]", "");
        int best = -1;
        int bestScore = 0;
        for (int i = 0; i < candidates.size(); i++) {
            int score = overlap(candidates.get(i).replaceAll("[\\s\\p{P}]", ""), target);
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        if (best < 0 || bestScore < 4) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        for (int i = best; i < candidates.size() && lines.size() < 3; i++) {
            String line = candidates.get(i);
            if (!lines.contains(line)) {
                lines.add(line);
            }
        }
        return lines;
    }

    /** 最长公共子串长度，用来判断哪一行跟用户那句最像。 */
    private int overlap(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0;
        }
        int[] prev = new int[b.length() + 1];
        int best = 0;
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            for (int j = 1; j <= b.length(); j++) {
                if (a.charAt(i - 1) == b.charAt(j - 1)) {
                    cur[j] = prev[j - 1] + 1;
                    best = Math.max(best, cur[j]);
                }
            }
            prev = cur;
        }
        return best;
    }

    /** 只抓资讯、百科这类有正文的页面，视频站和登录墙站点直接跳过。 */
    private boolean isReadable(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        String lower = url.toLowerCase();
        for (String skip : new String[]{"douyin.com", "bilibili.com", "kuaishou.com",
                "xiaohongshu.com", "weibo.com", "zhihu.com", "youtube.com"}) {
            if (lower.contains(skip)) {
                return false;
            }
        }
        return true;
    }

    private List<Hit> searchHits(String query, int limit) {
        List<Hit> results = new ArrayList<>();
        if (query == null || query.isBlank()) {
            return results;
        }
        try {
            String url = "https://cn.bing.com/search?q="
                    + URLEncoder.encode(query.trim(), StandardCharsets.UTF_8)
                    + "&setlang=zh-CN";
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", UA)
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                return results;
            }
            // Bing 不返回 charset，默认按 ISO-8859-1 解会变乱码，这里强制 UTF-8
            String body = new String(response.body(), StandardCharsets.UTF_8);

            Matcher block = BLOCK.matcher(body);
            while (block.find() && results.size() < limit) {
                String html = block.group();
                Matcher link = LINK.matcher(html);
                if (!link.find()) {
                    continue;
                }
                String title = clean(link.group(2));
                String snippet = "";
                Matcher snip = SNIPPET.matcher(html);
                if (snip.find()) {
                    snippet = clean(snip.group(1));
                }
                if (title.isEmpty()) {
                    continue;
                }
                if (snippet.length() > 220) {
                    snippet = snippet.substring(0, 220) + "…";
                }
                results.add(new Hit(title, snippet, link.group(1)));
            }
        } catch (Exception e) {
            // 网络不通或超时就当没有搜索结果
            log.warn("联网搜索失败：{}", e.getMessage());
        }
        return results;
    }

    /**
     * 360 搜索兜底：中文热点索引比 Bing 全，长句也能命中，摘要里还带“2天前”这种时间。
     * 链接是 360 的跳转地址，抓正文时会自动跟随到原文。
     */
    private List<Hit> searchHits360(String query, int limit) {
        List<Hit> results = new ArrayList<>();
        if (query == null || query.isBlank()) {
            return results;
        }
        try {
            String url = "https://www.so.com/s?q=" + URLEncoder.encode(query.trim(), StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", UA)
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                return results;
            }
            String body = new String(response.body(), StandardCharsets.UTF_8);

            Matcher block = Pattern.compile("<li class=\"res-list[\\s\\S]*?</li>").matcher(body);
            while (block.find() && results.size() < limit) {
                String html = block.group();
                Matcher link = Pattern.compile(
                        "<h3[^>]*class=\"res-title[^\"]*\"[^>]*>[\\s\\S]*?<a[^>]*href=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</a>")
                        .matcher(html);
                if (!link.find()) {
                    continue;
                }
                String title = clean(link.group(2));
                if (title.isEmpty()) {
                    continue;
                }
                String snippet = "";
                Matcher snip = Pattern.compile("class=\"res-desc\"[^>]*>([\\s\\S]*?)</(p|div)>").matcher(html);
                if (snip.find()) {
                    snippet = clean(snip.group(1));
                }
                if (snippet.length() > 220) {
                    snippet = snippet.substring(0, 220) + "…";
                }
                results.add(new Hit(title, snippet, link.group(1)));
            }
        } catch (Exception e) {
            log.warn("360 搜索失败：{}", e.getMessage());
        }
        return results;
    }

    /** Bing 找不到长句时会退回首个词的百科，这类结果喂给模型只会答非所问。 */
    private boolean looksJunk(List<Hit> hits, String query) {
        if (query.length() < 6) {
            return false;
        }
        int junk = 0;
        for (Hit hit : hits) {
            if (hit.title().contains("百度百科") || hit.title().contains("维基百科")
                    || hit.title().contains("国家概况") || hit.title().contains("_百度百科")) {
                junk++;
            }
        }
        return junk >= Math.max(2, hits.size() / 2);
    }

    /** 抓正文：按 Content-Type 或 meta 判断编码，去掉脚本导航，取前 900 字。 */
    private String readPage(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", UA)
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .header("Accept", "text/html,application/xhtml+xml")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                return "";
            }
            byte[] bytes = response.body();
            String html = new String(bytes, detectCharset(bytes, response));

            html = html.replaceAll("(?is)<script[\\s\\S]*?</script>", " ")
                    .replaceAll("(?is)<style[\\s\\S]*?</style>", " ")
                    .replaceAll("(?is)<noscript[\\s\\S]*?</noscript>", " ")
                    .replaceAll("(?is)<nav[\\s\\S]*?</nav>", " ")
                    .replaceAll("(?is)<footer[\\s\\S]*?</footer>", " ")
                    .replaceAll("(?is)<!--[\\s\\S]*?-->", " ")
                    .replaceAll("(?i)<br\\s*/?>", "\n")
                    .replaceAll("(?i)</(p|div|li|h\\d|tr|article|section)>", "\n");

            StringBuilder text = new StringBuilder();
            for (String line : html.split("\n")) {
                String plain = clean(line);
                if (plain.length() >= 12) {
                    text.append(plain).append('\n');
                }
                if (text.length() >= 900) {
                    break;
                }
            }
            String result = text.toString().trim();
            return result.length() > 900 ? result.substring(0, 900) + "…" : result;
        } catch (Exception e) {
            log.warn("抓正文失败 {}：{}", url, e.getMessage());
            return "";
        }
    }

    /** 自建抓取被反爬拦住时，用 Jina Reader 兜底。 */
    private String readByJina(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://r.jina.ai/" + url))
                    .header("User-Agent", UA)
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return "";
            }
            String text = response.body().trim();
            return text.length() > 900 ? text.substring(0, 900) + "…" : text;
        } catch (Exception e) {
            return "";
        }
    }

    private java.nio.charset.Charset detectCharset(byte[] bytes, HttpResponse<?> response) {
        String header = response.headers().firstValue("Content-Type").orElse("");
        java.nio.charset.Charset charset = charsetOf(header);
        if (charset != null) {
            return charset;
        }
        String head = new String(bytes, 0, Math.min(bytes.length, 2048), StandardCharsets.ISO_8859_1);
        Matcher meta = Pattern.compile("(?i)charset=[\"']?([\\w-]+)").matcher(head);
        if (meta.find()) {
            java.nio.charset.Charset fromMeta = java.nio.charset.Charset.forName(
                    meta.group(1).equalsIgnoreCase("gb2312") ? "GBK" : meta.group(1));
            return fromMeta;
        }
        return StandardCharsets.UTF_8;
    }

    private java.nio.charset.Charset charsetOf(String header) {
        Matcher matcher = Pattern.compile("(?i)charset=([\\w-]+)").matcher(header);
        if (!matcher.find()) {
            return null;
        }
        String name = matcher.group(1);
        if (name.equalsIgnoreCase("gb2312") || name.equalsIgnoreCase("gbk")) {
            return java.nio.charset.Charset.forName("GBK");
        }
        return java.nio.charset.Charset.forName(name);
    }

    /** 去掉 HTML 标签和实体，压成一行。 */
    private String clean(String html) {
        String text = html.replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace("&ensp;", " ")
                .replace("&emsp;", " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replaceAll("&#x?[0-9a-fA-F]+;", " ");
        return text.replaceAll("\\s+", " ").trim();
    }
}
