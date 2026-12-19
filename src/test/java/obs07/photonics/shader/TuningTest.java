package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TuningTest {

    private static File file(Path game) {
        return new File(new File(game.toFile(), "photonics"), "photonics.properties");
    }

    private static String load(Path game, String text) throws Exception {
        File file = file(game);
        file.getParentFile().mkdirs();
        if (text == null) file.delete();
        else Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return Tuning.load(game.toFile());
    }

    // every setting the other classes read
    private static Map<String, String> settings() throws Exception {
        Map<String, String> out = new TreeMap<>();
        for (Field field : Tuning.class.getDeclaredFields()) {
            int modifiers = field.getModifiers();
            if (Modifier.isPublic(modifiers) && Modifier.isStatic(modifiers) && !Modifier.isFinal(modifiers)) out.put(field.getName(), String.valueOf(field.get(null)));
        }
        return out;
    }

    // the other tests get the fields as they start, with what Photonics does
    @AfterEach
    void backToTheStart(@TempDir Path game) throws Exception {
        load(game, "preset=photonics\n");
    }

    @Test
    void withoutAFileTheDefaultsAreTheModsOwn(@TempDir Path game) throws Exception {
        String state = load(game, null);
        assertTrue(state.startsWith("defaults:"), state);
        assertEquals(0.8f, Tuning.lampRadius);
        assertEquals(3f, Tuning.lampIntensity);
        assertEquals(16000, Tuning.maxLamps);
        assertTrue(Tuning.emissiveLights && Tuning.emissiveArea);
        assertEquals(0.03f, Tuning.emissiveShare);
        assertEquals(0.02f, Tuning.gridCutoff);
        assertEquals(0.5f, Tuning.colourWeight);
        assertEquals(1f, Tuning.slopeBias);
        assertEquals(0.4f, Tuning.lampSize);
        assertEquals(3, Tuning.blendRays);
        assertEquals(16, Tuning.blendRounds);
        assertTrue(Tuning.lampFade && Tuning.lampSmooth && Tuning.lampSteady && Tuning.lampCarry && Tuning.lampCache);
        assertEquals(8, Tuning.lampRow);
        assertEquals(64, Tuning.lampPlaces);
        assertEquals(2, Tuning.lampScale);
        assertEquals(2f, Tuning.lampFilter);
        assertEquals(1f, Tuning.lampShare);
        assertEquals(1f, Tuning.recheckMs);
        assertTrue(Tuning.paletteLend && Tuning.paletteApprox && Tuning.glassFloor);
        assertEquals(100, Tuning.paletteApproxGlowFrom);
        assertEquals(281, Tuning.paletteApproxGlowTo);
        // left as they were
        assertFalse(Tuning.lampDebug || Tuning.lampRt || Tuning.lampFit || Tuning.lampBake);
        assertEquals(24, Tuning.rtRays);
        assertTrue(Tuning.restir);
        // the structure fills faster than it is kept up to date
        assertEquals(0.35f, Tuning.fillShare);
        assertEquals(8f, Tuning.fillCapMs);
        assertEquals(0f, Tuning.fillGuiShare);
        assertEquals(64, Tuning.fillBatch);
        assertEquals(0, Tuning.recheckRadius);
    }

    @Test
    void thePhotonicsPresetIsWhatTheFieldsStartWith(@TempDir Path game) throws Exception {
        Map<String, String> start = settings();
        load(game, null);
        assertFalse(start.equals(settings()));
        String state = load(game, "preset=photonics\n");
        assertTrue(state.startsWith("photonics.properties on the settings of Photonics:"), state);
        assertEquals(start, settings());
        assertEquals(0, Tuning.blendRays);
        assertEquals(1, Tuning.lampScale);
        assertEquals(0.3f, Tuning.lampRadius);
        assertFalse(Tuning.emissiveLights || Tuning.paletteLend || Tuning.lampFade || Tuning.glassFloor);

        // a line of the file still counts
        load(game, "preset=photonics\nlamp.scale=2\nlamp.fade=true\nlamps.max=500\n");
        assertEquals(2, Tuning.lampScale);
        assertTrue(Tuning.lampFade);
        assertEquals(500, Tuning.maxLamps);
        assertFalse(Tuning.lampSmooth);

        assertTrue(load(game, "preset=other\n").contains("PRESET other IS NOT KNOWN"));
        assertEquals(3, Tuning.blendRays);
    }

    @Test
    void theWrittenFileSaysWhatHoldsWithoutIt(@TempDir Path game) throws Exception {
        load(game, null);
        Map<String, String> without = settings();
        assertTrue(Tuning.writeDefaults(game.toFile()));
        assertTrue(Tuning.load(game.toFile()).startsWith("photonics.properties:"));
        assertEquals(without, settings());

        // one comment line above each setting, every setting once
        List<String> lines = Files.readAllLines(file(game).toPath(), StandardCharsets.UTF_8);
        int found = 0;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isEmpty() || line.startsWith("#")) continue;
            assertEquals(Tuning.SETTINGS[found][0] + "=" + Tuning.SETTINGS[found][1], line);
            assertTrue(lines.get(i - 1).startsWith("# ") && lines.get(i - 1).length() <= 130, lines.get(i - 1));
            assertTrue(lines.get(i - 2).isEmpty(), "line " + i);
            found++;
        }
        assertEquals(Tuning.SETTINGS.length, found);
        assertFalse(new File(file(game).getParentFile(), "photonics.properties.part").exists());
    }

    @Test
    void aFileThatIsThereIsNeverWritten(@TempDir Path game) throws Exception {
        load(game, "lamp.scale=1\n");
        assertFalse(Tuning.writeDefaults(game.toFile()));
        assertEquals("lamp.scale=1\n", new String(Files.readAllBytes(file(game).toPath()), StandardCharsets.UTF_8));
        // and without the folder it is made
        Path empty = game.resolve("other");
        assertTrue(Tuning.writeDefaults(empty.toFile()));
        assertTrue(file(empty).isFile());
    }

    @Test
    void aLineOfTheFileOnlyChangesItsSetting(@TempDir Path game) throws Exception {
        load(game, "lamp.scale=1\nlamp.fade=false\nemissive.lights=false\npalette.approx.glow=\n");
        assertEquals(1, Tuning.lampScale);
        assertFalse(Tuning.lampFade || Tuning.emissiveLights);
        // no range: no id
        assertEquals(1, Tuning.paletteApproxGlowFrom);
        assertEquals(0, Tuning.paletteApproxGlowTo);
        assertTrue(Tuning.lampSmooth && Tuning.lampSteady);
        assertEquals(3, Tuning.blendRays);

        load(game, "palette.approx.glow=10 - 20\n");
        assertEquals(10, Tuning.paletteApproxGlowFrom);
        assertEquals(20, Tuning.paletteApproxGlowTo);
    }

    @Test
    void fillSettings(@TempDir Path game) throws Exception {
        String state = load(game, "fill.share=0.1\nfill.batch=24\n");
        assertEquals(0.1f, Tuning.fillShare);
        assertEquals(24, Tuning.fillBatch);
        assertTrue(state.endsWith("the structure fills on a tenth of a frame"), state);

        state = load(game, "fill.share=0.5\nfill.cap.ms=12\nfill.gui.share=0.7\nfill.batch=128\nrecheck.radius=4\n");
        assertEquals(0.5f, Tuning.fillShare);
        assertEquals(12f, Tuning.fillCapMs);
        assertEquals(0.7f, Tuning.fillGuiShare);
        assertEquals(128, Tuning.fillBatch);
        assertEquals(4, Tuning.recheckRadius);
        assertTrue(state.endsWith("the structure fills on 0.5 of a frame (12.0 ms at most, 0.7 with a screen open), 128 sections a batch"), state);

        // out of range values are brought back
        load(game, "fill.share=3\nfill.cap.ms=0\nfill.batch=5\n");
        assertEquals(0.9f, Tuning.fillShare);
        assertEquals(1.5f, Tuning.fillCapMs);
        assertEquals(24, Tuning.fillBatch);
    }
}
