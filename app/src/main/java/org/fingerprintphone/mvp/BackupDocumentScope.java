package org.fingerprintphone.mvp;

import java.util.function.IntPredicate;

final class BackupDocumentScope {
    private BackupDocumentScope() {}

    /** An unqualified content URI uses the calling Android user's ContentResolver. */
    static boolean isCurrentUser(String encodedUserInfo, IntPredicate matchesCurrentUser) {
        if (encodedUserInfo == null) return true;
        if (encodedUserInfo.isEmpty() || encodedUserInfo.length() > 10) return false;
        for (int index = 0; index < encodedUserInfo.length(); index++) {
            char digit = encodedUserInfo.charAt(index);
            if (digit < '0' || digit > '9') return false;
        }
        try {
            return matchesCurrentUser.test(Integer.parseInt(encodedUserInfo));
        } catch (NumberFormatException overflow) {
            return false;
        }
    }
}
