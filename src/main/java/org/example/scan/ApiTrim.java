package org.example.scan;

final class ApiTrim {
    private ApiTrim() {
    }

    static String trim(String s) {
        return s.length() <= 300 ? s : s.substring(0, 300) + "...";
    }
}
