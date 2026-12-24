package app.plasmatv.tv.ui.settings

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import app.plasmatv.design.ContentZone
import app.plasmatv.design.NavRail
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.rememberFocusShell
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.ui.PlasmaTheme
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.long

/**
 * Remote-control walk through «Параметры TorrServer» against a loopback stand of the server API:
 * asserts the focused node after every key — the first focus lands on the first row of the group,
 * the D-pad walks the «Кеш» and «Сеть» rows and the retracker tabs, the reset dialog takes the focus
 * and gives it back to the button that opened it — and the write path: a stepper step reaches the
 * stand after the debounce, the reset restores the defaults. REV-PQ1 P1-1: with the stand holding
 * the settings request, Back during loading returns to the «Параметры» row and the late answer does
 * not move the focus of the user who left the page. REV-PQ1 P1-2: a step pressed less than the
 * debounce before Back still reaches the stand — leaving the page does not cancel the started edit.
 * REV-PQ1 P2-3: entering the retracker card by D-pad lands on the selected tab, not on the
 * geometric neighbour, so a stray OK never changes the mode. REV-PQ1 P2-4: «Изменить адрес» on the
 * error state closes the page and lands the focus on the «Адрес сервера» row, not on the menu.
 * REV-PQ1 P2-7: a late answer does not drag the focus back from the menu the user entered while
 * the page was loading — the block is hosted like the app shell, with the menu and the anchor.
 * Changes the engine mode and the address
 * of the installed debug app and restores them: a disposable emulator only.
 *
 * `mode=shots` only navigates the screenshot states, holding each one and printing `STATE:<name>`
 * to logcat; the screenshots are taken from the host with `adb exec-out screencap`.
 */
class TorrServerParamsFocusProbe : Instrumentation() {
    private lateinit var activity: ComponentActivity
    private lateinit var stand: TorrServerStand
    private val passed = mutableListOf<String>()
    private var mode = "test"
    private var language = "ru-RU"
    private var screenshotHoldMs = 20_000L
    private val container get() = (targetContext.applicationContext as PlasmaApp).container

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        mode = arguments?.getString("mode") ?: "test"
        if (mode == "shots") language = arguments?.getString("language") ?: language
        screenshotHoldMs = arguments?.getString("holdMs")?.toLongOrNull() ?: screenshotHoldMs
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            stand = TorrServerStand()
            // The activity first: it waits until the application container exists.
            activity = startActivitySync(Intent(targetContext, app.plasmatv.tv.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            waitForIdleSync()
            // The first query connects accessibility; Compose publishes its tree only after that.
            root()
            settle(1_000)
            runBlocking {
                container.settings.setAll(mapOf(SettingKeys.ENGINE_MODE to "external",
                    SettingKeys.TORRSERVER_URL to stand.url))
            }
            when (mode) {
                "shots" -> shots()
                else -> test()
            }
            restore()
            result.putString("passed", passed.joinToString("\n"))
            result.putInt("count", passed.size)
            runOnMainSync { activity.finish() }
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            runCatching { restore() }
            result.putString("passed", passed.joinToString("\n"))
            result.putString("failure", e.stackTraceToString())
            // The activity may never have started; touching it then crashes the process before the result.
            if (::activity.isInitialized) runCatching { runOnMainSync { activity.finish() } }
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            runCatching { stand.close() }
        }
    }

    private fun restore() = runBlocking {
        container.settings.setAll(mapOf(SettingKeys.ENGINE_MODE to "embedded", SettingKeys.TORRSERVER_URL to ""))
    }

