package io.mikaple.crythst.shader.compile;

import io.mikaple.crythst.shader.CrythstShader;
import io.mikaple.crythst.shader.cache.HashUtil;
import io.mikaple.crythst.shader.cache.ShaderDiskCache;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderProgram;
import io.mikaple.crythst.shader.pack.ShaderProperties;

import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Process-wide asynchronous shader pack compiler.
 *
 * <p>Only one pack compilation is tracked at a time. Starting a new pack (or
 * forcing a recompile) cancels the previous task cooperatively between
 * stages; its future completes with a {@link CompiledShaderPack} whose
 * {@link CompiledShaderPack#cancelled()} flag is set. Listener callbacks are
 * always invoked without holding the internal lock.</p>
 */
public final class AsyncShaderCompiler {
    public enum State { IDLE, RUNNING, DONE, FAILED, CANCELLED }

    @FunctionalInterface
    public interface StateListener {
        void onStatusChanged(CompileStatus status);
    }

    /** Immutable snapshot of the compiler state. */
    public static final class CompileStatus {
        private final String packId;
        private final String packName;
        private final State state;
        private final int totalStages;
        private final int completedStages;
        private final int cachedStages;
        private final int compiledStages;
        private final int failedStages;
        private final String currentProgram;
        private final String currentStage;
        private final String lastError;
        private final long startTimeMillis;
        private final long endTimeMillis;

        public CompileStatus(String packId, String packName, State state, int totalStages,
                             int completedStages, int cachedStages, int compiledStages,
                             int failedStages, String currentProgram, String currentStage,
                             String lastError, long startTimeMillis, long endTimeMillis) {
            this.packId = packId == null ? "" : packId;
            this.packName = packName == null ? "" : packName;
            this.state = state == null ? State.IDLE : state;
            this.totalStages = Math.max(0, totalStages);
            this.completedStages = Math.max(0, completedStages);
            this.cachedStages = Math.max(0, cachedStages);
            this.compiledStages = Math.max(0, compiledStages);
            this.failedStages = Math.max(0, failedStages);
            this.currentProgram = currentProgram;
            this.currentStage = currentStage;
            this.lastError = lastError;
            this.startTimeMillis = startTimeMillis;
            this.endTimeMillis = endTimeMillis;
        }

        public static CompileStatus idle() {
            return new CompileStatus("", "", State.IDLE, 0, 0, 0, 0, 0,
                    null, null, null, 0L, 0L);
        }

        public String packId() {
            return packId;
        }

        public String packName() {
            return packName;
        }

        public State state() {
            return state;
        }

        public int totalStages() {
            return totalStages;
        }

        public int completedStages() {
            return completedStages;
        }

        public int cachedStages() {
            return cachedStages;
        }

        public int compiledStages() {
            return compiledStages;
        }

        public int failedStages() {
            return failedStages;
        }

        public String currentProgram() {
            return currentProgram;
        }

        public String currentStage() {
            return currentStage;
        }

        public String lastError() {
            return lastError;
        }

        public long startTimeMillis() {
            return startTimeMillis;
        }

        public long endTimeMillis() {
            return endTimeMillis;
        }

        /** Progress in {@code [0, 1]}; 0 while the total is unknown. */
        public double progress() {
            return totalStages <= 0 ? 0.0 : Math.min(1.0, (double) completedStages / totalStages);
        }

        public boolean isRunning() {
            return state == State.RUNNING;
        }

        public boolean isTerminal() {
            return state == State.DONE || state == State.FAILED || state == State.CANCELLED;
        }

        @Override
        public String toString() {
            return "CompileStatus[" + packId + " " + state + " " + completedStages
                    + "/" + totalStages + " cached=" + cachedStages + " compiled="
                    + compiledStages + " failed=" + failedStages + "]";
        }
    }

    private static final AsyncShaderCompiler INSTANCE = new AsyncShaderCompiler();
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);

    private final Object lock = new Object();
    private final CopyOnWriteArrayList<StateListener> listeners = new CopyOnWriteArrayList<>();

    private volatile CompileStatus status = CompileStatus.idle();
    private volatile CompiledShaderPack latestResult;
    private final Map<String, CompileStatus> statusByPack = new LinkedHashMap<>();

    private ExecutorService executor;
    private int executorThreads;
    private long generation;
    private CancellationToken activeToken;
    private String activePackId = "";
    private String activeFingerprint = "";
    private CompletableFuture<CompiledShaderPack> currentFuture;
    private String lastFingerprint = "";
    private CompiledShaderPack lastResult;

    private AsyncShaderCompiler() {
    }

    public static AsyncShaderCompiler get() {
        return INSTANCE;
    }

    // ---- Public API ------------------------------------------------------

    /**
     * Starts (or joins) an asynchronous compilation of {@code pack}.
     *
     * @param force when {@code true} ignores both an in-flight compilation of
     *              the same pack and any completed result, forcing a rebuild
     * @return a future completing with the pack result (never exceptionally
     *         for shader compile errors; those are reported in the result and
     *         status)
     */
    public CompletableFuture<CompiledShaderPack> compileAsync(ShaderPack pack, ShaderConfig config,
                                                             boolean force) {
        Objects.requireNonNull(pack, "pack");
        Objects.requireNonNull(config, "config");
        String fingerprint = fingerprint(pack, config);
        CompileStatus running = null;
        CompletableFuture<CompiledShaderPack> future = null;
        CompletableFuture<CompiledShaderPack> failedFuture = null;
        CompileStatus failedStatus = null;
        CancellationToken token;
        long myGen;
        ExecutorService pool = null;

        synchronized (lock) {
            if (!force && currentFuture != null && !currentFuture.isDone()
                    && status.state() == State.RUNNING
                    && pack.id().equals(activePackId)
                    && fingerprint.equals(activeFingerprint)) {
                return currentFuture;
            }
            if (!force && status.state() == State.DONE && lastResult != null
                    && pack.id().equals(lastResult.packId())
                    && lastResult.success() && fingerprint.equals(lastFingerprint)) {
                return CompletableFuture.completedFuture(lastResult);
            }
            if (activeToken != null) {
                activeToken.cancel();
            }
            generation++;
            myGen = generation;
            token = new CancellationToken();
            activeToken = token;
            activePackId = pack.id();
            activeFingerprint = fingerprint;
            long now = System.currentTimeMillis();
            running = new CompileStatus(pack.id(), pack.name(), State.RUNNING,
                    countSupportedStages(pack), 0, 0, 0, 0, null, null, null, now, 0L);
            status = running;
            statusByPack.put(pack.id(), running);
            future = new CompletableFuture<>();
            currentFuture = future;
            try {
                ensureExecutorLocked(config);
                pool = executor;
            } catch (RuntimeException error) {
                failedStatus = new CompileStatus(pack.id(), pack.name(), State.FAILED,
                        running.totalStages(), 0, 0, 0, 0, null, null,
                        describe(error), now, System.currentTimeMillis());
                status = failedStatus;
                statusByPack.put(pack.id(), failedStatus);
                activeToken = null;
                future.completeExceptionally(error);
                failedFuture = future;
            }
        }
        if (failedFuture != null) {
            emit(failedStatus);
            return failedFuture;
        }
        emit(running);

        final CompletableFuture<CompiledShaderPack> taskFuture = future;
        final CancellationToken taskToken = token;
        final long taskGen = myGen;
        boolean superseded;
        synchronized (lock) {
            superseded = generation != taskGen || taskToken.isCancelled() || pool.isShutdown();
        }
        if (superseded) {
            taskFuture.complete(cancelledResult(pack, null));
            return taskFuture;
        }
        try {
            pool.execute(() -> runCompile(pack, config, taskToken, taskGen, fingerprint, taskFuture));
        } catch (RejectedExecutionException error) {
            CompileStatus failed;
            synchronized (lock) {
                if (generation == myGen) {
                    activeToken = null;
                    CompileStatus previous = status;
                    failed = new CompileStatus(pack.id(), pack.name(), State.FAILED,
                            previous.totalStages(), previous.completedStages(),
                            previous.cachedStages(), previous.compiledStages(),
                            previous.failedStages(), null, null, describe(error),
                            previous.startTimeMillis() > 0 ? previous.startTimeMillis()
                                    : System.currentTimeMillis(),
                            System.currentTimeMillis());
                    status = failed;
                    statusByPack.put(pack.id(), failed);
                } else {
                    failed = null;
                }
            }
            if (failed != null) {
                emit(failed);
            }
            future.completeExceptionally(error);
        }
        return future;
    }

    public CompileStatus currentStatus() {
        return status;
    }

    /** Latest status snapshot recorded for one pack id (or idle). */
    public synchronized CompileStatus statusForPack(String packId) {
        if (packId == null || packId.isEmpty()) {
            return CompileStatus.idle();
        }
        CompileStatus status = statusByPack.get(packId);
        return status == null ? CompileStatus.idle() : status;
    }

    public CompiledShaderPack latestResult() {
        return latestResult;
    }

    public boolean isRunning() {
        return status.state() == State.RUNNING;
    }

    /** Requests cancellation of the active compilation. */
    public void cancel() {
        CompileStatus cancelled = null;
        synchronized (lock) {
            if (status.state() != State.RUNNING) {
                return;
            }
            if (activeToken != null) {
                activeToken.cancel();
            }
            generation++;
            CompileStatus previous = status;
            long now = System.currentTimeMillis();
            cancelled = new CompileStatus(previous.packId(), previous.packName(), State.CANCELLED,
                    previous.totalStages(), previous.completedStages(), previous.cachedStages(),
                    previous.compiledStages(), previous.failedStages(), null, null,
                    previous.lastError(), previous.startTimeMillis(), now);
            status = cancelled;
            statusByPack.put(previous.packId(), cancelled);
            activeToken = null;
        }
        emit(cancelled);
    }

    public void addListener(StateListener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(StateListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    /** Cancels any active work and shuts down the worker pool. */
    public void shutdown() {
        CompileStatus cancelled = null;
        ExecutorService pool;
        synchronized (lock) {
            if (activeToken != null) {
                activeToken.cancel();
            }
            generation++;
            if (status.state() == State.RUNNING) {
                CompileStatus previous = status;
                cancelled = new CompileStatus(previous.packId(), previous.packName(),
                        State.CANCELLED, previous.totalStages(), previous.completedStages(),
                        previous.cachedStages(), previous.compiledStages(),
                        previous.failedStages(), null, null, previous.lastError(),
                        previous.startTimeMillis(), System.currentTimeMillis());
                status = cancelled;
                statusByPack.put(previous.packId(), cancelled);
            }
            activeToken = null;
            pool = executor;
            executor = null;
            executorThreads = 0;
        }
        if (cancelled != null) {
            emit(cancelled);
        }
        if (pool != null) {
            pool.shutdown();
            try {
                if (!pool.awaitTermination(2, TimeUnit.SECONDS)) {
                    pool.shutdownNow();
                }
            } catch (InterruptedException interrupted) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    // ---- Fingerprint -----------------------------------------------------

    /**
     * Stable fingerprint of everything that can affect compilation output:
     * compiler/metadata version, pack format/id, selected pack and every pack
     * option value (sorted by name).
     */
    public static String fingerprint(ShaderPack pack, ShaderConfig config) {
        StringBuilder text = new StringBuilder();
        text.append("compiler=").append(ShaderCompilerVersion.VERSION).append('\n');
        text.append("metadata=").append(StageMetadata.SCHEMA_VERSION).append('\n');
        text.append("format=").append(pack.format() == null ? "" : pack.format().name()).append('\n');
        text.append("pack=").append(pack.id()).append('\n');
        String selected = config == null || config.selectedPack == null ? "" : config.selectedPack;
        text.append("selected=").append(selected).append('\n');
        TreeMap<String, String> options = new TreeMap<>();
        if (pack.properties() != null) {
            for (ShaderProperties.ShaderOption option : pack.properties().options()) {
                String value = config == null
                        ? option.defaultValue()
                        : config.option(pack.id(), option.name(), option.defaultValue());
                options.put(option.name(), value == null ? "" : value);
            }
        }
        for (Map.Entry<String, String> entry : options.entrySet()) {
            text.append("option.").append(entry.getKey()).append('=')
                    .append(entry.getValue()).append('\n');
        }
        return HashUtil.sha256Hex(text.toString());
    }

    private static int countSupportedStages(ShaderPack pack) {
        int count = 0;
        for (ShaderProgram program : pack.supportedPrograms()) {
            for (ProgramStage stage : program.sourceFiles().keySet()) {
                if (stage.supportedByVulkanBackend()) {
                    count++;
                }
            }
        }
        return count;
    }

    // ---- Worker ----------------------------------------------------------

    private void publishProgress(ShaderPack pack, long myGen, CancellationToken token,
                                 StageProgress progress) {
        CompileStatus snapshot;
        synchronized (lock) {
            if (generation != myGen || token.isCancelled() || status.state() != State.RUNNING) {
                return;
            }
            CompileStatus previous = status;
            snapshot = new CompileStatus(pack.id(), pack.name(), State.RUNNING,
                    progress.totalStages(), progress.completedStages(), progress.cachedStages(),
                    progress.compiledStages(), progress.failedStages(), progress.currentProgram(),
                    progress.currentStage(),
                    progress.error() != null ? progress.error() : previous.lastError(),
                    previous.startTimeMillis(), 0L);
            status = snapshot;
            statusByPack.put(pack.id(), snapshot);
        }
        emit(snapshot);
    }

    private void runCompile(ShaderPack pack, ShaderConfig config, CancellationToken token,
                            long myGen, String fingerprint,
                            CompletableFuture<CompiledShaderPack> future) {
        CompiledShaderPack result;
        try {
            ShaderCompiler compiler = new ShaderCompiler(config,
                    new ShaderDiskCache(config.cacheDirectory()));
            result = compiler.compilePack(pack,
                    () -> token.isCancelled() || Thread.currentThread().isInterrupted(),
                    progress -> publishProgress(pack, myGen, token, progress));
        } catch (Throwable failure) {
            CrythstShader.LOGGER.warn("Shader pack {} compilation crashed", pack.id(), failure);
            CompileError error = new CompileError("", null, "", -1, describe(failure));
            result = new CompiledShaderPack(pack.id(), pack, List.of(), List.of(error),
                    0, 0, 0, 1, 0L, false);
        }

        CompileStatus toEmit = null;
        CompiledShaderPack completed;
        synchronized (lock) {
            boolean stale = generation != myGen || token.isCancelled();
            if (stale) {
                completed = result.cancelled() ? result : cancelledResult(pack, result);
                if (generation == myGen && status.state() == State.RUNNING) {
                    CompileStatus previous = status;
                    long now = System.currentTimeMillis();
                    toEmit = new CompileStatus(pack.id(), pack.name(), State.CANCELLED,
                            previous.totalStages(), previous.completedStages(),
                            previous.cachedStages(), previous.compiledStages(),
                            previous.failedStages(), null, null, previous.lastError(),
                            previous.startTimeMillis(), now);
                    status = toEmit;
                    statusByPack.put(pack.id(), toEmit);
                    activeToken = null;
                }
            } else {
                State finalState = result.failedStages() == 0 ? State.DONE : State.FAILED;
                CompileStatus previous = status;
                String firstError = result.errors().isEmpty()
                        ? null : result.errors().getFirst().describe();
                long start = previous.startTimeMillis() > 0
                        ? previous.startTimeMillis() : System.currentTimeMillis();
                long end = System.currentTimeMillis();
                toEmit = new CompileStatus(pack.id(), pack.name(), finalState,
                        result.totalStages(), result.totalStages(), result.cachedStages(),
                        result.compiledStages(), result.failedStages(),
                        null, null, firstError, start, end);
                status = toEmit;
                statusByPack.put(pack.id(), toEmit);
                latestResult = result;
                lastResult = result;
                lastFingerprint = fingerprint;
                activeToken = null;
                completed = result;
            }
        }
        if (toEmit != null) {
            emit(toEmit);
        }
        future.complete(completed);
        if (toEmit != null && toEmit.state() == State.DONE) {
            CrythstShader.LOGGER.info("Async shader compile done: {}", toEmit);
        } else if (toEmit != null && toEmit.state() == State.FAILED) {
            CrythstShader.LOGGER.warn("Async shader compile finished with errors: {}",
                    toEmit.lastError());
        }
    }

    private static CompiledShaderPack cancelledResult(ShaderPack pack, CompiledShaderPack partial) {
        if (pack == null) {
            return new CompiledShaderPack("", null, List.of(), List.of(), 0, 0, 0, 0, 0L, true);
        }
        if (partial == null) {
            return new CompiledShaderPack(pack.id(), pack, List.of(), List.of(),
                    countSupportedStages(pack), 0, 0, 0, 0L, true);
        }
        return new CompiledShaderPack(pack.id(), pack, partial.programs(), partial.errors(),
                partial.totalStages(), partial.cachedStages(), partial.compiledStages(),
                partial.failedStages(), partial.totalMillis(), true);
    }

    private void ensureExecutorLocked(ShaderConfig config) {
        int requested = config.maxCompileThreads > 0
                ? config.maxCompileThreads
                : Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
        if (executor != null && !executor.isShutdown() && executorThreads == requested) {
            return;
        }
        if (executor != null) {
            executor.shutdown();
        }
        executorThreads = requested;
        executor = Executors.newFixedThreadPool(requested, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable,
                        "Crythst-Shader-Compiler-" + THREAD_COUNTER.getAndIncrement());
                thread.setDaemon(true);
                return thread;
            }
        });
    }

    private static String describe(Throwable failure) {
        if (failure == null) {
            return "unknown error";
        }
        String message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    private void emit(CompileStatus snapshot) {
        if (snapshot == null) {
            return;
        }
        for (StateListener listener : listeners) {
            try {
                listener.onStatusChanged(snapshot);
            } catch (Throwable failure) {
                CrythstShader.LOGGER.warn("Shader compiler status listener failed", failure);
            }
        }
    }

    private static final class CancellationToken {
        private volatile boolean cancelled;

        void cancel() {
            cancelled = true;
        }

        boolean isCancelled() {
            return cancelled;
        }
    }
}
