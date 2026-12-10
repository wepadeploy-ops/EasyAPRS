package com.easyaprs

import android.app.Application
import android.content.Context
import com.easyaprs.aprs.AprsParser
import com.easyaprs.data.AprsRepository
import com.easyaprs.data.ContactStore
import com.easyaprs.data.GroupStore
import com.easyaprs.data.JsonGroupStorage
import com.easyaprs.data.JsonContactStorage
import com.easyaprs.data.JsonMessageStorage
import com.easyaprs.data.JsonStationStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.easyaprs.data.SettingsStore
import com.easyaprs.radio.RadioController
import com.easyaprs.service.Notifier
import com.easyaprs.web.WebManager
import org.osmdroid.config.Configuration
import java.io.File

class EasyAprsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        AppGraph.init(this)
        warmUpParser()
    }

    /**
     * Loads the APRS parser (and compiles its regexes) at startup instead of on the audio thread when the
     * first packet arrives. Also makes any Android-only regex incompatibility show up immediately.
     */
    private fun warmUpParser() {
        try {
            AprsParser.parseTnc2("N0CALL>APZEAP::N0CALL-1 :ack1")
            AprsParser.parseTnc2("N0CALL>S32U6T:`(_fn\"Oj/\"4T}")
        } catch (e: Throwable) {
            CrashReporter.recordNonFatal("APRS parser start-up", e)
        }
    }
}

/** App-wide singletons. The radio lives here; RadioService keeps the process alive while it runs. */
object AppGraph {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var settings: SettingsStore
        private set
    lateinit var repository: AprsRepository
        private set
    lateinit var contacts: ContactStore
        private set
    lateinit var groups: GroupStore
        private set
    lateinit var notifier: Notifier
        private set
    lateinit var radio: RadioController
        private set
    lateinit var web: WebManager
        private set

    /** Called from the crash handler: make sure the radio is not left transmitting. */
    fun emergencyPttOff() {
        if (::radio.isInitialized) radio.emergencyPttOff()
    }

    fun init(context: Context) {
        settings = SettingsStore(context)
        repository = AprsRepository(
            JsonMessageStorage(context.filesDir),
            JsonStationStorage(context.filesDir),
            settings.settings.value.stationRetentionMs,
        )
        // Drop stations past the retention period every minute, and at once when the setting changes.
        appScope.launch {
            settings.settings.map { it.stationRetentionMs }.distinctUntilChanged().collectLatest { retention ->
                while (true) {
                    repository.pruneStations(retention)
                    delay(60_000)
                }
            }
        }
        contacts = ContactStore(JsonContactStorage(context.filesDir))
        // Add the APRS service bots once; after that, deleting one is respected.
        val appPrefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)
        if (!appPrefs.getBoolean("service_contacts_added", false)) {
            contacts.addMissingServices()
            appPrefs.edit().putBoolean("service_contacts_added", true).apply()
        }
        groups = GroupStore(JsonGroupStorage(context.getSharedPreferences("groups", Context.MODE_PRIVATE)))
        if (!appPrefs.getBoolean("groups_seeded", false)) {
            groups.addIfMissing(GroupStore.defaults + GroupStore.usedIn(repository.messages.value))
            appPrefs.edit().putBoolean("groups_seeded", true).apply()
        }
        notifier = Notifier(context)
        radio = RadioController(context, settings, repository, contacts, notifier)

        // The web page server follows its setting (on/off and port).
        web = WebManager(context)
        appScope.launch {
            settings.settings.map { it.webEnabled to it.webPort }.distinctUntilChanged().collect { (enabled, port) ->
                web.apply(enabled, port)
            }
        }

        Configuration.getInstance().apply {
            load(context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
            userAgentValue = context.packageName
            osmdroidBasePath = File(context.filesDir, "osmdroid")
            osmdroidTileCache = File(context.cacheDir, "osmdroid-tiles")
        }
    }
}
