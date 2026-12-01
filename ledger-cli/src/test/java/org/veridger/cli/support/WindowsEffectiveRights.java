// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.support;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;

/**
 * The effective rights of an account on a file, computed by Windows from the DACL of the file ({@code GetNamedSecurityInfoW} and
 * {@code GetEffectiveRightsFromAclW} of advapi32, https://learn.microsoft.com/en-us/windows/win32/api/aclapi/nf-aclapi-geteffectiverightsfromaclw):
 * what the ACL grants to the account itself or to a group it belongs to. It answers the question of PCS-031 for the service account
 * LocalService without running as it (a logged-on LocalService needs a service or a tool that is not part of the build). The call goes
 * through JNA ({@code Advapi32} and {@code Kernel32}) in this test class only.
 */
public final class WindowsEffectiveRights {

    public static final int FILE_READ_DATA = 0x0001;
    public static final int FILE_WRITE_DATA = 0x0002;
    public static final int FILE_APPEND_DATA = 0x0004;
    public static final int FILE_EXECUTE = 0x0020;
    public static final int DELETE = 0x00010000;
    public static final int WRITE_DAC = 0x00040000;
    public static final int WRITE_OWNER = 0x00080000;

    private static final int SE_FILE_OBJECT = 1;
    private static final int DACL_SECURITY_INFORMATION = 4;

    private WindowsEffectiveRights() {
    }

    /** As {@link #of(Path, String)} for a well-known account, by the name this host gives it (found by its SID). */
    public static int of(Path path, WellKnownAccount account) throws IOException {
        return of(path, WellKnownAccounts.host().nameOf(account));
    }

    /**
     * The access mask that the DACL of the path grants to the account.
     *
     * @param account the name of the account as Windows knows it ({@code NT AUTHORITY\LocalService}, {@code Everyone})
     * @throws IOException when a call of the Windows API fails (the status is in the message)
     */
    public static int of(Path path, String account) throws IOException {
        WString objectName = new WString(path.toAbsolutePath().toString());
        PointerByReference dacl = new PointerByReference();
        PointerByReference descriptor = new PointerByReference();
        int status = Advapi32.INSTANCE.GetNamedSecurityInfoW(objectName, SE_FILE_OBJECT, DACL_SECURITY_INFORMATION,
                Pointer.NULL, Pointer.NULL, dacl, Pointer.NULL, descriptor);
        if (status != 0) {
            throw new IOException("GetNamedSecurityInfoW failed with status " + status + " for " + path);
        }
        try {
            byte[] accountBytes = account.getBytes(StandardCharsets.UTF_16LE);
            try (Memory accountName = new Memory(accountBytes.length + 2L)) {
                accountName.write(0, accountBytes, 0, accountBytes.length);
                accountName.setShort(accountBytes.length, (short) 0);
                TrusteeW trustee = new TrusteeW();
                Advapi32.INSTANCE.BuildTrusteeWithNameW(trustee, accountName);
                IntByReference mask = new IntByReference();
                status = Advapi32.INSTANCE.GetEffectiveRightsFromAclW(dacl.getValue(), trustee, mask);
                if (status != 0) {
                    throw new IOException("GetEffectiveRightsFromAclW failed with status " + status + " for " + account);
                }
                return mask.getValue();
            }
        } finally {
            Kernel32.INSTANCE.LocalFree(descriptor.getValue());
        }
    }

    /**
     * The JNA mapping of {@code TRUSTEE_W} (https://learn.microsoft.com/en-us/windows/win32/api/accctrl/ns-accctrl-trustee_w): the
     * pointer {@code pMultipleTrustee}, the three enumerations {@code MultipleTrusteeOperation}, {@code TrusteeForm} and
     * {@code TrusteeType} (each an int), then {@code ptstrName}, a pointer, aligned to the platform pointer size (32 bytes with 64-bit
     * pointers and 20 bytes with 32-bit pointers).
     */
    @Structure.FieldOrder({ "pMultipleTrustee", "multipleTrusteeOperation", "trusteeForm", "trusteeType", "ptstrName" })
    public static class TrusteeW extends Structure {

        public Pointer pMultipleTrustee;
        public int multipleTrusteeOperation;
        public int trusteeForm;
        public int trusteeType;
        public Pointer ptstrName;

        public TrusteeW() {
        }

        int offsetOf(String fieldName) {
            ensureAllocated();
            return fieldOffset(fieldName);
        }
    }

    private interface Advapi32 extends StdCallLibrary {

        Advapi32 INSTANCE = Native.load("advapi32", Advapi32.class);

        int GetNamedSecurityInfoW(WString objectName, int objectType, int securityInfo, Pointer owner, Pointer group,
                PointerByReference dacl, Pointer sacl, PointerByReference securityDescriptor);

        void BuildTrusteeWithNameW(TrusteeW trustee, Pointer name);

        int GetEffectiveRightsFromAclW(Pointer acl, TrusteeW trustee, IntByReference accessRights);
    }

    private interface Kernel32 extends StdCallLibrary {

        Kernel32 INSTANCE = Native.load("kernel32", Kernel32.class);

        Pointer LocalFree(Pointer mem);
    }
}
