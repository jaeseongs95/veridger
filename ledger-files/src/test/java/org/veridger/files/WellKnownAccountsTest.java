// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The well-known accounts of Windows are found by their SID and not by an English name; the Windows API turns the SID
 * into the name of this host, which the file system of this host looks up. Decisions of the product follow the names
 * that the host gives, whatever language they are in (a host that is not English is played by a table of names).
 */
class WellKnownAccountsTest {

    private static final FileSystem HOST = FileSystems.getDefault();

    /** A Windows in German, as far as the names go: none of them is the English name. */
    private static final WellKnownAccounts GERMAN = account -> switch (account) {
        case SERVICE -> "NT-AUTORITÄT\\LOKALER DIENST";
        case SYSTEM -> "NT-AUTORITÄT\\SYSTEM";
        case ADMINISTRATORS -> "VORDEFINIERT\\Administratoren";
        case EVERYONE -> "Jeder";
        case AUTHENTICATED_USERS -> "NT-AUTORITÄT\\Authentifizierte Benutzer";
        case USERS -> "VORDEFINIERT\\Benutzer";
    };

    private static boolean hasAcls() {
        return FileKind.of(HOST) == FileKind.ACL;
    }

    @Test
    @DisplayName("The SIDs are the well-known ones: S-1-5-19 LocalService, S-1-5-18 SYSTEM, S-1-5-32-544 Administrators, S-1-1-0 Everyone, S-1-5-11 Authenticated Users, S-1-5-32-545 Users")
    void theSidsAreTheWellKnownOnes() {
        assertThat(WellKnownAccount.SERVICE.sid()).isEqualTo("S-1-5-19");
        assertThat(WellKnownAccount.SYSTEM.sid()).isEqualTo("S-1-5-18");
        assertThat(WellKnownAccount.ADMINISTRATORS.sid()).isEqualTo("S-1-5-32-544");
        assertThat(WellKnownAccount.EVERYONE.sid()).isEqualTo("S-1-1-0");
        assertThat(WellKnownAccount.AUTHENTICATED_USERS.sid()).isEqualTo("S-1-5-11");
        assertThat(WellKnownAccount.USERS.sid()).isEqualTo("S-1-5-32-545");
    }

