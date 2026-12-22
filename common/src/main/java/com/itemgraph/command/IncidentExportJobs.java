package com.itemgraph.command;

import com.itemgraph.i18n.ItemGraphLanguage;
import com.itemgraph.query.AuditLookupFilters;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Owns the small bounded set of cancellable export and verification jobs. */
final class IncidentExportJobs {
    private static final Logger LOGGER = LoggerFactory.getLogger(IncidentExportJobs.class);
    private static final int MAX_ACTIVE_JOBS = 4;
    static final long JOB_TIMEOUT_MS = 120_000L;
    static final long PERMISSION_CHECK_TIMEOUT_MS = 2_000L;
    private static final AtomicInteger ACTIVE_JOBS = new AtomicInteger();
    private static final AtomicLong NEXT_ID = new AtomicLong();
    private static final ConcurrentHashMap<String, Job> JOBS = new ConcurrentHashMap<>();

    private IncidentExportJobs() {}

    static String submitExport(CommandSourceStack source, String filename,
                               AuditLookupFilters filters,
                               IncidentBundleService.RedactionProfile profile,
                               Path exportDirectory) {
        int active = ACTIVE_JOBS.incrementAndGet();
        if (active > MAX_ACTIVE_JOBS) {
            ACTIVE_JOBS.decrementAndGet();
            throw new RejectedExecutionException("the export job limit is full");
        }
        MinecraftServer server = source.getServer();
        Vec3 position = source.getPosition();
        String dimension = source.getLevel().dimension().location().toString();
        String id = Long.toString(NEXT_ID.incrementAndGet(), 36).toUpperCase(Locale.ROOT);
        boolean elevated = requiresElevatedAuthorization(profile, filters);
        Job job = new Job(id, source, server, requiredPermissions(profile, filters));
        JOBS.put(id, job);
        try {
            QueryDispatcher.CancellableDataHandle<IncidentBundleService.ExportResult> handle =
                    QueryDispatcher.submitCancellableData((connection, cancelled, commit) -> {
                        try {
                            return IncidentBundleService.export(
                                    connection, filters, dimension, position.x, position.y, position.z,
                                    IncidentBundleService.MAX_EVIDENCE_RECORDS, profile,
                                    elevated, exportDirectory, filename,
                                    () -> cancelled.getAsBoolean() || job.cancelled.get(),
                                    () -> hasLivePermission(job), commit,
                                    completed -> reportProgress(job, completed));
                        } catch (IOException failure) {
                            throw new SQLException("failed to write the incident bundle", failure);
                        }
                    }, JOB_TIMEOUT_MS);
            job.handle = handle;
            handle.future().whenComplete((result, failure) -> completeExport(job, result, failure));
            return id;
        } catch (RuntimeException failure) {
            JOBS.remove(id);
            ACTIVE_JOBS.decrementAndGet();
            throw failure;
        }
    }

    static String submitVerification(CommandSourceStack source, String filename, Path exportDirectory) {
        int active = ACTIVE_JOBS.incrementAndGet();
        if (active > MAX_ACTIVE_JOBS) {
            ACTIVE_JOBS.decrementAndGet();
            throw new RejectedExecutionException("the export job limit is full");
        }
        MinecraftServer server = source.getServer();
        String id = Long.toString(NEXT_ID.incrementAndGet(), 36).toUpperCase(Locale.ROOT);
        Job job = new Job(id, source, server, List.of(ItemGraphPermissions.EXPORT, ItemGraphPermissions.AUDIT));
        JOBS.put(id, job);
        try {
            QueryDispatcher.CancellableDataHandle<IncidentBundleService.VerificationResult> handle =
                    QueryDispatcher.submitCancellableTask(cancelled ->
                            IncidentBundleService.verify(exportDirectory, filename,
                                    () -> cancelled.getAsBoolean() || job.cancelled.get()
                                            || Thread.currentThread().isInterrupted()), JOB_TIMEOUT_MS);
            job.handle = handle;
            handle.future().whenComplete((result, failure) -> completeVerification(job, result, failure));
            return id;
        } catch (RuntimeException failure) {
            JOBS.remove(id);
            ACTIVE_JOBS.decrementAndGet();
            throw failure;
        }
    }

