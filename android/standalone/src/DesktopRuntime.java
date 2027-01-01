package org.omaroid.surface;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.os.Process;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.*;

final class DesktopRuntime {
    private final Context context;
    private final File base;
    private final ImageStore.Progress progress;
    private volatile java.lang.Process child;
    private volatile boolean stopping;
    private RemoteImages channel;
    private File editor;
    volatile File testRuntime;
    volatile WaylandClipboard clipboard;
    volatile boolean fileBrowser,desk;
    String measurement, diagnostics;
    java.util.List<String> recentOutput() { return new ArrayList<>(recent); }
    volatile Set<String> obsolete=Collections.emptySet();
    private final java.util.ArrayDeque<String> recent=new java.util.ArrayDeque<>();

    DesktopRuntime(Context context, ImageStore.Progress progress) {
        this.context=context.getApplicationContext();
        base=this.context.getFilesDir();
        this.progress=progress;
    }

    void stop() {
        stopping=true;
        java.lang.Process process=child;
        if (process!=null) {
            try { process.getOutputStream().close(); }
            catch (IOException e) { process.destroy(); }
        }
    }

    private static final String WELCOME=String.join("\n",
            "Omaroid Lite 시작하기","",
            "- Android 뒤로 가기: 키보드, 화면 모드, 앱, 종료 메뉴",
            "- 메뉴 > 키보드 표시: 키보드 위에 Esc, Tab, Ctrl, Alt, 방향키 행이 함께 나타납니다.",
            "  Ctrl이나 Alt를 먼저 누르면 다음 영문 글자나 Backspace, 행의 키에 조합됩니다. Enter, 한글, 숫자·기호에는 붙지 않습니다.",
            "  예: Ctrl 뒤에 c는 Ctrl+C입니다. nano에서는 Ctrl 뒤에 o, Enter로 저장하고 다시 Ctrl 뒤에 x로 끝냅니다. 한글은 조합하지 않습니다.",
            "- 메뉴 > 멀티터치: 켜면 손가락 드래그로 스크롤, 끄면 드래그로 글자를 선택합니다.",
            "- 앱을 지우거나 데이터를 지우면 이 홈도 사라집니다. 중요한 파일은 다른 곳에도 보관하세요.","");

    static void seed(File root, File home) throws IOException {
        File[] skel=new File(root,"etc/skel").listFiles();
        if (skel!=null) for (File file:skel) if (file.isFile()) {
            try { Files.copy(file.toPath(),home.toPath().resolve(file.getName())); }
            catch (FileAlreadyExistsException kept) {}
        }
        try { Files.write(home.toPath().resolve("시작하기.txt"),WELCOME.getBytes(java.nio.charset.StandardCharsets.UTF_8),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE); }
        catch (FileAlreadyExistsException kept) {}
    }

    private static String zone(File root) {
        String id=java.util.TimeZone.getDefault().getID();
        return id.matches("[A-Za-z0-9_+-]+(?:/[A-Za-z0-9_+-]+)*") && new File(root,"usr/share/zoneinfo/"+id).isFile() ? id : "UTC";
    }

    private void dns(File out) throws IOException {
        ConnectivityManager net=context.getSystemService(ConnectivityManager.class);
        LinkProperties links=net.getLinkProperties(net.getActiveNetwork());
        try (FileWriter file=new FileWriter(out)) {
            if (links!=null) for (java.net.InetAddress server : links.getDnsServers()) {
                file.write("nameserver "+server.getHostAddress()+"\n");
            }
        }
    }

