package com.chosenplayer.tv.telegram

import org.drinkless.tdlib.JsonClient

/** What the app needs from the official library of Telegram (TDLib). The tests put a small Telegram of their own here. */
interface TelegramLibrary {
    fun newClient(): Int
    fun send(client: Int, request: String)

    /** Waits for the next message of the library. Only one thread may call it. */
    fun receive(seconds: Double): String?
}

/** The real one, built from the source of Telegram by GitHub Actions. */
class RealTelegramLibrary : TelegramLibrary {
    init {
        // Only what stops the library: its log may tell about chats and links
        JsonClient.execute("""{"@type":"setLogVerbosityLevel","new_verbosity_level":0}""")
    }

    override fun newClient(): Int = JsonClient.createClientId()
    override fun send(client: Int, request: String) = JsonClient.send(client, request)
    override fun receive(seconds: Double): String? = JsonClient.receive(seconds)
}
