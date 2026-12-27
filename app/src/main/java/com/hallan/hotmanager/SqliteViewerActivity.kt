package com.hallan.hotmanager

import android.app.AlertDialog
import android.database.sqlite.SQLiteDatabase
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/** Read-only SQLite database viewer: lists tables, row counts, schema, and paginated rows. */
class SqliteViewerActivity : BaseActivity() {
    private var db: SQLiteDatabase? = null
    private lateinit var col: LinearLayout
    private var currentTable: String? = null
    private var rowOffset = 0
    private val pageSize = 50

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        val f = File(path)
        if (!f.isFile) { toast("Database file not found"); finish(); return }

        val root = newRoot("SQLite · ${f.name}", listOf("more" to { showTables() }))
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 12), U.dp(context, 10), U.dp(context, 12), U.dp(context, 24))
        }
        val scroll = ScrollView(this).apply {
            addView(HorizontalScrollView(context).apply {
                isFillViewport = true
                addView(col)
            })
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        runCatching {
            db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
            showTables()
        }.onFailure {
            toast("Unable to open SQLite DB: ${it.message}")
            finish()
        }
    }

    private fun showTables() {
        val d = db ?: return
        currentTable = null
        col.removeAllViews()
        val t = Th.cur
        col.addView(U.eyebrow(this, "Database Tables (Read-Only)", t.accent).apply {
            setPadding(U.dp(context, 4), U.dp(context, 6), 0, U.dp(context, 10))
        })
        val tables = mutableListOf<Pair<String, String>>()
        d.rawQuery("SELECT name, sql FROM sqlite_master WHERE type IN ('table','view') ORDER BY name", null).use { c ->
            while (c.moveToNext()) tables.add(c.getString(0) to (c.getString(1) ?: ""))
        }
        if (tables.isEmpty()) {
            col.addView(U.text(this, "No tables found in this database.", 14f, t.sub))
            return
        }
        for ((name, schema) in tables) {
            val qTable = "\"" + name.replace("\"", "\"\"") + "\""
            val count = runCatching {
                d.rawQuery("SELECT COUNT(*) FROM $qTable", null).use {
                    if (it.moveToFirst()) it.getLong(0) else 0L
                }
            }.getOrDefault(-1L)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = U.ripple(context, U.cardBg(context, t.surface, 14), (t.accent and 0xFFFFFF) or 0x22000000)
                setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
                addView(U.text(context, name, 15f).apply { typeface = Fonts.face(Typeface.BOLD) })
                addView(U.text(context, if (count >= 0) "$count rows · Tap to browse · Long-press for schema" else "Tap to browse", 12f, t.sub))
                setOnClickListener { currentTable = name; rowOffset = 0; showTable(name) }
                setOnLongClickListener {
                    AlertDialog.Builder(this@SqliteViewerActivity).setTitle("Schema · $name")
                        .setMessage(schema.ifBlank { "(no DDL)" })
                        .setPositiveButton("Close", null).show()
                    true
                }
            }
            col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@SqliteViewerActivity, 8) })
        }
    }

    private fun showTable(table: String) {
        val d = db ?: return
        col.removeAllViews()
        val t = Th.cur
        val nav = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        nav.addView(U.button(this, "Tables") { showTables() })
        nav.addView(U.text(this, "  $table (from row ${rowOffset + 1})", 14f).apply { typeface = Fonts.face(Typeface.BOLD) },
            LinearLayout.LayoutParams(0, -2, 1f))
        nav.addView(U.button(this, "Prev") { rowOffset = (rowOffset - pageSize).coerceAtLeast(0); showTable(table) })
        nav.addView(U.button(this, "Next") { rowOffset += pageSize; showTable(table) },
            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = U.dp(this@SqliteViewerActivity, 6) })
        col.addView(nav, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@SqliteViewerActivity, 10) })

        val qName = "\"${table.replace("\"", "\"\"")}\""
        runCatching {
            d.rawQuery("SELECT * FROM $qName LIMIT $pageSize OFFSET $rowOffset", null).use { c ->
                val cols = c.columnNames
                val hdr = LinearLayout(this).apply { setBackgroundColor(t.accent) }
                for (cn in cols) {
                    hdr.addView(TextView(this).apply {
                        text = cn; textSize = 12f; setTextColor(android.graphics.Color.WHITE)
                        typeface = Fonts.face(Typeface.BOLD)
                        minWidth = U.dp(context, 100)
                        setPadding(U.dp(context, 8), U.dp(context, 8), U.dp(context, 8), U.dp(context, 8))
                    })
                }
                col.addView(hdr)
                var rowNum = 0
                while (c.moveToNext()) {
                    val row = LinearLayout(this).apply {
                        setBackgroundColor(if (rowNum % 2 == 0) t.surface else t.bg)
                    }
                    for (i in cols.indices) {
                        val valStr = when {
                            c.isNull(i) -> "NULL"
                            c.getType(i) == android.database.Cursor.FIELD_TYPE_BLOB -> "<BLOB ${c.getBlob(i).size} B>"
                            else -> c.getString(i)
                        }
                        row.addView(TextView(this).apply {
                            text = valStr; textSize = 12f; setTextColor(t.text)
                            minWidth = U.dp(context, 100); maxWidth = U.dp(context, 280)
                            setTextIsSelectable(true)
                            setPadding(U.dp(context, 8), U.dp(context, 7), U.dp(context, 8), U.dp(context, 7))
                        })
                    }
                    col.addView(row)
                    rowNum++
                }
                if (rowNum == 0) col.addView(U.text(this, "(no rows on this page)", 13f, t.sub).apply {
                    setPadding(U.dp(context, 8), U.dp(context, 14), 0, 0)
                })
            }
        }.onFailure {
            col.addView(U.text(this, "Error reading table: ${it.message}", 13f, 0xFFE53935.toInt()))
        }
    }

    override fun onBackPressed() {
        if (currentTable != null) showTables() else super.onBackPressed()
    }

    override fun onDestroy() {
        runCatching { db?.close() }
        db = null
        super.onDestroy()
    }
}
