package com.chosenplayer.tv.sources

import com.chosenplayer.tv.model.ServerProfile
import com.chosenplayer.tv.model.ServerRecipe
import com.chosenplayer.tv.model.SourceType
import com.chosenplayer.tv.storage.SecretStore

/** [recipe] is what the app learned about this portal in earlier connections. */
fun createProvider(
    profile: ServerProfile,
    recipe: ServerRecipe? = null,
    onRecipeChanged: (ServerRecipe) -> Unit = {}
): SourceProvider = when (profile.type) {
    SourceType.STALKER -> StalkerProvider(profile.id, profile.url, SecretStore.unprotect(profile.protectedMac)).apply {
        applySavedRecipe(recipe)
        this.onRecipeChanged = onRecipeChanged
    }
    SourceType.XTREAM -> XtreamProvider(profile.id, profile.url, profile.username, SecretStore.unprotect(profile.protectedPassword))
    SourceType.M3U -> M3uProvider(profile.id, profile.url)
}
