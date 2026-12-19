package obs07.photonics.runtime;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import obs07.photonics.rt.DirtyCells;
import obs07.photonics.rt.Layout;
import obs07.photonics.rt.Limbo;
import obs07.photonics.rt.LightSet;
import obs07.photonics.rt.LookCache;
import obs07.photonics.rt.Pace;
import obs07.photonics.rt.ResolvedCells;
import obs07.photonics.rt.SectionHash;
import obs07.photonics.rt.SkyLight;
import obs07.photonics.rt.Structure;
import obs07.photonics.shader.LightDefs;

// Follows the chunk sections of the renderer and copies the changed ones for the compiler.
// Blocks whose model is captured in the world are resolved a few per frame; a section is sent once
// with their base states, then again when all of them are resolved. A copy that changes nothing is
// not sent, and a section that keeps being asked for is copied less and less often.
final class SectionTracker {

    // a section being copied: cells holds the state of every block, ctx the cells to resolve
    private static final class Job {

        long key;
        int[] cells;
        byte[] sky;
        int[] ctx;
        int[] ctxBase;
        int[] ctxState;
        // the state the cell had before this copy, 0 if none
        int[] ctxPrevious;
        byte[] ctxStrikes;
        int[] ctxFrozen;
        byte[] ctxFlags;
        // name of the look in the cache; set with a state of 0, the look is still to be restored
        long[] ctxLook;
        long[] ctxStable;
        long blocks;
        // light sources that do not depend on a tile entity: their cells, lights and pack ids
        int[] staticCells;
        LightDefs.Light[] staticKinds;
        int[] staticIds;
        boolean near;
        // far, its looks go to nearer blocks: its blocks use their base model
        boolean demoted;
        int next;
        // set by advance(): the blocks left wait for captures to be read back, not for time
        boolean waits;
    }

    // when a section may be copied again, and what its last copy was
    private static final class Rhythm {

        long hash;
        long lastCopy;
        long nextCopy;
        long interval;
    }

    // sections the renderer knows
    private final Set<Long> known = new HashSet<>();
    // sections to copy
    private final Set<Long> pending = new LinkedHashSet<>();
    // sections the compiler currently holds
    private final Set<Long> sent = new HashSet<>();
    private final Map<Long, Job> active = new LinkedHashMap<>();
    private final Map<Long, ResolvedCells> resolved = new HashMap<>();
    private final Map<Long, DirtyCells> dirty = new HashMap<>();
    // the light sources of the copied sections, for the lighting pass
    final LightSet lights = new LightSet();
    // blocks shown as the nearest look of the palette right now
    private final Map<Long, Integer> approxIn = new HashMap<>();
    long approxNow;

    private void approximated(long key, int count) {
        Integer old = count > 0 ? approxIn.put(key, count) : approxIn.remove(key);
        approxNow += count - (old == null ? 0 : old);
    }
    private final Map<Long, Rhythm> rhythms = new HashMap<>();
    // sections holding a base state whose model is not built yet: its way of drawing may still change
    private final Map<Integer, Set<Long>> unverified = new HashMap<>();
    private int originX = Integer.MIN_VALUE, originY, originZ;
    private boolean newFirst;
    // sections never sent are still waiting: the world is coming in
    private boolean loading;

    // a section never copied: neither sent to the structure nor found empty. Only these mean the world is still
    // coming in; an empty section the renderer announces again (its neighbour changed) is copied again like any other
    private boolean fresh(long key) {
        return !sent.contains(key) && !blank.contains(key);
    }

    boolean loading() {
        return loading;
    }
    private int turn;
    long keptWhileLoading;
    // changed blocks sent to capture: no cache section, not in the cache section, not listed before, another block
    // before, resolved before, never resolved
    final long[] changedWhy = new long[6];
    long changedLoading;
    long snapshots, unchanged, reused, blockUpdates, lightUpdates, freezes;
    // sections within this many sections of the camera get new looks first
    private static final int NEAR = 5;
    // When blocks wait for palette room, the looks whose nearest user is at least GAP farther than the nearest
    // of them (and beyond DEMOTE) are given up, a batch at a time, farthest first: a look still used near is
    // never taken. Blocks get looks back nearest first when room comes; the gap keeps a section at the edge
    // from going back and forth.
    private static final int DEMOTE = NEAR + 3, GAP = 3;
    private static final int LOOK_BATCH = 128, RETRY_BATCH = 4;
    private long[] nearestUse = new long[1024];
    private static final int CANDIDATES = 64;
    private static final long SCAN_INTERVAL = 200_000_000L, RETRY_INTERVAL = 2_000_000_000L;
    private final LookCache cache;
    // sections holding blocks that use their base model for want of palette room, or looks to compare with the world
    private final Set<Long> degradedSections = new HashSet<>();
    // far sections that gave their looks up, and how many blocks with a look of their own each section holds
    private final Set<Long> demoted = new HashSet<>();
    private final Map<Long, Integer> looksIn = new HashMap<>();
    long demotions;
    // blocks left on their base model right now, by section (the refusals of the palette are counted at each try)
    private final Map<Long, Integer> degradedIn = new HashMap<>();
    long degradedNow;

    private void degraded(long key, int count) {
        Integer old = count > 0 ? degradedIn.put(key, count) : degradedIn.remove(key);
        degradedNow += count - (old == null ? 0 : old);
    }
    private final Set<Long> recheck = new HashSet<>();
    private boolean rechecking;
    private long recheckKey;
    // time on the render thread: copies of sections (without resolving their blocks), scans of the queue, turns of
    // the palette policy; when the last drain got the tracker
    long copyNanos, timedCopies, scanNanos, turnNanos;
    volatile long drainEntered;
    // nearest sections to copy, found by the last scan of the queue
    private final long[] newKeys = new long[CANDIDATES], newDistances = new long[CANDIDATES];
    private final long[] againKeys = new long[CANDIDATES], againDistances = new long[CANDIDATES];
    private int newCount, againCount, newTaken, againTaken;
    private long lastScan, lastRetry;
    // time per frame for comparing cached looks with the world when no section waits
    long recheckNanos = 1_000_000L;
    // sections whose lights changed while they were compared: copied again once, when the comparing is done
    private final Set<Long> relit = new HashSet<>();
    // time spent over the budget, taken back from the next frames
    private long debt;
    private int turns;
    // blocks sent to be captured: never captured before, changed, and looks the cache names without their model
    long askedUnknown, askedChanged, askedUnkept;
    long cacheSections, cacheRejected, cacheLooks, rechecks, differences;

