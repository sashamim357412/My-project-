package com.example.hotspotwalkietalkie

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.ByteArrayOutputStream
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var tvNetworkInfo: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnPtt: Button
    private lateinit var btnScanGroups: Button
    private lateinit var btnCreateGroup: Button
    private lateinit var btnSetCallsign: Button
    private lateinit var btnSendImage: ImageButton
    private lateinit var btnSendText: Button
    private lateinit var etMessage: EditText
    private lateinit var rvMessages: RecyclerView

    private lateinit var chatAdapter: ChatAdapter
    private val messages = mutableListOf<ChatMessage>()

    private var walkieService: WalkieTalkieService? = null
    private var isBound = false
    private var peerCount = 0

    private var isVolumeUpPressed = false
    private var isVolumeDownPressed = false
    private var isVolumeKeyTransmitting = false
    private var isTwoFingerTransmitting = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            try {
                val binder = service as? WalkieTalkieService.LocalBinder ?: return
                walkieService = binder.getService()
                isBound = true
                attachServiceCallbacks()
                walkieService?.engine?.start()
                btnSetCallsign.text = walkieService?.engine?.callsign ?: Build.MODEL
                updateNetworkInfo()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isBound = false
            walkieService = null
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.RECORD_AUDIO] == true) {
            startAndBindService()
        } else {
            tvStatus.text = "● Microphone permission required"
            Toast.makeText(this, "কথা বলার জন্য মাইক্রোফোন পারমিশন দিন", Toast.LENGTH_LONG).show()
        }
    }

    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            sendCompressedImage(uri)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvNetworkInfo = findViewById(R.id.tvNetworkInfo)
        tvStatus = findViewById(R.id.tvStatus)
        btnPtt = findViewById(R.id.btnPtt)
        btnScanGroups = findViewById(R.id.btnScanGroups)
        btnCreateGroup = findViewById(R.id.btnCreateGroup)
        btnSetCallsign = findViewById(R.id.btnSetCallsign)
        btnSendImage = findViewById(R.id.btnSendImage)
        btnSendText = findViewById(R.id.btnSendText)
        etMessage = findViewById(R.id.etMessage)
        rvMessages = findViewById(R.id.rvMessages)

        btnSetCallsign.text = Build.MODEL
        updateNetworkInfo()

        chatAdapter = ChatAdapter(messages) { imagePath ->
            showFullImageDialog(imagePath)
        }
        rvMessages.layoutManager = LinearLayoutManager(this)
        rvMessages.adapter = chatAdapter

        btnScanGroups.setOnClickListener { showScanGroupsDialog() }
        btnCreateGroup.setOnClickListener { showCreateOrJoinGroupDialog(prefillName = null, forcePasswordPrompt = false) }
        btnSetCallsign.setOnClickListener { showCallsignDialog() }

        btnSendImage.setOnClickListener {
            imagePickerLauncher.launch("image/*")
        }

        btnSendText.setOnClickListener {
            val text = etMessage.text.toString().trim()
            if (text.isNotEmpty() && isBound) {
                walkieService?.engine?.sendTextToPeers(text)
                etMessage.text.clear()
            }
        }

        btnPtt.setOnTouchListener { v: View, event: MotionEvent ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    startPtt()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    stopPtt()
                    true
                }
                else -> false
            }
        }

        requestNeededPermissions()
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startAndBindService()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startAndBindService() {
        try {
            val intent = Intent(this, WalkieTalkieService::class.java)
            ContextCompat.startForegroundService(this, intent)
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            e.printStackTrace()
            tvStatus.text = "Service error: ${e.message}"
        }
    }

    private fun attachServiceCallbacks() {
        val service = walkieService ?: return
        service.onSpeakerStateChanged = { isReceiving, senderLabel ->
            runOnUiThread {
                if (isReceiving && senderLabel != null) {
                    tvStatus.text = "● Receiving from @$senderLabel..."
                    tvStatus.setTextColor(0xFF38BDF8.toInt())
                } else {
                    tvStatus.text = "● Listening (Mesh Ready)..."
                    tvStatus.setTextColor(0xFF10B981.toInt())
                }
            }
        }
        service.onPeersChanged = { count ->
            runOnUiThread {
                peerCount = count
                updateNetworkInfo()
            }
        }
        service.onMessageReceived = { msg ->
            runOnUiThread {
                chatAdapter.addMessage(msg)
                if (messages.isNotEmpty()) {
                    rvMessages.scrollToPosition(messages.size - 1)
                }
            }
        }
    }

    private fun showScanGroupsDialog() {
        val groups = walkieService?.engine?.getScannedGroups().orEmpty()
        if (groups.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("আশেপাশের গ্রুপ স্ক্যান")
                .setMessage("এই মুহূর্তে আশেপাশে কোনো অ্যাক্টিভ গ্রুপ পাওয়া যায়নি। অন্য ডিভাইসগুলো একই Wi-Fi/Hotspot-এ যুক্ত আছে কি না নিশ্চিত করুন, অথবা নতুন গ্রুপ তৈরি করুন।")
                .setPositiveButton("Create Group") { _, _ ->
                    showCreateOrJoinGroupDialog(null, false)
                }
                .setNegativeButton("Close", null)
                .show()
            return
        }

        val labels = groups.map { g ->
            val lockIcon = if (g.isLocked) "🔒 Password" else "🔓 Open"
            "#${g.name} ($lockIcon • ${g.peerIps.size} peers)"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("আশেপাশে পাওয়া গ্রুপসমূহ")
            .setItems(labels) { _, which ->
                val chosen = groups[which]
                if (chosen.isLocked) {
                    showCreateOrJoinGroupDialog(chosen.name, forcePasswordPrompt = true)
                } else {
                    walkieService?.engine?.setGroup(chosen.name, "")
                    updateNetworkInfo()
                    Toast.makeText(this, "'${chosen.name}' (Open) গ্রুপে যুক্ত হয়েছেন", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showCreateOrJoinGroupDialog(prefillName: String?, forcePasswordPrompt: Boolean) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etGroupName = EditText(this).apply {
            hint = "গ্রুপের নাম (যেমন: TeamA)"
            setText(prefillName ?: (walkieService?.engine?.currentGroup ?: "Public"))
            isEnabled = prefillName == null
        }
        val etPassword = EditText(this).apply {
            hint = if (forcePasswordPrompt) "গ্রুপের পাসওয়ার্ড দিন" else "পাসওয়ার্ড (খালি রাখলে Open থাকবে)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        container.addView(etGroupName)
        container.addView(etPassword)

        AlertDialog.Builder(this)
            .setTitle(if (forcePasswordPrompt) "পাসওয়ার্ড দিয়ে গ্রুপে প্রবেশ করুন" else "গ্রুপ তৈরি বা পরিবর্তন করুন")
            .setView(container)
            .setPositiveButton("Join / Save") { _, _ ->
                val name = etGroupName.text.toString().trim().ifEmpty { "Public" }
                val pass = etPassword.text.toString()
                if (forcePasswordPrompt && pass.isBlank()) {
                    Toast.makeText(this, "এই গ্রুপের জন্য পাসওয়ার্ড প্রয়োজন", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                walkieService?.engine?.setGroup(name, pass)
                updateNetworkInfo()
                val statusMsg = if (pass.isBlank()) "Open গ্রুপে যুক্ত হয়েছেন" else "পাসওয়ার্ড-সুরক্ষিত গ্রুপে যুক্ত হয়েছেন"
                Toast.makeText(this, "$name: $statusMsg", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.pointerCount >= 2 && !isTwoFingerTransmitting) {
                    isTwoFingerTransmitting = true
                    startPtt()
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (isTwoFingerTransmitting && ev.pointerCount <= 2) {
                    isTwoFingerTransmitting = false
                    stopPtt()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isTwoFingerTransmitting) {
                    isTwoFingerTransmitting = false
                    stopPtt()
                    return true
                }
            }
        }
        if (isTwoFingerTransmitting) {
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) isVolumeUpPressed = true
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) isVolumeDownPressed = true

            if (!isVolumeKeyTransmitting) {
                isVolumeKeyTransmitting = true
                startPtt()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) isVolumeUpPressed = false
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) isVolumeDownPressed = false

            if (!isVolumeUpPressed && !isVolumeDownPressed && isVolumeKeyTransmitting) {
                isVolumeKeyTransmitting = false
                stopPtt()
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun startPtt() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            btnPtt.setBackgroundResource(R.drawable.ptt_button_active)
            btnPtt.text = "● TRANSMITTING..."
            val gName = walkieService?.engine?.currentGroup ?: "Public"
            tvStatus.text = "● Transmitting to #$gName..."
            tvStatus.setTextColor(0xFFEF4444.toInt())
            walkieService?.engine?.startTransmitting()
        } else {
            isVolumeKeyTransmitting = false
            isTwoFingerTransmitting = false
            requestNeededPermissions()
        }
    }

    private fun stopPtt() {
        walkieService?.engine?.stopTransmitting(playBeep = true)
        btnPtt.setBackgroundResource(R.drawable.ptt_button_idle)
        btnPtt.text = """
            HOLD TO TALK
            (OR VOL / 2-FINGER)
        """.trimIndent()
        tvStatus.text = "● Listening (Mesh Ready)..."
        tvStatus.setTextColor(0xFF10B981.toInt())
    }

    private fun updateNetworkInfo() {
        val engine = walkieService?.engine
        val gName = engine?.currentGroup ?: "Public"
        val lockText = if (engine?.isGroupLocked == true) "🔒 Protected" else "🔓 Open"
        tvNetworkInfo.text = "#$gName ($lockText) | Mesh Nodes: $peerCount"
    }

    private fun sendCompressedImage(uri: Uri) {
        Thread {
            try {
                val inputStream = contentResolver.openInputStream(uri) ?: return@Thread
                val original = BitmapFactory.decodeStream(inputStream)
                inputStream.close()
                if (original == null) return@Thread

                val maxDim = 1280
                val ratio = minOf(maxDim.toFloat() / original.width, maxDim.toFloat() / original.height, 1f)
                val scaled = Bitmap.createScaledBitmap(
                    original,
                    (original.width * ratio).toInt().coerceAtLeast(1),
                    (original.height * ratio).toInt().coerceAtLeast(1),
                    true
                )

                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
                val bytes = out.toByteArray()

                val previewFile = File(cacheDir, "sent_${System.currentTimeMillis()}.jpg")
                previewFile.writeBytes(bytes)

                walkieService?.engine?.sendImageToPeers(bytes, previewFile.absolutePath)
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "ছবি পাঠাতে সমস্যা হয়েছে", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun showFullImageDialog(imagePath: String) {
        val iv = ImageView(this).apply {
            setImageBitmap(BitmapFactory.decodeFile(imagePath))
            adjustViewBounds = true
        }
        AlertDialog.Builder(this)
            .setView(iv)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun showCallsignDialog() {
        val input = EditText(this).apply {
            setText(walkieService?.engine?.callsign ?: Build.MODEL)
        }
        AlertDialog.Builder(this)
            .setTitle("আপনার নাম / Callsign লিখুন")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    walkieService?.engine?.callsign = name
                    btnSetCallsign.text = name
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onPause() {
        super.onPause()
        isVolumeUpPressed = false
        isVolumeDownPressed = false
        if (isVolumeKeyTransmitting || isTwoFingerTransmitting) {
            isVolumeKeyTransmitting = false
            isTwoFingerTransmitting = false
            stopPtt()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isBound) {
            unbindService(serviceConnection)
            isBound = false
        }
    }
}
