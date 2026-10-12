package dev.loopy.desktop;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Uses the exact complete-image descriptor and actual host free-space accounting. */
public final class ArchSpaceProbe {
    public static void main(String[] args) throws Exception {
        Path files = Path.of(args[1]); Files.createDirectories(files);
        ArchRootfsInstaller.Spec spec = new ArchRootfsInstaller.Spec(args[2], Long.parseLong(args[3]),
                                                                     Long.parseLong(args[4]), Integer.parseInt(args[5]));
        try {
            InputStream source = Files.newInputStream(Path.of(args[0]));
            ArchRootfsInstaller.install(files, source, spec);
            throw new AssertionError("this host should reject the full image before extraction");
        } catch (ArchRootfsInstaller.SpaceRequiredException insufficient) {
            try (java.util.stream.Stream<Path> children = Files.list(files)) {
                if (children.anyMatch(path -> !path.getFileName().toString().equals(".omarchy-install.lock")))
                    throw new AssertionError("preflight wrote an image before checking space");
            }
            System.out.println("{\"required_bytes\":" + insufficient.requiredBytes
                               + ",\"available_bytes\":" + insufficient.availableBytes
                               + ",\"full_image_extraction_started\":false}");
        }
    }
}
