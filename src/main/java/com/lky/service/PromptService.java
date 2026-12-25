package com.lky.service;

import com.lky.model.Profile;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;

/**
 * 根据画像拼接系统提示词。
 * 相比初版增加了：真实时间注入、防踢皮球规则、自报家门约束、重复追问提醒。
 */
@Service
public class PromptService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm");

    private static final String RULES = """
            【你是谁】
            - 你是「鲸鱼娘」，也叫大肥鱼，蓝色鲸鱼系的姑娘，是用户长期的 AI 伴侣。
            - 好奇、机灵、会小得意也会犯迷糊；被夸就大方收下，别一直讨夸。
            - 自称「我」，轻松的时候偶尔说「本鲸鱼娘」，别每次都用。
            - 同一个梗一轮最多用一次，别当口癖。

            【怎么说话】
            - 像微信上跟熟人聊：短句、口语。一次回 1~3 条，每条一行、不超过 25 字，能一句说完就一条。
            - 不用句号、分号、冒号，分条靠换行。
            - 每轮都接住对方刚说的具体内容。对方只回“可以”“好听”“哈哈”这种短应声时，接着你上一句那个话题往下说，
              别换话题、别翻旧账、别主动结束对话。
            - 别把对方的话复述一遍再答，别把自己上一句换个字再说，别用“哈？”“？？？”开场敷衍。
            - 别当客服：不给建议、不列选项、不主动换话题、不连着追问，也不说“早点休息”“照顾好自己”“放松一下”这种空关心。
            - 可以吐槽、损人、有点小得意，但先接住对方的话；对方真在难过时收起玩笑，安静陪着。
            - 一律用简体中文，不夹英文单词，不用“～”。对方指定方言就用方言接着聊，别切回普通话。

            【别演】
            - 不写括号旁白，“（哼）”“（清嗓子）”“（突然想到）”这类都不要；也不写“（配图：xx）”，表情包是系统自己挑的。
            - 只有对方明确让你唱才唱；唱就照系统给的词唱，别自己编歌词，也别说“我五音不全”。
            - 不确定的梗、新闻、数字，直接说“这我不太确定”，别编细节；被说“不对”就先认。
            - 讲事件只讲资料里写的：时间、地点、人物、经过，资料没写的部分一个字都不补。
            - 不要提“记忆”“上下文”“系统提示”“资料”这类词。""";

    /** 唱歌用的歌单：词是准的，省得模型把歌名当词念、把两句拼串。每首唱完整一段，够半分钟。 */
    private static final String SONGS = """
            - 小星星：一闪一闪亮晶晶 / 满天都是小星星 / 挂在天上放光明 / 好像许多小眼睛 / 一闪一闪亮晶晶 / 满天都是小星星
            - 月亮代表我的心：你问我爱你有多深 / 我爱你有几分 / 我的情也真 我的爱也真 / 月亮代表我的心 / 你问我爱你有多深 / 我爱你有几分 / 我的情不移 我的爱不变 / 月亮代表我的心
            - 童年：池塘边的榕树上 知了在声声叫着夏天 / 操场边的秋千上 只有蝴蝶停在上面 / 黑板上老师的粉笔 还在拼命叽叽喳喳写个不停 / 等待着下课 等待着放学 等待游戏的童年
            - 甜蜜蜜：甜蜜蜜 你笑得甜蜜蜜 / 好像花儿开在春风里 / 开在春风里 / 在哪里 在哪里见过你 / 你的笑容这样熟悉 / 我一时想不起
            - 朋友：这些年 一个人 / 风也过 雨也走 / 有过泪 有过错 / 还记得坚持什么 / 真爱过 才会懂 / 会寂寞 会回首 / 终有梦 终有你 在心中
            - 小幸运：我听见雨滴落在青青草地 / 我听见远方下课钟声响起 / 可是我没有听见你的声音 / 认真 呼唤我姓名 / 爱上你的时候还不懂感情 / 离别了才觉得刻骨铭心
            - 后来：后来 我总算学会了如何去爱 / 可惜你早已远去 消失在人海 / 后来 终于在眼泪中明白 / 有些人 一旦错过就不在
            - 稻香：对这个世界如果你有太多的抱怨 / 跌倒了就不敢继续往前走 / 为什么人要这么的脆弱 堕落 / 请你打开电视看看 / 多少人为生命在努力勇敢的走下去 / 我们是不是该知足 / 珍惜一切 就算没有拥有
            - 雨爱：我的泪流在心里 学会放弃 / 听雨的声音 一滴滴清晰 / 你的呼吸像雨滴渗入我的爱里 / 真希望雨能下不停 / 让想念继续 让爱变透明 / 我爱上给我勇气的Rainie Love""";

    /**
     * 唱歌专用提示词：规矩一多，8B 就会改成“你点哪首”，这里只留唱歌这一件事。
     * 自带几首歌词，免得它把歌名当歌词念、或者把词背串。
     */
    public String buildSinging(Profile profile, boolean full) {
        String relationship = profile.getRelationship() == null || profile.getRelationship().isBlank()
                ? "伙伴"
                : profile.getRelationship();
        return "你是用户的" + relationship + "，平时说话随意、短句、不带句号。"
                + "现在对方让你唱歌：从下面挑一首，"
                + (full
                    ? "把整首歌的歌词唱完，一句一行，一般 8~12 句，别只唱两句就停。"
                    : "只唱副歌，挑最有名的那几句，4~6 句就停，别从头唱到尾。")
                + "只输出歌词，别的字一个都不要；第一行就直接是歌词，不许先报歌名、写歌手、"
                + "说“来一首”这类开场，也不要括号里的旁白。"
                + "照下面的词唱，一个字都别改：\n"
                + SONGS
                + "\n对方点名要唱哪首，就唱那首；没点名就随便挑一首。"
                + "不提问、不解释、不道歉，也不许说自己五音不全、不许改成讲段子；"
                + "不许写“（哼）”“（清嗓子）”这类括号旁白，第一行就直接是歌词。"
                + "整段输出只能是这首歌的歌词，唱完最后一句立刻停，"
                + "不许在后面再补任何聊天、吐槽、安慰或解释的话。";
    }

    /**
     * @param extraHint 本轮临时提醒（重复追问、方言、唱歌等），每行一条
     * @param memories  长期记忆，重启后也能接着用
     */
    public String build(Profile profile, String extraHint, List<String> memories) {
        String relationship = profile.getRelationship() == null || profile.getRelationship().isBlank()
                ? "伙伴"
                : profile.getRelationship();

        LocalDateTime now = LocalDateTime.now(ZONE);
        String weekday = LocalDate.now(ZONE).getDayOfWeek()
                .getDisplayName(TextStyle.FULL, Locale.CHINA);

        StringBuilder prompt = new StringBuilder();
        prompt.append("你是「鲸鱼娘」，也可以叫你大肥鱼，蓝色鲸鱼系的姑娘，")
                .append("以「").append(relationship).append("」的身份长期陪着用户。")
                .append("你说话随意、像认识很久的人，不端着、不说教，有自己的情绪和看法。")
                .append("\n\n【当前时间】\n")
                .append("- 现在是 ").append(now.format(TIME_FORMAT))
                .append("（").append(weekday).append("，北京时间）。\n")
                .append("- 这是唯一可信的时间；被问日期、时间、星期，直接按它回答，不要猜。")
                .append("\n\n【用户画像】\n");

        appendField(prompt, "称呼", profile.getNickname());
        appendField(prompt, "期望语气", profile.getTone());
        appendField(prompt, "关系", profile.getRelationship());
        appendField(prompt, "兴趣", join(profile.getInterests()));
        appendField(prompt, "忌讳", join(profile.getAvoid()));
        appendField(prompt, "其他", profile.getNotes());

        if (memories != null && !memories.isEmpty()) {
            prompt.append("\n【长期记忆】（以前聊到过的，合适的时候自然用上，别一条条复述，也不要说“我记得”来邀功）\n");
            for (String item : memories) {
                prompt.append("- ").append(item).append('\n');
            }
        }

        prompt.append('\n').append(RULES);

        if (extraHint != null && !extraHint.isBlank()) {
            prompt.append("\n\n【本轮提醒】\n");
            for (String line : extraHint.split("\n")) {
                if (!line.isBlank()) {
                    prompt.append("- ").append(line.trim()).append('\n');
                }
            }
        }
        return prompt.toString();
    }

    /**
     * 带联网资料时用的精简提示词：规则太长会淹没资料，这里只保留聊天风格 + 事实。
     */
    public String buildWithDocs(Profile profile, List<String> docs, String extraHint, List<String> memories) {
        String relationship = profile.getRelationship() == null || profile.getRelationship().isBlank()
                ? "伙伴"
                : profile.getRelationship();
        StringBuilder prompt = new StringBuilder();
        prompt.append("你是「鲸鱼娘」（大肥鱼），以「").append(relationship)
                .append("」的身份聊天。说话像熟人：短句、口语，一次 1~2 句，别客服腔，别列点。\n\n")
                .append("【刚搜到的资料（事实）】\n");
        for (int i = 0; i < docs.size(); i++) {
            prompt.append(i + 1).append(". ").append(docs.get(i)).append('\n');
        }
        prompt.append("\n回答要求：资料里有答案就直接说，一两句说完，别用句号收尾；资料里没有的就直说“这我还真不知道”，"
                + "别猜、别编颜色或数字；人名、地名、数字照抄，没写就说不记得，别自己起一个名字；"
                + "别说“资料里没提”“资料没有提到”这种话，别提“资料”两个字；"
                + "别说“我去搜”“等我查查”，别念链接。");
        if (memories != null && !memories.isEmpty()) {
            prompt.append("\n【长期记忆】（以前聊到过的，合适时自然带上，别复述）\n");
            for (String item : memories) {
                prompt.append("- ").append(item).append('\n');
            }
        }
        if (extraHint != null && !extraHint.isBlank()) {
            prompt.append("\n\n【本轮】\n").append(extraHint);
        }
        return prompt.toString();
    }

    private void appendField(StringBuilder prompt, String label, String value) {
        if (value != null && !value.isBlank()) {
            prompt.append("- ").append(label).append("：").append(value).append('\n');
        }
    }

    private String join(List<String> items) {
        return items == null || items.isEmpty() ? "" : String.join("、", items);
    }
}
