package com.oldchat.tv.ui

import android.Manifest
import android.app.ProgressDialog
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.webkit.MimeTypeMap
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.oldchat.tv.databinding.ActivityGalleryBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class GalleryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MULTI = "multi"
        const val EXTRA_MAX = "max"
        const val EXTRA_PATHS = "paths"
        const val EXTRA_MIMES = "mimes"
    }

    private lateinit var b: ActivityGalleryBinding
    private lateinit var adapter: GalleryAdapter
    private var multi = false
    private var maxSelect = 9
    private var permissionAsked = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) loadImages() else {
                b.tvEmpty.visibility = View.VISIBLE
                b.tvEmpty.text = "未授权读取相册，可用“从文件选择”"
                b.btnGrant.visibility = View.VISIBLE
            }
        }

    private val fileLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val path = result.data?.getStringExtra(FileBrowserActivity.EXTRA_PATH) ?: return@registerForActivityResult
            val file = File(path)
            val mime = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(file.extension.lowercase()) ?: "image/jpeg"
            returnResult(arrayListOf(path), arrayListOf(mime))
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityGalleryBinding.inflate(layoutInflater)
        setContentView(b.root)
        multi = intent.getBooleanExtra(EXTRA_MULTI, false)
        maxSelect = intent.getIntExtra(EXTRA_MAX, 9).coerceIn(1, 9)
        adapter = GalleryAdapter(
            multiSelect = multi,
            maxSelect = maxSelect,
            onClick = { image -> copyAndReturn(listOf(image)) },
            onSelectionChanged = { updateCount() }
        )
        b.rvGallery.layoutManager = GridLayoutManager(this, 5)
        b.rvGallery.adapter = adapter
        b.btnGalleryDone.visibility = if (multi) View.VISIBLE else View.GONE
        b.btnGalleryDone.text = "完成(0)"
        b.btnClose.setOnClickListener { finish() }
        b.btnGalleryCancel.setOnClickListener { finish() }
        b.btnGalleryDone.setOnClickListener {
            val selected = adapter.selectedItems()
            if (selected.isEmpty()) {
                toast("请先选择图片")
            } else {
                copyAndReturn(selected)
            }
        }
        b.btnPickFile.setOnClickListener {
            fileLauncher.launch(Intent(this, FileBrowserActivity::class.java).putExtra(FileBrowserActivity.EXTRA_MODE, "image"))
        }
        b.btnGrant.setOnClickListener { requestPermission() }
        b.tvEmpty.setOnClickListener { requestPermission() }

        if (hasPermission()) {
            loadImages()
        } else {
            b.tvEmpty.visibility = View.VISIBLE
            b.tvEmpty.text = "需要相册权限"
            b.btnGrant.visibility = View.VISIBLE
            requestPermission()
        }
    }

    private fun permissionName(): String {
        return if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
    }

    private fun hasPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, permissionName()) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermission() {
        if (permissionAsked) {
            permissionLauncher.launch(permissionName())
            return
        }
        permissionAsked = true
        permissionLauncher.launch(permissionName())
    }

    private fun loadImages() {
        b.btnGrant.visibility = View.GONE
        b.tvEmpty.visibility = View.VISIBLE
        b.tvEmpty.text = "正在读取相册…"
        lifecycleScope.launch {
            val images = withContext(Dispatchers.IO) { queryImages() }
            adapter.submit(images)
            updateCount()
            b.tvEmpty.visibility = if (images.isEmpty()) View.VISIBLE else View.GONE
            if (images.isEmpty()) b.tvEmpty.text = "没有找到图片，可用“从文件选择”"
        }
    }

    private fun queryImages(): List<GalleryImage> {
        val list = ArrayList<GalleryImage>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.DATE_ADDED
        )
        try {
            contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val dateCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                while (c.moveToNext() && list.size < 1000) {
                    val id = c.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    list.add(
                        GalleryImage(
                            uri = uri,
                            name = c.getString(nameCol) ?: "image_$id",
                            mime = c.getString(mimeCol) ?: "image/jpeg",
                            takenAt = c.getLong(dateCol) * 1000
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun updateCount() {
        if (multi) {
            b.tvCount.text = "已选 ${adapter.selectionCount()}/$maxSelect"
            b.btnGalleryDone.text = "完成(${adapter.selectionCount()})"
        } else {
            b.tvCount.text = "共 ${adapter.itemCount} 张"
        }
    }

    private fun copyAndReturn(images: List<GalleryImage>) {
        if (images.isEmpty()) return
        val pd = ProgressDialog(this).apply {
            setMessage("正在准备图片…")
            setCancelable(false)
            show()
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { copyToPick(images) }
            pd.dismiss()
            if (result.first.isEmpty()) {
                toast("读取图片失败")
            } else {
                returnResult(result.first, result.second)
            }
        }
    }

    private fun copyToPick(images: List<GalleryImage>): Pair<ArrayList<String>, ArrayList<String>> {
        val paths = ArrayList<String>()
        val mimes = ArrayList<String>()
        val dir = File(cacheDir, "pick").apply { mkdirs() }
        images.forEachIndexed { index, image ->
            val mime = image.mime.ifBlank {
                contentResolver.getType(image.uri) ?: "image/jpeg"
            }
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                ?: image.name.substringAfterLast('.', "jpg")
            val out = File(dir, "pick_${System.currentTimeMillis()}_${index}.$ext")
            try {
                contentResolver.openInputStream(image.uri)?.use { input ->
                    out.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                }
                if (out.length() > 0) {
                    paths.add(out.absolutePath)
                    mimes.add(mime)
                }
            } catch (_: Exception) {
                out.delete()
            }
        }
        return paths to mimes
    }

    private fun returnResult(paths: ArrayList<String>, mimes: ArrayList<String>) {
        setResult(
            RESULT_OK,
            Intent()
                .putStringArrayListExtra(EXTRA_PATHS, paths)
                .putStringArrayListExtra(EXTRA_MIMES, mimes)
        )
        finish()
    }
}
