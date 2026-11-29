package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

// The indirect light stage: which defines the pack gets, and the check that every file a pass includes exists.
class GiTextTest {

    static Map<String, String> defines(Directives d) {
        Map<String, String> out = new HashMap<>();
        for (String[] define : d.defines()) out.put(define[0], define[1]);
        return out;
    }

    @Test
    void indirectLightOnlyKeepsLightsOff() {
        Directives d = new Directives();
        d.lightingMode = Directives.LightingMode.RESTIR;
        d.enableGi = Boolean.TRUE;
        d.enableBlockLight = Boolean.TRUE;
        d.enableHandheldLight = Boolean.TRUE;
        d.restirCombinedGi = Boolean.TRUE;
        String off = d.restrictToGi();
        assertTrue(off.contains("RESTIR") && off.contains("block light") && off.contains("handheld light"), off);
        assertTrue(d.giActive);
        Map<String, String> defines = defines(d);
        assertEquals("1", defines.get("PH_LIGHTING_MODE"));
        assertTrue(defines.containsKey("PH_ENABLE_GI"));
        // the lighting pass reads the light registry even when no light is traced
        assertTrue(defines.containsKey("PH_ENABLE_LIGHT_BINNING"));
        assertFalse(defines.containsKey("PH_ENABLE_BLOCKLIGHT"));
        assertFalse(defines.containsKey("PH_ENABLE_HANDHELD_LIGHT"));
        assertFalse(defines.containsKey("PH_RESTIR_COMBINED_GI"));

        // and the structure only stage defines none of it
        Directives s = new Directives();
        s.enableGi = Boolean.TRUE;
        s.restrictToStructure();
        assertFalse(s.giActive);
        Map<String, String> structure = defines(s);
        assertEquals("0", structure.get("PH_LIGHTING_MODE"));
        assertFalse(structure.containsKey("PH_ENABLE_GI"));
        assertFalse(structure.containsKey("PH_ENABLE_LIGHT_BINNING"));
    }

    @Test
    void lampLightFollowsThePackAndItsFallBack() {
        // the pack asks for both: lamps are traced and no longer glow through the indirect rays
        Directives d = new Directives();
        d.lightingMode = Directives.LightingMode.RESTIR;
        d.enableHandheldLight = Boolean.TRUE;
        String off = d.restrictToPasses(true, true);
        assertTrue(off.contains("RESTIR") && off.contains("handheld light") && !off.contains("block light"), off);
        assertTrue(d.giActive && d.lampsTraced && d.passesActive());
        assertFalse(d.lampsGlow);
        Map<String, String> defines = defines(d);
        assertEquals("1", defines.get("PH_LIGHTING_MODE"));
        assertTrue(defines.containsKey("PH_ENABLE_GI"));
        assertTrue(defines.containsKey("PH_ENABLE_BLOCKLIGHT"));
        assertTrue(defines.containsKey("PH_ENABLE_LIGHT_BINNING"));
        assertFalse(defines.containsKey("PH_ENABLE_HANDHELD_LIGHT"));
        assertEquals("1000", defines.get("PH_MAX_LIGHTS"));
        assertEquals("20", defines.get("PH_MAX_SAMPLES"));

        // lamp light given up after a failure: the state before it existed, lamps glow
        Directives fallBack = new Directives();
        fallBack.restrictToPasses(true, false);
        assertTrue(fallBack.giActive && fallBack.lampsGlow);
        assertFalse(fallBack.lampsTraced);
        assertFalse(defines(fallBack).containsKey("PH_ENABLE_BLOCKLIGHT"));

        // lamps without indirect light: the lighting pass alone
        Directives lampsOnly = new Directives();
        lampsOnly.enableGi = Boolean.FALSE;
        lampsOnly.enableHandheldLight = Boolean.FALSE;
        assertNull(lampsOnly.restrictToPasses(false, true));
        assertTrue(lampsOnly.lampsTraced && lampsOnly.passesActive());
        assertFalse(lampsOnly.giActive || lampsOnly.lampsGlow);
        Map<String, String> only = defines(lampsOnly);
        assertFalse(only.containsKey("PH_ENABLE_GI"));
        assertTrue(only.containsKey("PH_ENABLE_BLOCKLIGHT"));

        // the pack switches block light off: nothing is traced and nothing glows
        Directives none = new Directives();
        none.enableBlockLight = Boolean.FALSE;
        none.restrictToPasses(true, false);
        assertFalse(none.lampsGlow || none.lampsTraced);

        // a traced light has no emission in its palette record, unless lamps glow
        LightDefs.Light lamp = LightDefs.fromLevel(15, 0xffffff);
        assertEquals(0, lamp.emission(d.lampsGlow));
        assertTrue(lamp.emission(fallBack.lampsGlow) != 0);
    }

