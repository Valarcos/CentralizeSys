package com.centralizesys.service;

import com.centralizesys.model.sales.PendingEditPresenceResponse;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Soft advisory presence tracker for pending sales currently open for editing.
 * Tracks per-user entries inside an in-memory Caffeine cache (5-minute TTL per editor)
 * instead of DB columns to avoid zombie checkout locks, Flyway V12 schema collisions,
 * and single-slot overwrites when multiple users ignore the warning concurrently.
 */
@Service
public class PendingEditPresenceService {

    private static final long TTL_MINUTES = 5L;
    private static final long MAX_ENTRIES = 1_000L;
    private static final int MAX_TAB_ID_LENGTH = 64;
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Argentina/Buenos_Aires");
    private static final String DEFAULT_USER_NAME = "Usuario";
    private static final String DEFAULT_TAB_ID = "default";

    public record EditorKey(Long userId, String tabId) {}

    public record PresenceEntry(Long userId, String tabId, String userNombre, LocalDateTime since, LocalDateTime lastSeenAt) {}

    private final Clock clock;
    private final Cache<Long, Map<EditorKey, PresenceEntry>> activeEditors = Caffeine.newBuilder()
            .expireAfterWrite(TTL_MINUTES, TimeUnit.MINUTES)
            .maximumSize(MAX_ENTRIES)
            .build();

    @Autowired
    public PendingEditPresenceService() {
        this(Clock.system(BUSINESS_ZONE));
    }

    PendingEditPresenceService(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public PendingEditPresenceResponse checkPresence(Long ventaId, Long currentUserId) {
        if (ventaId == null) {
            return new PendingEditPresenceResponse(Boolean.FALSE, null, null, null);
        }
        Map<EditorKey, PresenceEntry> editors = activeEditors.getIfPresent(ventaId);
        if (editors == null || editors.isEmpty()) {
            return new PendingEditPresenceResponse(Boolean.FALSE, null, null, null);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        return editors.values().stream()
                .filter(entry -> isActive(entry, now))
                .filter(entry -> !Objects.equals(entry.userId(), currentUserId))
                .min(Comparator.comparing(PresenceEntry::since)
                        .thenComparing(PresenceEntry::userId)
                        .thenComparing(PresenceEntry::tabId))
                .map(entry -> new PendingEditPresenceResponse(
                        Boolean.TRUE, entry.userId(), entry.userNombre(), entry.since()))
                .orElseGet(() -> new PendingEditPresenceResponse(Boolean.FALSE, null, null, null));
    }

    public void claimOrRefresh(Long ventaId, Long userId, String userNombre) {
        claimOrRefresh(ventaId, userId, DEFAULT_TAB_ID, userNombre);
    }

    public void claimOrRefresh(Long ventaId, Long userId, String tabId, String userNombre) {
        if (ventaId == null || userId == null) return;
        String safeName = (userNombre != null && !userNombre.isBlank()) ? userNombre : DEFAULT_USER_NAME;
        String safeTabId = sanitizeTabId(tabId);
        EditorKey editorKey = new EditorKey(userId, safeTabId);
        LocalDateTime now = LocalDateTime.now(clock);
        activeEditors.asMap().compute(ventaId, (key, existing) -> {
            Map<EditorKey, PresenceEntry> updated = pruneExpired(existing, now);
            PresenceEntry current = updated.get(editorKey);
            LocalDateTime since = current != null ? current.since() : now;
            updated.put(editorKey, new PresenceEntry(userId, safeTabId, safeName, since, now));
            return Map.copyOf(updated);
        });
    }

    public void releaseIfOwnedBy(Long ventaId, Long userId) {
        if (ventaId == null || userId == null) return;
        LocalDateTime now = LocalDateTime.now(clock);
        activeEditors.asMap().computeIfPresent(ventaId, (key, existing) -> {
            Map<EditorKey, PresenceEntry> updated = pruneExpired(existing, now);
            updated.entrySet().removeIf(entry -> Objects.equals(entry.getKey().userId(), userId));
            return updated.isEmpty() ? null : Map.copyOf(updated);
        });
    }

    public void releaseIfOwnedBy(Long ventaId, Long userId, String tabId) {
        if (ventaId == null || userId == null) return;
        EditorKey editorKey = new EditorKey(userId, sanitizeTabId(tabId));
        LocalDateTime now = LocalDateTime.now(clock);
        activeEditors.asMap().computeIfPresent(ventaId, (key, existing) -> {
            Map<EditorKey, PresenceEntry> updated = pruneExpired(existing, now);
            updated.remove(editorKey);
            return updated.isEmpty() ? null : Map.copyOf(updated);
        });
    }

    public void releaseAll(Long ventaId) {
        if (ventaId == null) return;
        activeEditors.invalidate(ventaId);
    }

    private static String sanitizeTabId(String tabId) {
        if (tabId == null || tabId.isBlank()) {
            return DEFAULT_TAB_ID;
        }
        String trimmed = tabId.trim();
        return trimmed.length() > MAX_TAB_ID_LENGTH ? trimmed.substring(0, MAX_TAB_ID_LENGTH) : trimmed;
    }

    private static boolean isActive(PresenceEntry entry, LocalDateTime now) {
        return entry.lastSeenAt().plusMinutes(TTL_MINUTES).isAfter(now);
    }

    private static Map<EditorKey, PresenceEntry> pruneExpired(Map<EditorKey, PresenceEntry> existing, LocalDateTime now) {
        Map<EditorKey, PresenceEntry> active = new HashMap<>();
        if (existing == null) return active;
        for (Map.Entry<EditorKey, PresenceEntry> item : existing.entrySet()) {
            if (isActive(item.getValue(), now)) {
                active.put(item.getKey(), item.getValue());
            }
        }
        return active;
    }
}
