package org.omaroid.surface;

import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.zip.*;

final class HomeFiles implements AutoCloseable {
    private static final long LIMIT=8L*1024*1024*1024;
    private static final int ENTRIES=100000;
    private static final int MAX_PATH_BYTES=3800;
    private static final String FORMAT="Omaroid home 1";
    private final FileChannel session;
    private final FileLock lock;
    private final Path staging,home;
    private final byte[] buffer=new byte[131072];

    HomeFiles(Path base) throws IOException {
        staging=base.resolve(".home-transfer");
        home=base.resolve("home");
        session=FileChannel.open(base.resolve("session.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
        try {
            lock=session.tryLock();
            if (lock==null) throw new IOException("Desktop running");
            ImageStore.remove(staging);
            if (!Files.exists(home,LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(home);
            if (!Files.isDirectory(home,LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid home");
        } catch (IOException | RuntimeException error) {
            session.close();
            throw error;
        }
    }

    @Override public void close() throws IOException {
        try { lock.release(); } finally { session.close(); }
    }

    private static boolean supported(String name) {
        return name!=null && !name.isEmpty() && !name.equals(".") && !name.equals("..") && name.indexOf('/')<0
                && name.indexOf('\\')<0 && name.indexOf('\ufffd')<0 && name.chars().noneMatch(Character::isISOControl);
    }

    private static String component(String name) throws IOException {
        if (!supported(name)) throw new IOException("Invalid filename");
        return name;
    }

    private Path directory(String relative) throws IOException {
        Path dir=home;
        if (!relative.isEmpty()) for (String name : relative.split("/",-1)) {
            dir=dir.resolve(component(name));
            if (!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid directory");
        }
        return dir;
    }

    List<String> list(String relative) throws IOException {
        List<String> items=new ArrayList<>();
        try (DirectoryStream<Path> paths=Files.newDirectoryStream(directory(relative))) {
            for (Path path : paths) {
                String name=path.getFileName().toString();
                if (!supported(name)) continue;
                if (Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)) items.add(name+"/");
                else if (Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) items.add(name);
            }
        }
        items.sort(Comparator.comparing((String s)->!s.endsWith("/")).thenComparing(String::compareTo));
        return items;
    }

    private long copy(InputStream in,OutputStream out,long limit) throws IOException {
        long total=0;
        for (int n;(n=in.read(buffer))!=-1;) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if ((total+=n)>limit) throw new IOException("File too large");
            out.write(buffer,0,n);
        }
        return total;
    }

    void receive(String relative,String name,InputStream in) throws IOException {
        Path dest=directory(relative).resolve(component(name));
        if (name.startsWith(".")) throw new IOException("Hidden import");
        if (Files.exists(dest,LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(name);
        try {
            try (OutputStream out=Files.newOutputStream(staging,StandardOpenOption.CREATE_NEW)) { copy(in,out,LIMIT); }
            Files.move(staging,dest);
        } finally { Files.deleteIfExists(staging); }
    }

    void send(String relative,String name,OutputStream out) throws IOException {
        Path file=directory(relative).resolve(component(name));
        if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) throw new IOException("Not a file");
        try (InputStream in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) { copy(in,out,LIMIT); }
    }

    int backup(OutputStream target) throws IOException {
        int skipped=0,count=0;
        long remaining=LIMIT;
        try (ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(target));
             java.util.stream.Stream<Path> walk=Files.walk(home,128)) {
            zip.setLevel(1);
            Iterator<Path> entries=walk.iterator();
            paths: while (entries.hasNext()) {
                Path path=entries.next();
                if (path.equals(home)) continue;
                BasicFileAttributes info=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if (!info.isRegularFile() && !info.isDirectory()) { skipped++; continue; }
                Path relative=home.relativize(path);
                for (Path part : relative) if (!supported(part.toString())) { skipped++; continue paths; }
                if (relative.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>MAX_PATH_BYTES) { skipped++; continue; }
                if (++count>ENTRIES || relative.getNameCount()>=128) throw new IOException("Too many entries");
                ZipEntry entry=new ZipEntry(relative+(info.isDirectory() ? "/" : ""));
                entry.setTime(info.lastModifiedTime().toMillis());
                if (info.isRegularFile() && Files.isExecutable(path)) entry.setComment("executable");
                zip.putNextEntry(entry);
                if (info.isRegularFile()) {
                    try (InputStream in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
                        long bytes=copy(in,zip,remaining);
                        if (bytes!=info.size()) throw new IOException("File changed");
                        remaining-=bytes;
                    }
                }
                zip.closeEntry();
            }
            zip.setComment(FORMAT);
        }
        return skipped;
    }

    String restore(InputStream source) throws IOException {
        Path temp=Files.createDirectory(staging);
        try {
            Path archive=temp.resolve("backup.zip"),stage=Files.createDirectory(temp.resolve("files"));
            try (OutputStream out=Files.newOutputStream(archive,StandardOpenOption.CREATE_NEW)) { copy(source,out,LIMIT+512L*1024*1024); }
            try (ZipFile zip=new ZipFile(archive.toFile())) {
                if (!FORMAT.equals(zip.getComment()) || zip.size()>ENTRIES) throw new IOException("Not an Omaroid backup");
                long remaining=LIMIT;
                Enumeration<? extends ZipEntry> entries=zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry=entries.nextElement();
                    String name=entry.getName();
                    if (entry.isDirectory()) name=name.substring(0,name.length()-1);
                    if (name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>MAX_PATH_BYTES) throw new IOException("Path too long");
                    String[] parts=name.split("/",-1);
                    if (parts.length>=128 || entry.getSize()<0 || entry.getSize()>remaining) throw new IOException("Invalid backup entry");
                    Path path=stage;
                    for (String part : parts) path=path.resolve(component(part));
                    if (entry.isDirectory()) {
                        if (entry.getSize()!=0) throw new IOException("Invalid directory");
                        Files.createDirectory(path);
                        continue;
                    }
                    CRC32 crc=new CRC32();
                    try (InputStream in=new CheckedInputStream(zip.getInputStream(entry),crc);
                         OutputStream out=Files.newOutputStream(path,StandardOpenOption.CREATE_NEW)) {
                        if (copy(in,out,entry.getSize())!=entry.getSize() || crc.getValue()!=entry.getCrc()) throw new IOException("Damaged backup");
                    }
                    remaining-=entry.getSize();
                    if ("executable".equals(entry.getComment()) && !path.toFile().setExecutable(true,true)) throw new IOException("File mode");
                    if (entry.getTime()>=0) Files.setLastModifiedTime(path,java.nio.file.attribute.FileTime.fromMillis(entry.getTime()));
                }
            }
            String name="복원-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.ROOT).format(new Date());
            Files.move(stage,home.resolve(name));
            return name;
        } finally { ImageStore.remove(temp); }
    }
}
