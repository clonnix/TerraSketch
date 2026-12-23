package io.github.clonnix.terrasketch.preview;

import com.mojang.authlib.yggdrasil.ServicesKeySet;
import io.github.clonnix.terrasketch.worldgen.Lithostitched;
import net.minecraft.SystemReport;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.Services;
import net.minecraft.server.WorldStem;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.level.progress.LoggingLevelLoadListener;
import net.minecraft.server.notifications.EmptyNotificationService;
import net.minecraft.server.notifications.NotificationManager;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.debugchart.LocalSampleLogger;
import net.minecraft.util.debugchart.SampleLogger;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.net.Proxy;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Generates chunks for the 3D view. A real server, so world generation works like in a real world, but nothing in it
 * moves, nobody can join, and nothing is kept.
 */
public final class PreviewServer extends MinecraftServer {
    private static final Services NO_SERVICES = new Services(null, ServicesKeySet.EMPTY, null, null, null);
    private static final TicketType TICKET = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);

    private final SampleLogger tickTimes = new LocalSampleLogger(4);
    private volatile boolean started;

    PreviewServer(Thread thread, LevelStorageSource.LevelStorageAccess storage, PackRepository packs, WorldStem stem) {
        super(thread, storage, packs, stem, Optional.empty(), Proxy.NO_PROXY, DataFixers.getDataFixer(), NO_SERVICES,
                LoggingLevelLoadListener.forDedicatedServer(), false, new NotificationManager());
    }

    /** Fabric tells other mods about this server by itself. */
    @Override
    protected boolean initServer() {
        this.setPlayerList(new PlayerList(this, this.registries(), this.playerDataStorage, new EmptyNotificationService()) {
        });
        Lithostitched.onServerAboutToStart(this);
        this.loadLevel();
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

    /** Has the chunk made and does not forget it. */
    static void keep(ServerChunkCache source, ChunkPos pos) {
        source.addTicketWithRadius(TICKET, pos, 0);
    }

    static void release(ServerChunkCache source, ChunkPos pos) {
        source.removeTicketWithRadius(TICKET, pos, 0);
    }

    /** Only keeps chunk generation going. */
    @Override
    protected void tickServer(BooleanSupplier haveTime) {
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
    public LevelBasedPermissionSet operatorUserPermissions() {
        return LevelBasedPermissionSet.ALL;
    }

    @Override
    public PermissionSet getFunctionCompilationPermissions() {
        return LevelBasedPermissionSet.OWNER;
    }

    @Override
    public int getMaxPlayers() {
        return 1;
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
    public int getCommandSpamThresholdSeconds() {
        return 0;
    }

    @Override
    public int getChatSpamThresholdSeconds() {
        return 0;
    }

    @Override
    public boolean useNativeTransport() {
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
    public boolean isSingleplayerOwner(NameAndId player) {
        return false;
    }
}
