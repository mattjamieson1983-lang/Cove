package app.cove

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal val PythonEngine.displayName get() = if (this == PythonEngine.STREAMLINK) "Streamlink" else project

internal data class UpdateAllState(
    val progress: String = "", val updated: Int = 0, val current: Int = 0, val failed: Int = 0,
    val release: CoveRelease? = null, val releaseFailed: Boolean = false
) {
    val running get() = progress.isNotEmpty()
    val summary get() = "$updated updated · $current current" + if (failed == 0) "" else " · $failed failed"
}

internal data class UpdateScreenState(
    val engines: Map<PythonEngine,EngineState> = PythonEngine.entries.associateWith { EngineState() },
    val batch: UpdateAllState? = null
) {
    val canStart get() = batch?.running != true && engines.values.none { it.busy.isNotEmpty() }
}

/** Owned by the app so navigating away does not interrupt module verification or installation. */
internal class EngineUpdates(
    private val scope: CoroutineScope,
    private val perform: (PythonEngine,String,String) -> EngineState,
    private val checkRelease: () -> CoveRelease
) {
    private val live = MutableStateFlow(UpdateScreenState())
    val state = live.asStateFlow()

    private fun panel(engine: PythonEngine, panel: EngineState) {
        live.update { it.copy(engines = it.engines + (engine to panel)) }
    }

    private fun runAction(engine: PythonEngine, action: String, previous: EngineState): EngineState {
        return try {
            perform(engine,action,previous.available)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val message = error.message.orEmpty().substringBefore('\n')
            val info = when {
                message.startsWith("ValueError:") -> message.substringAfter(": ")
                action == "check" -> "Couldn’t reach PyPI. Check your connection and try again."
                action == "install" -> "Couldn’t install this release. Your current engine is unchanged."
                else -> "Couldn’t load ${engine.displayName}. Try restoring the bundled version."
            }
            previous.copy(available = "", message = info, failed = true, busy = "")
        }
    }

    @Synchronized fun manage(engine: PythonEngine, action: String) {
        val previous = live.value.engines.getValue(engine)
        if (live.value.batch?.running == true || previous.busy.isNotEmpty()) return
        if (action == "status" && (previous.version.isNotEmpty() || previous.failed)) return
        val label = when (action) {
            "check" -> "Checking PyPI…"
            "install" -> "Verifying update…"
            "reset" -> "Restoring…"
            else -> "Loading…"
        }
        if (action != "status") live.update { it.copy(batch = null) }
        panel(engine,previous.copy(busy = label,message = "",failed = false))
        scope.launch {
            panel(engine,runAction(engine,action,previous))
        }
    }

    @Synchronized fun updateAll() {
        if (!live.value.canStart) return
        live.update { it.copy(batch = UpdateAllState(progress = "Checking engines…")) }
        scope.launch {
            var result = UpdateAllState()
            for ((i,engine) in PythonEngine.entries.withIndex()) {
                currentCoroutineContext().ensureActive()
                fun progress(verb: String) {
                    val text = "${i+1} of ${PythonEngine.entries.size} · $verb ${engine.displayName}…"
                    live.update { it.copy(batch = result.copy(progress = text)) }
                }
                val previous = live.value.engines.getValue(engine)
                progress("Checking")
                panel(engine,previous.copy(busy = "Checking PyPI…",message = "",failed = false))
                val checked = runAction(engine,"check",previous)
                val final = if (!checked.failed && checked.available.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    progress("Updating")
                    panel(engine,checked.copy(busy = "Verifying update…"))
                    // Python rechecks the exact version, wheel hash and compatibility before activation.
                    runAction(engine,"install",checked)
                } else checked
                panel(engine,final)
                result = when {
                    final.failed -> result.copy(failed = result.failed+1)
                    final.version != checked.version -> result.copy(updated = result.updated+1)
                    else -> result.copy(current = result.current+1)
                }
            }
            live.update { it.copy(batch = result.copy(progress = "Checking bundled tools…")) }
            val completed = try {
                result.copy(release = checkRelease())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                result.copy(releaseFailed = true)
            }
            live.update { it.copy(batch = completed) }
        }
    }
}
