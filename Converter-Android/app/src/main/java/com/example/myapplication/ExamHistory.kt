package com.example.myapplication

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

internal class ExamHistory(private val context: Context) :
    SQLiteOpenHelper(context, "exam-history.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE exams (_id INTEGER PRIMARY KEY, document TEXT UNIQUE NOT NULL, edited INTEGER, data TEXT NOT NULL)")
        db.execSQL("CREATE INDEX recent_order ON exams(edited DESC, _id DESC)")
        val legacy = context.getSharedPreferences("exams", Context.MODE_PRIVATE)
        for ((key, value) in legacy.all) {
            if (key.startsWith("exam:") && value is String) {
                insert(db, key.removePrefix("exam:"), JSONObject(value))
            }
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        // SQLiteOpenHelper commits the migration before calling onOpen.
        context.deleteSharedPreferences("exams")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private fun values(data: JSONObject) = ContentValues().apply {
        put("data", data.toString())
        if (data.has("date")) put("edited", data.getLong("date")) else putNull("edited")
    }

    private fun insert(db: SQLiteDatabase, id: String, data: JSONObject) {
        db.insertOrThrow("exams", null, values(data).apply { put("document", id) })
    }

    fun entry(id: String): JSONObject = readableDatabase.rawQuery(
        "SELECT data FROM exams WHERE document = ?", arrayOf(id)
    ).use { if (it.moveToFirst()) JSONObject(it.getString(0)) else JSONObject() }

    fun edit(id: String, change: (JSONObject) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val data = entry(id)
            change(data)
            if (db.update("exams", values(data), "document = ?", arrayOf(id)) == 0)
                insert(db, id, data)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun recent(): Cursor = readableDatabase.rawQuery(
        "SELECT _id, data FROM exams WHERE edited IS NOT NULL ORDER BY edited DESC, _id DESC", null
    )

    companion object {
        @Volatile private var instance: ExamHistory? = null
        fun get(context: Context): ExamHistory = instance ?: synchronized(this) {
            instance ?: ExamHistory(context.applicationContext).also { instance = it }
        }
    }
}
