package com.example.caller

import androidx.compose.ui.graphics.toArgb
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isGone
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.example.R
import com.example.data.db.model.CallerLookupResult
import com.example.domain.normalization.YemenOperatorDetector
import com.example.domain.normalization.YemenOperator
import com.example.domain.normalization.YemenLineType
import com.example.ui.theme.DaleelV2AccentDark
import com.example.ui.theme.DaleelV2BackgroundDark
import com.example.ui.theme.DaleelV2PrimaryDark
import com.example.ui.theme.DaleelV2OutlineDark
import com.example.ui.theme.DaleelV2SurfaceDark
import com.example.ui.theme.DaleelV2SuccessDark
import java.lang.ref.WeakReference

private class AccessibleDragHandleLayout(context: Context) : LinearLayout(context) {
    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

object CallerOverlayManager {

    private const val TAG = "DaleelCallerOverlay"

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentViewRef: WeakReference<View>? = null

    fun showOverlay(
        context: Context,
        result: CallerLookupResult,
        isOutgoing: Boolean
    ) {
        val appCtx = context.applicationContext
        if (!Settings.canDrawOverlays(appCtx)) {
            Log.w(TAG, "Overlay permission is not granted")
            return
        }

        mainHandler.post {
            dismissInternal(appCtx)

            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                // TYPE_APPLICATION_OVERLAY starts at API 26; TYPE_PHONE is required on API 24-25.
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val density = appCtx.resources.displayMetrics.density
            fun dp(value: Int): Int = (value * density).toInt()

            // Use public window insets on every supported Android release.
            // WindowMetrics is available on Android 11+; ViewCompat delivers root insets on older releases.
            val statusBarInset = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                wm.currentWindowMetrics.windowInsets
                    .getInsets(WindowInsets.Type.statusBars()).top
            } else {
                0
            }

            val params = WindowManager.LayoutParams(
                (appCtx.resources.displayMetrics.widthPixels * 0.90f).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = statusBarInset + dp(16)
            }

            val container = LinearLayout(appCtx).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(
                        DaleelV2SurfaceDark.copy(alpha = 0.97f).toArgb(),
                        DaleelV2BackgroundDark.toArgb()
                    )
                ).apply {
                    cornerRadius = dp(20).toFloat()
                    setStroke(dp(1), DaleelV2AccentDark.toArgb())
                }
                elevation = dp(10).toFloat()
            }

            // Header row: Badge + SIM + Close
            val headerRow = AccessibleDragHandleLayout(appCtx).apply {
                contentDescription = "منطقة سحب لتحريك نافذة معلومات المتصل"
                setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    contentDescription = "يمكن سحب هذه المنطقة لتحريك نافذة معلومات المتصل"
                }
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val directionBadge = TextView(appCtx).apply {
                val dir = if (isOutgoing) "مكالمة صادرة" else "مكالمة واردة"
                val sim = result.simLabel?.takeIf { it.isNotBlank() }
                    ?.let { appCtx.getString(R.string.caller_overlay_sim_label, it) }.orEmpty()
                text = appCtx.getString(R.string.caller_overlay_header, dir, sim)
                setTextColor(DaleelV2AccentDark.toArgb())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val closeBtn = TextView(appCtx).apply {
                text = "✕ إغلاق"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = GradientDrawable().apply {
                    setColor(Color.argb(0x33, 255, 255, 255))
                    cornerRadius = dp(12).toFloat()
                }
                setOnClickListener { dismissOverlay(appCtx) }
            }

            headerRow.addView(directionBadge)
            headerRow.addView(closeBtn)
            container.addView(headerRow)

            // Primary Name
            val primaryNameText = TextView(appCtx).apply {
                text = result.primaryName ?: appCtx.getString(R.string.caller_not_found)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(8), 0, dp(2))
            }
            container.addView(primaryNameText)

            // Phone Number
            val phoneText = TextView(appCtx).apply {
                text = result.queriedRawNumber
                setTextColor(DaleelV2PrimaryDark.toArgb())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }
            container.addView(phoneText)

