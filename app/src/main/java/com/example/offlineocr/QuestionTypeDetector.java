package com.example.offlineocr;

public class QuestionTypeDetector {

    public static QuestionType detect(
            QuestionData question
    ) {

        if (question == null) {
            return QuestionType.UNKNOWN;
        }

        String typeText =
                question.typeText == null
                        ? ""
                        : question.typeText;

        String stem =
                question.stem == null
                        ? ""
                        : question.stem;

        String all =
                typeText + " " + stem;

        if (all.contains("多选题")) {
            return QuestionType.MULTIPLE;
        }

        if (all.contains("单选题")) {
            return QuestionType.SINGLE;
        }

        if (all.contains("判断题")) {
            return QuestionType.TRUE_FALSE;
        }

        if (all.contains("填空题")) {
            return QuestionType.FILL;
        }

        return QuestionType.UNKNOWN;
    }
}