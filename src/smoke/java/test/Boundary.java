package test;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.structures.SwampHutStructure;

public final class Boundary extends SwampHutStructure {
    private static final StructureType<Boundary> TYPE = () -> simpleCodec(Boundary::new);
    static final AtomicInteger calls = new AtomicInteger();
    static volatile boolean reject;

    public Boundary(StructureSettings settings) { super(settings); }

    public static void register() {
        Registry.register(BuiltInRegistries.STRUCTURE_TYPE, ResourceLocation.parse("asp:boundary"), TYPE);
    }

    @Override public StructureType<?> type() { return TYPE; }

    @Override public Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        if (context.chunkPos().equals(new ChunkPos(346, 5))) calls.incrementAndGet();
        return reject ? Optional.empty() : super.findGenerationPoint(context);
    }
}
