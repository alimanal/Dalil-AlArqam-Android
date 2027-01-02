package com.example.caller

import androidx.compose.ui.graphics.toArgb
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isGone
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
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
import com.example.MainActivity
import com.example.data.db.model.CallerLookupResult
import com.example.domain.importer.ExternalSqliteStructuredFieldParser
import com.example.domain.normalization.YemenOperatorDetector
import com.example.domain.normalization.YemenOperator
import com.example.domain.normalization.YemenLineType
import com.example.ui.theme.DaleelV2AccentDark
import com.example.ui.theme.DaleelV2AccentLight
import com.example.ui.theme.DaleelV2BackgroundDark
import com.example.ui.theme.DaleelV2BackgroundLight
import com.example.ui.theme.DaleelV2PrimaryDark
import com.example.ui.theme.DaleelV2PrimaryLight
import com.example.ui.theme.DaleelV2OutlineDark
import com.example.ui.theme.DaleelV2OutlineLight
import com.example.ui.theme.DaleelV2SurfaceDark
import com.example.ui.theme.DaleelV2SurfaceLight
import com.example.ui.theme.DaleelV2SuccessDark
import com.example.ui.theme.DaleelV2SuccessLight
import com.example.ui.theme.DaleelV2TextPrimaryDark
import com.example.ui.theme.DaleelV2TextPrimaryLight
import com.example.ui.theme.DaleelV2TextSecondaryDark
import com.example.ui.theme.DaleelV2TextSecondaryLight
import java.lang.ref.WeakReference

internal class AccessibleDragHandleLayout(context: Context) : LinearLayout(context) {
    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

object CallerOverlayManager {

    private const val TAG = "DaleelCallerOverlay"
    const val EXTRA_EXTERNAL_SOURCE_ID = "caller_external_source_id"
    const val EXTRA_EXTERNAL_TABLE = "caller_external_table"
    const val EXTRA_EXTERNAL_ROW_ID = "caller_external_row_id"

