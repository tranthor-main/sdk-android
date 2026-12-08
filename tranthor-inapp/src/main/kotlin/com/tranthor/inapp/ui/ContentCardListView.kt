package com.tranthor.inapp.ui

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import com.tranthor.inapp.InAppItem
import com.tranthor.inapp.TranthorInApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The customer's open content cards, pinned first then newest. Call [bind] once. */
public class ContentCardListView(context: Context) : FrameLayout(context) {
    private var inApp: TranthorInApp? = null
    private var cards: List<InAppItem> = emptyList()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collecting: Job? = null
    private val density = context.resources.displayMetrics.density

    /** Shown when there are no cards. */
    public val emptyView: TextView = TextView(context).apply {
        text = "Nothing here yet"
        gravity = Gravity.CENTER
        textSize = 15f
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = cards.size
        override fun getItem(position: Int): InAppItem = cards[position]
        override fun getItemId(position: Int): Long = cards[position].id.hashCode().toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView as? ContentCardView ?: ContentCardView(context)
            inApp?.let { view.bind(it, cards[position]) }
            return view
        }
    }

    private val list = ListView(context).apply {
        divider = ColorDrawable(Color.TRANSPARENT)
        dividerHeight = (12 * density).toInt()
        selector = ColorDrawable(Color.TRANSPARENT)
        clipToPadding = false
        val side = (16 * density).toInt()
        setPadding(side, side, side, side)
        this.adapter = this@ContentCardListView.adapter
    }

    init {
        addView(list, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(emptyView, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
    }

    public fun bind(inApp: TranthorInApp) {
        this.inApp = inApp
        if (isAttachedToWindow) start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        start()
    }

    override fun onDetachedFromWindow() {
        collecting?.cancel()
        collecting = null
        super.onDetachedFromWindow()
    }

    private fun start() {
        val source = inApp ?: return
        collecting?.cancel()
        collecting = scope.launch {
            source.updates.collect { snapshot ->
                cards = snapshot.cards
                adapter.notifyDataSetChanged()
                emptyView.visibility = if (cards.isEmpty()) VISIBLE else GONE
            }
        }
        source.launchRefreshIfStale()
    }
}
