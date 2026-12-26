package com.gmichelucci.phonewatchdog

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), WatchdogStore.Listener {

    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnAccessibility: Button
    private lateinit var btnBattery: Button
    private lateinit var edtGrace: EditText
    private lateinit var edtCooldown: EditText
    private lateinit var txtStatus: TextView
    private lateinit var txtLog: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var txtPhotosTitle: TextView
    private lateinit var imgPreview: ImageView
    private lateinit var txtPhotoInfo: TextView
    private lateinit var galleryRow: LinearLayout

    private val logBuilder = SpannableStringBuilder()
    private val photoFiles = mutableListOf<File>()
    private var selectedPhoto: File? = null

    private var activePermissionDialog: AlertDialog? = null
    private var pendingStartAfterPermissions = false
    private var awaitingSettingsReturn = false
    private var promptedNotificationsThisRound = false
    private var promptedBatteryThisRound = false
    private var promptedAccessibilityThisRound = false
    private var launchCheckDone = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        refreshPermissionButtons()
        val camGranted = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (camGranted) {
            continuePermissionFlow()
        } else {
            showCameraDeniedDialog()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
    }

    override fun onStart() {
        super.onStart()
        // Sempre recarrega logs e fotos capturados enquanto o app esteve minimizado
        loadExistingLog()
        reloadGallery()
        refreshPermissionButtons()
        WatchdogStore.addListener(this)
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionButtons()

        if (awaitingSettingsReturn) {
            awaitingSettingsReturn = false
            continuePermissionFlow()
            return
        }

        if (!launchCheckDone) {
            launchCheckDone = true
            if (hasMissingPermissions()) {
                startPermissionFlow(autoStart = false)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        WatchdogStore.removeListener(this)
    }

    override fun onDestroy() {
        activePermissionDialog?.dismiss()
        activePermissionDialog = null
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundedBg(colorHex: String, radiusDp: Int = 10, strokeHex: String? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
        }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B101D"))
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#111827", 12, "#1E293B")
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val txtTitle = TextView(this).apply {
            text = "👁️ Phone Watchdog"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        txtStatus = TextView(this).apply {
            text = "● PARADO"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
        }
        titleRow.addView(txtTitle)
        titleRow.addView(txtStatus)
        header.addView(titleRow)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        btnStart = Button(this).apply {
            text = "▶  Iniciar"
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg("#16A34A", 8)
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(8) }
            setOnClickListener { onStartClicked() }
        }
        btnStop = Button(this).apply {
            text = "■  Encerrar"
            isAllCaps = false
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg("#475569", 8)
            isEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
            setOnClickListener { onStopClicked() }
        }
        btnRow.addView(btnStart)
        btnRow.addView(btnStop)
        header.addView(btnRow)

        val cfgRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        edtGrace = makeNumberInput("5")
        edtCooldown = makeNumberInput("5")
        cfgRow.addView(makeSmallLabel("Espera (s): "))
        cfgRow.addView(edtGrace)
        cfgRow.addView(makeSmallLabel("   Foto a cada (s): "))
        cfgRow.addView(edtCooldown)
        header.addView(cfgRow)

        // Atalhos de permissao para segundo plano completo (Toques/Apps + Bateria sem restricao)
        val permRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        btnAccessibility = Button(this).apply {
            isAllCaps = false
            textSize = 11.5f
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(8), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
            setOnClickListener { openAccessibilitySettings() }
        }
        btnBattery = Button(this).apply {
            isAllCaps = false
            textSize = 11.5f
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(8), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { requestIgnoreBatteryOptimizations() }
        }
        permRow.addView(btnAccessibility)
        permRow.addView(btnBattery)
        header.addView(permRow)

        root.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // Card de Relatório
        val logCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#0F172A", 12, "#1E293B")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val logHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val txtLogTitle = TextView(this).apply {
            text = "RELATÓRIO DE ATIVIDADES"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnClearLog = makeSmallActionButton("Limpar log") { confirmClearLog() }
        logHeader.addView(txtLogTitle)
        logHeader.addView(btnClearLog)
        logCard.addView(logHeader)

        logScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#090D18"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = dp(8) }
        }
        txtLog = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setLineSpacing(dp(2).toFloat(), 1.15f)
        }
        logScroll.addView(txtLog)
        logCard.addView(logScroll)

        root.addView(logCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ).apply { topMargin = dp(10) })

        // Card de Fotos
        val photoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#0F172A", 12, "#1E293B")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val photoHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        txtPhotosTitle = TextView(this).apply {
            text = "FOTOS CAPTURADAS (0)"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnClearPhotos = makeSmallActionButton("Limpar fotos") { confirmClearPhotos() }
        photoHeader.addView(txtPhotosTitle)
        photoHeader.addView(btnClearPhotos)
        photoCard.addView(photoHeader)

        imgPreview = ImageView(this).apply {
            setBackgroundColor(Color.parseColor("#090D18"))
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = dp(8) }
            setOnClickListener { selectedPhoto?.let { openFullScreenPhoto(it) } }
        }
        photoCard.addView(imgPreview)

        txtPhotoInfo = TextView(this).apply {
            text = "Nenhuma foto capturada ainda"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(6))
        }
        photoCard.addView(txtPhotoInfo)

        val hScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(74)
            )
        }
        galleryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hScroll.addView(galleryRow)
        photoCard.addView(hScroll)

        root.addView(photoCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1.15f
        ).apply { topMargin = dp(10) })

        return root
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val list = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return list.any { it.resolveInfo?.serviceInfo?.packageName == packageName }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun refreshPermissionButtons() {
        val accOn = isAccessibilityEnabled()
        btnAccessibility.text = if (accOn) "✓ Toques/Apps ativo" else "Ativar Toques/Apps"
        btnAccessibility.setTextColor(Color.parseColor(if (accOn) "#4ADE80" else "#FBBF24"))
        btnAccessibility.background = roundedBg("#1E293B", 6, if (accOn) "#166534" else "#92400E")

        val batOk = isIgnoringBatteryOptimizations()
        btnBattery.text = if (batOk) "✓ 2º plano liberado" else "Liberar 2º plano"
        btnBattery.setTextColor(Color.parseColor(if (batOk) "#4ADE80" else "#FBBF24"))
        btnBattery.background = roundedBg("#1E293B", 6, if (batOk) "#166534" else "#92400E")
    }

    private fun openAppDetailsSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
        }
        startActivity(intent)
    }

    private fun openAccessibilitySettings() {
        Toast.makeText(
            this,
            "Procure \"Phone Watchdog (Toques e Apps)\" em Apps instalados e ative.",
            Toast.LENGTH_LONG
        ).show()
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun hasMissingPermissions(): Boolean =
        !hasCameraPermission() ||
            !hasNotificationPermission() ||
            !isIgnoringBatteryOptimizations() ||
            !isAccessibilityEnabled()

    private fun startPermissionFlow(autoStart: Boolean) {
        pendingStartAfterPermissions = autoStart
        promptedNotificationsThisRound = false
        promptedBatteryThisRound = false
        promptedAccessibilityThisRound = false
        continuePermissionFlow()
    }

    private fun continuePermissionFlow() {
        activePermissionDialog?.dismiss()
        activePermissionDialog = null

        // 1. Permissões de runtime: Câmera + Notificações (Android 13+)
        val runtimeNeeded = mutableListOf<String>()
        if (!hasCameraPermission()) runtimeNeeded.add(Manifest.permission.CAMERA)
        if (!hasNotificationPermission() && !promptedNotificationsThisRound && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            promptedNotificationsThisRound = true
            runtimeNeeded.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (runtimeNeeded.isNotEmpty()) {
            permissionLauncher.launch(runtimeNeeded.toTypedArray())
            return
        }

        // 2. Permissão de 2º plano sem restrição de bateria
        if (!isIgnoringBatteryOptimizations() && !promptedBatteryThisRound) {
            promptedBatteryThisRound = true
            activePermissionDialog = AlertDialog.Builder(this)
                .setTitle("Permitir execução em 2º plano")
                .setMessage("Para o Phone Watchdog continuar tirando fotos com o app minimizado ou a tela apagada, libere o uso de bateria sem restrições.")
                .setPositiveButton("Permitir") { _, _ ->
                    awaitingSettingsReturn = true
                    requestIgnoreBatteryOptimizations()
                }
                .setNegativeButton("Pular") { _, _ -> continuePermissionFlow() }
                .setOnCancelListener { continuePermissionFlow() }
                .show()
            return
        }

        // 3. Permissão de Acessibilidade (toques, digitação e abertura de outros apps)
        if (!isAccessibilityEnabled() && !promptedAccessibilityThisRound) {
            val skipLabel = if (pendingStartAfterPermissions) "Iniciar mesmo assim" else "Agora não"
            activePermissionDialog = AlertDialog.Builder(this)
                .setTitle("Ativar detecção de Toques e Apps")
                .setMessage(
                    "Ative \"Phone Watchdog (Toques e Apps)\" em Acessibilidade para detectar cliques e abertura de outros apps mesmo com o celular parado.\n\n" +
                        "Dica Android 13+: se a opção aparecer bloqueada como \"Configuração restrita\", toque em \"Info do app\" abaixo → menu ⋮ (topo direito) → Permitir configurações restritas."
                )
                .setPositiveButton("Ativar agora") { _, _ ->
                    promptedAccessibilityThisRound = true
                    awaitingSettingsReturn = true
                    openAccessibilitySettings()
                }
                .setNeutralButton("Info do app") { _, _ ->
                    // Não marca como pulado para reexibir o convite de Acessibilidade ao voltar
                    awaitingSettingsReturn = true
                    openAppDetailsSettings()
                }
                .setNegativeButton(skipLabel) { _, _ ->
                    promptedAccessibilityThisRound = true
                    continuePermissionFlow()
                }
                .setOnCancelListener {
                    promptedAccessibilityThisRound = true
                    pendingStartAfterPermissions = false
                }
                .show()
            return
        }

        // 4. Todas verificadas: inicia monitoramento se veio do botão Iniciar
        if (pendingStartAfterPermissions && hasCameraPermission()) {
            pendingStartAfterPermissions = false
            launchWatchdogService()
        } else {
            pendingStartAfterPermissions = false
        }
    }

    private fun showCameraDeniedDialog() {
        activePermissionDialog?.dismiss()
        activePermissionDialog = AlertDialog.Builder(this)
            .setTitle("Permissão de Câmera necessária")
            .setMessage("Sem a permissão da câmera, o Phone Watchdog não consegue fotografar quem mexer no celular. Ative a câmera nas configurações do app.")
            .setPositiveButton("Abrir configurações") { _, _ ->
                awaitingSettingsReturn = true
                openAppDetailsSettings()
            }
            .setNegativeButton("Cancelar") { _, _ ->
                pendingStartAfterPermissions = false
            }
            .show()
    }

    private fun makeSmallLabel(label: String): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.parseColor("#94A3B8"))
        textSize = 12.5f
    }

    private fun makeNumberInput(initial: String): EditText = EditText(this).apply {
        setText(initial)
        inputType = InputType.TYPE_CLASS_NUMBER
        setTextColor(Color.WHITE)
        textSize = 13f
        gravity = Gravity.CENTER
        background = roundedBg("#1E293B", 6, "#334155")
        setPadding(dp(6), dp(4), dp(6), dp(4))
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(32))
    }

    private fun makeSmallActionButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.parseColor("#CBD5E1"))
        textSize = 11.5f
        background = roundedBg("#1E293B", 6, "#334155")
        setPadding(dp(10), 0, dp(10), 0)
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28))
        setOnClickListener { onClick() }
    }

    private fun onStartClicked() {
        startPermissionFlow(autoStart = true)
    }

    private fun launchWatchdogService() {
        val grace = (edtGrace.text.toString().toIntOrNull() ?: 5).coerceIn(0, 120)
        val cooldown = (edtCooldown.text.toString().toIntOrNull() ?: 5).coerceIn(1, 300)
        val intent = Intent(this, WatchdogService::class.java).apply {
            action = WatchdogService.ACTION_START
            putExtra(WatchdogService.EXTRA_GRACE, grace)
            putExtra(WatchdogService.EXTRA_COOLDOWN, cooldown)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun onStopClicked() {
        val intent = Intent(this, WatchdogService::class.java).apply {
            action = WatchdogService.ACTION_STOP
        }
        startService(intent)
    }

    override fun onStateChanged(snapshot: WatchdogSnapshot) {
        val active = snapshot.state != WatchdogState.STOPPED
        btnStart.isEnabled = !active
        btnStart.background = roundedBg(if (active) "#475569" else "#16A34A", 8)
        btnStop.isEnabled = active
        btnStop.background = roundedBg(if (active) "#DC2626" else "#475569", 8)
        btnStop.setTextColor(if (active) Color.WHITE else Color.parseColor("#CBD5E1"))
        edtGrace.isEnabled = !active
        edtCooldown.isEnabled = !active

        when (snapshot.state) {
            WatchdogState.STOPPED -> {
                txtStatus.text = "● PARADO"
                txtStatus.setTextColor(Color.parseColor("#94A3B8"))
            }
            WatchdogState.COUNTDOWN -> {
                txtStatus.text = "● INICIANDO (${snapshot.countdownSec}s)..."
                txtStatus.setTextColor(Color.parseColor("#FBBF24"))
            }
            WatchdogState.MONITORING -> {
                txtStatus.text = "● MONITORANDO"
                txtStatus.setTextColor(Color.parseColor("#4ADE80"))
            }
        }
    }

    override fun onLogAppended(line: String) {
        appendStyledBlock(line)
    }

    override fun onPhotoAdded(file: File) {
        if (photoFiles.any { it.absolutePath == file.absolutePath }) return
        photoFiles.add(0, file)
        addThumbView(file, prepend = true)
        showPhoto(file)
        txtPhotosTitle.text = "FOTOS CAPTURADAS (${photoFiles.size})"
    }

    private fun pickLineColor(line: String): Int = when {
        line.startsWith("⚠️") -> Color.parseColor("#FBBF24")
        line.startsWith("📸") -> Color.parseColor("#38BDF8")
        line.startsWith("🧠") || line.startsWith("━━") || line.startsWith("   ") -> Color.parseColor("#4ADE80")
        line.startsWith("👁️") -> Color.parseColor("#94A3B8")
        line.startsWith("[AVISO]") -> Color.parseColor("#F87171")
        else -> Color.parseColor("#E2E8F0")
    }

    private fun appendStyledBlock(block: String) {
        val lines = block.replace("\r\n", "\n").split('\n')
        for (line in lines) {
            val start = logBuilder.length
            logBuilder.append(line).append('\n')
            logBuilder.setSpan(
                ForegroundColorSpan(pickLineColor(line)),
                start,
                logBuilder.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        txtLog.text = logBuilder
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun loadExistingLog() {
        logBuilder.clear()
        val existing = WatchdogStore.readLog(this)
        if (existing.isNotEmpty()) {
            appendStyledBlock(existing)
        } else {
            txtLog.text = "Toque em ▶ Iniciar para armar o monitoramento em segundo plano."
        }
    }

    private fun reloadGallery() {
        photoFiles.clear()
        galleryRow.removeAllViews()
        val files = WatchdogStore.listPhotos(this)
        photoFiles.addAll(files)
        files.forEach { addThumbView(it, prepend = false) }
        txtPhotosTitle.text = "FOTOS CAPTURADAS (${photoFiles.size})"
        if (photoFiles.isNotEmpty()) {
            showPhoto(photoFiles.first())
        } else {
            selectedPhoto = null
            imgPreview.setImageBitmap(null)
            txtPhotoInfo.text = "Nenhuma foto capturada ainda"
        }
    }

    private fun addThumbView(file: File, prepend: Boolean) {
        val bmp = decodeScaledRotatedBitmap(file, dp(100), dp(68)) ?: return
        val iv = ImageView(this).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundedBg("#1E293B", 6, "#334155")
            setPadding(dp(2), dp(2), dp(2), dp(2))
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(64)).apply { marginEnd = dp(8) }
            setOnClickListener { showPhoto(file) }
        }
        if (prepend) galleryRow.addView(iv, 0) else galleryRow.addView(iv)
    }

    private fun showPhoto(file: File) {
        if (!file.exists()) return
        selectedPhoto = file
        val bmp = decodeScaledRotatedBitmap(file, 960, 720)
        imgPreview.setImageBitmap(bmp)
        val dt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault()).format(Date(file.lastModified()))
        txtPhotoInfo.text = "${file.name}  •  $dt  (toque na foto para ampliar)"
    }

    private fun openFullScreenPhoto(file: File) {
        if (!file.exists()) return
        val bmp = decodeScaledRotatedBitmap(file, 1600, 1600) ?: return
        Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            val iv = ImageView(this@MainActivity).apply {
                setBackgroundColor(Color.BLACK)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bmp)
                setOnClickListener { dismiss() }
            }
            setContentView(iv)
            show()
        }
    }

    private fun decodeScaledRotatedBitmap(file: File, reqW: Int, reqH: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            var sample = 1
            while (opts.outWidth / sample > reqW * 2 || opts.outHeight / sample > reqH * 2) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null

            val rotation = when (
                ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            ) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (rotation == 0f) return raw

            val matrix = Matrix().apply { postRotate(rotation) }
            val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            if (rotated != raw) raw.recycle()
            rotated
        } catch (_: Exception) {
            null
        }
    }

    private fun confirmClearLog() {
        AlertDialog.Builder(this)
            .setTitle("Limpar log")
            .setMessage("Apagar todo o histórico de atividades registradas?")
            .setPositiveButton("Limpar") { _, _ ->
                WatchdogStore.clearLog(this)
                logBuilder.clear()
                txtLog.text = ""
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmClearPhotos() {
        AlertDialog.Builder(this)
            .setTitle("Limpar fotos")
            .setMessage("Apagar todas as fotos salvas pelo Phone Watchdog?")
            .setPositiveButton("Limpar") { _, _ ->
                val failed = WatchdogStore.clearPhotos(this)
                reloadGallery()
                if (failed > 0) {
                    Toast.makeText(this, "$failed foto(s) não puderam ser apagadas.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
