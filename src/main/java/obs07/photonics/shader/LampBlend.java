package obs07.photonics.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Photonics gives a soft shadow to the three strongest lamps of a place and one ray, once, to every other:
// along a row of lamps (a neon tube) all those shadows fall on the same line and the light ends at a hard
// edge. Here every lamp of the place is aimed at its disk in turn, a few per pixel and per frame; each
// round of the list gives one estimate of the whole, and the estimates are averaged. All shadows end in a
// penumbra, for the number of rays the three strongest lamps took.
// What the two targets of the pass hold, so that the sum the pack makes of them is the average alone:
// direct = minus the share gathered by the round under way, and the place in the list;
// direct_soft = the average plus that share, and the number of rounds done / 128 (never above 1, so the pack
// divides by 1). A history that starts gets the first 16 lamps of its place: most of the sum is there from the first
// frame (one point of its disk each, so the first frame already has a penumbra, in grain). The random
// restart of histories is taken out, every lamp is traced again each round.
// Only lamps that can light the pixel take one of the rays of a frame: the ones behind its surface, or of no
// weight there, are passed over, so a round is as short as the lamps that count. The points of the disk of a
// lamp follow a fixed sequence indexed by the rounds the pixel has done (kept turning between 33 and 64).
// The second rewrite brings each lamp down to nothing at the distance kept in its record, where the light
// grid stops listing it. The third keeps the history of a pixel through the moves of the camera (steady).
// carry: a pixel that moved on the screen takes its average from the four pixels around the place it had,
// each counting for the rounds it holds, and the round under way, which cannot be averaged (each pixel is
// somewhere else in its list), from the nearest of them that reads the same list.
// cache: the average of a surface is also kept by place in the world, in cells of a table every pixel of the
// cell feeds when it ends a round; a pixel that starts takes what the four cells around it hold in place of
// its first frame, and goes on from there, with as many rounds as the cells were fed (8 at most).
// share: a pixel in its first rounds also leans on four pixels around the place it had, each for its rounds:
// what has settled next to it reaches it at once, and pixels that start together even each other out.
public final class LampBlend {

    private static final Pattern PROCESS = Pattern.compile(
        "void\\s+ph_process_direct\\s*\\(\\s*inout\\s+Frag\\s+frag\\s*,\\s*int\\s+light_offset\\s*,\\s*int\\s+light_count\\s*,"
            + "\\s*int\\s+soft_light_count\\s*\\)\\s*\\{");
    private static final Pattern RESTART = Pattern.compile(
        "(if\\s*\\(\\s*frag\\s*==\\s*NULL4)\\s*\\|\\|\\s*rand_next_float\\s*\\(\\s*\\)\\s*>\\s*0\\.995f\\s*\\)");
    private static final Pattern SAMPLE = Pattern.compile("vec3\\s+ph_sample_direct_lighting\\s*\\(");
    private static final Pattern ATTENUATION = Pattern.compile("light\\.color\\s*=\\s*\\w+\\s*\\(\\s*light\\s*,\\s*to_light\\s*,[^;]*\\)\\s*;");

    // lamps a history that starts aims at, the first of the list of its place (the ones that matter most with
    // the smooth grid, the strongest otherwise); the first whole round then takes the place of that start
    public static final int FIRST = 16;
    // entries of the list a pixel may pass over in a frame without tracing them (lamps behind it, of no weight)
    public static final int SCAN = 24;

    private LampBlend() {}

    // rays: lamps aimed at per pixel and per frame, 0 leaves the pass as it is; rounds: rounds of the list
    // of a place the average holds
    public static String apply(String source, int rays, int rounds) {
        return apply(source, rays, rounds, false);
    }

    // rows: the block id of a record may say the light is a row of equal lights (LightCompiler.rows); each
    // turn then aims at one of them, so the row lights as the line it is
    public static String apply(String source, int rays, int rounds, boolean rows) {
        return apply(source, rays, rounds, rows, 0);
    }

    // places: 0, or the places of a node of the light grid to show the grid instead of the light (red: a
    // node with no place left, green: nodes in a checker, blue: how full the node is)
    public static String apply(String source, int rays, int rounds, boolean rows, int places) {
        return apply(source, rays, rounds, rows, places, false);
    }

    // smooth: the entries of the light grid carry the corners of the node that kept the light
    // (LightCompiler.corners); a light then weighs what those corners give at the pixel, from corner to
    // corner across the node, so that no light stops at the border of a node
    public static String apply(String source, int rays, int rounds, boolean rows, int places, boolean smooth) {
        return apply(source, rays, rounds, rows, places, smooth, false, 0f, 0f);
    }

