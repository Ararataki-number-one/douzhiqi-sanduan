package android.net;

import java.net.InetSocketAddress;

public abstract class ConnectivityManager {
    public abstract int getConnectionOwnerUid(int protocol, InetSocketAddress local, InetSocketAddress remote);
}
