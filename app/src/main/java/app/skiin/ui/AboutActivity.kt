package app.skiin.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import app.skiin.R
import app.skiin.data.BuildInfo
import app.skiin.databinding.ActivityAboutBinding
import app.skiin.resorts.Resorts
import java.util.Locale

/**
 * About / data sources and licences. Carries the attribution the resort data requires:
 * "(c) OpenStreetMap contributors", OpenSkiMap.org, Open Database License (ODbL).
 */
class AboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.forceRtl(this)
        val b = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(b.root)
        Ui.applySystemBarInsets(b.root)
        b.toolbar.setNavigationOnClickListener { finish() }
        b.appLine.text = getString(R.string.about_app_line, app.skiin.BuildConfig.VERSION_NAME)
        b.build.text = getString(R.string.about_build, "‎" + BuildInfo.id)

        fun body() {
            val idx = Resorts.peekIndex()
            val world = idx?.size ?: 12_359
            val detail = idx?.areas?.count { it.hasDetail } ?: 3_765
            b.dataBody.text = getString(R.string.about_data_body, fmt(world), fmt(detail))
        }
        body()
        if (Resorts.peekIndex() == null) {
            Thread {
                Resorts.index(applicationContext)
                runOnUiThread { if (!isDestroyed) body() }
            }.apply { isDaemon = true }.start()
        }

        link(b.links, R.string.about_link_osm, "https://www.openstreetmap.org/copyright")
        link(b.links, R.string.about_link_openskimap, "https://openskimap.org/")
        link(b.links, R.string.about_link_odbl, "https://opendatacommons.org/licenses/odbl/1-0/")
    }

    private fun fmt(n: Int): String = String.format(Locale.US, "%,d", n)

    private fun link(parent: LinearLayout, label: Int, url: String) {
        val d = resources.displayMetrics.density
        val v = TextView(this).apply {
            setText(label)
            setTextAppearance(R.style.SkiIn_Text_Subtitle)
            textSize = 15f
            setTextColor(ContextCompat.getColor(this@AboutActivity, R.color.skiin_primary))
            textDirection = View.TEXT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
            minHeight = (48 * d).toInt()
            compoundDrawablePadding = (10 * d).toInt()
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_external, 0, 0, 0)
            TextViewCompat.setCompoundDrawableTintList(this, ContextCompat.getColorStateList(this@AboutActivity, R.color.skiin_primary))
            setBackgroundResource(android.R.color.transparent)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                Ux.tick(it)
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Throwable) {
                    Ui.toast(this@AboutActivity, getString(R.string.ui_cannot_open))
                }
            }
        }
        parent.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}
