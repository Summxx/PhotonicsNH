package obs07.photonics.runtime;

import java.util.Set;

import com.google.common.collect.ImmutableSet;
import com.gtnewhorizons.angelica.glsm.backend.BackendManager;

import net.coderbot.iris.gl.program.ComputeProgram;
import net.coderbot.iris.pipeline.transform.PatchShaderType;
import net.coderbot.iris.pipeline.transform.PreRasterComputeDispatcher;
import net.coderbot.iris.pipeline.transform.RwImageStoreExtractor;
import net.coderbot.iris.postprocess.ProgramBuildContext;
import net.coderbot.iris.uniforms.custom.CustomUniforms;
import obs07.photonics.core.Boot;
import obs07.photonics.shader.SplitText;

// SDL GPU refuses image writes in graphics programs: the pass is split into a draw and a compute run before it.
final class SdlSplit {

    final String raster;
    private final String name, compute;
    private final Set<String> written, atomics;
    private ComputeProgram program;
    private int targetSize = PreRasterComputeDispatcher.LOC_UNRESOLVED;

    private SdlSplit(String name, String raster, String compute, Set<String> written, Set<String> atomics) {
        this.name = name;
        this.raster = raster;
        this.compute = compute;
        this.written = written;
        this.atomics = atomics;
    }

    // null off SDL GPU, for a source that writes no image, or when the extractor cannot split it
    static SdlSplit of(String name, String fragment) {
        if (fragment == null || !BackendManager.RENDER_BACKEND.isSDLGPU()) return null;
        try {
            String source = SplitText.keepAtomics(fragment);
            RwImageStoreExtractor.Result result = RwImageStoreExtractor.tryExtract(source, PatchShaderType.FRAGMENT, name);
            if (result == null) return null;
            if (result.mode() != RwImageStoreExtractor.RwExtractMode.COMPOSITE_FSH) {
                Boot.LOG.warn("Photonics {}: the image writes were split as {}, not as a fragment shader", name, result.mode());
                return null;
            }
            String raster = SplitText.readonlyImages(source, result.strippedSource(), result.writtenImages());
            String compute = SplitText.copyExtensions(source, SplitText.declareOutputs(source, result.computeSource()));
            Boot.LOG.info("Photonics {}: drawn without its image writes {} (SDL GPU)", name, result.writtenImages());
            return new SdlSplit(name, raster, compute, result.writtenImages(), result.atomicImages());
        } catch (LinkageError | RuntimeException e) {
            Boot.LOG.warn("Photonics {}: the image writes could not be split for SDL GPU: {}", name, e.toString());
            return null;
        }
    }

    // the drawn program of a pass, split or not
    static String raster(SdlSplit split, String fragment) {
        return split != null ? split.raster : fragment;
    }

    // the compute program, for a pass whose image writes are used
    SdlSplit build(ProgramBuildContext context, ImmutableSet<Integer> flipped) {
        for (String image : atomics) {
            if (!RwImageStoreExtractor.supportsAtomics(image)) throw new IllegalStateException("no image atomics on this SDL GPU device for " + image);
        }
        program = LightPasses.computeProgram(name + "_pre", compute, context, flipped);
        Boot.LOG.info("Photonics {}: its image writes {} run in a compute pass before it (SDL GPU)", name, written);
        return this;
    }

    void dispatch(int width, int height, CustomUniforms uniforms) {
        targetSize = PreRasterComputeDispatcher.dispatch(program, RwImageStoreExtractor.RwExtractMode.COMPOSITE_FSH, targetSize, width,
            height, uniforms);
    }

    void destroy() {
        if (program != null) program.destroy();
        program = null;
    }
}
