package obs07.photonics.runtime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import obs07.photonics.core.Boot;
import obs07.photonics.rt.Structure;

// Background thread that owns the structure. The render thread feeds it jobs and uploads its batches;
// a new batch is only compiled once the previous one has reached the GPU.
final class Compiler implements Runnable {

    static final class Batch implements Structure.Sink {

        int generation;
        final List<int[]> records = new ArrayList<>();
        final List<Integer> offsets = new ArrayList<>();
        int[] root;
        int originX, originY, originZ;
        final int[] min = new int[3];
        final int[] max = new int[3];
        int sections, palette, sectionSlots;
        long paletteOverflows, paletteFallbacks, droppedSections;
        int[] retired;
        long compileNanos;

        @Override
        public void cb(int intOffset, int[] data) {
            offsets.add(intOffset);
            records.add(data);
        }

        @Override
        public void root(int[] data) {
            root = data;
        }
    }

    private static final int SECTION = 0, REMOVE = 1, MODEL = 2;
    // a batch is uploaded whole in one frame; the render thread asks for larger ones while the structure fills
    static final int SECTIONS_PER_BATCH = 24;
    private volatile int batchSections = SECTIONS_PER_BATCH;

    void batchSections(int sections) {
        batchSections = sections;
    }

    private static final class Job {

        int type, x, y, z, state, blockId, emission, base;
        int[] ints;
        byte[] sky;
    }

    private final int maxSections;
    private volatile int paletteSlots = obs07.photonics.rt.Layout.PALETTE_SLOTS;
    private final Object lock = new Object();
    private final ArrayDeque<Job> jobs = new ArrayDeque<>();
    private int generation;
    private int originX, originY, originZ;
    private boolean originChanged;
    private boolean awaitingUpload;
    private Batch ready;
    private int sectionJobs;

    private Structure structure;
    private int structureGeneration = -1;
    // arrays that went through the structure and can carry the next copies
    private final java.util.concurrent.ConcurrentLinkedQueue<int[]> spareCells = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final java.util.concurrent.ConcurrentLinkedQueue<byte[]> spareSky = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final java.util.concurrent.atomic.AtomicInteger spares = new java.util.concurrent.atomic.AtomicInteger();
    private Batch uploaded;

    // takes effect with the next reset
    void paletteSlots(int slots) {
        paletteSlots = slots;
    }

    Compiler(int maxSections) {
        this.maxSections = maxSections;
        Thread thread = new Thread(this, "Photonics compiler");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        thread.start();
    }

    // drops everything: later jobs build a new structure
    void reset() {
        synchronized (lock) {
            generation++;
            jobs.clear();
            sectionJobs = 0;
            ready = null;
            awaitingUpload = false;
            originChanged = true;
            lock.notifyAll();
        }
    }

    int generation() {
        synchronized (lock) {
            return generation;
        }
    }

    int backlog() {
        synchronized (lock) {
            return sectionJobs;
        }
    }

    private void submit(Job job) {
        synchronized (lock) {
            jobs.add(job);
            if (job.type == SECTION) sectionJobs++;
            lock.notifyAll();
        }
    }

    // what the structure is fed also goes to the graphics card when it traces the lamp shadows, and to the
    // table of lamp light kept by place, which must know when what blocks the rays changed
    Rays rays;
    BakeStore bake;

    void section(int x, int y, int z, int[] states, byte[] sky) {
        if (rays != null) rays.section(x, y, z, states);
        if (bake != null && bake.created()) bake.section(x, y, z, states);
        Job job = new Job();
        job.type = SECTION;
        job.x = x;
        job.y = y;
        job.z = z;
        job.ints = states;
        job.sky = sky;
        submit(job);
    }

    void remove(int x, int y, int z) {
        if (rays != null) rays.section(x, y, z, null);
        if (bake != null && bake.created()) bake.section(x, y, z, null);
        Job job = new Job();
        job.type = REMOVE;
        job.x = x;
        job.y = y;
        job.z = z;
        submit(job);
    }

    void model(int state, int blockId, int emission, int[] voxels) {
        variant(state, 0, blockId, emission, voxels);
    }

    // a model captured in the world: a look of the base state, which replaces it when the palette is short
    void variant(int state, int base, int blockId, int emission, int[] voxels) {
        if (rays != null) rays.model(state, voxels);
        if (bake != null && bake.created()) bake.model(state, voxels);
        Job job = new Job();
        job.type = MODEL;
        job.state = state;
        job.base = base;
        job.blockId = blockId;
        job.emission = emission;
        job.ints = voxels;
        submit(job);
    }

