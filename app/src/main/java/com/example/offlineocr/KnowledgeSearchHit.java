package com.example.offlineocr;

public class KnowledgeSearchHit {

    public final KnowledgeEntry entry;
    public final double score;

    public KnowledgeSearchHit(
            KnowledgeEntry entry,
            double score) {

        this.entry = entry;
        this.score = score;
    }

    @Override
    public String toString() {

        return "KnowledgeSearchHit{" +
                "score=" + score +
                ", entry=" + entry +
                '}';
    }
}