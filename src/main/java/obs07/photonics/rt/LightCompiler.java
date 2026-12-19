package obs07.photonics.rt;

import java.util.Arrays;
import java.util.HashMap;

import obs07.photonics.shader.LightDefs;

// Turns the known lights into what the lighting pass reads: the light list (ph_light_list), the mapping
// from the previous list (ph_light_list_mapping) and the binning grid (light_registry_block).
public final class LightCompiler {

    // the grid: nodes of 8 blocks over the window of the structure
    public static final int NODE = 8;
    public static final int NODES = Layout.WINDOW_BLOCKS / NODE;
    public static final int ROWS = NODES * NODES;
    // a light is 3 vec4
    public static final int FLOATS = 12;

    public static final class Result {

        public final long version;
        // window origin in blocks: the grid only holds for the structure at this origin
        public final int originX, originY, originZ;
        public final int samples;
        // lights in the list, and lights that were known before the cap
        public final int count, known;
        public final float[] list;
        // index in the previous list -> index in this one, -1 when the light is gone
        public final int[] mapping;
        public final long[] position;
        public final LightDefs.Light[] kind;
        // lights of node n: nodeLights[nodeStart[n] .. nodeStart[n + 1]), brightest first
        public final int[] nodeStart;
        public final int[] nodeLights;
        public final double cameraX, cameraY, cameraZ;
        public final int litNodes;
        // nodes that had more lights in reach than places, and lights that end sooner because of them
        public int fullNodes, shortened;
        // lights given, before rows of them were made one
        public int blocks;
        // for each row, the stretch of nodes that differs from the grid of `against` (see span), worked out
        // with the grid itself
        public int[] changedSpans;
        public Result against;
        public long nanos;

        Result(long version, int originX, int originY, int originZ, int samples, int count, int known, float[] list, int[] mapping,
            long[] position, LightDefs.Light[] kind, int[] nodeStart, int[] nodeLights, double cameraX, double cameraY,
            double cameraZ, int litNodes) {
            this.version = version;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.samples = samples;
            this.count = count;
            this.known = known;
            this.list = list;
            this.mapping = mapping;
            this.position = position;
            this.kind = kind;
            this.nodeStart = nodeStart;
            this.nodeLights = nodeLights;
            this.cameraX = cameraX;
            this.cameraY = cameraY;
            this.cameraZ = cameraZ;
            this.litNodes = litNodes;
        }

        public boolean at(int x, int y, int z) {
            return originX == x && originY == y && originZ == z;
        }

        // ints of one row of nodes (one y and z) in the buffer
        public int rowInts() {
            return NODES * (1 + samples);
        }

        public boolean rowEmpty(int row) {
            return nodeStart[row * NODES] == nodeStart[row * NODES + NODES];
        }

        // one row as the buffer holds it: for each node its count, then its lights
        public void row(int row, int[] out, int at) {
            int stride = 1 + samples;
            Arrays.fill(out, at, at + NODES * stride, 0);
            for (int x = 0; x < NODES; x++) {
                int node = row * NODES + x;
                int start = nodeStart[node], n = nodeStart[node + 1] - start;
                out[at + x * stride] = n;
                System.arraycopy(nodeLights, start, out, at + x * stride + 1, n);
            }
        }

        private boolean rowEquals(Result other, int row) {
            int first = row * NODES;
            for (int node = first; node < first + NODES; node++) {
                int a = nodeStart[node], b = other.nodeStart[node];
                int n = nodeStart[node + 1] - a;
                if (n != other.nodeStart[node + 1] - b) return false;
                for (int i = 0; i < n; i++) if (nodeLights[a + i] != other.nodeLights[b + i]) return false;
            }
            return true;
        }

        private boolean nodeEmpty(int node) {
            return nodeStart[node] == nodeStart[node + 1];
        }

        private boolean nodeEquals(Result other, int node) {
            int a = nodeStart[node], b = other.nodeStart[node];
            int n = nodeStart[node + 1] - a;
            if (n != other.nodeStart[node + 1] - b) return false;
            for (int i = 0; i < n; i++) if (nodeLights[a + i] != other.nodeLights[b + i]) return false;
            return true;
        }

