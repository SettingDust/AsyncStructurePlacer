package test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Select before Mixin resolves optional targets. Keep game and probe classes out of plugin initialization. */
public final class SmokeMixins implements IMixinConfigPlugin {
    @Override public List<String> getMixins() {
        var mixins = new ArrayList<String>();
        if (Boolean.getBoolean("asp.remoteTrial")) mixins.add("NoPrediction");
        String route = System.getProperty("asp.route");
        boolean expiry = System.getProperty("asp.expiryTrial") != null;
        if (expiry || route != null) {
            mixins.addAll(List.of("RouteCache", "RoutePrediction", "RouteLayout", "RouteExpansion"));
        } else {
            mixins.addAll(List.of("DelayView", "ObserveLayout", "PauseExpansion"));
        }
        if (Boolean.getBoolean("asp.mansionTrial"))
            mixins.addAll(List.of("MansionCatalog", "MansionFoundation", "MansionCache"));
        if (Boolean.getBoolean("asp.localMansions") || Boolean.getBoolean("asp.demandTrial"))
            mixins.add("LocalStarts");
        if (Boolean.getBoolean("asp.rangeTrial")) mixins.add("MansionCache");
        if (!expiry && route != null) {
            mixins.addAll(List.of("RouteFeatures", "RoutePlacement"));
            if (Boolean.getBoolean("asp.routeRange") && Integer.getInteger("asp.routeLead", 0) != 64)
                mixins.add("RouteRange");
            if (Boolean.getBoolean("asp.noiseRoute") && !route.equals("off") && !Boolean.getBoolean("asp.routeOff"))
                mixins.add("RouteGate");
            if (Boolean.getBoolean("asp.routeStages")) {
                mixins.add("RouteRequest");
                if (FabricLoader.getInstance().isModLoaded("c2me")) {
                    mixins.addAll(List.of("RouteC2Level", "RouteTask", "PlacementStart",
                            "PlacementIndex", "PlacementTemplate", "PlacementWrite"));
                }
            }
            if (System.getProperty("asp.entityTrace") != null)
                mixins.addAll(List.of("EntityPlacement", "EntityLoad", "EntityTemplate"));
        }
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