    private static final Pattern HISTORY = Pattern.compile("Frag\\s+frag\\s*=\\s*ph_get_mixed\\s*\\(\\s*center\\s*\\)\\s*;");
    // rounds a pixel is given at most with what the cache holds: its next rounds count for an eighth and less
    public static final int KEPT = 8;
    // rounds from which a pixel no longer leans on its neighbours
    public static final int SHARED = 8;

    // carry: see above; share: how much a pixel in its first rounds takes from the pixels around the place it
    // had, 0 to 1 (only with carry); cell: size in blocks of a cell of the lamp cache near the camera, 0 for no cache
    public static String apply(String source, int rays, int rounds, boolean rows, int places, boolean smooth, boolean carry,
        float share, float cell) {
        return apply(source, rays, rounds, rows, places, smooth, carry, share, cell, 0, 0f);
    }

    // a cell of the bake shows its light once fed this many whole rounds (lamp.bake.rounds)
    public static final int BAKE_FAR = 24, BAKE_END = 96;

    // bakeRounds: rounds that settle a cell of the table of lamp light kept by place (BakeStore), 0 for none;
    // bakeCell: size in blocks of its cells within BAKE_FAR blocks of the camera (four times that up to BAKE_END).
    // The bake takes the place of the lamp cache.
    public static String apply(String source, int rays, int rounds, boolean rows, int places, boolean smooth, boolean carry,
        float share, float cell, int bakeRounds, float bakeCell) {
        boolean bake = bakeRounds > 0 && bakeCell > 0f;
        if (bake) cell = 0f;
        if (source == null || rays <= 0) return source;
        Matcher process = PROCESS.matcher(source);
        Matcher restart = RESTART.matcher(source);
        if (!process.find() || !restart.find()) return source;
        carry &= HISTORY.matcher(source).find();
        boolean cache = cell > 0f;
        String history = !carry ? "" : "Frag ph_get(vec2 uv);\n"
            + "\n"
            + "Frag ph_history(vec2 center) {\n"
            + "    ivec2 base = ivec2(floor(center));\n"
            + "    vec2 f = center - vec2(base);\n"
            + "    vec3 mean = vec3(0.0f);\n"
            + "    vec4 turn = vec4(0.0f);\n"
            + "    float total = 0.0f, rounds = 0.0f, seen = 0.0f, best = 0.0f;\n"
            + "    for (int i = 0; i < 4; i++) {\n"
            + "        ivec2 q = base + ivec2(i & 1, i >> 1);\n"
            + "        Frag s = ph_get(vec2(q));\n"
            + "        if (s == NULL4 || s.direct_soft.w > 0.75f) continue;\n"
            + "        float w = 0.0001f + ((i & 1) != 0 ? f.x : 1.0f - f.x) * ((i >> 1) != 0 ? f.y : 1.0f - f.y);\n"
            + "        float n = clamp(s.direct_soft.w * 128.0f, 1.0f, 16.0f);\n"
            + "        mean += w * n * (s.direct_soft.xyz + s.direct.xyz);\n"
            + "        total += w * n;\n"
            + "        rounds += w * s.direct_soft.w;\n"
            + "        seen += w;\n"
            + "        if (w > best && floor((texelFetch(prev_radiosity_position, q, 0).xyz - world_offset) / 8.0f) == floor(rt_pos / 8.0f)) {\n"
            + "            best = w;\n"
            + "            turn = s.direct;\n"
            + "        }\n"
            + "    }\n"
            + "    if (seen <= 0.0f) return NULL4;\n"
            + "    mean /= total;\n"
            + (share <= 0f ? "" : "    float held = rounds / seen * 128.0f;\n"
                + "    if (held < " + SHARED + ".0f) {\n"
                + "        float lean = " + String.format(java.util.Locale.ROOT, "%.3f", Math.min(1f, share)) + "f * min(1.0f, (" + SHARED
                + ".0f - held) / " + (SHARED - 1) + ".0f * 2.0f);\n"
                + "        float mine = max(held, 1.0f);\n"
                + "        vec3 sum = mine * mean;\n"
                + "        float weight = mine;\n"
                + "        int reach = 2 + (frameCounter & 1);\n"
                + "        bool cross = (frameCounter & 2) == 0;\n"
                + "        ivec2 at = ivec2(floor(center + 0.5f));\n"
                + "        ivec2 size = textureSize(prev_radiosity_direct_soft, 0);\n"
                + "        for (int i = 0; i < 4; i++) {\n"
                + "            ivec2 q = at + (cross ? ivec2(i == 0 ? reach : i == 1 ? -reach : 0, i == 2 ? reach : i == 3 ? -reach : 0)\n"
                + "                : ivec2((i & 1) == 0 ? reach : -reach, i < 2 ? reach : -reach));\n"
                + "            if (q.x < 0 || q.y < 0 || q.x >= size.x || q.y >= size.y) continue;\n"
                + "            vec4 soft = texelFetch(prev_radiosity_direct_soft, q, 0);\n"
                + "            if (soft.w < 0.004f || soft.w > 0.75f) continue;\n"
                + "            vec3 d = texelFetch(prev_radiosity_position, q, 0).xyz - world_pos;\n"
                + "            if (abs(dot(d, block_normal)) > 0.05f || dot(d, d) > 1.0f) continue;\n"
                + "            if (dot(texelFetch(prev_radiosity_normal, q, 0).xyz, block_normal) < 0.9f) continue;\n"
                + "            float n = lean * clamp(soft.w * 128.0f, 1.0f, 16.0f);\n"
                + "            sum += n * (soft.xyz + texelFetch(prev_radiosity_direct, q, 0).xyz);\n"
                + "            weight += n;\n"
                + "        }\n"
                + "        mean = sum / weight;\n"
                + "    }\n")
            + "    return Frag(turn, vec4(mean - turn.xyz, rounds / seen));\n"
            + "}\n"
            + "\n";
        String unpack = "vec3(unpackHalf2x16(kept.g), unpackHalf2x16(kept.b).x)";
        String kept = !cache ? "" : "layout(rgba32ui) uniform uimage2D ph_lamp_cache;\n"
            + "\n"
            + "uint ph_cell(ivec3 cell, int tag, out ivec2 slot) {\n"
            + "    uint h = uint(cell.x) * 0x8da6b343u ^ uint(cell.y) * 0xd8163841u ^ uint(cell.z) * 0xcb1ab31fu ^ uint(tag) * 0x9e3779b9u;\n"
            + "    h ^= h >> 16u;\n"
            + "    h *= 0x7feb352du;\n"
            + "    h ^= h >> 15u;\n"
            + "    h *= 0x846ca68bu;\n"
            + "    h ^= h >> 16u;\n"
            + "    slot = ivec2(int(h & 1023u), int((h >> 10u) & 1023u));\n"
            + "    uint k = uint(cell.x) * 0x9e3779b1u + uint(cell.y) * 0x85ebca77u + uint(cell.z) * 0xc2b2ae3du + uint(tag) * 0x27d4eb2fu;\n"
            + "    k ^= k >> 15u;\n"
            + "    k *= 0x2c1b3c6du;\n"
            + "    k ^= k >> 12u;\n"
            + "    return k | 1u;\n"
            + "}\n"
            + "\n"
            + "vec3 ph_cell_place(int count, out int u, out int v, out int tag) {\n"
            + "    vec3 n = abs(block_normal);\n"
            + "    int axis = n.x > n.y && n.x > n.z ? 0 : n.y > n.z ? 1 : 2;\n"
            + "    u = (axis + 1) % 3;\n"
            + "    v = (axis + 2) % 3;\n"
            + "    float ph_far = length(world_pos - world_camera_position);\n"
            + "    int level = ph_far < 16.0f ? 0 : ph_far < 32.0f ? 1 : ph_far < 64.0f ? 2 : 3;\n"
            + "    tag = (axis * 2 + (block_normal[axis] > 0.0f ? 1 : 0)) | (level << 3) | (count << 5);\n"
            + "    return (world_pos + block_normal * 0.03f) / (" + String.format(java.util.Locale.ROOT, "%.4f", cell) + "f * float(1 << level));\n"
            + "}\n"
            + "\n"
            + "bool ph_recall(int count, out vec3 light, out float fed) {\n"
            + "    int u, v, tag;\n"
            + "    vec3 p = ph_cell_place(count, u, v, tag);\n"
            + "    ivec3 base = ivec3(floor(p));\n"
            + "    vec2 f = vec2(p[u], p[v]) - 0.5f;\n"
            + "    base[u] = int(floor(f.x));\n"
            + "    base[v] = int(floor(f.y));\n"
            + "    f -= floor(f);\n"
            + "    vec3 sum = vec3(0.0f);\n"
            + "    float total = 0.0f;\n"
            + "    fed = 0.0f;\n"
            + "    for (int i = 0; i < 4; i++) {\n"
            + "        ivec3 cell = base;\n"
            + "        cell[u] += i & 1;\n"
            + "        cell[v] += i >> 1;\n"
            + "        ivec2 slot;\n"
            + "        uint key = ph_cell(cell, tag, slot);\n"
            + "        uvec4 kept = imageLoad(ph_lamp_cache, slot);\n"
            + "        if (kept.r != key) continue;\n"
            + "        float w = ((i & 1) != 0 ? f.x : 1.0f - f.x) * ((i >> 1) != 0 ? f.y : 1.0f - f.y);\n"
            + "        sum += w * " + unpack + ";\n"
            + "        fed += w * float(kept.a);\n"
            + "        total += w;\n"
            + "    }\n"
            + "    if (total < 0.3f) return false;\n"
            + "    light = sum / total;\n"
            + "    fed /= total;\n"
            + "    return true;\n"
            + "}\n"
            + "\n"
            + "void ph_remember(int count, vec3 light) {\n"
            + "    int u, v, tag;\n"
            + "    ivec3 cell = ivec3(floor(ph_cell_place(count, u, v, tag)));\n"
            + "    ivec2 slot;\n"
            + "    uint key = ph_cell(cell, tag, slot);\n"
            + "    uvec4 kept = imageLoad(ph_lamp_cache, slot);\n"
            + "    float n = 1.0f;\n"
            + "    if (kept.r == key) {\n"
            + "        n = min(float(kept.a) + 1.0f, 16.0f);\n"
            + "        light = mix(" + unpack + ", light, 1.0f / n);\n"
            + "    }\n"
            + "    imageStore(ph_lamp_cache, slot, uvec4(key, packHalf2x16(light.rg), packHalf2x16(vec2(light.b, 0.0f)), uint(n)));\n"
            + "}\n"
            + "\n";
        String cellSize = String.format(java.util.Locale.ROOT, "%.4f", bakeCell) + "f";
        String baked = !bake ? "" : "layout(std430) buffer ph_bake_block { uint ph_bake[]; };\n"
            + "layout(std430) readonly buffer ph_bake_epoch_block { uint ph_bake_epoch[]; };\n"
            + "\n"
            + "// the cell of the surface at this pixel, in cells; u and v span the face; tag: face and level\n"
            + "vec3 ph_bake_place(out int u, out int v, out int tag, out float size) {\n"
            + "    vec3 n = abs(block_normal);\n"
            + "    int axis = n.x > n.y && n.x > n.z ? 0 : n.y > n.z ? 1 : 2;\n"
            + "    u = (axis + 1) % 3;\n"
            + "    v = (axis + 2) % 3;\n"
            + "    float far = length(world_pos - world_camera_position);\n"
            + "    int level = far < " + BAKE_FAR + ".0f ? 0 : 1;\n"
            + "    size = " + cellSize + " * (level == 0 ? 1.0f : 4.0f);\n"
            + "    tag = (axis * 2 + (block_normal[axis] > 0.0f ? 1 : 0)) | (level << 3);\n"
            + "    return (world_pos + block_normal * 0.03f) / size;\n"
            + "}\n"
            + "\n"
            + "uvec3 ph_bake_key(ivec3 c, int tag) {\n"
            + "    return uvec3(uint(c.x), uint(c.z), (uint(c.y) & 0xffffu) | (uint(tag) << 16u) | 0x80000000u);\n"
            + "}\n"
            + "\n"
            + "// where the cell of key k is in the table (index of its first int), -1 when it is not; make: take a free place\n"
            + "int ph_bake_find(uvec3 k, bool make) {\n"
            + "    uint n = uint(ph_bake.length()) / 12u;\n"
            + "    uint h = k.x * 0x8da6b343u ^ k.y * 0xcb1ab31fu ^ k.z * 0xd8163841u;\n"
            + "    h ^= h >> 16u;\n"
            + "    h *= 0x7feb352du;\n"
            + "    h ^= h >> 15u;\n"
            + "    h *= 0x846ca68bu;\n"
            + "    h ^= h >> 16u;\n"
            + "    for (uint i = 0u; i < 8u; i++) {\n"
            + "        uint e = ((h + i) & (n - 1u)) * 12u;\n"
            + "        uint z = ph_bake[e + 2u];\n"
            + "        if (z == 0u) {\n"
            + "            if (!make) return -1;\n"
            + "            z = atomicCompSwap(ph_bake[e + 2u], 0u, k.z);\n"
            + "            if (z == 0u) {\n"
            + "                ph_bake[e] = k.x;\n"
            + "                ph_bake[e + 1u] = k.y;\n"
            + "                return int(e);\n"
            + "            }\n"
            + "        }\n"
            + "        if (z == k.z && ph_bake[e] == k.x && ph_bake[e + 1u] == k.y) return int(e);\n"
            + "    }\n"
            + "    return -1;\n"
            + "}\n"
            + "\n"
            + "// epoch of the node of the light grid a cell is in, 0 when no cell may be read there\n"
            + "uint ph_bake_epoch_of(ivec3 c, float size) {\n"
            + "    ivec3 node = ivec3(floor(((vec3(c) + 0.5f) * size - world_offset) / 8.0f));\n"
            + "    if (!(all(greaterThanEqual(node, ivec3(0))) && all(lessThan(node, ivec3(64))))) return 0u;\n"
            + "    return ph_bake_epoch[(node.y * 64 + node.z) * 64 + node.x];\n"
            + "}\n"
            + "\n"
            + "// a cell: 0 nothing to show, 1 settled, 2 shows what it kept while it is fed again\n"
            + "int ph_bake_state(int e, uint n, out vec3 light) {\n"
            + "    uint s = ph_bake[e + 3];\n"
            + "    bool now = (s & 0x7fffu) == (n & 0x7fffu), kept = (s & 0x8000u) != 0u;\n"
            + "    bool full = ph_bake[e + 9] >= " + bakeRounds + "u;\n"
            + "    vec3 sum = vec3(ph_bake[e + 6], ph_bake[e + 7], ph_bake[e + 8]) / (1024.0f * " + bakeRounds + ".0f);\n"
            + "    vec3 old = vec3(unpackHalf2x16(ph_bake[e + 4]), unpackHalf2x16(ph_bake[e + 5]).x);\n"
            + "    if (now && full) {\n"
            + "        light = sum;\n"
            + "        return 1;\n"
            + "    }\n"
            + "    if (!now && (n & 0x8000u) != 0u) return 0;\n"
            + "    if (!now && full) {\n"
            + "        light = sum;\n"
            + "        return 2;\n"
            + "    }\n"
            + "    if (!kept) return 0;\n"
            + "    light = old;\n"
            + "    return 2;\n"
            + "}\n"
            + "\n"
            + "// the light of the cells around the pixel: 0 none to show, 1 shown and settled, 2 shown while still fed\n"
            + "int ph_bake_recall(out vec3 light) {\n"
            + "    light = vec3(0.0f);\n"
            + "    if (length(world_pos - world_camera_position) > " + BAKE_END + ".0f) return 0;\n"
            + "    int u, v, tag;\n"
            + "    float size;\n"
            + "    vec3 p = ph_bake_place(u, v, tag, size);\n"
            + "    ivec3 own = ivec3(floor(p));\n"
            + "    ivec3 base = own;\n"
            + "    vec2 f = vec2(p[u], p[v]) - 0.5f;\n"
            + "    base[u] = int(floor(f.x));\n"
            + "    base[v] = int(floor(f.y));\n"
            + "    f -= floor(f);\n"
            + "    vec3 sum = vec3(0.0f);\n"
            + "    float total = 0.0f;\n"
            + "    bool fed = false, mine = false;\n"
            + "    for (int i = 0; i < 4; i++) {\n"
            + "        ivec3 c = base;\n"
            + "        c[u] += i & 1;\n"
            + "        c[v] += i >> 1;\n"
            + "        uint n = ph_bake_epoch_of(c, size);\n"
            + "        if (n == 0u) continue;\n"
            + "        int e = ph_bake_find(ph_bake_key(c, tag), false);\n"
            + "        if (e < 0) continue;\n"
            + "        vec3 cell;\n"
            + "        int state = ph_bake_state(e, n, cell);\n"
            + "        if (state == 0) continue;\n"
            + "        fed = fed || state == 2;\n"
            + "        float w = 0.0001f + ((i & 1) != 0 ? f.x : 1.0f - f.x) * ((i >> 1) != 0 ? f.y : 1.0f - f.y);\n"
            + "        sum += w * cell;\n"
            + "        total += w;\n"
            + "        mine = mine || c == own;\n"
            + "    }\n"
            + "    if (!mine) return 0;\n"
            + "    light = sum / total;\n"
            + "    return fed ? 2 : 1;\n"
            + "}\n"
            + "\n"
            + "// a whole round of the lamps of the pixel goes to its cell, until the cell has enough of them; a cell of\n"
            + "// a node that changed first keeps what it had, then gathers again\n"
            + "void ph_bake_feed(vec3 round) {\n"
            + "    if (length(world_pos - world_camera_position) > " + BAKE_END + ".0f) return;\n"
            + "    int u, v, tag;\n"
            + "    float size;\n"
            + "    ivec3 c = ivec3(floor(ph_bake_place(u, v, tag, size)));\n"
            + "    uint n = ph_bake_epoch_of(c, size);\n"
            + "    if (n == 0u) return;\n"
            + "    int e = ph_bake_find(ph_bake_key(c, tag), true);\n"
            + "    if (e < 0) return;\n"
            + "    uint s = ph_bake[e + 3], epoch = n & 0x7fffu;\n"
            + "    if ((s & 0x7fffu) != epoch) {\n"
            + "        vec3 old;\n"
            + "        bool keep = (n & 0x8000u) == 0u && ph_bake_state(e, n, old) != 0;\n"
            + "        if (atomicCompSwap(ph_bake[e + 3], s, epoch | (keep ? 0x8000u : 0u)) != s) return;\n"
            + "        if (keep) {\n"
            + "            ph_bake[e + 4] = packHalf2x16(old.rg);\n"
            + "            ph_bake[e + 5] = packHalf2x16(vec2(old.b, 0.0f));\n"
            + "        }\n"
            + "        atomicExchange(ph_bake[e + 6], 0u);\n"
            + "        atomicExchange(ph_bake[e + 7], 0u);\n"
            + "        atomicExchange(ph_bake[e + 8], 0u);\n"
            + "        atomicExchange(ph_bake[e + 9], 0u);\n"
            + "        return;\n"
            + "    }\n"
            + "    if (ph_bake[e + 9] >= " + bakeRounds + "u) return;\n"
            + "    if (atomicAdd(ph_bake[e + 9], 1u) >= " + bakeRounds + "u) return;\n"
            + "    uvec3 add = uvec3(clamp(round, vec3(0.0f), vec3(64.0f)) * 1024.0f + 0.5f);\n"
            + "    atomicAdd(ph_bake[e + 6], add.r);\n"
            + "    atomicAdd(ph_bake[e + 7], add.g);\n"
            + "    atomicAdd(ph_bake[e + 8], add.b);\n"
            + "}\n"
            + "\n";
        int end = closing(source, process.end() - 1);
        if (end < 0) return source;
        int most = Math.max(1, Math.min(rounds, 32));
        int perFrame = Math.max(1, Math.min(rays, 16));
        String row = !rows ? "" : "    int ph_row = code >> 16;\n"
            + "    if ((ph_row & 3) != 0) {\n"
            + "        float w = fract(float((h * 0x9e3779b9u) >> 16u) / 65536.0f + float(turn) * 0.6180340f);\n"
            + "        centre[(ph_row & 3) - 1] += floor(w * float(((ph_row >> 2) & 31) + 1)) - float((ph_row >> 7) & 31);\n"
            + "    }\n";
        String owned = !smooth ? "" : "float ph_owned(int corners, vec3 f) {\n"
            + "    float w = 0.0f;\n"
            + "    for (int i = 0; i < 8; i++) {\n"
            + "        if (((corners >> i) & 1) == 0) continue;\n"
            + "        w += ((i & 1) != 0 ? f.x : 1.0f - f.x) * ((i & 2) != 0 ? f.y : 1.0f - f.y) * ((i & 4) != 0 ? f.z : 1.0f - f.z);\n"
            + "    }\n"
            + "    return w;\n"
            + "}\n"
            + "\n";
        String weigh = !smooth ? "" : "            float ph_w = ph_owned(ph_lamp >> 16, ph_in);\n"
            + "            ph_lamp &= 0xffff;\n"
            + "            if (ph_w <= 0.0f) continue;\n";
        String weight = smooth ? "ph_w * " : "";
        // a lamp wholly behind the surface takes no ray and no turn; a row reaches half its length further
        String behind = "            if (dot(light.position - ray.origin, block_normal) < "
            + (rows ? "-0.5f - ((light.blockId >> 16 & 3) != 0 ? 0.5f * float(((light.blockId >> 18) & 31) + 1) : 0.0f)" : "-0.5f")
            + ") continue;\n";
        String body = owned + history + kept + baked + "void ph_aim(inout vec3 position, int code, int lamp, int turn) {\n"
            + "    uint h = uint(gl_FragCoord.x) * 1973u + uint(gl_FragCoord.y) * 9277u + uint(lamp) * 26699u;\n"
            + "    h = (h ^ 61u) ^ (h >> 16u);\n"
            + "    h *= 9u;\n"
            + "    h ^= h >> 4u;\n"
            + "    h *= 0x27d4eb2du;\n"
            + "    h ^= h >> 15u;\n"
            + "    float u = fract(float(h & 0xffffu) / 65536.0f + float(turn) * 0.7548777f);\n"
            + "    float v = fract(float(h >> 16u) / 65536.0f + float(turn) * 0.5698403f);\n"
            + "    vec3 centre = floor(position) + 0.5f;\n"
            + row
            + "    vec3 dir = centre - ray.origin;\n"
            + "    vec3 tangent = normalize(cross(dir, normalize(vec3(0.0f, 1.0f, 1.0f))));\n"
            + "    vec3 bitangent = normalize(cross(tangent, dir));\n"
            + "    float radius = ph_light_jitter_radius * sqrt(u);\n"
            + "    float angle = v * 6.2831853f;\n"
            + "    position = centre + radius * (cos(angle) * tangent + sin(angle) * bitangent);\n"
            + "}\n"
            + "\n"
            + "void ph_process_direct(inout Frag frag, int light_offset, int light_count, int soft_light_count) {\n"
            + "    if (light_count <= 0) {\n"
            + "        frag.direct = vec4(0.0f);\n"
            + "        frag.direct_soft = vec4(0.0f, 0.0f, 0.0f, 1.0f);\n"
            + "        return;\n"
            + "    }\n"
            + "    light_count = min(light_count, 128);\n"
            + (bake ? "    vec3 ph_baked;\n"
                + "    int ph_bake_mode = ph_bake_recall(ph_baked);\n"
                + "    if (ph_bake_mode == 1) {\n"
                + "        frag.direct = vec4(0.0f);\n"
                + "        frag.direct_soft = vec4(ph_baked, 0.5f);\n"
                + "        return;\n"
                + "    }\n" : "")
            + "    float ph_share = 1.0f / float(light_count);\n"
            + "    vec3 ph_part = -frag.direct.xyz * float(light_count);\n"
            + "    vec3 ph_mean = frag.direct_soft.xyz + frag.direct.xyz;\n"
            + "    int ph_place = int(frag.direct.w);\n"
            + "    int ph_rounds = int(frag.direct_soft.w * 128.0f + 0.5f);\n"
            + "    ray.origin = rt_pos + block_normal * ray_normal_scale;\n"
            + (smooth ? "    vec3 ph_in = fract(rt_pos / 8.0f);\n" : "")
            + "    if (frag.direct_soft.w < 0.004f || frag.direct_soft.w > 0.75f) {\n"
            + "        ph_mean = vec3(0.0f);\n"
            + "        ph_rounds = 1;\n"
            + "        int ph_first = min(light_count, " + (FIRST + SCAN) + ");\n"
            + (cache ? "        vec3 ph_kept;\n"
                + "        float ph_fed;\n"
                + "        if (ph_recall(light_count, ph_kept, ph_fed)) {\n"
                + "            ph_mean = ph_kept;\n"
                + "            ph_rounds = 1 + int(min(ph_fed, " + (KEPT - 1) + ".0f));\n"
                + "            ph_first = 0;\n"
                + "        }\n" : "")
            + "        for (int i = 0, ph_rays = 0; i < ph_first && ph_rays < " + FIRST + "; i++) {\n"
            + "            int ph_lamp = light_registry_array[light_offset + 1 + i];\n"
            + weigh
            + "            Light light = load_light(ph_lamp);\n"
            + behind
            + "            ph_aim(light.position, light.blockId, ph_lamp, frameCounter & 1023);\n"
            + "            ph_mean += " + weight + "ph_sample_direct_lighting(rt_pos, block_normal, normal, light);\n"
            + "            ph_rays++;\n"
            + "        }\n"
            + "        ph_part = vec3(0.0f);\n"
            + "        ph_place = 0;\n"
            + "    } else {\n"
            + "        if (ph_place >= light_count) {\n"
            + "            ph_part = vec3(0.0f);\n"
            + "            ph_place = 0;\n"
            + "        }\n"
            + "        for (int i = 0, ph_rays = 0; i < " + (perFrame + SCAN) + " && ph_rays < " + perFrame + " && ph_place < light_count; i++) {\n"
            + "            int ph_lamp = light_registry_array[light_offset + 1 + ph_place];\n"
            + "            ph_place++;\n"
            + weigh
            + "            Light light = load_light(ph_lamp);\n"
            + behind
            + "            ph_aim(light.position, light.blockId, ph_lamp, ph_rounds);\n"
            + "            ph_part += " + weight + "ph_sample_direct_lighting(rt_pos, block_normal, normal, light);\n"
            + "            ph_rays++;\n"
            + "        }\n"
            + "        if (ph_place >= light_count) {\n"
            + "            ph_rounds = ph_rounds >= 64 ? 33 : ph_rounds + 1;\n"
            + "            ph_mean = max(mix(ph_mean, ph_part, 1.0f / float(min(ph_rounds - 1, " + most + "))), vec3(0.0f));\n"
            + (cache ? "            ph_remember(light_count, ph_mean);\n" : "")
            + (bake ? "            ph_bake_feed(ph_part);\n" : "")
            + "            ph_part = vec3(0.0f);\n"
            + "            ph_place = 0;\n"
            + "        }\n"
            + "    }\n"
            + (bake ? "    // what the cells hold is shown while they are fed\n"
                + "    if (ph_bake_mode == 2) ph_mean = ph_baked;\n" : "")
            + "    frag.direct = vec4(-ph_part * ph_share, float(ph_place));\n"
            + "    frag.direct_soft = vec4(ph_mean + ph_part * ph_share, float(ph_rounds) / 128.0f);\n"
            + (places <= 0 ? "" : "    ivec3 ph_node = ivec3(floor(rt_pos / 8.0f));\n"
                + "    frag.direct = vec4(0.0f, 0.0f, 0.0f, float(ph_place));\n"
                + "    frag.direct_soft.xyz = vec3(light_count >= " + places + " ? 0.6f : 0.0f,"
                + " 0.1f + 0.2f * float((ph_node.x + ph_node.y + ph_node.z) & 1), 0.5f * float(light_count) / " + places + ".0f);\n")
            + "}";
        String out = source.substring(0, process.start()) + body + source.substring(end + 1);
        if (carry) out = HISTORY.matcher(out).replaceFirst("Frag frag = ph_history(center);");
        restart = RESTART.matcher(out);
        return restart.find() ? restart.replaceFirst(Matcher.quoteReplacement(restart.group(1) + ")")) : source;
    }

