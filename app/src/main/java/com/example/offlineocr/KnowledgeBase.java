package com.example.offlineocr;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Collections;

public class KnowledgeBase {

    private static final String TAG = "KnowledgeBase";

    private static final String ASSET_FILE =
            "knowledge.json";

    private final List<KnowledgeEntry> entries =
            new ArrayList<>();

    private boolean loaded = false;

    /**
     * 加载 assets/knowledge.json
     */
    public synchronized void load(Context context)
            throws Exception {

        if (loaded) {
            return;
        }

        entries.clear();

        String jsonText =
                readAssetFile(
                        context,
                        ASSET_FILE
                );

        JSONObject root =
                new JSONObject(jsonText);

        String status =
                root.optString(
                        "Status",
                        ""
                );

        if (!"Success".equalsIgnoreCase(status)) {

            throw new IllegalStateException(
                    "knowledge.json Status != Success: "
                            + status
            );
        }

        JSONObject data =
                root.optJSONObject("Data");

        if (data == null) {
            throw new IllegalStateException(
                    "knowledge.json 缺少 Data"
            );
        }

        JSONArray layouts =
                data.optJSONArray("layouts");

        if (layouts == null) {

            throw new IllegalStateException(
                    "knowledge.json 缺少 Data.layouts"
            );
        }

        /*
         * 用 level 构造层级。
         *
         * 例如：
         *
         * level 0
         * level 1
         * level 2
         * level 3
         */
        List<String> sectionStack =
                new ArrayList<>();

        for (int i = 0;
             i < layouts.length();
             i++) {

            JSONObject item =
                    layouts.optJSONObject(i);

            if (item == null) {
                continue;
            }

            int index =
                    item.optInt(
                            "index",
                            i
                    );

            int level =
                    item.optInt(
                            "level",
                            0
                    );

            int pageNum =
                    item.optInt(
                            "pageNum",
                            0
                    );

            String subType =
                    item.optString(
                            "subType",
                            ""
                    );

            String text =
                    normalizeText(
                            item.optString(
                                    "text",
                                    ""
                            )
                    );

            String markdownContent =
                    normalizeText(
                            item.optString(
                                    "markdownContent",
                                    ""
                            )
                    );

            /*
             * 没有任何正文，就跳过。
             */
            if (text.isEmpty()
                    && markdownContent.isEmpty()) {
                continue;
            }

            /*
             * 调整层级栈。
             */
            while (sectionStack.size()
                    <= level) {

                sectionStack.add("");
            }

            sectionStack.set(
                    level,
                    text
            );

            /*
             * 清掉更深层级。
             */
            for (int j = sectionStack.size() - 1;
                 j > level;
                 j--) {

                sectionStack.set(j, "");
            }

            String sectionPath =
                    buildSectionPath(
                            sectionStack,
                            level
                    );

            KnowledgeEntry entry =
                    new KnowledgeEntry(
                            index,
                            level,
                            pageNum,
                            subType,
                            text,
                            markdownContent,
                            sectionPath
                    );

            entries.add(entry);
        }

        loaded = true;

        Log.d(
                TAG,
                "KnowledgeBase loaded, entries="
                        + entries.size()
        );

        /*
         * 打印前几条方便确认。
         */
        for (KnowledgeEntry entry : entries) {

            Log.d(
                    TAG,
                    "ENTRY: "
                            + entry
            );
        }
    }

    /**
     * 获取知识条目数量。
     */
    public int size() {
        return entries.size();
    }

    public boolean isLoaded() {
        return loaded;
    }


    public List<KnowledgeEntry> getEntries() {
        return Collections.unmodifiableList(entries);
    }

    /**
     * 从知识库搜索。
     *
     * score 范围大致为 0~100。
     */
    public List<KnowledgeSearchHit> search(
            String query,
            int topK) {

        List<KnowledgeSearchHit> result =
                new ArrayList<>();

        if (!loaded) {
            Log.w(
                    TAG,
                    "search() called before load()"
            );
            return result;
        }

        String normalizedQuery =
                normalizeForSearch(query);

        if (normalizedQuery.isEmpty()) {
            return result;
        }

        for (KnowledgeEntry entry :
                entries) {

            double score =
                    calculateScore(
                            normalizedQuery,
                            entry
                    );

            if (score <= 0) {
                continue;
            }

            result.add(
                    new KnowledgeSearchHit(
                            entry,
                            score
                    )
            );
        }

        Collections.sort(
                result,
                new Comparator<KnowledgeSearchHit>() {
                    @Override
                    public int compare(
                            KnowledgeSearchHit a,
                            KnowledgeSearchHit b) {

                        return Double.compare(
                                b.score,
                                a.score
                        );
                    }
                }
        );

        if (result.size() > topK) {

            return new ArrayList<>(
                    result.subList(
                            0,
                            topK
                    )
            );
        }

        return result;
    }

