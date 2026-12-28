package cz.bazar.android.ui

import android.app.Dialog
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageView
import androidx.fragment.app.DialogFragment
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.ImageLoader

class GalleryLightboxDialog : DialogFragment() {

    private var imageUrls: List<String> = emptyList()
    private var startIndex: Int = 0
    private var onPageChanged: ((Int) -> Unit)? = null

    /** Právě zobrazená fotka — po otočení telefonu galerie pokračuje na ní, ne na první. */
    private var currentIndex: Int = 0

    /** Po otočení telefonu ho volající (nová instance detailu) připojí znovu. */
    fun setOnPageChanged(listener: ((Int) -> Unit)?) {
        onPageChanged = listener
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_FRAME, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        arguments?.let {
            imageUrls = it.getStringArrayList(ARG_URLS).orEmpty()
            startIndex = it.getInt(ARG_INDEX, 0)
        }
        savedInstanceState?.let { startIndex = it.getInt(STATE_INDEX, startIndex) }
        startIndex = startIndex.coerceIn(0, (imageUrls.size - 1).coerceAtLeast(0))
        currentIndex = startIndex
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_INDEX, currentIndex)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return super.onCreateDialog(savedInstanceState).apply {
            window?.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
            window?.setBackgroundDrawableResource(android.R.color.black)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val client = BazarClient.get(requireContext())
        val root = FrameLayout(requireContext()).apply {
            setBackgroundColor(0xFF000000.toInt())
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        val counter = TextView(requireContext()).apply {
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
            setPadding(32, 24, 32, 24)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            )
        }

        val closeBtn = ImageButton(requireContext()).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setBackgroundColor(0x66000000)
            setPadding(24, 24, 24, 24)
            contentDescription = getString(R.string.close)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply { setMargins(16, 16, 16, 16) }
            setOnClickListener { dismiss() }
        }

        val pager = ViewPager2(requireContext()).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val img = ZoomableImageView(parent.context).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                    return object : RecyclerView.ViewHolder(img) {}
                }

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    val zoomView = holder.itemView as ZoomableImageView
                    zoomView.resetZoom()
                    ImageLoader.load(zoomView, imageUrls[position], client)
                }

                override fun getItemCount(): Int = imageUrls.size
            }
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    currentIndex = position
                    counter.text = "${position + 1} / ${imageUrls.size}"
                    onPageChanged?.invoke(position)
                }
            })
            setCurrentItem(startIndex, false)
        }

        counter.text = if (imageUrls.isNotEmpty()) "${startIndex + 1} / ${imageUrls.size}" else "0 / 0"

        fun arrow(symbol: String, description: String, gravityValue: Int, onClick: () -> Unit): TextView =
            TextView(requireContext()).apply {
                text = symbol
                textSize = 34f
                gravity = Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundColor(0x55000000)
                contentDescription = description
                layoutParams = FrameLayout.LayoutParams(96, 140, gravityValue).apply {
                    setMargins(12, 0, 12, 0)
                }
                setOnClickListener { onClick() }
            }

        val prev = arrow("‹", getString(R.string.previous), Gravity.CENTER_VERTICAL or Gravity.START) {
            if (imageUrls.isNotEmpty()) pager.setCurrentItem((pager.currentItem - 1 + imageUrls.size) % imageUrls.size, true)
        }
        val next = arrow("›", getString(R.string.next), Gravity.CENTER_VERTICAL or Gravity.END) {
            if (imageUrls.isNotEmpty()) pager.setCurrentItem((pager.currentItem + 1) % imageUrls.size, true)
        }
        if (imageUrls.size <= 1) {
            prev.visibility = View.GONE
            next.visibility = View.GONE
        }

        root.addView(pager)
        root.addView(prev)
        root.addView(next)
        root.addView(counter)
        root.addView(closeBtn)
        return root
    }

    private class ZoomableImageView(ctx: android.content.Context) : AppCompatImageView(ctx) {
        private var scale = 1f
        private var posX = 0f
        private var posY = 0f
        private var lastTouchX = 0f
        private var lastTouchY = 0f
        private var activePointerId = MotionEvent.INVALID_POINTER_ID

        init {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

        private val scaleDetector = ScaleGestureDetector(
            ctx,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    scale = (scale * detector.scaleFactor).coerceIn(1f, 4f)
                    if (scale == 1f) {
                        posX = 0f
                        posY = 0f
                    }
                    applyTransform()
                    return true
                }
            },
        )

        private val gestureDetector = GestureDetector(
            ctx,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (scale > 1.05f) {
                        resetZoom()
                    } else {
                        scale = 2.5f
                        applyTransform()
                    }
                    return true
                }
            },
        )

        fun resetZoom() {
            scale = 1f
            posX = 0f
            posY = 0f
            applyTransform()
        }

        private fun applyTransform() {
            scaleX = scale
            scaleY = scale
            translationX = posX
            translationY = posY
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val idx = event.actionIndex
                    lastTouchX = event.getX(idx)
                    lastTouchY = event.getY(idx)
                    activePointerId = event.getPointerId(idx)
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx != -1 && !scaleDetector.isInProgress && scale > 1f) {
                        val x = event.getX(idx)
                        val y = event.getY(idx)
                        posX += (x - lastTouchX) * scale
                        posY += (y - lastTouchY) * scale
                        val maxX = width * (scale - 1f) * 0.6f
                        val maxY = height * (scale - 1f) * 0.6f
                        posX = posX.coerceIn(-maxX, maxX)
                        posY = posY.coerceIn(-maxY, maxY)
                        lastTouchX = x
                        lastTouchY = y
                        applyTransform()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val idx = event.actionIndex
                    if (event.getPointerId(idx) == activePointerId) {
                        val newIdx = if (idx == 0) 1 else 0
                        if (newIdx < event.pointerCount) {
                            lastTouchX = event.getX(newIdx)
                            lastTouchY = event.getY(newIdx)
                            activePointerId = event.getPointerId(newIdx)
                        }
                    }
                }
            }
            return true
        }
    }

    companion object {
        private const val ARG_URLS = "urls"
        private const val ARG_INDEX = "index"
        private const val STATE_INDEX = "lightbox_index"

        fun newInstance(
            urls: ArrayList<String>,
            startIndex: Int,
            onPageChanged: ((Int) -> Unit)? = null,
        ): GalleryLightboxDialog = GalleryLightboxDialog().apply {
            arguments = Bundle().apply {
                putStringArrayList(ARG_URLS, urls)
                putInt(ARG_INDEX, startIndex)
            }
            this.onPageChanged = onPageChanged
        }
    }
}