    SectionTracker(LookCache cache) {
        this.cache = cache;
    }

    static int x(long key) {
        return (int) (key >> 38);
    }

    static int y(long key) {
        return (int) (key << 52 >> 52);
    }

    static int z(long key) {
        return (int) (key << 26 >> 38);
    }

    synchronized void added(int x, int y, int z) {
        long key = Structure.key(x, y, z);
        known.add(key);
        // back untouched after a reload of the renderer: what was copied of it still holds
        if (limbo.release(key) == Limbo.UNTOUCHED && (sent.contains(key) || blank.contains(key))) {
            reattached++;
            return;
        }
        pending.add(key);
    }

    synchronized void changed(int x, int y, int z) {
        long key = Structure.key(x, y, z);
        if (!limbo.touch(key)) pending.add(key);
    }

    synchronized void lightChanged() {
        lightUpdates++;
    }

    // blocks of this area (inclusive) may look different now: what was captured there is captured again
    synchronized void blocksChanged(int x1, int y1, int z1, int x2, int y2, int z2) {
        blockUpdates++;
        boolean whole = DirtyCells.whole(x1, y1, z1, x2, y2, z2);
        for (int sx = x1 >> 4; sx <= x2 >> 4; sx++) {
            for (int sy = Math.max(0, y1 >> 4); sy <= Math.min(15, y2 >> 4); sy++) {
                for (int sz = z1 >> 4; sz <= z2 >> 4; sz++) {
                    long key = Structure.key(sx, sy, sz);
                    // a real change: the section is not made to wait like one that only had light updates
                    Rhythm rhythm = rhythms.get(key);
                    if (rhythm != null) {
                        rhythm.interval = Pace.MIN_INTERVAL;
                        rhythm.nextCopy = rhythm.lastCopy + Pace.MIN_INTERVAL;
                    }
                    limbo.touch(key);
                    if (!resolved.containsKey(key) && !active.containsKey(key) && !cache.has(key)) continue;
                    DirtyCells d = dirty.get(key);
                    if (d == null) dirty.put(key, d = new DirtyCells());
                    if (whole) d.markAll();
                    else d.mark(sx, sy, sz, x1, y1, z1, x2, y2, z2);
                    if (known.contains(key)) pending.add(key);
                }
            }
        }
    }

    synchronized void removed(int x, int y, int z, Compiler compiler) {
        long key = Structure.key(x, y, z);
        known.remove(key);
        limbo.release(key);
        drop(key, compiler);
    }

    // the section is gone: its looks stay in the cache, nothing else is kept of it
    private void drop(long key, Compiler compiler) {
        pending.remove(key);
        detach(key, false, compiler);
        forget(key);
        if (sent.remove(key) && compiler != null) compiler.remove(x(key), y(key), z(key));
    }

    // keeps what is known of the looks of a section in the cache. observed: block updates of the section
    // will still be seen.
    private void detach(long key, boolean observed, Compiler compiler) {
        Job job = active.remove(key);
        if (job != null) {
            remember(job);
            if (compiler != null) compiler.recycle(job.cells, job.sky);
        }
        ResolvedCells cells = resolved.get(key);
        if (cells != null) cache.put(key, LookCache.Section.of(cells, dirty.get(key), observed));
        else cache.release(key, dirty.get(key), observed);
    }

    private void forget(long key) {
        degraded(key, 0);
        approximated(key, 0);
        demoted.remove(key);
        looksIn.remove(key);
        active.remove(key);
        resolved.remove(key);
        dirty.remove(key);
        rhythms.remove(key);
        degradedSections.remove(key);
        recheck.remove(key);
        lights.remove(key);
        blank.remove(key);
    }

    // The renderer dropped its sections to make them again. Nothing is given up: the structure keeps what
    // it holds, the sections that come back untouched are not copied again, and the ones that do not come
    // back are dropped after a while. Returns how many sections the renderer had.
    synchronized int suspend() {
        int count = known.size();
        limbo.hold(known, pending, System.nanoTime());
        known.clear();
        pending.clear();
        reattached = limboDropped = 0;
        return count;
    }

    private final Limbo limbo = new Limbo(10_000_000_000L);
    // sections that were copied and hold nothing for the structure
    private final Set<Long> blank = new HashSet<>();
    // since the last reload of the renderer: sections that kept what they held, and sections given up
    int reattached, limboDropped;

    synchronized int inLimbo() {
        return limbo.size();
    }

    private void reset(boolean keepLooks) {
        if (keepLooks) {
            for (Long key : new java.util.ArrayList<>(active.keySet())) detach(key, true, null);
            for (Long key : new java.util.ArrayList<>(resolved.keySet())) detach(key, true, null);
        }
        // changes seen since a section went to the cache
        for (Map.Entry<Long, DirtyCells> e : dirty.entrySet()) cache.release(e.getKey(), e.getValue(), true);
        sent.clear();
        active.clear();
        resolved.clear();
        dirty.clear();
        lights.clear();
        rhythms.clear();
        unverified.clear();
        degradedSections.clear();
        degradedIn.clear();
        degradedNow = 0;
        approxIn.clear();
        approxNow = 0;
        demoted.clear();
        looksIn.clear();
        relit.clear();
        recheck.clear();
        blank.clear();
        newCount = againCount = newTaken = againTaken = 0;
    }

    // the world is going away: everything known goes to the cache as it is
    synchronized void park() {
        for (Long key : new java.util.ArrayList<>(active.keySet())) detach(key, false, null);
        for (Long key : new java.util.ArrayList<>(resolved.keySet())) detach(key, false, null);
        reset(false);
        limbo.clear();
        pending.addAll(known);
        originX = Integer.MIN_VALUE;
    }

    // copies of the loaded sections go to the cache, for the cache file
    synchronized void checkpoint() {
        for (Map.Entry<Long, ResolvedCells> e : resolved.entrySet()) {
            if (active.containsKey(e.getKey())) continue;
            cache.put(e.getKey(), LookCache.Section.of(e.getValue(), dirty.get(e.getKey()), true));
        }
    }

    // everything known is copied again, used after the structure was reset
    synchronized void requeue(boolean keepLooks) {
        reset(keepLooks);
        pending.addAll(known);
        originX = Integer.MIN_VALUE;
    }

