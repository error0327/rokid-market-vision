package dev.marketvision.glassesprobe;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/** A card can keep receiving results after its camera track has left the frame. */
final class ProductCards {
    static final int DEFAULT_SECONDS = 20;
    static final List<Integer> DURATION_SECONDS = List.of(5, 10, 15, 20, 30, 45, 60);

    record Slot(int position, PackageTracks.Track track, long shownAt, long expiresAt,
                UUID eventId, long wallTime) {}

    private final Slot[] slots = new Slot[2];

    void show(PackageTracks.Track track, long now, long duration) {
        expire(now);
        if (!track.claimPresentation()) return;
        for (var item : slots) {
            if (item != null && sameProduct(item.track(), track)) return;
        }
        int position = slots[0] == null ? 0 : slots[1] == null ? 1
            : slots[0].shownAt() <= slots[1].shownAt() ? 0 : 1;
        slots[position] = new Slot(position, track, now, now + duration, UUID.randomUUID(), System.currentTimeMillis());
    }

    void resolve(LensMarket.SceneCard reply) {
        for (var item : slots) {
            if (item != null && item.track().id() == reply.id()) item.track().resolve(reply);
        }
        if (slots[0] != null && slots[1] != null && sameProduct(slots[0].track(), slots[1].track())) {
            slots[slots[0].shownAt() <= slots[1].shownAt() ? 1 : 0] = null;
        }
    }

    List<Slot> visible() {
        return Arrays.stream(slots).filter(Objects::nonNull).collect(Collectors.toList());
    }

    boolean expire(long now) {
        boolean changed = false;
        for (int index = 0; index < slots.length; index++) {
            if (slots[index] == null || slots[index].expiresAt() > now) continue;
            slots[index] = null;
            changed = true;
        }
        return changed;
    }

    void clear() { Arrays.fill(slots, null); }

    private static boolean sameProduct(PackageTracks.Track first, PackageTracks.Track second) {
        if (first.code() != null && second.code() != null) return PackageTracks.sameCode(first.code(), second.code());
        String title = first.researchTitle();
        return first.code() == null && second.code() == null && !title.isEmpty()
            && title.equalsIgnoreCase(second.researchTitle());
    }
}
