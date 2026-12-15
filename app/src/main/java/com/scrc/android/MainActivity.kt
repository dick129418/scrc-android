package com.scrc.android

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.tabs.TabLayout
import com.scrc.android.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var historyStore: ConnectionHistoryStore
    private lateinit var passwordStore: UnlockPasswordStore
    private var passwordKey = ""
    private var loadingPassword = false
    private var selectedPreset: ResolutionPreset = ResolutionPreset.ADAPT
    private var selectedPerf: PerformancePreset = PerformancePreset.BALANCED
    private var customBitRate = 8_000_000
    private var customMaxFps = 0
    private var customCodec = VideoCodecOption.H264
    private var scanJob: Job? = null
    private var appListJob: Job? = null
    private var otgJob: Job? = null
    private var connectJob: Job? = null
    private var fileJob: Job? = null
    private var a11yJob: Job? = null
    private var appMode = false
    private var showTabs = false
    private var linkAlive = false
    private var linkExpanded = true
    private var a11yLoaded = false
    private var fileCancelled = false
    private var installedPkg: String? = null

    private val mirrorLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.data?.getBooleanExtra(MirrorActivity.EXTRA_DROP_LINK, false) == true) dropLink()
    }

    private val pickFileLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) sendUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppTheme.finishCut(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        historyStore = ConnectionHistoryStore.from(this)
        passwordStore = UnlockPasswordStore.from(this)
        val prefs = getSharedPreferences(ConnectionHistoryStore.PREFS, MODE_PRIVATE)

        binding.inputHost.setText(prefs.getString(KEY_HOST, "192.168.1."))
        binding.inputPort.setText(prefs.getString(KEY_PORT, "5555"))
        binding.inputMaxSize.setText(prefs.getString(KEY_CUSTOM_MAX, "1280"))
        binding.switchPowerSave.isChecked = prefs.getBoolean(KEY_POWER_SAVE, false)
        binding.switchAudio.isChecked = prefs.getBoolean(KEY_AUDIO, true)
        binding.switchLowLatency.isChecked = prefs.getBoolean(KEY_LOW_LATENCY, false)

        val savedLabel = prefs.getString(KEY_PRESET, ResolutionPreset.ADAPT.label)
        selectedPreset = ResolutionPreset.fromLabel(savedLabel.orEmpty())
        selectedPerf = PerformancePreset.fromLabel(
            prefs.getString(KEY_PERF, PerformancePreset.BALANCED.label).orEmpty(),
        )
        customBitRate = BitRateChoices.nearest(prefs.getInt(KEY_BITRATE, 8_000_000))
        customMaxFps = FpsChoices.nearest(prefs.getInt(KEY_MAX_FPS, 0))
        customCodec = VideoCodecOption.fromServer(
            prefs.getString(KEY_CODEC, VideoCodecOption.H264.serverValue).orEmpty(),
        )

        appMode = prefs.getBoolean(KEY_APP_MODE, false)
        binding.toggleMode.check(if (appMode) R.id.modeApp else R.id.modeMirror)
        binding.toggleMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            appMode = checkedId == R.id.modeApp
            updateModeUi()
        }
        updateModeUi()

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            ResolutionPreset.labels(),
        )
        binding.inputResolution.setAdapter(adapter)
        binding.inputResolution.setText(selectedPreset.label, false)
        binding.inputResolution.setOnItemClickListener { _, _, position, _ ->
            selectedPreset = ResolutionPreset.entries[position]
            updateResolutionUi()
        }
        updateResolutionUi()
        setupPerformanceUi()
        bindUnlockPassword()
        renderHistory()
        val restoreTab = DeviceLink.selectedTab
        setupTabs()

        bindThemeSwitch(binding.switchTheme)
        bindThemeSwitch(binding.switchThemeConnected)
        binding.btnConnect.setOnClickListener { connectFromInput() }
        binding.btnOtgActivate.setOnClickListener { startOtgActivate() }
        binding.btnOtgMirror.setOnClickListener { connectUsb() }
        binding.btnScan.setOnClickListener {
            if (scanJob?.isActive == true) cancelScan() else startScan()
        }
        binding.btnWirelessPair.setOnClickListener { startWirelessPair() }
        binding.btnStartMirror.setOnClickListener { startMirrorFromTab() }
        binding.btnDropLink.setOnClickListener { dropLink() }
        binding.textConnected.setOnClickListener {
            linkExpanded = !linkExpanded
            applyPanels()
        }
        binding.btnPickFile.setOnClickListener {
            if (requireLink() == null || !ensureIdle()) return@setOnClickListener
            pickFileLauncher.launch("*/*")
        }
        binding.btnInstallLocal.setOnClickListener { pickLocalApp() }
        binding.btnPullRemote.setOnClickListener { pickRemoteApp() }
        binding.btnCancelFile.setOnClickListener {
            fileCancelled = true
            DeviceLink.current?.cancelTransfer()
        }
        binding.btnOpenInstalled.setOnClickListener { openInstalled() }
        binding.btnA11yRefresh.setOnClickListener { loadA11y() }

        val existing = DeviceLink.current
        val tab = if (existing != null) restoreTab else 0
        if (existing != null) {
            showTabs = true
            linkAlive = true
            linkExpanded = false
        }
        binding.tabs.getTabAt(tab)?.select()
        showTab(tab)
        applyPanels()
    }

    override fun onResume() {
        super.onResume()
        renderHistory()
        val link = DeviceLink.current
        if (link == null || link.usb || !linkAlive || connectJob?.isActive == true) return
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    link.use(applicationContext) { it.shell("echo ok").allOutput.contains("ok") }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            if (DeviceLink.current !== link || fileJob?.isActive == true) return@launch
            if (!ok) markDropped()
        }
    }

    override fun onDestroy() {
        scanJob?.cancel()
        appListJob?.cancel()
        otgJob?.cancel()
        connectJob?.cancel()
        fileJob?.cancel()
        a11yJob?.cancel()
        if (isFinishing) DeviceLink.clear()
        super.onDestroy()
    }

    private fun bindThemeSwitch(switch: MaterialSwitch) {
        switch.isSaveEnabled = false
        switch.isChecked = AppTheme.isLight(this)
        switch.setOnCheckedChangeListener { _, checked ->
            if (checked != AppTheme.isLight(this)) AppTheme.setLight(this, checked)
        }
    }

    private fun setupTabs() {
        val tabs = binding.tabs
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = showTab(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        tabs.addTab(tabs.newTab().setText(R.string.tab_mirror), false)
        tabs.addTab(tabs.newTab().setText(R.string.tab_files), false)
        tabs.addTab(tabs.newTab().setText(R.string.tab_a11y), false)
    }

    private fun showTab(index: Int) {
        DeviceLink.selectedTab = index
        binding.pageMirror.isVisible = index == 0
        binding.pageFiles.isVisible = index == 1
        binding.pageA11y.isVisible = index == 2
        if (index == 2 && !a11yLoaded && linkAlive) loadA11y()
    }

    private fun applyPanels() {
        binding.barConnected.isVisible = showTabs
        binding.scrollConnect.isVisible = !showTabs || linkExpanded
        binding.panelTabs.isVisible = showTabs
        val link = DeviceLink.current
        if (showTabs && linkAlive && link != null) binding.textConnected.text = link.title
        binding.btnConnect.setText(if (showTabs) R.string.action_reconnect else R.string.action_connect)
        val busy = appListJob?.isActive == true || fileJob?.isActive == true
        binding.btnStartMirror.isEnabled = linkAlive && !busy
    }

    private fun onConnected(link: DeviceLink) {
        DeviceLink.hold(link)
        if (!link.usb && link.host.isNotBlank()) {
            historyStore.remember(link.host, link.port, link.name, tls = link.tls)
            renderHistory()
        }
        showTabs = true
        linkAlive = true
        linkExpanded = false
        a11yLoaded = false
        DeviceLink.selectedTab = 0
        binding.textStatus.setText(R.string.status_connected)
        showUnlockPassword(unlockKey())
        applyPanels()
        binding.tabs.getTabAt(0)?.select()
        showTab(0)
    }

    private fun markDropped() {
        if (!showTabs) return
        linkAlive = false
        linkExpanded = true
        DeviceLink.clear()
        binding.textConnected.setText(R.string.status_link_lost)
        binding.textStatus.setText(R.string.status_link_lost)
        applyPanels()
    }

    private fun dropLink() {
        fileCancelled = true
        DeviceLink.current?.cancelTransfer()
        fileJob?.cancel()
        a11yJob?.cancel()
        showTabs = false
        linkAlive = false
        linkExpanded = true
        a11yLoaded = false
        DeviceLink.clear()
        binding.textStatus.setText(R.string.status_idle)
        applyPanels()
    }

    private fun requireLink(): DeviceLink? {
        val link = DeviceLink.current
        if (link != null && linkAlive) return link
        if (showTabs) markDropped() else {
            Toast.makeText(this, R.string.status_link_lost, Toast.LENGTH_SHORT).show()
        }
        return null
    }

    private fun ensureIdle(): Boolean {
        if (fileJob?.isActive == true || appListJob?.isActive == true || otgJob?.isActive == true || connectJob?.isActive == true) {
            Toast.makeText(this, R.string.action_busy, Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun setConnectBusy(busy: Boolean) {
        binding.btnConnect.isEnabled = !busy
        binding.btnScan.isEnabled = !busy
        binding.btnWirelessPair.isEnabled = !busy
        binding.btnOtgActivate.isEnabled = !busy
        binding.btnOtgMirror.isEnabled = !busy
    }

    private fun connectFromInput() {
        val host = binding.inputHost.text?.toString()?.trim().orEmpty()
        val port = binding.inputPort.text?.toString()?.toIntOrNull() ?: 5555
        if (host.isEmpty()) {
            Toast.makeText(this, "请输入被控手机 IP", Toast.LENGTH_SHORT).show()
            return
        }
        connectWifi(host, port)
    }

    private fun connectWifi(host: String, port: Int) {
        if (!ensureIdle()) return
        binding.inputHost.setText(host)
        binding.inputPort.setText(port.toString())
        persistPrefs(host, port, binding.inputMaxSize.text?.toString()?.toIntOrNull(), binding.switchPowerSave.isChecked)
        setConnectBusy(true)
        binding.textStatus.setText(R.string.status_connecting)
        connectJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { DeviceLink.openWifi(applicationContext, host, port) }
            }
            setConnectBusy(false)
            connectJob = null
            result.onSuccess { onConnected(it) }.onFailure {
                binding.textStatus.text = friendlyConnect(it)
                Toast.makeText(this@MainActivity, binding.textStatus.text, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startOtgActivate() {
        if (!ensureIdle()) return
        val port = binding.inputPort.text?.toString()?.toIntOrNull() ?: OtgAdbActivator.DEFAULT_PORT
        binding.btnOtgActivate.isEnabled = false
        binding.btnOtgMirror.isEnabled = false
        binding.textStatus.text = getString(R.string.otg_busy)
        otgJob = lifecycleScope.launch {
            val result = runCatching {
                OtgAdbActivator.activate(this@MainActivity, port) { status ->
                    runOnUiThread { binding.textStatus.text = status }
                }
            }
            binding.btnOtgActivate.isEnabled = true
            binding.btnOtgMirror.isEnabled = true
            otgJob = null
            result.onSuccess { activated ->
                binding.inputPort.setText(activated.port.toString())
                if (!activated.host.isNullOrBlank()) {
                    binding.inputHost.setText(activated.host)
                    historyStore.remember(activated.host, activated.port)
                    renderHistory()
                    binding.textStatus.text = getString(R.string.otg_success_host, activated.host, activated.port)
                } else {
                    binding.textStatus.text = getString(R.string.otg_success, activated.port)
                }
                Toast.makeText(this@MainActivity, binding.textStatus.text, Toast.LENGTH_LONG).show()
            }.onFailure {
                binding.textStatus.text = getString(R.string.otg_failed, friendlyConnect(it))
                Toast.makeText(this@MainActivity, binding.textStatus.text, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun connectUsb() {
        if (!ensureIdle()) return
        binding.btnOtgActivate.isEnabled = false
        binding.btnOtgMirror.isEnabled = false
        binding.textStatus.setText(R.string.otg_mirror_busy)
        otgJob = lifecycleScope.launch {
            val result = runCatching {
                val usb = getSystemService(USB_SERVICE) as UsbManager
                val found = withContext(Dispatchers.IO) { UsbAdb.find(usb) }
                    ?: error("未找到 ADB 设备。请用 OTG 连接被控手机并开启 USB 调试")
                binding.textStatus.text = "请允许 USB 权限…"
                UsbAdb.ensurePermission(this@MainActivity, usb, found.first)
                withContext(Dispatchers.IO) { DeviceLink.openUsb(applicationContext) }
            }
            binding.btnOtgActivate.isEnabled = true
            binding.btnOtgMirror.isEnabled = true
            otgJob = null
            result.onSuccess { onConnected(it) }.onFailure {
                binding.textStatus.text = getString(R.string.otg_failed, friendlyConnect(it))
                Toast.makeText(this@MainActivity, binding.textStatus.text, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startMirrorFromTab() {
        val link = requireLink() ?: return
        if (!ensureIdle()) return
        val custom = binding.inputMaxSize.text?.toString()?.toIntOrNull()
        if (selectedPreset == ResolutionPreset.CUSTOM && (custom == null || custom <= 0)) {
            Toast.makeText(this, "请输入有效的自定义最大边长", Toast.LENGTH_SHORT).show()
            return
        }
        val maxSize = selectedPreset.resolveMaxSize(this, custom)
        val video = currentVideoOptions()
        val powerSave = binding.switchPowerSave.isChecked
        rememberUnlockPassword(link.usb)
        persistPrefs(
            host = link.host.ifBlank { null },
            port = if (link.usb || link.tls) null else link.port,
            customMax = custom,
            powerSave = powerSave,
        )
        if (appMode) {
            loadAppsAndPick(maxSize, video, powerSave, link.host, if (link.usb) 5555 else link.port, link.usb, link.tls)
        } else {
            launchMirror(
                SessionConfig(
                    host = link.host,
                    port = if (link.usb) 5555 else link.port,
                    maxSize = maxSize,
                    usb = link.usb,
                    videoBitRate = video.videoBitRate,
                    maxFps = video.maxFps,
                    videoCodec = video.videoCodec.serverValue,
                    lowLatencyEncode = video.lowLatencyEncode,
                    tls = link.tls,
                ),
                powerSave,
            )
        }
    }

    private fun loadAppsAndPick(
        maxSize: Int,
        video: VideoOptions,
        powerSave: Boolean,
        host: String = "",
        port: Int = 5555,
        usb: Boolean = false,
        tls: Boolean = false,
    ) {
        if (appListJob?.isActive == true) return
        binding.btnStartMirror.isEnabled = false
        binding.textStatus.text = getString(R.string.action_load_apps)
        appListJob = lifecycleScope.launch {
            val result = runCatching {
                AppLaunchStore.from(this@MainActivity).sort(
                    if (usb) RemoteAppLister.listAppsUsb(applicationContext)
                    else RemoteAppLister.listApps(applicationContext, host, port, tls),
                )
            }
            binding.btnStartMirror.isEnabled = linkAlive
            appListJob = null
            val apps = result.getOrElse {
                val msg = it.message ?: it.javaClass.simpleName
                binding.textStatus.text = getString(R.string.app_list_failed, msg)
                Toast.makeText(this@MainActivity, getString(R.string.app_list_failed, msg), Toast.LENGTH_LONG).show()
                if (isLinkError(it)) markDropped()
                return@launch
            }
            if (apps.isEmpty()) {
                Toast.makeText(this@MainActivity, R.string.app_list_empty, Toast.LENGTH_SHORT).show()
                binding.textStatus.text = getString(R.string.app_list_empty)
                return@launch
            }
            binding.textStatus.setText(R.string.status_connected)
            showAppPicker(R.string.title_pick_app, apps) { app ->
                AppLaunchStore.from(this@MainActivity).remember(app.packageName)
                val display = ResolutionPreset.localDisplaySpec(this@MainActivity)
                launchMirror(
                    SessionConfig(
                        host = host,
                        port = port,
                        maxSize = maxSize,
                        newDisplay = display,
                        startAppPackage = app.packageName,
                        usb = usb,
                        videoBitRate = video.videoBitRate,
                        maxFps = video.maxFps,
                        videoCodec = video.videoCodec.serverValue,
                        lowLatencyEncode = video.lowLatencyEncode,
                        tls = tls,
                    ),
                    powerSave,
                )
            }
        }
    }

    private fun showAppPicker(title: Int, apps: List<DeviceApp>, onPicked: (DeviceApp) -> Unit) {
        val view = layoutInflater.inflate(R.layout.dialog_app_picker, null)
        val search = view.findViewById<EditText>(R.id.inputAppSearch)
        val listView = view.findViewById<ListView>(R.id.listApps)
        val adapter = AppListAdapter(apps)
        listView.adapter = adapter
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(view)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                adapter.filter(s?.toString().orEmpty())
            }
        })
        listView.setOnItemClickListener { _, _, position, _ ->
            val app = adapter.getItem(position)
            dialog.dismiss()
            onPicked(app)
        }
        dialog.show()
    }

    private fun launchMirror(config: SessionConfig, powerSave: Boolean) {
        mirrorLauncher.launch(
            Intent(this, MirrorActivity::class.java).apply {
                putExtra(MirrorActivity.EXTRA_HOST, config.host)
                putExtra(MirrorActivity.EXTRA_PORT, config.port)
                putExtra(MirrorActivity.EXTRA_MAX_SIZE, config.maxSize)
                putExtra(MirrorActivity.EXTRA_POWER_SAVE, powerSave)
                putExtra(MirrorActivity.EXTRA_AUDIO, binding.switchAudio.isChecked)
                putExtra(MirrorActivity.EXTRA_NEW_DISPLAY, config.newDisplay)
                putExtra(MirrorActivity.EXTRA_START_APP, config.startAppPackage)
                putExtra(MirrorActivity.EXTRA_USB, config.usb)
                putExtra(MirrorActivity.EXTRA_BIT_RATE, config.videoBitRate)
                putExtra(MirrorActivity.EXTRA_MAX_FPS, config.maxFps)
                putExtra(MirrorActivity.EXTRA_VIDEO_CODEC, config.videoCodec)
                putExtra(MirrorActivity.EXTRA_LOW_LATENCY, config.lowLatencyEncode)
                putExtra(MirrorActivity.EXTRA_TLS, config.tls)
            },
        )
    }

    private fun sendUri(uri: Uri) {
        val link = requireLink() ?: return
        if (!ensureIdle()) return
        val name = displayName(uri) ?: "file"
        fileCancelled = false
        installedPkg = null
        binding.btnOpenInstalled.isVisible = false
        setFileBusy(true, getString(R.string.file_sending))
        fileJob = lifecycleScope.launch {
            val copied = withContext(Dispatchers.IO) {
                runCatching {
                    val dest = File(cacheDir, "send-${System.currentTimeMillis()}")
                    contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    } ?: error("读不到文件")
                    dest
                }
            }
            val file = copied.getOrElse {
                setFileBusy(false, it.message ?: "读不到文件")
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                runCatching { RemoteFiles.send(applicationContext, link, file, name) }
            }
            file.delete()
            if (fileCancelled) {
                setFileBusy(false, getString(R.string.file_cancelled))
                return@launch
            }
            result.onSuccess { sent ->
                installedPkg = sent.installedPkg
                binding.btnOpenInstalled.isVisible = sent.installedPkg != null
                val status = when {
                    sent.installError != null -> getString(R.string.file_install_failed_saved)
                    sent.installedPkg != null -> getString(R.string.file_installed)
                    else -> getString(R.string.file_saved)
                }
                setFileBusy(false, status)
            }.onFailure { showFileFailure(link, it) }
        }
    }

    private fun pickRemoteApp() {
        val link = requireLink() ?: return
        if (!ensureIdle()) return
        fileCancelled = false
        setFileBusy(true, getString(R.string.file_listing_remote))
        fileJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    link.useFresh(applicationContext) { dadb ->
                        RemoteAppLister.listOn(applicationContext, dadb)
                    }
                }
            }
            if (fileCancelled) {
                setFileBusy(false, getString(R.string.file_cancelled))
                return@launch
            }
            result.onSuccess { apps ->
                fileJob = null
                setFileBusy(false, "")
                if (apps.isEmpty()) {
                    Toast.makeText(this@MainActivity, R.string.app_list_empty, Toast.LENGTH_SHORT).show()
                    return@onSuccess
                }
                showAppPicker(R.string.action_pull_remote, apps) { pullRemote(link, it) }
            }.onFailure {
                fileJob = null
                showFileFailure(link, it)
            }
        }
    }

    private fun pullRemote(link: DeviceLink, app: DeviceApp) {
        if (!linkAlive || DeviceLink.current !== link) return
        if (fileJob?.isActive == true) {
            Toast.makeText(this, R.string.action_busy, Toast.LENGTH_SHORT).show()
            return
        }
        fileCancelled = false
        setFileBusy(true, getString(R.string.file_pulling))
        fileJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { RemoteFiles.pullApk(applicationContext, link, app.name, app.packageName) }
            }
            if (fileCancelled) {
                setFileBusy(false, getString(R.string.file_cancelled))
                return@launch
            }
            result.onSuccess { count ->
                val status = if (count <= 1) {
                    getString(R.string.file_pulled)
                } else {
                    getString(R.string.file_pulled_many, count)
                }
                setFileBusy(false, status)
            }.onFailure { showFileFailure(link, it) }
        }
    }

    private fun pickLocalApp() {
        val link = requireLink() ?: return
        if (!ensureIdle()) return
        lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) { loadLocalApps() }
            if (apps.isEmpty()) {
                Toast.makeText(this@MainActivity, R.string.app_list_empty, Toast.LENGTH_SHORT).show()
                return@launch
            }
            showAppPicker(R.string.action_install_local, apps.map { it.app }) { picked ->
                val full = apps.first { it.app.packageName == picked.packageName }
                if (RemoteFiles.hasReadableData(full.app.packageName)) {
                    val box = MaterialCheckBox(this@MainActivity).apply {
                        text = getString(R.string.file_with_data)
                        setPadding(48, 24, 48, 8)
                    }
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(full.app.name)
                        .setView(box)
                        .setPositiveButton(R.string.action_install) { _, _ ->
                            installLocal(link, full, box.isChecked)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    installLocal(link, full, false)
                }
            }
        }
    }

    private fun installLocal(link: DeviceLink, app: LocalApp, withData: Boolean) {
        if (!linkAlive || DeviceLink.current !== link) return
        if (fileJob?.isActive == true) {
            Toast.makeText(this, R.string.action_busy, Toast.LENGTH_SHORT).show()
            return
        }
        fileCancelled = false
        installedPkg = null
        binding.btnOpenInstalled.isVisible = false
        val status = if (withData) R.string.file_installing_data else R.string.file_installing
        setFileBusy(true, getString(status))
        fileJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    RemoteFiles.installLocal(
                        applicationContext,
                        link,
                        app.app.name,
                        app.app.packageName,
                        app.apks,
                        withData,
                    )
                }
            }
            if (fileCancelled) {
                setFileBusy(false, getString(R.string.file_cancelled))
                return@launch
            }
            result.onSuccess {
                installedPkg = app.app.packageName
                binding.btnOpenInstalled.isVisible = true
                setFileBusy(false, getString(R.string.file_installed))
            }.onFailure { showFileFailure(link, it) }
        }
    }

    private fun openInstalled() {
        val pkg = installedPkg ?: return
        val link = requireLink() ?: return
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                runCatching { RemoteFiles.openApp(applicationContext, link, pkg) }.exceptionOrNull()
            }
            if (err != null) {
                Toast.makeText(this@MainActivity, err.message ?: "没有打开", Toast.LENGTH_SHORT).show()
                if (isLinkError(err)) markDropped()
            }
        }
    }

    private fun setFileBusy(busy: Boolean, status: String) {
        binding.progressFile.isVisible = busy
        binding.btnCancelFile.isVisible = busy
        binding.btnPickFile.isEnabled = !busy
        binding.btnInstallLocal.isEnabled = !busy
        binding.btnPullRemote.isEnabled = !busy
        binding.textFileStatus.text = status
        applyPanels()
    }

    private fun showFileFailure(link: DeviceLink, error: Throwable) {
        if (fileCancelled) {
            setFileBusy(false, getString(R.string.file_cancelled))
            return
        }
        setFileBusy(false, error.message ?: "传输失败")
        if (DeviceLink.current === link && isLinkError(error)) markDropped()
    }

    private fun loadA11y() {
        val link = requireLink() ?: return
        if (fileJob?.isActive == true) {
            Toast.makeText(this, R.string.action_busy, Toast.LENGTH_SHORT).show()
            return
        }
        binding.textA11ySummary.setText(R.string.a11y_loading)
        a11yJob?.cancel()
        a11yJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                var failure: Throwable? = null
                repeat(2) {
                    val once = runCatching { readA11y(link) }
                    once.onSuccess { return@withContext once }
                    val err = once.exceptionOrNull() ?: return@withContext once
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    failure = err
                }
                Result.failure(failure ?: IllegalStateException("读取失败"))
            }
            if (DeviceLink.current !== link) return@launch
            result.onSuccess { renderA11y(link, it) }.onFailure {
                a11yLoaded = false
                binding.textA11ySummary.text = getString(R.string.a11y_failed, it.message ?: "")
            }
        }
    }

    private fun readA11y(link: DeviceLink): List<A11yService> =
        link.useFresh(applicationContext) { dadb ->
            val items = RemoteA11y.list { dadb.shell(it).allOutput }
            val apps = runCatching { RemoteAppLister.listOn(applicationContext, dadb) }
                .getOrDefault(emptyList())
                .associateBy { it.packageName }
            RemoteA11y.withAppNames(items, apps)
        }

    private fun renderA11y(link: DeviceLink, items: List<A11yService>) {
        a11yLoaded = true
        binding.textA11ySummary.text = if (items.isEmpty()) {
            getString(R.string.a11y_empty)
        } else {
            getString(R.string.a11y_summary, items.count { it.enabled }, items.size)
        }
        binding.listA11y.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (item in items) {
            val row = inflater.inflate(R.layout.item_a11y_row, binding.listA11y, false)
            row.findViewById<TextView>(R.id.textA11yLabel).text = item.label
            row.findViewById<TextView>(R.id.textA11yDetail).text = item.detail
            val sw = row.findViewById<MaterialSwitch>(R.id.switchA11y)
            var ignore = true
            sw.isChecked = item.enabled
            ignore = false
            sw.setOnCheckedChangeListener { _, checked ->
                if (ignore || checked == item.enabled) return@setOnCheckedChangeListener
                sw.isEnabled = false
                lifecycleScope.launch {
                    val err = withContext(Dispatchers.IO) {
                        runCatching {
                            link.use(applicationContext) { dadb ->
                                val shell = { cmd: String -> dadb.shell(cmd).allOutput }
                                RemoteA11y.setEnabled(shell, item.serviceId, checked)
                            }
                        }.exceptionOrNull()
                    }
                    if (DeviceLink.current !== link) return@launch
                    if (err != null) {
                        ignore = true
                        sw.isChecked = item.enabled
                        ignore = false
                        sw.isEnabled = true
                        Toast.makeText(this@MainActivity, err.message ?: "没有改成", Toast.LENGTH_SHORT).show()
                        if (isLinkError(err)) markDropped()
                    } else {
                        loadA11y()
                    }
                }
            }
            binding.listA11y.addView(row)
        }
    }

    private fun loadLocalApps(): List<LocalApp> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .map { ri ->
                val ai = ri.activityInfo.applicationInfo
                val apks = buildList {
                    if (!ai.sourceDir.isNullOrBlank()) add(ai.sourceDir)
                    ai.splitSourceDirs?.let { addAll(it) }
                }
                LocalApp(
                    DeviceApp(
                        name = ri.loadLabel(pm).toString(),
                        packageName = ai.packageName,
                        system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                    ),
                    apks,
                )
            }
            .filter { it.apks.isNotEmpty() }
            .distinctBy { it.app.packageName }
            .sortedBy { it.app.name.lowercase() }
    }

    private fun displayName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && index >= 0) return cursor.getString(index)
        }
        return uri.lastPathSegment
    }

    private fun friendlyConnect(t: Throwable): String {
        val msg = t.message.orEmpty()
        val name = t.javaClass.simpleName
        return when {
            name.contains("Authentication", true) || msg.contains("Authentication", true) ->
                "对方需要点允许调试"
            msg.contains("ECONNREFUSED", true) || msg.contains("Connection refused", true) ->
                "端口没开，确认无线调试已经打开"
            msg.contains("timed out", true) || msg.contains("Timeout", true) ->
                "连接超时，确认同一网络和地址"
            else -> msg.ifBlank { "连接失败" }
        }
    }

    private fun isLinkError(t: Throwable): Boolean {
        val msg = (t.message ?: "") + t.javaClass.simpleName
        return listOf("closed", "reset", "broken", "ECONN", "timeout", "Timeout", "Socket", "USB").any {
            msg.contains(it, true)
        }
    }

    private fun currentVideoOptions(): VideoOptions = selectedPerf.toVideoOptions(
        customBitRate = customBitRate,
        customMaxFps = customMaxFps,
        customCodec = customCodec,
        customLowLatency = binding.switchLowLatency.isChecked,
    )

    private fun persistPrefs(host: String?, port: Int?, customMax: Int?, powerSave: Boolean) {
        getSharedPreferences(ConnectionHistoryStore.PREFS, MODE_PRIVATE).edit {
            if (host != null) putString(KEY_HOST, host)
            if (port != null) putString(KEY_PORT, port.toString())
            putString(KEY_PRESET, selectedPreset.label)
            putString(KEY_CUSTOM_MAX, customMax?.toString() ?: "1280")
            putBoolean(KEY_POWER_SAVE, powerSave)
            putBoolean(KEY_AUDIO, binding.switchAudio.isChecked)
            putBoolean(KEY_APP_MODE, appMode)
            putString(KEY_PERF, selectedPerf.label)
            putInt(KEY_BITRATE, customBitRate)
            putInt(KEY_MAX_FPS, customMaxFps)
            putString(KEY_CODEC, customCodec.serverValue)
            putBoolean(KEY_LOW_LATENCY, binding.switchLowLatency.isChecked)
        }
    }

    private fun setupPerformanceUi() {
        binding.inputPerformance.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_list_item_1, PerformancePreset.labels()),
        )
        binding.inputPerformance.setText(selectedPerf.label, false)
        binding.inputPerformance.setOnItemClickListener { _, _, position, _ ->
            selectedPerf = PerformancePreset.entries[position]
            if (selectedPerf != PerformancePreset.CUSTOM) {
                customBitRate = selectedPerf.videoBitRate
                customMaxFps = selectedPerf.maxFps
                customCodec = selectedPerf.videoCodec
                binding.switchLowLatency.isChecked = selectedPerf.lowLatencyEncode
                syncCustomDropdowns()
            }
            updatePerformanceUi()
        }
        binding.inputBitRate.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_list_item_1, BitRateChoices.labels()),
        )
        binding.inputMaxFps.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_list_item_1, FpsChoices.labels()),
        )
        binding.inputCodec.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_list_item_1, VideoCodecOption.labels()),
        )
        binding.inputBitRate.setOnItemClickListener { _, _, position, _ ->
            customBitRate = BitRateChoices.VALUES[position]
        }
        binding.inputMaxFps.setOnItemClickListener { _, _, position, _ ->
            customMaxFps = FpsChoices.VALUES[position]
        }
        binding.inputCodec.setOnItemClickListener { _, _, position, _ ->
            customCodec = VideoCodecOption.entries[position]
        }
        syncCustomDropdowns()
        updatePerformanceUi()
    }

    private fun syncCustomDropdowns() {
        binding.inputBitRate.setText(formatBitRate(BitRateChoices.nearest(customBitRate)), false)
        val fps = FpsChoices.nearest(customMaxFps)
        binding.inputMaxFps.setText(if (fps == 0) "不限帧率" else "$fps fps", false)
        binding.inputCodec.setText(customCodec.label, false)
    }

    private fun updatePerformanceUi() {
        val custom = selectedPerf == PerformancePreset.CUSTOM
        binding.layoutPerfCustom.visibility = if (custom) View.VISIBLE else View.GONE
        binding.textPerformanceHint.text = when (selectedPerf) {
            PerformancePreset.BALANCED -> getString(R.string.perf_hint_balanced)
            PerformancePreset.LOW_LATENCY -> getString(R.string.perf_hint_low_latency)
            PerformancePreset.WEAK_NET -> getString(R.string.perf_hint_weak_net)
            PerformancePreset.QUALITY -> getString(R.string.perf_hint_quality)
            PerformancePreset.CUSTOM -> getString(R.string.perf_hint_custom)
        }
    }

    private fun bindUnlockPassword() {
        showUnlockPassword(unlockKey())
        val reload = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val next = unlockKey()
                if (next != passwordKey) showUnlockPassword(next)
            }
        }
        binding.inputHost.addTextChangedListener(reload)
        binding.inputPort.addTextChangedListener(reload)
        binding.inputUnlockPassword.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (loadingPassword || passwordKey.isEmpty()) return
                passwordStore.save(passwordKey, s?.toString().orEmpty())
            }
        })
    }

    private fun showUnlockPassword(key: String) {
        loadingPassword = true
        passwordKey = key
        binding.inputUnlockPassword.setText(if (key.isEmpty()) "" else passwordStore.get(key))
        loadingPassword = false
    }

    private fun unlockKey(): String {
        if (DeviceLink.current?.usb == true) return UnlockPasswordStore.USB_KEY
        val host = binding.inputHost.text?.toString()?.trim().orEmpty()
        val port = binding.inputPort.text?.toString()?.toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535) return ""
        return UnlockPasswordStore.keyFor(host, port)
    }

    private fun rememberUnlockPassword(usb: Boolean) {
        val key = if (usb) UnlockPasswordStore.USB_KEY else unlockKey()
        if (key.isEmpty()) return
        passwordStore.save(key, binding.inputUnlockPassword.text?.toString().orEmpty())
    }

    private fun connectWirelessKnown(host: String) {
        if (!ensureIdle()) return
        setConnectBusy(true)
        binding.textStatus.setText(R.string.pair_searching)
        connectJob = lifecycleScope.launch {
            val result = runCatching {
                val port = WirelessDiscovery.findConnectPort(applicationContext, host)
                withContext(Dispatchers.IO) { DeviceLink.openTls(applicationContext, host, port) }
            }
            setConnectBusy(false)
            connectJob = null
            result.onSuccess { onConnected(it) }.onFailure {
                binding.textStatus.text = friendlyConnect(it)
                Toast.makeText(this@MainActivity, binding.textStatus.text, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startWirelessPair() {
        if (!ensureIdle()) return
        val dialogView = layoutInflater.inflate(R.layout.dialog_wireless_pair, null)
        val status = dialogView.findViewById<TextView>(R.id.textPairStatus)
        val input = dialogView.findViewById<EditText>(R.id.inputPairCode)
        val discovery = WirelessDiscovery(this)
        var done = false
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.title_wireless_pair)
            .setView(dialogView)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.action_pair_connect, null)
            .create()
        dialog.setOnShowListener {
            discovery.start { peers ->
                runOnUiThread {
                    status.text = if (peers.isEmpty()) {
                        getString(R.string.pair_searching)
                    } else {
                        peers.joinToString("\n") { peer ->
                            val state = if (peer.pairPort > 0) "正在配对" else "无线调试"
                            "$state · ${peer.host}"
                        }
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = input.text?.toString().orEmpty()
                val peer = runCatching { pickWirelessPeer(discovery.snapshot(), code) }.getOrElse {
                    status.text = it.message
                    return@setOnClickListener
                }
                val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                button.isEnabled = false
                status.setText(R.string.pair_working)
                setConnectBusy(true)
                var opened: DeviceLink? = null
                connectJob = lifecycleScope.launch {
                    val result = try {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                WirelessDebug.connect(applicationContext, peer, code) { discovery.snapshot() }
                                    .also { opened = it }
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        opened?.close()
                        throw e
                    }
                    if (!dialog.isShowing) {
                        opened?.close()
                        connectJob = null
                        setConnectBusy(false)
                        return@launch
                    }
                    connectJob = null
                    setConnectBusy(false)
                    result.onSuccess { link ->
                        done = true
                        dialog.dismiss()
                        onConnected(link)
                    }.onFailure {
                        opened?.close()
                        button.isEnabled = true
                        status.text = it.message ?: "连接失败"
                    }
                }
            }
        }
        dialog.setOnDismissListener {
            discovery.close()
            if (!done) {
                connectJob?.cancel()
                connectJob = null
                setConnectBusy(false)
            }
        }
        dialog.show()
    }

    private fun startScan() {
        val inputPort = binding.inputPort.text?.toString()?.toIntOrNull()
        val ports = buildSet {
            add(5555)
            if (inputPort != null && inputPort in 1..65535) add(inputPort)
        }
        val subnets = LanScanner.localSubnets()
        if (subnets.isEmpty()) {
            Toast.makeText(this, R.string.scan_no_network, Toast.LENGTH_SHORT).show()
            return
        }
        binding.listDiscovered.removeAllViews()
        binding.listDiscovered.visibility = View.GONE
        binding.labelDiscovered.visibility = View.VISIBLE
        binding.btnScan.setText(R.string.action_scan_cancel)
        val subnetHint = subnets.joinToString("、") { "${it.selfHost} (${it.prefix}.0/24)" }
        binding.textStatus.text = getString(R.string.scan_subnet_hint, subnetHint)
        scanJob = lifecycleScope.launch {
            try {
                val found = LanScanner.scan(
                    ports = ports,
                    onProgress = { scanned, total ->
                        withContext(Dispatchers.Main) {
                            binding.textStatus.text = getString(R.string.scan_progress, scanned, total)
                        }
                    },
                    onFound = { device ->
                        withContext(Dispatchers.Main) { appendDiscovered(device) }
                    },
                )
                binding.textStatus.text = getString(R.string.scan_done, found.size)
                if (found.isEmpty()) binding.labelDiscovered.visibility = View.GONE
            } finally {
                binding.btnScan.setText(R.string.action_scan)
                scanJob = null
            }
        }
    }

    private fun cancelScan() {
        scanJob?.cancel()
        binding.textStatus.text = getString(R.string.scan_cancelled)
    }

    private fun appendDiscovered(device: DiscoveredDevice) {
        binding.labelDiscovered.visibility = View.VISIBLE
        binding.listDiscovered.visibility = View.VISIBLE
        val row = LayoutInflater.from(this).inflate(R.layout.item_address_row, binding.listDiscovered, false)
        row.findViewById<TextView>(R.id.textPrimary).text = device.host
        row.findViewById<TextView>(R.id.textSecondary).apply {
            visibility = View.VISIBLE
            text = getString(R.string.discovered_secondary, device.port)
        }
        row.setOnClickListener { connectWifi(device.host, device.port) }
        binding.listDiscovered.addView(row)
    }

    private fun renderHistory() {
        val entries = historyStore.load()
        binding.listHistory.removeAllViews()
        if (entries.isEmpty()) {
            binding.textHistoryEmpty.visibility = View.VISIBLE
            binding.listHistory.visibility = View.GONE
            return
        }
        binding.textHistoryEmpty.visibility = View.GONE
        binding.listHistory.visibility = View.VISIBLE
        val inflater = LayoutInflater.from(this)
        for (entry in entries) {
            val row = inflater.inflate(R.layout.item_address_row, binding.listHistory, false)
            row.findViewById<TextView>(R.id.textPrimary).text = entry.host
            row.findViewById<TextView>(R.id.textSecondary).apply {
                visibility = View.VISIBLE
                text = when {
                    entry.tls && entry.deviceName.isNullOrBlank() ->
                        getString(R.string.history_secondary_wireless)
                    entry.tls ->
                        getString(R.string.history_secondary_wireless_named, entry.deviceName)
                    entry.deviceName.isNullOrBlank() ->
                        getString(R.string.history_secondary, entry.port)
                    else ->
                        getString(R.string.history_secondary_named, entry.deviceName, entry.port)
                }
            }
            row.findViewById<ImageButton>(R.id.btnRemove).apply {
                visibility = View.VISIBLE
                setOnClickListener {
                    historyStore.remove(entry.host, entry.port)
                    renderHistory()
                }
            }
            row.setOnClickListener {
                if (entry.tls) connectWirelessKnown(entry.host) else connectWifi(entry.host, entry.port)
            }
            binding.listHistory.addView(row)
        }
    }

    private fun updateModeUi() {
        binding.textModeHint.setText(if (appMode) R.string.mode_hint_app else R.string.mode_hint_mirror)
        binding.btnStartMirror.setText(if (appMode) R.string.action_connect_app else R.string.action_start_mirror)
    }

    private fun updateResolutionUi() {
        val custom = selectedPreset == ResolutionPreset.CUSTOM
        binding.layoutCustomMaxSize.visibility = if (custom) View.VISIBLE else View.GONE
        binding.textResolutionHint.text = when (selectedPreset) {
            ResolutionPreset.ADAPT -> {
                val size = ResolutionPreset.adaptToLocalScreen(this)
                getString(R.string.resolution_hint_adapt, size)
            }
            ResolutionPreset.ORIGINAL -> getString(R.string.resolution_hint_original)
            ResolutionPreset.CUSTOM -> getString(R.string.resolution_hint_custom)
            else -> getString(R.string.resolution_hint_fixed, selectedPreset.resolveMaxSize(this, null))
        }
    }

    private inner class AppListAdapter(private val all: List<DeviceApp>) : BaseAdapter() {
        private var filtered: List<DeviceApp> = all

        fun filter(query: String) {
            val q = query.trim()
            filtered = if (q.isEmpty()) all else all.filter {
                it.name.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true)
            }
            notifyDataSetChanged()
        }

        override fun getCount(): Int = filtered.size
        override fun getItem(position: Int): DeviceApp = filtered[position]
        override fun getItemId(position: Int): Long = filtered[position].packageName.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView ?: layoutInflater.inflate(R.layout.item_address_row, parent, false)
            val app = getItem(position)
            row.findViewById<TextView>(R.id.textPrimary).text = app.name
            row.findViewById<TextView>(R.id.textSecondary).apply {
                visibility = View.VISIBLE
                text = if (app.system) {
                    "${app.packageName} · ${getString(R.string.app_system_tag)}"
                } else {
                    app.packageName
                }
            }
            row.findViewById<ImageButton>(R.id.btnRemove).visibility = View.GONE
            return row
        }
    }

    private data class LocalApp(val app: DeviceApp, val apks: List<String>)

    companion object {
        private const val KEY_HOST = "host"
        private const val KEY_PORT = "port"
        private const val KEY_PRESET = "preset"
        private const val KEY_CUSTOM_MAX = "custom_max"
        private const val KEY_POWER_SAVE = "power_save"
        private const val KEY_AUDIO = "audio"
        private const val KEY_APP_MODE = "app_mode"
        private const val KEY_PERF = "perf_preset"
        private const val KEY_BITRATE = "video_bitrate"
        private const val KEY_MAX_FPS = "max_fps"
        private const val KEY_CODEC = "video_codec"
        private const val KEY_LOW_LATENCY = "low_latency_encode"
    }
}
