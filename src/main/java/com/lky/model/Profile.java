package com.lky.model;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 用户画像，与 FastAPI 版本保持一致。
 */
@Data
public class Profile {

    private String nickname = "";
    private String tone = "温和、自然";
    private String relationship = "朋友";
    private List<String> interests = new ArrayList<>();
    private List<String> avoid = new ArrayList<>();
    private String notes = "";

    public Profile copy() {
        Profile copy = new Profile();
        copy.setNickname(nickname);
        copy.setTone(tone);
        copy.setRelationship(relationship);
        copy.setInterests(new ArrayList<>(interests));
        copy.setAvoid(new ArrayList<>(avoid));
        copy.setNotes(notes);
        return copy;
    }
}
