package ru.loxylon.mlwatch;

final class Appearance {
    static final String[] THEMES = {"Графит", "AMOLED", "Полночь", "Тёмный лес"};
    static final int[][] PALETTES = {
            {0xFF101312, 0xFF1C211F, 0xFFA3E2C4},
            {0xFF000000, 0xFF151515, 0xFFE0E0E0},
            {0xFF0D1220, 0xFF192238, 0xFFA8BCFF},
            {0xFF0C1714, 0xFF172A24, 0xFF9ED6B7}};
    static int[] palette(int index) { return PALETTES[Math.max(0, Math.min(PALETTES.length - 1, index))]; }
}