    internal fun createOverlayCard(context: Context, isDarkTheme: Boolean): LinearLayout {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val surfaceColor = if (isDarkTheme) DaleelV2SurfaceDark else DaleelV2SurfaceLight
        val backgroundColor = if (isDarkTheme) DaleelV2BackgroundDark else DaleelV2BackgroundLight
        val accentColor = if (isDarkTheme) DaleelV2AccentDark else DaleelV2AccentLight
        return LinearLayout(context.applicationContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(surfaceColor.toArgb(), backgroundColor.toArgb())
            ).apply {
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), accentColor.toArgb())
            }
            elevation = dp(14).toFloat()
            tag = "caller_overlay_card"
            contentDescription = "بطاقة معلومات المتصل"
        }
    }

    internal fun createOverlayHeader(
        context: Context,
        result: CallerLookupResult,
        isOutgoing: Boolean,
        isDarkTheme: Boolean
    ): AccessibleDragHandleLayout {
        val appCtx = context.applicationContext
        val density = appCtx.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val accent = if (isDarkTheme) DaleelV2AccentDark else DaleelV2AccentLight
        val primary = if (isDarkTheme) DaleelV2PrimaryDark else DaleelV2PrimaryLight
        val textPrimary = if (isDarkTheme) DaleelV2TextPrimaryDark else DaleelV2TextPrimaryLight
        val muted = if (isDarkTheme) DaleelV2TextSecondaryDark else DaleelV2TextSecondaryLight

        val row = AccessibleDragHandleLayout(appCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            contentDescription = "منطقة سحب لتحريك نافذة معلومات المتصل"
            setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE)
            isClickable = true
            isFocusable = true
            setPadding(0, 0, 0, dp(8))
            tag = "caller_overlay_header"
        }
        val appIcon = ImageView(appCtx).apply {
            setImageResource(R.mipmap.ic_launcher_round)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "شعار دليل الأرقام"
            tag = "caller_overlay_app_icon"
        }
        row.addView(appIcon, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(8) })
        val appTitle = TextView(appCtx).apply {
            text = appCtx.getString(R.string.app_name)
            setTextColor(textPrimary.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            tag = "caller_overlay_app_title"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(appTitle)

        val operatorIdentity = YemenOperatorDetector.detect(result.queriedRawNumber)
        if (operatorIdentity.lineType != YemenLineType.UNKNOWN) {
            val logoResource = when (operatorIdentity.operator) {
                YemenOperator.Y_TELECOM -> R.drawable.operator_y
                YemenOperator.SABAFON -> R.drawable.operator_sabafon
                YemenOperator.YOU -> R.drawable.operator_you
                YemenOperator.YEMEN_MOBILE -> R.drawable.operator_yemen_mobile
                YemenOperator.PUBLIC_TELECOM_FIXED -> R.drawable.operator_ptc
                YemenOperator.THURAYA -> R.drawable.operator_thuraya
                YemenOperator.TELEYEMEN_4G, YemenOperator.UNKNOWN -> 0
            }
            val logo: View = if (logoResource != 0) {
                ImageView(appCtx).apply {
                    setImageResource(logoResource)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = GradientDrawable().apply {
                        setColor(android.graphics.Color.WHITE)
                        cornerRadius = dp(8).toFloat()
                        setStroke(dp(1), muted.toArgb())
                    }
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    contentDescription = operatorIdentity.operator.arabicName
                    tag = "caller_overlay_operator_logo"
                }
            } else {
                TextView(appCtx).apply {
                    text = appCtx.getString(R.string.caller_overlay_4g_badge)
                    setTextColor(primary.toArgb())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    tag = "caller_overlay_operator_logo"
                }
            }
            row.addView(logo, LinearLayout.LayoutParams(dp(40), dp(32)).apply { marginStart = dp(6) })
        }

        val direction = if (isOutgoing) "مكالمة صادرة" else "مكالمة واردة"
        val sim = result.simLabel?.takeIf { it.isNotBlank() }
            ?.let { appCtx.getString(R.string.caller_overlay_sim_label, it) }.orEmpty()
        val directionBadge = TextView(appCtx).apply {
            text = if (sim.isBlank()) direction else "$direction • $sim"
            setTextColor(accent.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(7), dp(6), dp(7), dp(6))
            background = GradientDrawable().apply {
                setColor(accent.copy(alpha = 0.18f).toArgb())
                cornerRadius = dp(10).toFloat()
            }
            tag = "caller_overlay_call_direction"
        }
        row.addView(directionBadge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })

        val closeButton = TextView(appCtx).apply {
            text = "✕"
            contentDescription = "إغلاق نافذة معلومات المتصل"
            setTextColor(textPrimary.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = GradientDrawable().apply {
                setColor(muted.copy(alpha = 0.18f).toArgb())
                cornerRadius = dp(10).toFloat()
            }
            tag = "caller_overlay_close"
            setOnClickListener { dismissOverlay(appCtx) }
        }
        row.addView(closeButton)
        row.setOnClickListener { row.contentDescription = "يمكن سحب هذه المنطقة لتحريك نافذة معلومات المتصل" }
        return row
    }

    internal fun importantOverlayFields(details: List<String>): List<Pair<String, String>> {
        val supported = setOf(
            "activation_state", "activation_address", "card_number", "card_type",
            "source", "phone_accounts", "phone_more_data_row", "imei_number", "imsi_number",
            "phone_serial", "sim_imei", "sim_numbers", "sim"
        )
        val collected = mutableListOf<Pair<String, String>>()
        details.asSequence()
            .flatMap { it.split(" • ").asSequence() }
            .forEach { part ->
                val separator = part.indexOf(": ")
                if (separator <= 0) return@forEach
                val key = part.substring(0, separator).substringAfterLast('.').trim().lowercase()
                val value = part.substring(separator + 2).trim()
                if (key !in supported || value.isBlank()) return@forEach

                when (key) {
                    "phone_accounts" -> {
                        val decoded = ExternalSqliteStructuredFieldParser.parsePhoneAccounts(value)
                        if (decoded.isEmpty() || decoded.any { it.rawFallback != null }) {
                            collected += key to value
                        } else {
                            decoded.flatMap { it.fields }.forEach { (field, fieldValue) ->
                                if (fieldValue.isNotBlank() && fieldValue != "—") {
                                    collected += field to fieldValue
                                }
                            }
                        }
                    }
                    "phone_more_data_row" -> {
                        val decoded = ExternalSqliteStructuredFieldParser.parsePhoneMoreData(value)
                        if (decoded == null || decoded.rawFallback != null) {
                            collected += key to value
                        } else {
                            decoded.fields.forEach { (field, fieldValue) ->
                                if (fieldValue.isNotBlank() && fieldValue != "—") {
                                    collected += field to fieldValue
                                }
                            }
                        }
                    }
                    else -> collected += key to value
                }
            }
        // Keep distinct values for a repeated column; only identical pairs are collapsed.
        return collected.distinct().take(12)
    }

    internal fun createOverlayDetailsButton(
        context: Context,
        result: CallerLookupResult,
        isDarkTheme: Boolean
    ): TextView? {
        val target = result.externalRecordTargets.firstOrNull() ?: return null
        val appCtx = context.applicationContext
        val accent = if (isDarkTheme) DaleelV2AccentDark else DaleelV2AccentLight
        return TextView(appCtx).apply {
            text = "عرض التفاصيل الكاملة"
            setTextColor(accent.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 8)
            tag = "caller_overlay_open_full_details"
            contentDescription = "فتح السجل الكامل في مستعرض القواعد المرتبطة"
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val openIntent = Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(EXTRA_EXTERNAL_SOURCE_ID, target.sourceId)
                    putExtra(EXTRA_EXTERNAL_TABLE, target.table)
                    putExtra(EXTRA_EXTERNAL_ROW_ID, target.rowId)
                }
                appCtx.startActivity(openIntent)
                dismissOverlay(appCtx)
            }
        }
    }


    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentViewRef: WeakReference<View>? = null

    fun showOverlay(
        context: Context,
        result: CallerLookupResult,
        isOutgoing: Boolean,
        isDarkTheme: Boolean = (
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        ) == Configuration.UI_MODE_NIGHT_YES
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
            val accentColor = (if (isDarkTheme) DaleelV2AccentDark else DaleelV2AccentLight).toArgb()
            val backgroundColor = (if (isDarkTheme) DaleelV2BackgroundDark else DaleelV2BackgroundLight).toArgb()
            val textPrimaryColor = (if (isDarkTheme) DaleelV2TextPrimaryDark else DaleelV2TextPrimaryLight).toArgb()
            val primaryColor = (if (isDarkTheme) DaleelV2PrimaryDark else DaleelV2PrimaryLight).toArgb()
            val outlineColor = (if (isDarkTheme) DaleelV2OutlineDark else DaleelV2OutlineLight).toArgb()
            val successColor = (if (isDarkTheme) DaleelV2SuccessDark else DaleelV2SuccessLight).toArgb()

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

            val container = createOverlayCard(appCtx, isDarkTheme)

            val headerRow = createOverlayHeader(appCtx, result, isOutgoing, isDarkTheme)
            container.addView(headerRow)

            // Primary Name
            val primaryNameText = TextView(appCtx).apply {
                text = result.primaryName ?: appCtx.getString(R.string.caller_not_found)
                setTextColor(textPrimaryColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(8), 0, dp(2))
            }
            container.addView(primaryNameText)

            // Phone Number
            val phoneText = TextView(appCtx).apply {
                text = result.queriedRawNumber
                setTextColor(primaryColor)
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
                            setStroke(dp(1), outlineColor)
                        }
                        setPadding(dp(3), dp(3), dp(3), dp(3))
                    }
                } else {
                    TextView(appCtx).apply {
                        text = if (operatorIdentity.operator == YemenOperator.TELEYEMEN_4G) "4G" else "—"
                        setTextColor(successColor)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        setTypeface(null, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        contentDescription = operatorIdentity.operator.arabicName
                        background = GradientDrawable().apply {
                            setColor(Color.WHITE)
                            cornerRadius = dp(9).toFloat()
                            setStroke(dp(1), outlineColor)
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
                    setTextColor(accentColor)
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
                        setColor((if (isDarkTheme) DaleelV2BackgroundDark else DaleelV2BackgroundLight).copy(alpha = 0.18f).toArgb())
                        cornerRadius = dp(12).toFloat()
                    }
                }
                result.externalRelationshipDetails.take(240).forEach { detail ->
                    val detailText = TextView(appCtx).apply {
                        text = detail
                        setTextColor(textPrimaryColor)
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
                    setTextColor(accentColor)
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

            val importantFields = importantOverlayFields(result.externalRelationshipDetails)
            if (importantFields.isNotEmpty()) {
                val highlightList = LinearLayout(appCtx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutDirection = View.LAYOUT_DIRECTION_RTL
                    setPadding(0, dp(4), 0, dp(2))
                }
                importantFields.forEach { (key, value) ->
                    val label = when (key) {
                        "activation_state" -> "المحافظة"
                        "activation_address" -> "مكان التفعيل"
                        "card_number" -> "رقم البطاقة"
                        "card_type" -> "نوع البطاقة"
                        "source" -> "المصدر"
                        "phone_accounts" -> "الحسابات"
                        "imei_number", "sim_imei" -> "IMEI"
                        "imsi_number" -> "IMSI"
                        "phone_serial" -> "الرقم التسلسلي"
                        "sim_numbers", "sim" -> "رقم الشريحة"
                        else -> ExternalSqliteStructuredFieldParser.labelForKey(key)
                    }
                    val baseColor = when (key) {
                        "activation_state", "activation_address" -> primaryColor
                        "card_number", "card_type" -> accentColor
                        "source" -> successColor
                        else -> backgroundColor
                    }
                    val chip = TextView(appCtx).apply {
                        text = appCtx.getString(R.string.caller_overlay_field_badge, label, value)
                        setTextColor(textPrimaryColor)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setPadding(dp(9), dp(6), dp(9), dp(6))
                        background = GradientDrawable().apply {
                            setColor(Color.argb(38, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor)))
                            cornerRadius = dp(10).toFloat()
                            setStroke(dp(1), outlineColor)
                        }
                        tag = "caller_overlay_field_$key"
                    }
                    highlightList.addView(chip, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(5) })
                }
                container.addView(highlightList)
            }
            createOverlayDetailsButton(appCtx, result, isDarkTheme)?.let { detailsButton ->
                container.addView(detailsButton, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ))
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
                        setColor((if (isDarkTheme) DaleelV2BackgroundDark else DaleelV2BackgroundLight).copy(alpha = 0.14f).toArgb())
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
                        setTextColor(textPrimaryColor)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setPadding(0, dp(3), 0, dp(3))
                    }
                    namesListLayout.addView(itemView)
                }
                expandedScroll.addView(namesListLayout)

                val toggleBtn = TextView(appCtx).apply {
                    text = appCtx.getString(R.string.caller_overlay_show_alternatives, othersCount)
                    setTextColor(accentColor)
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