    // the way this base state is drawn changed after sections were copied with it
    synchronized void reclassified(int base) {
        Set<Long> sections = unverified.remove(base);
        if (sections == null) return;
        for (long key : sections) {
            if (!known.contains(key)) continue;
            DirtyCells d = dirty.get(key);
            if (d == null) dirty.put(key, d = new DirtyCells());
            // only the blocks of that kind are captured again
            Job job = active.get(key);
            ResolvedCells cells = resolved.get(key);
            if (job != null) {
                for (int k = 0; k < job.ctx.length; k++) if (job.ctxBase[k] == base) d.mark(job.ctx[k]);
            } else if (cells != null) {
                for (int k = 0; k < cells.size(); k++) if (cells.base[k] == base) d.mark(cells.index[k]);
            }
            Rhythm rhythm = rhythms.get(key);
            if (rhythm != null) rhythm.nextCopy = 0;
            pending.add(key);
        }
    }

    synchronized void verified(int base) {
        unverified.remove(base);
    }

    // the light of this base state changed after sections were copied with it: their lights are listed again
    synchronized void relight(int base) {
        Set<Long> sections = unverified.get(base);
        if (sections == null) return;
        for (long key : sections) {
            if (!known.contains(key)) continue;
            Rhythm rhythm = rhythms.get(key);
            if (rhythm != null) rhythm.nextCopy = 0;
            pending.add(key);
        }
    }

    synchronized int pending() {
        return pending.size() + active.size();
    }

    synchronized int toRecheck() {
        return recheck.size();
    }

    synchronized int known() {
        return known.size();
    }

    synchronized int sent() {
        return sent.size();
    }

    private boolean inWindow(long key) {
        int x = x(key) - originX, y = y(key) - originY, z = z(key) - originZ;
        return x >= 0 && y >= 0 && z >= 0 && x < Layout.ROOT && y < Layout.ROOT && z < Layout.ROOT;
    }

    // the window moved: drop what left it, queue what entered it
    synchronized void origin(int x, int y, int z, Compiler compiler) {
        if (x == originX && y == originY && z == originZ) return;
        originX = x;
        originY = y;
        originZ = z;
        for (Iterator<Long> it = sent.iterator(); it.hasNext();) {
            long key = it.next();
            if (!inWindow(key)) {
                it.remove();
                detach(key, true, compiler);
                forget(key);
                compiler.remove(x(key), y(key), z(key));
            }
        }
        // what changes outside the window is not followed
        for (Iterator<Long> it = blank.iterator(); it.hasNext();) if (!inWindow(it.next())) it.remove();
        for (long key : known) {
            if (inWindow(key) && !sent.contains(key)) pending.add(key);
        }
    }

    // resolves and copies sections until the time budget is used. Sections never sent and sections to
    // copy again take turns, nearest to the camera first in each group, so that a base full of machines
    // asking for updates does not keep the rest of the world waiting. A frame that went over its budget
    // is paid back by the next ones.
    synchronized void drain(World world, Resolver resolver, Compiler compiler, int cameraX, int cameraY, int cameraZ,
        long budgetNanos, int maxBacklog) {
        long start = System.nanoTime();
        drainEntered = start;
        if (limbo.expired(start)) {
            // the renderer did not make them again: gone like the sections it removes
            for (long key : limbo.giveUp()) {
                drop(key, compiler);
                limboDropped++;
            }
        }
        // nothing waits: the world is in (the flag is otherwise only set again by a scan)
        if (pending.isEmpty() && active.isEmpty()) loading = false;
        if (pending.isEmpty() && active.isEmpty() && recheck.isEmpty() && degradedSections.isEmpty()) {
            debt = 0;
            return;
        }
        if (debt >= budgetNanos) {
            debt -= budgetNanos;
            return;
        }
        long deadline = start + budgetNanos - debt;
        int cx = cameraX >> 4, cy = cameraY >> 4, cz = cameraZ >> 4;
        // Comparing looks from the cache with the world is background work: it has a small time of its own
        // when no copy is ready, and one frame in eight a little of theirs when copies keep coming.
        boolean turn = (++turns & 7) == 0;
        long share = recheck.isEmpty() || !turn ? 0 : budgetNanos / 8;
        boolean idle = fill(world, resolver, compiler, cx, cy, cz, start, deadline - share, maxBacklog);
        if (!recheck.isEmpty() && (idle || turn)) {
            recheck(world, resolver, cx, cy, cz, idle ? Math.min(deadline, start + recheckNanos) : deadline);
        }
        if (start - lastRetry > RETRY_INTERVAL) {
            lastRetry = start;
            long turnStart = System.nanoTime();
            demoteFar(resolver, cx, cy, cz);
            retryDegraded(resolver, cx, cy, cz);
            turnNanos += System.nanoTime() - turnStart;
        }
        debt = Math.min(Math.max(0, debt + System.nanoTime() - start - budgetNanos), 40 * budgetNanos);
    }

    // true when nothing was left to do before the deadline
    private boolean fill(World world, Resolver resolver, Compiler compiler, int cx, int cy, int cz, long now, long deadline,
        int maxBacklog) {
        // sections whose blocks are still being resolved come first
        boolean freshWaits = false;
        for (Iterator<Job> it = active.values().iterator(); it.hasNext();) {
            Job job = it.next();
            if (!advance(world, resolver, job, deadline)) {
                if (!job.waits) return false;
                freshWaits |= fresh(job.key);
                continue;
            }
            it.remove();
            finish(world, resolver, compiler, job);
        }
        boolean noSky = world.provider.hasNoSky;
        boolean scanned = false;
        while (!pending.isEmpty() && compiler.backlog() < maxBacklog && active.size() < WAITING_JOBS) {
            if (System.nanoTime() >= deadline) return false;
            boolean exhausted = newTaken == newCount && againTaken == againCount;
            if (exhausted || (!scanned && now - lastScan > SCAN_INTERVAL)) {
                // nothing was ready a moment ago: the queue is not walked again every frame
                if (scanned || (exhausted && newCount == 0 && againCount == 0 && now - lastScan < SCAN_INTERVAL / 4)) break;
                long scanStart = System.nanoTime();
                scan(cx, cy, cz, now);
                scanNanos += System.nanoTime() - scanStart;
                scanned = true;
                if (newCount == 0 && againCount == 0) break;
            }
            if (scanned) loading = newCount > 0 || freshWaits;
            boolean haveNew = newTaken < newCount, haveAgain = againTaken < againCount;
            // while the world comes in, sections never sent get three turns in four
            boolean takeNew = haveNew && (!haveAgain || (loading ? (++turn & 3) != 0 : newFirst));
            long best = takeNew ? newKeys[newTaken++] : againKeys[againTaken++];
            // the queue may have changed since the scan; a section whose copy waits for captures is not copied anew
            if (!pending.contains(best) || fresh(best) != takeNew || active.containsKey(best)) continue;
            newFirst = !newFirst;
            pending.remove(best);
            long dx = x(best) - cx, dy = y(best) - cy, dz = z(best) - cz;
            Job job = copy(world, resolver, compiler, best, noSky, dx * dx + dy * dy + dz * dz <= NEAR * NEAR);
            if (job != null) {
                if (!advance(world, resolver, job, deadline)) {
                    active.put(best, job);
                    if (!job.waits) return false;
                    if (takeNew) loading = freshWaits = true;
                    continue;
                }
                finish(world, resolver, compiler, job);
            }
        }
        return true;
    }

