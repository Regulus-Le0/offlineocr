package com.example.offlineocr;

public class KnowledgeEntry {

    public final int index;
    public final int level;
    public final int pageNum;

    public final String subType;
    public final String text;
    public final String markdownContent;

    /**
     * 根据 level 拼出来的层级路径。
     *
     * 例如：
     * XX银行数字人民币业务管理办法
     *   第一章总则
     *      第二条数字人民币概述
     */
    public final String sectionPath;

    public KnowledgeEntry(
            int index,
            int level,
            int pageNum,
            String subType,
            String text,
            String markdownContent,
            String sectionPath) {

        this.index = index;
        this.level = level;
        this.pageNum = pageNum;
        this.subType = subType;
        this.text = text;
        this.markdownContent = markdownContent;
        this.sectionPath = sectionPath;
    }

    /**
     * 用于搜索的完整文本。
     */
    public String getSearchText() {

        StringBuilder sb =
                new StringBuilder();

        if (sectionPath != null) {
            sb.append(sectionPath)
                    .append(" ");
        }

        if (text != null) {
            sb.append(text)
                    .append(" ");
        }

        if (markdownContent != null) {
            sb.append(markdownContent);
        }

        return sb.toString();
    }

    @Override
    public String toString() {

        return "KnowledgeEntry{" +
                "index=" + index +
                ", level=" + level +
                ", pageNum=" + pageNum +
                ", subType='" + subType + '\'' +
                ", sectionPath='" + sectionPath + '\'' +
                ", text='" + text + '\'' +
                '}';
    }
}