    static boolean cancel(CommandSourceStack source, String requestedId) {
        Job job = JOBS.get(requestedId.toUpperCase(Locale.ROOT));
        if (job == null || job.handle == null) {
            source.sendFailure(message("export.no_such_job", "[ItemGraph] No active export job has that ID."));
            return false;
        }
        if (!isAuthorizedToCancel(source, job.ownerId)) {
            source.sendFailure(message("export.cancel_denied",
                    "[ItemGraph] Only the job owner or a holder of itemgraph.export.full can cancel it."));
            return false;
        }
        synchronized (job) {
            if (job.cancelled.get() || !job.handle.cancel()) {
                source.sendFailure(message("export.already_completing", "[ItemGraph] That job is already completing."));
                return false;
            }
            job.cancelled.set(true);
        }
        CommandReplies.send(source, () -> message("export.cancel_requested",
                "[ItemGraph] Cancellation requested for export job {0}.", job.id));
        return true;
    }

    static boolean isAuthorizedToCancel(CommandSourceStack source, UUID ownerId) {
        Entity actor = source.getEntity();
        UUID actorId = actor instanceof ServerPlayer player ? player.getUUID() : null;
        return ItemGraphPermissions.canUse(source, ItemGraphPermissions.EXPORT_FULL) || actorId != null && actorId.equals(ownerId);
    }

    static boolean requiresElevatedAuthorization(IncidentBundleService.RedactionProfile profile,
                                                  AuditLookupFilters filters) {
        return requiredPermissions(profile, filters).size() > 2;
    }

    /** Every node that must still be granted when the bundle is committed and reported. */
    static List<String> requiredPermissions(IncidentBundleService.RedactionProfile profile,
                                            AuditLookupFilters filters) {
        List<String> nodes = new ArrayList<>(List.of(ItemGraphPermissions.EXPORT, ItemGraphPermissions.AUDIT));
        if (profile == IncidentBundleService.RedactionProfile.FULL) {
            nodes.add(ItemGraphPermissions.EXPORT_FULL);
        }
        if (filters != null && !filters.itemPredicates().isEmpty()) {
            nodes.add(ItemGraphPermissions.METADATA);
        }
        return List.copyOf(nodes);
    }

    private static boolean hasLivePermission(Job job) {
        if (job.ownerId == null) {
            return false;
        }
        return checkOnServerThread(job.server::execute,
                () -> Thread.currentThread() == job.server.getRunningThread(),
                () -> hasLivePermissionOnServerThread(job), PERMISSION_CHECK_TIMEOUT_MS);
    }

    private static boolean hasLivePermissionOnServerThread(Job job) {
        if (Thread.currentThread() != job.server.getRunningThread()) {
            return false;
        }
        if (job.ownerId == null) {
            return QueryDispatcher.authorizedFor(job.source, job.requiredPermissions);
        }
        ServerPlayer onlinePlayer = job.server.getPlayerList().getPlayer(job.ownerId);
        return onlinePlayer != null
                && QueryDispatcher.authorizedFor(onlinePlayer.createCommandSourceStack(), job.requiredPermissions);
    }

    private static boolean canDeliverJobMessage(Job job) {
        return Thread.currentThread() == job.server.getRunningThread()
                && QueryDispatcher.canStillReport(job.source, job.server)
                && hasLivePermissionOnServerThread(job);
    }

    static void enqueueIfAuthorized(Executor serverExecutor, java.util.function.BooleanSupplier authorized,
                                    Runnable delivery) {
        serverExecutor.execute(() -> {
            if (authorized.getAsBoolean()) {
                delivery.run();
            }
        });
    }