    @Test
    @DisplayName("On Windows each well-known account has a name on this host, and the file system looks that name up as a real account")
    void eachSidIsAnAccountOfThisHost() throws IOException {
        Assumptions.assumeTrue(hasAcls(), "the Windows API is called on a file system with ACLs only");
        UserPrincipalLookupService lookup = HOST.getUserPrincipalLookupService();
        Map<WellKnownAccount, UserPrincipal> found = new EnumMap<>(WellKnownAccount.class);

        for (WellKnownAccount account : WellKnownAccount.values()) {
            String name = WellKnownAccounts.host().nameOf(account);
            assertThat(name).as(account.name()).isNotBlank();
            found.put(account, lookup.lookupPrincipalByName(name));
            String principalName = found.get(account).getName();
            String normalized = principalName.startsWith("\\") ? principalName.substring(1) : principalName;
            assertThat(normalized).as("the name of the principal of %s", account).isEqualToIgnoringCase(name);
        }
        assertThat(found.values()).as("distinct well-known accounts").doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("On Windows the service account principal is the principal of the name of its SID, and SYSTEM and Administrators are administrative by SID")
    void theProductJudgesByTheSid() throws IOException {
        Assumptions.assumeTrue(hasAcls(), "the Windows API is called on a file system with ACLs only");
        UserPrincipalLookupService lookup = HOST.getUserPrincipalLookupService();
        WellKnownAccounts host = WellKnownAccounts.host();

        assertThat(ServicePrincipalAcl.principal(HOST))
                .isEqualTo(lookup.lookupPrincipalByName(host.nameOf(WellKnownAccount.SERVICE)));
        assertThat(ServicePrincipalAcl.isAdministrative(lookup.lookupPrincipalByName(host.nameOf(WellKnownAccount.SYSTEM)))).isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(lookup.lookupPrincipalByName(host.nameOf(WellKnownAccount.ADMINISTRATORS))))
                .isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(ServicePrincipalAcl.principal(HOST))).as("LocalService is not").isFalse();
        assertThat(ServicePrincipalAcl.isAdministrative(
                ServicePrincipalAcl.principal(HOST, WellKnownAccount.EVERYONE, host))).as("Everyone is not").isFalse();
    }

    @Test
    @DisplayName("A SID that no account has is an IOException that names the function and the status, not a name")
    void anUnknownSidIsRefused() {
        Assumptions.assumeTrue(hasAcls(), "the Windows API is called on a file system with ACLs only");

        assertThatThrownBy(() -> new WindowsAccountNames().nameOfSid("S-1-5-21-1-2-3-424242"))
                .isInstanceOf(IOException.class).hasMessageContaining("LookupAccountSidW").hasMessageContaining("status");
        assertThatThrownBy(() -> new WindowsAccountNames().nameOfSid("not a sid"))
                .isInstanceOf(IOException.class).hasMessageContaining("ConvertStringSidToSidW");
    }

    @Test
    @DisplayName("A host whose account names are not English: the administrative principals are the German ones and not the English ones")
    void aHostWithOtherNamesIsJudgedBySid() throws IOException {
        assertThat(ServicePrincipalAcl.isAdministrative(new Named("NT-AUTORITÄT\\SYSTEM"), GERMAN)).isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(new Named("VORDEFINIERT\\Administratoren"), GERMAN)).isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(new Named("vordefiniert\\administratoren"), GERMAN)).as("case").isTrue();
        assertThat(ServicePrincipalAcl.isAdministrative(new Named("NT-AUTORITÄT\\LOKALER DIENST"), GERMAN)).isFalse();
        assertThat(ServicePrincipalAcl.isAdministrative(new Named("NT AUTHORITY\\SYSTEM"), GERMAN))
                .as("the English name belongs to nobody on this host: no name is written in the product").isFalse();
        assertThat(ServicePrincipalAcl.isAdministrative(new Named("BUILTIN\\Administrators"), GERMAN)).isFalse();
    }

    @Test
    @DisplayName("The service account is looked up by the name the host gives it, whatever language it is in")
    void theServiceAccountIsLookedUpByTheHostsName() throws IOException {
        Named service = new Named("NT-AUTORITÄT\\LOKALER DIENST");
        FileSystem german = new FileSystemWithViews(HOST, FileSystemWithViews.WINDOWS, Map.of(service.getName(), service));

        assertThat(ServicePrincipalAcl.principal(german, WellKnownAccount.SERVICE, GERMAN)).isSameAs(service);
        assertThatThrownBy(() -> ServicePrincipalAcl.principal(german, WellKnownAccount.SERVICE,
                account -> "NT AUTHORITY\\LocalService")).isInstanceOf(UserPrincipalNotFoundException.class);
    }

    @Test
    @DisplayName("cached well-known accounts resolve each account at most once and do not cache failures")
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
        assertThat(cached.nameOf(WellKnownAccount.SYSTEM)).isEqualTo("SYSTEM-2");
        assertThat(cached.nameOf(WellKnownAccount.SYSTEM)).isEqualTo("SYSTEM-2");
        assertThat(cached.nameOf(WellKnownAccount.ADMINISTRATORS)).isEqualTo("ADMINISTRATORS-1");
        assertThat(cached.nameOf(WellKnownAccount.ADMINISTRATORS)).isEqualTo("ADMINISTRATORS-1");
        assertThat(cached.nameOf(WellKnownAccount.SERVICE)).isEqualTo("SERVICE-1");
        assertThat(cached.nameOf(WellKnownAccount.SERVICE)).isEqualTo("SERVICE-1");

        assertThat(calls.get(WellKnownAccount.SYSTEM).get()).isEqualTo(2);
        assertThat(calls.get(WellKnownAccount.ADMINISTRATORS).get()).isEqualTo(1);
        assertThat(calls.get(WellKnownAccount.SERVICE).get()).isEqualTo(1);
    }

    /** A principal that is only a name. */
    private record Named(String name) implements UserPrincipal {

        @Override
        public String getName() {
            return name;
        }
    }
}
