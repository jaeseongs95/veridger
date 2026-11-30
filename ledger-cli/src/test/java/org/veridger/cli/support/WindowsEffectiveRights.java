// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.support;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;

/**
 * The effective rights of an account on a file, computed by Windows from the DACL of the file ({@code GetNamedSecurityInfoW} and
 * {@code GetEffectiveRightsFromAclW} of advapi32, https://learn.microsoft.com/en-us/windows/win32/api/aclapi/nf-aclapi-geteffectiverightsfromaclw):
 * what the ACL grants to the account itself or to a group it belongs to. It answers the question of PCS-031 for the service account
 * LocalService without running as it (a logged-on LocalService needs a service or a tool that is not part of the build). The call goes
 * through the foreign function API; the test task of this module allows native access. The product calls the operating system from
 * two classes only ({@code WindowsAccountNames} of ledger-files and {@code WindowsIsolatedProcess} of ledger-hook-client), and this is
 * a test class. Its restricted methods are linked in the nested class {@code Functions} alone, which is the one place that
 * acknowledges the {@code [restricted]} warning of javac.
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

    /**
     * The layout of {@code TRUSTEE_W} (https://learn.microsoft.com/en-us/windows/win32/api/accctrl/ns-accctrl-trustee_w): the pointer
     * {@code pMultipleTrustee}, the three enumerations {@code MultipleTrusteeOperation}, {@code TrusteeForm} and
     * {@code TrusteeType} (each an int), then {@code ptstrName}, a pointer, which starts at the next multiple of the alignment of a
     * pointer. That is 32 bytes with 64-bit pointers (8 + 3 * 4 + 4 of padding + 8) and 20 bytes with 32-bit pointers (4 + 3 * 4 + 4).
     * The layout fixes the size and the alignment of the buffer that Windows writes into, so that neither depends on a guess.
     */
    public static final StructLayout TRUSTEE_LAYOUT = trusteeLayout();

    private WindowsEffectiveRights() {
    }

    private static StructLayout trusteeLayout() {
        long alignment = ValueLayout.ADDRESS.byteAlignment();
        long beforeName = ValueLayout.ADDRESS.byteSize() + 3 * ValueLayout.JAVA_INT.byteSize();
        long padding = (alignment - beforeName % alignment) % alignment;
        List<MemoryLayout> members = new ArrayList<>(List.of(
                ValueLayout.ADDRESS.withName("pMultipleTrustee"),
                ValueLayout.JAVA_INT.withName("MultipleTrusteeOperation"),
                ValueLayout.JAVA_INT.withName("TrusteeForm"),
                ValueLayout.JAVA_INT.withName("TrusteeType")));
        if (padding > 0) {
            members.add(MemoryLayout.paddingLayout(padding));
        }
        members.add(ValueLayout.ADDRESS.withName("ptstrName"));
        return MemoryLayout.structLayout(members.toArray(MemoryLayout[]::new));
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
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment name = arena.allocateFrom(path.toAbsolutePath().toString(), StandardCharsets.UTF_16LE);
            MemorySegment dacl = arena.allocate(ValueLayout.ADDRESS);
            MemorySegment descriptor = arena.allocate(ValueLayout.ADDRESS);
            MemorySegment accountName = arena.allocateFrom(account, StandardCharsets.UTF_16LE);
            MemorySegment trustee = arena.allocate(TRUSTEE_LAYOUT);
            MemorySegment mask = arena.allocate(ValueLayout.JAVA_INT);
            try {
                int status = (int) Functions.GET_NAMED_SECURITY_INFO.invokeExact(name, SE_FILE_OBJECT, DACL_SECURITY_INFORMATION,
                        MemorySegment.NULL, MemorySegment.NULL, dacl, MemorySegment.NULL, descriptor);
                if (status != 0) {
                    throw new IOException("GetNamedSecurityInfoW failed with status " + status + " for " + path);
                }
                try {
                    Functions.BUILD_TRUSTEE.invokeExact(trustee, accountName);
                    status = (int) Functions.EFFECTIVE_RIGHTS.invokeExact(dacl.get(ValueLayout.ADDRESS, 0), trustee, mask);
                    if (status != 0) {
                        throw new IOException("GetEffectiveRightsFromAclW failed with status " + status + " for " + account);
                    }
                    return mask.get(ValueLayout.JAVA_INT, 0);
                } finally {
                    MemorySegment ignored = (MemorySegment) Functions.LOCAL_FREE.invokeExact(descriptor.get(ValueLayout.ADDRESS, 0));
                }
            } catch (IOException failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new IOException("a call of the Windows API failed", failure);
            }
        }
    }

    /**
     * The functions, linked once, when the first rights are asked for. This is the only place of the class that links a native function
     * ({@code SymbolLookup.libraryLookup}, {@code Linker.downcallHandle}), and javac 25 reports both as restricted methods
     * ({@code [restricted]}: a wrong function signature, structure layout or memory lifetime can crash the JVM or corrupt memory), so
     * the acknowledgement is given here and nowhere else in the class. The libraries stay open with the JVM
     * ({@code Arena.global()}), as the handles are used for its whole life. The call cannot be avoided: Windows alone computes the
     * effective rights of an account from the ACL of a file, and the JDK has no API for it. The annotation is the way the javac
     * documentation gives to acknowledge the category (https://docs.oracle.com/en/java/javase/25/docs/specs/man/javac.html,
     * {@code -Xlint} keys: {@code restricted} "can be used with the {@code @SuppressWarnings} annotation to suppress warnings in a
     * part of the source code").
     */
    @SuppressWarnings("restricted")
    private static final class Functions {

        static final MethodHandle GET_NAMED_SECURITY_INFO;
        static final MethodHandle BUILD_TRUSTEE;
        static final MethodHandle EFFECTIVE_RIGHTS;
        static final MethodHandle LOCAL_FREE;

        static {
            Linker linker = Linker.nativeLinker();
            SymbolLookup advapi32 = SymbolLookup.libraryLookup("advapi32", Arena.global());
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32", Arena.global());
            GET_NAMED_SECURITY_INFO = linker.downcallHandle(advapi32.find("GetNamedSecurityInfoW").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            BUILD_TRUSTEE = linker.downcallHandle(advapi32.find("BuildTrusteeWithNameW").orElseThrow(),
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            EFFECTIVE_RIGHTS = linker.downcallHandle(advapi32.find("GetEffectiveRightsFromAclW").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            LOCAL_FREE = linker.downcallHandle(kernel32.find("LocalFree").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        }

        private Functions() {
        }
    }
}
