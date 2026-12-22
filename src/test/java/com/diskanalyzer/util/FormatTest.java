package com.diskanalyzer.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FormatTest {

    @Test
    void formatsSizes() {
        assertEquals("0 Б", Format.size(0));
        assertEquals("1023 Б", Format.size(1023));
        assertEquals("1,00 КБ", Format.size(1024));
        assertEquals("1,50 МБ", Format.size(1024 * 1024 * 3 / 2));
        assertEquals("15,0 ГБ", Format.size(15L * 1024 * 1024 * 1024));
        assertEquals("512 ГБ", Format.size(512L * 1024 * 1024 * 1024));
    }

    @Test
    void formatsPercent() {
        assertEquals("42,5 %", Format.percent(0.425));
    }

    @Test
    void filesAgreeWithTheNumber() {
        assertEquals("1 файл", Format.files(1));
        assertEquals("3 файли", Format.files(3));
        assertEquals("5 файлів", Format.files(5));
        assertEquals("11 файлів", Format.files(11));
        assertEquals("12 файлів", Format.files(12));
        assertEquals("21 файл", Format.files(21));
    }
}
