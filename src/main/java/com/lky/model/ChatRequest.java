package com.lky.model;

/** sessionId 用来区分私聊还是某个群，sender 是说话的人（群聊里才有）。 */
public record ChatRequest(String message, String sessionId, String sender) {
}
