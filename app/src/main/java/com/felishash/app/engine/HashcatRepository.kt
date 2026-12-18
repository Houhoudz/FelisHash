package com.felishash.app.engine

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

class HashcatRepository(private val appContext: Context) {
    val assets = HashcatAssetManager(appContext)
    val runner = HashcatProcessRunner(appContext, assets)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null
    private val lineSeq = AtomicLong(1L)

    private val _assetsReady = MutableStateFlow(false)
    val assetsReady: StateFlow<Boolean> = _assetsReady.asStateFlow()

    private val _modes = MutableStateFlow<List<HashMode>>(emptyList())
    val modes: StateFlow<List<HashMode>> = _modes.asStateFlow()

    private val _devices = MutableStateFlow<List<ComputeDevice>>(emptyList())
    val devices: StateFlow<List<ComputeDevice>> = _devices.asStateFlow()

    private val _deviceProbeDone = MutableStateFlow(false)
    val deviceProbeDone: StateFlow<Boolean> = _deviceProbeDone.asStateFlow()

    private val _wordlists = MutableStateFlow<List<BundledPresetFile>>(emptyList())
    val wordlists: StateFlow<List<BundledPresetFile>> = _wordlists.asStateFlow()

    private val _rules = MutableStateFlow<List<BundledPresetFile>>(emptyList())
    val rules: StateFlow<List<BundledPresetFile>> = _rules.asStateFlow()

    private val _masks = MutableStateFlow<List<BundledPresetFile>>(emptyList())
    val masks: StateFlow<List<BundledPresetFile>> = _masks.asStateFlow()

    private val _config = MutableStateFlow(AttackConfig())
    val config: StateFlow<AttackConfig> = _config.asStateFlow()

    private val _hashGuesses = MutableStateFlow<List<HashGuess>>(emptyList())
    val hashGuesses: StateFlow<List<HashGuess>> = _hashGuesses.asStateFlow()

    private val _sessionState = MutableStateFlow(SessionState.IDLE)
    val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    private val _telemetry = MutableStateFlow(LiveTelemetry())
    val telemetry: StateFlow<LiveTelemetry> = _telemetry.asStateFlow()

    private val _crackedThisRun = MutableStateFlow<List<CrackedEntry>>(emptyList())
    val crackedThisRun: StateFlow<List<CrackedEntry>> = _crackedThisRun.asStateFlow()

    private val _potfileEntries = MutableStateFlow<List<CrackedEntry>>(emptyList())
    val potfileEntries: StateFlow<List<CrackedEntry>> = _potfileEntries.asStateFlow()

    private val _benchmarks = MutableStateFlow<List<BenchmarkResult>>(emptyList())
    val benchmarks: StateFlow<List<BenchmarkResult>> = _benchmarks.asStateFlow()

    private val _isBenchmarking = MutableStateFlow(false)
    val isBenchmarking: StateFlow<Boolean> = _isBenchmarking.asStateFlow()

    private val _logs = MutableStateFlow<List<ConsoleLine>>(emptyList())
    val logs: StateFlow<List<ConsoleLine>> = _logs.asStateFlow()

    private val _kernelCacheBytes = MutableStateFlow(0L)
    val kernelCacheBytes: StateFlow<Long> = _kernelCacheBytes.asStateFlow()

    init {
        bootstrap()
    }

    fun bootstrap() {
        scope.launch {
            appendLog("FelisHash initializing native OpenCL & arm64-v8a runtime...", LogLevel.INFO)
            runCatching {
                val loadedModes = HashModeCatalog.loadModes(appContext)
                _modes.value = loadedModes
                assets.ensureAssetsExtracted { status ->
                    appendLog(status, LogLevel.INFO)
                }
                refreshPresetFiles()
                refreshPotfile()
                refreshCacheStats()
                _assetsReady.value = true

                if (_config.value.targetHashes.isBlank()) {
                    val md5Sample = loadedModes.firstOrNull { it.id == 0 }?.stHash ?: "8743b52063cd84097a65d1633f5c74f5"
                    updateHashes(md5Sample)
                }
                probeHardware()
            }.onFailure { err ->
                appendLog("Bootstrap error: ${err.message}", LogLevel.ERROR)
                _deviceProbeDone.value = true
            }
        }
    }

