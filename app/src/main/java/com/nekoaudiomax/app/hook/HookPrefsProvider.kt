package com.nekoaudiomax.app.hook

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/** Lets hooked system packages read NekoAudioMax master settings via ContentResolver.call(). */
class HookPrefsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true
    override fun getType(uri: Uri): String? = "application/json"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val ctx = context ?: return MatrixCursor(arrayOf("v"))
        val p = ctx.getSharedPreferences("nekoaudio_settings", Context.MODE_PRIVATE)
        return MatrixCursor(arrayOf("v")).apply {
            addRow(arrayOf(p.getInt("preset", 1).toString()))
            addRow(arrayOf(p.getInt("exciter", 60).toString()))
            addRow(arrayOf(p.getFloat("target_lufs", -14f).toString()))
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
