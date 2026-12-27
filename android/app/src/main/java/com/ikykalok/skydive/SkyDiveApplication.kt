package com.ikykalok.skydive

import android.app.Application
import com.ikykalok.skydive.core.agent.AgentController
import com.ikykalok.skydive.core.providers.LlmClient
import com.ikykalok.skydive.core.storage.CrashLogger
import com.ikykalok.skydive.core.storage.RunHistoryStore
import com.ikykalok.skydive.core.storage.SecureKeyStore
import com.ikykalok.skydive.core.update.AppUpdater
import com.ikykalok.skydive.core.voice.VoiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SkyDiveApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var keyStore: SecureKeyStore
        private set
    lateinit var historyStore: RunHistoryStore
        private set
    lateinit var llmClient: LlmClient
        private set
    lateinit var voiceController: VoiceController
        private set
    lateinit var appUpdater: AppUpdater
        private set
    lateinit var agentController: AgentController
        private set

    companion object {
        @Volatile
        private var instance: SkyDiveApplication? = null

        fun maybeInstance(): SkyDiveApplication? = instance
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        keyStore = SecureKeyStore(this)
        CrashLogger.installUncaughtHandler(this) { keyStore.allSavedSecrets() }
        historyStore = RunHistoryStore(this)
        llmClient = LlmClient()
        voiceController = VoiceController(this, llmClient.httpClient)
        appUpdater = AppUpdater(this, llmClient.httpClient)
        agentController = AgentController(
            context = this,
            keyStore = keyStore,
            historyStore = historyStore,
            llmClient = llmClient,
            voiceController = voiceController
        )
        val s = agentController.currentSettings()
        if (s.baseUrl.isNotBlank()) llmClient.warmConnection(s.baseUrl)
        appScope.launch { runCatching { appUpdater.checkForUpdates() } }
    }

    override fun onTerminate() {
        runCatching { voiceController.release() }
        super.onTerminate()
    }
}
