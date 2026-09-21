package com.example.offlineocr;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class QuestionAccessibilityService extends AccessibilityService {

    private static final String TAG = "QuestionAccessibility";

    private static QuestionAccessibilityService instance;

    // ============================================================
    // 正则
    // ============================================================

    /**
     * 例如：
     * 第15题
     * 第 15 题
     * 15题
     */
    private static final Pattern QUESTION_NUMBER_PATTERN =
            Pattern.compile(
                    "(?:第\\s*)?(\\d{1,4})\\s*题"
            );

    /**
     * 题型
     */
    private static final Pattern QUESTION_TYPE_PATTERN =
            Pattern.compile(
                    "(单选题|多选题|判断题|填空题)"
            );

    /**
     * 完整选项：
     *
     * A. 中国人民银行
     * A、客户
     * （A）运营机构
     * A: xxx
     */
    private static final Pattern OPTION_PATTERN =
            Pattern.compile(
                    "^\\s*" +
                            "(?:[（(]\\s*)?" +
                            "([A-La-l])" +
                            "\\s*" +
                            "(?:[）)]|[\\.．、:：])" +
                            "\\s*" +
                            "(.*)" +
                            "$"
            );

    /**
     * 单独的：
     *
     * A
     * （A）
     */
    private static final Pattern OPTION_ONLY_PATTERN =
            Pattern.compile(
                    "^\\s*" +
                            "(?:[（(]\\s*)?" +
                            "([A-La-l])" +
                            "\\s*" +
                            "[）)]?" +
                            "\\s*$"
            );

    /**
     * 填空：
     *
     * （ ）
     * ( )
     * ____
     * ＿＿＿＿
     * □
     */
    private static final Pattern BLANK_PATTERN =
            Pattern.compile(
                    "(（\\s*）|\\(\\s*\\)|_{2,}|＿{2,}|□+)"
            );

    /**
     * 页面底部 / 系统 UI。
     */
    private static final Set<String> SYSTEM_TEXTS =
            new HashSet<>();

    static {
        SYSTEM_TEXTS.add("上一题");
        SYSTEM_TEXTS.add("下一题");
        SYSTEM_TEXTS.add("提交");
        SYSTEM_TEXTS.add("交卷");
        SYSTEM_TEXTS.add("确定");
        SYSTEM_TEXTS.add("取消");
        SYSTEM_TEXTS.add("返回");
        SYSTEM_TEXTS.add("加入题集");
        SYSTEM_TEXTS.add("收藏");
        SYSTEM_TEXTS.add("解析");
        SYSTEM_TEXTS.add("查看答案");
    }

    // ============================================================
    // 生命周期
    // ============================================================

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();

        instance = this;

        Log.d(
                TAG,
                "AccessibilityService connected"
        );
    }

    public static QuestionAccessibilityService getInstance() {
        return instance;
    }

    @Override
    public void onAccessibilityEvent(
            android.view.accessibility.AccessibilityEvent event) {

        // 当前采用“浮球点击时主动读取”。
    }

    @Override
    public void onInterrupt() {

        Log.d(
                TAG,
                "AccessibilityService interrupted"
        );
    }

    @Override
    public void onDestroy() {

        instance = null;

        Log.d(
                TAG,
                "AccessibilityService destroyed"
        );

        super.onDestroy();
    }

    // ============================================================
    // 对外入口
    // ============================================================

    public QuestionData getCurrentQuestion() {

        AccessibilityNodeInfo root =
                getRootInActiveWindow();

        if (root == null) {

            Log.w(
                    TAG,
                    "getRootInActiveWindow() == null"
            );

            return null;
        }

        try {

            return parseCurrentQuestion(root);

        } finally {

            try {
                root.recycle();
            } catch (Exception ignored) {
            }
        }
    }

    // ============================================================
    // 页面标题
    // ============================================================

    private boolean isPageTitleText(
            String text) {

        if (TextUtils.isEmpty(text)) {
            return false;
        }

        String value =
                text.trim();

        if (value.contains("模拟题")) {
            return true;
        }

        if (value.contains("应知应会模拟题")) {
            return true;
        }

        if (value.contains("资本计量高级方法迎检宣贯")) {
            return true;
        }

        if (value.length() > 15
                && !value.contains("（")
                && !value.contains("）")
                && !value.contains("(")
                && !value.contains(")")) {

            if (value.contains("普及版")
                    || value.contains("考试")
                    || value.contains("答题")) {

                return true;
            }
        }

        return false;
    }

    // ============================================================
    // 主解析流程
    // ============================================================

    private QuestionData parseCurrentQuestion(
            AccessibilityNodeInfo root) {

        List<UiNode> allNodes =
                new ArrayList<>();

        collectLeafNodes(
                root,
                allNodes
        );

        if (allNodes.isEmpty()) {

            Log.w(
                    TAG,
                    "No leaf nodes found"
            );

            return null;
        }

        // --------------------------------------------------------
        // 1. 按屏幕位置排序
        // --------------------------------------------------------

        sortNodes(allNodes);

        // --------------------------------------------------------
        // 2. 找到所有“第 X 题”
        // --------------------------------------------------------

        List<UiNode> questionHeaders =
                findQuestionHeaders(allNodes);

        if (questionHeaders.isEmpty()) {

            Log.w(
                    TAG,
                    "No question header found"
            );

            return fallbackParse(allNodes);
        }

        // --------------------------------------------------------
        // 3. 找真正可见的 EditText
        // --------------------------------------------------------

        List<UiNode> visibleEditNodes =
                findVisibleEditNodes(root);

        // --------------------------------------------------------
        // 4. 确定当前题号对应的 Header
        // --------------------------------------------------------

        UiNode currentHeader =
                chooseCurrentQuestionHeader(
                        questionHeaders,
                        visibleEditNodes,
                        allNodes
                );

        if (currentHeader == null) {

            Log.w(
                    TAG,
                    "Cannot determine current question header"
            );

            return fallbackParse(allNodes);
        }

        // --------------------------------------------------------
        // 5. 确定当前题目区域
        // --------------------------------------------------------

        int regionTop =
                currentHeader.bounds.bottom;

        int regionBottom =
                findQuestionRegionBottom(
                        currentHeader,
                        questionHeaders,
                        allNodes
                );

        if (regionBottom <= regionTop) {

            regionBottom =
                    getScreenHeight(allNodes);
        }

        // --------------------------------------------------------
        // 6. 当前题区域
        // --------------------------------------------------------

        List<UiNode> questionNodes =
                filterNodesInRegion(
                        allNodes,
                        regionTop,
                        regionBottom
                );

        // --------------------------------------------------------
        // 7. QuestionData
        // --------------------------------------------------------

        QuestionData question =
                new QuestionData();

        question.number =
                extractQuestionNumber(
                        currentHeader.text
                );

        // --------------------------------------------------------
        // 8. 题型
        // --------------------------------------------------------

        question.typeText =
                findQuestionType(
                        questionNodes
                );

        // --------------------------------------------------------
        // 9. 当前区域中的真正可见输入框
        // --------------------------------------------------------

        int fillIndex = 0;

        for (UiNode node : visibleEditNodes) {

            if (!intersectsRegion(
                    node.bounds,
                    regionTop,
                    regionBottom)) {

                continue;
            }

            QuestionData.FillInput input =
                    createFillInput(
                            fillIndex,
                            node
                    );

            if (input == null) {
                continue;
            }

            if (!input.visible) {
                continue;
            }

            if (input.bounds.width() <= 0
                    || input.bounds.height() <= 0) {

                continue;
            }

            question.addFillInput(input);

            fillIndex++;
        }

        // --------------------------------------------------------
        // 10. 动态选项
        //
        // 这里非常重要：
        //
        // parseDynamicOptions 不再只是 void，
        // 它会返回“哪些 UiNode 已经属于选项”。
        //
        // 后面的题干提取会直接排除这些节点。
        // --------------------------------------------------------

        Set<UiNode> optionNodes =
                parseDynamicOptions(
                        questionNodes,
                        question
                );

        /*
         * 如果普通叶子节点方式没有识别出选项，
         * 直接从原始 AccessibilityNodeInfo 的
         * clickable option row 中重新解析。
         *
         * 这是当前这个 App 最可靠的兜底。
         */
        if (question.options.isEmpty()
                && isChoiceQuestion(question)) {

            Log.d(
                    TAG,
                    "NORMAL OPTION PARSE FAILED, TRY ACCESSIBILITY ROW"
            );

            parseOptionsFromAccessibilityRows(
                    root,
                    regionTop,
                    regionBottom,
                    question,
                    questionNodes,
                    optionNodes
            );
        }


        // --------------------------------------------------------
        // 11. 题干
        // --------------------------------------------------------

        List<UiNode> stemNodes =
                new ArrayList<>();

        boolean optionAreaStarted = false;

        for (UiNode node : questionNodes) {

            String text =
                    node.text == null
                            ? ""
                            : node.text.trim();

            if (text.isEmpty()) {
                continue;
            }

            // 系统按钮
            if (isSystemText(text)) {
                continue;
            }

            // 页面标题
            if (isPageTitleText(text)) {
                continue;
            }

            // 题型
            if (QUESTION_TYPE_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            // 题号
            if (QUESTION_NUMBER_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            // ----------------------------------------------------
            // 已经确认属于选项的节点
            // ----------------------------------------------------

            if (optionNodes.contains(node)) {

                optionAreaStarted = true;

                continue;
            }

            // ----------------------------------------------------
            // A/B/C/D 标签
            // ----------------------------------------------------

            if (isOptionNode(text)) {

                optionAreaStarted = true;

                continue;
            }

            /*
             * 如果已经进入选项区域，
             * 后面的普通文本不要再放进题干。
             *
             * 这样即使第一项的 A. 标签漏掉，
             * 只要选项解析已经通过空间关系识别出了
             * 第一项正文，也不会污染 stem。
             */
            if (optionAreaStarted) {
                continue;
            }

            stemNodes.add(node);
        }

        String stem =
                joinVisualText(stemNodes);

        // --------------------------------------------------------
        // 12. 填空题处理
        // --------------------------------------------------------

        if (question.isFillQuestion()) {

            int textBlankCount =
                    countBlankMarkers(stem);

            if (textBlankCount == 0
                    && !question.fillInputs.isEmpty()) {

                stem = appendBlankMarkers(
                        stem,
                        question.fillInputs.size()
                );
            }

            question.stem =
                    stem.trim();

            question.rawStem =
                    removeBlankMarkers(
                            question.stem
                    ).trim();

            question.blankCount =
                    Math.max(
                            countBlankMarkers(
                                    question.stem
                            ),
                            question.fillInputs.size()
                    );

        } else {

            question.stem =
                    stem.trim();

            question.rawStem =
                    question.stem;

            question.blankCount = 0;
        }

        // --------------------------------------------------------
        // 13. 如果题干为空，备用解析
        // --------------------------------------------------------

        if (TextUtils.isEmpty(
                question.stem)) {

            question.stem =
                    fallbackStem(
                            questionNodes,
                            optionNodes
                    );

            question.rawStem =
                    question.stem;
        }

        // --------------------------------------------------------
        // 14. 输出日志
        // --------------------------------------------------------

        Log.d(
                TAG,
                "=============================="
        );

        Log.d(
                TAG,
                "CURRENT QUESTION"
        );

        Log.d(
                TAG,
                "number = " + question.number
        );

        Log.d(
                TAG,
                "type = " + question.typeText
        );

        Log.d(
                TAG,
                "regionTop = " + regionTop
        );

        Log.d(
                TAG,
                "regionBottom = " + regionBottom
        );

        Log.d(
                TAG,
                "stem = " + question.stem
        );

        Log.d(
                TAG,
                "rawStem = " + question.rawStem
        );

        Log.d(
                TAG,
                "blankCount = " + question.blankCount
        );

        Log.d(
                TAG,
                "options = " + question.options
        );

        Log.d(
                TAG,
                "fillInputs = " + question.fillInputs
        );

        Log.d(
                TAG,
                "=============================="
        );

        if (!question.isValid()) {

            Log.w(
                    TAG,
                    "QuestionData is invalid"
            );

            return null;
        }

        return question;
    }
    private boolean isChoiceQuestion(
            QuestionData question) {

        if (question == null) {
            return false;
        }

        String type =
                question.typeText == null
                        ? ""
                        : question.typeText;

        return type.contains("单选题")
                || type.contains("多选题");
    }
    // ============================================================
// Accessibility 原始选项行解析
// ============================================================

    private void parseOptionsFromAccessibilityRows(
            AccessibilityNodeInfo root,
            int regionTop,
            int regionBottom,
            QuestionData question,
            List<UiNode> questionNodes,
            Set<UiNode> optionNodes) {

        if (root == null
                || question == null) {

            return;
        }

        List<OptionRow> rows =
                new ArrayList<>();

        collectOptionRows(
                root,
                regionTop,
                regionBottom,
                rows
        );

        if (rows.isEmpty()) {

            Log.d(
                    TAG,
                    "ACCESSIBILITY OPTION ROW = NONE"
            );

            return;
        }

        // --------------------------------------------------------
        // 去重
        // --------------------------------------------------------

        Collections.sort(
                rows,
                new Comparator<OptionRow>() {
                    @Override
                    public int compare(
                            OptionRow a,
                            OptionRow b) {

                        return Integer.compare(
                                a.bounds.top,
                                b.bounds.top
                        );
                    }
                }
        );

        List<OptionRow> uniqueRows =
                new ArrayList<>();

        for (OptionRow row : rows) {

            boolean duplicated = false;

            for (OptionRow old : uniqueRows) {

                if (sameBounds(
                        old.bounds,
                        row.bounds)) {

                    duplicated = true;

                    break;
                }

                /*
                 * 页面有时候会同时暴露：
                 *
                 * 父 clickable View
                 * 子 clickable View
                 *
                 * bounds 高度非常接近。
                 */
                if (Math.abs(
                        old.bounds.top
                                - row.bounds.top
                ) < 15
                        && Math.abs(
                        old.bounds.bottom
                                - row.bounds.bottom
                ) < 15) {

                    duplicated = true;

                    break;
                }
            }

            if (!duplicated) {
                uniqueRows.add(row);
            }
        }

        Log.d(
                TAG,
                "ACCESSIBILITY OPTION ROW COUNT = "
                        + uniqueRows.size()
        );

        // --------------------------------------------------------
        // 输出原始识别结果
        // --------------------------------------------------------

        for (OptionRow row : uniqueRows) {

            Log.d(
                    TAG,
                    "ACCESSIBILITY OPTION ROW: "
                            + row.bounds
                            + " label="
                            + row.label
                            + " text="
                            + row.text
            );
        }

        /*
         * 只有至少 2 个选项时才接受这个结果。
         *
         * 单个 clickable 大块不能冒充选项。
         */
        if (uniqueRows.size() < 2) {

            Log.d(
                    TAG,
                    "ACCESSIBILITY OPTION ROW TOO FEW"
            );

            return;
        }

        // --------------------------------------------------------
        // 判断有没有明确的 A/B/C/D
        // --------------------------------------------------------

        boolean hasExplicitKeys = false;

        for (OptionRow row : uniqueRows) {

            if (row.label != null
                    && !row.label.isEmpty()) {

                hasExplicitKeys = true;

                break;
            }
        }

        // --------------------------------------------------------
        // 写入 QuestionData
        // --------------------------------------------------------

        for (int i = 0;
             i < uniqueRows.size();
             i++) {

            OptionRow row =
                    uniqueRows.get(i);

            String key;

            if (hasExplicitKeys
                    && row.label != null
                    && !row.label.isEmpty()) {

                key =
                        row.label.toUpperCase(
                                Locale.US
                        );

            } else {

                /*
                 * 如果页面没有暴露 A/B/C/D 标签，
                 * 按视觉上下顺序赋值。
                 */
                key =
                        optionKeyFromOrder(i);
            }

            if (TextUtils.isEmpty(row.text)) {
                continue;
            }

            saveOption(
                    question,
                    key,
                    row.text,
                    row.bounds
            );

            /*
             * 把已经确认的选项正文，
             * 从 stem 候选节点里标记掉。
             */
            markMatchingOptionNode(
                    questionNodes,
                    optionNodes,
                    row.text
            );

            Log.d(
                    TAG,
                    "ACCESSIBILITY OPTION FINAL: "
                            + key
                            + " = "
                            + row.text
            );
        }
    }
    private void collectOptionRows(
            AccessibilityNodeInfo node,
            int regionTop,
            int regionBottom,
            List<OptionRow> result) {

        if (node == null) {
            return;
        }

        try {

            Rect bounds =
                    new Rect();

            node.getBoundsInScreen(bounds);

            /*
             * 必须在当前题区域内。
             */
            if (bounds.bottom <= regionTop
                    || bounds.top >= regionBottom) {

                // 但是子节点可能跨区域，
                // 所以不能直接 return，
                // 继续向下找。
            }

            /*
             * 当前节点是否可能是“选项行”。
             */
            if (isLikelyOptionContainer(
                    node,
                    bounds,
                    regionTop,
                    regionBottom)) {

                OptionRow row =
                        extractOptionRow(
                                node,
                                bounds
                        );

                if (row != null
                        && !TextUtils.isEmpty(row.text)) {

                    result.add(row);

                    /*
                     * 当前这个 clickable View 已经是完整选项行，
                     * 再往下遍历很容易重复。
                     *
                     * 但仍然继续遍历，
                     * 因为某些页面存在嵌套 clickable。
                     */
                }
            }

            int childCount =
                    node.getChildCount();

            for (int i = 0;
                 i < childCount;
                 i++) {

                AccessibilityNodeInfo child =
                        node.getChild(i);

                if (child == null) {
                    continue;
                }

                collectOptionRows(
                        child,
                        regionTop,
                        regionBottom,
                        result
                );
            }

        } catch (Exception e) {

            Log.e(
                    TAG,
                    "collectOptionRows error",
                    e
            );
        }
    }
    private boolean isLikelyOptionContainer(
            AccessibilityNodeInfo node,
            Rect bounds,
            int regionTop,
            int regionBottom) {

        if (node == null
                || bounds == null) {

            return false;
        }

        /*
         * 必须在当前题区域中。
         */
        if (bounds.bottom <= regionTop
                || bounds.top >= regionBottom) {

            return false;
        }

        /*
         * 必须 clickable。
         *
         * 你这个页面真正的选项就是 clickable View。
         */
        if (!node.isClickable()) {
            return false;
        }

        int screenWidth =
                getResources()
                        .getDisplayMetrics()
                        .widthPixels;

        int width =
                bounds.width();

        int height =
                bounds.height();

        /*
         * 你的实际页面：
         *
         * option row ≈ 90 ~ 990
         *
         * 所以宽度一般超过屏幕 70%。
         */
        if (width < screenWidth * 0.70f) {
            return false;
        }

        /*
         * 排除整个页面 swiper-container。
         */
        if (height < 60) {
            return false;
        }

        if (height > 260) {
            return false;
        }

        /*
         * 排除横跨很多区域的大容器。
         */
        if (height > screenWidth * 0.30f) {
            return false;
        }

        return true;
    }
    private OptionRow extractOptionRow(
            AccessibilityNodeInfo rowNode,
            Rect rowBounds) {

        if (rowNode == null
                || rowBounds == null) {

            return null;
        }

        List<DescText> descendants =
                new ArrayList<>();

        collectDescendantTexts(
                rowNode,
                descendants
        );

        if (descendants.isEmpty()) {
            return null;
        }

        String explicitLabel = null;

        List<DescText> textNodes =
                new ArrayList<>();

        for (DescText item :
                descendants) {

            if (item == null
                    || TextUtils.isEmpty(
                    item.text)) {

                continue;
            }

            String text =
                    item.text.trim();

            /*
             * 找 A/B/C/D 标签。
             */
            Matcher only =
                    OPTION_ONLY_PATTERN.matcher(
                            text
                    );

            if (only.matches()) {

                explicitLabel =
                        only.group(1)
                                .toUpperCase(
                                        Locale.US
                                );

                continue;
            }

            /*
             * 某些节点是 A.正文 一体化。
             */
            Matcher full =
                    OPTION_PATTERN.matcher(
                            text
                    );

            if (full.matches()) {

                explicitLabel =
                        full.group(1)
                                .toUpperCase(
                                        Locale.US
                                );

                String body =
                        full.group(2) == null
                                ? ""
                                : full.group(2).trim();

                if (!body.isEmpty()) {

                    DescText bodyItem =
                            new DescText();

                    bodyItem.text = body;

                    bodyItem.bounds =
                            new Rect(
                                    item.bounds
                            );

                    textNodes.add(
                            bodyItem
                    );
                }

                continue;
            }

            /*
             * 排除系统文本。
             */
            if (isSystemText(text)) {
                continue;
            }

            /*
             * 排除题型/题号。
             */
            if (QUESTION_TYPE_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            if (QUESTION_NUMBER_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            /*
             * 这里就是实际选项正文。
             */
            textNodes.add(item);
        }

        if (textNodes.isEmpty()) {
            return null;
        }

        /*
         * 按视觉顺序排序。
         */
        Collections.sort(
                textNodes,
                new Comparator<DescText>() {
                    @Override
                    public int compare(
                            DescText a,
                            DescText b) {

                        int top =
                                Integer.compare(
                                        a.bounds.top,
                                        b.bounds.top
                                );

                        if (top != 0) {
                            return top;
                        }

                        return Integer.compare(
                                a.bounds.left,
                                b.bounds.left
                        );
                    }
                }
        );

        /*
         * 拼接正文。
         */
        StringBuilder textBuilder =
                new StringBuilder();

        for (DescText item :
                textNodes) {

            String text =
                    item.text == null
                            ? ""
                            : item.text.trim();

            if (text.isEmpty()) {
                continue;
            }

            if (textBuilder.length() > 0) {
                textBuilder.append(" ");
            }

            textBuilder.append(text);
        }

        String finalText =
                textBuilder.toString().trim();

        if (finalText.isEmpty()) {
            return null;
        }

        OptionRow result =
                new OptionRow();

        result.bounds =
                new Rect(rowBounds);

        result.label =
                explicitLabel == null
                        ? ""
                        : explicitLabel;

        result.text =
                finalText;

        return result;
    }
    private void collectDescendantTexts(
            AccessibilityNodeInfo node,
            List<DescText> result) {

        if (node == null) {
            return;
        }

        try {

            String text =
                    getNodeText(node);

            Rect bounds =
                    new Rect();

            node.getBoundsInScreen(
                    bounds
            );

            /*
             * 只保留真正有文字且有面积的节点。
             */
            if (!TextUtils.isEmpty(text)
                    && bounds.width() > 0
                    && bounds.height() > 0) {

                DescText item =
                        new DescText();

                item.text =
                        text.trim();

                item.bounds =
                        new Rect(bounds);

                result.add(item);
            }

            int childCount =
                    node.getChildCount();

            for (int i = 0;
                 i < childCount;
                 i++) {

                AccessibilityNodeInfo child =
                        node.getChild(i);

                if (child != null) {

                    collectDescendantTexts(
                            child,
                            result
                    );
                }
            }

        } catch (Exception e) {

            Log.e(
                    TAG,
                    "collectDescendantTexts error",
                    e
            );
        }
    }
    private void markMatchingOptionNode(
            List<UiNode> questionNodes,
            Set<UiNode> optionNodes,
            String optionText) {

        if (questionNodes == null
                || optionNodes == null
                || TextUtils.isEmpty(optionText)) {

            return;
        }

        String target =
                normalizeForCompare(
                        optionText
                );

        for (UiNode node :
                questionNodes) {

            if (node == null
                    || TextUtils.isEmpty(
                    node.text)) {

                continue;
            }

            String current =
                    normalizeForCompare(
                            node.text
                    );

            /*
             * 完全相等才标记。
             *
             * 这里不允许模糊匹配。
             */
            if (target.equals(current)) {

                optionNodes.add(node);

                Log.d(
                        TAG,
                        "MARK OPTION NODE: "
                                + node.text
                );

                continue;
            }

            /*
             * 有些 Accessibility 文本节点带换行，
             * 做一次去空白后的完全比较。
             */
            String currentNoSpace =
                    current.replaceAll(
                            "\\s+",
                            ""
                    );

            String targetNoSpace =
                    target.replaceAll(
                            "\\s+",
                            ""
                    );

            if (targetNoSpace.equals(
                    currentNoSpace
            )) {

                optionNodes.add(node);

                Log.d(
                        TAG,
                        "MARK OPTION NODE IGNORE SPACE: "
                                + node.text
                );
            }
        }
    }
    private String normalizeForCompare(
            String text) {

        if (text == null) {
            return "";
        }

        return text
                .replace('\u00A0', ' ')
                .replaceAll("\\s+", " ")
                .trim();
    }

    // ============================================================
    // Accessibility Tree
    // ============================================================

    private void collectLeafNodes(
            AccessibilityNodeInfo node,
            List<UiNode> result) {

        if (node == null) {
            return;
        }

        try {

            boolean hasTextualChild = false;

            int childCount =
                    node.getChildCount();

            for (int i = 0;
                 i < childCount;
                 i++) {

                AccessibilityNodeInfo child =
                        node.getChild(i);

                if (child == null) {
                    continue;
                }

                if (hasMeaningfulText(child)) {
                    hasTextualChild = true;
                }

                collectLeafNodes(
                        child,
                        result
                );
            }

            if (!hasTextualChild
                    && node.isVisibleToUser()) {

                String text =
                        getNodeText(node);

                if (!TextUtils.isEmpty(text)) {

                    Rect bounds =
                            new Rect();

                    node.getBoundsInScreen(
                            bounds
                    );

                    if (bounds.width() > 0
                            && bounds.height() > 0) {

                        UiNode uiNode =
                                new UiNode();

                        uiNode.text =
                                text.trim();

                        uiNode.bounds =
                                new Rect(bounds);

                        uiNode.editable =
                                safeIsEditable(node);

                        uiNode.visible =
                                safeIsVisible(node);

                        uiNode.checked =
                                safeIsChecked(node);

                        uiNode.selected =
                                safeIsSelected(node);

                        uiNode.className =
                                getClassName(node);

                        result.add(uiNode);
                    }
                }
            }

        } catch (Exception e) {

            Log.e(
                    TAG,
                    "collectLeafNodes error",
                    e
            );
        }
    }

    private boolean hasMeaningfulText(
            AccessibilityNodeInfo node) {

        if (node == null) {
            return false;
        }

        String text =
                getNodeText(node);

        return !TextUtils.isEmpty(text);
    }

    // ============================================================
    // EditText
    // ============================================================

    private List<UiNode> findVisibleEditNodes(
            AccessibilityNodeInfo root) {

        List<UiNode> result =
                new ArrayList<>();

        collectEditNodes(
                root,
                result
        );

        sortNodes(result);

        List<UiNode> unique =
                new ArrayList<>();

        for (UiNode node : result) {

            boolean duplicated = false;

            for (UiNode old : unique) {

                if (sameBounds(
                        old.bounds,
                        node.bounds)) {

                    duplicated = true;

                    break;
                }
            }

            if (!duplicated) {
                unique.add(node);
            }
        }

        return unique;
    }

    private void collectEditNodes(
            AccessibilityNodeInfo node,
            List<UiNode> result) {

        if (node == null) {
            return;
        }

        try {

            if (isEditableNode(node)) {

                Rect bounds =
                        new Rect();

                node.getBoundsInScreen(
                        bounds
                );

                if (node.isVisibleToUser()
                        && bounds.width() > 0
                        && bounds.height() > 0) {

                    UiNode uiNode =
                            new UiNode();

                    uiNode.text =
                            getNodeText(node);

                    uiNode.bounds =
                            new Rect(bounds);

                    uiNode.editable = true;

                    uiNode.visible = true;

                    uiNode.checked =
                            safeIsChecked(node);

                    uiNode.selected =
                            safeIsSelected(node);

                    uiNode.className =
                            getClassName(node);

                    uiNode.hint =
                            getHint(node);

                    uiNode.contentDescription =
                            getContentDescription(node);

                    result.add(uiNode);
                }
            }

            int count =
                    node.getChildCount();

            for (int i = 0;
                 i < count;
                 i++) {

                AccessibilityNodeInfo child =
                        node.getChild(i);

                if (child != null) {

                    collectEditNodes(
                            child,
                            result
                    );
                }
            }

        } catch (Exception e) {

            Log.e(
                    TAG,
                    "collectEditNodes error",
                    e
            );
        }
    }

    private boolean isEditableNode(
            AccessibilityNodeInfo node) {

        if (node == null) {
            return false;
        }

        try {

            if (node.isEditable()) {
                return true;
            }

            String className =
                    getClassName(node);

            if (className != null) {

                String lower =
                        className.toLowerCase(
                                Locale.US
                        );

                if (lower.contains("edittext")
                        || lower.contains(
                        "textinputedittext")
                        || lower.contains(
                        "appcompatedittext")) {

                    return true;
                }
            }

        } catch (Exception ignored) {
        }

        return false;
    }

    private QuestionData.FillInput createFillInput(
            int index,
            UiNode node) {

        if (node == null) {
            return null;
        }

        QuestionData.FillInput input =
                new QuestionData.FillInput();

        input.index = index;

        input.text =
                node.text == null
                        ? ""
                        : node.text;

        input.hint =
                node.hint == null
                        ? ""
                        : node.hint;

        input.contentDescription =
                node.contentDescription == null
                        ? ""
                        : node.contentDescription;

        input.bounds =
                new Rect(node.bounds);

        input.editable =
                node.editable;

        input.visible =
                node.visible;

        input.className =
                node.className;

        return input;
    }

    // ============================================================
    // 当前题号
    // ============================================================

    private List<UiNode> findQuestionHeaders(
            List<UiNode> nodes) {

        List<UiNode> result =
                new ArrayList<>();

        for (UiNode node : nodes) {

            if (node == null
                    || TextUtils.isEmpty(node.text)) {

                continue;
            }

            Matcher matcher =
                    QUESTION_NUMBER_PATTERN.matcher(
                            node.text
                    );

            if (matcher.find()) {

                result.add(node);
            }
        }

        return result;
    }

    private UiNode chooseCurrentQuestionHeader(
            List<UiNode> headers,
            List<UiNode> editNodes,
            List<UiNode> allNodes) {

        // --------------------------------------------------------
        // 1. FillInput anchor
        // --------------------------------------------------------

        if (!editNodes.isEmpty()) {

            UiNode best =
                    findNearestHeaderAbove(
                            headers,
                            editNodes.get(0).bounds.top
                    );

            if (best != null) {
                return best;
            }
        }

        // --------------------------------------------------------
        // 2. 已选择节点
        // --------------------------------------------------------

        UiNode selectedNode =
                findSelectedNode(allNodes);

        if (selectedNode != null) {

            UiNode best =
                    findNearestHeaderAbove(
                            headers,
                            selectedNode.bounds.top
                    );

            if (best != null) {
                return best;
            }
        }

        // --------------------------------------------------------
        // 3. 最靠下 Header
        // --------------------------------------------------------

        UiNode best = null;

        for (UiNode header : headers) {

            if (best == null
                    || header.bounds.top
                    > best.bounds.top) {

                best = header;
            }
        }

        return best;
    }

    private UiNode findNearestHeaderAbove(
            List<UiNode> headers,
            int anchorTop) {

        UiNode best = null;

        for (UiNode header : headers) {

            if (header.bounds.bottom
                    <= anchorTop + 30) {

                if (best == null
                        || header.bounds.bottom
                        > best.bounds.bottom) {

                    best = header;
                }
            }
        }

        return best;
    }

    private UiNode findSelectedNode(
            List<UiNode> nodes) {

        for (UiNode node : nodes) {

            if (node.checked
                    || node.selected) {

                return node;
            }
        }

        return null;
    }

    // ============================================================
    // 当前题目区域
    // ============================================================

    private int findQuestionRegionBottom(
            UiNode currentHeader,
            List<UiNode> headers,
            List<UiNode> allNodes) {

        int bottom =
                getScreenHeight(allNodes);

        for (UiNode header : headers) {

            if (header.bounds.top
                    > currentHeader.bounds.bottom + 5) {

                bottom =
                        Math.min(
                                bottom,
                                header.bounds.top
                        );
            }
        }

        for (UiNode node : allNodes) {

            if (node.bounds.top
                    <= currentHeader.bounds.bottom) {

                continue;
            }

            String text =
                    node.text == null
                            ? ""
                            : node.text.trim();

            if (isSystemText(text)) {

                bottom =
                        Math.min(
                                bottom,
                                node.bounds.top
                        );
            }
        }

        return bottom;
    }

    private List<UiNode> filterNodesInRegion(
            List<UiNode> allNodes,
            int top,
            int bottom) {

        List<UiNode> result =
                new ArrayList<>();

        for (UiNode node : allNodes) {

            if (node.bounds.bottom <= top) {
                continue;
            }

            if (node.bounds.top >= bottom) {
                continue;
            }

            result.add(node);
        }

        sortNodes(result);

        return result;
    }

    private boolean intersectsRegion(
            Rect rect,
            int top,
            int bottom) {

        if (rect == null) {
            return false;
        }

        return rect.bottom > top
                && rect.top < bottom;
    }

    // ============================================================
    // 动态选项
    // ============================================================

    /**
     * 新版选项解析。
     *
     * 核心思路：
     *
     * 1. 优先用明确的 A/B/C/D 标签识别。
     * 2. 每个标签只和自己右侧、同一视觉行的正文配对。
     * 3. 如果 A 标签漏了，但 B/C/D 存在：
     *      在 B 标签之前寻找“孤立的选项正文”，
     *      将其补成 A。
     *
     * 绝不做：
     *
     * 土壤开发 -> 土地开发
     *
     * 这种模糊纠错。
     */
    private Set<UiNode> parseDynamicOptions(
            List<UiNode> nodes,
            QuestionData question) {

        Set<UiNode> optionNodes =
                new HashSet<>();

        if (nodes == null
                || nodes.isEmpty()) {

            return optionNodes;
        }

        Map<String, ParsedOption> explicitOptions =
                new LinkedHashMap<>();

        // --------------------------------------------------------
        // 第一阶段：
        // 找明确出现的 A/B/C/D
        // --------------------------------------------------------

        for (int i = 0;
             i < nodes.size();
             i++) {

            UiNode node =
                    nodes.get(i);

            String raw =
                    node.text == null
                            ? ""
                            : node.text.trim();

            if (raw.isEmpty()) {
                continue;
            }

            if (isSystemText(raw)) {
                break;
            }

            // -----------------------------------------------
            // A. 文本与标签在同一个节点
            // -----------------------------------------------

            Matcher fullMatcher =
                    OPTION_PATTERN.matcher(raw);

            if (fullMatcher.matches()) {

                String key =
                        fullMatcher
                                .group(1)
                                .toUpperCase(Locale.US);

                String text =
                        fullMatcher.group(2) == null
                                ? ""
                                : fullMatcher
                                .group(2)
                                .trim();

                ParsedOption parsed =
                        new ParsedOption();

                parsed.key = key;
                parsed.text = text;
                parsed.bounds =
                        new Rect(node.bounds);

                optionNodes.add(node);

                /*
                 * 如果 A. 后面没有正文，
                 * 再从后面找正文。
                 */
                if (text.isEmpty()) {

                    UiNode textNode =
                            findOptionTextAfterLabel(
                                    nodes,
                                    i,
                                    key
                            );

                    if (textNode != null) {

                        parsed.text =
                                textNode.text.trim();

                        parsed.bounds =
                                mergeBounds(
                                        node.bounds,
                                        textNode.bounds
                                );

                        optionNodes.add(
                                textNode
                        );
                    }
                }

                appendContinuationNodes(
                        nodes,
                        i,
                        parsed,
                        optionNodes
                );

                if (!parsed.text.isEmpty()) {

                    explicitOptions.put(
                            key,
                            parsed
                    );

                    Log.d(
                            TAG,
                            "OPTION EXPLICIT "
                                    + key
                                    + " = "
                                    + parsed.text
                    );
                }

                continue;
            }

            // -----------------------------------------------
            // B. 单独一个 A / B / C / D
            // -----------------------------------------------

            Matcher onlyMatcher =
                    OPTION_ONLY_PATTERN.matcher(raw);

            if (onlyMatcher.matches()) {

                String key =
                        onlyMatcher
                                .group(1)
                                .toUpperCase(Locale.US);

                ParsedOption parsed =
                        new ParsedOption();

                parsed.key = key;
                parsed.bounds =
                        new Rect(node.bounds);

                optionNodes.add(node);

                UiNode textNode =
                        findOptionTextAfterLabel(
                                nodes,
                                i,
                                key
                        );

                if (textNode != null) {

                    parsed.text =
                            textNode.text.trim();

                    parsed.bounds =
                            mergeBounds(
                                    node.bounds,
                                    textNode.bounds
                            );

                    optionNodes.add(
                            textNode
                    );

                    appendContinuationNodes(
                            nodes,
                            i,
                            parsed,
                            optionNodes
                    );
                }

                if (!TextUtils.isEmpty(
                        parsed.text)) {

                    explicitOptions.put(
                            key,
                            parsed
                    );

                    Log.d(
                            TAG,
                            "OPTION EXPLICIT "
                                    + key
                                    + " = "
                                    + parsed.text
                    );
                }
            }
        }

        // --------------------------------------------------------
        // 第二阶段：
        // 如果第一个明确标签不是 A，
        // 尝试补齐前面的缺失选项。
        //
        // 例如：
        //
        // A.                <-- Accessibility 漏掉
        // 房地产的开发、销售或出租
        // B.
        // 土地整理
        // C.
        // 土地开发
        // D.
        // 土地储备
        //
        // 最终：
        // A = 房地产的开发、销售或出租
        // B = 土地整理
        // C = 土地开发
        // D = 土地储备
        // --------------------------------------------------------

        fillMissingLeadingOptions(
                nodes,
                explicitOptions,
                optionNodes
        );

        // --------------------------------------------------------
        // 第三阶段：
        // 写入 QuestionData
        // --------------------------------------------------------

        List<ParsedOption> finalOptions =
                new ArrayList<>(
                        explicitOptions.values()
                );

        Collections.sort(
                finalOptions,
                new Comparator<ParsedOption>() {
                    @Override
                    public int compare(
                            ParsedOption a,
                            ParsedOption b) {

                        return Integer.compare(
                                optionKeyOrder(a.key),
                                optionKeyOrder(b.key)
                        );
                    }
                }
        );

        for (ParsedOption option :
                finalOptions) {

            if (option == null
                    || TextUtils.isEmpty(
                    option.key)
                    || TextUtils.isEmpty(
                    option.text)) {

                continue;
            }

            saveOption(
                    question,
                    option.key,
                    option.text,
                    option.bounds
            );

            Log.d(
                    TAG,
                    "OPTION FINAL "
                            + option.key
                            + " = "
                            + option.text
            );
        }

        return optionNodes;
    }

    /**
     * 找标签右侧的正文。
     */
    private UiNode findOptionTextAfterLabel(
            List<UiNode> nodes,
            int labelIndex,
            String key) {

        if (nodes == null
                || labelIndex < 0
                || labelIndex >= nodes.size()) {

            return null;
        }

        UiNode label =
                nodes.get(labelIndex);

        if (label == null
                || label.bounds == null) {

            return null;
        }

        UiNode best = null;
        double bestScore =
                Double.MAX_VALUE;

        for (int j = labelIndex + 1;
             j < nodes.size();
             j++) {

            UiNode candidate =
                    nodes.get(j);

            if (candidate == null
                    || candidate.bounds == null) {

                continue;
            }

            String text =
                    candidate.text == null
                            ? ""
                            : candidate.text.trim();

            if (text.isEmpty()) {
                continue;
            }

            /*
             * 遇到下一个选项标签，
             * 当前标签的正文已经不存在了。
             */
            if (isOptionNode(text)) {
                break;
            }

            if (isSystemText(text)) {
                break;
            }

            if (QUESTION_TYPE_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            if (QUESTION_NUMBER_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            /*
             * 正文必须在标签右侧。
             */
            if (candidate.bounds.left
                    < label.bounds.left) {

                continue;
            }

            /*
             * 不允许跑到很远的下一块区域。
             */
            if (candidate.bounds.top
                    > label.bounds.bottom + 260) {

                break;
            }

            /*
             * 垂直方向必须大致同一选项行。
             */
            int overlapTop =
                    Math.max(
                            label.bounds.top,
                            candidate.bounds.top
                    );

            int overlapBottom =
                    Math.min(
                            label.bounds.bottom,
                            candidate.bounds.bottom
                    );

            int overlap =
                    overlapBottom
                            - overlapTop;

            float labelCenter =
                    (label.bounds.top
                            + label.bounds.bottom)
                            / 2.0f;

            float candidateCenter =
                    (candidate.bounds.top
                            + candidate.bounds.bottom)
                            / 2.0f;

            float centerDistance =
                    Math.abs(
                            labelCenter
                                    - candidateCenter
                    );

            /*
             * 当前页面普通选项：
             * 标签和正文一般中心点相差很小。
             *
             * 对多行文本保留更大的容忍。
             */
            if (overlap <= 0
                    && centerDistance > 120) {

                continue;
            }

            double horizontalDistance =
                    Math.abs(
                            candidate.bounds.left
                                    - label.bounds.right
                    );

            double score =
                    centerDistance
                            + horizontalDistance
                            * 0.01;

            if (score < bestScore) {

                bestScore = score;
                best = candidate;
            }
        }

        if (best != null) {

            Log.d(
                    TAG,
                    "OPTION LABEL MATCH "
                            + key
                            + " -> "
                            + best.text
            );
        }

        return best;
    }

    /**
     * 拼接一个多行选项的后续文本。
     *
     * 例如：
     *
     * A.
     * 房地产的开发、
     * 销售或出租
     *
     * 仍然视作同一个选项。
     */
    private void appendContinuationNodes(
            List<UiNode> nodes,
            int labelIndex,
            ParsedOption option,
            Set<UiNode> optionNodes) {

        if (nodes == null
                || option == null
                || TextUtils.isEmpty(
                option.text)) {

            return;
        }

        Rect baseBounds =
                option.bounds == null
                        ? null
                        : new Rect(option.bounds);

        if (baseBounds == null) {
            return;
        }

        int labelBottom =
                baseBounds.bottom;

        String baseText =
                option.text.trim();

        for (int i = labelIndex + 1;
             i < nodes.size();
             i++) {

            UiNode node =
                    nodes.get(i);

            if (node == null
                    || node.bounds == null) {

                continue;
            }

            String text =
                    node.text == null
                            ? ""
                            : node.text.trim();

            if (text.isEmpty()) {
                continue;
            }

            /*
             * 下一个选项开始。
             */
            if (isOptionNode(text)) {
                break;
            }

            /*
             * 系统区域。
             */
            if (isSystemText(text)) {
                break;
            }

            if (QUESTION_NUMBER_PATTERN
                    .matcher(text)
                    .find()) {

                break;
            }

            if (QUESTION_TYPE_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            /*
             * 太远了，不属于当前选项。
             */
            if (node.bounds.top
                    > labelBottom + 260) {

                break;
            }

            /*
             * 多行正文一般和首行左右位置接近。
             */
            if (node.bounds.left
                    < baseBounds.left - 20) {

                continue;
            }

            int centerA =
                    (baseBounds.top
                            + baseBounds.bottom)
                            / 2;

            int centerB =
                    (node.bounds.top
                            + node.bounds.bottom)
                            / 2;

            if (Math.abs(
                    centerA - centerB
            ) > 180) {

                /*
                 * 可能是下一块题干/其它正文。
                 */
                continue;
            }

            /*
             * 如果是非常明显的下一行普通文字，
             * 拼进当前选项。
             */
            option.text =
                    option.text.trim()
                            + " "
                            + text;

            option.bounds =
                    mergeBounds(
                            option.bounds,
                            node.bounds
                    );

            optionNodes.add(node);

            Log.d(
                    TAG,
                    "OPTION CONTINUATION "
                            + option.key
                            + " += "
                            + text
            );
        }
    }

    /**
     * 补齐开头缺失的 A/B/C。
     *
     * 当前最重要的场景：
     *
     * Accessibility 返回：
     *
     * B.
     * 土地整理
     *
     * C.
     * 土地开发
     *
     * D.
     * 土地储备
     *
     * 但 A. 标签丢失。
     *
     * 页面实际上还有：
     *
     * 房地产的开发、销售或出租
     *
     * 所以这里把这个“孤立正文”补成 A。
     */
    private void fillMissingLeadingOptions(
            List<UiNode> nodes,
            Map<String, ParsedOption> explicitOptions,
            Set<UiNode> optionNodes) {

        if (nodes == null
                || nodes.isEmpty()
                || explicitOptions == null
                || explicitOptions.isEmpty()) {

            return;
        }

        ParsedOption firstExplicit =
                findFirstExplicitOption(
                        explicitOptions
                );

        if (firstExplicit == null) {
            return;
        }

        int firstExplicitOrder =
                optionKeyOrder(
                        firstExplicit.key
                );

        /*
         * 第一个已经是 A，不需要补。
         */
        if (firstExplicitOrder <= 0) {
            return;
        }

        int missingCount =
                firstExplicitOrder;

        if (missingCount <= 0) {
            return;
        }

        /*
         * 找第一个明确选项在 nodes 中的位置。
         */
        int firstLabelIndex =
                findNodeIndexForOptionKey(
                        nodes,
                        firstExplicit.key
                );

        if (firstLabelIndex < 0) {
            return;
        }

        UiNode firstLabel =
                nodes.get(firstLabelIndex);

        if (firstLabel == null
                || firstLabel.bounds == null) {

            return;
        }

        /*
         * 找第一个显式标签之前的“疑似孤立选项正文”。
         */
        List<UiNode> candidates =
                new ArrayList<>();

        for (int i = 0;
             i < firstLabelIndex;
             i++) {

            UiNode node =
                    nodes.get(i);

            if (node == null
                    || node.bounds == null) {

                continue;
            }

            String text =
                    node.text == null
                            ? ""
                            : node.text.trim();

            if (text.isEmpty()) {
                continue;
            }

            if (isSystemText(text)) {
                continue;
            }

            if (isPageTitleText(text)) {
                continue;
            }

            if (isOptionNode(text)) {
                continue;
            }

            if (QUESTION_TYPE_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            if (QUESTION_NUMBER_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            /*
             * 必须在第一个明确选项上面不远处。
             */
            if (node.bounds.bottom
                    > firstLabel.bounds.top) {

                continue;
            }

            if (firstLabel.bounds.top
                    - node.bounds.bottom
                    > 220) {

                continue;
            }

            /*
             * 普通题干从 x≈90 开始，
             * 选项正文通常从 x≈180 开始。
             *
             * 因此候选正文至少应该与标签
             * 大致处于同一水平区域。
             */
            if (node.bounds.left
                    < firstLabel.bounds.left - 25) {

                continue;
            }

            /*
             * 宽度太小的文字通常不是选项正文。
             */
            if (node.bounds.width() < 120) {

                continue;
            }

            candidates.add(node);
        }

        if (candidates.isEmpty()) {
            return;
        }

        sortNodes(candidates);

        /*
         * 只取最后 missingCount 个。
         *
         * 因为最靠近 B 标签的才是
         * B 前面缺失的选项。
         */
        int start =
                Math.max(
                        0,
                        candidates.size()
                                - missingCount
                );

        List<UiNode> selected =
                new ArrayList<>(
                        candidates.subList(
                                start,
                                candidates.size()
                        )
                );

        if (selected.size()
                < missingCount) {

            return;
        }

        /*
         * 例如：
         *
         * firstExplicit = B
         *
         * selected：
         * [房地产的开发、销售或出租]
         *
         * -> A
         */
        for (int i = 0;
             i < selected.size();
             i++) {

            UiNode node =
                    selected.get(i);

            String key =
                    optionKeyFromOrder(
                            i
                    );

            if (explicitOptions.containsKey(
                    key)) {

                continue;
            }

            ParsedOption parsed =
                    new ParsedOption();

            parsed.key = key;

            parsed.text =
                    node.text == null
                            ? ""
                            : node.text.trim();

            parsed.bounds =
                    new Rect(node.bounds);

            explicitOptions.put(
                    key,
                    parsed
            );

            optionNodes.add(node);

            Log.d(
                    TAG,
                    "OPTION INFERRED "
                            + key
                            + " = "
                            + parsed.text
                            + " (missing label)"
            );
        }
    }

    private ParsedOption findFirstExplicitOption(
            Map<String, ParsedOption> options) {

        ParsedOption best = null;

        for (ParsedOption option :
                options.values()) {

            if (option == null
                    || TextUtils.isEmpty(
                    option.key)) {

                continue;
            }

            if (best == null
                    || optionKeyOrder(option.key)
                    < optionKeyOrder(best.key)) {

                best = option;
            }
        }

        return best;
    }

    private int findNodeIndexForOptionKey(
            List<UiNode> nodes,
            String key) {

        if (nodes == null
                || key == null) {

            return -1;
        }

        for (int i = 0;
             i < nodes.size();
             i++) {

            String text =
                    nodes.get(i).text == null
                            ? ""
                            : nodes.get(i).text.trim();

            Matcher matcher =
                    OPTION_PATTERN.matcher(text);

            if (matcher.matches()) {

                String parsed =
                        matcher.group(1)
                                .toUpperCase(
                                        Locale.US
                                );

                if (key.equals(parsed)) {
                    return i;
                }
            }

            Matcher only =
                    OPTION_ONLY_PATTERN
                            .matcher(text);

            if (only.matches()) {

                String parsed =
                        only.group(1)
                                .toUpperCase(
                                        Locale.US
                                );

                if (key.equals(parsed)) {
                    return i;
                }
            }
        }

        return -1;
    }

    private int optionKeyOrder(
            String key) {

        if (key == null
                || key.isEmpty()) {

            return 99;
        }

        char c =
                Character.toUpperCase(
                        key.charAt(0)
                );

        if (c < 'A'
                || c > 'L') {

            return 99;
        }

        return c - 'A';
    }

    private String optionKeyFromOrder(
            int order) {

        if (order < 0
                || order >= 12) {

            return "";
        }

        return String.valueOf(
                (char) ('A' + order)
        );
    }

    private Rect mergeBounds(
            Rect a,
            Rect b) {

        if (a == null
                && b == null) {

            return new Rect();
        }

        if (a == null) {
            return new Rect(b);
        }

        if (b == null) {
            return new Rect(a);
        }

        Rect result =
                new Rect(a);

        result.union(b);

        return result;
    }

    private void saveOption(
            QuestionData question,
            String key,
            String text,
            Rect bounds) {

        if (key == null
                || key.trim().isEmpty()) {

            return;
        }

        text =
                text == null
                        ? ""
                        : text.trim();

        if (text.isEmpty()) {
            return;
        }

        question.addOption(
                key,
                text,
                bounds
        );
    }

    private boolean isOptionNode(
            String text) {

        if (text == null
                || text.trim().isEmpty()) {

            return false;
        }

        return OPTION_PATTERN
                .matcher(text.trim())
                .matches()
                || OPTION_ONLY_PATTERN
                .matcher(text.trim())
                .matches();
    }

    // ============================================================
    // 题型
    // ============================================================

    private String findQuestionType(
            List<UiNode> nodes) {

        for (UiNode node : nodes) {

            if (node == null
                    || TextUtils.isEmpty(node.text)) {

                continue;
            }

            Matcher matcher =
                    QUESTION_TYPE_PATTERN.matcher(
                            node.text
                    );

            if (matcher.find()) {

                return matcher.group(1);
            }
        }

        return "";
    }

    // ============================================================
    // 填空
    // ============================================================

    private int countBlankMarkers(
            String text) {

        if (TextUtils.isEmpty(text)) {
            return 0;
        }

        Matcher matcher =
                BLANK_PATTERN.matcher(text);

        int count = 0;

        while (matcher.find()) {
            count++;
        }

        return count;
    }

    private String appendBlankMarkers(
            String stem,
            int count) {

        if (count <= 0) {
            return stem;
        }

        StringBuilder sb =
                new StringBuilder(
                        stem == null
                                ? ""
                                : stem.trim()
                );

        for (int i = 0;
             i < count;
             i++) {

            if (sb.length() > 0) {
                sb.append(" ");
            }

            sb.append("（ ）");
        }

        return sb.toString();
    }

    private String removeBlankMarkers(
            String text) {

        if (TextUtils.isEmpty(text)) {
            return "";
        }

        return BLANK_PATTERN
                .matcher(text)
                .replaceAll("");
    }

    // ============================================================
    // 文本
    // ============================================================

    private String fallbackStem(
            List<UiNode> nodes,
            Set<UiNode> optionNodes) {

        List<UiNode> candidates =
                new ArrayList<>();

        for (UiNode node : nodes) {

            if (optionNodes != null
                    && optionNodes.contains(node)) {

                continue;
            }

            String text =
                    node.text == null
                            ? ""
                            : node.text.trim();

            if (text.isEmpty()) {
                continue;
            }

            if (isSystemText(text)) {
                continue;
            }

            if (isOptionNode(text)) {
                continue;
            }

            if (QUESTION_TYPE_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            if (QUESTION_NUMBER_PATTERN
                    .matcher(text)
                    .find()) {

                continue;
            }

            candidates.add(node);
        }

        return joinVisualText(
                candidates
        ).trim();
    }

    private String joinVisualText(
            List<UiNode> nodes) {

        if (nodes == null
                || nodes.isEmpty()) {

            return "";
        }

        sortNodes(nodes);

        StringBuilder sb =
                new StringBuilder();

        UiNode previous = null;

        for (UiNode node : nodes) {

            String text =
                    node.text == null
                            ? ""
                            : node.text.trim();

            if (text.isEmpty()) {
                continue;
            }

            if (sb.length() > 0
                    && previous != null) {

                if (sameLine(
                        previous.bounds,
                        node.bounds)) {

                    sb.append(" ");

                } else {

                    sb.append("\n");
                }
            }

            sb.append(text);

            previous = node;
        }

        return sb.toString().trim();
    }

    // ============================================================
    // 系统 UI
    // ============================================================

    private boolean isSystemText(
            String text) {

        if (text == null) {
            return true;
        }

        String value =
                text.trim();

        if (value.isEmpty()) {
            return true;
        }

        if (SYSTEM_TEXTS.contains(value)) {
            return true;
        }

        if (value.matches(
                "\\d{1,2}:\\d{2}:\\d{2}"
        )) {

            return true;
        }

        if (value.matches(
                "\\d+\\s*/\\s*\\d+"
        )) {

            return true;
        }

        String lower =
                value.toLowerCase(Locale.US);

        return lower.contains("答题卡")
                || lower.contains("考试详情")
                || lower.contains("本场考试结束")
                || lower.contains("倒计时");
    }

    // ============================================================
    // Accessibility 属性
    // ============================================================

    private String getNodeText(
            AccessibilityNodeInfo node) {

        if (node == null) {
            return "";
        }

        try {

            CharSequence text =
                    node.getText();

            if (text != null
                    && text.length() > 0) {

                return text.toString();
            }

            CharSequence desc =
                    node.getContentDescription();

            if (desc != null
                    && desc.length() > 0) {

                return desc.toString();
            }

        } catch (Exception ignored) {
        }

        return "";
    }

    private String getClassName(
            AccessibilityNodeInfo node) {

        try {

            CharSequence className =
                    node.getClassName();

            return className == null
                    ? ""
                    : className.toString();

        } catch (Exception e) {

            return "";
        }
    }

    private String getHint(
            AccessibilityNodeInfo node) {

        try {

            CharSequence hint =
                    node.getHintText();

            return hint == null
                    ? ""
                    : hint.toString();

        } catch (Exception e) {

            return "";
        }
    }

    private String getContentDescription(
            AccessibilityNodeInfo node) {

        try {

            CharSequence description =
                    node.getContentDescription();

            return description == null
                    ? ""
                    : description.toString();

        } catch (Exception e) {

            return "";
        }
    }

    private boolean safeIsEditable(
            AccessibilityNodeInfo node) {

        try {
            return node.isEditable();
        } catch (Exception e) {
            return false;
        }
    }

    private boolean safeIsVisible(
            AccessibilityNodeInfo node) {

        try {
            return node.isVisibleToUser();
        } catch (Exception e) {
            return false;
        }
    }

    private boolean safeIsChecked(
            AccessibilityNodeInfo node) {

        try {
            return node.isChecked();
        } catch (Exception e) {
            return false;
        }
    }

    private boolean safeIsSelected(
            AccessibilityNodeInfo node) {

        try {
            return node.isSelected();
        } catch (Exception e) {
            return false;
        }
    }

    // ============================================================
    // 几何
    // ============================================================

    private void sortNodes(
            List<UiNode> nodes) {

        Collections.sort(
                nodes,
                new Comparator<UiNode>() {

                    @Override
                    public int compare(
                            UiNode a,
                            UiNode b) {

                        int top =
                                Integer.compare(
                                        a.bounds.top,
                                        b.bounds.top
                                );

                        if (top != 0) {
                            return top;
                        }

                        return Integer.compare(
                                a.bounds.left,
                                b.bounds.left
                        );
                    }
                }
        );
    }

    private boolean sameLine(
            Rect a,
            Rect b) {

        if (a == null || b == null) {
            return false;
        }

        int centerA =
                (a.top + a.bottom) / 2;

        int centerB =
                (b.top + b.bottom) / 2;

        int tolerance =
                Math.max(
                        18,
                        Math.min(
                                Math.max(a.height(), 1),
                                Math.max(b.height(), 1)
                        )
                );

        return Math.abs(
                centerA - centerB
        ) <= tolerance;
    }

    private boolean sameBounds(
            Rect a,
            Rect b) {

        if (a == null || b == null) {
            return false;
        }

        return a.left == b.left
                && a.top == b.top
                && a.right == b.right
                && a.bottom == b.bottom;
    }

    private int getScreenHeight(
            List<UiNode> nodes) {

        int bottom = 0;

        for (UiNode node : nodes) {

            if (node.bounds.bottom > bottom) {
                bottom = node.bounds.bottom;
            }
        }

        return bottom + 20;
    }

    private int extractQuestionNumber(
            String text) {

        if (text == null) {
            return 0;
        }

        Matcher matcher =
                QUESTION_NUMBER_PATTERN.matcher(
                        text
                );

        if (!matcher.find()) {
            return 0;
        }

        try {

            return Integer.parseInt(
                    matcher.group(1)
            );

        } catch (Exception e) {

            return 0;
        }
    }

    // ============================================================
    // fallback
    // ============================================================

    private QuestionData fallbackParse(
            List<UiNode> nodes) {

        if (nodes == null
                || nodes.isEmpty()) {

            return null;
        }

        QuestionData question =
                new QuestionData();

        for (UiNode node : nodes) {

            int number =
                    extractQuestionNumber(
                            node.text
                    );

            if (number > 0) {

                question.number =
                        number;

                break;
            }
        }

        question.typeText =
                findQuestionType(nodes);

        question.stem =
                fallbackStem(
                        nodes,
                        null
                );

        question.rawStem =
                question.stem;

        return question.isValid()
                ? question
                : null;
    }

    // ============================================================
    // 内部数据结构
    // ============================================================

    private static class ParsedOption {

        String key = "";

        String text = "";

        Rect bounds = new Rect();
    }

    private static class UiNode {

        String text = "";

        String hint = "";

        String contentDescription = "";

        String className = "";

        Rect bounds = new Rect();

        boolean editable;

        boolean visible;

        boolean checked;

        boolean selected;
    }
    private static class OptionRow {

        Rect bounds = new Rect();

        String label = "";

        String text = "";
    }

    private static class DescText {

        String text = "";

        Rect bounds = new Rect();
    }
}