package dev.loopy.desktop;

import java.net.InetAddress;
import java.net.Inet6Address;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.util.Arrays;
import java.util.Collections;

/** Host checks use numeric address bytes only and never make a DNS query. */
public final class RuntimeDnsTests {
    private static int passed;
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        passed++;
    }
    public static void main(String[] args) throws Exception {
        InetAddress first = InetAddress.getByAddress(new byte[]{(byte)192, 0, 2, 1});
        InetAddress second = InetAddress.getByAddress(new byte[]{(byte)198, 51, 100, 2});
        byte[] ipv6 = new byte[16]; ipv6[0]=0x20; ipv6[1]=1; ipv6[2]=0x0d; ipv6[3]=(byte)0xb8; ipv6[15]=1;
        InetAddress third = Inet6Address.getByAddress(null, ipv6, 0);
        String text = RuntimeDns.config(Arrays.asList(first, first, second, third));
        require(text.contains("nameserver 192.0.2.1\n"), "IPv4 address is not numeric");
        require(text.contains("nameserver 2001:db8:0:0:0:0:0:1\n"), "IPv6 address is missing");
        require(text.indexOf("nameserver 192.0.2.1\n")==text.lastIndexOf("nameserver 192.0.2.1\n"), "duplicate resolver");
        require(text.chars().allMatch(c -> c < 128), "configuration contains non-ASCII input");
        InetAddress named = InetAddress.getByAddress("unsafe\nnameserver 203.0.113.250",first.getAddress());
        require(RuntimeDns.config(Collections.singletonList(named)).equals(
            RuntimeDns.config(Collections.singletonList(first))), "host name injected resolver directives");
        String capped = RuntimeDns.config(Arrays.asList(first, second, third,
            InetAddress.getByAddress(new byte[]{(byte)203, 0, 113, 3})));
        require(!capped.contains("203.0.113.3"), "more than three nameservers");
        byte[] local6 = new byte[16]; local6[0]=(byte)0xfe; local6[1]=(byte)0x80; local6[15]=1;
        String scoped = RuntimeDns.config(Collections.singletonList(Inet6Address.getByAddress(null, local6, 7)));
        require(scoped.contains("nameserver fe80:0:0:0:0:0:0:1%7\n"), "numeric IPv6 scope is missing");
        String offline = RuntimeDns.config(Collections.emptyList());
        require(!offline.contains("nameserver ") && offline.contains("timeout:1 attempts:1"), "offline mode invents a resolver");
        Path root = Files.createTempDirectory("loopy-dns-test");
        try {
            Path etc=root.resolve("etc"); Files.createDirectories(etc);
            require(!RuntimeDns.customResolver(root), "missing resolver considered custom");
            Path resolver=etc.resolve("resolv.conf");
            Files.createFile(resolver);
            require(RuntimeDns.customResolver(root), "readable empty user resolver must remain custom");
            Files.setPosixFilePermissions(resolver, Collections.emptySet());
            require(!RuntimeDns.customResolver(root), "PRoot zero-mode bind placeholder blocks Android DNS");
            Files.setPosixFilePermissions(resolver, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            String stock = "# Resolver configuration file.\n# See resolv.conf(5) for details.\n";
            Files.writeString(resolver, stock);
            require(!RuntimeDns.customResolver(root), "stock Arch comment-only resolver blocks Android DNS");
            require(Files.readString(resolver).equals(stock), "stock image resolver was changed");
            Files.writeString(resolver, stock + "# user intentionally offline\n");
            require(RuntimeDns.customResolver(root), "edited resolver comments must remain custom");
            Files.write(etc.resolve("resolv.conf"), "nameserver 192.0.2.99\n".getBytes(StandardCharsets.US_ASCII));
            require(RuntimeDns.customResolver(root), "custom rootfs resolver is overwritten");
            Files.setPosixFilePermissions(resolver, Collections.emptySet());
            require(RuntimeDns.customResolver(root), "nonempty restricted resolver must remain custom");
            Files.setPosixFilePermissions(resolver, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            Files.delete(resolver); Files.createSymbolicLink(resolver, etc.resolve("missing"));
            require(RuntimeDns.customResolver(root), "custom symlink must remain custom");
            Path file=root.resolve("managed/resolv.conf"); Files.createDirectories(file.getParent());
            RuntimeDns.publish(file, Collections.singletonList(first));
            require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS), "managed resolver is not regular");
            require(Files.readString(file).equals(RuntimeDns.config(Collections.singletonList(first))), "atomic payload mismatch");
            RuntimeDns.publish(file, Collections.emptyList());
            require(Files.readString(file).equals(offline), "offline change retained stale DNS");
            Path outside=root.resolve("outside"); Files.writeString(outside,"preserve");
            Files.delete(file); Files.createSymbolicLink(file,outside);
            boolean rejected=false;
            try { RuntimeDns.publish(file, Collections.singletonList(first)); }
            catch (java.io.IOException expected) { rejected=true; }
            require(rejected && Files.readString(outside).equals("preserve"), "symlink target changed");
        } finally {
            try (java.util.stream.Stream<Path> paths=Files.walk(root)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (java.io.IOException error) { throw new RuntimeException(error); }
                });
            }
        }
        System.out.println("Runtime DNS: "+passed+" checks passed");
    }
}
