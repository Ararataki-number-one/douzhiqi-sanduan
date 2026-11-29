package io.github.oviron.libmihomo;

/** The Java surface used by Fingerprint Phone for libmihomo-android bridge ABI 3. */
public final class Clash {
    public static final Clash INSTANCE = new Clash();
    private volatile boolean loaded;

    private Clash() {}

    public synchronized void load() {
        if (loaded) return;
        try {
            System.loadLibrary("clash");
            System.loadLibrary("mihomo-jni");
            loaded = nativeBridgeABI() == 3;
        } catch (LinkageError | SecurityException unavailable) {
            loaded = false;
        }
    }

    public boolean isLoaded() {
        return loaded;
    }

    public void quickSetup(String init, String setup, InvokeInterface callback) {
        nativeQuickSetup(init, setup, callback);
    }

    public void startTUN(int fd, TunInterface callback, String device, String stack,
                         String addresses, String dns, int mtu) {
        nativeStartTUN(fd, callback, device, stack, addresses, dns, mtu);
    }

    public void stopTun() {
        nativeStopTun();
    }

    public String getTotalTraffic() {
        return nativeGetTotalTraffic();
    }

    public void invokeAction(String request, InvokeInterface callback) {
        nativeInvokeAction(request, callback);
    }

    private static native int nativeBridgeABI();
    private static native void nativeQuickSetup(String init, String setup, InvokeInterface callback);
    private static native void nativeStartTUN(int fd, TunInterface callback, String device, String stack,
                                              String addresses, String dns, int mtu);
    private static native void nativeStopTun();
    private static native String nativeGetTotalTraffic();
    private static native void nativeInvokeAction(String request, InvokeInterface callback);
}
