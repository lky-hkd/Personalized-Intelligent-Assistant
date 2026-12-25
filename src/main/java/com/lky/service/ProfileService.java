package com.lky.service;

import com.lky.model.Profile;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;

/**
 * 用户画像：内存里留一份，改动后立刻落盘，重启会自动读回来。
 */
@Service
public class ProfileService {

    private final PersistService persistService;

    private Profile current = new Profile();

    public ProfileService(PersistService persistService) {
        this.persistService = persistService;
    }

    @PostConstruct
    public void load() {
        current = persistService.loadProfile();
    }

    public synchronized Profile get() {
        return current.copy();
    }

    public synchronized Profile save(Profile input) {
        Profile next = current.copy();
        if (input.getNickname() != null) {
            next.setNickname(input.getNickname().trim());
        }
        if (input.getTone() != null) {
            next.setTone(input.getTone().trim());
        }
        if (input.getRelationship() != null) {
            next.setRelationship(input.getRelationship().trim());
        }
        if (input.getInterests() != null) {
            next.setInterests(clean(input.getInterests()));
        }
        if (input.getAvoid() != null) {
            next.setAvoid(clean(input.getAvoid()));
        }
        if (input.getNotes() != null) {
            next.setNotes(input.getNotes().trim());
        }
        current = next;
        persistService.saveProfile(next);
        return next.copy();
    }

    private java.util.List<String> clean(java.util.List<String> items) {
        return items.stream()
                .filter(item -> item != null && !item.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }
}
