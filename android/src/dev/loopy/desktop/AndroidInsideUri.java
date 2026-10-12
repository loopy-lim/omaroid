package dev.loopy.desktop;

import java.net.URI;
import java.net.URISyntaxException;

/** A bounded serialized URI. Validation neither resolves hosts nor rewrites the input. */
public final class AndroidInsideUri {
    public static final String BROWSER = "org.chromium.chrome/com.google.android.apps.chrome.Main";
    public static final int MAXIMUM = 2048;

    public static String initial(AndroidInsideProtocol.Target target, String value) {
        check(target != null && BROWSER.equals(target.component));
        return validate(value);
    }
    public static String validate(String value) {
        check(value != null && value.length() >= 1 && value.length() <= MAXIMUM);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            check(c >= 33 && c <= 126 && "\\<>\"{}|^`".indexOf(c) < 0);
        }
        try {
            URI parsed = new URI(value);
            String scheme = parsed.getScheme(), authority = parsed.getRawAuthority();
            check(scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                && !parsed.isOpaque() && authority != null && !authority.isEmpty()
                && parsed.getRawUserInfo() == null && authority.indexOf('@') < 0 && authority.indexOf('%') < 0);
            int authorityStart = scheme.length() + 3, authorityEnd = authorityStart + authority.length();
            for (int i = 0; i < value.length(); i++)
                if (i < authorityStart || i >= authorityEnd) check(value.charAt(i) != '[' && value.charAt(i) != ']');
            String host, suffix;
            if (authority.startsWith("[")) {
                int end = authority.indexOf(']');
                check(end > 1 && authority.indexOf('[', 1) < 0 && authority.indexOf(']', end + 1) < 0
                    && parsed.getHost() != null);
                host = authority.substring(1, end); suffix = authority.substring(end + 1);
                check(host.indexOf(':') >= 0);
                if (host.indexOf('.') >= 0) ipv4Tail(host.substring(host.lastIndexOf(':') + 1));
            } else {
                check(authority.indexOf('[') < 0 && authority.indexOf(']') < 0);
                int colon = authority.indexOf(':');
                check(colon < 0 || authority.indexOf(':', colon + 1) < 0);
                host = colon < 0 ? authority : authority.substring(0, colon);
                suffix = colon < 0 ? "" : authority.substring(colon);
                dns(host);
            }
            if (!suffix.isEmpty()) {
                check(suffix.charAt(0) == ':' && suffix.length() > 1);
                int port = 0;
                for (int i = 1; i < suffix.length(); i++) {
                    char c = suffix.charAt(i); check(c >= '0' && c <= '9');
                    port = port * 10 + c - '0'; check(port <= 65535);
                }
                check(port >= 1);
            }
        } catch (URISyntaxException invalid) { throw new IllegalArgumentException("inside-uri"); }
        return value;
    }
    private static void ipv4Tail(String tail) {
        String[] octets = tail.split("\\.", -1); check(octets.length == 4);
        for (String octet : octets) {
            check(octet.length() >= 1 && octet.length() <= 3
                && (octet.length() == 1 || octet.charAt(0) != '0'));
            int number = 0;
            for (int i = 0; i < octet.length(); i++) {
                char c = octet.charAt(i); check(c >= '0' && c <= '9'); number = number * 10 + c - '0';
            }
            check(number <= 255);
        }
    }
    private static void dns(String host) {
        check(!host.isEmpty() && host.length() <= 253);
        String plain = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        String[] labels = plain.split("\\.", -1); boolean numeric = labels.length == 4;
        for (String label : labels) {
            check(label.length() >= 1 && label.length() <= 63
                && label.matches("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"));
            numeric &= label.matches("[0-9]+");
        }
        if (numeric) for (String label : labels) {
            int octet = 0;
            for (int i = 0; i < label.length(); i++) { octet = octet * 10 + label.charAt(i) - '0'; check(octet <= 255); }
        }
    }
    private static void check(boolean allowed) {
        if (!allowed) throw new IllegalArgumentException("inside-uri");
    }
    private AndroidInsideUri() { }
}