            // Operator identification is a prefix-based estimate, not live network verification.
            val operatorIdentity = YemenOperatorDetector.detect(result.queriedRawNumber)
            if (operatorIdentity.lineType != YemenLineType.UNKNOWN) {
                val operatorRow = LinearLayout(appCtx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = View.LAYOUT_DIRECTION_RTL
                    setPadding(0, dp(5), 0, dp(2))
                }
                val logoResource = when (operatorIdentity.operator) {
                    YemenOperator.Y_TELECOM -> R.drawable.operator_y
                    YemenOperator.SABAFON -> R.drawable.operator_sabafon
                    YemenOperator.YOU -> R.drawable.operator_you
                    YemenOperator.YEMEN_MOBILE -> R.drawable.operator_yemen_mobile
                    YemenOperator.PUBLIC_TELECOM_FIXED -> R.drawable.operator_ptc
                    YemenOperator.THURAYA -> R.drawable.operator_thuraya
                    YemenOperator.TELEYEMEN_4G, YemenOperator.UNKNOWN -> 0
                }
                val brandLogoView: View = if (logoResource != 0) {
                    ImageView(appCtx).apply {
                        setImageResource(logoResource)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        adjustViewBounds = true
                        contentDescription = operatorIdentity.operator.arabicName
                        background = GradientDrawable().apply {
                            setColor(Color.WHITE)
                            cornerRadius = dp(9).toFloat()
                            setStroke(dp(1), DaleelV2OutlineDark.toArgb())
                        }
                        setPadding(dp(3), dp(3), dp(3), dp(3))
                    }
                } else {
                    TextView(appCtx).apply {
                        text = if (operatorIdentity.operator == YemenOperator.TELEYEMEN_4G) "4G" else "—"
                        setTextColor(DaleelV2SuccessDark.toArgb())
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        setTypeface(null, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        contentDescription = operatorIdentity.operator.arabicName
                        background = GradientDrawable().apply {
                            setColor(Color.WHITE)
                            cornerRadius = dp(9).toFloat()
                            setStroke(dp(1), DaleelV2OutlineDark.toArgb())
                        }
                    }
                }
                operatorRow.addView(
                    brandLogoView,
                    LinearLayout.LayoutParams(dp(70), dp(42)).apply { marginEnd = dp(8) }
                )
                val typeLabel = when (operatorIdentity.lineType) {
                    YemenLineType.MOBILE -> "محمول"
                    YemenLineType.FIXED_LANDLINE -> "ثابت"
                    YemenLineType.FIXED_WIRELESS_4G -> "ثابت لاسلكي"
                    YemenLineType.SATELLITE -> "اتصالات فضائية"
                    YemenLineType.UNKNOWN -> ""
                }
                val operatorText = TextView(appCtx).apply {
                    text = appCtx.getString(
                        R.string.caller_overlay_operator,
                        operatorIdentity.operator.arabicName,
                        typeLabel
                    )
                    setTextColor(DaleelV2AccentDark.toArgb())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTypeface(null, Typeface.BOLD)
                }
                operatorRow.addView(operatorText)
                container.addView(operatorRow)
            }

            if (result.externalRelationshipDetails.isNotEmpty()) {
                val linkedDetailsScroll = ScrollView(appCtx).apply {
                    visibility = View.GONE
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(168)
                    ).apply { topMargin = dp(6) }
                }
                val linkedDetailsList = LinearLayout(appCtx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = GradientDrawable().apply {
                        setColor(DaleelV2BackgroundDark.copy(alpha = 0.18f).toArgb())
                        cornerRadius = dp(12).toFloat()
                    }
                }
                result.externalRelationshipDetails.take(240).forEach { detail ->
                    val detailText = TextView(appCtx).apply {
                        text = detail
                        setTextColor(Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setPadding(0, dp(2), 0, dp(2))
                    }
                    linkedDetailsList.addView(detailText)
                }
                linkedDetailsScroll.addView(linkedDetailsList)
                val linkedDetailsToggle = TextView(appCtx).apply {
                    text = appCtx.getString(
                        R.string.caller_overlay_external_details_show,
                        result.externalRelationshipDetails.size
                    )
                    setTextColor(DaleelV2AccentDark.toArgb())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, dp(8), 0, dp(2))
                    setOnClickListener {
                        val showing = linkedDetailsScroll.visibility != View.VISIBLE
                        linkedDetailsScroll.visibility = if (showing) View.VISIBLE else View.GONE
                        text = if (showing) {
                            appCtx.getString(R.string.caller_overlay_external_details_hide)
                        } else {
                            appCtx.getString(
                                R.string.caller_overlay_external_details_show,
                                result.externalRelationshipDetails.size
                            )
                        }
                        runCatching { wm.updateViewLayout(container, params) }
                            .fold(onSuccess = {}, onFailure = {})
                    }
                }
                container.addView(linkedDetailsToggle)
                container.addView(linkedDetailsScroll)
            }