    void origin(int x, int y, int z) {
        synchronized (lock) {
            if (x == originX && y == originY && z == originZ) return;
            originX = x;
            originY = y;
            originZ = z;
            originChanged = true;
            lock.notifyAll();
        }
    }

    // a batch ready for upload, null when there is none; call uploaded() once it is on the GPU
    Batch poll() {
        synchronized (lock) {
            Batch batch = ready;
            ready = null;
            if (batch != null && batch.generation != generation) {
                awaitingUpload = false;
                lock.notifyAll();
                return null;
            }
            return batch;
        }
    }

    void uploaded(Batch batch) {
        synchronized (lock) {
            uploaded = batch;
            awaitingUpload = false;
            lock.notifyAll();
        }
    }

    // arrays of a copy that was not sent
    void recycle(int[] cells, byte[] sky) {
        if (spares.get() >= 256) return;
        if (cells != null) {
            spares.incrementAndGet();
            spareCells.add(cells);
        }
        if (sky != null) spareSky.add(sky);
    }

    // a zeroed array for the states of a section
    int[] cells() {
        int[] cells = spareCells.poll();
        if (cells == null) return new int[obs07.photonics.rt.Layout.NODE_CELLS];
        spares.decrementAndGet();
        java.util.Arrays.fill(cells, 0);
        return cells;
    }

    // a zeroed array for the sky light of a section and its surroundings
    byte[] sky() {
        byte[] sky = spareSky.poll();
        if (sky == null) return new byte[obs07.photonics.rt.SkyLight.EDGE * obs07.photonics.rt.SkyLight.EDGE * obs07.photonics.rt.SkyLight.EDGE];
        java.util.Arrays.fill(sky, (byte) 0);
        return sky;
    }

    @Override
    public void run() {
        List<Job> taken = new ArrayList<>();
        while (true) {
            int gen, ox, oy, oz;
            taken.clear();
            synchronized (lock) {
                while (awaitingUpload || (jobs.isEmpty() && !originChanged)) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                gen = generation;
                ox = originX;
                oy = originY;
                oz = originZ;
                originChanged = false;
                int sections = 0, most = batchSections;
                while (!jobs.isEmpty() && sections < most) {
                    Job job = jobs.poll();
                    if (job.type == SECTION) {
                        sections++;
                        sectionJobs--;
                    }
                    taken.add(job);
                }
            }
            try {
                Batch batch = compile(taken, gen, ox, oy, oz);
                synchronized (lock) {
                    if (batch != null && gen == generation) {
                        ready = batch;
                        awaitingUpload = true;
                    }
                }
            } catch (Throwable t) {
                Boot.LOG.error("Photonics compiler failed, the structure is rebuilt", t);
                structureGeneration = -1;
            }
        }
    }

    private Batch compile(List<Job> taken, int gen, int ox, int oy, int oz) {
        long start = System.nanoTime();
        if (structureGeneration != gen) {
            structure = new Structure(maxSections, paletteSlots);
            structureGeneration = gen;
        }
        Batch done;
        synchronized (lock) {
            done = uploaded;
            uploaded = null;
        }
        // section records of the batch that is on the GPU now can be written again
        if (done != null && done.generation == gen) for (int[] record : done.records) structure.recycle(record);
        for (Job job : taken) {
            switch (job.type) {
                case SECTION:
                    structure.putSection(job.x, job.y, job.z, job.ints, job.sky);
                    if (spares.get() < 256) {
                        spares.incrementAndGet();
                        spareCells.add(job.ints);
                        spareSky.add(job.sky);
                    }
                    break;
                case REMOVE:
                    structure.removeSection(job.x, job.y, job.z);
                    break;
                default:
                    if (job.base != 0) structure.setVariant(job.state, job.base);
                    structure.setModel(job.state, job.blockId, job.emission, job.ints);
                    break;
            }
        }
        structure.setOrigin(ox, oy, oz);
        Batch batch = new Batch();
        if (!structure.flush(batch)) return null;
        batch.generation = gen;
        batch.originX = ox;
        batch.originY = oy;
        batch.originZ = oz;
        System.arraycopy(structure.minVoxel(), 0, batch.min, 0, 3);
        System.arraycopy(structure.maxVoxel(), 0, batch.max, 0, 3);
        batch.sections = structure.sectionCount();
        batch.palette = structure.paletteCount();
        batch.sectionSlots = structure.highestSectionSlot();
        batch.paletteOverflows = structure.paletteOverflows();
        batch.paletteFallbacks = structure.paletteFallbacks();
        batch.retired = structure.takeRetired();
        batch.compileNanos = System.nanoTime() - start;
        batch.droppedSections = structure.droppedSections();
        return batch;
    }
}
