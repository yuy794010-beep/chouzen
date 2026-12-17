package com.example.framededupe

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.*

class MainActivity : Activity() {
    private var uri: Uri? = null
    @Volatile private var running = false
    private val thumbs = ArrayList<Bitmap>()
    private lateinit var pick: Button
    private lateinit var start: Button
    private lateinit var status: TextView
    private lateinit var intLabel: TextView
    private lateinit var thLabel: TextView
    private lateinit var sbInt: SeekBar
    private lateinit var sbTh: SeekBar
    private lateinit var adapter: BaseAdapter

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    private fun SeekBar.onChange(f: () -> Unit) {
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) = f()
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
    }

    private fun refreshLabels() {
        intLabel.text = "抽帧间隔：%.1f 秒".format((sbInt.progress + 1) / 10.0)
        thLabel.text = "相似度阈值：${sbTh.progress}（越大去掉越多，0 只去完全相同）"
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        pick = Button(this).apply { text = "选择视频"; setOnClickListener { pickVideo() } }
        intLabel = TextView(this)
        sbInt = SeekBar(this).apply { max = 49; progress = 9; onChange { refreshLabels() } }
        thLabel = TextView(this)
        sbTh = SeekBar(this).apply { max = 24; progress = 8; onChange { refreshLabels() } }
        start = Button(this).apply {
            text = "开始处理"; isEnabled = false
            setOnClickListener { if (running) running = false else startJob() }
        }
        status = TextView(this).apply { setPadding(0, dp(8), 0, dp(8)) }

        val size = (resources.displayMetrics.widthPixels - dp(40)) / 3
        adapter = object : BaseAdapter() {
            override fun getCount() = thumbs.size
            override fun getItem(i: Int) = thumbs[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, p: ViewGroup?): View {
                val iv = (v as? ImageView) ?: ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = AbsListView.LayoutParams(size, size)
                }
                iv.setImageBitmap(thumbs[i])
                return iv
            }
        }
        val grid = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = dp(4); verticalSpacing = dp(4)
            adapter = this@MainActivity.adapter
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        listOf(pick, intLabel, sbInt, thLabel, sbTh, start, status, grid).forEach { root.addView(it) }
        setContentView(root)
        refreshLabels()
    }

    private fun pickVideo() {
        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "video/*"; addCategory(Intent.CATEGORY_OPENABLE)
        }, 1)
    }

    override fun onActivityResult(req: Int, res: Int, d: Intent?) {
        super.onActivityResult(req, res, d)
        if (req == 1 && res == RESULT_OK && d?.data != null) {
            uri = d.data
            pick.text = "已选择视频，点击可更换"
            start.isEnabled = true
            status.text = "准备就绪"
        }
    }

    private fun startJob() {
        val u = uri ?: return
        val stepMs = (sbInt.progress + 1) * 100L
        val th = sbTh.progress
        running = true
        start.text = "停止"; pick.isEnabled = false
        thumbs.clear(); adapter.notifyDataSetChanged()
        Thread {
            val r = MediaMetadataRetriever()
            var seen = 0; var kept = 0
            var msg = ""
            try {
                r.setDataSource(this, u)
                val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
                val hashes = ArrayList<Long>()
                val folder = "FrameDedupe/" + System.currentTimeMillis()
                var t = 0L
                while (t <= durMs && running && seen < 1000) {
                    val bmp = r.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                    if (bmp != null) {
                        seen++
                        val h = dhash(bmp)
                        if (hashes.none { java.lang.Long.bitCount(it xor h) <= th }) {
                            hashes.add(h); kept++
                            save(bmp, folder, t)
                            val tb = Bitmap.createScaledBitmap(bmp, 200, maxOf(1, 200 * bmp.height / bmp.width), true)
                            runOnUiThread { thumbs.add(tb); adapter.notifyDataSetChanged() }
                        }
                    }
                    val s2 = seen; val k2 = kept
                    runOnUiThread { status.text = "已抽取 $s2 帧，保留 $k2，去重 ${s2 - k2}" }
                    t += stepMs
                }
                msg = "完成：抽取 $seen 帧，保留 $kept，去重 ${seen - kept}。已保存到相册 Pictures/$folder"
            } catch (e: Exception) {
                msg = "出错：${e.message}"
            } finally {
                r.release()
                running = false
                runOnUiThread { status.text = msg; start.text = "开始处理"; pick.isEnabled = true }
            }
        }.start()
    }

    private fun gray(p: Int) = (((p shr 16) and 255) * 299 + ((p shr 8) and 255) * 587 + (p and 255) * 114) / 1000

    private fun dhash(b: Bitmap): Long {
        val mid = Bitmap.createScaledBitmap(b, 72, 64, true)
        val s = Bitmap.createScaledBitmap(mid, 9, 8, true)
        var h = 0L
        for (y in 0 until 8) for (x in 0 until 8) {
            h = h shl 1
            if (gray(s.getPixel(x, y)) > gray(s.getPixel(x + 1, y))) h = h or 1L
        }
        return h
    }

    private fun save(b: Bitmap, folder: String, tMs: Long) {
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "frame_%08d.jpg".format(tMs))
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$folder")
        }
        val out = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return
        contentResolver.openOutputStream(out)?.use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    }
}
