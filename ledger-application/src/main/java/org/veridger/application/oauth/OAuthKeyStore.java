// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.ServiceAccountProperties;
import org.veridger.attestation.AttestationException;
import org.veridger.attestation.Ed25519Jws;
import org.veridger.attestation.PublicKeys;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.value.VisibleText;
import org.veridger.files.FileProtection;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PrivateFolder;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServiceRole;

/**
 * Non-transactional owner-only disk store and in-memory holder for Ed25519 OAuth 2.1 signing keys.
 *
 * <p>Disk preparation runs strictly at startup outside any {@code @Transactional} method (satisfying {@code ARC-PRN-05}).
 * Runtime token signing and verification read only the immutable in-memory snapshot or public keys from the database.
 */
@Component
@RequiredArgsConstructor
public class OAuthKeyStore {

    private static final String KEY_SUFFIX = ".ed25519";
    private static final String PRIVATE_LINE_PREFIX = "private-pkcs8:";
    private static final String PUBLIC_LINE_PREFIX = "public-x509:";
    private static final int MAX_KEY_FILE_BYTES = 64 * 1024;
    private static final byte[] PROBE_JSON = "{}".getBytes(StandardCharsets.UTF_8);

    /** Key metadata discovered or created on disk during non-transactional startup preparation. */
    public record LoadedKey(String keyId, String publicKey) {
    }

    /** Result of preparing disk keys, optionally naming a newly generated key requested for rotation. */
    public record PreparedKeys(List<LoadedKey> keys, @Nullable String newlyGeneratedKeyId) {
    }

    /** Active signing key material held in memory for EdDSA JWT issuance. */
    public record SigningMaterial(String keyId, PrivateKey privateKey, PublicKey publicKey, String publicKeyX509) {
    }

    /** RFC 7517 / RFC 8037 OKP Ed25519 JWK entry for {@code /.well-known/jwks.json}. */
    public record JwkKey(String kty, String crv, String use, String alg, String kid, String x) {
    }

    private record Snapshot(@Nullable String activeKeyId, Map<String, SigningMaterial> byId) {
    }

    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>(new Snapshot(null, Map.of()));
    private final ServiceAccountProperties service;

    /**
     * Ensures {@code keyDirectory} exists with owner-only permissions, loads any existing {@code *.ed25519} key files,
     * generates one if none exist, caches them in memory, and returns their public metadata for database reconciliation.
     */
    public List<LoadedKey> prepareOnDisk(Path keyDirectory) {
        return prepareOnDisk(keyDirectory, Set.of());
    }

    /**
     * As {@link #prepareOnDisk(Path)}, leaving out the key files of {@code retiredKeyIds}: a key that stopped signing
     * never signs again, and when no other key file is there a new key is generated. The files left out stay on disk.
     */
    public List<LoadedKey> prepareOnDisk(Path keyDirectory, Set<String> retiredKeyIds) {
        return prepareOnDisk(keyDirectory, retiredKeyIds, false).keys();
    }

    /**
     * As {@link #prepareOnDisk(Path, Set)}, additionally generating a brand-new Ed25519 key pair on disk when
     * {@code generateFreshActive} is {@code true} (used at MCP startup to fulfill a queued owner rotation request).
     */
    public PreparedKeys prepareOnDisk(Path keyDirectory, Set<String> retiredKeyIds, boolean generateFreshActive) {
        Objects.requireNonNull(keyDirectory, "keyDirectory");
        Objects.requireNonNull(retiredKeyIds, "retiredKeyIds");
        ensurePrivateDirectory(keyDirectory);
        Map<String, SigningMaterial> loaded = loadExistingKeys(keyDirectory);
        loaded.keySet().removeAll(retiredKeyIds);
        String newlyGenerated = null;
        if (generateFreshActive || loaded.isEmpty()) {
            SigningMaterial generated = generateAndWriteKey(keyDirectory);
            loaded.put(generated.keyId(), generated);
            if (generateFreshActive) {
                newlyGenerated = generated.keyId();
            }
        }
        String firstKeyId = newlyGenerated != null ? newlyGenerated : loaded.keySet().iterator().next();
        snapshot.set(new Snapshot(firstKeyId, Map.copyOf(loaded)));
        List<LoadedKey> result = new ArrayList<>(loaded.size());
        for (SigningMaterial material : loaded.values()) {
            result.add(new LoadedKey(material.keyId(), material.publicKeyX509()));
        }
        return new PreparedKeys(List.copyOf(result), newlyGenerated);
    }

