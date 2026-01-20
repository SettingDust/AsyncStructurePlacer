package settingdust.async_structure_placer.v1_20.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import kotlinx.coroutines.Deferred;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import settingdust.async_structure_placer.mixin.StructureManagerAccessor;
import settingdust.async_structure_placer.util.StructureTaskQueue;
import settingdust.async_structure_placer.v1_20.util.PlannedStructureData;

@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {

    @Inject(method = "applyBiomeDecoration", at = @At("HEAD"))
    private void async_structure_placer$waitDecoration(
            WorldGenLevel level,
            ChunkAccess chunk,
            StructureManager structureManager,
            CallbackInfo ci) {
        ServerLevel serverLevel = null;
        LevelAccessor accessor = ((StructureManagerAccessor) structureManager).getLevel();
        if (accessor instanceof ServerLevel) serverLevel = (ServerLevel) accessor;
        else if (accessor instanceof WorldGenLevel) serverLevel = ((WorldGenLevel) accessor).getLevel();

        if (serverLevel != null) {
            StructureTaskQueue.awaitAll(serverLevel.dimension().location(), chunk.getPos(), 8);
            StructureTaskQueue.replacePlaceholders(serverLevel, chunk);
        }
    }

    @Inject(method = "createStructures", at = @At("HEAD"))
    private void async_structure_placer$earlyPredict(
            RegistryAccess registryAccess,
            ChunkGeneratorStructureState structureState,
            StructureManager structureManager,
            ChunkAccess chunk,
            StructureTemplateManager structureTemplateManager,
            CallbackInfo ci
    ) {
        ChunkPos pos = chunk.getPos();
        ChunkGenerator generator = (ChunkGenerator) (Object) this;
        long seed = structureState.getLevelSeed();
        RandomState randomState = structureState.randomState();

        ServerLevel level = null;
        LevelAccessor accessor = ((StructureManagerAccessor) structureManager).getLevel();
        if (accessor instanceof ServerLevel) level = (ServerLevel) accessor;
        else if (accessor instanceof WorldGenLevel) level = ((WorldGenLevel) accessor).getLevel();

        if (level == null) return;

        PlannedStructureData.get(level, generator, structureTemplateManager);

        StructureTaskQueue.queuePrediction(
                level,
                generator,
                structureState,
                randomState,
                seed,
                pos.x - 8, pos.z - 8,
                pos.x + 8, pos.z + 8,
                registryAccess,
                structureTemplateManager,
                chunk
        );

        if (pos.x % 16 == 0 && pos.z % 16 == 0) {
            StructureTaskQueue.cleanup(level.dimension().location(), pos, 32);
        }
    }

    @WrapMethod(method = "tryGenerateStructure")
    private boolean async_structure_placer$wrapTryGenerate(
            StructureSet.StructureSelectionEntry entry,
            StructureManager structureManager,
            RegistryAccess registryAccess,
            RandomState random,
            StructureTemplateManager structureTemplateManager,
            long seed,
            ChunkAccess chunk,
            ChunkPos chunkPos,
            SectionPos sectionPos,
            Operation<Boolean> original
    ) {
        ServerLevel level = null;
        LevelAccessor accessor = ((StructureManagerAccessor) structureManager).getLevel();
        if (accessor instanceof ServerLevel) level = (ServerLevel) accessor;
        else if (accessor instanceof WorldGenLevel) level = ((WorldGenLevel) accessor).getLevel();

        if (level != null) {
            ResourceLocation dimension = level.dimension().location();
            Structure structure = entry.structure().value();
            Deferred<StructureStart> deferred = StructureTaskQueue.get(dimension, structure, chunkPos);

            if (deferred != null) {
                if (deferred.isCompleted()) {
                    StructureStart start = StructureTaskQueue.await(deferred);
                    if (start != null && start.isValid()) {
                        structureManager.setStartForStructure(sectionPos, structure, start, chunk);
                        StructureTaskQueue.remove(dimension, structure, chunkPos);
                        return true;
                    }
                }
                
                StructureStart placeholder = StructureTaskQueue.createPlaceholder(structure, chunkPos);
                structureManager.setStartForStructure(sectionPos, structure, placeholder, chunk);
                return true;
            }
        }
        return original.call(
                entry,
                structureManager,
                registryAccess,
                random,
                structureTemplateManager,
                seed,
                chunk,
                chunkPos,
                sectionPos);
    }
}