    // sections that may wait at once for captures to be read back
    private static final int WAITING_JOBS = 64;

    // one pass over the queue: the nearest sections never sent, and the nearest ones to copy again
    private void scan(int cx, int cy, int cz, long now) {
        lastScan = now;
        newCount = againCount = newTaken = againTaken = 0;
        for (Iterator<Long> it = pending.iterator(); it.hasNext();) {
            long key = it.next();
            if (!inWindow(key)) {
                // picked up again by origin() when the window reaches it
                it.remove();
                continue;
            }
            long dx = x(key) - cx, dy = y(key) - cy, dz = z(key) - cz;
            long distance = dx * dx + dy * dy + dz * dz;
            if (fresh(key)) {
                newCount = insert(newKeys, newDistances, newCount, key, distance);
            } else if (againCount < CANDIDATES || distance < againDistances[againCount - 1]) {
                Rhythm rhythm = rhythms.get(key);
                if (rhythm == null || rhythm.nextCopy <= now) againCount = insert(againKeys, againDistances, againCount, key, distance);
            }
        }
    }

    // keeps the list sorted by distance, nearest first
    private static int insert(long[] keys, long[] distances, int count, long key, long distance) {
        if (count == keys.length) {
            if (distance >= distances[count - 1]) return count;
            count--;
        }
        int i = count;
        while (i > 0 && distances[i - 1] > distance) {
            keys[i] = keys[i - 1];
            distances[i] = distances[i - 1];
            i--;
        }
        keys[i] = key;
        distances[i] = distance;
        return count + 1;
    }

    // captures again blocks whose look came from the cache while their section was not followed, and
    // has the section copied again when the world shows something else
    private void recheck(World world, Resolver resolver, int cx, int cy, int cz, long deadline) {
        boolean first = true;
        // cells of the section passed over: their capture is not read back
        int from = 0;
        boolean waits = false;
        while ((first || System.nanoTime() < deadline) && !recheck.isEmpty() && !resolver.variants.full()) {
            first = false;
            if (!rechecking || !recheck.contains(recheckKey)) {
                from = 0;
                waits = false;
                long best = Long.MAX_VALUE;
                for (long key : recheck) {
                    long dx = x(key) - cx, dy = y(key) - cy, dz = z(key) - cz;
                    long distance = dx * dx + dy * dy + dz * dz;
                    if (distance < best) {
                        best = distance;
                        recheckKey = key;
                    }
                }
                rechecking = true;
            }
            long key = recheckKey;
            if (active.containsKey(key)) return;
            ResolvedCells cells = resolved.get(key);
            int k = from;
            if (cells != null) while (k < cells.size() && (cells.flags[k] & ResolvedCells.RECHECK) == 0) k++;
            if (cells == null || k == cells.size()) {
                // asked again in the next frame
                if (cells != null && waits) return;
                recheck.remove(key);
                rechecking = false;
                if (relit.remove(key) && known.contains(key)) {
                    Rhythm rhythm = rhythms.get(key);
                    if (rhythm != null) rhythm.nextCopy = 0;
                    pending.add(key);
                }
                continue;
            }
            cells.flags[k] &= ~ResolvedCells.RECHECK;
            int cell = cells.index[k], base = cells.base[k];
            int wx = (x(key) << 4) + (cell & 15), wy = (y(key) << 4) + ((cell >> 4) & 15), wz = (z(key) << 4) + (cell >> 8);
            StateRegistry.State state = resolver.states.get(base);
            boolean differs;
            if (world.getBlock(wx, wy, wz) != state.block || world.getBlockMetadata(wx, wy, wz) != state.meta) {
                differs = true;
            } else {
                if (cells.state[k] == 0) continue;
                resolver.near = true;
                resolver.demoted = false;
                resolver.previous = (cells.flags[k] & ResolvedCells.APPROX) != 0 ? 0 : Math.max(cells.state[k], 0);
                if (resolver.waiting(wx, wy, wz) || resolver.resolve(world, base, wx, wy, wz) == Resolver.WAIT) {
                    cells.flags[k] |= ResolvedCells.RECHECK;
                    from = k + 1;
                    waits = true;
                    continue;
                }
                rechecks++;
                // a look refused for want of room still has a name and a light to compare
                differs = resolver.lookKey != cells.look[k] && resolver.lookKey != LookCache.NONE;
                // the light it gives may have changed too: the section is copied again to list it
                byte light = ResolvedCells.light(resolver.lit, resolver.litLevel);
                if ((cells.flags[k] & ResolvedCells.LIGHT) != light) {
                    cells.flags[k] = (byte) ((cells.flags[k] & ~ResolvedCells.LIGHT) | light);
                    if (!differs) relit.add(key);
                }
            }
            if (!differs) continue;
            differences++;
            DirtyCells d = dirty.get(key);
            if (d == null) dirty.put(key, d = new DirtyCells());
            d.mark(x(key), y(key), z(key), wx, wy, wz, wx, wy, wz);
            Rhythm rhythm = rhythms.get(key);
            if (rhythm != null) rhythm.nextCopy = 0;
            pending.add(key);
        }
    }

