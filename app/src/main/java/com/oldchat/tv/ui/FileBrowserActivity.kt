package com.oldchat.tv.ui

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.oldchat.tv.databinding.ActivityFileBrowserBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class FileBrowserActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_PATH = "path"
    }

    private lateinit var b: ActivityFileBrowserBinding
    private lateinit var adapter: FileAdapter
    private var mode = "any"
    private var currentDir: File = Environment.getExternalStorageDirectory()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityFileBrowserBinding.inflate(layoutInflater)
        setContentView(b.root)
        mode = intent.getStringExtra(EXTRA_MODE) ?: "any"
        adapter = FileAdapter { entry ->
            if (entry.isDir) {
                loadDir(entry.file)
            } else {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_PATH, entry.file.absolutePath))
                finish()
            }
        }
        b.rvFiles.layoutManager = LinearLayoutManager(this)
        b.rvFiles.adapter = adapter

        b.btnUp.setOnClickListener {
            val parent = currentDir.parentFile
            if (parent != null && parent.canRead()) loadDir(parent) else toast("已经是顶层目录")
        }
        b.btnSdcard.setOnClickListener { goto(Environment.getExternalStorageDirectory()) }
        b.btnDownload.setOnClickListener { goto(File(Environment.getExternalStorageDirectory(), "Download")) }
        b.btnPictures.setOnClickListener { goto(File(Environment.getExternalStorageDirectory(), "Pictures")) }
        b.btnDcim.setOnClickListener { goto(File(Environment.getExternalStorageDirectory(), "DCIM")) }
        b.btnMovies.setOnClickListener { goto(File(Environment.getExternalStorageDirectory(), "Movies")) }
        b.btnMusic.setOnClickListener { goto(File(Environment.getExternalStorageDirectory(), "Music")) }

        if (currentDir.canRead()) {
            loadDir(currentDir)
        } else {
            val alt = getExternalFilesDir(null)
            if (alt != null) loadDir(alt) else {
                b.tvEmpty.visibility = View.VISIBLE
                b.tvEmpty.text = "无法读取存储目录"
            }
        }
    }

    private fun goto(dir: File) {
        if (dir.isDirectory && dir.canRead()) {
            loadDir(dir)
        } else {
            toast("目录不存在或不可读")
        }
    }

    private fun loadDir(dir: File) {
        currentDir = dir
        b.tvPath.text = dir.absolutePath
        b.tvEmpty.visibility = View.VISIBLE
        b.tvEmpty.text = "正在读取…"
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) { listDir(dir) }
            adapter.submit(entries)
            b.tvEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
            b.tvEmpty.text = "空目录"
            b.rvFiles.scrollToPosition(0)
            b.rvFiles.requestFocus()
        }
    }

    private fun listDir(dir: File): List<FileEntry> {
        val files = dir.listFiles() ?: return emptyList()
        val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
        return files.asSequence()
            .filter { !it.isHidden && it.canRead() }
            .filter { f ->
                if (f.isDirectory) true
                else if (mode == "image") f.extension.lowercase() in imageExt
                else true
            }
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            .map { f ->
                FileEntry(
                    file = f,
                    name = f.name,
                    isDir = f.isDirectory,
                    size = if (f.isFile) f.length() else 0,
                    isImage = !f.isDirectory && f.extension.lowercase() in imageExt
                )
            }
            .take(1000)
            .toList()
    }
}
