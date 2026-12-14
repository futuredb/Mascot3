package com.generativemascot.app.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.BackoffPolicy
import androidx.work.OneTimeWorkRequestBuilder
import java.util.concurrent.TimeUnit
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.generativemascot.app.MascotApp
import com.generativemascot.app.data.CityBody
import com.generativemascot.app.data.ContextDto
import com.generativemascot.app.data.MascotApi
import com.generativemascot.app.data.MascotDto
import com.generativemascot.app.data.NameBody
import com.generativemascot.app.data.SessionStore
import com.generativemascot.app.data.HeroLocalStore
import com.generativemascot.app.BuildConfig
import com.generativemascot.app.data.GenerationRoute
import com.generativemascot.app.data.OpenRouterKeyVerifier
import com.generativemascot.app.data.OpenRouterSettingsStore
import com.generativemascot.app.data.planAnimationBatch
import com.generativemascot.app.data.ANIMATION_BATCH_ORDER
import com.generativemascot.app.data.validateAnimationBatch
import com.generativemascot.app.data.AcceptanceGreetingStore
import com.generativemascot.app.data.AcceptanceGreetingRequest
import com.generativemascot.app.worker.AcceptanceGreetingWorker
import com.generativemascot.app.widget.updateMascotWidgets
import com.generativemascot.app.worker.MascotGenerationWorker
import com.generativemascot.app.worker.MediaRefreshWorker
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

private const val MOSCOW_NAME = "Москва"
private const val GENERATE_TIMEOUT_MS = 360_000L
private val WAITING_STATUSES = setOf("DRAFT", "BASE_GENERATING", "BASE_QA", "UNIQUE_CHECK")

fun waitingForHero(mascot: MascotDto?): Boolean {
    if (mascot == null || !mascot.previewUrl.isNullOrBlank()) return false
    return mascot.status in WAITING_STATUSES
}

private fun generationStageLabel(stage: String?): String {
    return when (stage) {
        MascotGenerationWorker.STAGE_BASE -> "Создаём внешность героя…"
        MascotGenerationWorker.STAGE_VIDEO -> "Создаём проверяемый набор цельных анимаций — это займёт несколько минут…"
        else -> "Готовим генерацию…"
    }
}

private val MOSCOW = CityBody(
    cityId = "524901",
    name = MOSCOW_NAME,
    country = "Россия",
    timezone = "Europe/Moscow",
    lat = 55.7558,
    lon = 37.6173,
)

data class AppUiState(
    val ready: Boolean = false,
    val welcomeRequestId: Long? = null,
    val route: String = "knock",
    val cityName: String = MOSCOW_NAME,
    val creating: Boolean = false,
    val newCreationFlow: Boolean = false,
    val backgroundCreation: Boolean = false,
    val pendingCreation: MascotDto? = null,
    val pendingCreationError: String? = null,
    val generationLabel: String? = null,
    val greetingPending: Boolean = false,
    val greetingCanRunInBackground: Boolean = false,
    val greetingCanResume: Boolean = true,
    val error: String? = null,
    val serverMessage: String? = null,
    val mascot: MascotDto? = null,
    val name: String = "",
    val context: ContextDto? = null,
    val busy: Boolean = false,
    val packBusy: Boolean = false,
    val repairingAnimation: String? = null,
    val packMessage: String? = null,
    val animationBatchActions: List<String> = emptyList(),
    val animationBatchId: String? = null,
    val animationLibrary: Map<String, List<String>> = emptyMap(),
    val animationPackReady: Boolean = false,
    val heroLibrary: List<HeroLibraryItem> = emptyList(),
    val deletingHeroId: String? = null,
    val deleteHeroError: String? = null,
    val generationRoute: GenerationRoute = GenerationRoute.TEAM_SERVER,
    val openRouterKeyPresent: Boolean = false,
    val openRouterKeyDraft: String = "",
    val openRouterChecking: Boolean = false,
    val openRouterMessage: String? = null,
)

data class HeroLibraryItem(
    val id: String,
    val name: String? = null,
    val baseFrames: List<String> = emptyList(),
    val baseStill: String? = null,
    val active: Boolean = false,
)

