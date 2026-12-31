// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;

/**
 * The Windows boundary class that holds the privilege to take the ownership of a file while one change of an owner runs. The JDK
 * enables the restore privilege for such a change, but opens the file without backup intent, so that privilege gives no right to
 * a file whose ACL gives the administrators none. The privilege to take ownership does, whatever way the file is opened.
 *
 * <p>Package private and reached only by {@link AclAccess}, after a change of an owner was refused.
 */
final class WindowsTakeOwnership {

    static final String TAKE_OWNERSHIP = "SeTakeOwnershipPrivilege";

    private static final int TOKEN_ADJUST_PRIVILEGES = 0x0020;
    private static final int TOKEN_QUERY = 0x0008;
    private static final int SE_PRIVILEGE_ENABLED = 0x0002;
    private static final int ERROR_NOT_ALL_ASSIGNED = 1300;
    /** {@code TOKEN_PRIVILEGES} with one privilege: its count, the LUID and the attributes. */
    private static final int ONE_PRIVILEGE = 16;

    private WindowsTakeOwnership() {
    }

    /** One change of a file. */
    @FunctionalInterface
    interface Change {

        void run() throws IOException;
    }

    /** Runs {@code change} with {@code privilege} enabled; false, and nothing run, when this process does not have it. */
    static boolean with(String privilege, Change change) throws IOException {
        PointerByReference opened = new PointerByReference();
        if (!Advapi32.INSTANCE.OpenProcessToken(Kernel32.INSTANCE.GetCurrentProcess(), TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY,
                opened)) {
            throw failure("OpenProcessToken", privilege);
        }
        try (Token token = new Token(opened.getValue(), privilege);
                Memory wanted = new Memory(ONE_PRIVILEGE);
                Memory previous = new Memory(ONE_PRIVILEGE)) {
            wanted.setInt(0, 1);
            if (!Advapi32.INSTANCE.LookupPrivilegeValueW(Pointer.NULL, new WString(privilege), wanted.share(4))) {
                throw failure("LookupPrivilegeValueW", privilege);
            }
            wanted.setInt(12, SE_PRIVILEGE_ENABLED);
            if (!adjust(token, wanted, previous)) {
                return false;
            }
            try {
                change.run();
                return true;
            } finally {
                // it names what the call above changed: nothing when the privilege was enabled already
                if (previous.getInt(0) != 0) {
                    adjust(token, previous, Pointer.NULL);
                }
            }
        }
    }

    private static boolean adjust(Token token, Pointer state, Pointer previous) throws IOException {
        if (!Advapi32.INSTANCE.AdjustTokenPrivileges(token.handle(), false, state, previous == Pointer.NULL ? 0 : ONE_PRIVILEGE,
                previous, new IntByReference())) {
            throw failure("AdjustTokenPrivileges", token.privilege());
        }
        return Native.getLastError() != ERROR_NOT_ALL_ASSIGNED;
    }

    private record Token(Pointer handle, String privilege) implements AutoCloseable {

        @Override
        public void close() throws IOException {
            if (!Kernel32.INSTANCE.CloseHandle(handle)) {
                throw failure("CloseHandle", privilege);
            }
        }
    }

    private static IOException failure(String function, String privilege) {
        return new IOException(function + " failed with the status " + Native.getLastError() + " for " + privilege);
    }

    /** The advapi32 functions, bound on first use. */
    interface Advapi32 extends StdCallLibrary {

        Advapi32 INSTANCE = Native.load("advapi32", Advapi32.class);

        boolean OpenProcessToken(Pointer process, int access, PointerByReference token);

        boolean LookupPrivilegeValueW(Pointer systemName, WString name, Pointer luid);

        boolean AdjustTokenPrivileges(Pointer token, boolean disableAll, Pointer newState, int length, Pointer previousState,
                IntByReference returnLength);
    }

    /** The kernel32 functions of the process and its token. */
    interface Kernel32 extends StdCallLibrary {

        Kernel32 INSTANCE = Native.load("kernel32", Kernel32.class);

        Pointer GetCurrentProcess();

        boolean CloseHandle(Pointer handle);
    }
}