    public static boolean carries(String source) {
        return source != null && HISTORY.matcher(source).find();
    }

    public static boolean applies(String source) {
        return source != null && PROCESS.matcher(source).find() && RESTART.matcher(source).find();
    }

    // each lamp fades to nothing at the distance of its record (the fourth float of its third vector)
    public static String fade(String source, boolean on) {
        if (source == null || !on) return source;
        Matcher sample = SAMPLE.matcher(source);
        if (!sample.find()) return source;
        Matcher attenuation = ATTENUATION.matcher(source);
        if (!attenuation.find(sample.end())) return source;
        String added = " if (light.index >= 0) {"
            + " float ph_k = light.falloff * light.attenuation.y;"
            + " float ph_near = 1.0f / (dot(to_light, to_light) * ph_k + light.attenuation.x);"
            + " float ph_end = 1.0f / (light.block_radius * light.block_radius * ph_k + light.attenuation.x);"
            + " light.color *= max(0.0f, ph_near - ph_end) / (ph_near * max(1.0f - ph_end * light.attenuation.x, 0.000001f)); }";
        return source.substring(0, attenuation.end()) + added + source.substring(attenuation.end());
    }

    private static final Pattern STORED_NORMAL = Pattern.compile("normal_frag_out\\s*=\\s*vec4\\s*\\(\\s*normal\\s*,");
    private static final Pattern SAME_NORMAL = Pattern.compile("dot\\s*\\(\\s*n\\s*,\\s*normal\\s*\\)\\s*<\\s*0\\.99f");
    private static final Pattern SAME_PLACE = Pattern.compile("dot\\s*\\(\\s*d\\s*,\\s*d\\s*\\)\\s*>=\\s*0\\.1f");

