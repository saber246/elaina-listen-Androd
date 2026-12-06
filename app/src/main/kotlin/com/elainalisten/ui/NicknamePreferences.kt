package com.elainalisten.ui

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class NicknamePreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("profile", Context.MODE_PRIVATE)

    val nickname: String
        get() = preferences.getString(NICKNAME, null).orEmpty()

    suspend fun save(nickname: String): Boolean = withContext(Dispatchers.IO) {
        val previous = preferences.getString(NICKNAME, null)
        val saved = runCatching { preferences.edit().putString(NICKNAME, nickname).commit() }.getOrDefault(false)
        if (!saved) {
            // A failed commit can still change the value in memory.
            runCatching { preferences.edit().putString(NICKNAME, previous).apply() }
        }
        saved
    }

    private companion object {
        const val NICKNAME = "nickname"
    }
}
