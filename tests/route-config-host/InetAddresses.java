package android.net;
import java.net.InetAddress;
final public class InetAddresses {
    public static boolean isNumericAddress(String input) {
        try {
            parseNumericAddress(input);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static InetAddress parseNumericAddress(String input) {
        if (!(input.matches("[0-9]+(\\.[0-9]+){3}") ||
                input.matches("[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]+"))) {
            throw new IllegalArgumentException("Not a numeric address");
        }
        try {
            return InetAddress.getByName(input);
        } catch (java.net.UnknownHostException invalid) {
            throw new IllegalArgumentException("Bad address");
        }
    }
}
