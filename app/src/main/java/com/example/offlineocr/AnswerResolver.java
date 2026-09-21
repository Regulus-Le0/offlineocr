package com.example.offlineocr;

import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AnswerResolver {

    private static final String TAG = "AnswerResolver";

    private static final int SEARCH_TOP_K = 12;

    /*
     * 选择题阈值。
     */
    private static final double SINGLE_MIN_SCORE = 55.0;
    private static final double SINGLE_MIN_MARGIN = 10.0;
    private static final double MULTIPLE_MIN_SCORE = 50.0;
    private static final double MULTIPLE_STRONG_SCORE = 72.0;

    /*
     * 填空阈值。
     *
     * 现在不再要求左右同时紧邻。
     */
    private static final double FILL_MIN_SCORE = 500.0;
    private static final double FILL_MIN_MARGIN = 80.0;

    private static final Pattern BLANK_PATTERN =
            Pattern.compile(
                    "(（\\s*）|\\(\\s*\\)|_{2,}|＿{2,}|□+)"
            );

    private static final Pattern CHINESE_PATTERN =
            Pattern.compile(
                    "[\\u4e00-\\u9fff]{1,12}"
            );

    private static final Pattern ENGLISH_PATTERN =
            Pattern.compile(
                    "[A-Za-z][A-Za-z0-9_-]{0,30}"
            );

    private static final Pattern NUMBER_PATTERN =
            Pattern.compile(
                    "[+-]?\\d+(?:\\.\\d+)?(?:[%％])?"
            );

    private static final String[] NEGATIVE_MARKERS = {
            "不属于",
            "不包括",
            "不是",
            "不正确",
            "错误的是",
            "错误的",
            "不对的是",
            "不符合",
            "不具备",
            "不能",
            "不得",
            "不应",
            "不可",
            "禁止",
            "除外",
            "不可以"
    };

    private final KnowledgeBase knowledgeBase;

    public AnswerResolver(
            KnowledgeBase knowledgeBase) {

        if (knowledgeBase == null) {
            throw new IllegalArgumentException(
                    "knowledgeBase == null"
            );
        }

        this.knowledgeBase = knowledgeBase;
    }

    // ============================================================
    // 主入口
    // ============================================================

    public String resolve(
            QuestionData question) {

        if (question == null
                || !question.isValid()) {

            return null;
        }

        String type =
                question.typeText == null
                        ? ""
                        : question.typeText.trim();

        Log.d(
                TAG,
                "resolve type=" + type
                        + ", number=" + question.number
                        + ", stem=" + question.stem
        );

        if (type.contains("填空")) {
            return resolveFill(question);
        }

        if (type.contains("多选")) {
            return resolveMultiple(question);
        }

        if (type.contains("单选")) {
            return resolveSingle(question);
        }

        if (type.contains("判断")) {
            return resolveTrueFalse(question);
        }

        if (!question.options.isEmpty()) {
            return resolveSingle(question);
        }

        if (question.isFillQuestion()) {
            return resolveFill(question);
        }

        return null;
    }

    // ============================================================
    // 单选
    // ============================================================

    private String resolveSingle(
            QuestionData question) {

        if (question.options == null
                || question.options.isEmpty()) {

            Log.d(TAG, "single: no options");
            return null;
        }

        List<OptionScore> scores =
                scoreOptions(question);

        if (scores.isEmpty()) {
            return null;
        }

        boolean negative =
                isNegativeQuestion(
                        question.stem
                );

        if (!negative) {

            Collections.sort(
                    scores,
                    (a, b) ->
                            Double.compare(
                                    b.score,
                                    a.score
                            )
            );

            OptionScore best =
                    scores.get(0);

            OptionScore second =
                    scores.size() > 1
                            ? scores.get(1)
                            : null;

            logOptionScores(
                    "SINGLE",
                    scores
            );

            if (!best.directEvidence) {
                return null;
            }

            if (best.score < SINGLE_MIN_SCORE) {
                return null;
            }

            if (second != null) {

                double margin =
                        best.score
                                - second.score;

                if (margin < SINGLE_MIN_MARGIN) {

                    Log.d(
                            TAG,
                            "single ambiguous, margin="
                                    + margin
                    );

                    return null;
                }
            }

            return best.key;
        }

        /*
         * 否定单选：
         * 选择证据最弱者，但必须存在至少一个强证据选项。
         */
        Collections.sort(
                scores,
                Comparator.comparingDouble(
                        a -> a.score
                )
        );

        OptionScore weakest =
                scores.get(0);

        boolean hasStrong =
                false;

        for (OptionScore score : scores) {

            if (score.score
                    >= MULTIPLE_STRONG_SCORE
                    && score.directEvidence) {

                hasStrong = true;
                break;
            }
        }

        if (!hasStrong) {
            return null;
        }

        if (scores.size() > 1) {

            double margin =
                    scores.get(1).score
                            - weakest.score;

            if (margin < SINGLE_MIN_MARGIN) {
                return null;
            }
        }

        return weakest.key;
    }

    // ============================================================
    // 多选
    // ============================================================

    private String resolveMultiple(
            QuestionData question) {

        if (question.options == null
                || question.options.isEmpty()) {

            Log.d(TAG, "multiple: no options");
            return null;
        }

        List<OptionScore> scores =
                scoreOptions(question);

        if (scores.isEmpty()) {
            return null;
        }

        boolean negative =
                isNegativeQuestion(
                        question.stem
                );

        logOptionScores(
                "MULTIPLE",
                scores
        );

        List<String> answerKeys =
                new ArrayList<>();

        if (!negative) {

            for (OptionScore score : scores) {

                if (!score.directEvidence) {
                    continue;
                }

                if (score.score
                        >= MULTIPLE_MIN_SCORE) {

                    answerKeys.add(
                            score.key
                    );
                }
            }

        } else {

            boolean hasStrong =
                    false;

            for (OptionScore score : scores) {

                if (score.directEvidence
                        && score.score
                        >= MULTIPLE_STRONG_SCORE) {

                    hasStrong = true;
                    break;
                }
            }

            if (!hasStrong) {
                return null;
            }

            for (OptionScore score : scores) {

                if (!score.directEvidence
                        || score.score
                        < MULTIPLE_MIN_SCORE) {

                    answerKeys.add(
                            score.key
                    );
                }
            }
        }

        if (answerKeys.isEmpty()) {
            return null;
        }

        Collections.sort(
                answerKeys,
                (a, b) ->
                        Integer.compare(
                                optionIndex(a),
                                optionIndex(b)
                        )
        );

        StringBuilder result =
                new StringBuilder();

        for (String key : answerKeys) {
            result.append(key);
        }

        Log.d(
                TAG,
                "multiple result=" +
                        result
        );

        return result.toString();
    }

    // ============================================================
    // 选择题评分
    // ============================================================

    private List<OptionScore> scoreOptions(
            QuestionData question) {

        List<OptionScore> result =
                new ArrayList<>();

        String stem =
                removeBlankMarkers(
                        question.stem
                );

        String normalizedStem =
                normalize(
                        stem
                );

        List<KnowledgeSearchHit> stemHits =
                safeSearch(
                        stem,
                        SEARCH_TOP_K
                );

        /*
         * 题干搜索出来的知识条目。
         */
        Map<KnowledgeEntry, Double> entries =
                new HashMap<>();

        for (KnowledgeSearchHit hit : stemHits) {

            if (hit == null
                    || hit.entry == null) {
                continue;
            }

            Double old =
                    entries.get(hit.entry);

            if (old == null
                    || hit.score > old) {

                entries.put(
                        hit.entry,
                        hit.score
                );
            }
        }

        /*
         * 每个选项再搜索一次。
         */
        for (Map.Entry<String, String> option
                : question.options.entrySet()) {

            String optionText =
                    option.getValue();

            if (TextUtils.isEmpty(
                    optionText)) {
                continue;
            }

            List<KnowledgeSearchHit> optionHits =
                    safeSearch(
                            stem + " " + optionText,
                            SEARCH_TOP_K
                    );

            for (KnowledgeSearchHit hit :
                    optionHits) {

                if (hit == null
                        || hit.entry == null) {
                    continue;
                }

                Double old =
                        entries.get(hit.entry);

                if (old == null
                        || hit.score > old) {

                    entries.put(
                            hit.entry,
                            hit.score
                    );
                }
            }
        }

        for (Map.Entry<String, String> option
                : question.options.entrySet()) {

            OptionScore best =
                    scoreOneOption(
                            normalizedStem,
                            option.getKey(),
                            option.getValue(),
                            entries
                    );

            result.add(best);
        }

        return result;
    }

    private OptionScore scoreOneOption(
            String normalizedStem,
            String key,
            String optionText,
            Map<KnowledgeEntry, Double> entries) {

        OptionScore best =
                new OptionScore(key);

        String normalizedOption =
                normalize(optionText);

        if (normalizedOption.isEmpty()) {
            return best;
        }

        for (Map.Entry<KnowledgeEntry, Double> item
                : entries.entrySet()) {

            KnowledgeEntry entry =
                    item.getKey();

            String source =
                    getEntryText(entry);

            String normalizedSource =
                    normalize(source);

            if (normalizedSource.isEmpty()) {
                continue;
            }

            boolean exactOption =
                    normalizedSource.contains(
                            normalizedOption
                    );

            boolean exactStem =
                    !normalizedStem.isEmpty()
                            && normalizedSource.contains(
                            normalizedStem
                    );

            double optionSimilarity =
                    similarity(
                            normalizedOption,
                            normalizedSource
                    );

            double stemSimilarity =
                    similarity(
                            normalizedStem,
                            normalizedSource
                    );

            double score =
                    optionSimilarity * 0.65
                            + stemSimilarity * 0.35;

            /*
             * 选项本身在知识库中出现，
             * 是非常重要的证据。
             */
            if (exactOption) {
                score += 45;
            }

            /*
             * 题干也在同一条知识里，
             * 强化上下文证据。
             */
            if (exactStem) {
                score += 35;
            }

            if (exactOption
                    && exactStem) {
                score += 20;
            }

            /*
             * KnowledgeBase 的搜索分只做辅助。
             */
            Double searchScore =
                    item.getValue();

            if (searchScore != null) {

                if (searchScore >= 30) {
                    score += 5;
                }

                if (searchScore >= 60) {
                    score += 5;
                }
            }

            if (hasNegativeEvidence(
                    source,
                    optionText
            )) {

                score -= 35;
            }

            if (score > best.score) {

                best.score = score;

                best.directEvidence =
                        exactOption
                                || exactStem;

                best.exactEvidence =
                        exactOption
                                && exactStem;

                best.source =
                        entry;
            }
        }

        return best;
    }

    private void logOptionScores(
            String type,
            List<OptionScore> scores) {

        for (OptionScore score : scores) {

            Log.d(
                    TAG,
                    type
                            + " "
                            + score.key
                            + " score="
                            + score.score
                            + " direct="
                            + score.directEvidence
                            + " exact="
                            + score.exactEvidence
            );
        }
    }

    // ============================================================
    // 判断
    // ============================================================

    private String resolveTrueFalse(
            QuestionData question) {

        String trueKey =
                findTrueOption(
                        question.options
                );

        String falseKey =
                findFalseOption(
                        question.options
                );

        if (trueKey == null
                && falseKey == null) {

            return null;
        }

        String stem =
                removeBlankMarkers(
                        question.stem
                );

        String normalizedStem =
                normalize(stem);

        List<KnowledgeSearchHit> hits =
                safeSearch(
                        stem,
                        SEARCH_TOP_K
                );

        for (KnowledgeSearchHit hit :
                hits) {

            if (hit == null
                    || hit.entry == null) {
                continue;
            }

            String source =
                    normalize(
                            getEntryText(
                                    hit.entry
                            )
                    );

            if (source.contains(
                    normalizedStem
            )) {

                if (trueKey != null) {
                    return trueKey;
                }

                return null;
            }
        }

        return null;
    }

    private String findTrueOption(
            Map<String, String> options) {

        if (options == null) {
            return null;
        }

        for (Map.Entry<String, String> entry
                : options.entrySet()) {

            String value =
                    normalize(
                            entry.getValue()
                    );

            if ("正确".equals(value)
                    || "对".equals(value)
                    || value.contains("正确")) {

                return entry.getKey();
            }
        }

        return null;
    }

    private String findFalseOption(
            Map<String, String> options) {

        if (options == null) {
            return null;
        }

        for (Map.Entry<String, String> entry
                : options.entrySet()) {

            String value =
                    normalize(
                            entry.getValue()
                    );

            if ("错误".equals(value)
                    || "错".equals(value)
                    || value.contains("错误")) {

                return entry.getKey();
            }
        }

        return null;
    }

    // ============================================================
    // 填空
    // ============================================================

    private String resolveFill(
            QuestionData question) {

        String stem =
                question.stem == null
                        ? ""
                        : question.stem.trim();

        if (stem.isEmpty()) {
            return null;
        }

        List<BlankPart> blanks =
                splitBlanks(stem);

        if (blanks.isEmpty()) {

            if (question.fillInputs != null
                    && !question.fillInputs.isEmpty()) {

                stem =
                        appendBlanks(
                                stem,
                                question.fillInputs.size()
                        );

                blanks =
                        splitBlanks(stem);
            }
        }

        if (blanks.isEmpty()) {
            return null;
        }

        /*
         * 多空题：
         *
         * 关键改变：
         *
         * 不再分别把“完整题干”拿去搜。
         *
         * 而是对同一个知识库原文进行联合匹配。
         */
        List<String> answers =
                resolveAllBlanksAgainstSource(
                        stem,
                        blanks
                );

        if (answers == null
                || answers.isEmpty()) {

            return null;
        }

        if (answers.size() == 1) {
            return answers.get(0);
        }

        StringBuilder result =
                new StringBuilder();

        for (int i = 0;
             i < answers.size();
             i++) {

            if (i > 0) {
                result.append("\n");
            }

            result.append(i + 1)
                    .append(". ")
                    .append(answers.get(i));
        }

        return result.toString();
    }

    /**
     * 多空题联合解析。
     *
     * 例如：
     *
     * 本行权重法下主要合格缓释工具为_____和_____。
     *
     * 如果知识库有：
     *
     * 本行权重法下主要合格缓释工具为保证和抵押。
     *
     * 则尽量从同一条原文里取得：
     *
     * 保证
     * 抵押
     */
    private List<String> resolveAllBlanksAgainstSource(
            String stem,
            List<BlankPart> blanks) {

        if (TextUtils.isEmpty(stem)
                || blanks == null
                || blanks.isEmpty()) {

            return null;
        }

        /*
         * ---------------------------------------------------------
         * 1. 去掉所有空，得到题干上下文
         *
         * 本行权重法下主要合格缓释工具为_____和_____。
         *
         * ↓
         *
         * 本行权重法下主要合格缓释工具为和。
         * ---------------------------------------------------------
         */
        String query =
                removeAllBlankMarkers(stem);

        query =
                normalizeForFill(query);

        if (query.length() < 4) {
            return null;
        }

        Log.d(
                TAG,
                "MULTI FILL QUERY = "
                        + query
        );

        /*
         * ---------------------------------------------------------
         * 2. 先用 KnowledgeBase 做相关知识检索
         *
         * 不再要求题干必须完整出现在原文中。
         * ---------------------------------------------------------
         */
        List<KnowledgeSearchHit> hits =
                knowledgeBase.search(
                        query,
                        20
                );

        if (hits == null
                || hits.isEmpty()) {

            Log.d(
                    TAG,
                    "MULTI FILL: knowledge search empty"
            );

            return null;
        }

        List<MultiFillSource> candidates =
                new ArrayList<>();

        /*
         * ---------------------------------------------------------
         * 3. 对搜索出来的知识段落逐条尝试
         * ---------------------------------------------------------
         */
        for (KnowledgeSearchHit hit : hits) {

            if (hit == null
                    || hit.entry == null) {

                continue;
            }

            KnowledgeEntry entry =
                    hit.entry;

            String source =
                    entry.text;

            if (TextUtils.isEmpty(source)) {

                source =
                        entry.markdownContent;
            }

            if (TextUtils.isEmpty(source)) {
                continue;
            }

            List<String> answers =
                    findAnswersFromSource(
                            stem,
                            blanks.size(),
                            source
                    );

            if (answers == null
                    || answers.size()
                    != blanks.size()) {

                continue;
            }

            MultiFillSource item =
                    new MultiFillSource();

            item.answers =
                    answers;

            /*
             * KnowledgeBase 本身的搜索分数
             * 是最重要的依据。
             */
            item.score =
                    hit.score;

            item.sourceText =
                    source;

            item.pageNum =
                    entry.pageNum;

            candidates.add(item);

            Log.d(
                    TAG,
                    "MULTI FILL SOURCE "
                            + "score="
                            + item.score
                            + " answers="
                            + item.answers
                            + " page="
                            + item.pageNum
                            + " source="
                            + source
            );
        }

        if (candidates.isEmpty()) {

            Log.d(
                    TAG,
                    "MULTI FILL: no source candidate"
            );

            return null;
        }

        Collections.sort(
                candidates,
                (a, b) ->
                        Double.compare(
                                b.score,
                                a.score
                        )
        );

        MultiFillSource best =
                candidates.get(0);

        /*
         * 不要在这里再设置很高的分数门槛。
         *
         * 因为 KnowledgeBase 已经完成了一次相关性检索。
         */
        return best.answers;
    }
    private List<String> findAnswersFromSource(
            String stem,
            int blankCount,
            String source) {

        if (TextUtils.isEmpty(source)) {
            return null;
        }

        String normalizedSource =
                normalizeForFill(source);

        if (normalizedSource.isEmpty()) {
            return null;
        }

        /*
         * ---------------------------------------------------------
         * 先把题干拆成：
         *
         * prefix
         * blank
         * middle
         * blank
         * suffix
         * ---------------------------------------------------------
         */
        Matcher matcher =
                BLANK_PATTERN.matcher(stem);

        List<String> parts =
                new ArrayList<>();

        int lastEnd = 0;

        while (matcher.find()) {

            parts.add(
                    stem.substring(
                            lastEnd,
                            matcher.start()
                    )
            );

            lastEnd =
                    matcher.end();
        }

        parts.add(
                stem.substring(lastEnd)
        );

        if (parts.size()
                != blankCount + 1) {

            return null;
        }

        /*
         * ---------------------------------------------------------
         * 单空
         * ---------------------------------------------------------
         */
        if (blankCount == 1) {

            String prefix =
                    normalizeForFill(
                            parts.get(0)
                    );

            String suffix =
                    normalizeForFill(
                            parts.get(1)
                    );

            String answer =
                    findSingleAnswerFromSource(
                            normalizedSource,
                            prefix,
                            suffix
                    );

            if (answer == null) {
                return null;
            }

            List<String> result =
                    new ArrayList<>();

            result.add(answer);

            return result;
        }

        /*
         * ---------------------------------------------------------
         * 多空
         *
         * 不再要求：
         *
         * prefix + answer1 + middle + answer2
         *
         * 必须连续出现。
         *
         * 而是分别寻找每个空。
         * ---------------------------------------------------------
         */
        List<String> answers =
                new ArrayList<>();

        for (int i = 0;
             i < blankCount;
             i++) {

            String left =
                    normalizeForFill(
                            parts.get(i)
                    );

            String right =
                    normalizeForFill(
                            parts.get(i + 1)
                    );

            /*
             * 左边可能还包含前面的空，
             * 例如第二空：
             *
             * 本行权重法下主要合格缓释工具为_____和
             *
             * 所以只取左边最后几个有效字。
             */
            left =
                    getUsefulTail(left);

            /*
             * 右边取最前面的几个有效字。
             */
            right =
                    getUsefulHead(right);

            String answer =
                    findSingleAnswerFromSource(
                            normalizedSource,
                            left,
                            right
                    );

            if (answer == null) {

                Log.d(
                        TAG,
                        "MULTI BLANK["
                                + i
                                + "] failed"
                                + " left="
                                + left
                                + " right="
                                + right
                );

                return null;
            }

            Log.d(
                    TAG,
                    "MULTI BLANK["
                            + i
                            + "] answer="
                            + answer
                            + " left="
                            + left
                            + " right="
                            + right
            );

            answers.add(answer);
        }

        return answers;
    }
    private String removeAllBlankMarkers(
            String text) {

        if (TextUtils.isEmpty(text)) {
            return "";
        }

        return BLANK_PATTERN
                .matcher(text)
                .replaceAll("");
    }
    private String getUsefulTail(
            String text) {

        if (TextUtils.isEmpty(text)) {
            return "";
        }

        text =
                normalizeForFill(text);

        if (text.length() <= 8) {
            return text;
        }

        return text.substring(
                text.length() - 8
        );
    }
    private String getUsefulHead(
            String text) {

        if (TextUtils.isEmpty(text)) {
            return "";
        }

        text =
                normalizeForFill(text);

        if (text.length() <= 8) {
            return text;
        }

        return text.substring(
                0,
                8
        );
    }
    private String findSingleAnswerFromSource(
            String source,
            String left,
            String right) {

        if (TextUtils.isEmpty(source)) {
            return null;
        }

        /*
         * =========================================================
         * 情况 1：
         *
         * 左右都有。
         * =========================================================
         */
        if (!left.isEmpty()
                && !right.isEmpty()) {

            int leftPos =
                    source.indexOf(left);

            while (leftPos >= 0) {

                int start =
                        leftPos + left.length();

                int rightPos =
                        source.indexOf(
                                right,
                                start
                        );

                if (rightPos >= 0) {

                    String gap =
                            source.substring(
                                    start,
                                    rightPos
                            );

                    List<String> tokens =
                            extractAllFillTokens(
                                    gap
                            );

                    /*
                     * 优先选择最短的合法候选。
                     *
                     * 因为你的规则已经明确：
                     * 空只可能是数字、词语或一个字。
                     */
                    String best =
                            chooseBestFillToken(
                                    tokens
                            );

                    if (best != null) {

                        Log.d(
                                TAG,
                                "FILL MATCH "
                                        + "left="
                                        + left
                                        + " right="
                                        + right
                                        + " answer="
                                        + best
                        );

                        return best;
                    }
                }

                leftPos =
                        source.indexOf(
                                left,
                                leftPos + 1
                        );
            }
        }

        /*
         * =========================================================
         * 情况 2：
         *
         * 只有左边。
         * =========================================================
         */
        if (!left.isEmpty()) {

            int leftPos =
                    source.indexOf(left);

            if (leftPos >= 0) {

                int start =
                        leftPos + left.length();

                int end =
                        Math.min(
                                source.length(),
                                start + 20
                        );

                String gap =
                        source.substring(
                                start,
                                end
                        );

                List<String> tokens =
                        extractAllFillTokens(
                                gap
                        );

                String best =
                        chooseBestFillToken(
                                tokens
                        );

                if (best != null) {
                    return best;
                }
            }
        }

        /*
         * =========================================================
         * 情况 3：
         *
         * 只有右边。
         * =========================================================
         */
        if (!right.isEmpty()) {

            int rightPos =
                    source.indexOf(right);

            if (rightPos >= 0) {

                int start =
                        Math.max(
                                0,
                                rightPos - 20
                        );

                String gap =
                        source.substring(
                                start,
                                rightPos
                        );

                List<String> tokens =
                        extractAllFillTokens(
                                gap
                        );

                String best =
                        chooseBestFillToken(
                                tokens
                        );

                if (best != null) {
                    return best;
                }
            }
        }

        return null;
    }
    private String chooseBestFillToken(
            List<String> tokens) {

        if (tokens == null
                || tokens.isEmpty()) {

            return null;
        }

        /*
         * 去重
         */
        LinkedHashSet<String> unique =
                new LinkedHashSet<>();

        for (String token : tokens) {

            if (isValidFillCandidate(token)) {

                unique.add(
                        token.trim()
                );
            }
        }

        if (unique.isEmpty()) {
            return null;
        }

        /*
         * 如果只有一个候选，
         * 直接使用。
         */
        if (unique.size() == 1) {

            return unique
                    .iterator()
                    .next();
        }

        /*
         * 优先短词。
         *
         * 因为你的填空规则明确：
         * 数字 / 词语 / 一个字。
         */
        String best = null;

        for (String token : unique) {

            if (best == null) {

                best = token;
                continue;
            }

            if (token.length()
                    < best.length()) {

                best = token;
            }
        }

        return best;
    }
    private FillTemplate buildFillTemplate(
            String stem) {

        if (TextUtils.isEmpty(stem)) {
            return null;
        }

        Matcher matcher =
                BLANK_PATTERN.matcher(stem);

        List<String> segments =
                new ArrayList<>();

        int previousEnd = 0;

        while (matcher.find()) {

            /*
             * 当前空之前的文本。
             */
            segments.add(
                    stem.substring(
                            previousEnd,
                            matcher.start()
                    )
            );

            previousEnd =
                    matcher.end();
        }

        /*
         * 最后一个空之后的文本。
         */
        segments.add(
                stem.substring(
                        previousEnd
                )
        );

        /*
         * 没有空。
         */
        if (segments.size() < 2) {
            return null;
        }

        FillTemplate template =
                new FillTemplate();

        /*
         * 第一个空左边。
         */
        template.prefix =
                segments.get(0);

        /*
         * 两个空之间的文本。
         *
         * 例如：
         *
         * 空1 + “和” + 空2
         *
         * between = ["和"]
         */
        for (int i = 1;
             i < segments.size() - 1;
             i++) {

            template.between.add(
                    segments.get(i)
            );
        }

        /*
         * 最后一个空右边。
         */
        template.suffix =
                segments.get(
                        segments.size() - 1
                );

        return template;
    }
    private void scanMultiBlankSource(
            KnowledgeEntry entry,
            String rawSource,
            FillTemplate template,
            List<MultiFillSource> result) {

        if (TextUtils.isEmpty(rawSource)) {
            return;
        }

        String source =
                normalizeForFill(
                        rawSource
                );

        if (source.isEmpty()) {
            return;
        }

        List<String> answers =
                new ArrayList<>();

        double totalScore = 0.0;

        /*
         * 从知识库原文的开头开始，
         * 一个空接一个空顺序匹配。
         */
        int searchCursor = 0;

        int blankCount =
                template.between.size() + 1;

        for (int i = 0;
             i < blankCount;
             i++) {

            /*
             * --------------------------------------------------------
             * 第一个空
             *
             * left  = prefix
             * right = between[0]
             * --------------------------------------------------------
             */
            String left;

            String right;

            if (i == 0) {

                left =
                        template.prefix;

                if (!template.between.isEmpty()) {

                    right =
                            template.between.get(0);

                } else {

                    right =
                            template.suffix;
                }

            }

            /*
             * --------------------------------------------------------
             * 中间空
             *
             * left  = 上一个 between
             * right = 下一个 between
             * --------------------------------------------------------
             */
            else if (i < blankCount - 1) {

                left =
                        template.between.get(
                                i - 1
                        );

                right =
                        template.between.get(
                                i
                        );
            }

            /*
             * --------------------------------------------------------
             * 最后一个空
             *
             * left  = 最后一个 between
             * right = suffix
             * --------------------------------------------------------
             */
            else {

                left =
                        template.between.get(
                                template.between.size() - 1
                        );

                right =
                        template.suffix;
            }

            String leftAnchor =
                    normalizeForFill(left);

            String rightAnchor =
                    normalizeForFill(right);

            Log.d(
                    TAG,
                    "MULTI BLANK[" + i + "]"
                            + " left="
                            + leftAnchor
                            + " right="
                            + rightAnchor
                            + " cursor="
                            + searchCursor
            );

            CandidateMatch match =
                    findCandidateInSource(
                            source,
                            leftAnchor,
                            rightAnchor,
                            searchCursor
                    );

            if (match == null) {

                Log.d(
                        TAG,
                        "MULTI BLANK[" + i + "] unresolved"
                );

                return;
            }

            Log.d(
                    TAG,
                    "MULTI BLANK[" + i + "]"
                            + " answer="
                            + match.answer
                            + " score="
                            + match.score
            );

            answers.add(
                    match.answer
            );

            totalScore +=
                    match.score;

            /*
             * 下一空只能继续往后找。
             */
            searchCursor =
                    match.endPosition;
        }

        if (answers.size()
                != blankCount) {

            return;
        }

        /*
         * 整体题干与知识原文的相似度。
         */
        double globalSimilarity =
                similarity(
                        normalizeForFill(
                                template.prefix
                        ),
                        source
                );

        totalScore +=
                globalSimilarity * 0.3;

        MultiFillSource item =
                new MultiFillSource();

        item.answers =
                answers;

        item.score =
                totalScore;

        item.sourceText =
                rawSource;

        item.pageNum =
                entry.pageNum;

        result.add(item);
    }

    /**
     * 在同一条知识库原文里寻找一个空。
     *
     * 允许：
     *
     * 1. 左右都有
     * 2. 只有左边
     * 3. 只有右边
     *
     * 不再强制双侧紧邻。
     */
    private CandidateMatch findCandidateInSource(
            String source,
            String left,
            String right,
            int searchCursor) {

        if (TextUtils.isEmpty(source)) {
            return null;
        }

        /*
         * ============================================================
         * 左右都有
         * ============================================================
         */
        if (!left.isEmpty()
                && !right.isEmpty()) {

            int leftPos =
                    source.indexOf(
                            left,
                            searchCursor
                    );

            while (leftPos >= 0) {

                int candidateStart =
                        leftPos
                                + left.length();

                int rightPos =
                        source.indexOf(
                                right,
                                candidateStart
                        );

                if (rightPos < 0) {
                    break;
                }

                int gapLength =
                        rightPos
                                - candidateStart;

                /*
                 * 正常填空不会跨特别长的内容。
                 */
                if (gapLength <= 60) {

                    String gap =
                            source.substring(
                                    candidateStart,
                                    rightPos
                            );

                    List<String> candidates =
                            extractAllFillTokens(
                                    gap
                            );

                    /*
                     * ------------------------------------------------
                     * 第一优先：
                     * 找能直接组成：
                     *
                     * left + candidate + right
                     *
                     * 的候选。
                     * ------------------------------------------------
                     */
                    for (String candidate :
                            candidates) {

                        String full =
                                left
                                        + candidate
                                        + right;

                        if (source.contains(
                                full
                        )) {

                            CandidateMatch match =
                                    new CandidateMatch();

                            match.answer =
                                    candidate;

                            match.score =
                                    1200
                                            + Math.min(
                                            candidate.length()
                                                    * 12.0,
                                            120
                                    )
                                            - gapLength;

                            match.endPosition =
                                    rightPos
                                            + right.length();

                            return match;
                        }
                    }

                    /*
                     * ------------------------------------------------
                     * 第二优先：
                     * 候选至少要紧贴左边。
                     * ------------------------------------------------
                     */
                    for (String candidate :
                            candidates) {

                        if (source.contains(
                                left + candidate
                        )) {

                            CandidateMatch match =
                                    new CandidateMatch();

                            match.answer =
                                    candidate;

                            match.score =
                                    850
                                            + Math.min(
                                            candidate.length()
                                                    * 10.0,
                                            100
                                    )
                                            - gapLength;

                            match.endPosition =
                                    rightPos
                                            + right.length();

                            return match;
                        }
                    }

                    /*
                     * ------------------------------------------------
                     * 第三优先：
                     * 候选至少要紧贴右边。
                     * ------------------------------------------------
                     */
                    for (String candidate :
                            candidates) {

                        if (source.contains(
                                candidate + right
                        )) {

                            CandidateMatch match =
                                    new CandidateMatch();

                            match.answer =
                                    candidate;

                            match.score =
                                    750
                                            + Math.min(
                                            candidate.length()
                                                    * 10.0,
                                            100
                                    )
                                            - gapLength;

                            match.endPosition =
                                    rightPos
                                            + right.length();

                            return match;
                        }
                    }
                }

                leftPos =
                        source.indexOf(
                                left,
                                leftPos + 1
                        );
            }
        }

        /*
         * ============================================================
         * 只有左边
         * ============================================================
         */
        if (!left.isEmpty()) {

            int leftPos =
                    source.indexOf(
                            left,
                            searchCursor
                    );

            if (leftPos >= 0) {

                int start =
                        leftPos
                                + left.length();

                int end =
                        Math.min(
                                source.length(),
                                start + 40
                        );

                String gap =
                        source.substring(
                                start,
                                end
                        );

                List<String> candidates =
                        extractAllFillTokens(
                                gap
                        );

                if (candidates.size() == 1) {

                    String candidate =
                            candidates.get(0);

                    CandidateMatch match =
                            new CandidateMatch();

                    match.answer =
                            candidate;

                    match.score =
                            650;

                    match.endPosition =
                            start
                                    + candidate.length();

                    return match;
                }
            }
        }

        /*
         * ============================================================
         * 只有右边
         * ============================================================
         */
        if (!right.isEmpty()) {

            int rightPos =
                    source.indexOf(
                            right,
                            searchCursor
                    );

            if (rightPos >= 0) {

                int start =
                        Math.max(
                                searchCursor,
                                rightPos - 40
                        );

                String gap =
                        source.substring(
                                start,
                                rightPos
                        );

                List<String> candidates =
                        extractAllFillTokens(
                                gap
                        );

                if (candidates.size() == 1) {

                    String candidate =
                            candidates.get(0);

                    CandidateMatch match =
                            new CandidateMatch();

                    match.answer =
                            candidate;

                    match.score =
                            650;

                    match.endPosition =
                            rightPos
                                    + right.length();

                    return match;
                }
            }
        }

        return null;
    }
    private List<String> extractAllFillTokens(
            String text) {

        List<String> result =
                new ArrayList<>();

        if (TextUtils.isEmpty(text)) {
            return result;
        }

        /*
         * 数字
         */
        Matcher number =
                NUMBER_PATTERN.matcher(text);

        while (number.find()) {

            String value =
                    number.group();

            if (isValidFillCandidate(value)
                    && !result.contains(value)) {

                result.add(value);
            }
        }

        /*
         * 英文
         */
        Matcher english =
                ENGLISH_PATTERN.matcher(text);

        while (english.find()) {

            String value =
                    english.group();

            if (isValidFillCandidate(value)
                    && !result.contains(value)) {

                result.add(value);
            }
        }

        /*
         * 中文
         */
        Matcher chinese =
                CHINESE_PATTERN.matcher(text);

        while (chinese.find()) {

            String value =
                    chinese.group();

            if (isValidFillCandidate(value)
                    && !result.contains(value)) {

                result.add(value);
            }
        }

        return result;
    }
    private boolean isValidFillCandidate(
            String candidate) {

        if (TextUtils.isEmpty(candidate)) {
            return false;
        }

        candidate = candidate.trim();

        // 答案不能为空
        if (candidate.isEmpty()) {
            return false;
        }

        // 你的约束：数字、词语、一个字
        // 防止把整句话当成答案
        if (candidate.length() > 12) {
            return false;
        }

        // 不允许明显的标点
        if (candidate.matches(
                ".*[，。！？；：、“”‘’（）()【】\\[\\]、].*"
        )) {
            return false;
        }

        // 数字，例如：
        // 5
        // 10
        // 3.14
        // 20%
        if (NUMBER_PATTERN
                .matcher(candidate)
                .matches()) {

            return true;
        }

        // 英文/字母数字，例如：
        // PD
        // LGD
        // ABC
        if (ENGLISH_PATTERN
                .matcher(candidate)
                .matches()) {

            return true;
        }

        // 中文一个字或一个词
        return CHINESE_PATTERN
                .matcher(candidate)
                .matches();
    }

    /**
     * 从一个局部 gap 中挑一个最合理的连续 token。
     */
    private String pickBestToken(
            String gap) {

        if (TextUtils.isEmpty(gap)) {
            return null;
        }

        List<String> candidates =
                new ArrayList<>();

        Matcher number =
                NUMBER_PATTERN.matcher(gap);

        while (number.find()) {

            candidates.add(
                    number.group()
            );
        }

        Matcher english =
                ENGLISH_PATTERN.matcher(gap);

        while (english.find()) {

            candidates.add(
                    english.group()
            );
        }

        Matcher chinese =
                CHINESE_PATTERN.matcher(gap);

        while (chinese.find()) {

            String value =
                    chinese.group();

            if (value.length() <= 12) {
                candidates.add(value);
            }
        }

        if (candidates.isEmpty()) {
            return null;
        }

        /*
         * 如果 gap 中只有一个候选，
         * 这是最可靠的情况。
         */
        if (candidates.size() == 1) {
            return candidates.get(0);
        }

        /*
         * 优先较长的中文连续词，
         * 但不超过 12 个字符。
         */
        Collections.sort(
                candidates,
                (a, b) ->
                        Integer.compare(
                                b.length(),
                                a.length()
                        )
        );

        return candidates.get(0);
    }

    /**
     * 逐空 fallback。
     */
    private List<String> resolveBlanksIndividually(
            List<BlankPart> blanks) {

        List<String> result =
                new ArrayList<>();

        for (BlankPart blank : blanks) {

            String left =
                    tailMeaningful(
                            blank.left,
                            12
                    );

            String right =
                    headMeaningful(
                            blank.right,
                            16
                    );

            String answer =
                    findSingleFill(
                            left,
                            right
                    );

            if (answer == null) {
                return null;
            }

            result.add(answer);
        }

        return result;
    }

    private String findSingleFill(
            String left,
            String right) {

        List<KnowledgeEntry> entries =
                knowledgeBase.getEntries();

        FillCandidate best = null;

        for (KnowledgeEntry entry :
                entries) {

            String source =
                    normalizeForFill(
                            getEntryText(entry)
                    );

            CandidateMatch match =
                    findCandidateInSource(
                            source,
                            normalizeForFill(left),
                            normalizeForFill(right),
                            0
                    );

            if (match == null) {
                continue;
            }

            if (best == null
                    || match.score > best.score) {

                best =
                        new FillCandidate();

                best.answer =
                        match.answer;

                best.score =
                        match.score;

                best.source =
                        getEntryText(entry);

                best.pageNum =
                        entry.pageNum;
            }
        }

        if (best == null) {
            return null;
        }

        if (best.score
                < FILL_MIN_SCORE) {

            return null;
        }

        return best.answer;
    }

    // ============================================================
    // 填空工具
    // ============================================================

    private List<BlankPart> splitBlanks(
            String stem) {

        List<BlankPart> result =
                new ArrayList<>();

        Matcher matcher =
                BLANK_PATTERN.matcher(
                        stem
                );

        int previousEnd = 0;

        while (matcher.find()) {

            BlankPart part =
                    new BlankPart();

            part.left =
                    stem.substring(
                            0,
                            matcher.start()
                    );

            part.right =
                    stem.substring(
                            matcher.end()
                    );

            /*
             * 不要让第二个空携带过长的第一个空上下文。
             */
            if (part.left.length() > 100) {

                part.left =
                        part.left.substring(
                                part.left.length() - 100
                        );
            }

            if (part.right.length() > 100) {

                part.right =
                        part.right.substring(
                                0,
                                100
                        );
            }

            result.add(part);

            previousEnd =
                    matcher.end();
        }

        return result;
    }

    private String appendBlanks(
            String stem,
            int count) {

        StringBuilder sb =
                new StringBuilder(
                        stem == null
                                ? ""
                                : stem.trim()
                );

        for (int i = 0; i < count; i++) {

            if (sb.length() > 0) {
                sb.append(" ");
            }

            sb.append("（ ）");
        }

        return sb.toString();
    }

    private String normalizeForFill(
            String text) {

        if (text == null) {
            return "";
        }

        StringBuilder sb =
                new StringBuilder();

        for (int i = 0;
             i < text.length();
             i++) {

            char c =
                    text.charAt(i);

            if ((c >= '一' && c <= '龥')
                    || (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '%'
                    || c == '％') {

                sb.append(
                        Character.toLowerCase(c)
                );
            }
        }

        return sb.toString();
    }

    private String tailMeaningful(
            String text,
            int maxLength) {

        String value =
                normalizeForFill(text);

        if (value.length() <= maxLength) {
            return value;
        }

        return value.substring(
                value.length() - maxLength
        );
    }

    private String headMeaningful(
            String text,
            int maxLength) {

        String value =
                normalizeForFill(text);

        if (value.length() <= maxLength) {
            return value;
        }

        return value.substring(
                0,
                maxLength
        );
    }

    // ============================================================
    // 普通文本
    // ============================================================

    private String removeBlankMarkers(
            String text) {

        if (text == null) {
            return "";
        }

        return BLANK_PATTERN
                .matcher(text)
                .replaceAll("");
    }

    private String normalize(
            String text) {

        if (text == null) {
            return "";
        }

        String value =
                text.toLowerCase(
                        Locale.US
                );

        StringBuilder sb =
                new StringBuilder();

        for (int i = 0;
             i < value.length();
             i++) {

            char c =
                    value.charAt(i);

            if (Character.isWhitespace(c)) {
                continue;
            }

            switch (c) {

                case '（':
                    c = '(';
                    break;

                case '）':
                    c = ')';
                    break;

                case '，':
                    c = ',';
                    break;

                case '。':
                    c = '.';
                    break;

                case '：':
                    c = ':';
                    break;

                case '；':
                    c = ';';
                    break;

                case '％':
                    c = '%';
                    break;
            }

            sb.append(c);
        }

        return sb.toString();
    }

    private boolean isNegativeQuestion(
            String stem) {

        if (TextUtils.isEmpty(stem)) {
            return false;
        }

        for (String marker :
                NEGATIVE_MARKERS) {

            if (stem.contains(marker)) {
                return true;
            }
        }

        return false;
    }

    private boolean hasNegativeEvidence(
            String source,
            String optionText) {

        String normalizedSource =
                normalize(source);

        String normalizedOption =
                normalize(optionText);

        int pos =
                normalizedSource.indexOf(
                        normalizedOption
                );

        if (pos < 0) {
            return false;
        }

        int begin =
                Math.max(
                        0,
                        pos - 12
                );

        int end =
                Math.min(
                        normalizedSource.length(),
                        pos
                                + normalizedOption.length()
                                + 12
                );

        String nearby =
                normalizedSource.substring(
                        begin,
                        end
                );

        for (String marker :
                NEGATIVE_MARKERS) {

            if (nearby.contains(marker)) {
                return true;
            }
        }

        return false;
    }

    private double similarity(
            String query,
            String source) {

        if (TextUtils.isEmpty(query)
                || TextUtils.isEmpty(source)) {
            return 0;
        }

        if (source.contains(query)) {
            return 100;
        }

        if (query.length() < 2) {
            return source.contains(query)
                    ? 100
                    : 0;
        }

        Set<String> grams =
                new HashSet<>();

        for (int i = 0;
             i < query.length() - 1;
             i++) {

            grams.add(
                    query.substring(
                            i,
                            i + 2
                    )
            );
        }

        if (grams.isEmpty()) {
            return 0;
        }

        int hit = 0;

        for (String gram : grams) {

            if (source.contains(gram)) {
                hit++;
            }
        }

        return 100.0
                * hit
                / grams.size();
    }

    // ============================================================
    // KnowledgeBase
    // ============================================================

    private List<KnowledgeSearchHit> safeSearch(
            String query,
            int topK) {

        if (TextUtils.isEmpty(query)) {
            return Collections.emptyList();
        }

        try {

            List<KnowledgeSearchHit> result =
                    knowledgeBase.search(
                            query,
                            topK
                    );

            return result == null
                    ? Collections.emptyList()
                    : result;

        } catch (Exception e) {

            Log.e(
                    TAG,
                    "KnowledgeBase.search failed",
                    e
            );

            return Collections.emptyList();
        }
    }

    private String getEntryText(
            KnowledgeEntry entry) {

        if (entry == null) {
            return "";
        }

        StringBuilder sb =
                new StringBuilder();

        if (entry.text != null) {
            sb.append(entry.text);
        }

        if (entry.markdownContent != null
                && !entry.markdownContent.equals(
                entry.text
        )) {

            if (sb.length() > 0) {
                sb.append(" ");
            }

            sb.append(
                    entry.markdownContent
            );
        }

        return sb.toString();
    }

    private int optionIndex(
            String key) {

        if (TextUtils.isEmpty(key)) {
            return 999;
        }

        char c =
                Character.toUpperCase(
                        key.charAt(0)
                );

        return c - 'A';
    }

    // ============================================================
    // 内部对象
    // ============================================================

    private static class OptionScore {

        String key;

        double score;

        boolean directEvidence;

        boolean exactEvidence;

        KnowledgeEntry source;

        OptionScore(String key) {
            this.key = key;
        }
    }

    private static class BlankPart {

        String left;

        String right;
    }

    private static class CandidateMatch {

        String answer;

        double score;

        int endPosition;
    }

    private static class MultiFillSource {

        List<String> answers;

        double score;

        String sourceText;

        int pageNum;
    }

    private static class FillCandidate {

        String answer;

        double score;

        String source;

        int pageNum;
    }
    private static class FillTemplate {

        String prefix;

        List<String> between =
                new ArrayList<>();

        String suffix;
    }
}