package org.omaroid.surface;

import android.content.Context;
import android.os.Bundle;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

final class HomeCheck {
    interface Action { void run() throws IOException; }

    private static void reject(Action action) throws IOException {
        try { action.run(); throw new AssertionError("Unsafe transfer accepted"); }
        catch (IOException expected) {}
    }

    static void run(Context context,Bundle result) throws Exception {
        Path base=Files.createTempDirectory(context.getCacheDir().toPath(),"home-test-");
        Path secret=Files.write(base.resolve("private"),new byte[]{1,2,3});
        Path pending=Files.createDirectory(base.resolve(".home-transfer"));
        Files.write(pending.resolve("backup.zip"),new byte[]{1});
        Files.createSymbolicLink(pending.resolve("link"),secret);
        try (HomeFiles files=new HomeFiles(base)) {
            if (Files.exists(pending) || !Files.exists(secret)) throw new AssertionError("Staging cleanup");
            Path home=base.resolve("home");
            Path folder=Files.createDirectory(home.resolve("문서"));
            Files.createSymbolicLink(home.resolve("link"),secret);
            Files.createSymbolicLink(home.resolve("escape"),base);
            Files.createDirectory(home.resolve("empty"));
            Files.write(home.resolve(".profile"),new byte[]{42});
            Files.write(home.resolve("report\ufffd.txt"),new byte[]{0});
            Files.write(home.resolve("a\\b"),new byte[]{0});
            byte[] bytes="hello 한글 👋\n".getBytes(StandardCharsets.UTF_8);
            Path exchange=Files.createDirectory(base.resolve("exchange"));
            Exchange.receive(exchange,"한글.txt",new ByteArrayInputStream(bytes));
            reject(()->Exchange.receive(exchange,"한글.txt",new ByteArrayInputStream(new byte[0])));
            reject(()->Exchange.receive(exchange,"../private",new ByteArrayInputStream(bytes)));
            reject(()->Exchange.receive(exchange,"partial",new InputStream() {
                @Override public int read() throws IOException { throw new IOException("interrupted"); }
            }));
            if (Files.exists(exchange.resolve("partial"))) throw new AssertionError("Incomplete exchange");
            try (InputStream in=Exchange.open(exchange,"한글.txt")) {
                for (byte b:bytes) if (in.read()!=(b&255)) throw new AssertionError("Exchange mismatch");
                if (in.read()!=-1) throw new AssertionError("Exchange length");
            }
            Files.createSymbolicLink(exchange.resolve("link"),secret);
            try (InputStream ignored=Exchange.open(exchange,"link")) { throw new AssertionError("Followed link"); }
            catch (android.system.ErrnoException expected) { if (expected.errno!=android.system.OsConstants.ELOOP) throw expected; }
            result.putBoolean("exchange",true);
            files.receive("문서","hello.txt",new ByteArrayInputStream(bytes));
            reject(()->files.receive("문서","hello.txt",new ByteArrayInputStream(new byte[0])));
            reject(()->files.receive("","../private",new ByteArrayInputStream(bytes)));
            reject(()->files.receive("",".bashrc",new ByteArrayInputStream(bytes)));
            reject(()->files.receive("escape","private",new ByteArrayInputStream(bytes)));
            reject(()->files.send("","link",new ByteArrayOutputStream()));
            reject(()->files.send("escape","private",new ByteArrayOutputStream()));
            reject(()->files.receive("","partial",new InputStream() {
                @Override public int read() throws IOException { throw new IOException("Interrupted"); }
            }));
            if (Files.exists(home.resolve("partial")) || files.list("").contains("link")) throw new AssertionError("Unexpected file");
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            files.send("문서","hello.txt",out);
            if (!Arrays.equals(out.toByteArray(),bytes)) throw new AssertionError("Export");
            Path deep=home;
            for (int i=0;i<16;i++) deep=Files.createDirectory(deep.resolve("경".repeat(78)));
            Files.write(deep.resolve("x".repeat(90)),bytes);
            out.reset();
            if (files.backup(out)!=5 || files.list("").contains("report\ufffd.txt")) throw new AssertionError("Unexpected backup contents");
            byte[] backup=out.toByteArray();
            Files.write(folder.resolve("hello.txt"),new byte[]{9});
            Path restored=home.resolve(files.restore(new ByteArrayInputStream(backup)));
            if (!Arrays.equals(bytes,Files.readAllBytes(restored.resolve("문서/hello.txt")))
                    || !Arrays.equals(new byte[]{9},Files.readAllBytes(folder.resolve("hello.txt")))
                    || !Arrays.equals(new byte[]{42},Files.readAllBytes(restored.resolve(".profile")))
                    || !Files.isDirectory(restored.resolve("empty")) || Files.exists(restored.resolve("link"),LinkOption.NOFOLLOW_LINKS))
                throw new AssertionError("Non-destructive restore");
            Files.move(restored,home.resolve("verified"));
            int count=files.list("").size();
            reject(()->files.restore(new ByteArrayInputStream(backup,0,backup.length/2)));
            out.reset();
            try (ZipOutputStream zip=new ZipOutputStream(out)) {
                zip.setComment("Omaroid home 1");
                ZipEntry entry=new ZipEntry("damaged");
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(bytes.length);
                CRC32 crc=new CRC32();
                crc.update(bytes);
                entry.setCrc(crc.getValue());
                zip.putNextEntry(entry);
                zip.write(bytes);
            }
            byte[] corrupt=out.toByteArray();
            int at=0;
            while (at<=corrupt.length-bytes.length && !Arrays.equals(Arrays.copyOfRange(corrupt,at,at+bytes.length),bytes)) at++;
            if (at>corrupt.length-bytes.length) throw new AssertionError("Missing test payload");
            corrupt[at]^=1;
            reject(()->files.restore(new ByteArrayInputStream(corrupt)));
            for (String path : new String[]{"../private","/absolute","a/../../outside","..\\outside"}) {
                out.reset();
                try (ZipOutputStream zip=new ZipOutputStream(out)) {
                    zip.setComment("Omaroid home 1");
                    zip.putNextEntry(new ZipEntry(path));
                    zip.write(bytes);
                }
                reject(()->files.restore(new ByteArrayInputStream(out.toByteArray())));
            }
            if (files.list("").size()!=count || !Arrays.equals(new byte[]{1,2,3},Files.readAllBytes(secret))) throw new AssertionError("Restore escaped");
            result.putString("homeFiles","import,export,backup,restore,collision,interruption,links,traversal");
        } finally { ImageStore.remove(base); }
    }
}
