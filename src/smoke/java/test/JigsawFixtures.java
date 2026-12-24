package test;

import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.*;

/** Tiny rigid templates in the isolated test pack. Coordinates are local before root rotation. */
final class JigsawFixtures {
    private final Path templates, pools;

    JigsawFixtures(Path pack) throws IOException {
        var data = pack.resolve("data/asp_smoke");
        templates = Files.createDirectories(data.resolve("structure"));
        pools = Files.createDirectories(data.resolve("worldgen/template_pool"));
    }

    void write(Path structures, JsonObject settings) throws IOException {
        settings.remove("project_start_to_heightmap");
        settings.getAsJsonObject("start_height").addProperty("absolute", 64);
        settings.addProperty("size", 4);
        settings.addProperty("use_expansion_hack", false);

        // Both doors point into [1,5]. A second child would occupy the same five cells.
        for (boolean left : new boolean[]{true, false}) {
            template(left ? "left_first" : "right_first", 7, 1,
                    port(0, 0, "east", "left", left ? 10 : 0, 0),
                    port(6, 0, "west", "right", left ? 0 : 10, 0));
        }
        for (String side : List.of("left", "right")) {
            template(side, 5, 1, inlet(), port(1, 0, "east", "nested", 0, 0));
        }
        template("nested", 1, 1, inlet());

        // Accepted A, B, C. B overtakes A and C, then its descendant overtakes both.
        template("priority", 1, 5, port(0, 0, "east", "a", 30, 1),
                port(0, 2, "east", "b", 20, 5), port(0, 4, "east", "c", 10, 1));
        for (String lane : List.of("a", "b", "c")) {
            template(lane, 2, 1, inlet(), port(1, 0, "east", lane + "_end", 0, 9));
        }
        template("b_end", 2, 1, inlet(), port(1, 0, "east", "urgent", 0, 0));
        for (String end : List.of("urgent", "a_end", "c_end")) template(end, 1, 1, inlet());

        for (String root : List.of("left_first", "right_first", "priority")) {
            settings.addProperty("start_pool", "asp_smoke:" + root);
            Files.writeString(structures.resolve(root + ".json"), settings.toString());
        }
    }

    private static String inlet() {
        return port(0, 0, "west", "", 0, 0);
    }

    private static String port(int x, int z, String facing, String child, int selection, int placement) {
        String pool = child.isEmpty() ? "minecraft:empty" : "asp_smoke:" + child;
        String name = child.isEmpty() ? "in" : "out";
        return "{pos:[%d,0,%d],state:%d,nbt:{id:'minecraft:jigsaw',name:'asp_smoke:%s',target:'asp_smoke:in',"
                .formatted(x, z, facing.equals("west") ? 0 : 1, name)
                + "pool:'%s',joint:aligned,final_state:'minecraft:air',selection_priority:%d,placement_priority:%d}}"
                .formatted(pool, selection, placement);
    }

    private void template(String id, int width, int length, String... blocks) throws IOException {
        try {
            var template = TagParser.parseTag("""
                    {size:[%d,1,%d],entities:[],blocks:[%s],palette:[
                      {Name:"minecraft:jigsaw",Properties:{orientation:west_up}},
                      {Name:"minecraft:jigsaw",Properties:{orientation:east_up}}]}
                    """.formatted(width, length, String.join(",", blocks)));
            template.putInt("DataVersion", SharedConstants.getCurrentVersion().getDataVersion().getVersion());
            NbtIo.writeCompressed(template, templates.resolve(id + ".nbt"));
        } catch (CommandSyntaxException e) {
            throw new IOException(id, e);
        }
        Files.writeString(pools.resolve(id + ".json"), """
                {"fallback":"minecraft:empty","elements":[{"weight":1,"element":{
                  "element_type":"minecraft:single_pool_element","location":"asp_smoke:%s",
                  "processors":"minecraft:empty","projection":"rigid"}}]}
                """.formatted(id));
    }
}
