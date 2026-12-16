package dev.wakeclaude

import ai.picovoice.porcupine.Porcupine
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var prefs: Prefs

    private lateinit var status: TextView
    private lateinit var accessKey: EditText
    private lateinit var keywordSpinner: Spinner
    private lateinit var sensitivity: SeekBar
    private lateinit var sensitivityLabel: TextView
    private lateinit var cooldown: SeekBar
    private lateinit var cooldownLabel: TextView
    private lateinit var modeAssistant: RadioButton
    private lateinit var modeApp: RadioButton
    private lateinit var toggle: Button
    private lateinit var permMic: Button
    private lateinit var permNotif: Button
    private lateinit var permOverlay: Button

    /** Spinner values: built-in keyword names, plus CUSTOM when a .ppn has been imported. */
    private val keywordValues = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        status = findViewById(R.id.status)
        accessKey = findViewById(R.id.access_key)
        keywordSpinner = findViewById(R.id.keyword)
        sensitivity = findViewById(R.id.sensitivity)
        sensitivityLabel = findViewById(R.id.sensitivity_label)
        cooldown = findViewById(R.id.cooldown)
        cooldownLabel = findViewById(R.id.cooldown_label)
        modeAssistant = findViewById(R.id.mode_assistant)
        modeApp = findViewById(R.id.mode_app)
        toggle = findViewById(R.id.toggle)
        permMic = findViewById(R.id.perm_mic)
        permNotif = findViewById(R.id.perm_notif)
        permOverlay = findViewById(R.id.perm_overlay)

        accessKey.setText(prefs.accessKey)
        bindSliders()
        bindKeywords()

        (if (prefs.launchMode == LaunchMode.ASSISTANT) modeAssistant else modeApp).isChecked = true
        modeAssistant.setOnClickListener { prefs.launchMode = LaunchMode.ASSISTANT }
        modeApp.setOnClickListener { prefs.launchMode = LaunchMode.CLAUDE_APP }

        permMic.setOnClickListener { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC) }
        permNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }
        permOverlay.setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        findViewById<Button>(R.id.battery).setOnClickListener {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        findViewById<Button>(R.id.import_ppn).setOnClickListener {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                REQ_PPN
            )
        }
        findViewById<Button>(R.id.test_launch).setOnClickListener {
            val opened = AssistantLauncher.launch(this, prefs.launchMode)
            if (opened == null) toast(getString(R.string.err_launch))
        }
        findViewById<Button>(R.id.get_key).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.picovoice.ai/")))
        }
        toggle.setOnClickListener { onToggle() }
    }

    override fun onResume() {
        super.onResume()
        WakeWordService.stateListener = { runOnUiThread { render() } }
        render()
    }

    override fun onPause() {
        prefs.accessKey = accessKey.text.toString()
        WakeWordService.stateListener = null
        super.onPause()
    }

    // ------------------------------------------------------------------ start/stop

    private fun onToggle() {
        prefs.accessKey = accessKey.text.toString()

        if (WakeWordService.state != WakeWordService.State.STOPPED &&
            WakeWordService.state != WakeWordService.State.ERROR
        ) {
            WakeWordService.stop(this)
            toggle.postDelayed({ render() }, 300)
            return
        }

        when {
            prefs.accessKey.isBlank() -> toast(getString(R.string.err_no_key))
            !hasMic() -> requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            !Settings.canDrawOverlays(this) -> {
                toast(getString(R.string.need_overlay))
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            else -> {
                prefs.lastError = null
                WakeWordService.start(this)   // started while we're in the foreground, so mic access is allowed
                toggle.postDelayed({ render() }, 500)
            }
        }
    }

    // ------------------------------------------------------------------ UI binding

    private fun bindSliders() {
        sensitivity.max = 100
        sensitivity.progress = (prefs.sensitivity * 100).toInt()
        sensitivityLabel.text = getString(R.string.sensitivity_fmt, sensitivity.progress)
        sensitivity.setOnSeekBarChangeListener(SimpleSeek { p ->
            prefs.sensitivity = p / 100f
            sensitivityLabel.text = getString(R.string.sensitivity_fmt, p)
        })

        cooldown.max = 57 // 3..60 seconds
        cooldown.progress = prefs.cooldownSeconds.coerceIn(3, 60) - 3
        cooldownLabel.text = getString(R.string.cooldown_fmt, prefs.cooldownSeconds)
        cooldown.setOnSeekBarChangeListener(SimpleSeek { p ->
            prefs.cooldownSeconds = p + 3
            cooldownLabel.text = getString(R.string.cooldown_fmt, p + 3)
        })
    }

    private fun bindKeywords() {
        keywordValues.clear()
        val labels = mutableListOf<String>()
        if (prefs.hasCustomKeyword) {
            keywordValues += Prefs.CUSTOM
            labels += getString(R.string.custom_keyword)
        }
        Porcupine.BuiltInKeyword.values().forEach {
            keywordValues += it.name
            labels += it.name.replace('_', ' ').lowercase()
        }
        keywordSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        keywordSpinner.setSelection(keywordValues.indexOf(prefs.keyword).coerceAtLeast(0))
        keywordSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                prefs.keyword = keywordValues[pos]
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun render() {
        val s = WakeWordService.state
        status.text = when (s) {
            WakeWordService.State.LISTENING -> getString(R.string.ui_listening)
            WakeWordService.State.COOLDOWN -> getString(R.string.status_cooldown)
            WakeWordService.State.MIC_BUSY -> getString(R.string.status_mic_busy)
            WakeWordService.State.ERROR -> prefs.lastError ?: getString(R.string.status_error)
            WakeWordService.State.STOPPED -> prefs.lastError ?: getString(R.string.status_stopped)
        }
        val running = s != WakeWordService.State.STOPPED && s != WakeWordService.State.ERROR
        toggle.text = getString(if (running) R.string.stop else R.string.start)

        permMic.isEnabled = !hasMic()
        permMic.text = getString(if (hasMic()) R.string.perm_mic_ok else R.string.perm_mic)
        val notifOk = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        permNotif.isEnabled = !notifOk
        permNotif.text = getString(if (notifOk) R.string.perm_notif_ok else R.string.perm_notif)
        val overlayOk = Settings.canDrawOverlays(this)
        permOverlay.isEnabled = !overlayOk
        permOverlay.text = getString(if (overlayOk) R.string.perm_overlay_ok else R.string.perm_overlay)
    }

    // ------------------------------------------------------------------ results

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    @Deprecated("Fine for a single-activity utility app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PPN || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                prefs.customKeywordFile.outputStream().use { input.copyTo(it) }
            }
            prefs.keyword = Prefs.CUSTOM
            bindKeywords()
            toast(getString(R.string.ppn_imported))
        } catch (e: Exception) {
            toast(getString(R.string.ppn_failed, e.message ?: ""))
        }
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private class SimpleSeek(val onChange: (Int) -> Unit) : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) { if (fromUser) onChange(progress) }
        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }

    companion object {
        private const val REQ_MIC = 1
        private const val REQ_NOTIF = 2
        private const val REQ_PPN = 3
    }
}
