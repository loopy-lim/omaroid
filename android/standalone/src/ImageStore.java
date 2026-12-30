package org.omaroid.surface;

import android.content.res.AssetManager;
import android.system.Os;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.GZIPInputStream;

final class ImageStore {
    interface Progress { void update(String step, int percent); }
    private final AssetManager assets;
    private final File base;
    private final Progress progress;
    private final java.util.function.BooleanSupplier cancelled;
    private final byte[] buffer = new byte[131072];

    ImageStore(AssetManager assets, File base, Progress progress, java.util.function.BooleanSupplier cancelled) {
        this.cancelled=cancelled;
        this.assets = assets;
        this.base = base;
        this.progress = progress;
    }

    private RemoteImages remote;
    private File tools,editor;

    File installEditor(File root,String lib) throws Exception {
        editor=CodeEditor.install(base,root,lib,remote,progress,cancelled);
        return editor;
    }

    void source(RemoteImages images) { remote=images; }
    private boolean complete(File dir,String label) {
        if (remote==null) return true;
        if (label.equals("desktop") && remote.editor) {
            Path launcher=dir.toPath().resolve("code");
            if (!Files.isRegularFile(launcher,LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(launcher)) return false;
        }
        if (label.equals("tools")) return Files.isRegularFile(dir.toPath().resolve("opt/omaroid-devkit/run.sh"),LinkOption.NOFOLLOW_LINKS);
        String[] binaries=label.equals("arch") ? new String[]{"usr/bin/bash","usr/bin/foot","usr/bin/quickshell"} : new String[]{"Hyprland","ime","start.sh"};
        for (String name : binaries) {
            Path file=dir.toPath().resolve(name);
            if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(file)) return false;
        }
        return true;
    }