    fun probeHardware() {
        scope.launch {
            _deviceProbeDone.value = false
            appendLog("Probing OpenCL compute devices (-I)...", LogLevel.CMD)
            runCatching {
                val (devs, rawLines) = runner.queryDevices()
                _devices.value = devs
                if (devs.isEmpty()) {
                    appendLog("No OpenCL devices enumerated. Check driver compatibility or logs.", LogLevel.WARN)
                    rawLines.take(25).forEach { line ->
                        if (line.isNotBlank()) appendLog(line, LogLevel.INFO)
                    }
                } else {
                    devs.forEach { d ->
                        appendLog("GPU/Device #${d.id}: ${d.name} (${d.type}, ${d.version})", LogLevel.INFO)
                    }
                }
            }.onFailure { err ->
                appendLog("OpenCL probe failed: ${err.message}", LogLevel.ERROR)
            }
            _deviceProbeDone.value = true
        }
    }

    fun updateConfig(transform: (AttackConfig) -> AttackConfig) {
        _config.update(transform)
    }

    fun updateHashes(text: String) {
        _config.update { it.copy(targetHashes = text) }
        _hashGuesses.value = HashModeCatalog.detectLikelyModes(text)
    }

    fun selectMode(mode: HashMode) {
        _config.update { it.copy(modeId = mode.id) }
    }

    fun loadSelfTestHashForSelectedMode() {
        val selected = _modes.value.firstOrNull { it.id == _config.value.modeId } ?: return
        if (selected.stHash.isNotBlank()) {
            updateHashes(selected.stHash)
            appendLog("Loaded built-in sample for mode -m ${selected.id} (${selected.name})", LogLevel.INFO)
        }
    }

    fun importWordlist(uri: Uri) {
        scope.launch {
            runCatching {
                val imported = assets.importUserFile(uri, assets.wordlistsDir, "wordlist.txt")
                refreshPresetFiles()
                _config.update {
                    it.copy(
                        wordlistPath = imported.path,
                        wordlistDisplayName = imported.name
                    )
                }
                appendLog("Imported wordlist: ${imported.name} (${imported.sizeBytes / 1024} KB)", LogLevel.INFO)
            }.onFailure { err ->
                appendLog("Failed to import wordlist: ${err.message}", LogLevel.ERROR)
            }
        }
    }

    fun importSecondWordlist(uri: Uri) {
        scope.launch {
            runCatching {
                val imported = assets.importUserFile(uri, assets.wordlistsDir, "wordlist2.txt")
                refreshPresetFiles()
                _config.update {
                    it.copy(
                        secondWordlistPath = imported.path,
                        secondWordlistDisplayName = imported.name
                    )
                }
                appendLog("Imported second wordlist: ${imported.name}", LogLevel.INFO)
            }.onFailure { err ->
                appendLog("Failed to import second wordlist: ${err.message}", LogLevel.ERROR)
            }
        }
    }

    fun importRuleFile(uri: Uri) {
        scope.launch {
            runCatching {
                val rulesDir = java.io.File(assets.sharedDir, "rules")
                val imported = assets.importUserFile(uri, rulesDir, "custom.rule")
                refreshPresetFiles()
                _config.update {
                    it.copy(
                        rulePath = imported.path,
                        ruleDisplayName = imported.name
                    )
                }
                appendLog("Imported rule: ${imported.name}", LogLevel.INFO)
            }.onFailure { err ->
                appendLog("Failed to import rule: ${err.message}", LogLevel.ERROR)
            }
        }
    }

    fun importHashFile(uri: Uri) {
        scope.launch {
            runCatching {
                val imported = assets.importUserFile(uri, assets.workDir, "hashes.txt")
                val preview = java.io.File(imported.path).readLines().take(2000).joinToString("\n")
                updateHashes(preview)
                appendLog("Loaded ${preview.lines().count { it.isNotBlank() }} hash line(s) from ${imported.name}", LogLevel.INFO)
            }.onFailure { err ->
                appendLog("Failed to load hash file: ${err.message}", LogLevel.ERROR)
            }
        }
    }

