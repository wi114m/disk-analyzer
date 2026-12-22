package com.diskanalyzer.model;

public record FolderHint(Verdict verdict, String title, String advice) {

    public enum Verdict {
        SAFE("Можна видалити"),
        REVIEW("Перевірте вміст"),
        MANAGED("Через свою програму"),
        PROGRAM("Програма"),
        KEEP("Не чіпати"),
        INFO("Довідка");

        private final String label;

        Verdict(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }
}
