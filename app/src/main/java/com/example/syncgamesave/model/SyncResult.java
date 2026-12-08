package com.example.syncgamesave.model;

import java.util.ArrayList;
import java.util.List;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class SyncResult {
    public static final int MAX_MESSAGES = 1000;
    private String direction;
    private int success;
    private int unchanged;
    private int skipped;
    private int failed;
    private int deferred;
    private boolean cancelled;
    private final List<String> messages = new ArrayList<>();
    /** Messages dropped after MAX_MESSAGES; the detail dialog reports how many were left out. */
    private int omitted;

    public String summary() {
        return (cancelled ? "已取消；" : "") + "成功 " + success + "，未变化 " + unchanged
                + "，跳过 " + skipped + "，失败 " + failed + "，待下次 " + deferred;
    }

    public void addMessage(String message) {
        if (messages.size() < MAX_MESSAGES) messages.add(message);
        else omitted++;
    }
}
