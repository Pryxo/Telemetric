package dev.telemetric.api;

import dev.telemetric.Telemetric;
import dev.telemetric.config.ModPaths;
import dev.telemetric.game.MojangSessionAdapter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * One-time title for new users: the first time the mod joins Telos it equips the head status you rank best in
 * (lowest leaderboard position among your top 25). If you already wear one it does nothing. Once done (title set or
 * one already worn) a marker file stops it for good; with no top-25 status yet it tries again on the next start.
 */
public final class FirstTitle {

    private static final Path MARKER = ModPaths.SAVED.resolve("first-title.done");
    private static boolean triedThisStart;

    private FirstTitle() {}

    /** Called once per Telos join. Runs at most once per game start, and never again after the marker exists. */
    public static void onJoinTelos() {
        if (triedThisStart || Files.exists(MARKER)) return;
        triedThisStart = true;
        String uuid;
        try {
            uuid = MojangSessionAdapter.playerUuid();
        } catch (RuntimeException e) {
            return;
        }
        String plain = uuid.replace("-", "");
        HeadStatusApi.status(uuid).thenCompose(current -> {
            if (current.isPresent()) {
                markDone();
                return CompletableFuture.completedFuture(null);
            }
            return HeadStatusApi.myTop25().thenCompose(top -> equipBest(uuid, plain, top));
        }).whenComplete((v, e) -> {
            if (e != null) Telemetric.LOGGER.warn("[Telemetric] First title failed: {}", HeadStatusApi.rootMessage(e));
        });
    }

    private static CompletableFuture<Void> equipBest(String uuid, String plain, Map<String, String> top) {
        if (top.isEmpty()) return CompletableFuture.completedFuture(null); // nothing earned yet, try next start
        List<String> ids = new ArrayList<>(top.keySet());
        List<CompletableFuture<Integer>> pos = new ArrayList<>();
        for (String id : ids) {
            pos.add(HeadStatusApi.leaderboard(id, false).handle((rows, e) -> {
                if (e != null || rows == null) return 0;
                for (HeadStatusApi.LeaderboardEntry r : rows) {
                    if (r.uuid().replace("-", "").equalsIgnoreCase(plain)) return r.pos();
                }
                return 0;
            }));
        }
        return CompletableFuture.allOf(pos.toArray(CompletableFuture[]::new)).thenCompose(v -> {
            String best = ids.get(0); // API order if no position is found
            int bestPos = Integer.MAX_VALUE;
            for (int i = 0; i < ids.size(); i++) {
                int p = pos.get(i).join();
                if (p > 0 && p < bestPos) {
                    best = ids.get(i);
                    bestPos = p;
                }
            }
            return HeadStatusApi.setStatus(best).thenRun(() -> {
                markDone();
                HeadStatusCache.invalidate(uuid);
            });
        });
    }

    private static void markDone() {
        try {
            Files.createDirectories(MARKER.getParent());
            Files.writeString(MARKER, "");
        } catch (Exception e) {
            Telemetric.LOGGER.warn("[Telemetric] Could not write {}: {}", MARKER, e.getMessage());
        }
    }
}
