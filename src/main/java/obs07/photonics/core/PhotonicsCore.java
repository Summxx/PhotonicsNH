package obs07.photonics.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.gtnewhorizon.gtnhmixins.IEarlyMixinLoader;

import cpw.mods.fml.relauncher.FMLLaunchHandler;
import cpw.mods.fml.relauncher.IFMLLoadingPlugin;
import net.minecraft.launchwrapper.Launch;

@IFMLLoadingPlugin.MCVersion("1.7.10")
@IFMLLoadingPlugin.Name("PhotonicsGTNHCore")
public class PhotonicsCore implements IFMLLoadingPlugin, IEarlyMixinLoader {

    private static final String ANGELICA_CLASS = "net/coderbot/iris/shaderpack/include/IncludeGraph.class";

    @Override
    public String getMixinConfig() {
        return "mixins.photonicsgtnh.early.json";
    }

    @Override
    public List<String> getMixins(Set<String> loadedCoreMods) {
        if (!FMLLaunchHandler.side().isClient()) return Collections.emptyList();
        if (Launch.classLoader.findResource(ANGELICA_CLASS) == null) {
            Boot.LOG.warn("Photonics is inactive: Angelica is not installed");
            return Collections.emptyList();
        }
        if (!Boot.ready()) return Collections.emptyList();
        List<String> mixins = new ArrayList<>();
        mixins.add("StandardMacrosMixin");
        mixins.add("IncludeGraphMixin");
        mixins.add("JcppProcessorMixin");
        mixins.add("ShaderPropertiesMixin");
        mixins.add("ShaderPackAccessor");
        mixins.add("ShaderPackMixin");
        mixins.add("IncludeProcessorMixin");
        mixins.add("CommonUniformsMixin");
        mixins.add("IrisImagesMixin");
        mixins.add("IrisSamplersMixin");
        mixins.add("ProgramBuilderMixin");
        mixins.add("ChunkShaderInterfaceMixin");
        mixins.add("PipelineMixin");
        mixins.add("CompositeRendererMixin");
        mixins.add("FinalPassRendererMixin");
        mixins.add("SectionManagerMixin");
        mixins.add("AngelicaSectionManagerMixin");
        return mixins;
    }

    @Override
    public String[] getASMTransformerClass() {
        return new String[0];
    }

    @Override
    public String getModContainerClass() {
        return null;
    }

    @Override
    public String getSetupClass() {
        return null;
    }

    @Override
    public void injectData(Map<String, Object> data) {}

    @Override
    public String getAccessTransformerClass() {
        return null;
    }
}