    // Photonics keeps the history of a pixel when the place it had a frame ago is within 0.32 block and has
    // the same texture normal within 8 degrees. Far away or at a shallow angle a pixel is wider than that, and
    // a normal map changes the normal from one texel to the next: such pixels start again every frame the
    // camera moves, with the grain and the cost of a first frame. Here the surface decides: its own normal
    // (the one the pass stores), a place on the same plane, within a pixel and a half. pixels: how many
    // screen pixels one pixel of the pass covers.
    public static String steady(String source, boolean on, int pixels) {
        if (source == null || !on || !steadies(source)) return source;
        String out = STORED_NORMAL.matcher(source).replaceFirst("normal_frag_out = vec4(block_normal,");
        out = SAME_NORMAL.matcher(out).replaceFirst("dot(n, block_normal) < 0.9f");
        String place = "abs(dot(d, block_normal)) > 0.06f + 0.5f * ph_pixel() || dot(d, d) >= (0.32f + 1.5f * ph_pixel()) * (0.32f + 1.5f * ph_pixel())";
        out = SAME_PLACE.matcher(out).replaceFirst(Matcher.quoteReplacement(place));
        // the width of a pixel on the surface, in blocks
        String width = "float ph_pixel() {\n"
            + "    vec3 ph_view = world_pos - world_camera_position;\n"
            + "    float ph_far = length(ph_view);\n"
            + "    return ph_far * " + Math.max(1, pixels) + ".0f * 2.0f * gbufferProjectionInverse[1][1] / viewHeight"
            + " / max(abs(dot(block_normal, ph_view)) / max(ph_far, 0.001f), 0.05f);\n"
            + "}\n\n";
        Matcher get = GET.matcher(out);
        if (!get.find()) return source;
        return out.substring(0, get.start()) + width + out.substring(get.start());
    }

    private static final Pattern GET = Pattern.compile("Frag\\s+ph_get\\s*\\(\\s*vec2\\s+uv\\s*\\)");

    public static boolean steadies(String source) {
        return source != null && STORED_NORMAL.matcher(source).find() && SAME_NORMAL.matcher(source).find()
            && SAME_PLACE.matcher(source).find() && GET.matcher(source).find();
    }

    public static boolean fades(String source) {
        if (source == null) return false;
        Matcher sample = SAMPLE.matcher(source);
        return sample.find() && ATTENUATION.matcher(source).find(sample.end());
    }

    // index of the brace that closes the one at open, -1 when the source ends first
    private static int closing(String source, int open) {
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }
}
