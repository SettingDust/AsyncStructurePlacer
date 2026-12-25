package test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Select before Mixin resolves optional targets. Keep game and probe classes out of plugin initialization. */
public final class SmokeMixins implements IMixinConfigPlugin {
    @Override public List<String> getMixins() {
        var mixins = new ArrayList<String>();
        if (Boolean.getBoolean("asp.jigsawBaseline")) mixins.add("VanillaExpansion");
        if (Boolean.getBoolean("asp.remoteTrial"))
            mixins.addAll(List.of("NoPrediction", "ObserveStartInstall", "ReloadWindow"));
        if (Boolean.getBoolean("asp.recoveryTrial")) mixins.add("FailProfile");
        mixins.addAll(List.of("DelayView", "ObserveLayout", "PauseExpansion"));
        if (Boolean.getBoolean("asp.mansionTrial"))
            mixins.addAll(List.of("MansionCatalog", "MansionFoundation", "MansionCache"));
        if (Boolean.getBoolean("asp.localMansions") || Boolean.getBoolean("asp.demandTrial")
                || Boolean.getBoolean("asp.remoteTrial"))
            mixins.add("LocalStarts");
        System.out.println("ASP_SMOKE_MIXINS EnableStructures " + String.join(" ", mixins));
        return mixins;
    }

    @Override public void onLoad(String pkg) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String target, String mixin) { return true; }
    @Override public void acceptTargets(Set<String> own, Set<String> others) {}
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}