    static boolean checkOnServerThread(Executor serverExecutor,
                                       java.util.function.BooleanSupplier isServerThread,
                                       java.util.function.BooleanSupplier check, long timeoutMillis) {
        if (serverExecutor == null || isServerThread == null || check == null || timeoutMillis < 1) {
            return false;
        }
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        try {
            serverExecutor.execute(() -> {
                try {
                    if (!isServerThread.getAsBoolean()) {
                        result.complete(false);
                        return;
                    }
                    result.complete(check.getAsBoolean());
                } catch (RuntimeException failure) {
                    result.completeExceptionally(failure);
                }
            });
        } catch (RuntimeException unavailable) {
            return false;
        }
        try {
            return result.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException unavailable) {
            result.cancel(false);
            return false;
        }
    }

    private static void reportProgress(Job job, int completedRecords) {
        enqueueIfAuthorized(job.server::execute,
                () -> !job.cancelled.get() && canDeliverJobMessage(job),
                () -> CommandReplies.send(job.source, () -> message("export.progress",
                        "[ItemGraph] Export job {0} processed {1} records.", job.id, completedRecords)));
    }

    private static void completeExport(Job job, IncidentBundleService.ExportResult result, Throwable failure) {
        finish(job, () -> {
            if (failure != null) {
                reportFailure(job, "Export failed", failure);
            } else {
                CommandReplies.send(job.source, () -> message("export.complete",
                        "[ItemGraph] Export job {0} wrote {1} observed records and {2} linked inferred edges to {3}; final SHA-256 {4}.",
                        job.id, result.evidenceCount(), result.inferredEdgeCount(), result.filename(),
                        result.finalHash()));
            }
        });
    }

    private static void completeVerification(Job job, IncidentBundleService.VerificationResult result,
                                             Throwable failure) {
        finish(job, () -> {
            if (failure != null) {
                reportFailure(job, "Verification failed", failure);
            } else if (result.valid()) {
                CommandReplies.send(job.source, () -> message("export.verified",
                        "[ItemGraph] Bundle verified: {0} records; final SHA-256 {1}.",
                        result.recordCount(), result.finalHash()));
            } else {
                job.source.sendFailure(message("export.verification_failed",
                        "[ItemGraph] Bundle verification failed: {0}", result.message()));
            }
        });
    }

    private static void reportFailure(Job job, String prefix, Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && (cause instanceof java.util.concurrent.CompletionException
                || cause instanceof java.util.concurrent.ExecutionException)) {
            cause = cause.getCause();
        }
        if (job.cancelled.get()) {
            CommandReplies.send(job.source, () -> message("export.cancelled",
                    "[ItemGraph] Export job {0} cancelled.", job.id));
        } else {
            LOGGER.warn("{} for incident job {}: {}", prefix, job.id, cause.toString());
            job.source.sendFailure(message("export.job_failed",
                    "[ItemGraph] Export job {0} failed: {1}", job.id, safeMessage(cause)));
        }
    }

    private static Component message(String key, String english, Object... arguments) {
        return Component.literal(ItemGraphLanguage.text(key, english, arguments));
    }

    private static String safeMessage(Throwable failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            return "an internal error occurred; inspect the server log";
        }
        return message.length() <= 256 ? message : message.substring(0, 256);
    }

    private static void finish(Job job, Runnable delivery) {
        JOBS.remove(job.id);
        ACTIVE_JOBS.decrementAndGet();
        enqueueIfAuthorized(job.server::execute, () -> canDeliverJobMessage(job), delivery);
    }

    private static final class Job {
        private final String id;
        private final CommandSourceStack source;
        private final MinecraftServer server;
        private final UUID ownerId;
        private final List<String> requiredPermissions;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private volatile QueryDispatcher.CancellableDataHandle<?> handle;

        private Job(String id, CommandSourceStack source, MinecraftServer server,
                    List<String> requiredPermissions) {
            this.id = id;
            this.source = source;
            this.server = server;
            this.ownerId = source.getEntity() instanceof ServerPlayer player ? player.getUUID() : null;
            this.requiredPermissions = requiredPermissions;
        }
    }
}
