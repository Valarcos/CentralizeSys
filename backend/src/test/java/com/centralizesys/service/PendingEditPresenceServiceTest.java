package com.centralizesys.service;

import com.centralizesys.model.sales.PendingEditPresenceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

class PendingEditPresenceServiceTest {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Argentina/Buenos_Aires");

    private Instant currentInstant;
    private PendingEditPresenceService service;

    @BeforeEach
    void setUp() {
        currentInstant = Instant.parse("2026-12-08T15:00:00Z");
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return BUSINESS_ZONE;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return currentInstant;
            }
        };
        service = new PendingEditPresenceService(mutableClock);
    }

    @Test
    @DisplayName("Claiming presence warns other users with name and timestamp while returning inactive to owner")
    void claimAndCheckPresence_RespectsOwnerVsOtherUser() {
        service.claimOrRefresh(42L, 1L, "Marta");

        PendingEditPresenceResponse sameUser = service.checkPresence(42L, 1L);
        assertFalse(sameUser.getActiveByOther());
        assertNull(sameUser.getUserNombre());

        PendingEditPresenceResponse otherUser = service.checkPresence(42L, 2L);
        assertTrue(otherUser.getActiveByOther());
        assertEquals(1L, otherUser.getUserId());
        assertEquals("Marta", otherUser.getUserNombre());
        assertNotNull(otherUser.getSince());
    }

    @Test
    @DisplayName("Concurrent editors keep independent presence until each releases and warn oldest active peer")
    void concurrentEditors_DoNotOverwriteOrClearEachOtherOnPartialRelease() {
        service.claimOrRefresh(42L, 1L, "Marta");
        currentInstant = currentInstant.plusSeconds(30);
        service.claimOrRefresh(42L, 2L, "Carlos");

        // Owner 1 sees Carlos, Owner 2 sees Marta, third user 3 sees oldest active editor Marta
        assertEquals(2L, service.checkPresence(42L, 1L).getUserId());
        assertEquals(1L, service.checkPresence(42L, 2L).getUserId());
        assertEquals(1L, service.checkPresence(42L, 3L).getUserId());

        // Carlos exits -> Marta's presence MUST remain intact for both Carlos and third users
        service.releaseIfOwnedBy(42L, 2L);
        PendingEditPresenceResponse forReturningCarlos = service.checkPresence(42L, 2L);
        assertTrue(forReturningCarlos.getActiveByOther());
        assertEquals(1L, forReturningCarlos.getUserId());
        assertEquals("Marta", forReturningCarlos.getUserNombre());
        assertFalse(service.checkPresence(42L, 1L).getActiveByOther());
    }

    @Test
    @DisplayName("Per-editor TTL expires stale editor after 5 minutes even while another editor heartbeats")
    void perEditorTtl_ExpiresSilentEditorIndependently() {
        service.claimOrRefresh(42L, 1L, "Marta");
        currentInstant = currentInstant.plus(Duration.ofMinutes(2));
        service.claimOrRefresh(42L, 2L, "Carlos");

        currentInstant = currentInstant.plus(Duration.ofMinutes(2));
        service.claimOrRefresh(42L, 2L, "Carlos"); // t = +4m: Carlos refreshes; Marta last seen at 0m

        // t = +5m01s: Marta expired (>= 5m idle), Carlos remains active
        currentInstant = currentInstant.plus(Duration.ofMinutes(1)).plusSeconds(1);
        assertFalse(service.checkPresence(42L, 2L).getActiveByOther());

        PendingEditPresenceResponse forMarta = service.checkPresence(42L, 1L);
        assertTrue(forMarta.getActiveByOther());
        assertEquals(2L, forMarta.getUserId());
    }

    @Test
    @DisplayName("releaseIfOwnedBy removes only owning user; releaseAll clears all concurrent editors")
    void releaseIfOwnedBy_OnlyRemovesOwner_AndReleaseAllClearsAll() {
        service.claimOrRefresh(42L, 1L, "Marta");

        service.releaseIfOwnedBy(42L, 2L);
        assertTrue(service.checkPresence(42L, 2L).getActiveByOther());

        service.releaseIfOwnedBy(42L, 1L);
        assertFalse(service.checkPresence(42L, 2L).getActiveByOther());

        service.claimOrRefresh(42L, 1L, "Marta");
        service.claimOrRefresh(42L, 2L, "Carlos");
        service.releaseAll(42L);
        assertFalse(service.checkPresence(42L, 1L).getActiveByOther());
        assertFalse(service.checkPresence(42L, 2L).getActiveByOther());
        assertFalse(service.checkPresence(42L, 3L).getActiveByOther());
    }

    @Test
    @DisplayName("Closing one duplicate tab for the same user leaves the remaining open tab warning other users")
    void sameUserMultipleTabs_ClosingOneTabKeepsOtherTabWarnedForOtherUsers() {
        service.claimOrRefresh(42L, 1L, "tab-a", "Marta");
        service.claimOrRefresh(42L, 1L, "tab-b", "Marta");

        // Closing Tab B removes ONLY tab-b; tab-a remains active for User B (user 2)
        service.releaseIfOwnedBy(42L, 1L, "tab-b");
        PendingEditPresenceResponse forUserB = service.checkPresence(42L, 2L);
        assertTrue(forUserB.getActiveByOther());
        assertEquals(1L, forUserB.getUserId());
        assertEquals("Marta", forUserB.getUserNombre());
        assertFalse(service.checkPresence(42L, 1L).getActiveByOther());

        // Closing Tab A finally clears presence
        service.releaseIfOwnedBy(42L, 1L, "tab-a");
        assertFalse(service.checkPresence(42L, 2L).getActiveByOther());
    }
}
