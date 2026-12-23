package test;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.*;
import net.minecraft.network.protocol.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import settingdust.async_structure_placer.PlanOwner;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

final class MovementChecks {
    static void run(ServerLevel level, RandomSpreadStructurePlacement placement) throws Exception {
        var server = level.getServer();
        var source = level.getChunkSource();
        var tick = MinecraftServer.class.getDeclaredField("tickCount");
        tick.setAccessible(true);
        var profile = new GameProfile(new UUID(0, 12345), "Route");
        var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        var connection = new Connection(PacketFlow.SERVERBOUND) {
            @Override public void send(Packet<?> packet, PacketSendListener listener, boolean flush) {}
        };
        new ServerGamePacketListenerImpl(server, connection, player, CommonListenerCookie.createInitial(profile, false));
        source.setViewDistance(6);
        source.setSimulationDistance(3);
        var planner = ((PlanOwner) level).aspPlans();
        var id = ResourceLocation.withDefaultNamespace("strongholds");
        var first = placement.getPotentialStructureChunk(level.getSeed(), -2048, 0);
        player.moveTo(first.getMiddleBlockX() + 640, 90, first.getMiddleBlockZ(), 0, 0);
        level.addNewPlayer(player);
        try {
            for (int x : new int[] {-2048, -1536}) {
                var pos = placement.getPotentialStructureChunk(level.getSeed(), x, 0);
                if (planner.isReady(id, pos)) throw new AssertionError("already planned " + pos);
                player.moveTo(pos.getMiddleBlockX() + 640, 90, pos.getMiddleBlockZ(), 0, 0);
                source.move(player);
                tick.setInt(server, (server.getTickCount() / 20 + 1) * 20);
                level.tick(() -> true);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
                while (!planner.isReady(id, pos)) {
                    if (System.nanoTime() >= deadline) throw new AssertionError("no prediction " + pos);
                    if (!source.pollTask() && !server.pollTask()) LockSupport.parkNanos(250_000);
                }
                if (level.hasChunk(pos.x, pos.z)) throw new AssertionError("loaded origin " + pos);
            }
        } finally {
            level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
        }
        System.out.println("ASP_MOVEMENT_OK");
    }
}
