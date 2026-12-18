// The frozen Java reference types are package-private; their Kotlin counterparts are public.
@file:Suppress("EXPOSED_PROPERTY_TYPE", "EXPOSED_PARAMETER_TYPE")

package br.com.tchello.pace

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.time.Clock
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/** The worker only knows the application, the store and snapshots, never the window or its callbacks. */
class ManagerViewModel(app: Application) : AndroidViewModel(app) {
    val store = Store(app)
    val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val dispatcher = worker.asCoroutineDispatcher()
    private var running: Job? = null

    // Pace and its arrays are frozen on publication: replacements, not in-place edits.
    data class Analysis(
        val pace: Pace = Pace(),
        val quantiles: Array<DoubleArray?> = arrayOfNulls(3),
        val forecast: Projection? = null,
        val engine: String = "Histórico pessoal",
        val confirmed: Boolean = false,
        val five: FiveHour.Result? = null
    )

    sealed interface Task
    object Idle : Task
    data class Loading(val progress: String, val gateway: Boolean) : Task
    data class Synced(val message: String, val success: Boolean, val incomplete: Boolean) : Task
    data class Gateway(val key: String, val response: JSONObject?, val message: String, val reconcile: Boolean) : Task
    object Testing : Task
    data class Tested(val text: String) : Task
    data class UiState(val session: Int, val analysis: Analysis, val task: Task)

    private val updates = MutableStateFlow(UiState(0, Analysis(), Idle))
    val state: StateFlow<UiState> = updates.asStateFlow()

    // Fence a late completion even if a blocking provider could not be cancelled mid-call.
    fun suspendSession(session: Int, interrupted: Boolean): Int {
        val current = updates.value
        if (current.session != session) return current.session
        running?.cancel()
        running = null
        val retained = if (interrupted) current.analysis.copy(forecast = null, confirmed = false) else current.analysis
        updates.value = UiState(session + 1, retained, Idle)
        return session + 1
    }

    fun clearAnalysis() {
        updates.value = UiState(state.value.session, Analysis(), Idle)
        worker.execute { memo.clear() }
    }

    override fun onCleared() {
        running?.cancel()
        // A synchronous SQLite/ORT call might still own the handle. Close in queue order.
        worker.execute { if (store.db.isOpen) store.db.close() }
        dispatcher.close()
        super.onCleared()
    }

    private suspend fun publish(session: Int, analysis: Analysis, task: Task) {
        coroutineContext.ensureActive()
        updates.update { if (it.session == session) UiState(session, analysis, task) else it }
    }

