package dev.loopy.desktop;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Handler;
import android.os.HandlerThread;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Inet6Address;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** Default-network DNS is a private file bind; custom guest resolver files remain owned by the guest. */
final class RuntimeDns implements AutoCloseable {
    private static final Object LOCK = new Object();
    private static RuntimeDns observed;
    private final ConnectivityManager connectivity;
    private final Path file;
    private final HandlerThread thread = new HandlerThread("loopy-dns");
    private final Handler handler;
    private Network defaultNetwork;
    private boolean closed, registered;
    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) {
            synchronized (LOCK) {
                if (closed) return;
                if (!network.equals(defaultNetwork)) update(Collections.emptyList());
                defaultNetwork = network;
            }
        }
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
            synchronized (LOCK) {
                // Callback arguments are the snapshot; synchronous getters here can return stale data.
                if (!closed && network.equals(defaultNetwork)) update(properties.getDnsServers());
            }
        }
        @Override public void onLost(Network network) {
            synchronized (LOCK) {
                if (closed || !network.equals(defaultNetwork)) return;
                defaultNetwork = null;
                update(Collections.emptyList());
            }
        }
    };

    RuntimeDns(Context context) throws IOException {
        connectivity = context.getSystemService(ConnectivityManager.class);
        file = managedFile(context);
        thread.start();
        handler = new Handler(thread.getLooper());
        synchronized (LOCK) {
            seed();
            observed = this;
        }
        try {
            if (connectivity != null) {
                connectivity.registerDefaultNetworkCallback(callback, handler);
                registered = true;
            }
        } catch (RuntimeException unavailable) {
            // An offline desktop remains useful when network information is unavailable.
            close();
        }
    }

    /** Called before PRoot launch, also covering read-only commands without a running Service. */
    static Path prepare(Context context, Path root) {
        if (customResolver(root)) return null;
        synchronized (LOCK) {
            try {
                Path path = managedFile(context);
                if (observed != null && !observed.closed && path.equals(observed.file))
                    return Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) ? path : null;
                ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
                Network network = manager == null ? null : manager.getActiveNetwork();
                LinkProperties properties = network == null ? null : manager.getLinkProperties(network);
                publish(path, properties == null ? Collections.emptyList() : properties.getDnsServers());
                return path;
            } catch (IOException | RuntimeException unavailable) {
                return null; // No resolver file must never prevent offline/local programs from starting.
            }
        }
    }

    private void seed() {
        try {
            defaultNetwork = connectivity == null ? null : connectivity.getActiveNetwork();
            LinkProperties properties = defaultNetwork == null ? null : connectivity.getLinkProperties(defaultNetwork);
            update(properties == null ? Collections.emptyList() : properties.getDnsServers());
        } catch (RuntimeException unavailable) {
            defaultNetwork = null;
            update(Collections.emptyList());
        }
    }
    private void update(List<InetAddress> addresses) {
        try { publish(file, addresses); }
        catch (IOException | RuntimeException unavailable) { /* Keep a regular file, if any; do not block the guest. */ }
    }

    private static Path managedFile(Context context) throws IOException {
        Path base = context.getFilesDir().toPath().toRealPath();
        Path directory = base.resolve("runtime-dns");
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("DNS directory must be app-owned and regular");
        } else Files.createDirectory(directory);
        return directory.resolve("resolv.conf");
    }

    static boolean customResolver(Path root) {
        Path resolver = root.resolve("etc/resolv.conf");
        if (!Files.exists(resolver, LinkOption.NOFOLLOW_LINKS)) return false;
        try {
            // Arch's filesystem package ships this exact, comment-only template.
            // It has no resolver configuration. Bind Android DNS over it without
            // editing the image; even a one-byte user change remains authoritative.
            byte[] stock = "# Resolver configuration file.\n# See resolv.conf(5) for details.\n"
                .getBytes(StandardCharsets.US_ASCII);
            if (Files.isRegularFile(resolver, LinkOption.NOFOLLOW_LINKS)
                    && Files.size(resolver) == stock.length
                    && java.util.Arrays.equals(Files.readAllBytes(resolver), stock)) return false;
            // PRoot creates a zero-byte, mode-000 bind destination when absent.
            // A killed session can leave it behind; it contains no user settings.
            // Bind over that sentinel without deleting or editing the guest file.
            return !Files.isRegularFile(resolver, LinkOption.NOFOLLOW_LINKS)
                || Files.size(resolver) != 0
                || !Files.getPosixFilePermissions(resolver, LinkOption.NOFOLLOW_LINKS).isEmpty();
        } catch (IOException | RuntimeException unavailable) {
            return true; // Preserve an existing resolver when metadata cannot be read.
        }
    }

    /** Build only numeric address literals; no host name/domain/property text enters this file. */
    static String config(List<InetAddress> addresses) {
        LinkedHashSet<String> servers = new LinkedHashSet<>();
        if (addresses != null) for (InetAddress address : addresses) {
            if (address == null) continue;
            byte[] bytes = address.getAddress();
            StringBuilder numeric = new StringBuilder();
            if (bytes.length == 4) {
                for (int i=0;i<4;i++) { if (i>0) numeric.append('.'); numeric.append(bytes[i]&255); }
            } else if (bytes.length == 16) {
                for (int i=0;i<16;i+=2) {
                    if (i>0) numeric.append(':');
                    numeric.append(Integer.toHexString(((bytes[i]&255)<<8)|(bytes[i+1]&255)));
                }
                if (address instanceof Inet6Address && ((Inet6Address)address).getScopeId()>0)
                    numeric.append('%').append(((Inet6Address)address).getScopeId());
            } else continue;
            servers.add(numeric.toString());
            if (servers.size()==3) break; // musl's resolver accepts at most three servers.
        }
        StringBuilder result = new StringBuilder("# Android default-network DNS; no public fallback.\n");
        result.append(servers.isEmpty() ? "options timeout:1 attempts:1\n" : "options timeout:2 attempts:1\n");
        for (String server : servers) result.append("nameserver ").append(server).append('\n');
        return result.toString();
    }

    static void publish(Path destination, List<InetAddress> addresses) throws IOException {
        if (!Files.isDirectory(destination.getParent(), LinkOption.NOFOLLOW_LINKS)
            || Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("DNS file must be app-owned and regular");
        byte[] bytes = config(addresses).getBytes(StandardCharsets.US_ASCII);
        if (Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS) && Files.size(destination)<=1024
            && java.util.Arrays.equals(bytes,Files.readAllBytes(destination))) return;
        Path temporary = Files.createTempFile(destination.getParent(), ".dns-", ".tmp");
        try {
            Files.write(temporary,bytes);
            Files.move(temporary,destination,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }

    @Override public void close() {
        synchronized (LOCK) {
            if (closed) return;
            closed = true;
            if (observed==this) observed = null;
        }
        if (registered) {
            try { connectivity.unregisterNetworkCallback(callback); }
            catch (RuntimeException alreadyUnavailable) { }
            registered = false;
        }
        handler.removeCallbacksAndMessages(null);
        thread.quitSafely();
    }
}