    private boolean matches(Path stage,Path installed) throws IOException,InterruptedException {
        byte[] previous=new byte[buffer.length];
        try (java.util.stream.Stream<Path> paths=Files.walk(stage)) {
            Iterator<Path> entries=paths.iterator();
            while (entries.hasNext()) {
                checkActive();
                Path source=entries.next(), target=installed.resolve(stage.relativize(source));
                if (Files.isDirectory(source,LinkOption.NOFOLLOW_LINKS)) {
                    if (!Files.isDirectory(target,LinkOption.NOFOLLOW_LINKS)) return false;
                } else if (Files.isSymbolicLink(source)) {
                    if (!Files.isSymbolicLink(target) || !Files.readSymbolicLink(source).equals(Files.readSymbolicLink(target))) return false;
                } else {
                    if (!Files.isRegularFile(target,LinkOption.NOFOLLOW_LINKS) || Files.size(source)!=Files.size(target)
                            || Files.isExecutable(source)!=Files.isExecutable(target)) return false;
                    try (InputStream a=Files.newInputStream(source); DataInputStream b=new DataInputStream(Files.newInputStream(target,LinkOption.NOFOLLOW_LINKS))) {
                        for (int n;(n=a.read(buffer))!=-1;) {
                            checkActive();
                            b.readFully(previous,0,n);
                            for (int i=0;i<n;i++) if (buffer[i]!=previous[i]) return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) result.append(String.format(Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    static void remove(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) throws IOException {
                Files.delete(path);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path path, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(path);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static File directory(File parent, String name) throws Exception {
        File dir = new File(parent,name);
        if (!Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            try { Os.mkdir(dir.getPath(),0700); }
            catch (android.system.ErrnoException exists) {
                if (exists.errno != android.system.OsConstants.EEXIST || !Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) throw exists;
            }
        }
        return dir;
    }

    private void checkActive() throws InterruptedException {
        if (cancelled.getAsBoolean() || Thread.interrupted()) throw new InterruptedException();
    }

    static boolean owned(File dir, String key) throws IOException {
        Path marker=dir.toPath().resolve(".ready");
        return Files.isDirectory(dir.toPath(),LinkOption.NOFOLLOW_LINKS) && Files.isRegularFile(marker,LinkOption.NOFOLLOW_LINKS)
                && Files.size(marker)==64 && Arrays.equals(Files.readAllBytes(marker),key.getBytes(StandardCharsets.US_ASCII));
    }

    Set<String> obsolete(File root,File kit) throws IOException {
        Set<String> names=new HashSet<>();
        if (!owned(root,root.getName().substring(5)) || !owned(kit,kit.getName().substring(8))) throw new IOException("Missing current image");
        try (DirectoryStream<Path> paths=Files.newDirectoryStream(base.toPath())) {
            for (Path path : paths) {
                File dir=path.toFile();
                String name=dir.getName();
                if (dir.equals(root) || dir.equals(kit) || dir.equals(tools) || dir.equals(editor) || !name.matches("(arch|desktop|tools|editor)-[a-f0-9]{64}")) continue;
                if (!owned(dir,name.substring(name.indexOf('-')+1))) continue;
                names.add(name);
            }
        }
        return Collections.unmodifiableSet(names);
    }

    int prune(File root,File kit,Set<String> approved) throws IOException {
        int count=0;
        for (String name : obsolete(root,kit)) {
            if (!approved.contains(name)) continue;
            remove(base.toPath().resolve(name));
            count++;
        }
        return count;
    }

    File install(String label, String... parts) throws Exception {
        checkActive();
        MessageDigest id = MessageDigest.getInstance("SHA-256");
        id.update(("omaroid-v1:"+label+"\n").getBytes(StandardCharsets.US_ASCII));
        Map<String,String[]> pins = new LinkedHashMap<>();
        long total = 0;
        for (String part : parts) {
            String line;
            if (remote!=null) line=remote.pin(part);
            else try (BufferedReader in = new BufferedReader(new InputStreamReader(assets.open(part+".pin"),StandardCharsets.US_ASCII))) {
                line=in.readLine();
            }
            String[] pin = line.split(" ");
            if (pin.length != 3 || !pin[0].matches("[a-f0-9]{64}")) throw new IOException("Invalid image manifest");
            id.update((part+":"+line+"\n").getBytes(StandardCharsets.US_ASCII));
            pins.put(part,pin);
            total += Long.parseLong(pin[2]);
        }
        String key = hex(id.digest());
        File dest = new File(base,label+"-"+key);
        if (label.equals("tools")) tools=dest;
        boolean replacing=Files.exists(dest.toPath(),LinkOption.NOFOLLOW_LINKS);
        if (replacing && (remote==null || (!remote.repair && !remote.changed(parts[0])))) {
            if (owned(dest,key) && complete(dest,label)) return dest;
            if (remote==null || !remote.requested) throw new IOException("Invalid installed image: "+label);
        }
        File stage = new File(base,".pending-"+label);
        remove(stage.toPath());
        if (base.getUsableSpace() < total + 768L*1024*1024) throw new IOException("저장 공간을 5 GB 이상 확보해 주세요.");
        Os.mkdir(stage.getPath(),0700);
        Map<File,String> links = new LinkedHashMap<>();
        int shown = -1;
        long written = 0;
        try {
            for (Map.Entry<String,String[]> part : pins.entrySet()) {
                String[] pin = part.getValue();
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                try (DigestInputStream raw = new DigestInputStream(remote==null ? assets.open(part.getKey()+".gz",AssetManager.ACCESS_STREAMING) : remote.download(part.getKey()),sha);
                     DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw,buffer.length),buffer.length));
                     UpstreamFiles external=new UpstreamFiles(remote,cancelled,part.getKey(),buffer,progress)) {
                    long count = 0;
                    for (int i=0; i<Integer.parseInt(pin[1]); i++) {
                        checkActive();
                        int kind = in.readUnsignedByte(), length = in.readUnsignedShort(), size = in.readInt();
                        if (length==0 || length>4096 || size<0 || size>=512*1024*1024) throw new IOException("Invalid image record");
                        byte[] path = new byte[length];
                        in.readFully(path);
                        String name = new String(path, StandardCharsets.UTF_8);
                        if (name.indexOf('\0')>=0 || name.equals(".ready")) throw new IOException("Reserved path");
                        for (String item : name.split("/",-1)) if (item.isEmpty() || item.equals(".") || item.equals("..")) throw new IOException("Unsafe path");
                        File file = new File(stage,name);
                        File parent = file.getParentFile();
                        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Missing directory: "+name);
                        if (kind=='d' && size==0) {
                            if (!file.isDirectory() && !file.mkdir()) throw new IOException("Directory conflict: "+name);
                        } else if (kind=='l' && size>0 && size<=4096) {
                            byte[] value = new byte[size];
                            in.readFully(value);
                            if (links.put(file,new String(value, StandardCharsets.UTF_8)) != null) throw new IOException("Duplicate link");
                        } else if (kind=='x' || kind=='f' || kind=='X' || kind=='F') {
                            if (!file.createNewFile()) throw new IOException("Duplicate file: "+name);
                            try (FileOutputStream out = new FileOutputStream(file)) {
                                if (kind=='X' || kind=='F') external.copy(in,file.toPath(),size,out);
                                else for (int left=size; left>0;) {
                                    checkActive();
                                    int n = Math.min(left, buffer.length);
                                    in.readFully(buffer,0,n);
                                    out.write(buffer,0,n);
                                    left -= n;
                                }
                            }
                            Os.chmod(file.getPath(),kind=='x' || kind=='X' ? 0700 : 0600);
                        } else throw new IOException("Unexpected record");
                        count += size;
                        written += size;
                        int percent = (int)(written*100/total);
                        if (percent!=shown) { progress.update(label,percent); shown = percent; }
                    }
                    if (in.read()!='!' || in.read()!=-1 || raw.read()!=-1 || count!=Long.parseLong(pin[2]) || !hex(sha.digest()).equals(pin[0]))
                        throw new IOException("Image verification failed: "+part.getKey());
                }
            }
            for (Map.Entry<File,String> link : links.entrySet()) {
                checkActive();
                Os.symlink(link.getValue(), link.getKey().getPath());
            }
            checkActive();
            try (FileOutputStream ready = new FileOutputStream(new File(stage,".ready"))) {
                ready.write(key.getBytes(StandardCharsets.US_ASCII));
                ready.getFD().sync();
            }
            if (!complete(stage,label)) throw new IOException("Incomplete image: "+label);
            if (replacing) progress.update("verify",0);
            boolean publish=!replacing || !owned(dest,key) || !matches(stage.toPath(),dest.toPath());
            checkActive();
            if (publish) {
                Path backup=base.toPath().resolve(".damaged-"+dest.getName()+"-"+UUID.randomUUID());
                if (replacing) Files.move(dest.toPath(),backup,StandardCopyOption.ATOMIC_MOVE);
                try { Files.move(stage.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE); }
                catch (IOException failure) {
                    if (replacing) Files.move(backup,dest.toPath(),StandardCopyOption.ATOMIC_MOVE);
                    throw failure;
                }
            }
            if (remote!=null) for (String part : parts) remote.extracted(part);
            return dest;
        } finally {
            remove(stage.toPath());
        }
    }
}
