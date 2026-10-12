package dev.loopy.desktop;

import java.util.ArrayDeque;

/** Modern Hangul two-set composition. Emits edits to the one current preedit character. */
public final class HangulComposer {
    public static final class Edit {
        public final int backspaces;
        public final String text;
        Edit(int backspaces, String text) { this.backspaces = backspaces; this.text = text; }
    }
    private static final String INITIAL = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ";
    private static final String FINAL = " ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ";
    private static final String VOWEL = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ";
    private static final String KEYS = "rRseEfaqQtTdwWczxvgkoiOjpuPhynbml";
    private static final String JAMO = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎㅏㅐㅑㅒㅓㅔㅕㅖㅗㅛㅜㅠㅡㅣ";
    private final ArrayDeque<int[]> history = new ArrayDeque<>();
    private int initial = -1, vowel = -1, tail;

    public Edit key(char key) {
        String old = render();
        int at = KEYS.indexOf(key);
        if (at < 0 && Character.isUpperCase(key)) at = KEYS.indexOf(Character.toLowerCase(key));
        if (at < 0) { commit(); return new Edit(old.isEmpty() ? 0 : 1, old + key); }
        char jamo = JAMO.charAt(at);
        history.push(new int[]{initial, vowel, tail});
        String committed = VOWEL.indexOf(jamo) >= 0 ? addVowel(VOWEL.indexOf(jamo)) : addConsonant(jamo);
        return new Edit(old.isEmpty() ? 0 : 1, committed + render());
    }
    public Edit backspace() {
        if (render().isEmpty()) return new Edit(1, "");
        if (history.isEmpty()) commit();
        else {
            int[] before = history.pop();
            initial = before[0]; vowel = before[1]; tail = before[2];
        }
        return new Edit(1, render());
    }
    public void commit() { initial = vowel = -1; tail = 0; history.clear(); }
    public boolean composing() { return !render().isEmpty(); }
    private String addConsonant(char jamo) {
        int next = INITIAL.indexOf(jamo), nextTail = FINAL.indexOf(jamo);
        if (initial < 0 && vowel < 0) { initial = next; return ""; }
        if (initial >= 0 && vowel >= 0 && tail == 0 && nextTail > 0) { tail = nextTail; return ""; }
        if (initial >= 0 && vowel >= 0 && tail != 0) {
            int joined = compoundTail(tail, nextTail);
            if (joined != 0) { tail = joined; return ""; }
        }
        String committed = render();
        commit(); initial = next;
        history.push(new int[]{-1, -1, 0});
        return committed;
    }
    private String addVowel(int next) {
        if (vowel < 0) { vowel = next; return ""; }
        if (tail == 0) {
            int joined = compoundVowel(vowel, next);
            if (joined >= 0) { vowel = joined; return ""; }
            String committed = render(); commit(); vowel = next;
            history.push(new int[]{-1, -1, 0});
            return committed;
        }
        int[] split = splitTail(tail);
        tail = split[0];
        String committed = render();
        int moved = INITIAL.indexOf(FINAL.charAt(split[1]));
        commit(); initial = moved;
        history.push(new int[]{-1, -1, 0});
        history.push(new int[]{initial, -1, 0});
        vowel = next;
        return committed;
    }
    private String render() {
        if (initial < 0) return vowel < 0 ? "" : String.valueOf(VOWEL.charAt(vowel));
        if (vowel < 0) return String.valueOf(INITIAL.charAt(initial));
        return String.valueOf((char) (0xac00 + (initial * 21 + vowel) * 28 + tail));
    }
    private static int compoundVowel(int first, int second) {
        if (first == 8) { if (second == 0) return 9; if (second == 1) return 10; if (second == 20) return 11; }
        if (first == 13) { if (second == 4) return 14; if (second == 5) return 15; if (second == 20) return 16; }
        if (first == 18 && second == 20) return 19;
        return -1;
    }
    private static int compoundTail(int a, int b) {
        if (a == 1 && b == 19) return 3;
        if (a == 4) { if (b == 22) return 5; if (b == 27) return 6; }
        if (a == 8) {
            int[] seconds = {1, 16, 17, 19, 25, 26, 27};
            for (int i = 0; i < seconds.length; i++) if (b == seconds[i]) return 9 + i;
        }
        if (a == 17 && b == 19) return 18;
        return 0;
    }
    private static int[] splitTail(int value) {
        if (value == 3) return new int[]{1, 19};
        if (value == 5) return new int[]{4, 22};
        if (value == 6) return new int[]{4, 27};
        if (value >= 9 && value <= 15) return new int[]{8, new int[]{1, 16, 17, 19, 25, 26, 27}[value - 9]};
        if (value == 18) return new int[]{17, 19};
        return new int[]{0, value};
    }
}
