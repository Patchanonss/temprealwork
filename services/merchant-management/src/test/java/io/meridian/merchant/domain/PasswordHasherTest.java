package io.meridian.merchant.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PasswordHasherTest {
    private final PasswordHasher hasher = new PasswordHasher();

    @Test
    void hashesAndVerifiesWithUniqueSalt() {
        String first = hasher.hash("SuperSecret#2026");
        String second = hasher.hash("SuperSecret#2026");
        assertNotEquals(first, second);
        assertTrue(hasher.verify("SuperSecret#2026", first));
        assertTrue(hasher.verify("SuperSecret#2026", second));
        assertFalse(hasher.verify("WrongPassword", first));
    }

    @Test
    void rejectsShortPasswords() {
        DomainException ex = assertThrows(DomainException.class, () -> hasher.hash("short"));
        assertEquals(400, ex.status());
    }
}