    fun start(
        session: Int, s: Store, dispatch: Main.Dispatch, shown: Analysis,
        horizons: IntArray, clock: Clock
    ) {
        check(session == state.value.session && dispatch.claim())
        val op = dispatch.op
        val key = dispatch.key
        val file = dispatch.file
        val gateway = op == "status" || op == "restart"
        val progress = when (op) {
            "status" -> "Consultando…"
            "restart" -> "Enviando…"
            else -> "Sincronizando…"
        }
        updates.value = UiState(session, shown, Loading(progress, gateway))
        running = viewModelScope.launch(dispatcher) {
            var visible = shown
            var note = ""
            var success = false
            var incomplete = false
            var result: JSONObject? = null
            try {
                if (!gateway && shown.pace.t == 0L && s.pref.contains("url")) {
                    val saved = s.load()
                    val local = if (shown.five == null) shortPlan(s, clock, false) else shown.five
                    if (saved.t > 0 || local != null && shown.five == null) {
                        visible = Analysis(pace = saved, five = local)
                        publish(session, visible, Loading(progress, false))
                    }
                }
                ensureActive()
                if (file != null) {
                    val input = getApplication<Application>().contentResolver.openInputStream(file) ?: throw IOException()
                    val invite = JSONObject(Store.read(input, 8192))
                    ensureActive()
                    s.call("pair", "", invite)
                }
                if (s.pref.contains("url")) {
                    ensureActive()
                    // The only dispatch; neither collection nor resumption can invoke it again.
                    var page = s.call(if (file != null) "sync" else op, key, null)
                    var parts = 1
                    while (!gateway && page.optBoolean("more")) {
                        publish(session, visible, Loading("Sincronizando · ${++parts}", false))
                        ensureActive()
                        page = s.call("sync", "", null)
                    }
                    if (!gateway) s.pref.edit().putLong("last_sync", clock.instant().epochSecond)
                        .putBoolean("partial", false).apply()
                    result = page
                    success = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Store.UnconfirmedReader) {
                note = "Falha na sincronização. Confira o vínculo e a versão da ponte."
            } catch (_: Store.NeedsUnlock) {
                note = "Desbloqueie o celular e tente novamente."
            } catch (e: Store.Incomplete) {
                incomplete = true
                note = if (e.pending) "Coleta em andamento" else "Coleta incompleta"
            } catch (e: Exception) {
                note = when {
                    e is SecurityException -> "Acesso recusado. Confira o vínculo e o relógio."
                    file != null && !s.pref.contains("url") -> "Não foi possível vincular. Verifique o convite e a conexão."
                    else -> "Sem conexão com o computador"
                }
            }
            ensureActive()
            if (gateway) {
                publish(session, visible, Gateway(key, result, note, !success && op == "restart"))
                return@launch
            }

            val prior = shown.pace
            val confirmed = prior.t > 0 && shown.forecast != null && shown.confirmed
            val reuse = confirmed && prior.used.isNotEmpty() &&
                prior.used.firstKey() >= clock.instant().epochSecond - 90 * Pace.DAY &&
                (incomplete || result?.optBoolean("unchanged") == true)
            val week = try {
                if (reuse) shown else {
                    val data = s.load()
                    ensureActive()
                    // A revised deadline inside an existing gap can move the
                    // cycle boundary without changing usage or segment breaks.
                    if (confirmed && data.sameSeries(prior) && !shown.engine.contains("indisponível")) {
                        shown
                    } else {
                        if (data.t > 0 && (prior.t > 0 || data.used.size > 1) && !data.sameSeries(visible.pace)) {
                            // Only a complete local image may reach the chart before inference.
                            visible = Analysis(pace = data)
                            publish(session, visible, Loading(progress, false))
                        }
                        analyzeWeek(s, data, horizons, success)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                note = "Falha ao atualizar a previsão."
                success = false
                visible.copy(confirmed = false)
            }
            ensureActive()
            // Independent of the weekly fast paths and the presence of a weekly measurement.
            val five = shortPlan(s, clock, true, success)
            publish(session, week.copy(five = five), Synced(note, success, incomplete))
        }
    }

    private suspend fun shortPlan(s: Store, clock: Clock, infer: Boolean, confirmed: Boolean = false): FiveHour.Result? {
        if (s.planProvider == "none") return null
        return try {
            val samples = s.loadFive()
            coroutineContext.ensureActive()
            val mini: ((FloatArray) -> Array<FloatArray>)? = if (infer && samples.isNotEmpty() && s.hasMini()) {
                { x -> memoMini(s, x) }
            } else null
            val f = FiveHour.predict(samples, clock.instant().epochSecond, mini) ?: return null
            coroutineContext.ensureActive()
            try {
                if (confirmed && !f.stale) {
                    ShortAccuracy.issue(s.db, s.epoch, s.planProvider, samples, clock, f.at, f.reset,
                        f.future, f.linear, f.sources)
                }
                f.scores = ShortAccuracy.scores(s.db, s.epoch, s.planProvider, samples, clock.instant().epochSecond)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                // A local metric failure must not hide a valid short plan or fail sync.
            }
            f
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // An optional window must never take the weekly plan or connection down.
        } catch (_: LinkageError) {
            null
        }
    }

    private suspend fun analyzeWeek(s: Store, data: Pace, horizons: IntArray, success: Boolean): Analysis {
        val pred = arrayOfNulls<DoubleArray>(3)
        val sources = Array(3) { Main.PERSONAL }
        var model = "Aguardando histórico"
        if (data.t > 0) {
            for (j in pred.indices) pred[j] = data.forecast(horizons[j])
            if (pred.any { it != null }) model = "Histórico pessoal"
            val x = data.context()
            coroutineContext.ensureActive()
            if (x != null && s.hasMini()) {
                model = try {
                    val outputs = memoMini(s, x)
                    for (j in pred.indices) sources[j] = Main.combine(horizons[j], pred[j], outputs[j], pred, j)
                    "Histórico + Chronos-3 Mini"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    "Histórico · Mini indisponível"
                } catch (_: LinkageError) {
                    "Histórico · Mini indisponível"
                }
            }
        }
        coroutineContext.ensureActive()
        val estimate = Projection.make(data, pred)
        if (estimate.provisional) model = "Previsão inicial"
        if (success && data.t > 0) {
            val issued = if (estimate.provisional) intArrayOf(1, 3, 6) else horizons
            for ((j, h) in issued.withIndex()) {
                coroutineContext.ensureActive()
                val point = estimate.future[data.t + h * Pace.HOUR] ?: continue
                val source = if (estimate.provisional) requireNotNull(estimate.provisionalSource)
                    else Main.issuedSource(sources[j], pred[j], point)
                Journal.issue(s.db, data, h, point, source)
            }
        }
        return Analysis(data, pred, estimate, model, success && !model.contains("indisponível"))
    }

    // One serial worker, two contexts: alternating weekly and 5 h must not evict each other.
    private class Inference(val input: FloatArray, val output: Array<FloatArray>)
    private val memo = ArrayDeque<Inference>(2)

    private fun memoMini(s: Store, input: FloatArray): Array<FloatArray> {
        memo.firstOrNull { input.contentEquals(it.input) }?.let { return it.output }
        val output = s.mini(input)
        require(output.size == 3 && output.all { it.size == 3 })
        if (memo.size == 2) memo.removeFirst()
        memo.addLast(Inference(input.clone(), output))
        return output
    }

    fun testMini(session: Int, s: Store, shown: Analysis) {
        updates.value = UiState(session, shown, Testing)
        running = viewModelScope.launch(dispatcher) {
            val text = try {
                val x = FloatArray(336) { (it % 5).toFloat() }
                val start = SystemClock.elapsedRealtime()
                val output = s.mini(x)
                val expected = arrayOf(floatArrayOf(11f, 11f, 11f), floatArrayOf(49f, 50f, 50f), floatArrayOf(95f, 96f, 96f))
                if (output.contentDeepEquals(expected)) "Mini verificado · ${SystemClock.elapsedRealtime() - start} ms"
                else "Saída divergente"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "Mini indisponível"
            } catch (_: LinkageError) {
                "Mini indisponível"
            }
            publish(session, shown, Tested(text))
        }
    }
}