class AppViewModel(
    private val api: MascotApi,
    private val session: SessionStore,
    private val heroStore: HeroLocalStore,
    private val openRouterSettings: OpenRouterSettingsStore,
    private val openRouterVerifier: OpenRouterKeyVerifier = OpenRouterKeyVerifier {
        com.generativemascot.app.data.FalSettingsStore(session.appContext).apiKey() != null
    },
) : ViewModel() {
    private val _state = MutableStateFlow(AppUiState())
    val state: StateFlow<AppUiState> = _state
    private var generateStartedAt = 0L
    private var generateSeq = 0
    private var heroSelectionSeq = 0
    private var generationGaveUp = false
    private val workManager = WorkManager.getInstance(session.appContext)
    private val foregroundWelcome = ForegroundWelcomeGate()
    private val acceptanceWorkflow = AcceptanceGreetingStore(session.appContext)
    private var greetingObserver: kotlinx.coroutines.Job? = null
    private var creationPrevious: MascotDto? = null
    private var creationChoice: com.generativemascot.app.data.CharacterCreationChoice? = null
    private val behavior get() = (session.appContext as? com.generativemascot.app.MascotApp)?.behavior
    private var behaviorObserved = false
    private var serverCheck: kotlinx.coroutines.Job? = null
    private var connectionRevision = 0
    private var foreground = false
    private val connectivity = session.appContext.getSystemService(android.net.ConnectivityManager::class.java)
    private val networkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) {
            viewModelScope.launch { if (foreground) refreshServerConnection() }
        }
        override fun onLost(network: android.net.Network) {
            viewModelScope.launch { if (foreground) refreshServerConnection() }
        }
    }

    fun observeBehavior() {
        if (behaviorObserved) return
        behaviorObserved = true
        viewModelScope.launch {
            behavior?.store?.states?.collectLatest { record ->
                val hero = _state.value.mascot ?: return@collectLatest
                if (hero.id != record.heroId || hero.status != "READY" || _state.value.greetingPending) return@collectLatest
                val ctx = contextForRecord(hero.id, record)
                _state.update { if (it.mascot?.id == hero.id) it.copy(context = ctx) else it }
            }
        }
    }

    fun onAppForegrounded() {
        foreground = true
        refreshServerConnection()
        if (behavior != null) return // ProcessLifecycleOwner handles real app foreground, not menu/rotation.
        val request = foregroundWelcome.enter()
        _state.update { it.copy(welcomeRequestId = request) }
    }

    fun onAppBackgrounded() {
        foreground = false
        serverCheck?.cancel()
        if (behavior != null) return
        foregroundWelcome.leave()
        _state.update { it.copy(welcomeRequestId = null) }
    }

    fun consumeWelcome(requestId: Long): Boolean {
        if (!foregroundWelcome.consume(requestId)) return false
        _state.update { if (it.welcomeRequestId == requestId) it.copy(welcomeRequestId = null) else it }
        return true
    }

    private fun directMode(): Boolean = BuildConfig.USE_KANDINSKY || openRouterSettings.isDirectModeEnabled()

    private fun savedHeroName(mascotId: String, previous: MascotDto? = null): String? {
        val current = _state.value
        return resolveHeroName(
            mascotId = mascotId,
            persistedName = heroStore.mascotName(mascotId),
            currentMascot = current.mascot,
            libraryName = current.heroLibrary.firstOrNull { it.id == mascotId }?.name,
            previousMascot = previous,
        )
    }

    init {
        runCatching { connectivity?.registerDefaultNetworkCallback(networkCallback) }
        viewModelScope.launch { bootstrap() }
    }

    override fun onCleared() {
        runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
        super.onCleared()
    }

    private fun refreshServerConnection() {
        serverCheck?.cancel()
        val revision = ++connectionRevision
        serverCheck = viewModelScope.launch {
            delay(400) // Let a newly selected Wi-Fi/mobile/VPN route become ready.
            val issue = if (directMode()) null else readServerIssue({ api.activeMascot().code() })
            if (revision == connectionRevision) _state.update { it.copy(serverMessage = issue?.message) }
        }
    }

    private suspend fun applyMoscow() {
        session.saveCityName(MOSCOW_NAME)
        _state.update { it.copy(cityName = MOSCOW_NAME) }
        if (!directMode()) withTimeoutOrNull(STARTUP_REMOTE_TIMEOUT_MS) {
            try { api.saveCity(MOSCOW) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* The local city remains available offline. */ }
        }
    }

    private suspend fun bootstrap() {
        _state.update {
            it.copy(
                generationRoute = if (directMode()) GenerationRoute.OPENROUTER_DIRECT else GenerationRoute.TEAM_SERVER,
                openRouterKeyPresent = openRouterSettings.hasApiKey(),
            )
        }
        val bundledImportError = try {
            // Await the IO import before reading the library; never block Application/widget startup.
            (session.appContext as? MascotApp)?.ensureBundledHeroes()
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.e("BundledHeroes", "Cannot import bundled heroes; existing library is retained", error)
            "Не удалось добавить встроенных героев. Проверьте свободное место и откройте приложение снова."
        }
        viewModelScope.launch { applyMoscow() }
        acceptanceWorkflow.pending()?.let { request ->
            restoreGreeting(request)
            return
        }
        if (directMode()) {
            val draftId = acceptanceWorkflow.draftId()
            if (draftId != null) {
                val active = withContext(Dispatchers.IO) {
                    workManager.getWorkInfosByTag("draft-base:$draftId").get().firstOrNull { !it.state.isFinished }
                }
                val base = heroStore.baseFile(draftId)
                if (active != null || base != null) {
                    val draft = MascotDto(id = draftId, name = savedHeroName(draftId),
                        status = if (base == null) "BASE_GENERATING" else "AWAITING_ACCEPTANCE",
                        previewUrl = base?.toURI()?.toString())
                    _state.update { it.copy(ready = true, mascot = draft, creating = active != null,
                        busy = active != null, route = "knock", context = null,
                        newCreationFlow = heroStore.characterChoice(draftId) != null,
                        generationLabel = if (active != null) "Создаём внешность героя…" else null) }
                    if (active != null) observeGeneration(active.id, null, animationsOnly = false)
                    return
                }
                acceptanceWorkflow.clearDraft(draftId)
            }
            val currentMascotId = session.mascotId()
            val savedId = session.acceptedMascotId() ?: currentMascotId
            val localId = savedId?.takeIf { !heroStore.isDeleted(it) && heroStore.baseFile(it) != null }
                ?: heroStore.bundledDefaultId()
                ?: heroStore.localMascotIds().firstOrNull()
            val shown = localId?.let { id ->
                session.saveAcceptedMascot(id)
                MascotDto(
                    id = id,
                    name = heroStore.mascotName(id),
                    status = "READY",
                    promptVersion = "local-library",
                    previewUrl = heroStore.baseFile(id)?.toURI()?.toString(),
                )
            }
            var activeWork = withContext(Dispatchers.IO) {
                workManager.getWorkInfosForUniqueWork(MascotGenerationWorker.UNIQUE_WORK_NAME)
                    .get()
                    .firstOrNull { !it.state.isFinished }
            }
            val localPackReady = localId?.let(heroStore::animationPackReady) == true
            // A provider job can finish while Android has the worker in retry
            // backoff. If every durable asset is already present for that same
            // mascot, the files are the source of truth: clear the stale work so
            // the UI cannot remain forever on the generation screen.
            if (
                localPackReady &&
                currentMascotId == localId &&
                activeWork?.progress?.getString(MascotGenerationWorker.KEY_STAGE) != MascotGenerationWorker.STAGE_BASE
            ) {
                activeWork?.let { workManager.cancelWorkById(it.id) }
                activeWork = null
            }
            val activeInfo = activeWork
            val batchId = activeInfo?.id?.toString() ?: localId?.let(heroStore::latestAnimationBatchId)
            val batchActions = batchId?.let(heroStore::animationBatchActions)
                ?: if (activeInfo != null) HeroLocalStore.LEGACY_LIBRARY_VIDEO_ACTIONS else emptyList()
            val activeAnimations = activeInfo != null && localId != null && heroStore.baseFile(localId) != null &&
                activeInfo.progress.getString(MascotGenerationWorker.KEY_STAGE) != MascotGenerationWorker.STAGE_BASE
            _state.update {
                it.copy(
                    ready = true,
                    route = if (activeAnimations) "animations" else "knock",
                    cityName = MOSCOW_NAME,
                    mascot = if (activeInfo == null || activeAnimations) shown else shown?.copy(
                        previewUrl = null,
                        previewAnimationUrl = null,
                        status = "BASE_GENERATING",
                    ),
                    creating = activeInfo != null,
                    packBusy = activeAnimations,
                    packMessage = if (activeAnimations) {
                        "Создаём: ${activeInfo!!.progress.getInt(MascotGenerationWorker.KEY_COMPLETED, 0)} из " +
                            "${activeInfo.progress.getInt(MascotGenerationWorker.KEY_TOTAL, ANIMATION_PACK_SIZE)} готовы"
                    } else {
                        null
                    },
                    generationLabel = activeInfo?.progress?.getString(MascotGenerationWorker.KEY_STAGE)
                        ?.let(::generationStageLabel),
                    busy = false,
                    error = bundledImportError,
                    context = null,
                    name = shown?.name.orEmpty(),
                    animationPackReady = localPackReady,
                    animationBatchId = batchId,
                    animationBatchActions = batchActions,
                )
            }
            if (activeInfo != null) {
                observeGeneration(
                    activeInfo.id,
                    shown,
                    animationsOnly = activeAnimations,
                )
            }
            else if (shown != null) loadContext(interact = false)
            return
        }
        val savedId = session.mascotId()?.takeUnless(heroStore::isDeleted)
        val acceptedId = session.acceptedMascotId()?.takeUnless(heroStore::isDeleted) ?: savedId
        val unaccepted = acceptanceWorkflow.unacceptedIds()
        val localAccepted = acceptedId
            ?.takeIf { it !in unaccepted && heroStore.baseFile(it) != null }
            ?.let { MascotDto(id = it, name = heroStore.mascotName(it), status = "READY",
                previewUrl = heroStore.baseFile(it)?.toURI()?.toString()) }
        val defaultId = heroStore.bundledDefaultId()?.takeUnless { it in unaccepted }
        val localBundled = (defaultId ?: heroStore.localMascotIds().firstOrNull { it !in unaccepted })?.let { id ->
            MascotDto(
                id = id,
                name = heroStore.mascotName(id),
                status = "READY",
                promptVersion = "bundled-library",
                previewUrl = heroStore.baseFile(id)?.toURI()?.toString(),
            )
        }
        val selection = heroSelectionSeq
        (localAccepted ?: localBundled)?.let { local ->
            val ctx = localContext(local.id)
            _state.update { it.copy(ready = true, mascot = local, context = ctx,
                name = local.name.orEmpty(), error = bundledImportError,
                animationPackReady = heroStore.animationPackReady(local.id)) }
        }
        val connectionAtStartup = connectionRevision
        val remote = loadStartupHeroes(savedId, acceptedId, api::getMascot,
            { val response = api.activeMascot()
                if (!response.isSuccessful && response.code() != 404) throw retrofit2.HttpException(response)
                response.body() })
        // A menu or hero selection remains usable while the server is slow.
        if (selection != heroSelectionSeq || _state.value.greetingPending) return
        val shown = restoredHomeHero(remote.restored, remote.accepted, localAccepted, remote.active?.takeUnless {
            heroStore.isDeleted(it.id) || (savedId == null && acceptedId == null && defaultId != null)
        }, localBundled)
        val waiting = waitingForHero(shown)
        if (waiting) generateStartedAt = System.currentTimeMillis()
        generationGaveUp = false
        _state.update {
            it.copy(
                ready = true,
                route = if (waiting || !it.ready) "knock" else it.route,
                cityName = MOSCOW_NAME,
                mascot = if (waiting || shown?.status == "READY" || shown?.status == "AWAITING_ACCEPTANCE") shown else null,
                creating = waiting,
                busy = false,
                error = bundledImportError ?: if (shown?.status == "FAILED_FINAL") "Не удалось сгенерировать нового героя"
                    else null,
                serverMessage = if (connectionAtStartup == connectionRevision) remote.connectionIssue?.message else it.serverMessage,
                context = it.context.takeIf { _ -> it.mascot?.id == shown?.id },
                name = shown?.name.orEmpty(),
            )
        }
        if (shown?.status == "READY") {
            // Do not erase an unverified pending server request with an offline fallback.
            if (!(remote.unavailable && savedId != null && savedId != acceptedId && remote.restored == null)) {
                session.saveAcceptedMascot(shown.id)
            }
            cacheHero(shown.id)
            loadContext(interact = false)
        }
    }

    fun continueOnboarding() {
        _state.update { it.copy(route = "knock", cityName = MOSCOW_NAME) }
        viewModelScope.launch {
            session.markOnboarded()
            applyMoscow()
        }
    }

    fun createHero() = summonHero()

    fun replaceHero() = summonHero()

    /** Confirming a type and character explicitly starts one new creation. */
    fun startHeroCreation(choice: com.generativemascot.app.data.CharacterCreationChoice? = null): Boolean {
        val current = _state.value
        if (current.backgroundCreation || ((current.creating || current.busy || current.greetingPending) &&
                !(current.greetingPending && current.greetingCanRunInBackground))) return false
        if (choice != null && !directMode()) {
            if (!openRouterSettings.enableBundledRouteForCharacterCreation()) return false
            _state.update { it.copy(generationRoute = GenerationRoute.OPENROUTER_DIRECT, openRouterKeyPresent = true) }
        }
        if (current.greetingPending) {
            val id = current.mascot?.id ?: return false
            greetingObserver?.cancel()
            acceptanceWorkflow.defer(id)
            _state.update { it.copy(greetingPending = false, greetingCanRunInBackground = false,
                busy = false, creating = false, generationLabel = null, animationBatchActions = emptyList(),
                animationBatchId = null) }
        }
        creationChoice = choice
        creationPrevious = _state.value.mascot
        _state.update { it.copy(route = "create", mascot = null, context = null, error = null, name = "", newCreationFlow = choice != null) }
        if (choice != null) summonHero()
        return true
    }

    internal fun updateDraftCommunication(profile: com.generativemascot.app.data.CharacterCommunication): Boolean {
        val current = _state.value
        val id = current.mascot?.id ?: return false
        if (!current.newCreationFlow || current.mascot.status != "AWAITING_ACCEPTANCE" || current.busy || current.creating) return false
        return runCatching {
            heroStore.saveCommunication(id, profile)
            creationChoice = (creationChoice ?: heroStore.characterChoice(id))?.copy(communication = profile)
        }.isSuccess.also { saved ->
            if (!saved) _state.update { it.copy(error = "Не удалось сохранить стиль общения") }
        }
    }

    fun heroCreationFailureMessage(): String = when {
        _state.value.creating || _state.value.backgroundCreation -> "Сейчас уже создаётся персонаж. Дождись завершения этой задачи."
        _state.value.greetingPending -> "Сначала заверши создание предыдущего персонажа."
        _state.value.busy -> "Приложение ещё выполняет предыдущую задачу. Попробуй чуть позже."
        !BuildConfig.USE_KANDINSKY && !openRouterSettings.hasApiKey() -> "В этой сборке не найден ключ OpenRouter. Проверь настройки генерации."
        !directMode() -> "Для создания персонажа включи OpenRouter в настройках генерации."
        else -> "Не удалось начать создание персонажа. Попробуй ещё раз."
    }

    /** Return to an existing accepted hero without cancelling or re-enqueueing the paid worker. */
    fun deferHeroCreation(onNoExistingHero: () -> Unit) {
        if (!_state.value.newCreationFlow || !_state.value.creating) return
        viewModelScope.launch {
            val id = session.acceptedMascotId()
            val base = id?.let(heroStore::baseFile)
            if (id == null || base == null) {
                onNoExistingHero()
                return@launch
            }
            val hero = creationPrevious?.takeIf { it.id == id && it.status == "READY" }
                ?: MascotDto(id = id, name = savedHeroName(id), status = "READY",
                    previewUrl = base.toURI().toString())
            val context = runCatching { localContext(id) }.getOrNull()
            _state.update { current ->
                if (!current.newCreationFlow || !current.creating) current
                else current.withCreationInBackground(hero, context)
            }
        }
    }

    fun showBackgroundCreation() {
        val current = _state.value
        if (!current.backgroundCreation) return
        val draftId = acceptanceWorkflow.draftId()
        val draft = current.pendingCreation ?: draftId?.let { id ->
            MascotDto(id = id, name = savedHeroName(id), status = "BASE_GENERATING", previewUrl = null)
        }
        _state.update { if (it.backgroundCreation) it.withCreationVisible(draft) else it }
    }

    fun cancelHeroCreation() {
        if (_state.value.creating || _state.value.greetingPending) return
        creationChoice = null
        viewModelScope.launch {
            val id = session.acceptedMascotId() ?: return@launch
            val previous = creationPrevious?.takeIf { it.id == id }
                ?: MascotDto(id = id, name = savedHeroName(id), status = "READY",
                    previewUrl = heroStore.baseFile(id)?.toURI()?.toString())
            val ctx = localContext(id)
            _state.update { it.copy(mascot = previous, route = "knock", context = ctx, error = null, newCreationFlow = false) }
        }
    }

    fun summonHero() {
        if (_state.value.creating || _state.value.busy || _state.value.greetingPending) return
        val existing = _state.value.mascot ?: creationPrevious
        val token = ++generateSeq
        generateStartedAt = System.currentTimeMillis()
        generationGaveUp = false
        _state.update {
            it.copy(
                creating = true,
                busy = true,
                route = "knock",
                error = null,
                name = "",
                context = null,
                mascot = existing?.copy(
                    previewUrl = null,
                    previewAnimationUrl = null,
                    status = "BASE_GENERATING",
                ),
            )
        }
        if (directMode()) {
            enqueueOnDeviceGeneration(existing, animationsOnly = false)
            return
        }
        viewModelScope.launch {
            session.markOnboarded()
            val result = if (existing != null) {
                runCatching { api.replace(existing.id, UUID.randomUUID().toString()) }
            } else {
                runCatching { api.createMascot(UUID.randomUUID().toString()) }
            }
            result
                .onSuccess { mascot ->
                    if (token != generateSeq) return@onSuccess
                    session.saveMascot(mascot.id)
                    val waiting = waitingForHero(mascot)
                    _state.update {
                        it.copy(
                            creating = waiting,
                            busy = false,
                            mascot = mascot,
                            name = "",
                            context = null,
                            route = "knock",
                            error = if (mascot.status == "FAILED_FINAL") "Не удалось сгенерировать нового героя" else null,
                        )
                    }
                }
                .onFailure { error ->
                    if (token != generateSeq) return@onFailure
                    val network = error is java.net.ConnectException ||
                        error is java.net.SocketTimeoutException ||
                        error is java.net.UnknownHostException ||
                        error.cause is java.net.ConnectException ||
                        (error.message?.contains("Failed to connect", ignoreCase = true) == true)
                    _state.update {
                        it.copy(
                            creating = false,
                            busy = false,
                            route = "knock",
                            mascot = existing,
                            error = if (!directMode() && network && existing?.status == "READY") {
                                null
                            } else if (network) {
                                "Нового героя можно создать только при доступном сервисе."
                            } else {
                                error.message ?: "Генерация не удалась, постучите ещё раз"
                            },
                        )
                    }
                }
        }
    }

    private fun enqueueOnDeviceGeneration(previous: MascotDto?, animationsOnly: Boolean, actions: List<String>? = null) {
        val mascotId = if (animationsOnly) previous?.id ?: return else UUID.randomUUID().toString()
        val selected = if (animationsOnly) validateAnimationBatch(actions) else null
        if (!animationsOnly) {
            val choice = creationChoice ?: previous?.id?.let(heroStore::characterChoice)
            choice?.let { heroStore.saveCharacterChoice(mascotId, it) }
        }
        val input = androidx.work.Data.Builder()
            .putString(MascotGenerationWorker.KEY_REQUEST_TOKEN, UUID.randomUUID().toString())
            .putString(MascotGenerationWorker.KEY_MASCOT_ID, mascotId)
            .putBoolean(MascotGenerationWorker.KEY_ANIMATIONS_ONLY, animationsOnly)
        selected?.let { input.putStringArray(MascotGenerationWorker.KEY_ACTIONS, it.toTypedArray()) }
        val request = OneTimeWorkRequestBuilder<MascotGenerationWorker>()
            .addTag(if (animationsOnly) "animation-pack:$mascotId" else "draft-base:$mascotId")
            .setInputData(input.build())
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .apply {
                if (BuildConfig.USE_KANDINSKY) setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                else setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            .build()
        if (!animationsOnly) acceptanceWorkflow.saveDraft(mascotId)
        selected?.let {
            // Persist before enqueueing, so process death cannot expand a chosen paid batch.
            heroStore.saveAnimationBatch(mascotId, request.id.toString(), it)
            _state.update { state -> state.copy(animationBatchActions = it, animationBatchId = request.id.toString()) }
        }
        workManager.enqueueUniqueWork(
            MascotGenerationWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
        observeGeneration(request.id, previous, animationsOnly)
    }

    private fun observeGeneration(workId: UUID, previous: MascotDto?, animationsOnly: Boolean) {
        viewModelScope.launch {
            val batchActions = if (animationsOnly) {
                heroStore.animationBatchActions(workId.toString()) ?: HeroLocalStore.LEGACY_LIBRARY_VIDEO_ACTIONS
            } else emptyList()
            workManager.getWorkInfoByIdFlow(workId).filterNotNull().collectLatest { info ->
                when (info.state) {
                    WorkInfo.State.ENQUEUED,
                    WorkInfo.State.BLOCKED,
                    WorkInfo.State.RUNNING -> _state.update {
                        it.copy(
                            creating = true,
                            busy = !animationsOnly,
                            packBusy = animationsOnly,
                            animationBatchActions = batchActions,
                            animationBatchId = if (animationsOnly) workId.toString() else null,
                            packMessage = if (animationsOnly) {
                                "Создаём: ${info.progress.getInt(MascotGenerationWorker.KEY_COMPLETED, 0)} из " +
                                    "${info.progress.getInt(MascotGenerationWorker.KEY_TOTAL, batchActions.size)} готовы"
                            } else {
                                it.packMessage
                            },
                            generationLabel = generationStageLabel(
                                info.progress.getString(MascotGenerationWorker.KEY_STAGE),
                            ),
                            error = null,
                            route = if (it.backgroundCreation && !animationsOnly) it.route
                                else if (animationsOnly) "animations" else "knock",
                        )
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        val mascotId = info.outputData.getString(MascotGenerationWorker.KEY_MASCOT_ID)
                        val file = mascotId?.let(heroStore::baseFile)
                        if (mascotId == null || file == null) {
                            restoreAfterGenerationFailure(previous, "Герой сгенерирован, но файл не сохранился")
                            return@collectLatest
                        }
                        if (animationsOnly) session.saveAcceptedMascot(mascotId)
                        else {
                            acceptanceWorkflow.saveDraft(mascotId)
                            session.saveMascot(mascotId)
                        }
                        val mascot = MascotDto(
                            id = mascotId,
                            name = savedHeroName(mascotId, previous),
                            status = if (animationsOnly) "READY" else "AWAITING_ACCEPTANCE",
                            promptVersion = if (heroStore.animationPackReady(mascotId)) {
                                "pet-generation-v2.5-seedance-2.0-mini-budget"
                            } else {
                                "on-device-gpt-image-2-character-contract-v5"
                            },
                            previewUrl = file.toURI().toString(),
                            stages = if (animationsOnly) mapOf("animations" to
                                if (heroStore.animationPackReady(mascotId)) "ready" else "partial") else emptyMap(),
                        )
                        val ctx = if (animationsOnly) localContext(mascotId) else null
                        val skippedCount = if (animationsOnly && BuildConfig.USE_KANDINSKY) {
                            batchActions.count { heroStore.skipExpiredAnimation(mascotId, it) }
                        } else 0
                        val backgrounded = !animationsOnly && _state.value.backgroundCreation
                        if (backgrounded) {
                            _state.update { it.withBackgroundCreationResult(mascot, null) }
                            return@collectLatest
                        }
                        _state.update {
                            it.copy(
                                creating = false,
                                busy = false,
                                generationLabel = null,
                                mascot = mascot,
                                name = mascot.name.orEmpty(),
                                context = if (animationsOnly) ctx else null,
                                route = if (animationsOnly) "animations" else "knock",
                                error = null,
                                animationPackReady = heroStore.animationPackReady(mascotId),
                                packBusy = false,
                                packMessage = when {
                                    skippedCount > 0 -> "Готово ${batchActions.size - skippedCount} из ${batchActions.size}. Пропущено из-за истечения срока скачивания: $skippedCount."
                                    animationsOnly -> "Выбранные ${batchActions.size} анимаций готовы"
                                    else -> it.packMessage
                                },
                                animationBatchActions = batchActions,
                                animationBatchId = if (animationsOnly) workId.toString() else null,
                            )
                        }
                        publishAnimationLibrary(mascotId)
                        if (animationsOnly && ctx != null) pushWidget(ctx)
                        return@collectLatest
                    }
                    WorkInfo.State.FAILED,
                    WorkInfo.State.CANCELLED -> {
                        val partialId = info.outputData.getString(MascotGenerationWorker.KEY_PARTIAL_MASCOT_ID)
                        val partial = partialId?.let { id ->
                            heroStore.baseFile(id)?.let { file ->
                                MascotDto(
                                    id = id,
                                    name = savedHeroName(id, previous),
                                    status = if (animationsOnly) "READY" else "AWAITING_ACCEPTANCE",
                                    promptVersion = "on-device-gpt-image-2-character-contract-v5",
                                    previewUrl = file.toURI().toString(),
                                )
                            }
                        }
                        if (partial != null) {
                            if (animationsOnly) session.saveAcceptedMascot(partial.id)
                            else acceptanceWorkflow.saveDraft(partial.id)
                        }
                        val failure = info.outputData.getString(MascotGenerationWorker.KEY_ERROR)
                            ?: "Генерация была прервана"
                        if (!animationsOnly && _state.value.backgroundCreation) {
                            _state.update { it.withBackgroundCreationResult(partial, failure) }
                            return@collectLatest
                        }
                        restoreAfterGenerationFailure(partial ?: previous, failure)
                        if (animationsOnly) {
                            _state.update {
                                it.copy(
                                    route = "animations",
                                    packBusy = false,
                                    packMessage = "Генерация остановилась. Готовое сохранено — можно продолжить.",
                                    mascot = it.mascot?.let { hero ->
                                        hero.copy(stages = hero.stages + ("animations" to "failed"))
                                    },
                                )
                            }
                        }
                        return@collectLatest
                    }
                }
            }
        }
    }

    private fun restoreAfterGenerationFailure(previous: MascotDto?, message: String) {
        val restored = previous?.copy(name = savedHeroName(previous.id, previous))
        _state.update {
            it.copy(
                creating = false,
                busy = false,
                generationLabel = null,
                mascot = if (it.newCreationFlow && restored?.status == "READY") null else restored,
                name = restored?.name.orEmpty(),
                animationPackReady = previous?.id?.let(heroStore::animationPackReady) == true,
                route = "knock",
                error = message,
            )
        }
    }

    fun onName(value: String) = _state.update { it.copy(name = value) }

    fun generateStillPack(pack: Int) = requestPack("still", pack)

    fun generateVideoPack(pack: Int) = requestPack("video", pack)

    private fun requestPack(kind: String, pack: Int) {
        if (directMode()) return
        val mascot = _state.value.mascot ?: return
        if (mascot.status != "READY" || _state.value.packBusy) return
        viewModelScope.launch {
            _state.update { it.copy(packBusy = true, packMessage = null) }
            runCatching {
                if (kind == "still") api.generateStills(mascot.id, pack)
                else api.generateVideos(mascot.id, pack)
            }.onSuccess { result ->
                MediaRefreshWorker.enqueue(session.appContext, mascot.id, kind, result.queued)
                val prefix = if (kind == "still") "Статика" else "Видео"
                val blocked = if (result.blocked.isNotEmpty()) ", недоступно ${result.blocked.size}" else ""
                _state.update {
                    it.copy(
                        packBusy = false,
                        packMessage = "$prefix: готово ${result.ready.size}, в очереди ${result.queued.size}$blocked",
                    )
                }
            }.onFailure { error ->
                _state.update { it.copy(packBusy = false, packMessage = error.message ?: "Запрос не выполнен") }
            }
        }
    }

    fun accept() {
        val current = _state.value
        val mascot = current.mascot ?: return
        if (current.busy || current.creating || current.packBusy) return
        if (!current.greetingPending && mascot.status != "AWAITING_ACCEPTANCE") return
        if (current.greetingPending && !current.greetingCanResume) return
        // Lock before starting a coroutine: two rapid taps cannot authorize two jobs.
        _state.update { it.withGreetingStarted() }
        viewModelScope.launch {
            runCatching {
                val pending = acceptanceWorkflow.pending() ?: acceptanceWorkflow.request(mascot.id)?.takeUnless { it.completed }
                val request = if (pending != null) {
                    val work = withContext(Dispatchers.IO) { workManager.getWorkInfoById(pending.workId).get() }
                    if (work != null && work.state.isFinished && work.state != WorkInfo.State.SUCCEEDED) {
                        val blocked = nonResumableGreetingReason(pending)
                        if (blocked != null) {
                            _state.update { it.copy(creating = false, busy = false, greetingPending = true,
                                greetingCanResume = false, error = blocked) }
                            return@runCatching
                        }
                        acceptanceWorkflow.resume(mascot.id)
                    } else pending
                } else acceptanceWorkflow.begin(mascot.id, current.generationRoute)
                if (current.name.isNotBlank()) heroStore.saveMascotName(mascot.id, current.name)
                restoreGreeting(request)
            }.onFailure { error ->
                val persisted = acceptanceWorkflow.pending() != null
                _state.update { it.copy(busy = false, creating = false,
                    mascot = if (persisted) it.mascot else current.mascot,
                    greetingPending = persisted, newCreationFlow = if (persisted) false else current.newCreationFlow,
                    route = "knock", error = error.message) }
            }
        }
    }

    private suspend fun nonResumableGreetingReason(request: AcceptanceGreetingRequest): String? =
        withContext(Dispatchers.IO) {
            if (request.route != GenerationRoute.OPENROUTER_DIRECT ||
                heroStore.actionVideoFile(request.mascotId, "greeting") != null ||
                heroStore.openRouterVideoJobId(request.mascotId, "greeting") != null ||
                !heroStore.videoSubmissionStarted(request.token, "greeting")) return@withContext null
            val qa = heroStore.rejectedVideoQa(request.mascotId, "greeting")
            if (qa != null) {
                "Приветствие создано, но не прошло проверку: ${qa.blockingIssues.joinToString("; ")}. " +
                    "Исходное видео сохранено. Повторный платный запрос не отправлялся."
            } else {
                "Не удалось восстановить состояние задания. Герой сохранён. " +
                    "Повторный платный запрос не отправлялся; проверьте результат в сервисе генерации."
            }
        }

    private suspend fun restoreGreeting(request: AcceptanceGreetingRequest) {
        val id = request.mascotId
        val base = heroStore.baseFile(id)
        val previousPreview = _state.value.mascot?.takeIf { it.id == id }?.previewUrl
        val preview = base?.toURI()?.toString() ?: previousPreview ?: if (request.route == GenerationRoute.TEAM_SERVER) {
            runCatching { api.getMascot(id).previewUrl }.getOrNull()
        } else null
        val mascot = MascotDto(id = id, name = savedHeroName(id), status = "READY",
            previewUrl = preview)
        _state.update { it.copy(ready = true, route = "knock", mascot = mascot,
            name = mascot.name.orEmpty(), context = null, greetingPending = true,
            creating = true, busy = true, packBusy = false, error = null, greetingCanResume = true,
            animationBatchActions = listOf("greeting"), animationBatchId = request.workId.toString(),
            animationPackReady = heroStore.animationPackReady(id),
            generationLabel = "Готовим приветствие — одну анимацию…") }
        if (heroStore.actionVideoFile(id, "greeting") != null) {
            finishGreeting(mascot)
            return
        }
        session.saveAcceptedMascot(id)
        acceptanceWorkflow.clearDraft(id)
        val existing = withContext(Dispatchers.IO) { workManager.getWorkInfoById(request.workId).get() }
        if (existing != null && existing.state.isFinished && existing.state != WorkInfo.State.SUCCEEDED) {
            val blocked = nonResumableGreetingReason(request)
            if (blocked != null) {
                _state.update { it.copy(creating = false, busy = false, greetingPending = true,
                    greetingCanResume = false, greetingCanRunInBackground = true, error = blocked) }
                return
            }
        }
        if (existing == null) {
            heroStore.saveAnimationBatch(id, request.workId.toString(), listOf("greeting"))
            val work = OneTimeWorkRequestBuilder<AcceptanceGreetingWorker>()
                .setId(request.workId)
                .setInputData(workDataOf(AcceptanceGreetingWorker.KEY_ID to id))
                .apply { if (BuildConfig.USE_KANDINSKY) setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS) }
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            withContext(Dispatchers.IO) {
                workManager.enqueueUniqueWork(AcceptanceGreetingWorker.uniqueName(id), ExistingWorkPolicy.KEEP, work).result.get()
            }
        }
        greetingObserver?.cancel()
        _state.update { it.copy(greetingCanRunInBackground = true) }
        greetingObserver = viewModelScope.launch {
            val info = workManager.getWorkInfoByIdFlow(request.workId).filterNotNull().first { it.state.isFinished }
            val failure = if (info.state == WorkInfo.State.SUCCEEDED) {
                runCatching { finishGreeting(mascot) }.exceptionOrNull()?.message
            } else info.outputData.getString(AcceptanceGreetingWorker.KEY_ERROR)
                ?: "Приветствие прервалось. Герой сохранён; можно продолжить прежнее задание."
            val blocked = if (failure != null) nonResumableGreetingReason(request) else null
            if (failure != null && _state.value.mascot?.id == id && _state.value.greetingPending) _state.update {
                it.copy(creating = false, busy = false, greetingPending = true,
                    greetingCanResume = blocked == null, error = blocked ?: failure)
            }
        }
    }

    fun deferGreeting() {
        if (_state.value.creating || _state.value.busy || !_state.value.greetingPending) return
        viewModelScope.launch {
            val pending = acceptanceWorkflow.pending() ?: return@launch
            val id = pending.mascotId
            val file = heroStore.baseFile(id) ?: return@launch
            acceptanceWorkflow.defer(pending.mascotId)
            session.saveAcceptedMascot(id)
            acceptanceWorkflow.clearDraft(id)
            greetingObserver?.cancel()
            val ctx = localContext(id)
            _state.update { it.copy(mascot = MascotDto(id = id, name = savedHeroName(id), status = "READY",
                previewUrl = file.toURI().toString()), context = ctx, name = savedHeroName(id).orEmpty(),
                greetingPending = false, creating = false, busy = false, error = null,
                generationLabel = null, route = "knock") }
        }
    }

    private suspend fun finishGreeting(mascot: MascotDto) {
        check(heroStore.actionVideoFile(mascot.id, "greeting") != null) { "Приветствие ещё не сохранено" }
        session.saveAcceptedMascot(mascot.id)
        acceptanceWorkflow.complete(mascot.id)
        val record = behavior?.refresh(com.generativemascot.app.state.StateEvent.CREATED, fetchExternal = false)
        val ctx = if (record != null) contextForRecord(mascot.id, record) else localContext(mascot.id)
        val welcome = if (behavior == null) foregroundWelcome.requestGreeting() else null
        val name = savedHeroName(mascot.id, mascot)
        _state.update { it.copy(mascot = mascot.copy(status = "READY", name = name), name = name.orEmpty(), context = ctx,
            creating = false, busy = false, greetingPending = false, generationLabel = null,
            error = null, route = if (it.route == "animations" || it.route == "settings") it.route else "knock",
            welcomeRequestId = welcome,
            animationBatchActions = listOf("greeting"), animationPackReady = heroStore.animationPackReady(mascot.id)) }
        publishAnimationLibrary(mascot.id)
        pushWidget(ctx)
    }

    fun onOpenedFromWidget() {
        if (_state.value.greetingPending) return
        viewModelScope.launch { loadContext(interact = true) }
    }

    fun pollProgress() {
        if (directMode() || _state.value.greetingPending) return
        val mascot = _state.value.mascot ?: return
        val token = generateSeq
        val mascotId = mascot.id
        if (_state.value.route != "knock" && _state.value.route != "progress") return
        viewModelScope.launch {
            runCatching { api.getMascot(mascotId) }
                .onSuccess { current ->
                    if (token != generateSeq) return@onSuccess
                    if (_state.value.mascot?.id != mascotId) return@onSuccess
                    if (current.status == "RETIRED") return@onSuccess
                    if (current.status == "FAILED_FINAL") {
                        val acceptedId = session.acceptedMascotId()
                        if (acceptedId != null && acceptedId != current.id) {
                            val restored = runCatching { api.getMascot(acceptedId) }.getOrNull()
                                ?.copy(status = "READY")
                                ?: heroStore.baseFile(acceptedId)?.let {
                                    MascotDto(id = acceptedId, status = "READY")
                                }
                            if (restored != null) {
                                session.saveMascot(restored.id)
                                val restoredContext = loadContext(interact = false)
                                _state.update {
                                    it.copy(
                                        mascot = restored,
                                        context = restoredContext,
                                        creating = false,
                                        busy = false,
                                        route = "knock",
                                        error = "Новый герой не сгенерировался. Вернули предыдущего героя.",
                                    )
                                }
                                return@onSuccess
                            }
                        }
                    }
                    val waiting = waitingForHero(current)
                    val timedOut = waiting &&
                        generateStartedAt > 0L &&
                        System.currentTimeMillis() - generateStartedAt > GENERATE_TIMEOUT_MS
                    if (timedOut || current.status == "FAILED_FINAL") generationGaveUp = true
                    val stuck = generationGaveUp && waiting
                    val failed = current.status == "FAILED_FINAL" || timedOut || stuck
                    val route = routeFor(current.status)
                    val ctx = if (current.status == "READY") loadContext(interact = true) else _state.value.context
                    _state.update {
                        it.copy(
                            mascot = current,
                            route = route,
                            busy = false,
                            creating = waiting && !generationGaveUp,
                            context = ctx,
                            name = current.name.orEmpty(),
                            error = when {
                                current.status == "FAILED_FINAL" ->
                                    "Не удалось сгенерировать нового героя"
                                timedOut || stuck -> "Генератор сейчас не отвечает. Постучите ещё раз."
                                else -> null
                            },
                        )
                    }
                }
        }
    }

    private var lastWidgetPush: String? = null

    private suspend fun persistAcceptedHero(ready: MascotDto) {
        cacheHero(ready.id)
        val ctx = loadContext(interact = true)
        _state.update { it.copy(busy = false, mascot = ready, route = "knock", context = ctx) }
        if (ctx != null) pushWidget(ctx)
    }

    private fun cacheHero(mascotId: String) {
        viewModelScope.launch {
            if (!directMode()) runCatching { heroStore.sync(api, mascotId) }
            runCatching { updateMascotWidgets(session.appContext) }
        }
    }

    fun refreshQuietly() {
        refreshServerConnection()
        if (_state.value.greetingPending) return
        viewModelScope.launch { loadContext(interact = false) }
    }

    fun openAnimationLibrary() {
        _state.update { it.copy(route = "animations") }
        refreshAnimationLibrary()
    }

    fun completeAnimations(requestedCount: Int) = startAnimationBatch(requestedCount)

    fun generateAllChatAnimations() {
        val mascot = _state.value.mascot ?: return
        val actions = com.generativemascot.app.data.chatReactionActions.distinct()
        val ready = heroStore.actionVideoUrls(mascot.id).keys
        if (actions.all(ready::contains)) {
            refreshAnimationLibrary()
            return
        }
        startAnimationBatch(actions.size, eligibleActions = actions)
    }

    fun generateSingleAnimation(action: String) {
        if (action in HeroLocalStore.LIBRARY_VIDEO_ACTIONS) {
            startAnimationBatch(1, selectedAction = action)
        }
    }

    fun repairRejectedAnimation(action: String) {
        val current = _state.value
        val id = current.mascot?.id ?: return
        if (current.packBusy || current.creating || current.greetingPending ||
            current.deletingHeroId != null || action !in HeroLocalStore.LIBRARY_VIDEO_ACTIONS) return
        _state.update { it.copy(packBusy = true, repairingAnimation = action, packMessage = null, error = null) }
        viewModelScope.launch {
            try {
                val repaired = heroStore.repairRejectedVideo(id, action)
                _state.update {
                    if (it.mascot?.id != id) it.copy(packBusy = false, repairingAnimation = null, packMessage = null)
                    else it.copy(
                        packBusy = false,
                        repairingAnimation = null,
                        packMessage = if (repaired) "Ролик восстановлен" else null,
                        error = if (repaired) null else "Не удалось найти плавный стык в сохранённом ролике.",
                        mascot = if (repaired) it.mascot?.let { hero ->
                            hero.copy(stages = hero.stages + ("animations" to "partial"))
                        } else it.mascot,
                    )
                }
                if (repaired && _state.value.mascot?.id == id) publishAnimationLibrary(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update {
                    it.copy(packBusy = false, repairingAnimation = null, error = "Не удалось сохранить исправленный ролик.")
                }
            }
        }
    }

    private fun startAnimationBatch(
        requestedCount: Int,
        selectedAction: String? = null,
        eligibleActions: List<String>? = null,
    ) {
        if (selectedAction != null && !directMode()) return
        val mascot = _state.value.mascot ?: return
        val animationStage = mascot.stages["animations"]
        if (
            _state.value.creating ||
            _state.value.greetingPending ||
            _state.value.packBusy ||
            animationStage == "running" ||
            heroStore.animationPackReady(mascot.id)
        ) return
        val skipped = if (BuildConfig.USE_KANDINSKY) {
            HeroLocalStore.LIBRARY_VIDEO_ACTIONS.filter { heroStore.skipExpiredAnimation(mascot.id, it) }.toSet()
        } else emptySet()
        val actions = runCatching {
            planAnimationBatch(
                heroStore.actionVideoUrls(mascot.id).keys + skipped,
                HeroLocalStore.LIBRARY_VIDEO_ACTIONS.filter {
                    heroStore.openRouterVideoJobId(mascot.id, it) != null
                }.toSet(),
                requestedCount,
                eligibleActions = eligibleActions ?: when {
                    selectedAction != null -> listOf(selectedAction)
                    directMode() -> ANIMATION_BATCH_ORDER
                    else -> HeroLocalStore.LEGACY_LIBRARY_VIDEO_ACTIONS
                },
                priorityActions = if (requestedCount == 2 && heroStore.characterChoice(mascot.id)?.type == "person") {
                    listOf("idle", "thinking")
                } else if (requestedCount == 1 && heroStore.actionVideoFile(mascot.id, "idle") != null &&
                    heroStore.actionVideoFile(mascot.id, "thinking") != null) {
                    listOf("typing_reaction")
                } else emptyList(),
            )
        }.getOrElse { error ->
            _state.update { it.copy(error = error.message) }
            return
        }
        if (actions.isEmpty()) {
            refreshAnimationLibrary()
            if (skipped.isNotEmpty()) _state.update { it.copy(error = "Срок скачивания истёк. Пропущенные ролики повторно не оплачивались.") }
            return
        }
        if (!directMode()) {
            val batchId = UUID.randomUUID().toString()
            _state.update {
                it.copy(
                    route = "animations",
                    packBusy = true,
                    packMessage = "Запускаем ${actions.size} анимаций…",
                    animationBatchActions = actions,
                    animationBatchId = batchId,
                    error = null,
                    mascot = mascot.copy(
                        stages = mascot.stages + ("animations" to "running"),
                    ),
                )
            }
            viewModelScope.launch {
                runCatching { api.generateVideos(mascot.id, actions.size) }
                    .onSuccess { result ->
                        val selected = result.requested.ifEmpty { actions }
                        MediaRefreshWorker.enqueue(
                            session.appContext,
                            mascot.id,
                            "video",
                            (result.requested + result.queued).distinct(),
                        )
                        val ready = result.ready.distinct().size
                        val stage = when {
                            result.blocked.isNotEmpty() -> "failed"
                            result.queued.isNotEmpty() -> "running"
                            ready >= ANIMATION_PACK_SIZE -> "ready"
                            else -> "partial"
                        }
                        _state.update {
                            it.copy(
                                route = "animations",
                                packBusy = false,
                                animationBatchActions = selected,
                                packMessage = if (stage == "ready" || stage == "partial") {
                                    "Выбранные ${selected.size} анимаций готовы"
                                } else {
                                    "Создаём партию из ${selected.size} · всего готово $ready из $ANIMATION_PACK_SIZE"
                                },
                                mascot = mascot.copy(
                                    status = "READY",
                                    stages = mascot.stages + ("animations" to stage),
                                ),
                                error = null,
                            )
                        }
                        refreshAnimationLibrary()
                    }
                    .onFailure { error ->
                        val rejected = error is retrofit2.HttpException && error.code() in listOf(400, 401, 403, 404, 409, 429)
                        _state.update {
                            it.copy(
                                route = "animations",
                                packBusy = false,
                                mascot = if (rejected) mascot else it.mascot,
                                error = if (error is retrofit2.HttpException && error.code() == 400) {
                                    "Сервер ещё не поддерживает эту партию — нужен его апдейт. Другие анимации вместо выбранных не запускались."
                                } else "Не удалось проверить запуск: ${error.message ?: "нет связи с сервером"}",
                                animationBatchActions = if (rejected) emptyList() else it.animationBatchActions,
                                packMessage = if (error is retrofit2.HttpException && error.code() == 400) {
                                    "Сервер ещё не поддерживает эту партию — нужен его апдейт. Другие анимации вместо выбранных не запускались."
                                } else "Не удалось проверить запуск: ${error.message ?: "нет связи с сервером"}",
                            )
                        }
                        // The request may have reached the server even if the response was lost.
                        // Refresh first; never offer a second paid start while the server says
                        // the original batch is still running.
                        refreshAnimationLibrary()
                    }
            }
            return
        }
        _state.update {
            it.copy(
                route = "animations",
                creating = true,
                busy = false,
                packBusy = true,
                packMessage = "Создаём ${actions.size} анимаций; готовое сохраняется после каждого ролика",
                generationLabel = "Создаём ${actions.size} анимаций…",
                error = null,
                mascot = mascot.copy(
                    status = "READY",
                    stages = mascot.stages + ("animations" to "running"),
                ),
            )
        }
        if (directMode()) {
            runCatching { enqueueOnDeviceGeneration(mascot, animationsOnly = true, actions = actions) }
                .onFailure { error ->
                    restoreAfterGenerationFailure(mascot, error.message ?: "Не удалось сохранить партию")
                    _state.update { it.copy(packBusy = false) }
                }
            return
        }
    }

    fun refreshHeroLibrary() {
        viewModelScope.launch {
            val activeId = session.acceptedMascotId() ?: session.mascotId()
            fun localItems(ids: List<String>, names: Map<String, MascotDto>): List<HeroLibraryItem> =
                ids.distinct().filter { it !in acceptanceWorkflow.unacceptedIds() && !heroStore.isDeleted(it) }.mapNotNull { id ->
                    val base = heroStore.baseFile(id)
                    val frames = heroStore.sequenceFiles(id, "base")
                    if (base == null && frames.isEmpty()) return@mapNotNull null
                    HeroLibraryItem(
                        id = id,
                        name = resolveHeroName(id, heroStore.mascotName(id),
                            currentMascot = _state.value.mascot, libraryName = names[id]?.name),
                        baseFrames = frames.map { it.toURI().toString() },
                        baseStill = base?.toURI()?.toString(),
                        active = id == activeId,
                    )
                }

            // Show cached heroes instantly; remote refresh must never leave the
            // picker on an empty loading screen.
            _state.update { it.copy(heroLibrary = localItems(heroStore.localMascotIds(), emptyMap())) }
            if (directMode()) return@launch
            val remote = try {
                api.mascotLibrary().also { _state.update { it.copy(serverMessage = null) } }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { emptyList() }
            val remoteById = remote.associateBy { it.id }
            val ids = (remote.map { it.id } + heroStore.localMascotIds()).distinct()
            _state.update { it.copy(heroLibrary = localItems(ids, remoteById)) }
            remote.forEach { hero ->
                if (heroStore.isDeleted(hero.id)) return@forEach
                runCatching { heroStore.sync(api, hero.id) }
                _state.update { it.copy(heroLibrary = localItems(ids, remoteById)) }
            }
        }
    }

    fun selectLibraryHero(mascotId: String) = selectLibraryHero(mascotId, openAnimations = false)

    fun openAnimationLibraryForHero(mascotId: String?) {
        if (mascotId == null || mascotId == _state.value.mascot?.id) {
            openAnimationLibrary()
        } else {
            selectLibraryHero(mascotId, openAnimations = true)
        }
    }

    private fun selectLibraryHero(mascotId: String, openAnimations: Boolean) {
        if (_state.value.greetingPending || _state.value.deletingHeroId != null || heroStore.isDeleted(mascotId)) return
        if (_state.value.mascot?.id == mascotId) {
            if (openAnimations) openAnimationLibrary()
            return
        }
        val selectionToken = ++heroSelectionSeq
        val libraryItem = _state.value.heroLibrary.firstOrNull { it.id == mascotId }
        viewModelScope.launch {
            session.saveAcceptedMascot(mascotId)
            val ctx = localContext(mascotId)
            if (selectionToken != heroSelectionSeq) return@launch
            val localSelected = MascotDto(
                id = mascotId,
                name = savedHeroName(mascotId),
                status = "READY",
                promptVersion = "local-library",
                previewUrl = libraryItem?.baseStill
                    ?: heroStore.baseFile(mascotId)?.toURI()?.toString(),
            )
            // Local files are the source of truth for display. Switch in one
            // atomic state update before waiting for the server, so selection
            // feels immediate and the previous hero cannot flash back in.
            _state.update {
                it.copy(
                    mascot = localSelected,
                    name = localSelected.name.orEmpty(),
                    packMessage = null,
                    animationBatchId = heroStore.latestAnimationBatchId(mascotId),
                    animationBatchActions = heroStore.latestAnimationBatchId(mascotId)
                        ?.let(heroStore::animationBatchActions).orEmpty(),
                    context = ctx,
                    animationPackReady = heroStore.animationPackReady(mascotId),
                    route = if (openAnimations) "animations" else "knock",
                    heroLibrary = it.heroLibrary.map { hero -> hero.copy(active = hero.id == mascotId) },
                )
            }
            publishAnimationLibrary(mascotId)
            if (openAnimations) refreshAnimationLibrary()
            if (directMode()) return@launch

            val remoteSelected = runCatching { api.activate(mascotId) }.getOrNull()
                ?: runCatching { api.getMascot(mascotId) }.getOrNull()
            if (selectionToken != heroSelectionSeq) return@launch
            remoteSelected?.let { selected ->
                val resolvedName = savedHeroName(mascotId, selected)
                _state.update {
                    it.copy(
                        mascot = selected.copy(status = "READY", name = resolvedName),
                        name = resolvedName.orEmpty(),
                    )
                }
            }
            runCatching { heroStore.sync(api, mascotId) }
        }
    }

    fun clearDeleteHeroError() = _state.update { it.copy(deleteHeroError = null) }

    fun deleteHero(mascotId: String) {
        val current = _state.value
        if (current.mascot?.id != mascotId || current.deletingHeroId != null) return
        if (current.creating || current.packBusy || current.greetingPending || current.backgroundCreation) {
            _state.update { it.copy(deleteHeroError = "Дождитесь завершения создания анимаций.") }
            return
        }
        ++heroSelectionSeq
        _state.update { it.copy(deletingHeroId = mascotId, deleteHeroError = null) }
        viewModelScope.launch {
            try {
                val activeGeneration = withContext(Dispatchers.IO) {
                    workManager.getWorkInfosForUniqueWork(MascotGenerationWorker.UNIQUE_WORK_NAME)
                        .get().any { !it.state.isFinished }
                }
                check(!activeGeneration) { "Дождитесь завершения создания анимаций." }
                if (!directMode()) {
                    val existsOnServer = try { api.getMascot(mascotId); true }
                    catch (error: retrofit2.HttpException) {
                        if (error.code() == 404) false else throw error
                    }
                    if (existsOnServer) {
                        val response = api.deleteMascot(mascotId)
                        check(response.isSuccessful) {
                            if (response.code() == 409) "Дождитесь завершения создания анимаций."
                            else "Не удалось удалить персонажа на сервере. Попробуйте позже."
                        }
                    }
                }
                heroStore.deleteMascot(mascotId)
                val nextId = heroStore.localMascotIds().firstOrNull { it !in acceptanceWorkflow.unacceptedIds() }
                session.replaceDeletedMascot(mascotId, nextId)
                if (com.generativemascot.app.overlay.OverlaySession.hero(session.appContext) == mascotId) {
                    com.generativemascot.app.overlay.MascotOverlayService.stop(session.appContext)
                }
                val next = nextId?.let { id -> MascotDto(id = id, name = heroStore.mascotName(id), status = "READY",
                    promptVersion = "local-library", previewUrl = heroStore.baseFile(id)?.toURI()?.toString()) }
                val nextContext = nextId?.let { runCatching { localContext(it) }.getOrNull() }
                _state.update { state -> state.copy(
                    mascot = next, name = next?.name.orEmpty(), context = nextContext, route = "knock",
                    deletingHeroId = null, deleteHeroError = null, error = null, packMessage = null,
                    animationLibrary = emptyMap(), animationBatchId = null, animationBatchActions = emptyList(),
                    animationPackReady = nextId?.let(heroStore::animationPackReady) == true,
                    heroLibrary = state.heroLibrary.filterNot { it.id == mascotId }.map { it.copy(active = it.id == nextId) },
                ) }
                if (nextId != null) publishAnimationLibrary(nextId)
                refreshHeroLibrary()
                runCatching { updateMascotWidgets(session.appContext) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                _state.update { it.copy(deletingHeroId = null,
                    deleteHeroError = error.message?.takeIf { message -> message.startsWith("Дождитесь") || message.startsWith("Не удалось удалить") }
                        ?: "Не удалось удалить персонажа. Проверьте соединение и попробуйте снова.") }
            }
        }
    }

    fun closeAnimationLibrary() = _state.update { it.copy(route = "knock") }

    fun refreshAnimationLibrary() {
        viewModelScope.launch {
            val pendingId = _state.value.mascot?.id?.takeIf { _state.value.greetingPending }
            val mascotId = pendingId ?: session.acceptedMascotId() ?: session.mascotId() ?: return@launch
            publishAnimationLibrary(mascotId)
            if (pendingId != null) return@launch // The greeting worker owns this job's sync and acceptance.
            if (!directMode()) {
                runCatching { api.getMascot(mascotId) }.getOrNull()?.let { remote ->
                    val resolvedName = savedHeroName(mascotId, remote)
                    _state.update { current ->
                        if (current.mascot?.id == mascotId) current.copy(mascot = remote.copy(name = resolvedName)) else current
                    }
                }
                runCatching { heroStore.sync(api, mascotId) }
            }
            publishAnimationLibrary(mascotId)
        }
    }

    private fun publishAnimationLibrary(mascotId: String) {
        val resolvedName = savedHeroName(mascotId)
        val library = ANIMATION_STATE_KEYS.associateWith { stateKey ->
            heroStore.librarySequenceFiles(mascotId, stateKey).map { it.toURI().toString() }
        }
        _state.update {
            it.copy(
                mascot = it.mascot?.let { hero ->
                    if (hero.id == mascotId) hero.copy(name = resolvedName) else hero
                },
                animationLibrary = library,
                animationPackReady = heroStore.animationPackReady(mascotId),
            )
        }
    }

    private suspend fun loadContext(interact: Boolean): ContextDto? {
        val selectedId = session.acceptedMascotId() ?: return null
        val rawContext = localContext(selectedId)
        _state.update { if (it.mascot?.id == selectedId) it.copy(context = rawContext) else it }
        val mascotId = session.acceptedMascotId() ?: session.mascotId()
        if (!directMode() && mascotId != null) {
            runCatching { heroStore.sync(api, mascotId) }
        }
        val frames = mascotId?.let { heroStore.playbackSequenceFiles(it, rawContext.stateKey) }.orEmpty()
        val still = mascotId?.let { heroStore.stateFile(it, rawContext.stateKey) }
            ?: mascotId?.let { heroStore.baseFile(it) }
        val ctx = rawContext.copy(
            stillUrl = still?.toURI()?.toString() ?: rawContext.stillUrl,
            // PngSequence intentionally reads local files.  Prefer the synced
            // sequence even when the backend also returns public frame URLs.
            animationFrames = if (frames.isEmpty()) rawContext.animationFrames else frames.map { it.toURI().toString() },
            animationFps = if (frames.isEmpty()) rawContext.animationFps else HeroLocalStore.FULL_FRAME_FPS,
        )
        return ctx.also {
        if (_state.value.mascot?.id == selectedId) {
            _state.update { if (it.mascot?.id == selectedId) it.copy(context = ctx) else it }
            pushWidget(ctx)
        }
    }
    }

    private suspend fun localContext(mascotId: String): ContextDto {
        behavior?.let { coordinator ->
            return contextForRecord(mascotId, coordinator.refresh(fetchExternal = false))
        }
        val stateKey = "idle" // Test/preview contexts without MascotApp do not choose states.
        val still = heroStore.stateFile(mascotId, stateKey) ?: heroStore.baseFile(mascotId)
        val frames = heroStore.playbackSequenceFiles(mascotId, stateKey)
        return ContextDto(
            stateKey = stateKey,
            reasonCode = "local_context",
            reasonText = "Состояние выбрано на телефоне",
            cityName = MOSCOW_NAME,
            stillUrl = still?.toURI()?.toString(),
            animationUrl = heroStore.actionVideoFile(mascotId, "idle")?.toURI()?.toString()
                ?: heroStore.performanceVideoFile(mascotId)?.toURI()?.toString(),
            animationFrames = frames.map { it.toURI().toString() },
            animationFps = HeroLocalStore.FULL_FRAME_FPS,
        )
    }

    private fun contextForRecord(mascotId: String, record: com.generativemascot.app.state.StateRecord): ContextDto {
        val action = com.generativemascot.app.state.renderedAction(record, heroStore.actionVideoUrls(mascotId).keys)
        return ContextDto(stateKey = action, reasonCode = record.triggerReason,
            reasonText = "${record.currentStateId.name}: ${record.triggerReason}", cityName = MOSCOW_NAME,
            stillUrl = (heroStore.stateFile(mascotId, action) ?: heroStore.baseFile(mascotId))?.toURI()?.toString(),
            animationUrl = heroStore.actionVideoFile(mascotId, action)?.toURI()?.toString()
                ?: heroStore.performanceVideoFile(mascotId)?.toURI()?.toString(),
            animationFrames = heroStore.playbackSequenceFiles(mascotId, action).map { it.toURI().toString() },
            animationFps = HeroLocalStore.FULL_FRAME_FPS)
    }

    private suspend fun pushWidget(ctx: ContextDto) {
        val mascotId = session.acceptedMascotId() ?: session.mascotId()
        if (!directMode() && mascotId != null) {
            runCatching { heroStore.sync(api, mascotId) }
        }
        val key = "${behavior?.store?.current?.revision}|${ctx.stateKey}|${ctx.stillUrl}|${ctx.animationFrames.size}"
        if (key == lastWidgetPush) return
        lastWidgetPush = key
        runCatching { updateMascotWidgets(session.appContext) }
    }
    fun openSettings() = _state.update {
        it.copy(
            route = "settings",
            openRouterKeyDraft = "",
            openRouterMessage = null,
            generationRoute = if (directMode()) GenerationRoute.OPENROUTER_DIRECT else GenerationRoute.TEAM_SERVER,
            openRouterKeyPresent = openRouterSettings.hasApiKey(),
        )
    }
    fun backToHero() = _state.update { it.copy(route = "knock") }

    fun onOpenRouterKey(value: String) = _state.update {
        it.copy(openRouterKeyDraft = value.trim().take(256), openRouterMessage = null)
    }

    fun useTeamServer() {
        if (_state.value.creating || _state.value.packBusy) return
        openRouterSettings.setRoute(GenerationRoute.TEAM_SERVER)
        _state.update {
            it.copy(
                generationRoute = GenerationRoute.TEAM_SERVER,
                openRouterMessage = "Новые генерации пойдут через командный сервер",
            )
        }
    }

    fun saveAndUseOpenRouterKey() {
        if (_state.value.creating || _state.value.packBusy || _state.value.openRouterChecking) return
        val draft = _state.value.openRouterKeyDraft
        val candidate = draft.takeIf { it.isNotBlank() } ?: openRouterSettings.apiKey()
        if (candidate == null) {
            _state.update { it.copy(openRouterMessage = "Вставьте ключ OpenRouter") }
            return
        }
        _state.update { it.copy(openRouterChecking = true, openRouterMessage = "Проверяем ключ без платной генерации…") }
        viewModelScope.launch {
            runCatching { openRouterVerifier.verify(candidate) }
                .onSuccess { check ->
                    if (draft.isNotBlank()) openRouterSettings.saveApiKey(candidate)
                    openRouterSettings.setRoute(GenerationRoute.OPENROUTER_DIRECT)
                    val balance = check.remainingUsd?.let { " · доступно $%.2f".format(it) }.orEmpty()
                    _state.update {
                        it.copy(
                            generationRoute = GenerationRoute.OPENROUTER_DIRECT,
                            openRouterKeyPresent = true,
                            openRouterKeyDraft = "",
                            openRouterChecking = false,
                            openRouterMessage = "Ключ подключён$balance. Новые генерации идут напрямую в OpenRouter.",
                        )
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            openRouterChecking = false,
                            openRouterMessage = error.message ?: "Не удалось проверить ключ",
                        )
                    }
                }
        }
    }

    fun removeOpenRouterKey() {
        if (_state.value.creating || _state.value.packBusy) return
        openRouterSettings.removeApiKey()
        _state.update {
            it.copy(
                generationRoute = GenerationRoute.TEAM_SERVER,
                openRouterKeyPresent = false,
                openRouterKeyDraft = "",
                openRouterMessage = "Ключ удалён с телефона",
            )
        }
    }

    fun saveName() {
        saveName(returnHome = true)
    }

    fun saveNameInPlace() {
        saveName(returnHome = false)
    }

    fun renameHero(mascotId: String, name: String) {
        val requestedName = name.trim()
        if (requestedName.isBlank() || (_state.value.mascot?.id != mascotId && _state.value.heroLibrary.none { it.id == mascotId })) return
        viewModelScope.launch {
            if (directMode()) {
                runCatching { heroStore.saveMascotName(mascotId, requestedName) }
                    .onSuccess { savedName -> _state.update { it.withSavedHeroName(mascotId, savedName) } }
                    .onFailure { error -> _state.update { it.copy(error = error.message ?: "Не удалось сохранить имя") } }
            } else {
                runCatching { api.rename(mascotId, NameBody(requestedName)) }
                    .onSuccess { updated ->
                        val savedName = updated.name?.takeIf { it.isNotBlank() } ?: requestedName
                        runCatching { heroStore.saveMascotName(mascotId, savedName) }
                        _state.update { it.withSavedHeroName(mascotId, savedName) }
                    }
                    .onFailure { error -> _state.update { it.copy(error = error.message ?: "Не удалось сохранить имя") } }
            }
        }
    }

    private fun saveName(returnHome: Boolean) {
        val mascot = _state.value.mascot ?: return
        val requestedName = _state.value.name
        viewModelScope.launch {
            if (directMode()) {
                runCatching { heroStore.saveMascotName(mascot.id, requestedName) }
                    .onSuccess { savedName ->
                        _state.update {
                            it.withSavedHeroName(mascot.id, savedName).copy(
                                route = if (returnHome && it.mascot?.id == mascot.id) "knock" else it.route,
                            )
                        }
                    }
                    .onFailure { error ->
                        _state.update { it.copy(error = error.message ?: "Не удалось сохранить имя") }
                    }
                return@launch
            }
            runCatching { api.rename(mascot.id, NameBody(requestedName)) }
                .onSuccess { updated ->
                    val savedName = updated.name?.takeIf { it.isNotBlank() } ?: requestedName.trim()
                    runCatching { heroStore.saveMascotName(mascot.id, savedName) }
                    _state.update {
                        it.withSavedHeroName(mascot.id, savedName).copy(
                            route = if (returnHome && it.mascot?.id == mascot.id) "knock" else it.route,
                        )
                    }
                }
                .onFailure { error ->
                    _state.update { it.copy(error = error.message ?: "Не удалось сохранить имя") }
                }
        }
    }

    fun deleteAccount() {
        viewModelScope.launch {
            if (!directMode()) runCatching { api.deleteAccount() }
            session.clear()
            _state.update {
                AppUiState(
                    ready = true,
                    route = "knock",
                    generationRoute = if (directMode()) GenerationRoute.OPENROUTER_DIRECT else GenerationRoute.TEAM_SERVER,
                    openRouterKeyPresent = openRouterSettings.hasApiKey(),
                )
            }
        }
    }

    companion object {
        fun routeFor(status: String) = when (status) {
            "AWAITING_ACCEPTANCE" -> "knock"
            "READY" -> "knock"
            "FAILED_FINAL" -> "knock"
            else -> "knock"
        }

        fun factory(
            api: MascotApi,
            session: SessionStore,
            heroStore: HeroLocalStore,
            openRouterSettings: OpenRouterSettingsStore,
        ) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AppViewModel(api, session, heroStore, openRouterSettings) as T
        }
    }
}