            val othersCount = (result.namesByFrequency.size - 1).coerceAtLeast(0)
            if (result.namesByFrequency.size > 1) {
                val expandedScroll = ScrollView(appCtx).apply {
                    visibility = View.GONE
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(8)
                    }
                }

                val namesListLayout = LinearLayout(appCtx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = GradientDrawable().apply {
                        setColor(DaleelV2BackgroundDark.copy(alpha = 0.14f).toArgb())
                        cornerRadius = dp(12).toFloat()
                    }
                }

                result.namesByFrequency.forEachIndexed { idx, nf ->
                    val itemView = TextView(appCtx).apply {
                        text = appCtx.getString(
                            R.string.caller_overlay_alternative_name,
                            idx + 1,
                            nf.rawName,
                            nf.occurrenceCount
                        )
                        setTextColor(Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setPadding(0, dp(3), 0, dp(3))
                    }
                    namesListLayout.addView(itemView)
                }
                expandedScroll.addView(namesListLayout)

                val toggleBtn = TextView(appCtx).apply {
                    text = appCtx.getString(R.string.caller_overlay_show_alternatives, othersCount)
                    setTextColor(DaleelV2AccentDark.toArgb())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, dp(8), 0, dp(2))
                    setOnClickListener {
                        if (expandedScroll.isGone) {
                            expandedScroll.visibility = View.VISIBLE
                            text = appCtx.getString(R.string.caller_overlay_hide_alternatives)
                        } else {
                            expandedScroll.visibility = View.GONE
                            text = appCtx.getString(R.string.caller_overlay_show_alternatives, othersCount)
                        }
                        runCatching { wm.updateViewLayout(container, params) }.fold(onSuccess = {}, onFailure = {})
                    }
                }

                container.addView(toggleBtn)
                container.addView(expandedScroll)
            }

            // Enable vertical dragging of the overlay window
            var initialY = 0
            var initialTouchY = 0f
            var isDragging = false
            val touchSlop = ViewConfiguration.get(appCtx).scaledTouchSlop
            headerRow.setOnTouchListener { touchedView, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialY = params.y
                        initialTouchY = event.rawY
                        isDragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val deltaY = (event.rawY - initialTouchY).toInt()
                        if (!isDragging && kotlin.math.abs(deltaY) > touchSlop) {
                            isDragging = true
                        }
                        if (isDragging) {
                            params.y = initialY + deltaY
                            runCatching { wm.updateViewLayout(container, params) }.fold(onSuccess = {}, onFailure = {})
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!isDragging) touchedView.performClick()
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> true
                    else -> false
                }
            }

            runCatching {
                wm.addView(container, params)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
                        val topInset = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
                        val targetY = topInset + dp(16)
                        if (params.y != targetY) {
                            params.y = targetY
                            runCatching { wm.updateViewLayout(view, params) }.fold(onSuccess = {}, onFailure = {})
                        }
                        insets
                    }
                    ViewCompat.requestApplyInsets(container)
                }
                currentViewRef = WeakReference(container)
            }.onFailure { error ->
                Log.e(TAG, "Unable to add caller overlay window", error)
            }
        }
    }

    fun dismissOverlay(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post { dismissInternal(appCtx) }
    }

    private fun dismissInternal(appCtx: Context) {
        val existing = currentViewRef?.get()
        if (existing != null && existing.isAttachedToWindow) {
            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            runCatching { wm.removeViewImmediate(existing) }.fold(onSuccess = {}, onFailure = {})
        }
        currentViewRef = null
    }
}
