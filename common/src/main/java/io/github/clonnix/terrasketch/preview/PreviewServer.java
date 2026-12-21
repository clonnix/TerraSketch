package io.github.clonnix.terrasketch.preview;

import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.platform.PlatformHooks;
import io.github.clonnix.terrasketch.worldgen.GeneratorTerrain;
import net.minecraft.SystemReport;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.Services;
import net.minecraft.server.WorldStem;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.LoggerChunkProgressListener;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.debugchart.LocalSampleLogger;
import net.minecraft.util.debugchart.SampleLogger;
import net.minecraft.world.level.storage.LevelStorageSource;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.yggdrasil.ServicesKeySet;

import java.net.Proxy;
import java.util.function.BooleanSupplier;

/**
 * Generates chunks for the 3D view. A real server, so world generation works like in a real world, but nothing in it
 * moves, nobody can join, and nothing is kept.
 */
public final class PreviewServer extends MinecraftServer {
    private static final Services NO_SERVICES = new Services(null, ServicesKeySet.EMPTY, null, null);

    private final SampleLogger tickTimes = new LocalSampleLogger(4);
    private final Sketch sketch;
    private volatile boolean started;

    PreviewServer(Thread thread, LevelStorageSource.LevelStorageAccess storage, PackRepository packs, WorldStem stem,
                  Sketch sketch) {
        super(thread, storage, packs, stem, Proxy.NO_PROXY, DataFixers.getDataFixer(), NO_SERVICES,
                LoggerChunkProgressListener::createFromGameruleRadius);
        this.sketch = sketch;
    }

    @Override
    protected boolean initServer() {
        this.setPlayerList(new PlayerList(this, this.registries(), this.playerDataStorage, 1) {
        });
        PlatformHooks.INSTANCE.onServerAboutToStart(this);
        this.loadLevel();
        GeneratorTerrain.bend(this.overworld(), this.sketch);
        PlatformHooks.INSTANCE.onServerStarting(this);
        this.started = true;
        return true;
    }

    /** Whether the overworld exists and chunks can be asked for. */
    boolean isStarted() {
        return this.started && this.isRunning();
    }

    boolean hasEnded() {
        return !this.getRunningThread().isAlive();
    }

    /** Only keeps chunk generation going. */
    @Override
    public void tickServer(BooleanSupplier haveTime) {
        for (ServerLevel level : this.getAllLevels()) {
            level.getChunkSource().tick(haveTime, false);
        }
    }

    @Override
    public boolean saveAllChunks(boolean suppressLogs, boolean flush, boolean force) {
        return true;
    }

    @Override
    protected SampleLogger getTickTimeLogger() {
        return this.tickTimes;
    }

    @Override
    public boolean isTickTimeLoggingEnabled() {
        return false;
    }

    @Override
    public SystemReport fillServerSystemReport(SystemReport report) {
        report.setDetail("Type", "TerraSketch preview");
        return report;
    }

    @Override
    public int getOperatorUserPermissionLevel() {
        return 0;
    }

    @Override
    public int getFunctionCompilationLevel() {
        return 4;
    }

    @Override
    public boolean shouldRconBroadcast() {
        return false;
    }

    @Override
    public boolean isDedicatedServer() {
        return false;
    }

    @Override
    public int getRateLimitPacketsPerSecond() {
        return 0;
    }

    @Override
    public boolean isEpollEnabled() {
        return false;
    }

    @Override
    public boolean isCommandBlockEnabled() {
        return false;
    }

    @Override
    public boolean isPublished() {
        return false;
    }

    @Override
    public boolean shouldInformAdmins() {
        return false;
    }

    @Override
    public boolean isSingleplayerOwner(GameProfile profile) {
        return false;
    }
}
