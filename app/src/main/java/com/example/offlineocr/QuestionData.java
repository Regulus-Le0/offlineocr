package com.example.offlineocr;

import android.graphics.Rect;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class QuestionData {

    /** 题号 */
    public int number;

    /** 最终整理后的题干 */
    public String stem;

    /** 题型文字，例如：单选题、多选题、判断题、填空题 */
    public String typeText;

    // ============================================================
    // 选择题
    // ============================================================

    /**
     * 动态选项。
     *
     * 例如：
     * A -> 中国人民银行
     * B -> 客户
     * C -> 国家金融监督管理局
     * D -> 运营机构
     *
     * 不再限制 A-D，可以支持 A-L 等。
     */
    public final LinkedHashMap<String, String> options =
            new LinkedHashMap<>();

    /**
     * 选项坐标。
     */
    public final LinkedHashMap<String, Rect> optionBounds =
            new LinkedHashMap<>();

    // ============================================================
    // 填空题
    // ============================================================

    /**
     * 填空输入框列表。
     *
     * 一个题目可以有多个输入框。
     */
    public final List<FillInput> fillInputs =
            new ArrayList<>();

    /**
     * 填空题原始题干。
     *
     * 这是从 AccessibilityNodeInfo 中提取出来的原始文本，
     * 不进行“（ ）”替换。
     */
    public String rawStem;

    /**
     * 填空题中最终识别出来的空数量。
     */
    public int blankCount;

    // ============================================================
    // 题干坐标
    // ============================================================

    public Rect stemBounds;

    // ============================================================
    // 兼容旧代码
    // ============================================================

    /**
     * 如果你之前的代码还直接使用 optionA / optionB 等，
     * 暂时保留这些字段，避免其他地方大量报错。
     */
    public String optionA;
    public String optionB;
    public String optionC;
    public String optionD;

    public Rect optionABounds;
    public Rect optionBBounds;
    public Rect optionCBounds;
    public Rect optionDBounds;

    // ============================================================
    // 方法
    // ============================================================

    /**
     * 添加动态选项。
     */
    public void addOption(String key, String text, Rect bounds) {
        if (key == null || key.trim().isEmpty()) {
            return;
        }

        key = key.trim();

        options.put(key, text == null ? "" : text.trim());

        if (bounds != null) {
            optionBounds.put(key, new Rect(bounds));
        }

        // 同步旧字段
        switch (key) {
            case "A":
                optionA = text;
                optionABounds = bounds == null ? null : new Rect(bounds);
                break;

            case "B":
                optionB = text;
                optionBBounds = bounds == null ? null : new Rect(bounds);
                break;

            case "C":
                optionC = text;
                optionCBounds = bounds == null ? null : new Rect(bounds);
                break;

            case "D":
                optionD = text;
                optionDBounds = bounds == null ? null : new Rect(bounds);
                break;
        }
    }

    /**
     * 获取选项。
     */
    public String getOption(String key) {
        return options.get(key);
    }

    /**
     * 是否为填空题。
     */
    public boolean isFillQuestion() {
        if (typeText != null) {
            String type = typeText.trim();

            if (type.contains("填空")) {
                return true;
            }
        }

        return !fillInputs.isEmpty();
    }

    /**
     * 是否存在输入框。
     */
    public boolean hasFillInputs() {
        return !fillInputs.isEmpty();
    }

    /**
     * 添加填空输入框。
     */
    public void addFillInput(FillInput input) {
        if (input == null) {
            return;
        }

        fillInputs.add(input);
        blankCount = fillInputs.size();
    }

    /**
     * 判断题目基本有效。
     */
    public boolean isValid() {
        return number > 0
                && stem != null
                && !stem.trim().isEmpty();
    }

    /**
     * 调试输出。
     */
    @Override
    public String toString() {

        StringBuilder sb = new StringBuilder();

        sb.append("QuestionData{")
                .append("number=")
                .append(number)
                .append(", typeText='")
                .append(typeText)
                .append('\'')
                .append(", stem='")
                .append(stem)
                .append('\'')
                .append(", rawStem='")
                .append(rawStem)
                .append('\'')
                .append(", blankCount=")
                .append(blankCount)
                .append(", options=")
                .append(options)
                .append(", fillInputs=")
                .append(fillInputs)
                .append('}');

        return sb.toString();
    }

    // ============================================================
    // 填空输入框
    // ============================================================

    public static class FillInput {

        /**
         * 第几个空，从 0 开始。
         */
        public int index;

        /**
         * AccessibilityNodeInfo 对应的文本。
         *
         * 通常：
         * ""
         * 或者用户已经输入的内容。
         */
        public String text;

        /**
         * hint。
         */
        public String hint;

        /**
         * contentDescription。
         */
        public String contentDescription;

        /**
         * 输入框坐标。
         */
        public Rect bounds;

        /**
         * 是否可以编辑。
         */
        public boolean editable;

        /**
         * 是否可见。
         */
        public boolean visible;

        /**
         * Accessibility 节点 className。
         */
        public String className;

        public FillInput() {
        }

        @Override
        public String toString() {

            return "FillInput{" +
                    "index=" + index +
                    ", text='" + text + '\'' +
                    ", hint='" + hint + '\'' +
                    ", contentDescription='" + contentDescription + '\'' +
                    ", bounds=" + bounds +
                    ", editable=" + editable +
                    ", visible=" + visible +
                    ", className='" + className + '\'' +
                    '}';
        }
    }
}