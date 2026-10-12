import dev.loopy.desktop.HangulComposer;

public final class HangulTests {
    public static void main(String[] args) {
        expect("gksrmf", "한글");
        expect("dkssudgktpdy", "안녕하세요");
        expect("rhk", "과");
        expect("rkqt", "값");
        expect("rkqtdl", "값이");
        expect("Rk", "까");
        expect("rkrk", "가가");
        expect("gksrmf abc", "한글 뮻");
        HangulComposer composer = new HangulComposer();
        composer.key('r'); composer.key('h'); composer.key('k');
        require(composer.backspace().text.equals("고"), "compound vowel undo");
        require(composer.backspace().text.equals("ㄱ"), "simple vowel undo");
        require(composer.backspace().text.isEmpty(), "initial undo");
        require(composer.backspace().backspaces == 1, "empty composition deletes application character");
        composer.key('r'); composer.commit();
        require(composer.key('k').backspaces == 0, "commit prevents edits to previous application text");
        System.out.println("PASS Hangul composer: 13 two-set composition/undo scenarios");
    }
    private static void expect(String keys, String wanted) {
        HangulComposer composer = new HangulComposer();
        StringBuilder document = new StringBuilder();
        for (char key : keys.toCharArray()) {
            HangulComposer.Edit edit = composer.key(key);
            if (edit.backspaces != 0) document.setLength(document.length() - edit.backspaces);
            document.append(edit.text);
        }
        require(document.toString().equals(wanted), keys + " -> " + document + " expected " + wanted);
    }
    private static void require(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }
}
