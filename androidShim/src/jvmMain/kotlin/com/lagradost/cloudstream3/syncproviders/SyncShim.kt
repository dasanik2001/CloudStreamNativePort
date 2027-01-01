package com.lagradost.cloudstream3.syncproviders

import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.syncproviders.providers.SimklApi
import com.lagradost.cloudstream3.utils.UiText

/*
 * Desktop stand-ins for the Android app's sync classes (AniList, MAL, Simkl, ...), declared with
 * the same names and signatures extensions call. Desktop has no account sign-in yet, so every
 * account reports "not signed in": authUser() is null and library() returns nothing. Extensions
 * written for signed-out Android users keep working.
 */

data class AuthUser(val name: String?, val id: Int, val profilePicture: String? = null)

abstract class SyncAPI {
    abstract val name: String
    abstract val syncIdName: SyncIdName
    open val idPrefix: String get() = name.lowercase()

    data class LibraryMetadata(val allLibraryLists: List<LibraryList>)

    data class LibraryList(val name: UiText, val items: List<SearchResponse>)
}

class SyncRepo(val api: SyncAPI) {
    val syncIdName get() = api.syncIdName

    /** Signed-in user, or null. Always null on desktop for now. */
    fun authUser(): AuthUser? = null

    suspend fun library(): Result<SyncAPI.LibraryMetadata?> = Result.success(null)
}

class AccountManager {
    companion object {
        val simklApi = SimklApi()
    }
}
