package dev.loopy.desktop;

import java.nio.charset.StandardCharsets;

/** No Android invocation: exercise the actual bounded proc-status/stat parsers. */
public final class AndroidInsideShellIdentityTests {
    private static int assertions;
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
    private static String status() { return "Name:\tpublic\nTgid:\t321\nPid:\t321\nUid:\t2000\t2000\t2000\t2000\n"; }
    private static void valid(String value) throws Exception {
        AndroidInsideShell.parseIdentity(bytes(value), 321, 2000); assertions++;
    }
    private static void denied(String value) throws Exception {
        boolean rejected = false;
        try { AndroidInsideShell.parseIdentity(bytes(value), 321, 2000); }
        catch (Exception expected) { rejected = true; }
        if (!rejected) throw new AssertionError("identity-admitted"); assertions++;
    }
    public static void main(String[] args) throws Exception {
        valid(status());
        valid(status().replace("Name:\tpublic", "Name:\tcomm with ) chars"));
        denied(status().replace("2000\t2000\t2000\t2000", "2000\t2000\t2000"));
        denied(status() + "Uid:\t2000\t2000\t2000\t2000\n");
        denied(status().replace("2000\t2000\t2000\t2000", "2000\t10330\t2000\t2000"));
        denied(status().replace("Pid:\t321", "Pid:\t322"));
        denied(status().replace("Tgid:\t321", "Tgid:\t322"));
        denied(status() + "Pid:\t321\n");
        denied(status().replace("Uid:", "Other:"));
        denied(status().replace("2000\t2000\t2000\t2000", "2000\tno\t2000\t2000"));
        denied(new String(new char[16385]).replace('\0', 'x'));
        StringBuilder stat = new StringBuilder("321 (comm with ) chars) S");
        for (int field = 4; field < 22; field++) stat.append(" 0");
        stat.append(" 74997211 0\n");
        if (AndroidInsideShell.parseBirth(bytes(stat.toString()), 321) != 74997211L)
            throw new AssertionError("birth"); assertions++;
        boolean zombie = false;
        try { AndroidInsideShell.parseBirth(bytes(stat.toString().replace(") S", ") Z")), 321); }
        catch (Exception expected) { zombie = true; }
        if (!zombie) throw new AssertionError("zombie"); assertions++;
        System.out.println("AndroidInsideShellIdentityTests " + assertions + " assertions");
    }
}