    fun startAttack() {
        if (activeJob?.isActive == true) return
        val cfg = _config.value
        if (cfg.targetHashes.isBlank()) {
            appendLog("Enter at least one target hash before launching.", LogLevel.WARN)
            return
        }

        _crackedThisRun.value = emptyList()
        _telemetry.value = LiveTelemetry(startedAtMs = System.currentTimeMillis(), statusText = "Starting")
        _sessionState.value = SessionState.STARTING

        runCatching { CrackingService.start(appContext) }

        activeJob = scope.launch {
            runner.runAttack(
                config = cfg,
                callbacks = object : HashcatCallbacks {
                    override fun onTelemetry(telemetry: LiveTelemetry) {
                        _telemetry.value = telemetry
                        _sessionState.value = when (telemetry.statusCode) {
                            4 -> SessionState.PAUSED
                            else -> SessionState.RUNNING
                        }
                    }

                    override fun onCracked(entry: CrackedEntry) {
                        _crackedThisRun.update { existing ->
                            if (existing.any { it.hash == entry.hash && it.plaintext == entry.plaintext }) existing
                            else listOf(entry) + existing
                        }
                    }

                    override fun onLog(line: String, level: LogLevel) {
                        appendLog(line, level)
                    }

                    override fun onFinished(exitCode: Int, wasCancelled: Boolean) {
                        runCatching { refreshPotfile() }
                        refreshCacheStats()
                        _sessionState.value = when {
                            wasCancelled -> SessionState.STOPPED
                            exitCode == 0 -> SessionState.COMPLETED
                            exitCode == 1 -> SessionState.EXHAUSTED
                            else -> SessionState.ERROR
                        }
                        val note = when {
                            wasCancelled -> "Session stopped by user."
                            exitCode == 0 -> "Attack finished cleanly (exit 0)."
                            exitCode == 1 -> "Keyspace exhausted (exit 1)."
                            else -> "Hashcat exited with code $exitCode."
                        }
                        appendLog(note, if (exitCode <= 1 || wasCancelled) LogLevel.INFO else LogLevel.ERROR)
                    }
                }
            )
        }
    }

    fun togglePause() {
        val current = _sessionState.value
        if (current == SessionState.RUNNING) {
            runner.sendPauseToggle()
            _sessionState.value = SessionState.PAUSED
            appendLog("Sent pause command ('p') to engine.", LogLevel.INFO)
        } else if (current == SessionState.PAUSED) {
            runner.sendResume()
            _sessionState.value = SessionState.RUNNING
            appendLog("Sent resume command ('r') to engine.", LogLevel.INFO)
        }
    }

    fun stopJob() {
        if (_sessionState.value in listOf(SessionState.STARTING, SessionState.RUNNING, SessionState.PAUSED, SessionState.PREPARING_ASSETS) || _isBenchmarking.value) {
            runner.stopActive()
            _sessionState.value = SessionState.STOPPED
            _isBenchmarking.value = false
            appendLog("Stopping active hashcat process...", LogLevel.WARN)
        }
    }

    fun runBenchmarkSuite(modeIds: List<Int>) {
        if (activeJob?.isActive == true || _isBenchmarking.value) return
        _isBenchmarking.value = true
        _benchmarks.value = emptyList()
        val cfg = _config.value

        activeJob = scope.launch {
            runCatching {
                runner.runBenchmark(
                    modeIds = modeIds,
                    optimizedKernel = cfg.optimizedKernel,
                    backend = cfg.backend,
                    onLog = { line, level -> appendLog(line, level) },
                    onResult = { res ->
                        _benchmarks.update { list ->
                            list.filterNot { it.modeId == res.modeId } + res
                        }
                    }
                )
            }.onFailure { err ->
                appendLog("Benchmark failed: ${err.message}", LogLevel.ERROR)
            }
            refreshCacheStats()
            _isBenchmarking.value = false
        }
    }

    fun commandPreview(): String {
        val cfg = _config.value
        val targetsPath = java.io.File(assets.workDir, "targets.txt").absolutePath
        return runner.formatCommandPreview(runner.buildAttackCommand(cfg, targetsPath))
    }

    fun clearPotfile() {
        runCatching {
            assets.clearPotfile()
            refreshPotfile()
        }
        appendLog("Cleared hashcat.potfile", LogLevel.INFO)
    }

    fun clearKernelCache() {
        val freed = assets.clearKernelCache()
        refreshCacheStats()
        appendLog("Cleared OpenCL kernel cache (${freed / 1024} KB freed)", LogLevel.INFO)
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun refreshPotfile() {
        runCatching {
            _potfileEntries.value = assets.readPotfileEntries()
        }.onFailure { err ->
            appendLog("Potfile read failed: ${err.message}", LogLevel.WARN)
        }
    }

    private fun refreshPresetFiles() {
        _wordlists.value = assets.listWordlists()
        _rules.value = assets.listRules()
        _masks.value = assets.listMasks()
        if (_config.value.wordlistPath == null) {
            _config.update {
                it.copy(
                    wordlistPath = assets.defaultWordlistPath(),
                    wordlistDisplayName = "starter_wordlist.txt"
                )
            }
        }
    }

    private fun refreshCacheStats() {
        _kernelCacheBytes.value = assets.kernelCacheBytes()
    }

    fun appendLog(text: String, level: LogLevel) {
        val entry = ConsoleLine(id = lineSeq.getAndIncrement(), text = text, level = level)
        _logs.update { current ->
            val trimmed = if (current.size >= 450) current.drop(1) else current
            trimmed + entry
        }
    }
}
