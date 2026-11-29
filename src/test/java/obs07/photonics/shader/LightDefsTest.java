package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LightDefsTest {

    static final String PACK = "{\n" + "  \"defines\": {\n"
        + "    \"colors\": { \"warm\": \"#ff8040\" },\n"
        + "    \"intensities\": { \"strong\": 60 },\n"
        + "    \"radii\": { \"default\": 1 },\n"
        + "    \"falloffs\": { \"default\": 1 }\n"
        + "  },\n"
        + "  \"lights\": {\n"
        + "    \"lantern\": { \"intensity\": 40, \"radius\": 6.5, \"falloff\": 0.6, \"color\": \"rgb(1.0,0.5,0.25)\","
        + " \"is_traced\": true, \"blocks\": [ \"*198\", \"*245\" ] },\n"
        + "    \"ore\": { \"intensity\": \"*strong\", \"color\": \"*warm\", \"is_traced\": false, \"blocks\": [ \"*502\", \"minecraft:redstone_ore\" ],\n"
        + "      \"overrides\": { \"dim\": { \"intensity\": 10, \"blocks\": [ { \"value\": \"*503\", \"priority\": 2 } ] } } }\n"
        + "  }\n"
        + "}\n";

    @Test
    void packDefinitions() {
        LightDefs defs = LightDefs.parse(PACK);
        assertNull(defs.problem());
        assertEquals(4, defs.size());
        assertEquals(1, defs.unresolved(), "the entry that is not a pack id");

        LightDefs.Light lantern = defs.forPackId(198);
        assertNotNull(lantern);
        assertEquals(40f, lantern.intensity);
        assertEquals(6.5f, lantern.radius);
        assertEquals(0.6f, lantern.falloff);
        assertEquals(0.25f, lantern.b);
        assertTrue(lantern.traced);
        assertEquals(0, lantern.emission(), "traced lights do not glow through the palette");
        assertEquals(lantern, defs.forPackId(245));

        // defines, and a light that is not traced: its colour times intensity / 100 goes in the palette record
        LightDefs.Light ore = defs.forPackId(502);
        assertEquals(60f, ore.intensity);
        assertEquals(1f, ore.r);
        assertEquals(0x80 / 255f, ore.g);
        assertEquals(153 | (77 << 8) | (38 << 16), ore.emission());
        // values are inherited by the groups under "overrides"
        LightDefs.Light dim = defs.forPackId(503);
        assertEquals(10f, dim.intensity);
        assertEquals(1f, dim.r);
        assertEquals(false, dim.traced);
        assertNull(defs.forPackId(1));
    }

    @Test
    void extraFileComesOnTopOfThePack() {
        String extra = "{ \"defines\": { \"colors\": { \"warm\": \"#0000ff\", \"cold\": \"rgb(0.1, 0.2, 1.0)\" } },\n"
            + "  \"lights\": {\n"
            + "    \"neon\": { \"color\": \"*cold\", \"falloff\": 0.4, \"overrides\": {\n"
            + "      \"big\": { \"intensity\": 45, \"radius\": 12, \"blocks\": [ \"*117\" ] },\n"
            + "      \"small\": { \"intensity\": 18, \"radius\": 3, \"blocks\": [ \"*114\" ] } } },\n"
            + "    \"lantern\": { \"intensity\": 80, \"radius\": 9, \"color\": \"*warm\", \"blocks\": [ \"*198\" ] }\n"
            + "  } }\n";
        LightDefs defs = LightDefs.parse(PACK, extra);
        assertNull(defs.problem());
        assertNull(defs.extraProblem());
        assertEquals(4, defs.fromPack());
        assertEquals(6, defs.size());
        // new ids
        LightDefs.Light neon = defs.forPackId(117);
        assertEquals(45f, neon.intensity);
        assertEquals(12f, neon.radius);
        assertEquals(0.4f, neon.falloff);
        assertEquals(1f, neon.b);
        assertEquals(0.1f, neon.r);
        assertTrue(neon.traced);
        assertEquals(3f, defs.forPackId(114).radius);
        // an id of the pack is replaced, with a define the extra file changed
        LightDefs.Light lantern = defs.forPackId(198);
        assertEquals(80f, lantern.intensity);
        assertEquals(0f, lantern.r);
        assertEquals(1f, lantern.b);
        // the other ids of the pack keep its values, and its own defines
        assertEquals(40f, defs.forPackId(245).intensity);
        assertEquals(60f, defs.forPackId(502).intensity);

        // a broken extra file leaves the pack's lights alone
        LightDefs broken = LightDefs.parse(PACK, "{ \"lights\": { \"x\": ");
        assertNull(broken.problem());
        assertNotNull(broken.extraProblem());
        assertEquals(4, broken.size());
        // and no pack file at all is fine
        assertEquals(2, LightDefs.parse(null, extra).forPackId(117) != null ? 2 : 0);
        assertEquals(0, LightDefs.parse(null, extra).fromPack());
    }

    @Test
    void theColouredLampFileOfTheProject() throws Exception {
        java.nio.file.Path file = java.nio.file.Paths.get("config", "lights.json");
        String text = new String(java.nio.file.Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8);
        LightDefs defs = LightDefs.parse(null, text);
        assertNull(defs.extraProblem());
        assertEquals(68, defs.size());
        assertEquals(0, defs.unresolved());
        for (int id = 106; id <= 173; id++) {
            LightDefs.Light light = defs.forPackId(id);
            assertNotNull(light, "id " + id);
            assertTrue(light.usable() && light.traced);
            // four sizes per colour, the largest reaches as far as a full lamp of the settings in use
            assertEquals(3f * ((id - 106) % 4 + 1), light.radius);
        }
        // colours of the pack's own light grid for these ids
        LightDefs.Light blue = defs.forPackId(117), cyan = defs.forPackId(125), white = defs.forPackId(169), red = defs.forPackId(165);
        assertEquals(0f, blue.r);
        assertEquals(0.259f, blue.g);
        assertEquals(1f, blue.b);
        assertEquals(0.839f, cyan.g);
        assertEquals(0f, cyan.r);
        assertEquals(1f, white.r + white.g + white.b - 2f);
        assertEquals(0.859f, red.r);
        assertEquals(45f, blue.intensity);
    }

    @Test
    void brokenOrMissingFile() {
        assertEquals(0, LightDefs.parse(null).size());
        assertEquals(0, LightDefs.parse("").size());
        LightDefs broken = LightDefs.parse("{ \"lights\": { \"a\": { \"blocks\": [ \"*1\" ");
        assertEquals(0, broken.size());
        assertNotNull(broken.problem());
        // text before the object and backticks instead of quotes are accepted
        assertEquals(1, LightDefs.parse("// lights\n{ `lights`: { `a`: { `blocks`: [ `*7` ] } } }").size());
    }

    @Test
    void emitterThePackDoesNotList() {
        LightDefs.Light light = LightDefs.fromLevel(15, 0xff8000);
        assertEquals(45f, light.intensity);
        assertEquals(4.5f, light.radius);
        assertEquals(1f, light.r);
        assertEquals(0x80 / 255f, light.g);
        assertEquals(0f, light.b);
        assertTrue(light.traced);
        assertEquals(0, light.emission());
        assertTrue(LightDefs.fromLevel(7, 0xffffff).intensity < light.intensity);
    }

    @Test
    void lightIdsOfThePack() {
        String properties = "# lights\n" + "block.199=lava minecraft:lava_cauldron \\\n" + "  magma\n"
            + "block.200=light:level=1 creaking_heart:creaking_heart_state=awake\n"
            + "block.201 = minecraft:light:level=2\n"
            + "#if MC_VERSION >= 11700\n"
            + "block.214=some:thing \\\n"
            + "   light:level=15\n"
            + "#endif\n"
            + "block.300=highlight:level=3 light:levels=4\n";
        int[] ids = PackBlockIds.lightLevelIds(properties);
        assertEquals(200, ids[1]);
        assertEquals(201, ids[2]);
        assertEquals(214, ids[15]);
        assertEquals(0, ids[3]);
        assertEquals(0, ids[4]);
        assertEquals(214, PackBlockIds.forLevel(ids, 15));
        assertEquals(214, PackBlockIds.forLevel(ids, 20));
        assertEquals(-1, PackBlockIds.forLevel(ids, 7), "the pack has no id for that level");
        assertEquals(-1, PackBlockIds.forLevel(ids, 0));
        assertEquals(-1, PackBlockIds.forLevel(null, 9));
        assertEquals(0, PackBlockIds.lightLevelIds(null)[1]);
    }
}
