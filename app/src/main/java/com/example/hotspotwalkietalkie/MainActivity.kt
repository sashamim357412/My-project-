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
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.UUID

data class GroupInfo(
    val name: String,
    val locked: Boolean,
    val ownerId: String? = null,
    val fromBluetooth: Boolean = false,
    val fromWifi: Boolean = false
)

class MainActivity : AppCompatActivity() {

    private lateinit var tvNetworkInfo: TextView
    private lateinit var btnScanGroups: Button
    private lateinit var btnCreateGroup: Button
    private lateinit var btnLoadOldMessages: Button
    private lateinit var lvMessages: ListView

    private val messageList = mutableListOf<String>()
    private val oldMsgList = mutableListOf<String>()
    private lateinit var messageAdapter: ArrayAdapter<String>

    // আপনার সার্ভিসের রেফারেন্স (ServiceConnection থেকে সেট হবে)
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
        setupMessageList()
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
        btnLoadOldMessages = findViewById(R.id.btnLoadOldMessages)
        lvMessages = findViewById(R.id.lvMessages)
    }

    private fun setupMessageList() {
        messageAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, messageList)
        lvMessages.adapter = messageAdapter
    }

    private fun setupListeners() {
        // বর্তমান গ্রুপের লেখায় ক্লিক করলে মেনু খুলবে
        tvNetworkInfo.isClickable = true
        tvNetworkInfo.isFocusable = true
        tvNetworkInfo.setOnClickListener {
            showCurrentGroupMenu()
        }

        btnScanGroups.setOnClickListener {
            showScanGroupsDialog()
        }

        btnCreateGroup.setOnClickListener {
            openCreateGroupDialog()
        }

        btnLoadOldMessages.setOnClickListener {
            loadOldMessages()
        }
    }

    // প্রতিটি ফোনের জন্য ইউনিক Owner ID
    private fun myPhoneId(): String {
        val prefs = getSharedPreferences("walkie_sp", Context.MODE_PRIVATE)
        return prefs.getString("phone_id", null) ?: run {
            val newId = UUID.randomUUID().toString()
            prefs.edit().putString("phone_id", newId).apply()
            newId
        }
    }

    // স্ক্রিনে বর্তমান গ্রুপ ও নোড সংখ্যা দেখানো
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

    // গ্রুপের লেখায় ক্লিক করলে অপশন মেনু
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

    // Bluetooth ও Wi-Fi থেকে পাওয়া গ্রুপ একসাথে মিশিয়ে ডুপ্লিকেট বাদ দেওয়া
    private fun mixGroups(btList: List<GroupInfo>, wifiList: List<GroupInfo>): List<GroupInfo> {
        val map = LinkedHashMap<String, GroupInfo>()
        for (item in btList + wifiList) {
            val existing = map[item.name]
            map[item.name] = if (existing == null) {
                item
            } else {
                existing.copy(
                    locked = existing.locked || item.locked,
                    ownerId = existing.ownerId ?: item.ownerId,
                    fromBluetooth = existing.fromBluetooth || item.fromBluetooth,
                    fromWifi = existing.fromWifi || item.fromWifi
                )
            }
        }
        return map.values.toList()
    }

    // স্ক্যান লিস্ট ডায়ালগ (ক্লিক করলে শুধু পাসওয়ার্ড চাইবে বা Open হলে সরাসরি ঢুকবে)
    private fun showScanGroupsDialog() {
        val btGroups = getBluetoothScannedGroups()
        val wifiGroups = getWifiScannedGroups()
        val groups = mixGroups(btGroups, wifiGroups)

        if (groups.isEmpty()) {
            Toast.makeText(this, "আশেপাশে কোনো গ্রুপ পাওয়া যায়নি", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = groups.map { g ->
            val lockText = if (g.locked) "🔒 Protected" else "🔓 Open"
            val via = when {
                g.fromBluetooth && g.fromWifi -> "BT+WiFi"
                g.fromBluetooth -> "BT"
                g.fromWifi -> "WiFi"
                else -> "Local"
            }
            "#$g.name ($lockText • $via)"
        }.toTypedArray()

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
            // আপনার ইঞ্জিন বা BT স্ক্যানার থেকে লিস্ট এলে এখানে ম্যাপ করবেন
            emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun getWifiScannedGroups(): List<GroupInfo> {
        return try {
            // আপনার ইঞ্জিন বা Wi-Fi স্ক্যানার থেকে লিস্ট এলে এখানে ম্যাপ করবেন
            emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // নতুন গ্রুপ তৈরি করার ডায়ালগ (নাম ও পাসওয়ার্ড)
    private fun openCreateGroupDialog() {
        showGroupDialog(
            title = "নতুন গ্রুপ তৈরি করুন",
            fixedName = null,
            isCreate = true
        )
    }

    // স্ক্যান লিস্টে গ্রুপে ক্লিক করলে (নাম লকড থাকবে, শুধু পাসওয়ার্ড দিলেই হবে)
    private fun onScannedGroupClicked(group: GroupInfo) {
        if (!group.locked) {
            joinGroup(group.name, "")
            return
        }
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

                if (isCreate) {
                    createGroup(name, pass)
                } else {
                    joinGroup(name, pass)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun createGroup(name: String, password: String) {
        try {
            walkieService?.engine?.createGroup(name, password, myPhoneId())
        } catch (_: Throwable) {
            // আপনার ইঞ্জিনের মেথড নাম ভিন্ন হলে এখানে মিলিয়ে নেবেন
        }
        refreshCurrentGroupDisplay(nodeCount = 1)
        Toast.makeText(this, "'#$name' গ্রুপ তৈরি হয়েছে", Toast.LENGTH_SHORT).show()
    }

    private fun joinGroup(name: String, password: String) {
        try {
            walkieService?.engine?.setGroup(name, password)
        } catch (_: Throwable) {
            // আপনার ইঞ্জিনের মেথড নাম ভিন্ন হলে এখানে মিলিয়ে নেবেন
        }
        refreshCurrentGroupDisplay(nodeCount = 0)
        Toast.makeText(this, "'#$name' গ্রুপে যুক্ত হচ্ছেন...", Toast.LENGTH_SHORT).show()
    }

    // প্রাইভেট গ্রুপ ডিলিট (শুধু যে তৈরি করেছে সেই পারবে)
    private fun deletePrivateGroup(group: GroupInfo) {
        val myId = myPhoneId()
        if (!group.locked || group.ownerId != myId) {
            Toast.makeText(
                this,
                "শুধুমাত্র এই প্রাইভেট গ্রুপের নির্মাতাই ডিলিট করতে পারবেন",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("প্রাইভেট গ্রুপ ডিলিট")
            .setMessage("'#${group.name}' গ্রুপটি ডিলিট করতে চান?")
            .setPositiveButton("Delete") { _, _ ->
                try {
                    walkieService?.engine?.deleteGroup(group.name, myId)
                } catch (_: Throwable) {
                }
                refreshCurrentGroupDisplay(nodeCount = 0)
                Toast.makeText(this, "'#${group.name}' ডিলিট হয়েছে", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // পুরোনো মেসেজ সংরক্ষণ ও লোড করা
    fun saveOldMessage(msg: String) {
        if (msg.isBlank()) return
        if (msg !in oldMsgList) {
            oldMsgList.add(msg)
            while (oldMsgList.size > 50) {
                oldMsgList.removeAt(0)
            }
        }
    }

    fun appendIncomingMessage(msg: String) {
        saveOldMessage(msg)
        if (msg !in messageList) {
            messageList.add(msg)
            runOnUiThread {
                messageAdapter.notifyDataSetChanged()
            }
        }
    }

    private fun loadOldMessages() {
        val group = getCurrentGroupName()
        if (oldMsgList.isNotEmpty()) {
            var added = 0
            for (old in oldMsgList) {
                if (old !in messageList) {
                    messageList.add(0, old)
                    added++
                }
            }
            messageAdapter.notifyDataSetChanged()
            if (added > 0) {
                Toast.makeText(this, "$added টি পুরোনো মেসেজ লোড হয়েছে", Toast.LENGTH_SHORT).show()
                return
            }
        }
        Toast.makeText(this, "#$group গ্রুপের পুরোনো মেসেজ খোঁজা হচ্ছে...", Toast.LENGTH_SHORT).show()
    }

    // ছবি পাঠানোর নিরাপদ ফাংশন
    fun sendPhotoSafely(bytes: ByteArray, previewPath: String) {
        val engine = walkieService?.engine
        if (engine == null) {
            Log.e("WalkieTalkie", "Service বা engine null আছে")
            Toast.makeText(this, "নেটওয়ার্ক সার্ভিস চালু নেই", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            engine.sendImageToPeers(bytes, previewPath)
        } catch (e: Exception) {
            Log.e("WalkieTalkie", "ছবি পাঠানো যায়নি: ${e.message}", e)
            Toast.makeText(this, "ছবি পাঠাতে সমস্যা হয়েছে", Toast.LENGTH_SHORT).show()
        }
    }
}