    /**
     * 搜索最高命中的知识。
     */
    public KnowledgeSearchHit searchBest(
            String query) {

        List<KnowledgeSearchHit> hits =
                search(
                        query,
                        1
                );

        if (hits.isEmpty()) {
            return null;
        }

        return hits.get(0);
    }

    /**
     * 判断知识库是否包含某段文字。
     */
    public boolean contains(
            String keyword) {

        String normalized =
                normalizeForSearch(keyword);

        if (normalized.isEmpty()) {
            return false;
        }

        for (KnowledgeEntry entry :
                entries) {

            String text =
                    normalizeForSearch(
                            entry.getSearchText()
                    );

            if (text.contains(normalized)) {
                return true;
            }
        }

        return false;
    }

    // =========================================================
    // 搜索评分
    // =========================================================

    private double calculateScore(
            String query,
            KnowledgeEntry entry) {

        String text =
                normalizeForSearch(
                        entry.getSearchText()
                );

        if (text.isEmpty()) {
            return 0;
        }

        /*
         * 完整命中。
         */
        if (text.contains(query)) {
            return 100.0;
        }

        /*
         * 使用 2~4 字 ngram。
         *
         * 中文没有天然空格，
         * 所以不能只依赖 split(" ")。
         */
        Set<String> queryNgrams =
                buildNgrams(query);

        if (queryNgrams.isEmpty()) {
            return 0;
        }

        int matched = 0;
        int total = 0;

        for (String ngram :
                queryNgrams) {

            int weight =
                    ngram.length() >= 4
                            ? 4
                            : ngram.length() == 3
                              ? 2
                              : 1;

            total += weight;

            if (text.contains(ngram)) {
                matched += weight;
            }
        }

        if (total == 0) {
            return 0;
        }

        double ratio =
                (double) matched
                        / total;

        return ratio * 100.0;
    }

    private Set<String> buildNgrams(
            String text) {

        Set<String> result =
                new HashSet<>();

        int length =
                text.length();

        /*
         * 4 字片段
         */
        for (int i = 0;
             i + 4 <= length;
             i++) {

            String gram =
                    text.substring(
                            i,
                            i + 4
                    );

            if (isUsefulNgram(gram)) {
                result.add(gram);
            }
        }

        /*
         * 3 字片段
         */
        for (int i = 0;
             i + 3 <= length;
             i++) {

            String gram =
                    text.substring(
                            i,
                            i + 3
                    );

            if (isUsefulNgram(gram)) {
                result.add(gram);
            }
        }

        /*
         * 2 字片段
         */
        for (int i = 0;
             i + 2 <= length;
             i++) {

            String gram =
                    text.substring(
                            i,
                            i + 2
                    );

            if (isUsefulNgram(gram)) {
                result.add(gram);
            }
        }

        return result;
    }

    private boolean isUsefulNgram(
            String gram) {

        if (gram == null
                || gram.length() < 2) {
            return false;
        }

        /*
         * 去掉纯标点/符号。
         */
        for (int i = 0;
             i < gram.length();
             i++) {

            char c =
                    gram.charAt(i);

            if (Character.isLetterOrDigit(c)
                    || isChinese(c)) {
                return true;
            }
        }

        return false;
    }

    private boolean isChinese(char c) {

        return c >= '\u4e00'
                && c <= '\u9fff';
    }

    // =========================================================
    // JSON
    // =========================================================

    private String readAssetFile(
            Context context,
            String fileName)
            throws Exception {

        StringBuilder result =
                new StringBuilder();

        try (
                InputStream input =
                        context.getAssets()
                                .open(fileName);

                BufferedReader reader =
                        new BufferedReader(
                                new InputStreamReader(
                                        input,
                                        StandardCharsets.UTF_8
                                )
                        )
        ) {

            String line;

            while ((line =
                    reader.readLine()) != null) {

                result.append(line);
            }
        }

        return result.toString();
    }

    // =========================================================
    // 层级
    // =========================================================

    private String buildSectionPath(
            List<String> stack,
            int currentLevel) {

        StringBuilder result =
                new StringBuilder();

        for (int i = 0;
             i <= currentLevel
                     && i < stack.size();
             i++) {

            String value =
                    stack.get(i);

            if (value == null
                    || value.trim().isEmpty()) {
                continue;
            }

            if (result.length() > 0) {
                result.append(" > ");
            }

            result.append(value.trim());
        }

        return result.toString();
    }

    // =========================================================
    // 文本清洗
    // =========================================================

    private String normalizeText(
            String text) {

        if (text == null) {
            return "";
        }

        return text
                .replace('\u00A0', ' ')
                .replaceAll("\\s+", " ")
                .trim();
    }

    private String normalizeForSearch(
            String text) {

        if (text == null) {
            return "";
        }

        /*
         * 搜索时进一步去掉：
         *
         * 空格
         * 中文标点
         * 英文标点
         */
        return text
                .toLowerCase()
                .replaceAll(
                        "[\\s\\p{P}\\p{S}]+",
                        ""
                );
    }
}