        // The stretch of a row to write again over a buffer that holds onGpu (null: a zeroed buffer): its
        // first node, and its last node shifted left by 8; -1 when the row is what the buffer holds.
        public int span(Result onGpu, int row) {
            boolean same = onGpu != null && onGpu.samples == samples && onGpu.at(originX, originY, originZ);
            int first = -1, last = -1;
            for (int x = 0; x < NODES; x++) {
                int node = row * NODES + x;
                boolean differs = onGpu == null ? !nodeEmpty(node) : same ? !nodeEquals(onGpu, node) : !nodeEmpty(node) || !onGpu.nodeEmpty(node);
                if (!differs) continue;
                if (first < 0) first = x;
                last = x;
            }
            return first < 0 ? -1 : first | last << 8;
        }

        // whether the row must be written again over a buffer that holds onGpu (null: a zeroed buffer)
        public boolean rowChanged(Result onGpu, int row) {
            if (onGpu == null) return !rowEmpty(row);
            if (onGpu.samples == samples && onGpu.at(originX, originY, originZ)) return !rowEquals(onGpu, row);
            return !rowEmpty(row) || !onGpu.rowEmpty(row);
        }
    }

    private LightCompiler() {}

    public static long position(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF);
    }

    // origin: the window origin in blocks. previous: the list the buffers hold now, null when none.
    public static Result compile(LightSet.Snapshot lights, double cameraX, double cameraY, double cameraZ, int originX,
        int originY, int originZ, int maxLights, int samples, Result previous) {
        return compile(lights, cameraX, cameraY, cameraZ, originX, originY, originZ, maxLights, samples, previous,
            LightDefs.Light.THRESHOLD, 0f);
    }

    // What a light counts for when lights are ranked: its luminance, as in the reference, or with
    // colourWeight a mix of it and of its brightest channel, so that a saturated blue or red lamp is not
    // ranked far behind a white one of the same intensity.
    public static float strength(LightDefs.Light light, float colourWeight) {
        float brightest = Math.max(light.r, Math.max(light.g, light.b)) * (light.intensity / 100f);
        return light.luminance() * (1f - colourWeight) + brightest * colourWeight;
    }

    // cutoff: strength at the centre of a node under which a light is not listed there
    public static Result compile(LightSet.Snapshot lights, double cameraX, double cameraY, double cameraZ, int originX,
        int originY, int originZ, int maxLights, int samples, Result previous, float cutoff, float colourWeight) {
        return compile(lights, cameraX, cameraY, cameraZ, originX, originY, originZ, maxLights, samples, previous, cutoff,
            colourWeight, false);
    }

    public static Result compile(LightSet.Snapshot lights, double cameraX, double cameraY, double cameraZ, int originX,
        int originY, int originZ, int maxLights, int samples, Result previous, float cutoff, float colourWeight, boolean fade) {
        return compile(lights, cameraX, cameraY, cameraZ, originX, originY, originZ, maxLights, samples, previous, cutoff,
            colourWeight, fade, 0, false);
    }

    public static Result compile(LightSet.Snapshot lights, double cameraX, double cameraY, double cameraZ, int originX,
        int originY, int originZ, int maxLights, int samples, Result previous, float cutoff, float colourWeight, boolean fade,
        int rows, boolean fit) {
        return compile(lights, cameraX, cameraY, cameraZ, originX, originY, originZ, maxLights, samples, previous, cutoff,
            colourWeight, fade, rows, fit, false);
    }

    // bit of an entry of the smooth grid for the first corner of the node; the light is in the low bits
    public static final int CORNER = 16;

    private static final class Grid {

        final int[] start = new int[NODES * NODES * NODES + 1];
        int[] lights;
        int total, lit, full;
    }

    // The smooth grid. A grid where each node keeps its strongest lights cuts the light of the others at
    // the borders of the node. Here the lights are chosen at the corners of the nodes: each corner keeps
    // the strongest lights at that point, an eighth of the places of a node. A node lists the lights of its
    // eight corners, each with the corners that kept it; the pass weighs a light by those corners, from
    // corner to corner across the node. Two nodes share the corners of their common face, so a light
    // weighs the same on both sides of it: whatever the number of lights, none stops at a border.
    // Half the lights of a corner are the strongest there, the other half the nearest: strength is counted
    // without walls, so strong lights behind a wall would otherwise take every place from the lamp next door.
    private static Grid corners(int count, int samples, float[] lx, float[] ly, float[] lz, float[] luminance, float[] slope,
        float[] reach, int[] byPlace) {
        final int side = NODES + 1, layer = side * side, keep = Math.max(1, samples / 8), nearest = keep / 2, strongest = keep - nearest;
        Grid grid = new Grid();
        grid.lights = new int[Math.max(1024, count * 64)];
        int[] c0 = new int[count], c1 = new int[count];
        int[] layerStart = new int[side + 1];
        for (int s = 0; s < count; s++) {
            c0[s] = Math.max(0, (int) Math.floor((ly[s] - reach[s]) / NODE) - 1);
            c1[s] = Math.min(NODES, (int) Math.floor((ly[s] + reach[s]) / NODE) + 2);
            for (int c = c0[s]; c <= c1[s]; c++) layerStart[c + 1]++;
        }
        for (int c = 0; c < side; c++) layerStart[c + 1] += layerStart[c];
        int[] layerLights = new int[layerStart[side]];
        int[] fill = Arrays.copyOf(layerStart, side);
        for (int k = 0; k < count; k++) {
            int s = byPlace[k];
            for (int c = c0[s]; c <= c1[s]; c++) layerLights[fill[c]++] = s;
        }

        // two layers of corners at a time: under and over a layer of nodes
        float[][] best = { new float[layer * keep], new float[layer * keep] };
        int[][] bestLight = { new int[layer * keep], new int[layer * keep] };
        // per corner: how many of the strongest, then of the nearest, it holds
        int[][] held = { new int[layer], new int[layer] };
        int[][] close = { new int[layer], new int[layer] };
        boolean[] any = new boolean[2];
        boolean[] crowded = new boolean[layer];
        int[] seen = new int[count], place = new int[count];
        int[] entries = new int[8 * keep];
        // what the corners of the node count each light for: the list of a node starts with the lights that
        // matter most there
        float[] weighs = new float[8 * keep];
        int mark = 2;
        for (int c = 0; c < side; c++) {
            int over = c & 1, under = 1 - over;
            Arrays.fill(held[over], 0);
            Arrays.fill(close[over], 0);
            Arrays.fill(crowded, false);
            any[over] = layerStart[c] != layerStart[c + 1];
            float cy = c * NODE;
            for (int l = layerStart[c]; l < layerStart[c + 1]; l++) {
                int s = layerLights[l];
                int x0 = Math.max(0, (int) Math.floor((lx[s] - reach[s]) / NODE) - 1);
                int x1 = Math.min(NODES, (int) Math.floor((lx[s] + reach[s]) / NODE) + 2);
                int z0 = Math.max(0, (int) Math.floor((lz[s] - reach[s]) / NODE) - 1);
                int z1 = Math.min(NODES, (int) Math.floor((lz[s] + reach[s]) / NODE) + 2);
                float dy = cy - ly[s], lum = luminance[s], k = slope[s], within = reach[s] * reach[s];
                float gapY = Math.max(0f, Math.abs(dy) - NODE);
                for (int z = z0; z <= z1; z++) {
                    float dz = z * NODE - lz[s], gapZ = Math.max(0f, Math.abs(dz) - NODE);
                    for (int x = x0; x <= x1; x++) {
                        float dx = x * NODE - lx[s], gapX = Math.max(0f, Math.abs(dx) - NODE);
                        // a corner counts for a light that reaches one of the eight nodes around it
                        if (gapX * gapX + gapY * gapY + gapZ * gapZ >= within) continue;
                        float far = dx * dx + dy * dy + dz * dz, value = lum / (LightDefs.Light.ATTENUATION + far * k);
                        int cell = z * side + x, base = cell * keep;
                        if (!put(best[over], bestLight[over], held[over], cell, base, strongest, value, s) && !crowded[cell]) {
                            crowded[cell] = true;
                            grid.full++;
                        }
                        if (nearest > 0) put(best[over], bestLight[over], close[over], cell, base + strongest, nearest, -far, s);
                    }
                }
            }
            if (c == 0) continue;
            int y = c - 1, node = y * ROWS;
            if (!any[0] && !any[1]) {
                Arrays.fill(grid.start, node, node + ROWS, grid.total);
                continue;
            }
            for (int z = 0; z < NODES; z++) {
                for (int x = 0; x < NODES; x++) {
                    grid.start[node + z * NODES + x] = grid.total;
                    int n = 0;
                    mark += 2;
                    for (int corner = 0; corner < 8; corner++) {
                        int from = (corner >> 1 & 1) == 0 ? under : over;
                        int cell = (z + (corner >> 2 & 1)) * side + x + (corner & 1), base = cell * keep;
                        int strong = held[from][cell];
                        for (int j = strong + close[from][cell] - 1; j >= 0; j--) {
                            int at = j < strong ? base + j : base + strongest + j - strong, s = bestLight[from][at];
                            float value = j < strong ? best[from][at]
                                : luminance[s] / (LightDefs.Light.ATTENUATION - best[from][at] * slope[s]);
                            if (seen[s] == mark + 1) continue;
                            if (seen[s] != mark) {
                                // a light that does not reach this node gives nothing in it
                                if (gap(lx[s], ly[s], lz[s], x, y, z) >= reach[s] * reach[s]) {
                                    seen[s] = mark + 1;
                                    continue;
                                }
                                seen[s] = mark;
                                place[s] = n;
                                weighs[n] = 0f;
                                entries[n++] = s;
                            }
                            entries[place[s]] |= 1 << (CORNER + corner);
                            weighs[place[s]] += value;
                        }
                    }
                    if (n == 0) continue;
                    for (int i = 1; i < n; i++) {
                        int entry = entries[i], j = i;
                        float weigh = weighs[i];
                        for (; j > 0 && weighs[j - 1] < weigh; j--) {
                            entries[j] = entries[j - 1];
                            weighs[j] = weighs[j - 1];
                        }
                        entries[j] = entry;
                        weighs[j] = weigh;
                    }
                    if (grid.total + n > grid.lights.length) {
                        grid.lights = Arrays.copyOf(grid.lights, Math.max(grid.total + n, grid.lights.length * 2));
                    }
                    System.arraycopy(entries, 0, grid.lights, grid.total, n);
                    grid.total += n;
                    grid.lit++;
                }
            }
        }
        grid.start[NODES * NODES * NODES] = grid.total;
        return grid;
    }

    // bits of the block id of a record that say the light is a row of equal lights: which axis (1 x, 2 y,
    // 3 z; 0 none), how many less one, and which of them the record is placed at
    public static final int RUN_AXIS = 16, RUN_COUNT = 18, RUN_PLACE = 23, RUN_LONGEST = 32;

    private static final int[][] STEP = { { 0, 1, 0 }, { 1, 0, 0 }, { 0, 0, 1 } };
    private static final int[] AXIS = { 2, 1, 3 };

    // how many lights equal to light i follow it in a direction, up to 64
    private static int line(LightSet.Snapshot lights, LongIntMap at, int i, int[] step, int sign) {
        int n = 0;
        for (int k = 1; k <= 64; k++) {
            int j = at.get(position(lights.x[i] + sign * k * step[0], lights.y[i] + sign * k * step[1], lights.z[i] + sign * k * step[2])) - 1;
            if (j < 0 || !lights.kind[j].same(lights.kind[i])) break;
            n++;
        }
        return n;
    }

    // Equal lights in a straight row along an axis (the blocks of a neon tube) become one light as strong as
    // all of them, placed at the middle one, whose record says where the others are: the lighting pass aims
    // at each of them in turn. A light joins the longest row it is in; rows are cut in pieces of `longest`.
    // The outcome does not depend on the order of the lights.
    public static LightSet.Snapshot rows(LightSet.Snapshot lights, int longest) {
        longest = Math.min(longest, RUN_LONGEST);
        int n = lights.count;
        LongIntMap at = new LongIntMap();
        for (int i = 0; i < n; i++) if (lights.kind[i].usable()) at.put(position(lights.x[i], lights.y[i], lights.z[i]), i + 1);
        byte[] along = new byte[n];
        for (int i = 0; i < n; i++) {
            if (!lights.kind[i].usable()) continue;
            int most = 1;
            for (int d = 0; d < 3; d++) {
                int length = 1 + line(lights, at, i, STEP[d], 1) + line(lights, at, i, STEP[d], -1);
                if (length > most) {
                    most = length;
                    along[i] = (byte) (d + 1);
                }
            }
        }
        int[] x = new int[n], y = new int[n], z = new int[n], id = new int[n];
        LightDefs.Light[] kind = new LightDefs.Light[n];
        java.util.IdentityHashMap<LightDefs.Light, LightDefs.Light[]> stronger = new java.util.IdentityHashMap<>();
        int[] members = new int[RUN_LONGEST];
        int count = 0;
        for (int i = 0; i < n; i++) {
            int d = along[i] - 1;
            if (d < 0) {
                x[count] = lights.x[i];
                y[count] = lights.y[i];
                z[count] = lights.z[i];
                kind[count] = lights.kind[i];
                id[count++] = lights.blockId[i] & 0xffff;
                continue;
            }
            int[] step = STEP[d];
            int before = at.get(position(lights.x[i] - step[0], lights.y[i] - step[1], lights.z[i] - step[2])) - 1;
            // only the first light of a row makes it
            if (before >= 0 && along[before] == along[i] && lights.kind[before].same(lights.kind[i])) continue;
            int next = i;
            while (next >= 0) {
                int held = 0;
                while (next >= 0 && held < longest) {
                    members[held++] = next;
                    int j = at.get(position(lights.x[next] + step[0], lights.y[next] + step[1], lights.z[next] + step[2])) - 1;
                    next = j >= 0 && along[j] == along[i] && lights.kind[j].same(lights.kind[i]) ? j : -1;
                }
                int place = held / 2, middle = members[place];
                x[count] = lights.x[middle];
                y[count] = lights.y[middle];
                z[count] = lights.z[middle];
                if (held == 1) {
                    kind[count] = lights.kind[middle];
                    id[count++] = lights.blockId[middle] & 0xffff;
                    continue;
                }
                LightDefs.Light[] made = stronger.get(lights.kind[i]);
                if (made == null) stronger.put(lights.kind[i], made = new LightDefs.Light[RUN_LONGEST + 1]);
                if (made[held] == null) made[held] = LightDefs.scaled(lights.kind[i], held);
                kind[count] = made[held];
                id[count++] = (lights.blockId[middle] & 0xffff) | AXIS[d] << RUN_AXIS | (held - 1) << RUN_COUNT | place << RUN_PLACE;
            }
        }
        return new LightSet.Snapshot(lights.version, count, x, y, z, kind, id);
    }

    // fade: for a lighting pass that brings each light down to nothing at the distance where it gives the
    // cutoff. A light is then listed in every node that reaches inside that distance, and its record holds
    // that distance instead of the reach of the reference, so that no light ends at the border of a node.
    // rows: longest row of equal lights made one light (see rows), 0 for none; the pass must then aim along
    // the row. fit: with the fade, a light that a full node cannot list ends before that node.
    // smooth: with the fade, the grid of corners (see corners); the pass must then weigh each light.
    public static Result compile(LightSet.Snapshot lights, double cameraX, double cameraY, double cameraZ, int originX,
        int originY, int originZ, int maxLights, int samples, Result previous, float cutoff, float colourWeight, boolean fade,
        int rows, boolean fit, boolean smooth) {
        long start = System.nanoTime();
        smooth &= fade;
        fit &= fade;
        int blocks = lights.count;
        if (rows > 1) lights = rows(lights, rows);
        int known = 0;
        Integer[] order = new Integer[lights.count];
        for (int i = 0; i < lights.count; i++) if (lights.kind[i].usable()) order[known++] = i;
        int count = Math.min(known, maxLights);
        if (known > maxLights) {
            // the brightest ones seen from the camera stay
            final float[] seen = new float[lights.count];
            for (int k = 0; k < known; k++) {
                int i = order[k];
                double dx = lights.x[i] + 0.5 - cameraX, dy = lights.y[i] + 0.5 - cameraY, dz = lights.z[i] + 0.5 - cameraZ;
                LightDefs.Light light = lights.kind[i];
                seen[i] = strength(light, colourWeight)
                    / (LightDefs.Light.ATTENUATION + (float) (dx * dx + dy * dy + dz * dz) * light.falloff / light.radius);
            }
            final LightSet.Snapshot set = lights;
            Arrays.sort(order, 0, known, (a, b) -> {
                int c = Float.compare(seen[b], seen[a]);
                return c != 0 ? c : Long.compare(position(set.x[a], set.y[a], set.z[a]), position(set.x[b], set.y[b], set.z[b]));
            });
        }

        // a light keeps its index from one list to the next whenever it can
        int[] slot = new int[count];
        int[] cameFrom = new int[count];
        Arrays.fill(slot, -1);
        Arrays.fill(cameFrom, -1);
        boolean[] used = new boolean[count];
        if (previous != null && previous.count > 0) {
            HashMap<Long, Integer> before = new HashMap<>(previous.count * 2);
            for (int p = 0; p < previous.count; p++) before.put(previous.position[p], p);
            for (int k = 0; k < count; k++) {
                int i = order[k];
                Integer p = before.get(position(lights.x[i], lights.y[i], lights.z[i]));
                if (p == null || !previous.kind[p].same(lights.kind[i])) continue;
                cameFrom[k] = p;
                if (p < count && !used[p]) {
                    slot[k] = p;
                    used[p] = true;
                }
            }
        }
        int free = 0;
        for (int k = 0; k < count; k++) {
            if (slot[k] >= 0) continue;
            while (used[free]) free++;
            slot[k] = free;
            used[free] = true;
        }
        int[] mapping = new int[previous != null ? previous.count : 0];
        Arrays.fill(mapping, -1);
        for (int k = 0; k < count; k++) if (cameFrom[k] >= 0) mapping[cameFrom[k]] = slot[k];

        float[] list = new float[count * FLOATS];
        long[] position = new long[count];
        LightDefs.Light[] kind = new LightDefs.Light[count];
        // relative to the window, for the grid
        float[] lx = new float[count], ly = new float[count], lz = new float[count];
        float[] luminance = new float[count], slope = new float[count], reach = new float[count];
        for (int k = 0; k < count; k++) {
            int i = order[k], s = slot[k], at = s * FLOATS;
            LightDefs.Light light = lights.kind[i];
            float scale = light.intensity / 100f;
            list[at] = lights.x[i] + 0.5f;
            list[at + 1] = lights.y[i] + 0.5f;
            list[at + 2] = lights.z[i] + 0.5f;
            list[at + 3] = Float.intBitsToFloat(lights.blockId[i]);
            list[at + 4] = light.r * scale;
            list[at + 5] = light.g * scale;
            list[at + 6] = light.b * scale;
            list[at + 7] = scale;
            list[at + 8] = LightDefs.Light.ATTENUATION;
            list[at + 9] = 1f / light.radius;
            list[at + 10] = light.falloff;
            list[at + 11] = light.reach();
            position[s] = position(lights.x[i], lights.y[i], lights.z[i]);
            kind[s] = light;
            lx[s] = lights.x[i] - originX + 0.5f;
            ly[s] = lights.y[i] - originY + 0.5f;
            lz[s] = lights.z[i] - originZ + 0.5f;
            luminance[s] = strength(light, colourWeight);
            slope[s] = light.falloff / light.radius;
            // how far the light is listed in the grid
            reach[s] = (float) Math.sqrt(Math.max(0f, luminance[s] / cutoff - LightDefs.Light.ATTENUATION) / slope[s]);
            if (fade) list[at + 11] = reach[s];
        }

        // Lights equal for a place (as strong, or as near) are taken in the order of their position: the indices
        // follow the earlier lists, and the grid must not depend on which lights came first
        long[] places = Arrays.copyOf(position, count);
        Arrays.sort(places);
        int[] byPlace = new int[count];
        Arrays.fill(byPlace, -1);
        for (int s = 0; s < count; s++) {
            int k = Arrays.binarySearch(places, position[s]);
            while (k > 0 && places[k - 1] == position[s]) k--;
            while (byPlace[k] >= 0) k++;
            byPlace[k] = s;
        }

        // the grid, one layer of nodes at a time: each node keeps its brightest lights
        int[] nodeStart = new int[NODES * NODES * NODES + 1];
        int[] nodeLights = new int[Math.max(1024, count * 64)];
        int total = 0, litNodes = 0, fullNodes = 0, shortened = 0;
        int[] y0 = new int[count], y1 = new int[count];
        float[] best = new float[ROWS * samples];
        int[] bestLight = new int[ROWS * samples];
        int[] held = new int[ROWS];
        boolean[] full = new boolean[ROWS];
        // with the fade: squared distance from a light to the nearest node that had no place for it
        float[] crowded = new float[count];
        Arrays.fill(crowded, Float.MAX_VALUE);
        if (smooth) {
            Grid grid = corners(count, samples, lx, ly, lz, luminance, slope, reach, byPlace);
            System.arraycopy(grid.start, 0, nodeStart, 0, nodeStart.length);
            nodeLights = grid.lights;
            total = grid.total;
            litNodes = grid.lit;
            fullNodes = grid.full;
        } else for (int pass = 0; pass < 2; pass++) {
        total = 0;
        litNodes = 0;
        int[] layerStart = new int[NODES + 1];
        for (int s = 0; s < count; s++) {
            y0[s] = Math.max(0, first(ly[s], reach[s]));
            y1[s] = Math.min(NODES - 1, last(ly[s], reach[s]));
            for (int y = y0[s]; y <= y1[s]; y++) layerStart[y + 1]++;
        }
        for (int y = 0; y < NODES; y++) layerStart[y + 1] += layerStart[y];
        int[] layerLights = new int[layerStart[NODES]];
        int[] fill = Arrays.copyOf(layerStart, NODES);
        for (int k = 0; k < count; k++) {
            int s = byPlace[k];
            for (int y = y0[s]; y <= y1[s]; y++) layerLights[fill[y]++] = s;
        }

        for (int y = 0; y < NODES; y++) {
            int node = y * ROWS;
            if (layerStart[y] == layerStart[y + 1]) {
                Arrays.fill(nodeStart, node, node + ROWS, total);
                continue;
            }
            Arrays.fill(held, 0);
            Arrays.fill(full, false);
            float cy = y * NODE + NODE / 2f;
            for (int l = layerStart[y]; l < layerStart[y + 1]; l++) {
                int s = layerLights[l];
                int x0 = Math.max(0, first(lx[s], reach[s])), x1 = Math.min(NODES - 1, last(lx[s], reach[s]));
                int z0 = Math.max(0, first(lz[s], reach[s])), z1 = Math.min(NODES - 1, last(lz[s], reach[s]));
                float dy = cy - ly[s], lum = luminance[s], k = slope[s];
                float gapY = Math.max(0f, Math.abs(dy) - NODE / 2f), within = reach[s] * reach[s];
                for (int z = z0; z <= z1; z++) {
                    float dz = z * NODE + NODE / 2f - lz[s];
                    float gapZ = Math.max(0f, Math.abs(dz) - NODE / 2f);
                    for (int x = x0; x <= x1; x++) {
                        float dx = x * NODE + NODE / 2f - lx[s];
                        float value = lum / (LightDefs.Light.ATTENUATION + (dx * dx + dy * dy + dz * dz) * k);
                        float gap = 0f;
                        if (fade) {
                            // listed wherever a point of the node is within the distance of the light, and
                            // ranked by what it gives at that point: the lights of a place come before far ones
                            float gapX = Math.max(0f, Math.abs(dx) - NODE / 2f);
                            gap = gapX * gapX + gapY * gapY + gapZ * gapZ;
                            if (gap >= within) continue;
                            value = lum / (LightDefs.Light.ATTENUATION + gap * k);
                        } else if (value <= cutoff) {
                            continue;
                        }
                        int cell = z * NODES + x, base = cell * samples, n = held[cell];
                        int j;
                        if (n < samples) {
                            j = base + n;
                            held[cell] = n + 1;
                        } else if (value > best[base + samples - 1]) {
                            j = base + samples - 1;
                            full[cell] = true;
                            if (fit && pass == 0) {
                                int out = bestLight[j];
                                crowded[out] = Math.min(crowded[out], gap(lx[out], ly[out], lz[out], x, y, z));
                            }
                        } else {
                            full[cell] = true;
                            if (fit && pass == 0) crowded[s] = Math.min(crowded[s], gap);
                            continue;
                        }
                        while (j > base && best[j - 1] < value) {
                            best[j] = best[j - 1];
                            bestLight[j] = bestLight[j - 1];
                            j--;
                        }
                        best[j] = value;
                        bestLight[j] = s;
                    }
                }
            }
            for (int cell = 0; cell < ROWS; cell++) {
                nodeStart[node + cell] = total;
                int n = held[cell];
                if (n == 0) continue;
                if (total + n > nodeLights.length) nodeLights = Arrays.copyOf(nodeLights, Math.max(total + n, nodeLights.length * 2));
                System.arraycopy(bestLight, cell * samples, nodeLights, total, n);
                total += n;
                litNodes++;
                if (pass == 0 && full[cell]) fullNodes++;
            }
        }
        nodeStart[NODES * NODES * NODES] = total;
        if (!fit || pass == 1) break;
        // A node that had no place for a light would cut its light at the border of the node. The light
        // ends before that node instead: it fades to nothing at the nearest node that could not list it,
        // and the grid is made again with these distances, where every node has room.
        for (int s = 0; s < count; s++) {
            if (crowded[s] >= reach[s] * reach[s]) continue;
            reach[s] = (float) Math.sqrt(crowded[s]) * 0.999f;
            list[s * FLOATS + 11] = reach[s];
            shortened++;
        }
        if (shortened == 0) break;
        }

        Result result = new Result(lights.version, originX, originY, originZ, samples, count, known, list, mapping, position, kind,
            nodeStart, Arrays.copyOf(nodeLights, total), cameraX, cameraY, cameraZ, litNodes);
        result.changedSpans = new int[ROWS];
        for (int row = 0; row < ROWS; row++) result.changedSpans[row] = result.span(previous, row);
        result.against = previous;
        result.fullNodes = fullNodes;
        result.blocks = blocks;
        result.shortened = shortened;
        result.nanos = System.nanoTime() - start;
        return result;
    }

    // nodes whose centre can be within reach of a light at this coordinate
    // keeps the `room` largest keys of a corner in order, at keys[base..]; false when the light was left out
    // or pushed another out
    private static boolean put(float[] keys, int[] lights, int[] held, int cell, int base, int room, float key, int s) {
        int n = held[cell], j;
        boolean whole = n < room;
        if (whole) {
            j = base + n;
            held[cell] = n + 1;
        } else {
            if (key <= keys[base + room - 1]) return false;
            j = base + room - 1;
        }
        while (j > base && keys[j - 1] < key) {
            keys[j] = keys[j - 1];
            lights[j] = lights[j - 1];
            j--;
        }
        keys[j] = key;
        lights[j] = s;
        return whole;
    }

    // squared distance from a light to the box of a node
    private static float gap(float lx, float ly, float lz, int x, int y, int z) {
        float gx = Math.max(0f, Math.abs(x * NODE + NODE / 2f - lx) - NODE / 2f);
        float gy = Math.max(0f, Math.abs(y * NODE + NODE / 2f - ly) - NODE / 2f);
        float gz = Math.max(0f, Math.abs(z * NODE + NODE / 2f - lz) - NODE / 2f);
        return gx * gx + gy * gy + gz * gz;
    }

    private static int first(float at, float reach) {
        return (int) Math.floor((at - reach) / NODE) - 1;
    }

    private static int last(float at, float reach) {
        return (int) Math.floor((at + reach) / NODE) + 1;
    }
}
