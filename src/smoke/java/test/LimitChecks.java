package test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import settingdust.async_structure_placer.JigsawStructureAccess;

public final class LimitChecks {
    private LimitChecks() {}

    public static void verify(ServerLevel level) {
        var registries = level.registryAccess();
        var ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        var village = registries.registryOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.VILLAGE_PLAINS);
        var json = Structure.DIRECT_CODEC.encodeStart(ops, village).getOrThrow().getAsJsonObject();

        check(ops, json, 0, 1, true);
        check(ops, json, 256, 2048, true);
        check(ops, json, -1, 1, false);
        check(ops, json, 257, 1, false);
        check(ops, json, 0, 0, false);
        check(ops, json, 0, 2049, false);

        // Without terrain adaptation the extra 12 blocks must not extend the field range.
        json.addProperty("terrain_adaptation", "none");
        check(ops, json, 256, 2048, true);
        check(ops, json, 256, 2049, false);
        System.out.println("ASP_LIMITS size=0..256 max_distance_from_center=1..2048");
    }

    private static void check(RegistryOps<JsonElement> ops, JsonObject json, int size, int distance, boolean valid) {
        json.addProperty("size", size);
        json.addProperty("max_distance_from_center", distance);
        var result = Structure.DIRECT_CODEC.parse(ops, json);
        String context = "size=" + size + " max_distance_from_center=" + distance;
        if (result.isSuccess() != valid) throw new AssertionError(context + ": " + result);
        if (valid) {
            var range = (JigsawStructureAccess) result.getOrThrow();
            if (range.aspDepth() != size || range.aspDistance() != distance) {
                throw new AssertionError("Decoded values changed: " + context);
            }
        }
    }
}
