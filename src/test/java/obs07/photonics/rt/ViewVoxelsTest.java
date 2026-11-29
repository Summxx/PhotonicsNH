package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

// A small software renderer stands in for OpenGL: it projects a voxel object with the very matrices
// the mod hands to glLoadMatrix, under glOrtho(0, 1, 0, 1, 0, 1), into colour and depth images laid
// out as glReadPixels returns them. The voxels rebuilt from those images must be the visible shell.
class ViewVoxelsTest {

    static final int SIZE = 32;

    static int at(int x, int y, int z) {
        return x | (y << 4) | (z << 8);
    }

    // rgba (r | g << 8 | b << 16 | a << 24) and depth of the six views, side by side
    static void render(int[] object, int[] rgba, float[] depth) {
        Arrays.fill(depth, 1f);
        Arrays.fill(rgba, 0);
        int width = ViewVoxels.VIEWS * SIZE;
        for (int view = 0; view < ViewVoxels.VIEWS; view++) {
            float[] m = ViewVoxels.matrix(view);
            for (int index = 0; index < object.length; index++) {
                if (object[index] == 0) continue;
                int vx = index & 15, vy = (index >> 4) & 15, vz = index >> 8;
                // points inside the voxel, enough of them to cover its pixels
                for (int a = 0; a < 4; a++) for (int b = 0; b < 4; b++) for (int c = 0; c < 4; c++) {
                    float px = (vx + (a + 0.5f) / 4f) / 16f, py = (vy + (b + 0.5f) / 4f) / 16f, pz = (vz + (c + 0.5f) / 4f) / 16f;
                    float ex = m[0] * px + m[4] * py + m[8] * pz + m[12];
                    float ey = m[1] * px + m[5] * py + m[9] * pz + m[13];
                    float ez = m[2] * px + m[6] * py + m[10] * pz + m[14];
                    // glOrtho(0, 1, 0, 1, 0, 1): window x and y are the eye x and y, depth is -z
                    int i = (int) Math.floor(ex * SIZE), j = (int) Math.floor(ey * SIZE);
                    float d = -ez;
                    assertTrue(i >= 0 && i < SIZE && j >= 0 && j < SIZE && d >= 0f && d <= 1f, "the block fills the view");
                    int pixel = view * SIZE + i + j * width;
                    if (d < depth[pixel]) {
                        depth[pixel] = d;
                        rgba[pixel] = object[index];
                    }
                }
            }
        }
    }

    // voxels that are the first one met along an axis, from either end
    static boolean[] shell(int[] object) {
        boolean[] shell = new boolean[object.length];
        for (int a = 0; a < 16; a++) for (int b = 0; b < 16; b++) {
            for (int axis = 0; axis < 3; axis++) {
                for (int step = 0; step < 2; step++) {
                    for (int k = 0; k < 16; k++) {
                        int c = step == 0 ? k : 15 - k;
                        int index = axis == 0 ? at(c, a, b) : axis == 1 ? at(a, c, b) : at(a, b, c);
                        if (object[index] != 0) {
                            shell[index] = true;
                            break;
                        }
                    }
                }
            }
        }
        return shell;
    }

    static void check(int[] object) {
        int[] rgba = new int[ViewVoxels.VIEWS * SIZE * SIZE];
        float[] depth = new float[rgba.length];
        render(object, rgba, depth);
        int[] model = ViewVoxels.fill(SIZE, rgba, depth);
        assertNotNull(model);
        boolean[] shell = shell(object);
        for (int index = 0; index < object.length; index++) {
            String where = (index & 15) + "," + ((index >> 4) & 15) + "," + (index >> 8);
            assertEquals(shell[index], model[index] != 0, where);
            if (shell[index]) {
                int c = object[index];
                assertEquals(VoxelColor.pack(c & 0xff, (c >> 8) & 0xff, (c >> 16) & 0xff, 127), model[index], where);
            }
        }
    }

    @Test
    void viewsKeepTheWindingOfFaces() {
        for (int view = 0; view < ViewVoxels.VIEWS; view++) {
            float[] m = ViewVoxels.matrix(view);
            float det = m[0] * (m[5] * m[10] - m[9] * m[6]) - m[4] * (m[1] * m[10] - m[9] * m[2]) + m[8] * (m[1] * m[6] - m[5] * m[2]);
            assertEquals(1f, det, "a rotation, not a mirror: view " + view);
            assertEquals(1f, m[15]);
        }
    }

    @Test
    void chestLikeBox() {
        int[] object = new int[Layout.NODE_CELLS];
        for (int z = 1; z < 15; z++) for (int y = 0; y < 14; y++) for (int x = 1; x < 15; x++) {
            // a different colour on every voxel, so that a mirrored or rotated view cannot pass
            object[at(x, y, z)] = 0xff000000 | (16 + x * 8) | (16 + y * 8) << 8 | (16 + z * 8) << 16;
        }
        // the latch, on the +Z side only
        object[at(7, 8, 15)] = 0xff0000ff;
        object[at(8, 8, 15)] = 0xff0000ff;
        check(object);
    }

    @Test
    void asymmetricShapes() {
        int[] object = new int[Layout.NODE_CELLS];
        // an L lying in a corner and a pole elsewhere: nothing is symmetric
        for (int x = 0; x < 10; x++) object[at(x, 0, 2)] = 0xff000000 | (20 + x) | 200 << 8;
        for (int y = 0; y < 6; y++) object[at(0, y, 2)] = 0xff000000 | 90 | (30 + y) << 8 | 10 << 16;
        for (int y = 3; y < 16; y++) object[at(12, y, 13)] = 0xff000000 | 10 | 10 << 8 | (100 + y) << 16;
        check(object);

        Random random = new Random(8);
        for (int round = 0; round < 5; round++) {
            int[] cloud = new int[Layout.NODE_CELLS];
            for (int i = 0; i < 60; i++) {
                cloud[random.nextInt(Layout.NODE_CELLS)] = 0xff000000 | (1 + random.nextInt(255)) | (1 + random.nextInt(255)) << 8
                    | (1 + random.nextInt(255)) << 16;
            }
            check(cloud);
        }
    }

    @Test
    void nothingDrawn() {
        int[] rgba = new int[ViewVoxels.VIEWS * SIZE * SIZE];
        float[] depth = new float[rgba.length];
        Arrays.fill(depth, 1f);
        assertNull(ViewVoxels.fill(SIZE, rgba, depth));
        // colour without depth (a glow drawn with depth writes off) is not a surface
        Arrays.fill(rgba, 0x80ffffff);
        assertNull(ViewVoxels.fill(SIZE, rgba, depth));
        int[] a = new int[Layout.NODE_CELLS], b = new int[Layout.NODE_CELLS];
        a[5] = 7;
        b[6] = 7;
        assertTrue(ViewVoxels.hash(a) != ViewVoxels.hash(b));
        assertEquals(ViewVoxels.hash(a), ViewVoxels.hash(a.clone()));
    }
}
