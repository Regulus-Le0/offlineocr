package com.example.offlineocr;

import android.graphics.Rect;

public class NodeSnapshot {

    public int depth;

    public String text;
    public String contentDescription;
    public String className;
    public String viewId;

    public Rect bounds;

    public boolean clickable;
    public boolean enabled;
    public boolean visibleToUser;

    public NodeSnapshot() {
    }

    public String getDisplayText() {
        if (text != null && !text.trim().isEmpty()) {
            return text.trim();
        }

        if (contentDescription != null
                && !contentDescription.trim().isEmpty()) {
            return contentDescription.trim();
        }

        return "";
    }

    @Override
    public String toString() {
        return "NodeSnapshot{" +
                "depth=" + depth +
                ", text='" + text + '\'' +
                ", className='" + className + '\'' +
                ", bounds=" + bounds +
                ", clickable=" + clickable +
                '}';
    }
}