    private long distance(long key, int cx, int cy, int cz) {
        long dx = x(key) - cx, dy = y(key) - cy, dz = z(key) - cz;
        return dx * dx + dy * dy + dz * dz;
    }

    private boolean[] isLook = new boolean[0];

    // blocks wait for room and the palette has none for them: the farthest sections holding looks give them
    // up (copied again with their base models; the entries nobody uses any more are freed)
    private void demoteFar(Resolver resolver, int cx, int cy, int cz) {
        if (looksIn.isEmpty() || degradedSections.isEmpty()) return;
        long nearest = Long.MAX_VALUE;
        for (long key : degradedSections) nearest = Math.min(nearest, distance(key, cx, cy, cz));
        boolean near = nearest <= NEAR * NEAR;
        // room for them: the retry gives it
        if (near ? resolver.variants.roomNear() : resolver.variants.roomAgain()) return;
        // with lending, what far blocks borrowed is given back to near ones
        double reach = Math.max(resolver.variants.lends() ? NEAR + 1 : DEMOTE, Math.sqrt(nearest) + GAP);
        long from = (long) Math.ceil(reach * reach);
        // nearest section using each look; a look of a section being copied counts as near
        int count = resolver.states.count();
        if (nearestUse.length < count) nearestUse = new long[Math.max(count, nearestUse.length * 2)];
        Arrays.fill(nearestUse, 0, count, Long.MAX_VALUE);
        for (Job job : active.values()) {
            for (int state : job.ctxState) if (state > 0 && state < count) nearestUse[state] = 0;
        }
        // only looks can be given up: base models need no distance
        if (isLook.length < count) isLook = new boolean[Math.max(count, isLook.length * 2)];
        for (int state = 1; state < count; state++) {
            StateRegistry.State look = resolver.states.get(state);
            isLook[state] = look.base != 0 && !look.retired;
        }
        for (Map.Entry<Long, Integer> e : looksIn.entrySet()) {
            ResolvedCells cells = resolved.get(e.getKey());
            if (cells == null) continue;
            long distance = distance(e.getKey(), cx, cy, cz);
            for (int k = 0; k < cells.size(); k++) {
                int state = cells.state[k];
                if (state > 0 && state < count && isLook[state] && distance < nearestUse[state]) nearestUse[state] = distance;
            }
        }
        int[] chosen = new int[LOOK_BATCH];
        long[] far = new long[LOOK_BATCH];
        int taken = 0;
        for (int state = 1; state < count; state++) {
            long distance = nearestUse[state];
            if (distance == Long.MAX_VALUE || distance < from) continue;
            StateRegistry.State look = resolver.states.get(state);
            if (look.base == 0 || look.retired) continue;
            // farthest first
            if (taken == LOOK_BATCH && distance <= far[taken - 1]) continue;
            int i = taken < LOOK_BATCH ? taken++ : taken - 1;
            while (i > 0 && far[i - 1] < distance) {
                far[i] = far[i - 1];
                chosen[i] = chosen[i - 1];
                i--;
            }
            far[i] = distance;
            chosen[i] = state;
        }
        if (taken == 0) return;
        int[] given = Arrays.copyOf(chosen, taken);
        resolver.retired(given);
        demotions += taken;
        // the sections showing them are copied again with base models, and take no new look while far
        for (int state : given) nearestUse[state] = -1;
        for (Map.Entry<Long, Integer> e : looksIn.entrySet()) {
            long key = e.getKey();
            ResolvedCells cells = resolved.get(key);
            if (cells == null || !known.contains(key)) continue;
            for (int k = 0; k < cells.size(); k++) {
                int state = cells.state[k];
                if (state > 0 && state < count && nearestUse[state] == -1) {
                    demoted.add(key);
                    Rhythm rhythm = rhythms.get(key);
                    if (rhythm != null) rhythm.nextCopy = 0;
                    pending.add(key);
                    break;
                }
            }
        }
    }

    int demotedSections() {
        return demoted.size();
    }

    // room came back in the palette: the nearest sections with blocks left on their base model are copied
    // again (far ones only while there is room for far blocks)
    private void retryDegraded(Resolver resolver, int cx, int cy, int cz) {
        if (degradedSections.isEmpty() || !resolver.variants.roomNear()) return;
        boolean roomFar = resolver.variants.roomAgain();
        long[] keys = new long[RETRY_BATCH], distances = new long[RETRY_BATCH];
        int count = 0;
        for (long key : degradedSections) {
            long distance = distance(key, cx, cy, cz);
            if (distance <= NEAR * NEAR || roomFar) count = insert(keys, distances, count, key, distance);
        }
        for (int i = 0; i < count; i++) {
            Rhythm rhythm = rhythms.get(keys[i]);
            if (rhythm != null) rhythm.nextCopy = 0;
            retry.add(keys[i]);
            pending.add(keys[i]);
        }
    }

    private final Set<Long> retry = new HashSet<>();

