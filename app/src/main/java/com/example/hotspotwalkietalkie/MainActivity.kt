package com.example.hotspotwalkietalkie

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.text.InputType
import android.util.Log
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var tvNetworkInfo: TextView
    private var btnScanGroups: Button? = null
    private var btnCreateGroup: Button? = null

    private val oldMsgList = mutableListOf<String>()

    private var walkieService: WalkieTalkieService? = null
    private var isBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? WalkieTalkieService.LocalBinder
            walkieService = binder?.getService()
            isBound = true
            refreshCurrentGroupDisplay(nodeCount = 1)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            walkieService = null
            isBound = false
            refreshCurrentGroupDisplay(nodeCount = 0)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupListeners()
        refreshCurrentGroupDisplay(nodeCount = 0)
    }

    override fun onStart() {
        super.onStart()
        val intent = Intent(this, WalkieTalkieService::class.java)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        super.onStop()
        if (isBound) {
            unbindService(serviceConnection)
            isBound = false
        }
    }

    private fun bindViews() {
        tvNetworkInfo = findViewById(R.id.tvNetworkInfo)
        btnScanGroups = findViewById(R.id.btnScanGroups)
        btnCreateGroup = findViewById(R.id.btnCreateGroup)
    }

    private fun setupListeners() {
        tvNetworkInfo.isClickable = true
        tvNetworkInfo.isFocusable = true
        tvNetworkInfo.setOnClickListener {
            showCurrentGroupMenu()
        }

        btnScanGroups?.setOnClickListener {
            showScanGroupsDialog()
        }

        btnCreateGroup?.setOnClickListener {
            openCreateGroupDialog()
        }
    }

    private fun myPhoneId(): String {
        val prefs = getSharedPreferences("walkie_sp", Context.MODE_PRIVATE)
        return prefs.getString("phone_id", null) ?: run {
            val newId = UUID.randomUUID().toString()
            prefs.edit().putString("phone_id", newId).apply()
            newId
        }
    }

    private fun refreshCurrentGroupDisplay(nodeCount: Int = 0) {
        val groupName = getCurrentGroupName()
        val isLocked = isCurrentGroupLocked()
        val lockIcon = if (isLocked) "🔒" else "🔓"
        tvNetworkInfo.text = "গ্রুপ: #$groupName $lockIcon ▾ | Nodes: $nodeCount"
    }

    private fun getCurrentGroupName(): String {
        return try {
            walkieService?.engine?.currentGroup ?: "Public"
        } catch (_: Throwable) {
            "Public"
        }
    }

    private fun isCurrentGroupLocked(): Boolean {
        return try {
            walkieService?.engine?.isGroupLocked ?: false
        } catch (_: Throwable) {
            false
        }
    }

    private fun showCurrentGroupMenu() {
        val options = arrayOf(
            "নতুন গ্রুপ তৈরি করুন",
            "আশেপাশের গ্রুপ স্ক্যান করুন",
            "পুরোনো মেসেজ লোড করুন"
        )
        AlertDialog.Builder(this)
            .setTitle("গ্রুপ অপশন")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openCreateGroupDialog()
                    1 -> showScanGroupsDialog()
                    2 -> loadOldMessages()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun mixGroups(btList: List<GroupInfo>, wifiList: List<GroupInfo>): List<GroupInfo> {
        val map = LinkedHashMap<String, GroupInfo>()
        for (item in btList + wifiList) {
            map[item.name] = item
        }
        return map.values.toList()
    }

    private fun showScanGroupsDialog() {
        val groups = mixGroups(getBluetoothScannedGroups(), getWifiScannedGroups())
        if (groups.isEmpty()) {
            Toast.makeText(this, "আশেপাশে কোনো গ্রুপ পাওয়া যায়নি", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = groups.map { g -> "#${g.name}" }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("পাওয়া গ্রুপসমূহ")
            .setItems(labels) { _, index ->
                onScannedGroupClicked(groups[index])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun getBluetoothScannedGroups(): List<GroupInfo> {
        return try {
            emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun getWifiScannedGroups(): List<GroupInfo> {
        return try {
            emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun openCreateGroupDialog() {
        showGroupDialog(
            title = "নতুন গ্রুপ তৈরি করুন",
            fixedName = null,
            isCreate = true
        )
    }

    private fun onScannedGroupClicked(group: GroupInfo) {
        showGroupDialog(
            title = "#${group.name} - পাসওয়ার্ড দিন",
            fixedName = group.name,
            isCreate = false
        )
    }

    private fun showGroupDialog(title: String, fixedName: String?, isCreate: Boolean) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(pad, pad, pad, pad)
        }

        val etName = EditText(this).apply {
            hint = "গ্রুপের নাম"
            if (fixedName != null) {
                setText(fixedName)
                isEnabled = false
            }
        }

        val etPass = EditText(this).apply {
            hint = if (isCreate) "পাসওয়ার্ড (খালি রাখলে Open)" else "পাসওয়ার্ড দিন"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        box.addView(etName)
        box.addView(etPass)

        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(if (isCreate) "Create" else "Join") { _, _ ->
                val name = (fixedName ?: etName.text.toString().trim())
                val pass = etPass.text.toString()
                if (name.isEmpty()) {
                    Toast.makeText(this, "গ্রুপের নাম লিখুন", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                try {
                    walkieService?.engine?.setGroup(name, pass)
                } catch (_: Throwable) {
                }
                refreshCurrentGroupDisplay(nodeCount = 1)
                Toast.makeText(
                    this,
                    if (isCreate) "'#$name' গ্রুপ তৈরি হয়েছে" else "'#$name' গ্রুপে যুক্ত হচ্ছেন...",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun canDeleteGroup(ownerId: String?): Boolean {
        return ownerId != null && ownerId == myPhoneId()
    }

    fun saveOldMessage(msg: String) {
        if (msg.isBlank()) return
        if (msg !in oldMsgList) {
            oldMsgList.add(msg)
            while (oldMsgList.size > 50) {
                oldMsgList.removeAt(0)
            }
        }
    }

    private fun loadOldMessages() {
        val group = getCurrentGroupName()
        if (oldMsgList.isNotEmpty()) {
            Toast.makeText(this, "${oldMsgList.size} টি পুরোনো মেসেজ সংরক্ষিত আছে", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "#$group গ্রুপের পুরোনো মেসেজ খোঁজা হচ্ছে...", Toast.LENGTH_SHORT).show()
    }

    fun sendPhotoSafely(bytes: ByteArray, previewPath: String) {
        val engine = walkieService?.engine
        if (engine == null) {
            Log.e("WalkieTalkie", "Service বা engine null আছে")
            return
        }
        try {
            engine.sendImageToPeers(bytes, previewPath)
        } catch (e: Exception) {
            Log.e("WalkieTalkie", "ছবি পাঠানো যায়নি: ${e.message}", e)
        }
    }
}
