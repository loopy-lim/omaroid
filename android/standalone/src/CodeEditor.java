package org.omaroid.surface;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class CodeEditor {
    static final String VERSION="1.151.1";
    static final String URL="https://vscode.download.prss.microsoft.com/dbazure/download/stable/5333c1dd678257d8b3d71cbd683e0923ad2d3d0d/code-stable-arm64-1797642897.tar.gz";
    static final String SHA="29b3a13fb1e730602330c96406a97a3afb57f95c9ec5d20e9fb59acd4b639404";
    static final long SIZE=339801465,EXPANDED=926734984;

    private static boolean complete(Path path) {
        for (String name : new String[]{"code","bin/code","resources/app/out/cli.js","resources/app/product.json"}) {
            if (!Files.isRegularFile(path.resolve(name),LinkOption.NOFOLLOW_LINKS)) return false;
        }
        return Files.isExecutable(path.resolve("code")) && Files.isExecutable(path.resolve("bin/code"));
    }

    static File install(File base,File root,String lib,RemoteImages remote,ImageStore.Progress progress,BooleanSupplier cancelled) throws Exception {
        Path dest=base.toPath().resolve("editor-"+SHA), stage=base.toPath().resolve(".pending-editor");
        Path old=base.toPath().resolve(".previous-editor-"+SHA);
        ImageStore.remove(stage);
        if (!Files.exists(dest,LinkOption.NOFOLLOW_LINKS) && Files.exists(old,LinkOption.NOFOLLOW_LINKS))
            Files.move(old,dest,StandardCopyOption.ATOMIC_MOVE);
        boolean present=Files.exists(dest,LinkOption.NOFOLLOW_LINKS);
        if (present && ImageStore.owned(dest.toFile(),SHA) && complete(dest) && !remote.repair) {
            ImageStore.remove(old);
            return dest.toFile();
        }
        if (!remote.requested) throw new IOException("VS Code installation required");
        Path archive=remote.editorArchive();
        progress.update("unpack-editor",0);
        File tmp=ImageStore.directory(base,"editor-tmp");
        Files.createDirectory(stage);
        try {
            ProcessBuilder command=new ProcessBuilder(lib+"/libproot.so","-r",root.getPath(),"--kill-on-exit","-i","1000:1000","-w","/",
                    "-b","/dev","-b","/proc","-b",stage+":/tmp","/usr/bin/bsdtar","-x","-f","-","-C","/tmp","--strip-components","1","--no-same-owner");
            command.environment().clear();
            command.environment().put("PROOT_LOADER",lib+"/libloader.so");
            command.environment().put("PROOT_TMP_DIR",tmp.getPath());
            command.environment().put("PROOT_EXITKILL","1");
            command.redirectInput(archive.toFile()).redirectOutput(new File("/dev/null")).redirectError(new File("/dev/null"));
            Process unpack=command.start();
            try {
                for (int n=0;!unpack.waitFor(250,TimeUnit.MILLISECONDS);n++) {
                    if (cancelled.getAsBoolean()) throw new InterruptedException();
                    if (n>=1200) throw new IOException("VS Code extraction timeout");
                }
                if (unpack.exitValue()!=0 || !complete(stage)) throw new IOException("Incomplete VS Code installation");
            } finally {
                if (unpack.isAlive()) unpack.destroyForcibly().waitFor();
            }
            Files.write(stage.resolve(".ready"),SHA.getBytes(StandardCharsets.US_ASCII),StandardOpenOption.CREATE_NEW);
            if (cancelled.getAsBoolean()) throw new InterruptedException();
            ImageStore.remove(old);
            if (present) Files.move(dest,old,StandardCopyOption.ATOMIC_MOVE);
            try { Files.move(stage,dest,StandardCopyOption.ATOMIC_MOVE); }
            catch (IOException failure) {
                if (present) Files.move(old,dest,StandardCopyOption.ATOMIC_MOVE);
                throw failure;
            }
            Files.delete(archive);
            ImageStore.remove(old);
            return dest.toFile();
        } finally { ImageStore.remove(stage); }
    }
}