    @Test
    void restirKeepsLampLightWithoutBinning() {
        // the pack's default with Eclipse: RESTIR, indirect light, block light and handheld light asked for
        Directives d = new Directives();
        d.lightingMode = Directives.LightingMode.RESTIR;
        d.enableHandheldLight = Boolean.TRUE;
        String off = d.restrictToRestir(true);
        assertEquals("handheld light", off);
        assertTrue(d.restirActive && d.giActive && d.lampsTraced && d.passesActive());
        assertFalse(d.lampsGlow || d.combinedGi());
        Map<String, String> defines = defines(d);
        assertEquals("2", defines.get("PH_LIGHTING_MODE"));
        assertTrue(defines.containsKey("PH_ENABLE_GI"));
        assertTrue(defines.containsKey("PH_ENABLE_BLOCKLIGHT"));
        assertTrue(defines.containsKey("PH_RESTIR_SOFT_SHADOWS"));
        assertFalse(defines.containsKey("PH_ENABLE_LIGHT_BINNING"));
        assertFalse(defines.containsKey("PH_ENABLE_HANDHELD_LIGHT"));
        assertFalse(defines.containsKey("PH_RESTIR_COMBINED_GI"));
        assertEquals("5", defines.get("PH_RESTIR_DENOISER_PASSES"));
        // Photonics draws the denoiser max(asked, 7) + 1 times, and not at all when the pack asks for none
        assertEquals(8, d.denoiserDraws());
        d.restirDenoiserPasses = 9;
        assertEquals(10, d.denoiserDraws());
        d.restirDenoiserPasses = 0;
        assertEquals(0, d.denoiserDraws());

        // indirect light combined into the lamp light: no indirect pass, and only with indirect light
        Directives combined = new Directives();
        combined.lightingMode = Directives.LightingMode.RESTIR;
        combined.restirCombinedGi = Boolean.TRUE;
        combined.restrictToRestir(true);
        assertTrue(combined.combinedGi());
        assertTrue(defines(combined).containsKey("PH_RESTIR_COMBINED_GI"));
        Directives lampsOnly = new Directives();
        lampsOnly.lightingMode = Directives.LightingMode.RESTIR;
        lampsOnly.restirCombinedGi = Boolean.TRUE;
        lampsOnly.enableHandheldLight = Boolean.FALSE;
        assertEquals("indirect light", lampsOnly.restrictToRestir(false));
        assertFalse(lampsOnly.giActive || lampsOnly.combinedGi());
        assertFalse(defines(lampsOnly).containsKey("PH_ENABLE_GI"));

        // RESTIR given up: the basic mode says why
        Directives basic = new Directives();
        basic.lightingMode = Directives.LightingMode.RESTIR;
        basic.enableHandheldLight = Boolean.FALSE;
        assertEquals("lightingMode RESTIR (BASIC is used: restir=false in photonics.properties)",
            basic.restrictToPasses(true, true, "restir=false in photonics.properties"));
        assertFalse(basic.restirActive);
        assertEquals("1", defines(basic).get("PH_LIGHTING_MODE"));
    }

    @Test
    void includesAreFollowed() throws Exception {
        Map<String, String> files = new HashMap<>();
        files.put("/photonics/basic/lighting.fsh", "#version 430\n#include \"/photonics/common/header.glsl\"\n  #  include \"../common/util.glsl\"\n");
        files.put("/photonics/common/header.glsl", "#include \"impl/a.glsl\"\n// #include \"/not/a/real/include.glsl\"\n#include \"/lib/settings.glsl\"\n");
        files.put("/photonics/common/util.glsl", "float f() { return 1.0; }\n");
        files.put("/photonics/common/impl/a.glsl", "#include \"/photonics/common/util.glsl\"\n");
        assertEquals("/lib/settings.glsl", Includes.missing("/photonics/basic/lighting.fsh", files::get));
        files.put("/lib/settings.glsl", "#include \"/photonics/basic/lighting.fsh\"\n");
        // everything is there, and a cycle ends
        assertNull(Includes.missing("/photonics/basic/lighting.fsh", files::get));
        assertEquals("/photonics/none.fsh", Includes.missing("/photonics/none.fsh", files::get));
        assertEquals("/photonics/common/util.glsl", Includes.absolute("/photonics/basic/lighting.fsh", "../common/util.glsl"));
        assertEquals("/a/b.glsl", Includes.absolute("/photonics/x.glsl", "/a/./b.glsl"));
    }
}