    // Resolves the remaining blocks of a job; false when the time ran out first, or, with job.waits, when the
    // blocks left wait for captures to be read back: they are asked again from the first of them.
    private boolean advance(World world, Resolver resolver, Job job, long deadline) {
        int sx = x(job.key) << 4, sy = y(job.key) << 4, sz = z(job.key) << 4;
        int seconds = (int) (System.nanoTime() / 1_000_000_000L);
        int waiting = -1;
        job.waits = false;
        while (job.next < job.ctx.length) {
            int k = job.next;
            int cell = job.ctx[k];
            boolean open = job.ctxState[k] == 0;
            if (open) {
                int wx = sx + (cell & 15), wy = sy + ((cell >> 4) & 15), wz = sz + (cell >> 8);
                int base = job.ctxBase[k];
                StateRegistry.State state = resolver.states.get(base);
                // the world may have changed since the copy
                if (world.getBlock(wx, wy, wz) != state.block || world.getBlockMetadata(wx, wy, wz) != state.meta) {
                    job.ctxState[k] = base;
                    job.ctxLook[k] = LookCache.NONE;
                    job.ctxFlags[k] = 0;
                    pending.add(job.key);
                } else {
                    resolver.near = job.near;
                    resolver.demoted = job.demoted;
                    resolver.previous = job.ctxPrevious[k];
                    int result = resolver.waiting(wx, wy, wz) ? Resolver.WAIT : 0;
                    // a look the cache knows needs no capture
                    if (result == 0 && job.ctxLook[k] != LookCache.NONE) {
                        long restoreStart = System.nanoTime();
                        result = resolver.restore(world, base, job.ctxLook[k], wx, wy, wz);
                        resolver.perf.count("restore", System.nanoTime() - restoreStart);
                        if (result != 0 && !resolver.degraded) cacheLooks++;
                    }
                    byte flags = (byte) (job.ctxFlags[k] & ~(ResolvedCells.DEGRADED | ResolvedCells.APPROX));
                    boolean capture = result == 0;
                    if (capture) result = resolver.resolve(world, base, wx, wy, wz);
                    if (result == Resolver.WAIT) {
                        // the blocks after it do not wait for it
                        if (waiting < 0) waiting = k;
                        job.next++;
                        if (System.nanoTime() >= deadline && job.next < job.ctx.length) {
                            job.next = waiting;
                            return false;
                        }
                        continue;
                    }
                    if (capture) {
                        if (job.ctxLook[k] != LookCache.NONE) askedUnkept++;
                        job.ctxLook[k] = resolver.lookKey;
                        flags = ResolvedCells.light(resolver.lit, resolver.litLevel);
                        // a block that gets a new look at every capture is left alone for a while
                        boolean strike = resolver.createdLook && job.ctxPrevious[k] != 0 && job.ctxPrevious[k] != result;
                        int strikes = Pace.strikes(job.ctxStrikes[k], strike);
                        job.ctxStrikes[k] = (byte) strikes;
                        int freeze = strike ? Pace.freezeSeconds(strikes) : 0;
                        if (freeze > 0) {
                            job.ctxFrozen[k] = seconds + freeze;
                            freezes++;
                        }
                    }
                    if (resolver.degraded) flags |= ResolvedCells.DEGRADED;
                    if (resolver.approximated) flags |= ResolvedCells.APPROX;
                    job.ctxFlags[k] = flags;
                    job.ctxState[k] = result;
                }
                job.cells[cell] = Math.max(job.ctxState[k], 0);
            }
            job.next++;
            if (open && System.nanoTime() >= deadline && job.next < job.ctx.length) {
                if (waiting >= 0) job.next = waiting;
                return false;
            }
        }
        if (waiting < 0) return true;
        job.next = waiting;
        job.waits = true;
        return false;
    }

    private void finish(World world, Resolver resolver, Compiler compiler, Job job) {
        remember(job);
        int degraded = 0, unchecked = 0, looks = 0, approx = 0;
        for (byte flags : job.ctxFlags) {
            if ((flags & ResolvedCells.DEGRADED) != 0) degraded++;
            if ((flags & ResolvedCells.APPROX) != 0) approx++;
            if ((flags & ResolvedCells.RECHECK) != 0) unchecked++;
        }
        for (int state : job.ctxState) if (state > 0 && resolver.states.get(state).base != 0) looks++;
        if (looks > 0) looksIn.put(job.key, looks);
        else looksIn.remove(job.key);
        listLights(world, resolver, job.key, job.staticCells, job.staticKinds, job.staticIds, job.staticCells.length, job);
        if (degraded > 0) degradedSections.add(job.key);
        else degradedSections.remove(job.key);
        degraded(job.key, degraded);
        approximated(job.key, approx);
        if (unchecked > 0) recheck.add(job.key);
        else recheck.remove(job.key);
        long now = System.nanoTime();
        long hash = SectionHash.of(job.cells, job.sky);
        Rhythm rhythm = rhythms.get(job.key);
        if (rhythm == null) rhythms.put(job.key, rhythm = new Rhythm());
        boolean changed = !sent.contains(job.key) || rhythm.hash != hash;
        rhythm.interval = Pace.nextInterval(rhythm.interval, changed);
        rhythm.lastCopy = now;
        rhythm.nextCopy = now + rhythm.interval;
        rhythm.hash = hash;
        if (!changed) {
            // the structure already holds exactly this
            unchanged++;
            compiler.recycle(job.cells, job.sky);
            return;
        }
        sent.add(job.key);
        compiler.section(x(job.key), y(job.key), z(job.key), job.cells, job.sky);
    }

    private int[] lightX = new int[64], lightY = new int[64], lightZ = new int[64], lightId = new int[64];
    private LightDefs.Light[] lightKind = new LightDefs.Light[64];

    // The light sources of a section that a ray can reach, with the light each gives at its place: the
    // ones that do not depend on a tile entity, then the lit tile entity blocks of the job (null: none).
    private void listLights(World world, Resolver resolver, long key, int[] cells, LightDefs.Light[] kinds, int[] ids, int n,
        Job job) {
        int sx = x(key) << 4, sy = y(key) << 4, sz = z(key) << 4;
        int count = 0;
        for (int i = 0; i < n; i++) count = addLight(world, count, sx, sy, sz, cells[i], kinds[i], ids[i]);
        for (int k = 0; job != null && k < job.ctx.length; k++) {
            byte flags = job.ctxFlags[k];
            StateRegistry.State state = resolver.states.get(job.ctxBase[k]);
            // a stand-in look says nothing of the light of the block
            StateRegistry.State look = job.ctxState[k] > 0 && (flags & ResolvedCells.APPROX) == 0 ? resolver.states.get(job.ctxState[k]) : state;
            // lit for the game, or a look that gives light by itself (emissive texture, material the pack has a light for)
            LightDefs.Light kind = (flags & ResolvedCells.LIT) != 0 ? resolver.instanceLight(state, look, ResolvedCells.level(flags))
                : resolver.lookLight(state, look);
            count = addLight(world, count, sx, sy, sz, job.ctx[k], kind, state.packId);
        }
        lights.put(key, count, lightX, lightY, lightZ, lightKind, lightId);
    }

    // opaque cubes close a light in, and so does more of the same liquid around a liquid
    private static boolean closes(Block neighbour, Block self, boolean liquid) {
        return neighbour.isOpaqueCube() || (liquid && neighbour.getMaterial() == self.getMaterial());
    }

