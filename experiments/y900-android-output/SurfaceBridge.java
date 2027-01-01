package org.omaroid.surface;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Credentials;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.BadParcelableException;
import android.os.Binder;
import android.os.Bundle;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import java.io.IOException;

final class SurfaceBridge extends BroadcastReceiver implements AutoCloseable {
    static final String ACTION = "org.omaroid.surface.CONNECT";
    static final int OFFER = 0x4f4d01, OPEN = 0x4f4d02;
    private final Context context;
    private final Endpoint endpoint;

    private static final class Endpoint extends Binder {
        private final int termux;
        private volatile boolean closed;

        Endpoint(int uid) { termux = uid; }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code != OPEN || reply == null || closed || Binder.getCallingUid() != termux) return false;
            int instance = data.readInt();
            if (instance < 0) return false;
            try (LocalSocket socket = new LocalSocket(LocalSocket.SOCKET_SEQPACKET)) {
                socket.connect(new LocalSocketAddress("omaroid.surface." + Process.myUid() + "." + instance));
                Credentials peer = socket.getPeerCredentials();
                if (peer.getUid() != Process.myUid() || peer.getPid() != Process.myPid()) return false;
                reply.writeFileDescriptor(socket.getFileDescriptor());
            } catch (IOException unavailable) {
                return false;
            }
            return true;
        }
    }

    SurfaceBridge(Context context, int termux) {
        this.context = context;
        endpoint = new Endpoint(termux);
        IntentFilter filter = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(this, filter, Context.RECEIVER_EXPORTED);
        else context.registerReceiver(this, filter);
    }

    @Override public void onReceive(Context context, Intent request) {
        if (endpoint.closed || !ACTION.equals(request.getAction())) return;
        Parcel offer = Parcel.obtain();
        try {
            Bundle extras = request.getExtras();
            IBinder client = extras == null ? null : extras.getBinder("client");
            if (client == null) return;
            offer.writeStrongBinder(endpoint);
            client.transact(OFFER, offer, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | BadParcelableException | SecurityException rejected) {
            return;
        } finally {
            offer.recycle();
        }
    }

    @Override public void close() {
        endpoint.closed = true;
        context.unregisterReceiver(this);
    }
}