    /** Selects which loaded key id is used for signing newly minted access tokens. */
    public void selectActiveKey(String activeKeyId) {
        Snapshot current = snapshot.get();
        if (!current.byId().containsKey(activeKeyId)) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE, List.of(activeKeyId));
        }
        snapshot.set(new Snapshot(activeKeyId, current.byId()));
    }

    /** Loads an in-memory key pair directly (used by unit tests without touching disk). */
    public LoadedKey installInMemory(KeyPair pair) {
        String pubX509 = PublicKeys.encode(pair.getPublic());
        String kid = Ed25519Jws.keyIdOf(pair.getPublic());
        SigningMaterial material = new SigningMaterial(kid, pair.getPrivate(), pair.getPublic(), pubX509);
        Map<String, SigningMaterial> updated = new LinkedHashMap<>(snapshot.get().byId());
        updated.put(kid, material);
        snapshot.set(new Snapshot(kid, Map.copyOf(updated)));
        return new LoadedKey(kid, pubX509);
    }

    /** Returns the active signing material for minting EdDSA access tokens. */
    public SigningMaterial requireActiveSigningMaterial() {
        Snapshot current = snapshot.get();
        String activeKeyId = current.activeKeyId();
        if (activeKeyId == null) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE, List.of("oauth-active-key"));
        }
        SigningMaterial material = current.byId().get(activeKeyId);
        if (material == null) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE, List.of(activeKeyId));
        }
        return material;
    }

    /**
     * Converts the given {@link OAuthSigningKey} database rows into RFC 8037 OKP JWK entries; the caller chooses the
     * rows to publish ({@code OAuthKeyBootstrapService#listVerifyingKeys}).
     */
    public List<JwkKey> toJwks(List<OAuthSigningKey> verifyingRows) {
        List<JwkKey> keys = new ArrayList<>(verifyingRows.size());
        for (OAuthSigningKey row : verifyingRows) {
            try {
                PublicKey publicKey = PublicKeys.decode(row.publicKey());
                String x = Ed25519Jws.jwkThumbprintX(publicKey);
                keys.add(new JwkKey("OKP", "Ed25519", "sig", "EdDSA", row.keyId(), x));
            } catch (AttestationException corrupted) {
                throw new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION,
                        List.of("invalid oauth_signing_key public key: " + row.keyId()), corrupted);
            }
        }
        return List.copyOf(keys);
    }

    private void ensurePrivateDirectory(Path directory) {
        try {
            rejectLinksAndNonDirectoryTarget(directory);
            Path parent = directory.getParent();
            if (parent != null && !Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(parent);
            }
            Optional<FileProtection.Exposure> exposure = PrivateFolder.ensure(directory,
                    fs -> new FileProtection.Acl(processUser(fs), serviceAccounts(fs), true).entries(true));
            if (exposure.isPresent()) {
                throw unsafe(ErrorPhrase.OAUTH_DIRECTORY_EXPOSED.text());
            }
            verifySettledDirectory(directory);
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
    }

    private static void rejectLinksAndNonDirectoryTarget(Path directory) throws IOException {
        try {
            PathGuards.requireNoLinkAncestors(directory);
        } catch (PathGuards.LinkException link) {
            throw unsafe(ErrorPhrase.OAUTH_DIRECTORY_THROUGH_LINK.text(), link);
        }
        try {
            Optional<BasicFileAttributes> existing = PathGuards.readPlainIfPresent(directory);
            if (existing.isPresent() && !existing.orElseThrow().isDirectory()) {
                throw unsafe(ErrorPhrase.OAUTH_PATH_NOT_DIRECTORY.text());
            }
        } catch (PathGuards.LinkException link) {
            throw unsafe(ErrorPhrase.OAUTH_DIRECTORY_IS_LINK.text(), link);
        }
    }

    private static void verifySettledDirectory(Path directory) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(directory, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (PathGuards.isLinkOrReparse(attrs)) {
            throw unsafe(ErrorPhrase.OAUTH_DIRECTORY_IS_LINK.text());
        }
        if (!attrs.isDirectory()) {
            throw unsafe(ErrorPhrase.OAUTH_PATH_NOT_DIRECTORY.text());
        }
        if (!Objects.equals(directory.toRealPath(LinkOption.NOFOLLOW_LINKS), directory.toRealPath())) {
            throw unsafe(ErrorPhrase.OAUTH_DIRECTORY_THROUGH_LINK.text());
        }
    }

    private Map<String, SigningMaterial> loadExistingKeys(Path directory) {
        List<Path> keyFiles;
        try (Stream<Path> walk = Files.list(directory)) {
            keyFiles = walk.filter(p -> p.getFileName().toString().endsWith(KEY_SUFFIX))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
        Map<String, SigningMaterial> loaded = new LinkedHashMap<>();
        for (Path file : keyFiles) {
            SigningMaterial material = readKeyFile(file);
            loaded.put(material.keyId(), material);
        }
        return loaded;
    }

    private SigningMaterial readKeyFile(Path file) {
        String fileName = file.getFileName().toString();
        String expectedKid = fileName.substring(0, fileName.length() - KEY_SUFFIX.length());
        List<String> lines;
        try {
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (PathGuards.isLinkOrReparse(attrs)) {
                throw unsafe(ErrorPhrase.OAUTH_FILE_IS_LINK.text());
            }
            if (!attrs.isRegularFile()) {
                throw unsafe(ErrorPhrase.OAUTH_FILE_NOT_REGULAR.text());
            }
            if (!Objects.equals(file.toRealPath(LinkOption.NOFOLLOW_LINKS), file.toRealPath())) {
                throw unsafe(ErrorPhrase.OAUTH_FILE_IS_LINK.text());
            }
            if (protectionOf(file).openExposure(file).isPresent()) {
                throw unsafe(ErrorPhrase.OAUTH_FILE_EXPOSED.text());
            }
            // never through a link, and the file that was checked: one swapped in since then is refused
            lines = StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(PathGuards.readPlainFile(file, MAX_KEY_FILE_BYTES))).toString().lines().toList();
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
        String privB64 = null;
        String pubB64 = null;
        for (String rawLine : lines) {
            String line = VisibleText.stripEdges(rawLine);
            if (line.startsWith(PRIVATE_LINE_PREFIX)) {
                privB64 = VisibleText.stripEdges(line.substring(PRIVATE_LINE_PREFIX.length()));
            } else if (line.startsWith(PUBLIC_LINE_PREFIX)) {
                pubB64 = VisibleText.stripEdges(line.substring(PUBLIC_LINE_PREFIX.length()));
            }
        }
        if (privB64 == null || pubB64 == null) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE, List.of(expectedKid));
        }
        try {
            PrivateKey privateKey = Ed25519Jws.decodePrivateKey(privB64);
            PublicKey publicKey = PublicKeys.decode(pubB64);
            String derivedKid = Ed25519Jws.keyIdOf(publicKey);
            if (!Objects.equals(expectedKid, derivedKid)) {
                throw new InfrastructureException(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE, List.of(expectedKid));
            }
            String probe = Ed25519Jws.sign(PROBE_JSON, PROBE_JSON, privateKey);
            Ed25519Jws.verify(probe, ignored -> publicKey);
            return new SigningMaterial(derivedKid, privateKey, publicKey, pubB64);
        } catch (IllegalArgumentException | AttestationException invalid) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_SIGNING_KEY_UNUSABLE, List.of(expectedKid), invalid);
        }
    }

    private SigningMaterial generateAndWriteKey(Path directory) {
        KeyPair pair = Ed25519Jws.generateKeyPair();
        String privB64 = Ed25519Jws.encodePrivateKey(pair.getPrivate());
        String pubB64 = PublicKeys.encode(pair.getPublic());
        String kid = Ed25519Jws.keyIdOf(pair.getPublic());
        String content = PRIVATE_LINE_PREFIX + privB64 + "\n" + PUBLIC_LINE_PREFIX + pubB64 + "\n";
        Path target = directory.resolve(kid + KEY_SUFFIX);
        try {
            NewFile privateFile = privateFile(protectionOf(directory));
            try (PinnedDirectory folder = PinnedDirectory.open(directory.toRealPath())) {
                folder.writeAtomic(target.getFileName().toString(), privateFile,
                        out -> out.write(content.getBytes(StandardCharsets.UTF_8)));
            }
            return readKeyFile(target);
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
    }

    /** A new key file with {@code protection}, which is certain before the key is written; it takes the place of nothing. */
    private static NewFile privateFile(FileProtection protection) {
        return NewFile.of(NewFileMode.PRIVATE).over(NewFile.Existing.NOTHING).protectedBy(new NewFile.Protection() {
            @Override
            public FileAttribute<?>[] fileAttributes() {
                return protection.fileAttributes();
            }

            @Override
            public void settle(Path created) throws IOException {
                protection.settle(created, false).ifPresent(_ -> {
                    throw unsafe(ErrorPhrase.OAUTH_NEW_FILE_EXPOSED.text());
                });
            }
        });
    }

    /** The protection of what is kept at {@code path}, chosen by the volume that holds it. */
    private FileProtection protectionOf(Path path) throws IOException {
        return FileProtection
                .select(path, aclSystem -> new FileProtection.Acl(processUser(aclSystem), serviceAccounts(aclSystem), true))
                .orElseThrow(() -> unsafe(ErrorPhrase.NO_FILE_PROTECTION.text()));
    }

    /** The signing keys are the MCP server's alone. */
    private Set<UserPrincipal> serviceAccounts(FileSystem fileSystem) {
        try {
            return service.services().principals(fileSystem, Set.of(ServiceRole.MCP));
        } catch (UserPrincipalNotFoundException unknown) {
            throw unsafe(ErrorPhrase.SERVICE_ACCOUNT_UNKNOWN.text(), unknown);
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
    }

    private static UserPrincipal processUser(FileSystem fileSystem) {
        try {
            return ProcessAccount.principal(fileSystem);
        } catch (UserPrincipalNotFoundException unknown) {
            throw unsafe(ErrorPhrase.PROCESS_ACCOUNT_UNKNOWN.text(), unknown);
        } catch (IOException failure) {
            throw new InfrastructureException(InfrastructureCode.OAUTH_KEY_STORAGE_IO_ERROR,
                    List.of(failure.getClass().getSimpleName()), failure);
        }
    }

    private static InfrastructureException unsafe(String detail) {
        return new InfrastructureException(InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE, List.of(detail));
    }

    private static InfrastructureException unsafe(String detail, Throwable cause) {
        return new InfrastructureException(InfrastructureCode.OAUTH_KEY_STORAGE_UNSAFE, List.of(detail), cause);
    }
}
