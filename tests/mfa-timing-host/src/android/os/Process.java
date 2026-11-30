package android.os;

public final class Process {
    public static final int INVALID_UID = -1;

    private Process() {}

    public static int myUid() {
        return 10444;
    }
}
