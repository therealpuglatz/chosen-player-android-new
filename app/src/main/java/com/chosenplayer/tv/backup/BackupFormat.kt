package com.chosenplayer.tv.backup

import com.chosenplayer.tv.model.BackupBundle
import com.chosenplayer.tv.model.ServerProfile
import com.chosenplayer.tv.model.ServerSecret
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive

sealed interface BackupContent {
    /** Current format, opened with the password. */
    data class Locked(val box: LockedBackup) : BackupContent

    /** Files made up to version 2.12: readable, but their passwords open only on the installation that made them. */
    data class Old(val bundle: BackupBundle) : BackupContent
}

data class RestoredServers(val servers: List<ServerProfile>, val missingSecrets: Int)

object BackupFormat {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** Returns null when the text is not a backup of this app. */
    fun read(text: String): BackupContent? = try {
        val root = json.parseToJsonElement(text.trim().trimStart('\uFEFF')) as? JsonObject
        when {
            root == null -> null
            "format" in root -> root.getValue("format").jsonPrimitive.contentOrNull
                .takeIf { it == BackupVault.FORMAT }
                ?.let { BackupContent.Locked(json.decodeFromJsonElement<LockedBackup>(root)) }
            // Every field has a default, so any other JSON file would load as an empty backup and erase everything
            "version" in root && "settings" in root && "servers" in root ->
                BackupContent.Old(json.decodeFromJsonElement<BackupBundle>(root))
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    fun lock(bundle: BackupBundle, password: String): String =
        json.encodeToString(BackupVault.lock(json.encodeToString(bundle), password, bundle.exportedAtMs))

    /** Returns null when the password is wrong or the file is damaged. */
    fun unlock(box: LockedBackup, password: String): BackupBundle? {
        val plain = BackupVault.open(box, password) ?: return null
        return try {
            json.decodeFromString<BackupBundle>(plain)
        } catch (_: Exception) {
            null
        }
    }

    /** Moves the server passwords out of this device's encryption, so that another device can read them. */
    fun withPortableSecrets(bundle: BackupBundle, unprotect: (String) -> String): BackupBundle = bundle.copy(
        secrets = bundle.servers.map { s ->
            val mac = unprotect(s.protectedMac)
            val password = unprotect(s.protectedPassword)
            ServerSecret(
                serverId = s.id,
                mac = mac,
                password = password,
                incomplete = (s.protectedMac.isNotEmpty() && mac.isEmpty()) ||
                    (s.protectedPassword.isNotEmpty() && password.isEmpty())
            )
        },
        servers = bundle.servers.map { it.copy(protectedMac = "", protectedPassword = "") }
    )

    /** Encrypts the server passwords again for this device and counts the servers whose password could not be recovered. */
    fun serversForThisDevice(
        bundle: BackupBundle,
        current: List<ServerProfile>,
        protect: (String) -> String,
        unprotect: (String) -> String
    ): RestoredServers {
        val secrets = bundle.secrets.associateBy { it.serverId }
        val existing = current.associateBy { it.id }
        var missing = 0

        // In an old backup a value works only if this installation wrote it, or still has it for the same server
        fun usable(fromBackup: String, fromDevice: String?): String = when {
            fromBackup.isEmpty() -> ""
            unprotect(fromBackup).isNotEmpty() -> fromBackup
            fromDevice != null && unprotect(fromDevice).isNotEmpty() -> fromDevice
            else -> ""
        }

        val servers = bundle.servers.map { s ->
            val secret = secrets[s.id]
            if (secret != null) {
                if (secret.incomplete) missing++
                s.copy(protectedMac = protect(secret.mac), protectedPassword = protect(secret.password))
            } else {
                val mac = usable(s.protectedMac, existing[s.id]?.protectedMac)
                val password = usable(s.protectedPassword, existing[s.id]?.protectedPassword)
                if ((s.protectedMac.isNotEmpty() && mac.isEmpty()) ||
                    (s.protectedPassword.isNotEmpty() && password.isEmpty())
                ) missing++
                s.copy(protectedMac = mac, protectedPassword = password)
            }
        }
        return RestoredServers(servers, missing)
    }
}
