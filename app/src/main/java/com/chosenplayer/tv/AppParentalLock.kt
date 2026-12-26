package com.chosenplayer.tv

import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.NowPlaying

private const val MAX_PIN_WAIT_MS = 15 * 60_000L

fun ChannelItem.isLockedIn(settings: AppSettings): Boolean =
    uniqueKey in settings.lockedChannels ||
        settings.lockedCategories.isNotEmpty() && (categoryIds + categoryId).any { "$serverId|$it" in settings.lockedCategories }

// ==================== PARENTAL LOCK ====================

internal fun AppViewModel.isLockOn(): Boolean = _ui.value.appSettings.parentalPin.isNotEmpty() && !_ui.value.parentalUnlocked

internal fun AppViewModel.isVodLocked(): Boolean = isLockOn() && _ui.value.appSettings.parentalLockVod

internal fun AppViewModel.isSectionLocked(sec: MainSection): Boolean = when (sec) {
    MainSection.VOD, MainSection.SERIES, MainSection.TELEGRAM -> isVodLocked()
    MainSection.SETTINGS -> isLockOn() && _ui.value.appSettings.parentalLockSettings
    else -> false
}

internal fun AppViewModel.needsPin(channel: ChannelItem): Boolean = isLockOn() && channel.isLockedIn(_ui.value.appSettings)

internal fun AppViewModel.needsPin(target: NowPlaying): Boolean = when (target) {
    is NowPlaying.Live -> needsPin(target.channel)
    is NowPlaying.Catchup -> needsPin(target.channel)
    is NowPlaying.Movie, is NowPlaying.Episode -> isVodLocked()
    is NowPlaying.Radio, is NowPlaying.Recording -> false
}

/** Every way to locked content goes through here. Returns true when the PIN is asked first, and [then] runs after the right one. */
internal fun AppViewModel.askPin(needed: Boolean, then: () -> Unit): Boolean {
    if (!needed) return false
    afterPin = then
    _ui.value = _ui.value.copy(showPinDialog = true, pinDialogMode = "unlock", pinError = "")
    return true
}

/** The PIN is asked again from now on. */
fun AppViewModel.lockNow() {
    if (_ui.value.appSettings.parentalPin.isEmpty() || !_ui.value.parentalUnlocked) return
    _ui.value = _ui.value.copy(parentalUnlocked = false)
    if (isVodLocked()) _ui.value = _ui.value.copy(vodDetailsItem = null, seriesDetailsItem = null)
    if (isSectionLocked(_ui.value.section)) _ui.value = _ui.value.copy(section = MainSection.HOME)
}

fun AppViewModel.openSetPinDialog() {
    if (askPin(isLockOn()) { openSetPinDialog() }) return
    afterPin = null
    _ui.value = _ui.value.copy(showPinDialog = true, pinDialogMode = "set_pin", pinError = "")
}

fun AppViewModel.closePinDialog() {
    afterPin = null
    _ui.value = _ui.value.copy(showPinDialog = false, pinError = "")
}

fun AppViewModel.clearParentalPin() {
    if (askPin(isLockOn()) { clearParentalPin() }) return
    saveLock {
        it.copy(
            parentalPin = "", parentalLockVod = false, parentalLockSettings = false,
            lockedCategories = emptySet(), lockedChannels = emptySet(), pinFailures = 0, pinBlockedUntilMs = 0L
        )
    }
    closePinDialog()
}

fun AppViewModel.toggleLockVod() = changeLock { it.copy(parentalLockVod = !it.parentalLockVod) }

fun AppViewModel.toggleLockSettings() = changeLock { it.copy(parentalLockSettings = !it.parentalLockSettings) }

fun AppViewModel.toggleLockCategory(serverId: String, categoryId: String) =
    changeLock { it.copy(lockedCategories = it.lockedCategories.toggled("$serverId|$categoryId")) }

fun AppViewModel.toggleLockChannel(channel: ChannelItem) {
    closeChannelContextMenu()
    changeLock { it.copy(lockedChannels = it.lockedChannels.toggled(channel.uniqueKey)) }
}

private fun Set<String>.toggled(key: String): Set<String> = if (key in this) this - key else this + key

internal fun AppViewModel.changeLock(transform: (AppSettings) -> AppSettings) {
    if (askPin(isLockOn()) { changeLock(transform) }) return
    if (_ui.value.appSettings.parentalPin.isEmpty()) {
        openSetPinDialog()
        afterPin = { changeLock(transform) }
        return
    }
    saveLock(transform)
}

internal fun AppViewModel.saveLock(transform: (AppSettings) -> AppSettings) {
    val updated = transform(storage.loadSettings())
    storage.saveSettings(updated)
    _ui.value = _ui.value.copy(appSettings = updated)
}

fun AppViewModel.submitPin(pin: String) {
    val clean = pin.trim()
    val lang = _ui.value.language
    if (_ui.value.pinDialogMode == "set_pin") {
        if (clean.length < 4) {
            _ui.value = _ui.value.copy(pinError = Loc.t("PIN must be at least 4 digits", lang))
            return
        }
        saveLock { it.copy(parentalPin = clean, pinFailures = 0, pinBlockedUntilMs = 0L) }
        showBanner("PIN saved. It will be asked after you leave the app or press Lock Now")
        pinAccepted()
        return
    }

    val settings = _ui.value.appSettings
    val now = System.currentTimeMillis()
    // Not more than the longest wait, also when the clock of the TV was wrong and moved back
    val waitMs = (settings.pinBlockedUntilMs - now).coerceAtMost(MAX_PIN_WAIT_MS)
    if (waitMs > 0L) {
        _ui.value = _ui.value.copy(pinError = "${Loc.t("Too many wrong tries. Minutes to wait:", lang)} ${(waitMs + 59_999L) / 60_000L}")
    } else if (clean == settings.parentalPin) {
        if (settings.pinFailures > 0) saveLock { it.copy(pinFailures = 0, pinBlockedUntilMs = 0L) }
        pinAccepted()
    } else {
        val failures = settings.pinFailures + 1
        val block = if (failures < 5) 0L else (60_000L shl (failures - 5).coerceAtMost(4)).coerceAtMost(MAX_PIN_WAIT_MS)
        saveLock { it.copy(pinFailures = failures, pinBlockedUntilMs = if (block > 0L) now + block else 0L) }
        _ui.value = _ui.value.copy(
            pinError = if (block > 0L) "${Loc.t("Too many wrong tries. Minutes to wait:", lang)} ${block / 60_000L}" else Loc.t("Wrong PIN", lang)
        )
    }
}

internal fun AppViewModel.pinAccepted() {
    val then = afterPin
    afterPin = null
    _ui.value = _ui.value.copy(showPinDialog = false, pinError = "", parentalUnlocked = true)
    then?.invoke()
}
