package at.esoren.vystormlocks.locks.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.*;

/**
 * A protected block: owner and optional password (salt + hash, both Base64; null = none). Any thread.
 * Internal, not API.
 */
public record Lock(UUID owner, String salt, String hash, int rememberMinutes, Set<UUID> guests, UUID passwordRevision, Access access) {
    Lock(UUID owner, String salt, String hash, int minutes, Set<UUID> guests, UUID passwordRevision) {
        this(owner, salt, hash, minutes, guests, passwordRevision, Access.PRIVATE);
    }
    public Lock(UUID owner, String salt, String hash, int minutes, Set<UUID> guests) {
        this(owner, salt, hash, minutes, guests, UUID.randomUUID());
    }
    public boolean sameGrant(Lock grant) { return grant != null && passwordRevision.equals(grant.passwordRevision()); }
    public Lock(UUID owner, String salt, String hash) { this(owner, salt, hash, 0, Set.of()); }
    public Lock {
        guests = Set.copyOf(guests);
        if (access == null) access = Access.PRIVATE;
        if (rememberMinutes < 0 || rememberMinutes > 60) throw new IllegalArgumentException("Invalid password duration");
    }
    public boolean hasPassword() { return hash != null; }
    public boolean matches(String password) {
        return hash != null && password != null && MessageDigest.isEqual(
                Base64.getDecoder().decode(hash), digest(Base64.getDecoder().decode(salt), password));
    }
    public Lock withPassword(String password) {
        if (password == null) return new Lock(owner, null, null, rememberMinutes, guests, UUID.randomUUID(), access);
        byte[] s = new byte[16];
        new SecureRandom().nextBytes(s);
        return new Lock(owner, Base64.getEncoder().encodeToString(s), Base64.getEncoder().encodeToString(digest(s, password)), rememberMinutes, guests,
                UUID.randomUUID(), access);
    }
    /** The same lock with another access for everybody else; password grants stay valid. */
    public Lock withAccess(Access access) { return new Lock(owner, salt, hash, rememberMinutes, guests, passwordRevision, access); }

    private static byte[] digest(byte[] salt, String password) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            return md.digest(password.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
