package com.lky.model;

/**
 * 待办和便签共用一条结构，type 区分：todo 是待办，note 是便签。
 * 待办可以带一个到点时间，到点了前端会提醒。
 */
public class ToolItem {

    public String id;
    public String type = "todo";
    public String text;
    /** 到点时间戳，没定时间就是 null */
    public Long dueAt;
    public boolean done;
    /** 已经提醒过就不再重复提醒 */
    public boolean reminded;
    public long createdAt;

    public ToolItem() {
    }

    public ToolItem(String id, String type, String text, Long dueAt) {
        this.id = id;
        this.type = type;
        this.text = text;
        this.dueAt = dueAt;
        this.createdAt = System.currentTimeMillis();
    }
}
