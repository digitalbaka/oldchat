package com.oldchat.tv.ui

import android.app.ProgressDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.oldchat.tv.data.MediaUploader
import com.oldchat.tv.data.MomentsRepo
import com.oldchat.tv.databinding.ActivityMomentComposeBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MomentComposeActivity : AppCompatActivity() {

    private lateinit var b: ActivityMomentComposeBinding
    private val imagePaths = ArrayList<String>()
    private val imageMimes = ArrayList<String>()
    private var visibility = 0
    private var publishing = false

    private val galleryLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult
            val paths = data.getStringArrayListExtra(GalleryActivity.EXTRA_PATHS) ?: return@registerForActivityResult
            val mimes = data.getStringArrayListExtra(GalleryActivity.EXTRA_MIMES) ?: ArrayList()
            paths.forEachIndexed { index, path ->
                if (imagePaths.size >= 9) return@forEachIndexed
                if (!imagePaths.contains(path)) {
                    imagePaths.add(path)
                    imageMimes.add(mimes.getOrNull(index) ?: MediaUploader.mimeOf(File(path)))
                }
            }
            updateImageButton()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMomentComposeBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnBack.setOnClickListener { confirmExit() }
        b.btnImages.setOnClickListener {
            galleryLauncher.launch(
                Intent(this, GalleryActivity::class.java)
                    .putExtra(GalleryActivity.EXTRA_MULTI, true)
                    .putExtra(GalleryActivity.EXTRA_MAX, 9)
            )
        }
        b.chipPublic.setOnClickListener { setVisibility(0) }
        b.chipFriends.setOnClickListener { setVisibility(1) }
        b.chipSelf.setOnClickListener { setVisibility(2) }
        b.btnPublish.setOnClickListener { publish() }
        setVisibility(0)
        updateImageButton()
        b.etBody.requestFocus()
    }

    private fun setVisibility(value: Int) {
        visibility = value
        b.chipPublic.isSelected = value == 0
        b.chipFriends.isSelected = value == 1
        b.chipSelf.isSelected = value == 2
    }

    private fun updateImageButton() {
        b.btnImages.text = "选择图片（${imagePaths.size}/9）"
    }

    private fun publish() {
        if (publishing) return
        val body = b.etBody.text.toString().trim()
        if (body.isBlank() && imagePaths.isEmpty()) {
            toast("写点什么或选择图片吧")
            return
        }
        val location = b.etLocation.text.toString().trim()
        publishing = true
        b.btnPublish.isEnabled = false
        b.tvStatus.text = "正在发布…"
        val pd = ProgressDialog(this).apply {
            setMessage("准备上传…")
            setCancelable(false)
            setMax(100)
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            show()
        }
        lifecycleScope.launch {
            val mediaIds = ArrayList<Long>()
            try {
                imagePaths.forEachIndexed { index, path ->
                    val file = File(path)
                    if (!file.isFile) return@forEachIndexed
                    pd.setMessage("上传图片 ${index + 1}/${imagePaths.size}")
                    val uploaded = MediaUploader.upload(file, MediaUploader.mimeOf(file)) { percent ->
                        runOnUiThread { pd.progress = percent }
                    }
                    mediaIds.add(uploaded.mediaId)
                }
                pd.setMessage("发布中…")
                withContext(Dispatchers.IO) {
                    MomentsRepo.create(body, mediaIds, location, visibility)
                }
                toast("已发布")
                setResult(RESULT_OK)
                finish()
            } catch (e: Exception) {
                b.tvStatus.text = e.message ?: "发布失败"
                toast(b.tvStatus.text.toString())
            } finally {
                pd.dismiss()
                publishing = false
                b.btnPublish.isEnabled = true
                imagePaths.forEach { File(it).delete() }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        confirmExit()
    }

    private fun confirmExit() {
        if (b.etBody.text.isNotBlank() || imagePaths.isNotEmpty()) {
            showConfirm("放弃编辑", "当前内容尚未发布，确定退出吗？", "退出") {
                imagePaths.forEach { File(it).delete() }
                finish()
            }
        } else {
            finish()
        }
    }
}
