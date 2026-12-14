package com.hwlock

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

data class InstalledApp(val pkg: String, val label: String)

class VM(app: Application) : AndroidViewModel(app) {
    private val db = Graph.db
    val settings: StateFlow<Settings?> = Graph.prefs.flow.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val tasks = db.tasks().active().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val archive = db.tasks().archive().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val selected = db.apps().all().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** Отложенные (24 ч) ослабления правил. */
    val pendings: StateFlow<List<Pending>> = Graph.prefs.flow
        .map { s -> s.pending.mapNotNull { Pending.parse(it) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    var installed by mutableStateOf<List<InstalledApp>>(emptyList())
    var used by mutableStateOf<Map<String, Long>>(emptyMap())
    var meshMsg by mutableStateOf("")
    /** Метка времени для пересчёта статуса (22:00 / 06:00, смена дня) на экране. */
    var now by mutableStateOf(System.currentTimeMillis())

    private val ui = Handler(Looper.getMainLooper())
    private fun say(m: String) { ui.post { Toast.makeText(getApplication(), m, Toast.LENGTH_LONG).show() } }

    init { viewModelScope.launch(Dispatchers.IO) { Rotation.run() } }  // догоняющая ротация

    fun refresh() {
        now = System.currentTimeMillis()
        refreshUsage()
        Graph.scope.launch { Guard.applyDue() }
    }

    /** Действует ли запрет на ослабление правил (для приложения [pkg] или глобально). */
    fun strictFor(pkg: String?): Boolean {
        val s = settings.value ?: return false
        if (!s.onboarded || now < 0) return false
        if (Policy.isNight()) return true
        if (tasks.value.any { t -> !t.done }) return true
        if (pkg != null) {
            val a = selected.value.find { it.pkg == pkg }
            if (a != null && a.limitMinutes > 0 && (used[pkg] ?: 0L) >= a.limitMinutes * 60_000L) return true
        }
        return false
    }

    fun loadInstalled() = viewModelScope.launch(Dispatchers.IO) {
        val ctx = getApplication<Application>()
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        installed = pm.queryIntentActivities(intent, 0).mapNotNull {
            val ai = it.activityInfo.applicationInfo
            val sys = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
            val upd = ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
            val pkg = it.activityInfo.packageName
            if ((sys && !upd) || Whitelist.isProtected(ctx, pkg)) null
            else InstalledApp(pkg, it.loadLabel(pm).toString())
        }.distinctBy { it.pkg }.sortedBy { it.label.lowercase() }
    }

    fun refreshUsage() = viewModelScope.launch(Dispatchers.IO) {
        val c = getApplication<Application>()
        used = selected.value.associate { it.pkg to runCatching { Usage.usedToday(c, it.pkg) }.getOrDefault(0L) }
    }

    private fun report(r: Req, queuedMsg: String) {
        when (r) {
            Req.DENIED -> say("Недоступно: действуют ограничения (ДЗ, ночной режим или лимит исчерпан)")
            Req.QUEUED -> say(queuedMsg)
            Req.APPLIED -> {}
        }
    }

    // Добавление приложения — всегда сразу.
    fun toggleApp(a: InstalledApp, on: Boolean) {
        Graph.scope.launch {
            if (on) {
                db.apps().insert(AppEntity(a.pkg, a.label))
                Graph.prefs.cancelPending("REMOVE", a.pkg)
            } else {
                report(Guard.removeApp(a.pkg), "Удаление из списка применится через 24 часа")
            }
        }
    }

    fun requestLimit(pkg: String, minutes: Int) {
        Graph.scope.launch { report(Guard.setLimit(pkg, minutes), "Увеличение лимита применится через 24 часа") }
    }

    fun requestVacation(on: Boolean) {
        Graph.scope.launch { report(Guard.vacation(on), "Режим каникул включится через 24 часа") }
    }

    fun requestDelete(t: TaskEntity) {
        Graph.scope.launch { report(Guard.deleteTask(t), "") }
    }

    fun cancelPending(type: String, pkg: String) {
        Graph.scope.launch { Graph.prefs.cancelPending(type, pkg) }
    }

    fun setLimit(pkg: String, m: Int) = Graph.scope.launch { db.apps().setLimit(pkg, m) }

    fun saveProfile(n: String, e: String) = viewModelScope.launch { Graph.prefs.setProfile(n, e) }
    fun finishOnboarding() = viewModelScope.launch { Graph.prefs.setOnboarded() }
    fun setWeekend(s: Set<Int>) = viewModelScope.launch { Graph.prefs.setWeekend(s) }

    // Добавление и правка ДЗ — всегда сразу.
    fun saveTask(id: Long, subject: String, desc: String, links: String) = viewModelScope.launch {
        val old = tasks.value.find { it.id == id }
        db.tasks().upsert(
            (old ?: TaskEntity(subject = "", description = "", date = LocalDate.now().toString()))
                .copy(subject = subject, description = desc, links = links)
        )
    }
    fun toggleDone(t: TaskEntity) = viewModelScope.launch { db.tasks().setDone(t.id, !t.done) }

    fun connectMesh(token: String?) = viewModelScope.launch {
        if (token == null) { meshMsg = "Вход в МЭШ не выполнен — можно добавлять задания вручную"; return@launch }
        Graph.prefs.setToken(token)
        syncMesh()
    }

    fun syncMesh() = viewModelScope.launch {
        val t = settings.value?.meshToken ?: ""
        if (t.isEmpty()) { meshMsg = "МЭШ не подключён"; return@launch }
        meshMsg = Mesh.sync(t).fold(
            { "Импортировано заданий: $it" },
            { "МЭШ недоступен (${it.message}). Добавляйте задания вручную" }
        )
    }
}