    /** Focus walk with assertions: the whole page by D-pad, the stepper write and the reset dialog. */
    private fun test() {
        // REV-PQ1 P1-1: Back во время загрузки возвращает на строку «Параметры», поздний ответ
        // не двигает фокус ушедшего с страницы. Стенд держит get, пока шлюз не открыт.
        stand.armGetGate = true
        openParams()
        ok()
        check(stand.getArrived.await(10, TimeUnit.SECONDS)) {
            "the stand did not get the settings request: ${stand.summary()}"
        }
        back()
        settle(500)
        focus("Параметры", "Back during loading returns to the row that opened the page")
        stand.releaseGetGate = true
        settle(1_500) // the late answer lands while the page is closed
        focus("Параметры", "the late answer does not move the focus of the user who left the page")
        check("Адрес сервера" in screen()) {
            "Back during loading did not return to the section: ${screen()}"
        }
        passed += "P1-1: Back во время загрузки — строка «Параметры», поздний ответ фокус не тронул"

        // REV-PQ1 P1-2: шаг меньше 600 мс до Back не пропадает — отложенная запись живёт в
        // ViewModel, уход со страницы её не отменяет. Клавиши идут подряд, без settle: Back обязан
        // закрыть страницу раньше истечения дебаунса, иначе запись ушла бы до ухода и шаг был бы
        // ложно-зелёным. Стенд смешает 32 МБ в своё состояние — ниже обход начинается с умолчаний.
        stand.armGetGate = false
        ok()
        check(awaitText("Размер кеша")) { "the page did not load the settings from the stand; screen: ${screen()}; stand: ${stand.summary()}" }
        focus("Размер кеша", "the P1-2 block opens the page on the first row")
        sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT) // шаг 16 → 32 МБ; дебаунс начался сейчас
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)       // уход со страницы внутри окна 600 мс
        settle(1_500)
        check(stand.sets.any { it["CacheSize"]?.jsonPrimitive?.long == 33_554_432L }) {
            "the step was lost: leaving the page cancelled the debounced write; sets=${stand.sets}"
        }
        focus("Параметры", "Back after the step returns to the row that opened the page")
        stand.sets.clear()
        stand.resetState()
        passed += "P1-2: шаг меньше 600 мс до Back дошёл до стенда"

        // REV-Q3B-TAILS P2-1: сбой записи откатывает строку к серверному значению. Стенд отвечает
        // 500 на set: состояние не смешивается, в sets не пишется. Мутация M1 (удалён
        // LaunchedEffect(failedCount)) оставила бы строку с несохранённым «32 МБ» — здесь она краснеет.
        stand.failSet = true
        stand.requests.clear()
        ok()
        check(awaitText("Размер кеша")) { "the page did not load the settings from the stand; screen: ${screen()}; stand: ${stand.summary()}" }
        focus("Размер кеша", "the P2-1 block opens the page on the first row")
        right()                  // 16 → 32 МБ; дебаунс 600 мс, затем set → 500 и откат
        settle(1_500)            // окно дебаунса, ответ сервера и откат укладываются в него
        sees("16 МБ", "the failed write rolls the row back to the server value")
        check("32 МБ" !in screen()) {
            "the unsaved value is still on screen: ${screen()}; stand: ${stand.summary()}"
        }
        check(stand.requests.any { it.endsWith(" set") }) {
            "the row never wrote to the stand: ${stand.summary()}"
        }
        check(stand.sets.isEmpty()) {
            "the failed write landed in the stand state: ${stand.sets}"
        }
        check("\"CacheSize\":16777216" in stand.stateJson()) {
            "the stand lost the server value: ${stand.stateJson()}"
        }
        stand.failSet = false
        back()
        settle(500)
        focus("Параметры", "Back from the P2-1 block returns to the row that opened the page")
        passed += "P2-1: set → 500 — строка откатилась к серверному «16 МБ», стенд не тронут"

        // The normal walk starts by opening the page again; the stand answers at once now.
        ok()
        check(awaitText("Размер кеша")) { "the page did not load the settings from the stand; screen: ${screen()}; stand: ${stand.summary()}" }
        focus("Размер кеша", "first focus is on the first row of the group")
        sees("Кеш", "cache group")
        sees("Объём памяти под кеш раздачи", "first row description")

        // The step moves the value at once and reaches the stand after the debounce.
        right()
        settle(1_500)
        sees("32 МБ", "the step moves the value")
        check(stand.sets.any { it["CacheSize"]?.jsonPrimitive?.long == 33_554_432L }) {
            "the stand did not get the new cache size: ${stand.sets}"
        }
        sees("Настройки сохранены", "success toast")

        down(); focus("Предзагрузка", "down")
        down(); focus("Упреждающее чтение", "down")
        down(); focus("Кеш на диске", "down")
        sees("Хранить кеш раздачи на диске устройства", "disk row description")
        down(); focus("Путь сохранения", "down")
        down(); focus("Удалять кеш при закрытии", "down")
        sees("Очищать кеш при остановке сервера", "trash row description")
        down(); focus("Лимит соединений", "network group")
        down(); focus("Лимит загрузки", "down")
        down(); focus("Лимит отдачи", "down")
        down(); focus("Отключить отдачу", "down")
        // REV-PQ1 P2-3: вход в карточку всегда попадает на выбранную вкладку. В стенде
        // RetrackersMode=3 («Заменять»); до исправления геометрия фокус-поиска ставила фокус на
        // «Добавлять», и случайный OK менял режим. Ниже — детерминированный обход ряда от входа.
        down()
        focus("Заменять", "retracker entry lands on the selected tab")
        repeat(RETRACKER_TABS.lastIndex) { if (!focused().startsWith(RETRACKER_TABS.first())) left() }
        focus(RETRACKER_TABS.first(), "left reaches the first tab")
        RETRACKER_TABS.drop(1).forEach { tab -> right(); focus(tab, "right") }
        right(); focus(RETRACKER_TABS.last(), "right stops at the last tab")
        // Select the first tab back: a tab writes immediately, without the stepper debounce.
        repeat(RETRACKER_TABS.lastIndex) { left() }
        focus(RETRACKER_TABS.first(), "left walks the row back to the first tab")
        ok()
        settle(800)
        check(stand.sets.any { it["RetrackersMode"]?.jsonPrimitive?.int == 0 }) {
            "the stand did not get the new retracker mode: ${stand.sets}"
        }
        passed += "tab selection: «Не добавлять» written to the stand"
        down(); focus("Сбросить к умолчаниям", "down")

        ok()
        check(awaitText("Сбросить настройки TorrServer?")) { "the dialog did not open" }
        focus("Отмена", "the dialog opens with the focus on cancel")
        sees("Кеш, лимиты и режим ретрекеров вернутся к значениям по умолчанию TorrServer.", "the dialog explains the result")
        back()
        focus("Сбросить к умолчаниям", "cancel returns the focus to the button that opened it")

        ok()
        check(awaitText("Сбросить настройки TorrServer?")) { "the dialog did not open again" }
        right(); focus("Сбросить", "right moves to the dangerous action")
        ok()
        settle(1_500)
        check(stand.defs.get() == 1) { "the stand did not get the reset command: ${stand.defs.get()}" }
        check(stand.stateJson() == DEFAULT_JSON) { "the server state was not reset: ${stand.stateJson()}" }
        sees("Настройки сохранены", "reset toast")
        focus("Сбросить к умолчаниям", "the focus returns after the reset")

        back()
        settle(500)
        focus("Параметры", "Back returns to the row that opened the page")
        back()
        focus("Торрент-движок", "second Back returns to the section list")

        // REV-PQ1 P2-4: на странице ошибки «Изменить адрес» закрывает страницу и ведёт фокус к
        // строке «Адрес сервера», а не в меню. Стенд отвечает 500 на get — состояние ошибки страницы.
        stand.failGet = true
        right()
        var steps = 0
        while (!focused().startsWith("Параметры") && steps++ < 10) down()
        focus("Параметры", "the P2-4 block opens the page")
        ok()
        check(awaitText("Изменить адрес")) { "the error state did not appear: screen: ${screen()}" }
        focus("Повторить", "the error state focuses retry")
        right(); focus("Изменить адрес", "right reaches the address button")
        ok()
        settle(800)
        focus("Адрес сервера", "the address button lands on the address row")
        stand.failGet = false
        passed += "P2-4: «Изменить адрес» ведёт фокус к строке «Адрес сервера»"

        // REV-PQ1 P2-7: во время загрузки фокус уходит в меню (якорь шелла держит потерянный
        // фокус, «Влево» открывает меню); поздний ответ не имеет права выдёргивать фокус обратно
        // на страницу. Хост — шелл с меню: без него уводить фокус некуда, и сценарий не воспроизводится.
        stand.getArrived = CountDownLatch(1)
        stand.releaseGetGate = false
        stand.armGetGate = true
        openParams(withRail = true)
        ok()
        check(stand.getArrived.await(10, TimeUnit.SECONDS)) {
            "the stand did not get the settings request: ${stand.summary()}"
        }
        settle(500) // якорь шелла успевает принять потерянный фокус на скелетоне
        left()
        focus("Настройки", "Left during loading enters the menu")
        stand.releaseGetGate = true
        settle(1_500)
        check("Размер кеша" in screen()) { "the late answer never landed on the page: ${screen()}" }
        focus("Настройки", "the late answer does not drag focus out of the menu")
        passed += "P2-7: поздний ответ не выдёргивает фокус из меню"
    }

    /** The screenshot states: each one is held while the host captures the screen. */
    private fun shots() {
        openParams()
        marker("section")
        hold()
        ok()
        val cacheSize = if (language == "en-US") "Cache size" else "Размер кеша"
        check(awaitText(cacheSize)) { "the page did not load the settings from the stand; screen: ${screen()}; stand: ${stand.summary()}" }
        settle(1_000)
        marker("cache-top")
        hold()
        down(5)
        marker("cache-bottom")
        hold()
        down(4)
        marker("network")
        hold()
        down()
        marker("retracker-card")
        hold()
        down()
        ok()
        val resetTitle = if (language == "en-US") "Reset TorrServer settings?" else "Сбросить настройки TorrServer?"
        check(awaitText(resetTitle)) { "the dialog did not open" }
        settle(500)
        marker("reset-dialog")
        hold()
        back()
        marker("after-cancel")
        hold()
    }

    /** Section list → «Торрент-движок» → the «Параметры» row of the external engine. */
    private fun openParams(withRail: Boolean = false) {
        show(null, withRail)
        val english = language == "en-US"
        down(3); focus(if (english) "Torrent" else "Торрент", "section list")
        // The details of the section appear with the settings; the address field proves they are composed.
        check(awaitText(if (english) "Server address" else "Адрес сервера")) { "the TorrServer section did not load the settings" }
        right()
        var steps = 0
        val params = if (english) "Settings" else "Параметры"
        while (!focused().startsWith(params) && steps++ < 10) down()
        focus(params, "entry row")
    }

    private fun show(section: String?, withRail: Boolean = false) {
        runOnMainSync { activity.setContent { } }
        settle()
        runOnMainSync {
            activity.setContent {
                app.plasmatv.tv.ui.profile.ProfileLanguage(language) { PlasmaTheme {
                    val settings by container.settings.settings.collectAsState(initial = null)
                    val shell = rememberFocusShell()
                    Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                        if (withRail) {
                            // REV-PQ1 P2-7: хост как шелл приложения — меню с FocusShell и ContentZone;
                            // «Влево» из контента во время загрузки открывает меню.
                            ContentZone(shell) {
                                key(section) { SettingsScreen(container, settings, initialSection = section) }
                            }
                            NavRail(shell, current = "settings", onHome = {}, onCatalog = {}, onSearch = {},
                                onSettings = {}, onFavorites = {}, onHistory = {}, onBack = null)
                        } else {
                            key(section) { SettingsScreen(container, settings, initialSection = section) }
                        }
                    }
                } }
            }
        }
        settle(1_500)
    }

    private fun settle(ms: Long = 450) { waitForIdleSync(); SystemClock.sleep(ms); waitForIdleSync() }
    private fun press(code: Int) { sendKeyDownUpSync(code); settle() }
    private fun ok() = press(KeyEvent.KEYCODE_DPAD_CENTER)
    private fun down(times: Int = 1) = repeat(times) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
    private fun left() = press(KeyEvent.KEYCODE_DPAD_LEFT)
    private fun right() = press(KeyEvent.KEYCODE_DPAD_RIGHT)
    private fun back() = press(KeyEvent.KEYCODE_BACK)

    private fun root(): AccessibilityNodeInfo? {
        // The client-side cache lags behind focus changes made by the keys just sent.
        if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        return uiAutomation.rootInActiveWindow?.also { it.refresh() }
    }

    private fun texts(node: AccessibilityNodeInfo?, into: MutableList<String>) {
        if (node == null) return
        (node.text ?: node.contentDescription)?.let { into += it.toString().replace("\u2060", "") }
        for (i in 0 until node.childCount) texts(node.getChild(i), into)
    }

    private fun focusedNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        for (i in 0 until node.childCount) focusedNode(node.getChild(i))?.let { return it }
        return node.takeIf { it.isFocused }
    }

    private fun focused(): String = mutableListOf<String>().also { texts(focusedNode(root()), it) }.joinToString(" | ")
    private fun screen(): String = mutableListOf<String>().also { texts(root(), it) }.joinToString(" | ")

    private fun focus(expected: String, step: String) {
        val actual = focused()
        check(actual.startsWith(expected)) { "$step: focus '$actual', expected '$expected'; screen: ${screen()}" }
        passed += "$step: focus «$expected»"
    }

    private fun sees(text: String, step: String) {
        check(text in screen()) { "$step: '$text' is not on screen: ${screen()}" }
        passed += "$step: «$text»"
    }

    /** Waits until Compose publishes [text] in the tree; the settings load takes a moment. */
    private fun awaitText(text: String, timeoutMs: Long = 15_000): Boolean {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (text in screen()) return true
            settle(300)
        }
        return text in screen()
    }

    private fun marker(name: String) = Log.i("TorrServerParamsProbe", "STATE:$name")

    private fun hold(ms: Long = screenshotHoldMs) {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) SystemClock.sleep(200)
    }

    /**
     * Loopback stand of `POST /settings` and `GET /echo`: answers `get` with [DEFAULT_JSON], merges
     * `sets` into the stored object and restores the defaults on `def`. It runs in the app process,
     * so the address is `http://127.0.0.1` with an ephemeral port.
     */
    private class TorrServerStand : Closeable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}"
        val sets = CopyOnWriteArrayList<JsonObject>()
        val defs = AtomicInteger()
        val requests = CopyOnWriteArrayList<String>()

        /**
         * REV-PQ1 P1-1: when armed, the next `get` counts down [getArrived] and waits for
         * [releaseGetGate] before answering — the page stays in its loading state on demand.
         * The wait gives up after 30 s so a lost release can never hang the probe.
         */
        @Volatile
        var armGetGate = false

        /** REV-PQ1 P2-7: заменяемый — каждый шлюзовый блок ставит свой перед взводом. */
        @Volatile
        var getArrived = CountDownLatch(1)

        @Volatile
        var releaseGetGate = false

        /** REV-PQ1 P2-4: когда взведён, следующий `get` отвечает 500 — страница параметров показывает ошибку. */
        @Volatile
        var failGet = false

        /**
         * REV-Q3B-TAILS P2-1: когда взведён, `set` отвечает 500 — состояние не смешивается и в [sets]
         * не пишется; строка-степпер обязана откатиться к серверному значению (иначе мутация M1
         * оставила бы строку с несохранённым значением).
         */
        @Volatile
        var failSet = false

        @Volatile
        private var state = DEFAULT_JSON

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = try { socket.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) { client.use { runCatching { serve(it) } } }
                }
            }
        }

        override fun close() = socket.close()

        fun stateJson() = state

        /** Возвращает хранящийся объект к умолчаниям: блок P1-2 оставляет 32 МБ, обход ниже начинается с умолчаний. */
        fun resetState() { state = DEFAULT_JSON }

        fun summary() = "requests=$requests state=$state sets=${sets.size} defs=${defs.get()}"

        private fun serve(client: Socket) {
            val input = client.getInputStream()
            val request = input.line().split(' ')
            val headers = generateSequence { input.line().takeIf(String::isNotEmpty) }
                .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            val body = ByteArray(headers["content-length"]?.toIntOrNull() ?: 0)
            var read = 0
            while (read < body.size) read += input.read(body, read, body.size - read).also { check(it > 0) }
            val path = request.getOrNull(1)?.substringBefore('?')
            val json = try { Json.parseToJsonElement(String(body)).jsonObject } catch (_: Exception) { null }
            val action = json?.get("action")?.jsonPrimitive?.content.orEmpty()
            requests += "${request.firstOrNull()} $path $action"
            Log.i("TorrServerParamsProbe", "REQ:${request.firstOrNull()} $path $action")
            when {
                request.firstOrNull() == "GET" && path == "/echo" -> respond(client, 200, "MatriX.152")
                request.firstOrNull() == "POST" && path == "/settings" -> when (action) {
                    "get" -> {
                        if (armGetGate) awaitGetGate()
                        if (failGet) respond(client, 500, "{}") else respond(client, 200, state)
                    }
                    "set" -> {
                        if (failSet) respond(client, 500, "{}")
                        else {
                            val incoming = json?.get("sets") as? JsonObject
                            if (incoming == null) respond(client, 400, "{}")
                            else {
                                state = JsonObject(Json.parseToJsonElement(state).jsonObject + incoming).toString()
                                sets += incoming
                                respond(client, 200, "{}")
                            }
                        }
                    }
                    "def" -> {
                        state = DEFAULT_JSON
                        defs.incrementAndGet()
                        respond(client, 200, "{}")
                    }
                    else -> respond(client, 400, "{}")
                }
                else -> respond(client, 404, "{}")
            }
        }

        private fun awaitGetGate() {
            getArrived.countDown()
            val end = System.currentTimeMillis() + 30_000
            while (!releaseGetGate && System.currentTimeMillis() < end) Thread.sleep(20)
        }

        private fun respond(client: Socket, code: Int, body: String) {
            val bytes = body.toByteArray()
            val head = "HTTP/1.1 $code ${if (code == 200) "OK" else "Error"}\r\n" +
                "Content-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            client.getOutputStream().use { it.write(head.toByteArray()); it.write(bytes) }
        }

        private fun InputStream.line(): String {
            val line = StringBuilder()
            while (true) {
                val next = read()
                check(next >= 0)
                if (next == '\n'.code) return line.toString().trimEnd('\r')
                line.append(next.toChar())
            }
        }
    }

    private companion object {
        /** The tab labels of the «Режим ретрекеров» card, left to right. */
        val RETRACKER_TABS = listOf("Не добавлять", "Добавлять", "Удалять", "Заменять")

        /**
         * The stand answers `get` with it; as in the ViewModel test, except RetrackersMode=3:
         * the entry-focus assertion (REV-PQ1 P2-3) needs a selected tab the focus geometry does
         * not land on by itself — before the fix, entering the card landed on «Добавлять».
         */
        val DEFAULT_JSON =
            """{"CacheSize":16777216,"PreloadCache":50,"ReaderReadAHead":95,"UseDisk":false,""" +
            """"TorrentsSavePath":"/storage/defaults","RemoveCacheOnDrop":false,"ConnectionsLimit":25,""" +
            """"DownloadRateLimit":0,"UploadRateLimit":0,"DisableUpload":false,"RetrackersMode":3}"""
    }
}
