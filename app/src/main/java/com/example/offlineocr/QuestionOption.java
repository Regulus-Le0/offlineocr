package com.example.offlineocr;

import android.graphics.Rect;

public class QuestionOption {

    /**
     * 选项编号：
     * A、B、C、D、E...L
     */
    public String key;

    /**
     * 选项正文
     */
    public String text;

    /**
     * 选项正文的屏幕区域
     */
    public Rect bounds;

    public QuestionOption(
            String key,
            String text,
            Rect bounds) {

        this.key = key;
        this.text = text;
        this.bounds = bounds;
    }

    @Override
    public String toString() {
        return "QuestionOption{" +
                "key='" + key + '\'' +
                ", text='" + text + '\'' +
                ", bounds=" + bounds +
                '}';
    }
}