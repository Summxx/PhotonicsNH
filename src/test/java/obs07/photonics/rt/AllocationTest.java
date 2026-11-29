package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

// What a section update costs in garbage once its arrays are recycled.
class AllocationTest {

    static long allocated() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean())
            .getThreadAllocatedBytes(Thread.currentThread().getId());
    }

    @Test
    void sectionUpdatesReuseTheirArrays() {
        Structure s = new Structure(256);
        s.setOrigin(0, 0, 0);
        Random random = new Random(1);
        for (int state = 1; state <= 40; state++) s.setModel(state, state, 0, TestWorld.cube(VoxelColor.pack(state, 9, 9, 127)));
        int[][] cells = new int[64][Layout.NODE_CELLS];
        for (int[] section : cells) for (int i = 0; i < section.length; i++) section[i] = random.nextInt(3) == 0 ? 1 + random.nextInt(40) : 0;
        byte[] sky = new byte[SkyLight.EDGE * SkyLight.EDGE * SkyLight.EDGE];
        final List<int[]> sent = new ArrayList<>();
        Structure.Sink sink = new Structure.Sink() {

            @Override
            public void cb(int intOffset, int[] data) {
                sent.add(data);
            }

            @Override
            public void root(int[] data) {}
        };
        long perUpdate = 0;
        for (int round = 0; round < 6; round++) {
            long before = allocated();
            for (int i = 0; i < 64; i++) {
                cells[i][random.nextInt(Layout.NODE_CELLS)] = 1 + random.nextInt(40);
                s.putSection(i & 7, (i >> 3) & 7, 0, cells[i], sky);
                if ((i & 15) == 15) {
                    s.flush(sink);
                    // uploaded: the records go back
                    for (int[] record : sent) s.recycle(record);
                    sent.clear();
                }
            }
            perUpdate = (allocated() - before) / 64;
        }
        System.out.println("section update: " + perUpdate + " bytes allocated (a record alone is 16384)");
        assertTrue(perUpdate < 2048, "bytes per section update: " + perUpdate);
    }
}
