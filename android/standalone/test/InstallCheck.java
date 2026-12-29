package org.omaroid.surface;

import android.content.Context;
import android.os.Bundle;
import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class InstallCheck {
    static void run(Context context, Bundle result) throws Exception {
        Path tmp=Files.createTempDirectory(context.getCacheDir().toPath(),"image-check");
        try {
            AtomicBoolean stop=new AtomicBoolean();
            ImageStore images=new ImageStore(context.getAssets(),tmp.toFile(),(s,n)->{ if (n>0) stop.set(true); },stop::get);
            Path home=Files.createDirectory(tmp.resolve("home"));
            Path sentinel=Files.write(home.resolve("document"),new byte[]{42});
            try {
                images.install("desktop","surface");
                throw new AssertionError("Cancelled image published");
            } catch (InterruptedException expected) {
                if (Files.exists(tmp.resolve(".pending-desktop"))) throw new AssertionError("Staging left behind");
            }
            Files.createSymbolicLink(tmp.resolve(".pending-desktop"),home);
            images=new ImageStore(context.getAssets(),tmp.toFile(),(s,n)->{},()->false);
            File kit=images.install("desktop","surface");
            if (!kit.equals(images.install("desktop","surface"))) throw new AssertionError("Not reused");
            File arch=images.install("arch","surface");
            String key="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
            Path old=Files.createDirectory(tmp.resolve("desktop-"+key));
            Files.write(old.resolve(".ready"),key.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            Files.createSymbolicLink(old.resolve("shortcut"),home);
            java.util.Set<String> approved=images.obsolete(arch,kit);
            Path later=Files.createDirectory(tmp.resolve("arch-"+key));
            Files.write(later.resolve(".ready"),key.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            if (images.prune(arch,kit,approved)!=1 || Files.exists(old) || !Files.exists(later)) throw new AssertionError("Wrong retired image count");
            if (!Files.isRegularFile(sentinel) || Files.readAllBytes(sentinel)[0]!=42) throw new AssertionError("Home changed");
            Path marker=kit.toPath().resolve(".ready");
            Files.delete(marker);
            Files.createSymbolicLink(marker,sentinel);
            try {
                images.install("desktop","surface");
                throw new AssertionError("Invalid receipt accepted");
            } catch (IOException expected) {
                if (!expected.getMessage().startsWith("Invalid installed image")) throw expected;
            }
            result.putString("installer","cancel,retry,reuse,prune,links");
        } finally { ImageStore.remove(tmp); }
    }
}
