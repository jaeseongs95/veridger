// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import org.jspecify.annotations.Nullable;

/**
 * The Windows boundary class that turns the SID of a {@link WellKnownAccount} into the name this Windows gives the account,
 * because the JDK cannot look an account up by its SID ({@code lookupPrincipalByName("S-1-5-19")} is refused) and the names depend
 * on the display language. Two functions of advapi32 do it via JNA: {@code ConvertStringSidToSidW} and {@code LookupAccountSidW}
 * (<a href="https://learn.microsoft.com/en-us/windows/win32/api/sddl/nf-sddl-convertstringsidtosidw">ConvertStringSidToSidW</a>,
 * <a href="https://learn.microsoft.com/en-us/windows/win32/api/winbase/nf-winbase-lookupaccountsidw">LookupAccountSidW</a>), and {@code LocalFree} of kernel32 gives
 * back the SID that the first one allocated. The name is {@code DOMAIN\name}, as the JDK gives it for the principal of a file.
 *
 * <p>Package private and reached only by {@link WellKnownAccounts#host()}, which does nothing before a name is asked for: no other
 * class of the product depends on it, and a host without ACLs never loads it (checked by the architecture rules).
 */
final class WindowsAccountNames implements WellKnownAccounts {

    /** The most characters of a name or a domain: UNLEN and DNLEN of lmcons.h are 256 and 15, plus the terminator. */
    private static final int NAME_CHARACTERS = 257;
    private static final WellKnownAccounts CACHED = WellKnownAccounts.cached(new WindowsAccountNames());

    static String cachedNameOf(WellKnownAccount account) throws IOException {
        return CACHED.nameOf(account);
    }

    @Override
    public String nameOf(WellKnownAccount account) throws IOException {
        return nameOfSid(account.sid());
    }

    /** The name of the account with this SID, {@code DOMAIN\name}, or the name alone when the account has no domain. */
    String nameOfSid(String sid) throws IOException {
        PointerByReference sidReference = new PointerByReference();
        if (!Advapi32.INSTANCE.ConvertStringSidToSidW(new WString(sid), sidReference)) {
            throw failure("ConvertStringSidToSidW", sid);
        }
        try (AllocatedSid binarySid = new AllocatedSid(sidReference.getValue(), sid)) {
            char[] name = new char[NAME_CHARACTERS];
            char[] domain = new char[NAME_CHARACTERS];
            IntByReference nameLength = new IntByReference(NAME_CHARACTERS);
            IntByReference domainLength = new IntByReference(NAME_CHARACTERS);
            IntByReference use = new IntByReference();
            if (!Advapi32.INSTANCE.LookupAccountSidW(Pointer.NULL, binarySid.memory(), name, nameLength, domain, domainLength, use)) {
                throw failure("LookupAccountSidW", sid);
            }
            String account = Native.toString(name);
            String authority = Native.toString(domain);
            return authority.isEmpty() ? account : authority + "\\" + account;
        }
    }

    /** The SID that {@code ConvertStringSidToSidW} allocated, given back when closed; {@code LocalFree} returns null when it did so. */
    private record AllocatedSid(Pointer memory, String text) implements AutoCloseable {

        @Override
        public void close() throws IOException {
            if (Kernel32.INSTANCE.LocalFree(memory) != null) {
                throw failure("LocalFree", text);
            }
        }
    }

    private static IOException failure(String function, String sid) {
        int status = Native.getLastError();
        return new IOException(function + " failed with the status " + status + " for the SID " + sid);
    }

    /**
     * The advapi32 functions, bound on first use by JNA. JNA loads a native library, which is a restricted method of the JDK, so
     * the program needs native access enabled ({@code Enable-Native-Access} in its manifest) as with the FFM API of the JDK.
     */
    interface Advapi32 extends StdCallLibrary {

        Advapi32 INSTANCE = Native.load("advapi32", Advapi32.class);

        boolean ConvertStringSidToSidW(WString stringSid, PointerByReference sid);

        boolean LookupAccountSidW(Pointer systemName, Pointer sid, char[] name, IntByReference nameLength,
                char[] domainName, IntByReference domainNameLength, IntByReference use);
    }

    /** The kernel32 memory release function for the SID buffer allocated by {@code ConvertStringSidToSidW}. */
    interface Kernel32 extends StdCallLibrary {

        Kernel32 INSTANCE = Native.load("kernel32", Kernel32.class);

        @Nullable Pointer LocalFree(Pointer memory);
    }
}