    private int addLight(World world, int count, int sx, int sy, int sz, int cell, LightDefs.Light kind, int packId) {
        if (kind == null) return count;
        int x = sx + (cell & 15), y = sy + ((cell >> 4) & 15), z = sz + (cell >> 8);
        // a light closed in on all sides lights nothing
        Block self = world.getBlock(x, y, z);
        boolean liquid = self.getMaterial().isLiquid();
        if (closes(world.getBlock(x - 1, y, z), self, liquid) && closes(world.getBlock(x + 1, y, z), self, liquid)
            && closes(world.getBlock(x, y - 1, z), self, liquid)
            && closes(world.getBlock(x, y + 1, z), self, liquid)
            && closes(world.getBlock(x, y, z - 1), self, liquid)
            && closes(world.getBlock(x, y, z + 1), self, liquid)) return count;
        if (count == lightX.length) {
            int size = count * 2;
            lightX = Arrays.copyOf(lightX, size);
            lightY = Arrays.copyOf(lightY, size);
            lightZ = Arrays.copyOf(lightZ, size);
            lightId = Arrays.copyOf(lightId, size);
            lightKind = Arrays.copyOf(lightKind, size);
        }
        lightX[count] = x;
        lightY[count] = y;
        lightZ[count] = z;
        lightId[count] = packId;
        lightKind[count] = kind;
        return count + 1;
    }

    private void remember(Job job) {
        if (job.ctx.length == 0) {
            resolved.remove(job.key);
            return;
        }
        resolved.put(
            job.key,
            new ResolvedCells(job.ctx, job.ctxBase, job.ctxState, job.ctxStrikes, job.ctxFrozen, job.ctxFlags, job.ctxLook,
                job.ctxStable, job.blocks));
    }

