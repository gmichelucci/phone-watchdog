package com.gmichelucci.phonewatchdog

import android.Manifest
import android.app.AlertDialog
import android.app.Dialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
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
    private lateinit var btnAdmin: Button
    private lateinit var btnUsage: Button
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

    private lateinit var devicePolicyManager: DevicePolicyManager
    private lateinit var adminComponent: ComponentName

    private val logBuilder = SpannableStringBuilder()
    private val photoFiles = mutableListOf<File>()
    private var selectedPhoto: File? = null

    private var activePermissionDialog: AlertDialog? = null
    private var pendingStartAfterPermissions = false
    private var awaitingSettingsReturn = false
    private var promptedNotificationsThisRound = false
    private var promptedAdminThisRound = false
    private var promptedUsageThisRound = false
    private var promptedBatteryThisRound = false
    private var launchCheckDone = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        refreshPermissionButtons()
        val camGranted = results[Manifest.permission.CAMERA] == true || hasCameraPermission()
        if (camGranted) {
            continuePermissionFlow()
        } else {
            showCameraDeniedDialog()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        devicePolicyManager = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        adminComponent = ComponentName(this, WatchdogDeviceAdminReceiver::class.java)
        setContentView(buildUi())
    }

    override fun onStart() {
        super.onStart()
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
            setOnClickListener { startPermissionFlow(autoStart = true) }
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

        // Atalhos de status das 3 permissoes de protecao completa
        val permRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        btnAdmin = makePermPill { openDeviceAdminPrompt() }
        btnUsage = makePermPill { openUsageAccessSettings() }
        btnBattery = makePermPill { openBatterySettings() }
        (btnAdmin.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(5)
        (btnUsage.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(5)
        permRow.addView(btnAdmin)
        permRow.addView(btnUsage)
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

    private fun makePermPill(onClick: () -> Unit): Button = Button(this).apply {
        isAllCaps = false
        textSize = 10.5f
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(4), dp(6), dp(4), dp(6))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }
    }

    private fun isDeviceAdminEnabled(): Boolean =
        devicePolicyManager.isAdminActive(adminComponent)

    private fun isUsageAccessEnabled(): Boolean =
        WatchdogService.hasUsageStatsAccess(this)

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun hasMissingPermissions(): Boolean =
        !hasCameraPermission() ||
            !hasNotificationPermission() ||
            !isDeviceAdminEnabled() ||
            !isUsageAccessEnabled() ||
            !isIgnoringBatteryOptimizations()

    private fun stylePill(btn: Button, ok: Boolean, okLabel: String, pendingLabel: String) {
        btn.text = if (ok) "✓ $okLabel" else pendingLabel
        btn.setTextColor(Color.parseColor(if (ok) "#4ADE80" else "#FBBF24"))
        btn.background = roundedBg("#1E293B", 6, if (ok) "#166534" else "#92400E")
    }

    private fun refreshPermissionButtons() {
        stylePill(btnAdmin, isDeviceAdminEnabled(), "Senha", "Senha errada")
        stylePill(btnUsage, isUsageAccessEnabled(), "Apps", "Apps abertos")
        stylePill(btnBattery, isIgnoringBatteryOptimizations(), "2º plano", "2º plano")
    }

    private fun openAppDetailsSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
        })
    }

    private fun openDeviceAdminPrompt() {
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
            putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Permite detectar tentativas de senha ou PIN incorreto na tela de bloqueio e fotografar automaticamente."
            )
        }
        startActivity(intent)
    }

    private fun openUsageAccessSettings() {
        Toast.makeText(
            this,
            "Selecione \"Phone Watchdog\" e ative \"Permitir acesso de uso\".",
            Toast.LENGTH_LONG
        ).show()
        try {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            })
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
    }

    private fun openBatterySettings() {
        Toast.makeText(
            this,
            "Em Bateria, selecione \"Sem restrições\" para manter o monitoramento em 2º plano.",
            Toast.LENGTH_LONG
        ).show()
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
            openAppDetailsSettings()
        }
    }

    private fun startPermissionFlow(autoStart: Boolean) {
        pendingStartAfterPermissions = autoStart
        promptedNotificationsThisRound = false
        promptedAdminThisRound = false
        promptedUsageThisRound = false
        promptedBatteryThisRound = false
        continuePermissionFlow()
    }

    private fun continuePermissionFlow() {
        activePermissionDialog?.dismiss()
        activePermissionDialog = null

        // 1. Runtime: Câmera + Notificações (Android 13+)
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

        // 2. DeviceAdmin (detecção de senha/PIN errado na tela de bloqueio)
        if (!isDeviceAdminEnabled() && !promptedAdminThisRound) {
            promptedAdminThisRound = true
            activePermissionDialog = AlertDialog.Builder(this)
                .setTitle("Detectar senha errada")
                .setMessage("Ative a proteção de desbloqueio para o Phone Watchdog fotografar automaticamente se alguém errar sua senha ou PIN.")
                .setPositiveButton("Ativar") { _, _ ->
                    awaitingSettingsReturn = true
                    openDeviceAdminPrompt()
                }
                .setNegativeButton("Pular") { _, _ -> continuePermissionFlow() }
                .setOnCancelListener { continuePermissionFlow() }
                .show()
            return
        }

        // 3. UsageStats (registrar quais apps foram abertos mesmo com o celular parado)
        if (!isUsageAccessEnabled() && !promptedUsageThisRound) {
            promptedUsageThisRound = true
            activePermissionDialog = AlertDialog.Builder(this)
                .setTitle("Detectar aplicativos abertos")
                .setMessage("Conceda \"Acesso a dados de uso\" para registrar quais apps (WhatsApp, Instagram, Galeria...) foram abertos mesmo com o celular parado na mesa.")
                .setPositiveButton("Ativar") { _, _ ->
                    awaitingSettingsReturn = true
                    openUsageAccessSettings()
                }
                .setNegativeButton("Pular") { _, _ -> continuePermissionFlow() }
                .setOnCancelListener { continuePermissionFlow() }
                .show()
            return
        }

        // 4. Bateria sem restrições (evita que Xiaomi/Samsung pausem o serviço de madrugada)
        if (!isIgnoringBatteryOptimizations() && !promptedBatteryThisRound) {
            promptedBatteryThisRound = true
            val skipLabel = if (pendingStartAfterPermissions) "Iniciar agora" else "Pular"
            activePermissionDialog = AlertDialog.Builder(this)
                .setTitle("Manter ativo em 2º plano")
                .setMessage("Defina o Phone Watchdog como \"Sem restrições\" de bateria para garantir que o Android não pause a proteção durante a noite.")
                .setPositiveButton("Configurar") { _, _ ->
                    awaitingSettingsReturn = true
                    openBatterySettings()
                }
                .setNegativeButton(skipLabel) { _, _ -> continuePermissionFlow() }
                .setOnCancelListener { continuePermissionFlow() }
                .show()
            return
        }

        // 5. Inicia monitoramento se veio do botão Iniciar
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
        line.startsWith("🚨") -> Color.parseColor("#F87171")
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
