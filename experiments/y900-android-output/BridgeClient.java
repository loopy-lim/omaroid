package org.omaroid.surface;

import android.app.ActivityManager;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructCmsghdr;
import android.system.StructMsghdr;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class BridgeClient extends Binder {
    private static final int SCM_RIGHTS = 1;
    private final int uid;
    private final ArrayBlockingQueue<IBinder> offers = new ArrayBlockingQueue<>(1);

    private BridgeClient(int uid) { this.uid = uid; }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        if (code != SurfaceBridge.OFFER || Binder.getCallingUid() != uid) return false;
        IBinder peer = data.readStrongBinder();
        return peer != null && offers.offer(peer);
    }

    private IBinder request() throws Exception {
        Bundle extras = new Bundle();
        extras.putBinder("client", this);
        Intent intent = new Intent(SurfaceBridge.ACTION).setPackage("org.omaroid.surface").putExtras(extras)
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY | Intent.FLAG_RECEIVER_FOREGROUND);
        Object manager = ActivityManager.class.getMethod("getService").invoke(null);
        Method send = Class.forName("android.app.IActivityManager").getMethod("broadcastIntent",
                Class.forName("android.app.IApplicationThread"), Intent.class, String.class,
                Class.forName("android.content.IIntentReceiver"), int.class, String.class, Bundle.class,
                String[].class, int.class, Bundle.class, boolean.class, boolean.class, int.class);
        int status = (int)send.invoke(manager, null, intent, null, null, 0, null, null, null, -1, null, false, false, Process.myUid()/100000);
        if (status != 0) throw new IllegalStateException("Surface broadcast status " + status);
        return offers.poll(1300, TimeUnit.MILLISECONDS);
    }

    private static boolean deliver(IBinder endpoint, int instance, ParcelFileDescriptor output) throws Exception {
        if (endpoint == null) return false;
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInt(instance);
            if (!endpoint.transact(SurfaceBridge.OPEN, data, reply, 0)) return false;
            try (ParcelFileDescriptor fd = reply.readFileDescriptor()) {
                byte[] rights = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(fd.getFd()).array();
                StructCmsghdr control = new StructCmsghdr(OsConstants.SOL_SOCKET, SCM_RIGHTS, rights);
                StructMsghdr message = new StructMsghdr(null, new ByteBuffer[]{ByteBuffer.wrap(new byte[]{1})}, new StructCmsghdr[]{control}, 0);
                return Os.sendmsg(output.getFileDescriptor(), message, 0) == 1;
            }
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static void main(String[] args) throws Exception {
        boolean sent;
        try (ParcelFileDescriptor output = ParcelFileDescriptor.adoptFd(Integer.parseInt(args[2]))) {
            sent = deliver(new BridgeClient(Integer.parseInt(args[0])).request(), Integer.parseInt(args[1]), output);
        }
        System.exit(sent ? 0 : 2);
    }
}