    // copies the blocks and the sky light of a section; null when the section holds nothing
    private Job copy(World world, Resolver resolver, Compiler compiler, long key, boolean noSky, boolean near) {
        int sx = x(key), sy = y(key), sz = z(key);
        StateRegistry states = resolver.states;
        long copyStart = System.nanoTime();
        int seconds = (int) (copyStart / 1_000_000_000L);
        // what a job in progress already resolved is not lost
        Job previous = active.remove(key);
        if (previous != null) {
            remember(previous);
            compiler.recycle(previous.cells, previous.sky);
        }
        ResolvedCells before = resolved.get(key);
        if (before != null) before.rewind();
        DirtyCells changed = dirty.get(key);
        boolean retrying = retry.remove(key);
        boolean retryDegraded = retrying | (near && resolver.variants.roomNear());
        // within reach again, or its turn came with room in the palette: its blocks may have their looks again
        if (near || retrying) demoted.remove(key);
        boolean demote = demoted.contains(key);

        ExtendedBlockStorage storage = null;
        Chunk chunk = null;
        if (sy >= 0 && sy < 16) {
            chunk = world.getChunkFromChunkCoords(sx, sz);
            // the chunk is not there: the renderer removes its sections itself, nothing is read from it
            if (chunk == null || chunk.isEmpty()) return null;
            storage = chunk.getBlockStorageArray()[sy];
        }
        int[] cells = null;
        int[] ctx = scratchCells;
        int ctxCount = 0, staticLights = 0;
        int[] lit = scratchLights;
        LightDefs.Light[] litKinds = scratchKinds;
        int[] litIds = scratchIds;
        long blocks = 0xcbf29ce484222325L;
        if (storage != null && !storage.isEmpty()) {
            cells = compiler.cells();
            boolean any = false;
            int lastUnverified = 0;
            // z, y, x order: the same as the cell index, so that the resolved list stays sorted
            for (int z = 0; z < 16; z++) {
                for (int y = 0; y < 16; y++) {
                    for (int x = 0; x < 16; x++) {
                        Block block = storage.getBlockByExtId(x, y, z);
                        if (block == Blocks.air) continue;
                        int meta = storage.getExtBlockMetadata(x, y, z);
                        int base = states.id(block, meta);
                        int cell = x | (y << 4) | (z << 8);
                        if (base == 0) {
                            // left out of the structure, but it may give light all the same (lava, portals)
                            LightDefs.Light outside = resolver.outsideLight(block, meta);
                            if (outside != null) {
                                lit[staticLights] = cell;
                                litKinds[staticLights] = outside;
                                litIds[staticLights++] = resolver.outsideId;
                            }
                            continue;
                        }
                        cells[cell] = base;
                        any = true;
                        StateRegistry.State state = states.get(base);
                        blocks = (blocks ^ (state.stable + cell)) * 0x100000001b3L;
                        if (!state.modelBuilt && base != lastUnverified) {
                            lastUnverified = base;
                            Set<Long> sections = unverified.get(base);
                            if (sections == null) unverified.put(base, sections = new HashSet<>());
                            sections.add(key);
                        }
                        if (!state.infoReady) resolver.info(base);
                        if (state.light != null && !state.lightPerInstance) {
                            lit[staticLights] = cell;
                            litKinds[staticLights] = state.light;
                            litIds[staticLights++] = state.packId;
                        }
                        if (state.mode != StateRegistry.SIMPLE) ctx[ctxCount++] = cell;
                    }
                }
            }
            if (!any) {
                compiler.recycle(cells, null);
                cells = null;
            }
        }
        if (cells == null) {
            // nothing for the structure; lights of blocks that are not in it still count
            listLights(world, resolver, key, lit, litKinds, litIds, staticLights, null);
            resolved.remove(key);
            rhythms.remove(key);
            degradedSections.remove(key);
            degraded(key, 0);
            approximated(key, 0);
            demoted.remove(key);
            looksIn.remove(key);
            recheck.remove(key);
            blank.add(key);
            if (sent.remove(key)) compiler.remove(sx, sy, sz);
            return null;
        }
        blank.remove(key);
        dirty.remove(key);
        // looks from the cache only count while the section holds the very same blocks
        LookCache.Section cached = before == null ? cache.take(key) : null;
        if (cached != null) {
            if (cached.blocks == blocks) cacheSections++;
            else {
                cacheRejected++;
                cached = null;
            }
        }
        Job job = new Job();
        job.key = key;
        job.cells = cells;
        job.blocks = blocks;
        job.staticCells = Arrays.copyOf(lit, staticLights);
        job.staticKinds = Arrays.copyOf(litKinds, staticLights);
        job.staticIds = Arrays.copyOf(litIds, staticLights);
        job.near = near;
        job.demoted = demote;
        job.ctx = Arrays.copyOf(ctx, ctxCount);
        job.ctxBase = new int[ctxCount];
        job.ctxState = new int[ctxCount];
        job.ctxPrevious = new int[ctxCount];
        job.ctxFrozen = new int[ctxCount];
        job.ctxStrikes = new byte[ctxCount];
        job.ctxFlags = new byte[ctxCount];
        job.ctxLook = new long[ctxCount];
        job.ctxStable = new long[ctxCount];
        boolean unresolved = false;
        int at = 0;
        for (int k = 0; k < ctxCount; k++) {
            int cell = ctx[k], base = cells[cell];
            StateRegistry.State state = states.get(base);
            job.ctxBase[k] = base;
            job.ctxStable[k] = state.stable;
            int reusable = 0;
            if (before != null) {
                // what was resolved last time still holds unless the block or its surroundings changed
                reusable = before.reuse(cell, base, changed, seconds, retryDegraded, loading);
                // a stand-in is not a look of the block's own: it gives nothing up when replaced
                job.ctxPrevious[k] = (before.previousFlags() & ResolvedCells.APPROX) != 0 ? 0 : before.previousState();
                job.ctxStrikes[k] = before.previousStrikes();
                job.ctxFrozen[k] = before.previousFrozenUntil();
                if (reusable != 0) {
                    job.ctxFlags[k] = before.previousFlags();
                    job.ctxLook[k] = before.previousLook();
                    // kept while the world loads: the background check compares it with the world
                    if (loading && changed != null && changed.contains(cell)) {
                        job.ctxFlags[k] |= ResolvedCells.RECHECK;
                        keptWhileLoading++;
                    }
                    // the structure dropped the look: its model comes back from the cache
                    if (reusable > 0 && states.get(reusable).retired) reusable = 0;
                } else if ((changed == null || !changed.contains(cell) || (loading && before.previousLook() != LookCache.NONE))
                    && (before.previousState() == 0 || (before.previousFlags() & ResolvedCells.DEGRADED) != 0)) {
                    // still to be resolved, or waiting for room in the palette: the look may be known already; while
                    // the world loads, a block that announced itself keeps it too and is compared in the background
                    job.ctxLook[k] = before.previousLook();
                    job.ctxFlags[k] = (byte) (before.previousFlags() & ~(ResolvedCells.DEGRADED | ResolvedCells.APPROX));
                    if (changed != null && changed.contains(cell)) {
                        job.ctxFlags[k] |= ResolvedCells.RECHECK;
                        keptWhileLoading++;
                    }
                }
            } else if (cached != null) {
                while (at < cached.index.length && cached.index[at] < cell) at++;
                if (at < cached.index.length && cached.index[at] == cell && cached.stable[at] == state.stable) {
                    long look = cached.look[at];
                    if (look != LookCache.NONE) {
                        byte flags = (byte) (cached.flags[at] & (ResolvedCells.LIGHT | ResolvedCells.RECHECK));
                        // a tile entity may have changed while nobody was looking
                        if (!cached.observed && state.tile) flags |= ResolvedCells.RECHECK;
                        // blocks announce themselves while the world loads: compared in the background
                        if (changed != null && changed.contains(cell)) flags |= ResolvedCells.RECHECK;
                        job.ctxFlags[k] = flags;
                        if (look == LookCache.BASE || look == LookCache.EMPTY) {
                            reusable = look == LookCache.BASE ? base : Resolver.EMPTY;
                            cacheLooks++;
                        }
                        job.ctxLook[k] = look;
                    }
                }
            }
            job.ctxState[k] = reusable;
            if (reusable != 0) {
                // a negative state is a block that draws nothing
                cells[cell] = Math.max(reusable, 0);
                reused++;
            } else {
                unresolved = true;
                if (job.ctxLook[k] == LookCache.NONE) {
                    if (changed != null && changed.contains(cell)) {
                        askedChanged++;
                        // which path lost the look
                        int why = before == null ? (cached == null ? 0 : 1)
                            : before.previousMiss() != 0 ? 1 + before.previousMiss()
                            : before.previousState() != 0 ? 4 : 5;
                        changedWhy[why]++;
                        if (loading) changedLoading++;
                    }
                    else askedUnknown++;
                }
            }
        }
        byte[] sky = compiler.sky();
        if (!noSky) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        sky[SkyLight.index(x, y, z)] = (byte) storage.getExtSkylightValue(x, y, z);
                    }
                }
            }
            int baseY = sy << 4;
            Chunk west = world.getChunkFromChunkCoords(sx - 1, sz), east = world.getChunkFromChunkCoords(sx + 1, sz);
            Chunk north = world.getChunkFromChunkCoords(sx, sz - 1), south = world.getChunkFromChunkCoords(sx, sz + 1);
            for (int a = 0; a < 16; a++) {
                for (int b = 0; b < 16; b++) {
                    sky[SkyLight.index(a, -1, b)] = (byte) light(chunk, a, baseY - 1, b);
                    sky[SkyLight.index(a, 16, b)] = (byte) light(chunk, a, baseY + 16, b);
                    sky[SkyLight.index(-1, a, b)] = (byte) light(west, 15, baseY + a, b);
                    sky[SkyLight.index(16, a, b)] = (byte) light(east, 0, baseY + a, b);
                    sky[SkyLight.index(a, b, -1)] = (byte) light(north, a, baseY + b, 15);
                    sky[SkyLight.index(a, b, 16)] = (byte) light(south, a, baseY + b, 0);
                }
            }
        }
        job.sky = sky;
        snapshots++;
        long copied = System.nanoTime() - copyStart;
        resolver.perf.step("section copy", null, copied);
        copyNanos += copied;
        timedCopies++;
        // a section seen for the first time is shown at once with what is known, and refined after
        if (unresolved && sent.add(key)) {
            int[] early = compiler.cells();
            System.arraycopy(cells, 0, early, 0, cells.length);
            byte[] earlySky = compiler.sky();
            System.arraycopy(sky, 0, earlySky, 0, sky.length);
            compiler.section(sx, sy, sz, early, earlySky);
        }
        return job;
    }

    private final int[] scratchCells = new int[Layout.NODE_CELLS];
    private final int[] scratchLights = new int[Layout.NODE_CELLS];
    private final LightDefs.Light[] scratchKinds = new LightDefs.Light[Layout.NODE_CELLS];
    private final int[] scratchIds = new int[Layout.NODE_CELLS];

    private static int light(Chunk chunk, int x, int y, int z) {
        if (y < 0) return 0;
        if (y > 255 || chunk == null) return 15;
        return chunk.getSavedLightValue(EnumSkyBlock.Sky, x, y, z);
    }
}