    int run(String task) throws Exception {
        try (FileChannel sessionFile=FileChannel.open(new File(base,"session.lock").toPath(),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
             FileLock lock=sessionFile.tryLock()) {
            if (lock==null) throw new IOException("이미 실행 중인 데스크톱이 있습니다.");
            ImageStore images=new ImageStore(context.getAssets(),base,progress,()->stopping);
            if (RemoteImages.LITE.equals(context.getPackageName())) {
                channel=new RemoteImages(context,progress,()->stopping);
                images.source(channel);
            }
            File root=images.install("arch","arch");
            File kit=images.install("desktop","surface");
            if (channel!=null && channel.editor) editor=images.installEditor(root,context.getApplicationInfo().nativeLibraryDir);
            android.content.SharedPreferences prefs=context.getSharedPreferences("images",Context.MODE_PRIVATE);
            if (task.isEmpty()) {
                Set<String> approved=prefs.getStringSet("approved",Collections.emptySet());
                if (!approved.isEmpty()) {
                    if (!prefs.edit().remove("approved").commit()) throw new IOException("Cannot confirm cleanup request");
                    progress.update("prune",images.prune(root,kit,approved));
                }
                obsolete=images.obsolete(root,kit);
            }
            File home=ImageStore.directory(base,"home");
            seed(root,home);
            File checked=new File(base,"check-packages-"+root.getName());
            if (task.equals("packages")) ImageStore.remove(checked.toPath());
            File work=ImageStore.directory(base,"sessions");
            Path path=Files.createTempDirectory(work.toPath(),"s");
            try {
                if (stopping) return 0;
                return launch(root,kit,path.toFile(),task.isEmpty() ? home : ImageStore.directory(path.toFile(),"home"),task);
            } finally {
                ImageStore.remove(path);
                if (task.equals("kept")) ImageStore.remove(checked.toPath());
            }
        } catch (InterruptedException e) {
            if (stopping) return 0;
            throw e;
        }
    }

    private int launch(File root, File kit, File work, File home, String task) throws Exception {
        File rt=ImageStore.directory(work,"rt"), tmp=ImageStore.directory(work,"tmp");
        File pci=new File(work,"pci"), resolver=new File(work,"dns"), machine=new File(base,"machine");
        Files.createFile(pci.toPath());
        if (!machine.exists()) Files.write(machine.toPath(),(UUID.randomUUID().toString().replace("-","")+"\n").getBytes(),StandardOpenOption.CREATE_NEW);
        dns(resolver);
        String lib=context.getApplicationInfo().nativeLibraryDir;
        String runtimeBin=RuntimeBinary.path(base,lib);
        String kernelRelease=RuntimeBinary.usePocketRoot(base,lib) ? "6.17.0-PocketRoot-Omaroid" : "6.17.0-PRoot-Omaroid";
        List<String> args=new ArrayList<>(Arrays.asList(lib+"/libstart.so",Integer.toString(Process.myPid()),runtimeBin,
                "-r",root.getPath(),"--kill-on-exit","--link2symlink","--sysvipc","-k",kernelRelease,"-i","1000:1000","-w","/home/omarchy",
                "-b","/dev","-b","/proc","-b","/sys","-b",tmp+":/tmp","-b",tmp+":/dev/shm","-b",rt+":/run/user/1000",
                "-b",kit+":/run/ao","-b",home+":/home/omarchy","-b",pci+":/proc/bus/pci/devices","-b",resolver+":/etc/resolv.conf",
                "-b",machine+":/etc/machine-id","/usr/bin/env","-i","HOME=/home/omarchy","USER=omarchy","LOGNAME=omarchy",
                "PATH=/usr/local/bin:/usr/bin:/bin","TERM=xterm-256color","SHELL=/bin/bash","LANG=C.UTF-8","TZ="+zone(root),"TMPDIR=/tmp",
                "XDG_RUNTIME_DIR=/run/user/1000","AQ_ANDROID_FD=30","AQ_ANDROID_RESCUE_FD=31","AQ_ANDROID_EXT_FD=32",
                "OMAROID_CHECK="+task,"/bin/bash","/run/ao/start.sh"));
        if (task.equals("editor") || task.equals("apps") || task.equals("project") || task.equals("soak") || task.equals("pkgdbg")) testRuntime=rt;
        File exchange=ImageStore.directory(task.isEmpty() ? base : work,"exchange");
        args.addAll(args.indexOf("/usr/bin/env"),Arrays.asList("-b",exchange+":/mnt/exchange"));
        boolean store=task.equals("packages") || task.equals("kept");
        File packages=ImageStore.directory(task.isEmpty() || store ? base : work,(store ? "check-packages-" : "packages-")+root.getName());
        args.addAll(args.indexOf("/usr/bin/env"),Arrays.asList("-b",packages+":/opt/omaroid-packages"));
        File extras=ImageStore.directory(base,"extras");
        args.addAll(args.indexOf("/usr/bin/env"),Arrays.asList("-b",extras+":/opt/omaroid-extras"));
        if (editor!=null) args.addAll(args.indexOf("/usr/bin/env"),Arrays.asList("-b",editor+":/opt/omaroid-vscode"));
        ProcessBuilder cmd=new ProcessBuilder(args).directory(base);
        cmd.environment().clear();
        File trace=ImageStore.directory(work,"trace");
        RuntimeBinary.configureEnvironment(cmd.environment(),base,lib,trace,false);
        cmd.environment().put("PATH","/system/bin");
        cmd.redirectErrorStream(true);
        progress.update("launch",100);
        child=cmd.start();
        if (stopping) stop();
        boolean ready=false;
        try (WaylandClipboard bridge=new WaylandClipboard(base,lib,root,rt,tmp,trace);
             Speaker speaker=new Speaker(rt,task.equals("audio"));
             BufferedReader log=new BufferedReader(new InputStreamReader(child.getInputStream()))) {
            speaker.start();
            String line;
            while ((line=log.readLine())!=null) {
                if (!task.isEmpty() && !line.contains("DEBUG ]")) {
                    if (recent.size()==200) recent.removeFirst();
                    recent.addLast(line);
                    android.util.Log.i("OmaroidCheck",line);
                }
                if (!ready && line.equals("OMAROID_READY") && new File(rt,"ready").isFile()) {
                    if (channel!=null && !stopping) channel.activate();
                    ready=true;
                    fileBrowser=new File(kit,"omaroid-open").canExecute();
                    desk=new File(kit,"omaroid-desk").canExecute();
                    clipboard=bridge;
                    progress.update("ready",100);
                }
                if (line.equals("OMAROID_TIMEOUT")) throw new IOException("Desktop startup timeout");
            }
            int exit=child.waitFor();
            if (task.isEmpty() && !ready && !stopping) throw new IOException("Desktop exited before startup: "+exit);
            if (!task.isEmpty() && (exit!=0 || !Files.isRegularFile(new File(rt,"passed").toPath())
                    || !task.equals(new String(Files.readAllBytes(new File(rt,"passed").toPath()),java.nio.charset.StandardCharsets.UTF_8))))
                throw new IOException("Guest check failed: "+task+" exit="+exit+"\n"+String.join("\n",recent));
            if (task.equals("desk") && (!new File(rt,"desk.log").isFile() || !new File(rt,"studio-restored").isFile()))
                throw new IOException("Desktop image does not support desk checks");
            if (task.equals("pkgdbg") && new File(rt,"pkg-dbg.out").isFile())
                diagnostics=new String(Files.readAllBytes(new File(rt,"pkg-dbg.out").toPath()),java.nio.charset.StandardCharsets.UTF_8);
            if ((task.equals("packages") && !new File(rt,"packages-ok").isFile()) || (task.equals("kept") && !new File(rt,"kept-ok").isFile()))
                throw new IOException("Desktop image does not support package checks");
            if (task.equals("workloads") && !new File(rt,"workloads.log").isFile())
                throw new IOException("Desktop image does not support workload checks");
            if (task.equals("motion") || task.equals("input")) {
                Path report=new File(rt,"motion.log").toPath();
                if (Files.size(report)>32768) throw new IOException("Oversized timing log");
                measurement=new String(Files.readAllBytes(report),java.nio.charset.StandardCharsets.US_ASCII);
            }
            return exit;
        } finally {
            clipboard=null;
            stop();
            if (!child.waitFor(10,java.util.concurrent.TimeUnit.SECONDS)) {
                child.destroyForcibly();
                if (!child.waitFor(3,java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("Supervisor did not exit");
            }
            child=null;
        }
    }
}
