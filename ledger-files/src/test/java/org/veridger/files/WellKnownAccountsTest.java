// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.files.FilesFixtures.HOST;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.testing.files.InMemoryFileSystem.Account;
import org.veridger.testing.files.InMemoryFileSystem;

/**
 * The well-known accounts of Windows are found by their SID, never by an English name: the Windows API turns the SID into the name of
 * this host, and the decisions of the product follow that name whatever its language (a host in German is played by a table).
 */
class WellKnownAccountsTest {

    private static final String REF = "org.veridger.files.WellKnownAccountsTest.";

    /** A Windows in German, as far as the names go: none of them is the English name. */
    private static final WellKnownAccounts GERMAN = account -> switch (account) {
        case SERVICE -> "NT-AUTORITÄT\\LOKALER DIENST";
        case SYSTEM -> "NT-AUTORITÄT\\SYSTEM";
        case ADMINISTRATORS -> "VORDEFINIERT\\Administratoren";
        case EVERYONE -> "Jeder";
        case AUTHENTICATED_USERS -> "NT-AUTORITÄT\\Authentifizierte Benutzer";
        case USERS -> "VORDEFINIERT\\Benutzer";
    };

    private static void assumeWindows() {
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.ACL, "the Windows API is called on a file system with ACLs only");
    }

    @Test
    @VeridgerCase(testRef = REF + "theSidsAreTheWellKnownOnes()")
    @DisplayName("the SIDs are the well-known ones: LocalService, SYSTEM, Administrators, Everyone, Authenticated Users, Users")
    void theSidsAreTheWellKnownOnes() {
        Map<WellKnownAccount, String> expected = new EnumMap<>(Map.of(WellKnownAccount.SERVICE, "S-1-5-19", WellKnownAccount.SYSTEM,
                "S-1-5-18", WellKnownAccount.ADMINISTRATORS, "S-1-5-32-544", WellKnownAccount.EVERYONE, "S-1-1-0",
                WellKnownAccount.AUTHENTICATED_USERS, "S-1-5-11", WellKnownAccount.USERS, "S-1-5-32-545"));

        for (WellKnownAccount account : WellKnownAccount.values()) {
            assertThat(account.sid()).as("%s", account).isEqualTo(expected.get(account));
        }
    }

    @Test
    @VeridgerCase(testRef = REF + "aHostWithOtherNamesIsJudgedBySid()")
    @DisplayName("on a host whose names are not English the administrative principals are its own (in any case), not the English ones")
    void aHostWithOtherNamesIsJudgedBySid() throws IOException {
        assertThat(ServicePrincipalAcl.isAdministrative(new Account("NT-AUTORITÄT\\SYSTEM"), GERMAN)).isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(new Account("VORDEFINIERT\\Administratoren"), GERMAN)).isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(new Account("vordefiniert\\administratoren"), GERMAN)).isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(new Account("nt-autorität\\system"), GERMAN)).isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(new Account("NT-AUTORITÄT\\LOKALER DIENST"), GERMAN)).isFalse();
        assertThat(ServicePrincipalAcl.isAdministrative(new Account("NT AUTHORITY\\SYSTEM"), GERMAN)).isFalse();
        assertThat(ServicePrincipalAcl.isAdministrative(new Account("BUILTIN\\Administrators"), GERMAN)).isFalse();
    }

    @Test
    @VeridgerCase(testRef = REF + "theServiceAccountIsLookedUpByTheHostsName()")
    @DisplayName("the service account is looked up by the name the host gives it, and a name of another language is not found")
    void theServiceAccountIsLookedUpByTheHostsName() throws IOException {
        Account service = new Account("NT-AUTORITÄT\\LOKALER DIENST");
        FileSystem german = new FileSystemWithViews(HOST, FileSystemWithViews.WINDOWS, Map.of(service.getName(), service));

        assertThat(ServicePrincipalAcl.principal(german, WellKnownAccount.SERVICE, GERMAN)).isSameAs(service);
        assertThatThrownBy(() -> ServicePrincipalAcl.principal(german, WellKnownAccount.SERVICE, account -> "NT AUTHORITY\\LocalService"))
                .isInstanceOf(UserPrincipalNotFoundException.class);
    }

    @Test
    @VeridgerCase(testRef = REF + "cachedResolvesEachAccountOnceAndDoesNotCacheFailures()")
    @DisplayName("the cache asks for each account once, keeps every account apart, and does not keep a failure")
    void cachedResolvesEachAccountOnceAndDoesNotCacheFailures() throws IOException {
        Map<WellKnownAccount, AtomicInteger> calls = new EnumMap<>(WellKnownAccount.class);
        for (WellKnownAccount account : WellKnownAccount.values()) {
            calls.put(account, new AtomicInteger());
        }
        AtomicInteger failOnce = new AtomicInteger();
        WellKnownAccounts cached = WellKnownAccounts.cached(account -> {
            int attempt = calls.get(account).incrementAndGet();
            if (account == WellKnownAccount.SYSTEM && failOnce.getAndIncrement() == 0) {
                throw new IOException("transient lookup failure");
            }
            return account.name() + "-" + attempt;
        });

        assertThatThrownBy(() -> cached.nameOf(WellKnownAccount.SYSTEM)).isInstanceOf(IOException.class);
        for (int i = 0; i < 2; i++) {
            assertThat(cached.nameOf(WellKnownAccount.SYSTEM)).isEqualTo("SYSTEM-2");
            assertThat(cached.nameOf(WellKnownAccount.ADMINISTRATORS)).isEqualTo("ADMINISTRATORS-1");
            assertThat(cached.nameOf(WellKnownAccount.SERVICE)).isEqualTo("SERVICE-1");
        }
        assertThat(calls.get(WellKnownAccount.SYSTEM)).hasValue(2);
        assertThat(calls.get(WellKnownAccount.ADMINISTRATORS)).hasValue(1);
    }

    @Test
    @DisplayName("a caller that waits while another resolves the same account gets the name the other resolved, and the host is asked "
            + "once")
    void aWaitingCallerTakesTheResolvedName() throws Exception {
        CountDownLatch resolving = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        WellKnownAccounts cached = WellKnownAccounts.cached(account -> {
            calls.incrementAndGet();
            resolving.countDown();
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            return "resolved";
        });
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<String> first = pool.submit(() -> cached.nameOf(WellKnownAccount.SERVICE));
            assertThat(resolving.await(10, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<Thread> waiterThread = new CompletableFuture<>();
            Future<String> second = pool.submit(() -> {
                waiterThread.complete(Thread.currentThread());
                return cached.nameOf(WellKnownAccount.SERVICE);
            });
            Thread waiter = waiterThread.get(10, TimeUnit.SECONDS);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (waiter.getState() != Thread.State.BLOCKED) {
                assertThat(System.nanoTime()).as("the second caller waits for the lock").isLessThan(deadline);
                Thread.onSpinWait();
            }
            release.countDown();

            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo("resolved");
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo("resolved");
        }
        assertThat(calls).hasValue(1);
    }

    @Test
    @VeridgerCase(testRef = REF + "eachSidIsAnAccountOfThisHost()")
    @DisplayName("on Windows each well-known account has a name on this host, the file system finds it, and they are distinct accounts")
    void eachSidIsAnAccountOfThisHost() throws IOException {
        assumeWindows();
        UserPrincipalLookupService lookup = HOST.getUserPrincipalLookupService();
        Map<WellKnownAccount, UserPrincipal> found = new EnumMap<>(WellKnownAccount.class);

        for (WellKnownAccount account : WellKnownAccount.values()) {
            String name = WellKnownAccounts.host().nameOf(account);
            found.put(account, lookup.lookupPrincipalByName(name));
            String principalName = found.get(account).getName();
            assertThat(principalName.startsWith("\\") ? principalName.substring(1) : principalName).as("%s", account)
                    .isEqualToIgnoringCase(name);
            assertThat(new WindowsAccountNames().nameOf(account)).isEqualTo(name);
        }
        assertThat(found.values()).doesNotHaveDuplicates();
        assertThat(WellKnownAccounts.host().nameOf(WellKnownAccount.EVERYONE)).as("an account without a domain").doesNotContain("\\");
        assertThat(WellKnownAccounts.host().nameOf(WellKnownAccount.SYSTEM)).as("an account with a domain").contains("\\");
    }

    @Test
    @VeridgerCase(testRef = REF + "theProductJudgesByTheSid()")
    @DisplayName("on Windows the service principal is the one of the name of its SID, and SYSTEM and Administrators are administrative "
            + "by SID, LocalService and Everyone are not")
    void theProductJudgesByTheSid() throws IOException {
        assumeWindows();
        UserPrincipalLookupService lookup = HOST.getUserPrincipalLookupService();
        WellKnownAccounts host = WellKnownAccounts.host();

        assertThat(ServicePrincipalAcl.principal(HOST)).isEqualTo(lookup.lookupPrincipalByName(host.nameOf(WellKnownAccount.SERVICE)));
        assertThat(ServicePrincipalAcl.isAdministrative(lookup.lookupPrincipalByName(host.nameOf(WellKnownAccount.SYSTEM)))).isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(lookup.lookupPrincipalByName(host.nameOf(WellKnownAccount.ADMINISTRATORS))))
                .isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(ServicePrincipalAcl.principal(HOST))).isFalse();
        assertThat(ServicePrincipalAcl.isAdministrative(ServicePrincipalAcl.principal(HOST, WellKnownAccount.EVERYONE, host))).isFalse();
    }

    @Test
    @VeridgerCase(testRef = REF + "anUnknownSidIsRefused()")
    @DisplayName("a SID that no account has, and a text that is no SID, are an IOException naming the function and the status")
    void anUnknownSidIsRefused() {
        assumeWindows();

        assertThatThrownBy(() -> new WindowsAccountNames().nameOfSid("S-1-5-21-1-2-3-424242")).isInstanceOf(IOException.class)
                .hasMessageContaining("LookupAccountSidW").hasMessageContaining("status");
        assertThatThrownBy(() -> new WindowsAccountNames().nameOfSid("not a sid")).isInstanceOf(IOException.class)
                .hasMessageContaining("ConvertStringSidToSidW");
    }
}
